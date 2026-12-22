package com.nuvio.app.features.discordrpc

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.Closeable
import java.io.EOFException
import java.io.RandomAccessFile
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private const val OpcodeHandshake = 0
private const val OpcodeFrame = 1

private val discordIpcJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = true
}

@Serializable
private data class HandshakePayload(
    val v: Int,
    @SerialName("client_id") val clientId: String,
)

@Serializable
private data class SetActivityArgs(
    val pid: Int,
    val activity: DiscordActivity?,
)

@Serializable
private data class SetActivityCommand(
    val cmd: String,
    val nonce: String,
    val args: SetActivityArgs,
)

internal interface DiscordPipe : Closeable {
    fun write(bytes: ByteArray)
    fun readFully(buffer: ByteArray)
}

private class WindowsNamedPipe(private val file: RandomAccessFile) : DiscordPipe {
    override fun write(bytes: ByteArray) = file.write(bytes)
    override fun readFully(buffer: ByteArray) = file.readFully(buffer)
    override fun close() = file.close()
}

private class UnixSocketPipe(private val channel: SocketChannel) : DiscordPipe {
    override fun write(bytes: ByteArray) {
        val buffer = ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) channel.write(buffer)
    }

    override fun readFully(buffer: ByteArray) {
        val target = ByteBuffer.wrap(buffer)
        while (target.hasRemaining()) {
            if (channel.read(target) < 0) throw EOFException("discord ipc socket closed")
        }
    }

    override fun close() = channel.close()
}

private fun openWindowsPipe(): DiscordPipe? {
    for (i in 0..9) {
        val file = runCatching { RandomAccessFile("\\\\.\\pipe\\discord-ipc-$i", "rw") }.getOrNull()
        if (file != null) return WindowsNamedPipe(file)
    }
    return null
}

private fun openUnixSocket(): DiscordPipe? {
    val xdgRuntimeDir = System.getenv("XDG_RUNTIME_DIR")
    // No world-writable fallbacks (/tmp, /var/run): any local process
    // could pre-create discord-ipc-0 there and receive the presence
    // payload, since the READY handshake does not authenticate Discord.
    // XDG_RUNTIME_DIR is per-user (0700); TMPDIR on macOS is the per-user
    // /var/folders sandbox dir Discord actually uses there. The owner
    // check below is defence in depth for a misconfigured TMPDIR.
    val candidateDirs = listOfNotNull(
        xdgRuntimeDir,
        // Flatpak/snap Discord expose the socket under their app sandbox
        // dir, not the runtime root -- without these, presence silently
        // never connects for those installs.
        xdgRuntimeDir?.let { "$it/app/com.discordapp.Discord" },
        xdgRuntimeDir?.let { "$it/snap.discord" },
        System.getenv("TMPDIR"),
    )
    for (dir in candidateDirs) {
        for (i in 0..9) {
            val path = Path.of(dir, "discord-ipc-$i")
            if (!Files.exists(path) || !isOwnedByCurrentUser(path)) continue
            val channel = runCatching {
                SocketChannel.open(StandardProtocolFamily.UNIX).apply {
                    connect(UnixDomainSocketAddress.of(path))
                }
            }.getOrNull()
            if (channel != null) return UnixSocketPipe(channel)
        }
    }
    return null
}

private fun isOwnedByCurrentUser(path: Path): Boolean = runCatching {
    Files.getOwner(path).name == System.getProperty("user.name")
}.getOrDefault(false)

private fun openTransport(): DiscordPipe? {
    val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
    return if (osName.contains("win")) openWindowsPipe() else openUnixSocket()
}

private fun writeFrame(pipe: DiscordPipe, opcode: Int, payload: String) {
    val payloadBytes = payload.toByteArray(Charsets.UTF_8)
    val header = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
    header.putInt(opcode)
    header.putInt(payloadBytes.size)
    pipe.write(header.array())
    pipe.write(payloadBytes)
}

private fun readFrame(pipe: DiscordPipe): Pair<Int, String> {
    val headerBytes = ByteArray(8)
    pipe.readFully(headerBytes)
    val header = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
    val opcode = header.int
    val length = header.int
    require(length in 0..1_048_576) { "unreasonable discord ipc frame length: $length" }
    val payloadBytes = ByteArray(length)
    if (length > 0) pipe.readFully(payloadBytes)
    return opcode to payloadBytes.toString(Charsets.UTF_8)
}

internal enum class SetActivityResult { Applied, Rejected, Disconnected }

// Local IPC answers in milliseconds when Discord is healthy; anything slower
// is a wedged pipe, not a slow one.
internal const val DiscordIpcIoTimeoutMs = 5_000L

internal class DiscordIpcClient(
    private val clientId: String,
    private val transportFactory: () -> DiscordPipe? = ::openTransport,
    private val ioTimeoutMs: Long = DiscordIpcIoTimeoutMs,
) {
    private val log = Logger.withTag("DiscordIpcClient")
    private val pid = ProcessHandle.current().pid().toInt()
    private var pipe: DiscordPipe? = null

    // Serializes connect/setActivity/disconnect so rapid enable/disable or a
    // shutdown clear can never write frames to the pipe concurrently with an
    // in-flight publish. Every holder is bounded by the IO timeout below, so
    // waiters cannot park forever behind a wedged pipe.
    private val pipeMutex = Mutex()

    /**
     * Runs blocking pipe IO with a hard deadline. Cancellation alone cannot
     * interrupt a parked readFully/SocketChannel.read, so on timeout the
     * watchdog closes the pipe (which unblocks the reader) and the caller
     * stops waiting even if the detached IO thread is still parked in the
     * transport open. A late-opened pipe is closed via [timedOut] instead of
     * leaking or being used after the caller gave up. Returns null on
     * timeout; block exceptions propagate.
     */
    private suspend fun <T> withIoTimeout(
        pipeRef: AtomicReference<DiscordPipe?>,
        timeoutMs: Long,
        block: (timedOut: AtomicBoolean) -> T,
    ): T? {
        val timedOut = AtomicBoolean(false)
        val watchdog = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            delay(timeoutMs)
            timedOut.set(true)
            runCatching { pipeRef.get()?.close() }
        }
        // Detached on purpose: a wedged blocking read must not hold the
        // caller (or structured concurrency) hostage past the deadline. It
        // only ever touches the pipe captured in pipeRef, which the watchdog
        // has closed, so it cannot corrupt a later connection.
        val deferred = CoroutineScope(SupervisorJob() + Dispatchers.IO).async {
            runCatching { block(timedOut) }
        }
        try {
            val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
            if (result == null) {
                timedOut.set(true)
                runCatching { pipeRef.get()?.close() }
                return null
            }
            return result.getOrThrow()
        } finally {
            watchdog.cancel()
        }
    }

    suspend fun connect(): Boolean = pipeMutex.withLock {
        if (pipe != null) return@withLock true
        val openedRef = AtomicReference<DiscordPipe?>(null)
        try {
            val opened = withIoTimeout(openedRef, ioTimeoutMs) { timedOut ->
                val candidate = transportFactory()
                    ?: return@withIoTimeout null
                openedRef.set(candidate)
                if (timedOut.get()) {
                    runCatching { candidate.close() }
                    return@withIoTimeout null
                }
                writeFrame(candidate, OpcodeHandshake, discordIpcJson.encodeToString(HandshakePayload(v = 1, clientId = clientId)))
                val (opcode, payload) = readFrame(candidate)
                val evt = discordIpcJson.parseToJsonElement(payload).jsonObject["evt"]?.jsonPrimitive?.contentOrNull
                check(opcode == OpcodeFrame && evt == "READY") { "unexpected handshake response: opcode=$opcode evt=$evt" }
                candidate
            }
            if (opened == null) {
                // Null with no pipe opened is just "Discord not running"
                // (the reconnect loop retries); only log an actual wedge.
                if (openedRef.get() != null) log.d { "handshake timed out" }
                runCatching { openedRef.get()?.close() }
                return@withLock false
            }
            pipe = opened
            true
        } catch (e: CancellationException) {
            runCatching { openedRef.get()?.close() }
            throw e
        } catch (e: Exception) {
            log.d { "handshake failed: ${e.message}" }
            runCatching { openedRef.get()?.close() }
            false
        }
    }

    suspend fun setActivity(
        activity: DiscordActivity?,
        timeoutMs: Long = ioTimeoutMs,
    ): SetActivityResult = pipeMutex.withLock {
        val currentPipe = pipe ?: return@withLock SetActivityResult.Disconnected
        try {
            val result = withIoTimeout(AtomicReference(currentPipe), timeoutMs) { _ ->
                val command = SetActivityCommand(
                    cmd = "SET_ACTIVITY",
                    nonce = UUID.randomUUID().toString(),
                    args = SetActivityArgs(pid = pid, activity = activity),
                )
                val encodedCommand = discordIpcJson.encodeToString(command)
                writeFrame(currentPipe, OpcodeFrame, encodedCommand)
                val (responseOpcode, responsePayload) = readFrame(currentPipe)
                val response = discordIpcJson.parseToJsonElement(responsePayload).jsonObject
                val responseCommand = response["cmd"]?.jsonPrimitive?.contentOrNull
                val responseEvent = response["evt"]?.jsonPrimitive?.contentOrNull
                val responseNonce = response["nonce"]?.jsonPrimitive?.contentOrNull
                check(responseOpcode == OpcodeFrame) { "unexpected Discord response opcode=$responseOpcode" }
                check(responseCommand == "SET_ACTIVITY" && responseNonce == command.nonce) {
                    "unexpected Discord response cmd=$responseCommand evt=$responseEvent nonce=$responseNonce"
                }
                // Discord answers an activity it refuses (a field too long, an unaccepted key, ...) with
                // evt=ERROR on the same nonce and keeps showing the previous activity, so this is not a success.
                if (responseEvent == "ERROR") {
                    val message = response["data"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                    log.w { "Discord rejected the activity: $message" }
                    SetActivityResult.Rejected
                } else {
                    SetActivityResult.Applied
                }
            }
            if (result == null) {
                // Wedged pipe: watchdog already closed it. Drop it so the
                // reconnect loop opens a fresh connection instead of
                // freezing presence until restart.
                log.d { "setActivity timed out after ${timeoutMs}ms" }
                disconnectLocked()
                SetActivityResult.Disconnected
            } else {
                result
            }
        } catch (e: CancellationException) {
            disconnectLocked()
            throw e
        } catch (e: Exception) {
            log.d { "setActivity failed: ${e.message}" }
            disconnectLocked()
            SetActivityResult.Disconnected
        }
    }

    suspend fun disconnect() {
        pipeMutex.withLock { disconnectLocked() }
    }

    private fun disconnectLocked() {
        runCatching { pipe?.close() }
        pipe = null
    }
}
