package com.nuvio.app

import java.io.IOException
import java.io.RandomAccessFile
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Single-instance gate for the desktop app. This must run as the very first
 * thing in `main()` — before logging/Sentry/JNA/native-player/profile loads
 * and before URL-protocol registration — so a second launch (shortcut
 * double-click while the first instance sits in the tray, or a
 * `nuvio://`/`stremio://` browser click once the schemes are registered)
 * forwards its launch URLs to the running instance and exits instead of
 * starting a duplicate JVM. Duplicates are not just wasteful on low-end
 * hardware: each process snapshots whole `DesktopStorage` stores in memory
 * and rewrites them wholesale, so two instances silently revert each
 * other's settings/credentials, and auth callbacks land in the instance
 * that has no pending authorization state.
 *
 * Mechanism: the primary holds a [FileLock] on `instance.lock` in the
 * per-user local (non-roaming) cache directory for its whole lifetime; the
 * OS releases it on exit/crash, so there is no stale-lock cleanup. The lock
 * covers a single byte at [LOCK_BYTE_OFFSET], disjoint from the endpoint
 * header at the start of the file, because Windows file locks are
 * mandatory: locking the whole file would block a secondary from reading
 * the header it needs to reach the primary. The header carries the
 * loopback IPC port and a random per-launch token. The token matters: a
 * forwarded payload can trigger addon installs and auth callbacks, so an
 * unauthenticated localhost endpoint would let any local process inject
 * links into the running instance. The token file is owner-only where the
 * OS supports POSIX permissions (the Windows location is already inside
 * the per-user profile), the token rotates every primary launch, and only
 * the same `nuvio://`/`stremio://` shapes accepted from argv are accepted
 * over IPC, one capped message per connection.
 *
 * The lock deliberately does not live in the app-data directory:
 * `DesktopStorage.wipe()` (sign-out) deletes everything there, which on
 * Unix would unlink the lock file under the running primary and let the
 * next launch lock a fresh file and duplicate the process; on Windows the
 * roaming profile would also sync the token/lock to other machines. Cache
 * pruning only touches namespaced subdirectories, never files at the cache
 * root. Scope is per-user, so a second OS user still gets their own
 * instance.
 *
 * A secondary that cannot reach the primary (primary still starting and
 * has not written its header yet, wedged, or shutting down during an
 * updater restart) retries lock acquisition + forwarding for
 * [FORWARD_DEADLINE_MS]; if the lock frees up it becomes the primary, and
 * if the deadline passes it falls back to starting normally rather than
 * eating the user's click.
 */
internal sealed interface DesktopInstanceGate {
    /** This process owns the instance lock and IPC listener. */
    data object Primary : DesktopInstanceGate

    /** Another instance accepted this launch; the caller must exit. */
    data object ForwardedToPrimary : DesktopInstanceGate

    /** Gate explicitly bypassed (dev/smoke); no lock taken, no listener. */
    data object Bypassed : DesktopInstanceGate

    /**
     * Gate could not be established (lock held but primary unreachable, or
     * the lock location is unusable). Start anyway as an additional
     * instance; [reason] is for the log.
     */
    data class Fallback(val reason: String) : DesktopInstanceGate
}

/** Only these argv shapes are treated as deep links, from argv or IPC alike. */
internal fun isDesktopAppUrl(value: String): Boolean =
    value.startsWith("nuvio://", ignoreCase = true) ||
        value.startsWith("stremio://", ignoreCase = true) ||
        // Pinned https party invites are accepted by the parser; argv/IPC
        // must forward them too instead of silently dropping them.
        PARTY_INVITE_URL.matches(value.trim())

private val PARTY_INVITE_URL = Regex(
    "https://nuvio\\.tv/party/[A-Za-z0-9-]{4,16}/?",
    RegexOption.IGNORE_CASE,
)

internal object DesktopSingleInstance {
    private const val LOCK_FILE_NAME = "instance.lock"
    private const val HEADER_MAGIC = "nuvio-instance-v1"

    // The endpoint header lives in the first bytes of the lock file; the
    // locked byte sits well past it (see class doc).
    private const val LOCK_BYTE_OFFSET = 4096L
    private const val MAX_HEADER_BYTES = 4096
    private const val TOKEN_BYTES = 32
    private const val MAX_FORWARDED_URLS = 16
    // Configured-addon manifest URLs can exceed 8 KiB; an oversize URL
    // must never bounce the secondary into a duplicate instance.
    private const val MAX_URL_LENGTH = 32_768
    private const val MAX_MESSAGE_BYTES = 256 * 1024
    private const val FORWARD_DEADLINE_MS = 2_500L
    private const val RETRY_INTERVAL_MS = 100L
    private const val CONNECT_TIMEOUT_MS = 500
    private const val ACK_TIMEOUT_MS = 500
    private const val PRIMARY_READ_TIMEOUT_MS = 1_500

    private val stateLock = Any()
    private var forwardedLaunchHandler: ((List<String>) -> Unit)? = null
    private val pendingLaunches = ArrayDeque<List<String>>()

    // Held for the process lifetime once primary; never closed explicitly.
    private var lockChannel: FileChannel? = null
    private var fileLock: FileLock? = null
    private var serverSocket: ServerSocket? = null
    @Volatile private var isPrimary = false

    // Serializes forwarded launches so URLs are handled in arrival order.
    private val dispatchExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "nuvio-forwarded-launch").apply { isDaemon = true }
    }

    private val connectionExecutor = Executors.newFixedThreadPool(4) { runnable ->
        Thread(runnable, "nuvio-instance-connection").apply { isDaemon = true }
    }

    /**
     * Registers where forwarded launches go (surface window + handle URLs).
     * Launches that arrive before a handler exists — a secondary started
     * while the primary is still booting — are queued and replayed here.
     */
    fun setForwardedLaunchHandler(handler: (List<String>) -> Unit) {
        val queued = synchronized(stateLock) {
            forwardedLaunchHandler = handler
            pendingLaunches.toList().also { pendingLaunches.clear() }
        }
        queued.forEach { urls -> dispatch(handler, urls) }
    }

    /**
     * Runs the gate for this launch. [allowMultipleInstances] is the
     * dev/smoke escape hatch; a bypassed process takes no lock and starts
     * no listener, so it neither forwards into nor blocks a normal
     * instance. [lockDir] is injectable for tests.
     */
    fun acquire(
        args: Array<String>,
        allowMultipleInstances: Boolean,
        lockDir: Path = resolveInstanceLockDir(),
    ): DesktopInstanceGate {
        if (allowMultipleInstances) return DesktopInstanceGate.Bypassed
        if (isPrimary) return DesktopInstanceGate.Primary

        val urls = args.asSequence()
            .map(String::trim)
            .filter(::isDesktopAppUrl)
            // Forward what fits (possibly just "surface yourself");
            // dropping an oversize URL beats duplicating the process.
            .filter { it.length <= MAX_URL_LENGTH }
            .take(MAX_FORWARDED_URLS)
            .toList()
        val lockFile = lockDir.resolve(LOCK_FILE_NAME)
        val deadlineNanos = System.nanoTime() + FORWARD_DEADLINE_MS * 1_000_000L
        var lastFailure = "primary instance did not accept the forwarded launch"

        while (true) {
            // Read-write so we can take the lock; if that is denied (e.g.
            // primary running elevated, this launch not) a read-only open
            // can still read the header and forward.
            val file = openLockFile(lockDir, lockFile)
                ?: return DesktopInstanceGate.Fallback(
                    "cannot open single-instance lock file in $lockDir",
                )
            try {
                val lock = if (file.readOnly) {
                    null
                } else {
                    try {
                        file.channel.tryLock(LOCK_BYTE_OFFSET, 1L, false)
                    } catch (e: OverlappingFileLockException) {
                        // Same JVM already holds it (dev/test harness).
                        null
                    } catch (e: IOException) {
                        return DesktopInstanceGate.Fallback(
                            "cannot lock single-instance file: ${e.message}",
                        )
                    }
                }
                if (lock != null) {
                    return try {
                        startPrimary(file.channel, lock, lockFile)
                        DesktopInstanceGate.Primary
                    } catch (e: IOException) {
                        runCatching { lock.release() }
                        DesktopInstanceGate.Fallback(
                            "cannot start single-instance listener: ${e.message}",
                        )
                    }
                }
                // Lock held elsewhere: forward to that instance. The header
                // may be stale (previous primary) or not yet written
                // (primary still starting), so any failure here retries
                // until the deadline; if the holder exits meanwhile (e.g.
                // updater restart) the next iteration takes the lock.
                val endpoint = readEndpoint(lockFile)
                if (endpoint != null && forward(endpoint, urls)) {
                    return DesktopInstanceGate.ForwardedToPrimary
                }
                if (endpoint == null) {
                    lastFailure = "primary instance endpoint not readable yet"
                }
            } finally {
                if (!isPrimary) runCatching { file.close() }
            }
            if (System.nanoTime() >= deadlineNanos) {
                return DesktopInstanceGate.Fallback(lastFailure)
            }
            try {
                Thread.sleep(RETRY_INTERVAL_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return DesktopInstanceGate.Fallback("interrupted while forwarding launch")
            }
        }
    }

    private class LockFile(
        val channel: FileChannel,
        val readOnly: Boolean,
        private val closeAction: () -> Unit,
    ) {
        fun close() = closeAction()
    }

    private fun openLockFile(lockDir: Path, lockFile: Path): LockFile? {
        runCatching { Files.createDirectories(lockDir) }
        runCatching {
            val raf = RandomAccessFile(lockFile.toFile(), "rw")
            return LockFile(raf.channel, readOnly = false) { raf.close() }
        }
        return runCatching {
            val raf = RandomAccessFile(lockFile.toFile(), "r")
            LockFile(raf.channel, readOnly = true) { raf.close() }
        }.getOrNull()
    }

    private fun startPrimary(channel: FileChannel, lock: FileLock, lockFile: Path) {
        val token = ByteArray(TOKEN_BYTES).also { SecureRandom().nextBytes(it) }
            .joinToString("") { byte -> "%02x".format(byte) }
        val server = bindLoopbackServer()
        try {
            // Restrict before the token lands in the file.
            restrictToOwner(lockFile)
            val address = if (server.inetAddress is Inet6Address) "::1" else "127.0.0.1"
            val header = encodeEndpointHeader(server.localPort, token, address)
                .toByteArray(Charsets.UTF_8)
            channel.position(0L)
            val buffer = ByteBuffer.wrap(header)
            while (buffer.hasRemaining()) channel.write(buffer)
            channel.truncate(header.size.toLong())
            channel.force(false)
        } catch (e: IOException) {
            runCatching { server.close() }
            throw e
        }
        synchronized(stateLock) {
            lockChannel = channel
            fileLock = lock
            serverSocket = server
            isPrimary = true
        }
        Thread({ acceptLoop(server, token) }, "nuvio-instance-listener").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * Binds an ephemeral loopback port, preferring IPv6 `::1` and falling
     * back to `127.0.0.1` where IPv6 is unavailable/disabled. The chosen
     * address goes in the header so a secondary connects to exactly what
     * the primary bound instead of guessing an address family.
     */
    private fun bindLoopbackServer(): ServerSocket =
        runCatching { ServerSocket(0, 8, InetAddress.getByName("::1")) }
            .getOrElse { ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")) }

    private fun restrictToOwner(lockFile: Path) {
        runCatching {
            Files.setPosixFilePermissions(
                lockFile,
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
        }
    }

    private fun acceptLoop(server: ServerSocket, token: String) {
        while (!server.isClosed) {
            val socket = try {
                server.accept()
            } catch (e: IOException) {
                if (server.isClosed) return
                continue
            }
            // Off the accept loop: one stuck unauthenticated connection
            // (token is only checked after the read) must not stall
            // legitimate forwarding past the secondary's ack timeout.
            // Delivery itself stays serialized on dispatchExecutor.
            connectionExecutor.execute {
                runCatching { handleConnection(socket, token) }
                runCatching { socket.close() }
            }
        }
    }

    private fun handleConnection(socket: Socket, token: String) {
        socket.soTimeout = PRIMARY_READ_TIMEOUT_MS
        val payload = socket.getInputStream().readNBytes(MAX_MESSAGE_BYTES + 1)
        if (payload.size > MAX_MESSAGE_BYTES) return
        val urls = decodeForwardMessage(payload, token) ?: return
        deliver(urls)
        socket.getOutputStream().apply {
            write("OK\n".toByteArray(Charsets.UTF_8))
            flush()
        }
    }

    private fun deliver(urls: List<String>) {
        val handler = synchronized(stateLock) {
            val current = forwardedLaunchHandler
            if (current == null) pendingLaunches.addLast(urls)
            current
        }
        if (handler != null) dispatch(handler, urls)
    }

    private fun dispatch(handler: (List<String>) -> Unit, urls: List<String>) {
        dispatchExecutor.execute {
            runCatching { handler(urls) }
                .onFailure { System.err.println("Nuvio: forwarded launch handling failed: $it") }
        }
    }

    private fun readEndpoint(lockFile: Path): Endpoint? = runCatching {
        if (Files.size(lockFile) > MAX_HEADER_BYTES) return@runCatching null
        decodeEndpointHeader(String(Files.readAllBytes(lockFile), Charsets.UTF_8))
    }.getOrNull()

    private fun forward(endpoint: Endpoint, urls: List<String>): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(
                InetSocketAddress(InetAddress.getByName(endpoint.address), endpoint.port),
                CONNECT_TIMEOUT_MS,
            )
            socket.soTimeout = ACK_TIMEOUT_MS
            socket.getOutputStream().apply {
                write(encodeForwardMessage(endpoint.token, urls))
                flush()
            }
            socket.shutdownOutput()
            val ack = socket.getInputStream().readNBytes(16)
            String(ack, Charsets.UTF_8).trim() == "OK"
        }
    }.getOrDefault(false)

    internal data class Endpoint(val port: Int, val token: String, val address: String)

    internal fun encodeEndpointHeader(port: Int, token: String, address: String): String =
        "$HEADER_MAGIC\n$port\n$token\n${ProcessHandle.current().pid()}\n$address\n"

    internal fun decodeEndpointHeader(header: String): Endpoint? {
        val lines = header.split('\n')
        if (lines.size < 3 || lines[0].trim() != HEADER_MAGIC) return null
        val port = lines[1].trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val token = lines[2].trim().takeIf { it.length == TOKEN_BYTES * 2 } ?: return null
        // Only ever connect to a loopback literal from the header, never
        // to an arbitrary address a tampered file might name.
        val address = lines.getOrNull(4)?.trim()
            ?.takeIf { it == "::1" || it == "127.0.0.1" }
            ?: "127.0.0.1"
        return Endpoint(port, token, address)
    }

    internal fun encodeForwardMessage(token: String, urls: List<String>): ByteArray =
        buildString {
            append(token).append('\n')
            append(urls.size).append('\n')
            urls.forEach { append(it).append('\n') }
        }.toByteArray(Charsets.UTF_8)

    /**
     * Parses one forwarded-launch message, or null if it is not exactly a
     * token-authenticated list of app URLs. An empty URL list is a plain
     * relaunch ("surface yourself").
     */
    internal fun decodeForwardMessage(payload: ByteArray, expectedToken: String): List<String>? {
        val lines = String(payload, Charsets.UTF_8).split('\n')
        if (lines.size < 2) return null
        val tokenMatches = MessageDigest.isEqual(
            lines[0].trim().toByteArray(Charsets.UTF_8),
            expectedToken.toByteArray(Charsets.UTF_8),
        )
        if (!tokenMatches) return null
        val count = lines[1].trim().toIntOrNull()
            ?.takeIf { it in 0..MAX_FORWARDED_URLS } ?: return null
        val urls = lines.drop(2).take(count).map(String::trim)
        if (urls.size != count) return null
        // Token-authenticated already: drop individual oversize/invalid
        // URLs instead of rejecting the whole launch (which used to
        // convert into a duplicate instance).
        return urls.filter { it.length <= MAX_URL_LENGTH && isDesktopAppUrl(it) }
    }

    /**
     * Mirrors `DesktopStorage.resolveCacheDir()` (kept in sync manually;
     * that file is outside this change's scope). See the class doc for why
     * the local cache directory, not app-data.
     */
    internal fun resolveInstanceLockDir(): Path {
        val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        val userHome = Paths.get(System.getProperty("user.home").orEmpty())
        return when {
            osName.contains("mac") -> userHome.resolve("Library/Caches/Nuvio")
            osName.contains("win") -> {
                val localAppData = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
                (localAppData?.let(Paths::get) ?: userHome.resolve("AppData/Local"))
                    .resolve("Nuvio/Cache")
            }
            else -> {
                val xdgCache = System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() }
                (xdgCache?.let(Paths::get) ?: userHome.resolve(".cache")).resolve("nuvio")
            }
        }
    }
}
