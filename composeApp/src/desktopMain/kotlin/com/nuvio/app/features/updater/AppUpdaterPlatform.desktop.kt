package com.nuvio.app.features.updater

import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.core.network.NuvioDns
import com.nuvio.app.core.storage.DesktopStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.updates_download_failed_http
import nuvio.composeapp.generated.resources.updates_downloaded_file_missing
import nuvio.composeapp.generated.resources.updates_empty_download_body
import nuvio.composeapp.generated.resources.updates_integrity_failed
import nuvio.composeapp.generated.resources.updates_untrusted_url
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jetbrains.compose.resources.getString
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.createDirectories
import kotlin.system.exitProcess

private const val desktopUpdaterPreferencesName = "nuvio_updater"
private const val ignoredTagKey = "ignored_release_tag"
private const val updateChannelKey = "update_channel"
private const val lastUpdateCheckKey = "last_update_check_epoch_ms"
private const val linuxInstallMethodKey = "linux_install_method"

// OkHttp (not java.net.http) so update downloads use the same DNS as the
// rest of the app: system by default, DNS-over-HTTPS when enabled.
// followSslRedirects=false blocks https->http downgrade redirects; the
// initial and final URLs are additionally allowlist-checked below.
private val desktopUpdaterHttpClient: OkHttpClient = OkHttpClient.Builder()
    .dns(NuvioDns)
    .connectTimeout(30, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .writeTimeout(60, TimeUnit.SECONDS)
    .followRedirects(true)
    .followSslRedirects(false)
    .build()

private val installableExtensions = setOf("msi", "exe", "dmg", "pkg", "deb", "rpm", "appimage")

actual object AppUpdaterPlatform {
    private val currentOs: DesktopUpdaterOs = DesktopUpdaterOs.current()
    private val store = DesktopStorage.store(desktopUpdaterPreferencesName)
    actual val isDebugBuild: Boolean = false
    actual val hasSingleUpdateChannel: Boolean = true

    // Linux ships four package formats and the running app is the only place
    // that can tell which one it was installed from, so the format is resolved
    // once and then drives both the asset choice and the install command.
    // Never probe with subprocesses on the calling (composition) thread:
    // rpm/dpkg queries can block for seconds. Cheap env/file checks and the
    // persisted result resolve synchronously; the package query runs once
    // on a background thread and is cached in prefs for later launches.
    // Until it lands the method is UNKNOWN, whose selector still offers the
    // .deb/.AppImage fallback list.
    @Volatile
    private var resolvedLinuxInstallMethod: LinuxInstallMethod? =
        if (currentOs == DesktopUpdaterOs.LINUX) {
            cheapLinuxInstallMethod()
                ?: store.getString(linuxInstallMethodKey)
                    ?.let { runCatching { LinuxInstallMethod.valueOf(it) }.getOrNull() }
                    // A persisted UNKNOWN (older builds) must not stick
                    // forever after a packaged install: re-probe instead.
                    ?.takeIf { it != LinuxInstallMethod.UNKNOWN }
        } else {
            LinuxInstallMethod.UNKNOWN
        }

    private val linuxProbeLock = Any()

    private val linuxInstallMethod: LinuxInstallMethod
        get() {
            resolvedLinuxInstallMethod?.let { return it }
            // Claim the slot atomically: unsynchronized, concurrent first
            // getters could each spawn a probe thread (rpm/dpkg storms).
            synchronized(linuxProbeLock) {
                resolvedLinuxInstallMethod?.let { return it }
                resolvedLinuxInstallMethod = LinuxInstallMethod.UNKNOWN
            }
            thread(name = "nuvio-linux-install-probe", isDaemon = true) {
                val detected = detectLinuxInstallMethod()
                resolvedLinuxInstallMethod = detected
                // Never persist UNKNOWN: it would pin the fallback
                // selector on every later launch even once packaged.
                if (detected != LinuxInstallMethod.UNKNOWN) {
                    runCatching { store.putString(linuxInstallMethodKey, detected.name) }
                }
            }
            return LinuxInstallMethod.UNKNOWN
        }

    // A Flatpak cannot install anything for itself: the sandbox has no write
    // access to /app and the manifest grants no talk-name for the host Flatpak
    // service, so the update belongs to the user's store, not to this dialog.
    actual val isSupported: Boolean
        get() = currentOs != DesktopUpdaterOs.UNKNOWN && linuxInstallMethod != LinuxInstallMethod.FLATPAK

    actual val releaseSource: AppUpdateReleaseSource = AppUpdateReleaseSource(
        owner = "NuvioMedia",
        repo = "NuvioDesktop",
        channelBranch = null,
        includePrereleases = true,
        userAgent = "NuvioDesktop",
    )

    actual val assetSelector: AppUpdateAssetSelector
        get() = currentOs.assetSelector(linuxInstallMethod)

    actual val currentVersionName: String = AppVersionConfig.DESKTOP_VERSION_NAME

    actual fun getSupportedAbis(): List<String> = emptyList()

    actual fun getIgnoredTag(): String? = store.getString(ignoredTagKey)

    actual fun setIgnoredTag(tag: String?) {
        store.putString(ignoredTagKey, tag)
    }

    actual fun getUpdateChannel(): String? = store.getString(updateChannelKey)

    actual fun setUpdateChannel(channel: String) {
        store.putString(updateChannelKey, channel)
    }

    actual fun getLastUpdateCheckEpochMs(): Long? =
        store.getString(lastUpdateCheckKey)?.toLongOrNull()

    actual fun setLastUpdateCheckEpochMs(epochMs: Long) {
        store.putString(lastUpdateCheckKey, epochMs.toString())
    }

    actual fun deleteDownloadedUpdate(path: String) {
        // Defense in depth: only ever delete inside the updates directory.
        val file = confinedUpdateFile(path) ?: return
        if (verifiedUpdatePath == file.canonicalPath) {
            verifiedUpdatePath = null
            verifiedUpdateDigestSha256 = null
        }
        file.delete()
    }

    /** Canonical file under updatesDir() with an installable extension, or null. */
    private fun confinedUpdateFile(path: String): File? {
        val dir = updatesDir().canonicalFile
        val file = File(path).canonicalFile
        if (file.parentFile != dir) return null
        if (file.extension.lowercase(Locale.ROOT) !in installableExtensions) return null
        return file
    }

    // What downloadUpdateAsset verified, bound to the exact file it
    // returned. installDownloadedUpdate re-hashes against this so a file
    // swapped/truncated between download and install (TOCTOU) -- or a
    // path that never went through verification at all -- is refused.
    @Volatile
    private var verifiedUpdatePath: String? = null
    @Volatile
    private var verifiedUpdateSizeBytes: Long = -1L
    @Volatile
    private var verifiedUpdateDigestSha256: String? = null

    actual suspend fun downloadUpdateAsset(
        assetUrl: String,
        assetName: String,
        expectedSizeBytes: Long?,
        expectedDigestSha256: String?,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ): Result<String> = withContext(Dispatchers.IO) {
        // Integrity gate, fail closed: the returned file is executed /
        // handed to an installer, so anything unverifiable is refused --
        // non-HTTPS/non-GitHub URL, absent or malformed published SHA-256
        // digest, or absent/implausible size. GitHub publishes size and
        // digest for release assets; a response without them is not a
        // release this updater will install (no HTTPS-only fallback).
        val source = AppUpdaterPlatform.releaseSource
        if (!UpdateAssetUrlValidator.isTrustedDownloadUrl(assetUrl, source.owner, source.repo) ||
            expectedDigestSha256.isNullOrBlank() ||
            expectedSizeBytes == null || expectedSizeBytes <= 0L ||
            expectedSizeBytes > maxUpdateDownloadBytes
        ) {
            return@withContext Result.failure(
                IllegalStateException(runBlocking { getString(Res.string.updates_untrusted_url) }),
            )
        }
        verifiedUpdatePath = null
        verifiedUpdateDigestSha256 = null
        // Gate above guarantees both; bind non-null locals for the rest.
        val requiredSizeBytes = expectedSizeBytes!!
        val requiredDigestSha256 = expectedDigestSha256!!
        clearDir(updatesDir())
        val safeName = assetName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val destination = File(updatesDir(), safeName)
        val tempFile = File(updatesDir(), "$safeName.part")
        val request = Request.Builder().url(assetUrl).get().build()
        val call = desktopUpdaterHttpClient.newCall(request)
        // Overall deadline scaled to size: the per-read timeout alone lets
        // a slow-drip body (a chunk just under every read timeout) hold
        // the download -- and the banner -- indefinitely.
        call.timeout().timeout(
            updateDownloadCallTimeoutMs(requiredSizeBytes),
            TimeUnit.MILLISECONDS,
        )
        // Real cancellation: closing the call interrupts the blocking read
        // instead of waiting for the next chunk (or forever on a stall;
        // the 60 s read timeout is the stall watchdog).
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) call.cancel()
        }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    error(runBlocking { getString(Res.string.updates_download_failed_http, response.code) })
                }
                if (!UpdateAssetUrlValidator.isTrustedDownloadUrl(response.request.url.toString(), source.owner, source.repo)) {
                    error(runBlocking { getString(Res.string.updates_untrusted_url) })
                }
                val body = response.body
                    ?: error(runBlocking { getString(Res.string.updates_empty_download_body) })
                val contentLength = body.contentLength().takeIf { it > 0L }
                // Size is required metadata (gate above), so the ceiling
                // is exact, not an unknown-size allowance.
                val totalBytes = requiredSizeBytes
                // Hard ceiling enforced *during* the read: a chunked or
                // lying-length body must not fill the disk before the
                // post-download size check gets a chance to fire.
                val maxDownloadBytes = requiredSizeBytes
                val digest = MessageDigest.getInstance("SHA-256")
                var downloadedBytes = 0L
                var lastProgressAtMs = 0L
                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            if (downloadedBytes + read > maxDownloadBytes) {
                                error(runBlocking { getString(Res.string.updates_integrity_failed) })
                            }
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloadedBytes += read.toLong()
                            val nowMs = System.nanoTime() / 1_000_000L
                            if (nowMs - lastProgressAtMs >= 100L ||
                                downloadedBytes >= totalBytes
                            ) {
                                lastProgressAtMs = nowMs
                                onProgress(downloadedBytes, totalBytes)
                            }
                        }
                        output.flush()
                        output.fd.sync()
                    }
                }
                val sizeMismatch = (contentLength != null && downloadedBytes != contentLength) ||
                    downloadedBytes != requiredSizeBytes
                val actualDigest = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
                val digestMismatch =
                    !actualDigest.equals(requiredDigestSha256, ignoreCase = true)
                if (sizeMismatch || digestMismatch) {
                    error(runBlocking { getString(Res.string.updates_integrity_failed) })
                }
            }
            if (!tempFile.renameTo(destination)) {
                tempFile.copyTo(destination, overwrite = true)
                tempFile.delete()
            }
            verifiedUpdatePath = destination.canonicalPath
            verifiedUpdateSizeBytes = requiredSizeBytes
            verifiedUpdateDigestSha256 = requiredDigestSha256
            Result.success(destination.absolutePath)
        } catch (error: CancellationException) {
            tempFile.delete()
            throw error
        } catch (error: Exception) {
            tempFile.delete()
            if (call.isCanceled()) throw CancellationException("Update download cancelled")
            Result.failure(error)
        } finally {
            cancelHandle?.dispose()
        }
    }

    actual fun canInstallDownloadedUpdate(): Boolean = true

    actual fun openInstallPermissionSettings() = Unit

    actual fun installDownloadedUpdate(path: String): Result<Unit> = runCatching {
        // Only execute files we downloaded into updatesDir() with a known
        // installer extension — never an arbitrary caller-supplied path.
        val updateFile = confinedUpdateFile(path)
            ?: error(runBlocking { getString(Res.string.updates_downloaded_file_missing) })
        check(updateFile.exists()) { runBlocking { getString(Res.string.updates_downloaded_file_missing) } }
        // Re-verify immediately before launch: the digest was checked at
        // download time, but the file sat in a user-writable directory
        // since. No verification record (never downloaded this session,
        // or deleted since) fails closed too.
        if (!isVerifiedUpdateFile(updateFile)) {
            error(runBlocking { getString(Res.string.updates_integrity_failed) })
        }

        launchInstaller(updateFile)
        scheduleAppExit()
    }

    private fun isVerifiedUpdateFile(file: File): Boolean {
        val expectedDigest = verifiedUpdateDigestSha256 ?: return false
        if (verifiedUpdatePath != file.canonicalPath) return false
        if (file.length() != verifiedUpdateSizeBytes) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
        return actual.equals(expectedDigest, ignoreCase = true)
    }

    private fun updatesDir(): File =
        File(DesktopStorage.rootDir.resolve("updates").also { it.createDirectories() }.toUri())

    private fun clearDir(dirPath: File) {
        if (dirPath.exists() and dirPath.isDirectory) {
            dirPath.listFiles()?.forEach { file ->
                // Never descend through a planted symlink/junction.
                if (Files.isSymbolicLink(file.toPath())) {
                    file.delete()
                } else {
                    file.deleteRecursively()
                }
            }
        }
    }

    private fun launchInstaller(updateFile: File) {
        val command = when (currentOs) {
            DesktopUpdaterOs.WINDOWS -> windowsInstallerCommand(updateFile)
            DesktopUpdaterOs.MACOS -> listOf("open", updateFile.absolutePath)
            DesktopUpdaterOs.LINUX -> linuxInstallerCommand(
                method = linuxInstallMethod,
                updateFile = updateFile,
                appImagePath = System.getenv(appImageEnvName),
                currentPid = ProcessHandle.current().pid(),
            )
            DesktopUpdaterOs.UNKNOWN -> error("Desktop updates are not supported on this operating system.")
        }
        ProcessBuilder(command).start()
    }

    private fun scheduleAppExit() {
        thread(name = "nuvio-updater-exit", isDaemon = true) {
            Thread.sleep(500)
            exitProcess(0)
        }
    }
}

private enum class DesktopUpdaterOs {
    WINDOWS,
    MACOS,
    LINUX,
    UNKNOWN;

    fun assetSelector(linuxInstallMethod: LinuxInstallMethod): AppUpdateAssetSelector {
        // Arch and OS are separate axes: arch ranks (preferred), OS is a
        // fallback rank, and a *wrong* OS/arch token excludes the asset
        // outright -- previously "linux-x64.msi" outranked
        // "windows-universal.msi" on Windows x64 (arch token first), and
        // a sole arm64 installer was offered to x64.
        val archFragments = desktopArchitectureFragments()
        val wrongArch = listOf("arm64", "aarch64", "x64", "x86_64", "amd64", "x86", "i386", "i686")
            .filter { it !in archFragments }
        return when (this) {
            WINDOWS -> AppUpdateAssetSelector(
                fileExtensions = listOf(".msi", ".exe"),
                preferredNameFragments = archFragments,
                fallbackNameFragments = listOf("windows", "win", "universal", "all"),
                excludedNameFragments = listOf("linux", "macos", "mac", "darwin"),
                excludedArchNameFragments = wrongArch,
            )
            MACOS -> AppUpdateAssetSelector(
                fileExtensions = listOf(".dmg", ".pkg"),
                preferredNameFragments = archFragments,
                fallbackNameFragments = listOf("macos", "mac", "darwin", "universal", "all"),
                excludedNameFragments = listOf("linux", "windows", "win"),
                excludedArchNameFragments = wrongArch,
            )
            LINUX -> AppUpdateAssetSelector(
                fileExtensions = linuxUpdateFileExtensions(linuxInstallMethod),
                preferredNameFragments = archFragments,
                fallbackNameFragments = listOf("linux", "universal", "all"),
                excludedNameFragments = listOf("windows", "win", "macos", "mac", "darwin"),
                excludedArchNameFragments = wrongArch,
            )
            UNKNOWN -> AppUpdateAssetSelector(fileExtensions = emptyList())
        }
    }

    companion object {
        fun current(): DesktopUpdaterOs {
            val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
            return when {
                osName.contains("win") -> WINDOWS
                osName.contains("mac") -> MACOS
                osName.contains("linux") -> LINUX
                else -> UNKNOWN
            }
        }
    }
}

private fun desktopArchitectureFragments(): List<String> {
    val arch = System.getProperty("os.arch").orEmpty().lowercase(Locale.ROOT)
    return when {
        arch == "aarch64" || arch == "arm64" -> listOf("arm64", "aarch64")
        arch == "x86" || arch == "i386" || arch == "i686" -> listOf("x86", "i386", "i686")
        arch.contains("64") -> listOf("x64", "x86_64", "amd64")
        else -> emptyList()
    }
}

internal fun windowsInstallerCommand(updateFile: File): List<String> {
    if (!updateFile.extension.equals("msi", ignoreCase = true)) {
        return listOf(updateFile.absolutePath)
    }

    return listOf("msiexec", "/i", updateFile.absolutePath)
}

internal enum class LinuxInstallMethod {
    APP_IMAGE,
    FLATPAK,
    RPM,
    DEB,
    UNKNOWN,
}

internal const val appImageEnvName = "APPIMAGE"
private const val flatpakIdEnvName = "FLATPAK_ID"
private const val flatpakInfoPath = "/.flatpak-info"
private const val jpackageAppPathProperty = "jpackage.app-path"
private const val javaExecutableName = "java"
private const val packageQueryTimeoutSeconds = 3L
private const val appImageExitWaitTicks = 100

// A release carries every Linux format at once, so the extension list has to be
// the one the running install can actually consume. An unresolved install keeps
// the previous list, leaving source and tarball builds no worse off than before.
internal fun linuxUpdateFileExtensions(method: LinuxInstallMethod): List<String> = when (method) {
    LinuxInstallMethod.APP_IMAGE -> listOf(".AppImage")
    LinuxInstallMethod.RPM -> listOf(".rpm")
    LinuxInstallMethod.DEB -> listOf(".deb")
    LinuxInstallMethod.FLATPAK -> emptyList()
    LinuxInstallMethod.UNKNOWN -> listOf(".deb", ".AppImage")
}

internal fun resolveLinuxInstallMethod(
    appImagePath: String?,
    appImageExists: Boolean,
    flatpakId: String?,
    flatpakInfoExists: Boolean,
    launcherPath: String?,
    isOwnedByRpm: (String) -> Boolean,
    isOwnedByDpkg: (String) -> Boolean,
): LinuxInstallMethod {
    if (!appImagePath.isNullOrBlank() && appImageExists) return LinuxInstallMethod.APP_IMAGE
    if (!flatpakId.isNullOrBlank() || flatpakInfoExists) return LinuxInstallMethod.FLATPAK

    val path = launcherPath?.takeIf { it.isNotBlank() } ?: return LinuxInstallMethod.UNKNOWN
    if (isOwnedByRpm(path)) return LinuxInstallMethod.RPM
    if (isOwnedByDpkg(path)) return LinuxInstallMethod.DEB
    return LinuxInstallMethod.UNKNOWN
}

/** Env/file-only resolution (no subprocesses); null when a package query is needed. */
private fun cheapLinuxInstallMethod(): LinuxInstallMethod? {
    val appImagePath = System.getenv(appImageEnvName)
    if (!appImagePath.isNullOrBlank() && File(appImagePath).exists()) {
        return LinuxInstallMethod.APP_IMAGE
    }
    if (!System.getenv(flatpakIdEnvName).isNullOrBlank() || File(flatpakInfoPath).exists()) {
        return LinuxInstallMethod.FLATPAK
    }
    return null
}

private fun detectLinuxInstallMethod(): LinuxInstallMethod {
    val appImagePath = System.getenv(appImageEnvName)
    return resolveLinuxInstallMethod(
        appImagePath = appImagePath,
        appImageExists = !appImagePath.isNullOrBlank() && File(appImagePath).exists(),
        flatpakId = System.getenv(flatpakIdEnvName),
        flatpakInfoExists = File(flatpakInfoPath).exists(),
        launcherPath = linuxLauncherPath(),
        isOwnedByRpm = { path -> packageQuerySucceeds(listOf("rpm", "-qf", path)) },
        isOwnedByDpkg = { path -> packageQuerySucceeds(listOf("dpkg", "-S", path)) },
    )
}

private fun linuxLauncherPath(): String? = linuxLauncherPathFrom(
    jpackageAppPath = System.getProperty(jpackageAppPathProperty),
    processCommand = ProcessHandle.current().info().command().orElse(null),
)

// jpackage records the launcher it started, which is the only path that belongs
// to this app's package. Without it the process command is the JVM itself, and
// the JVM belongs to the distribution's own java package -- asking rpm or dpkg
// who owns that would report a packaged install that is not Nuvio, so a source
// or tarball run is left unresolved instead.
internal fun linuxLauncherPathFrom(
    jpackageAppPath: String?,
    processCommand: String?,
): String? {
    jpackageAppPath?.takeIf { it.isNotBlank() }?.let { return it }

    return processCommand?.takeIf { it.isNotBlank() && File(it).name != javaExecutableName }
}

private fun packageQuerySucceeds(command: List<String>): Boolean = runCatching {
    val process = ProcessBuilder(command)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    if (!process.waitFor(packageQueryTimeoutSeconds, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        return@runCatching false
    }
    process.exitValue() == 0
}.getOrDefault(false)

internal fun linuxInstallerCommand(
    method: LinuxInstallMethod,
    updateFile: File,
    appImagePath: String?,
    currentPid: Long,
): List<String> {
    if (method == LinuxInstallMethod.APP_IMAGE && !appImagePath.isNullOrBlank()) {
        return listOf("sh", "-c", appImageReplaceScript(updateFile.absolutePath, appImagePath, currentPid))
    }

    return listOf("xdg-open", updateFile.absolutePath)
}

// An AppImage has no installer: updating one means replacing the file that is
// running. The copy waits for this process to exit first, both because the
// running image is still mounted from that file and because a half-written one
// would leave nothing to start. When the image sits somewhere this user cannot
// write, the download is handed to the desktop rather than failing in silence.
internal fun appImageReplaceScript(
    downloadedPath: String,
    appImagePath: String,
    currentPid: Long,
): String {
    val downloaded = singleQuote(downloadedPath)
    val target = singleQuote(appImagePath)
    val backup = singleQuote("$appImagePath.bak")
    return buildString {
        append("i=0; ")
        append("while [ \$i -lt $appImageExitWaitTicks ] && kill -0 $currentPid 2>/dev/null; do ")
        append("sleep 0.1; i=\$((i+1)); ")
        append("done; ")
        // Keep a backup until the new image is in place; restore it only
        // if the backup copy actually succeeded (a stale .bak from an
        // earlier update must never be "restored" over a newer install),
        // and remove it once the new image is in place. If exec fails,
        // fall through to handing the download to the desktop.
        append("have_backup=0; cp -f -- $target $backup 2>/dev/null && have_backup=1; ")
        append("if cp -f -- $downloaded $target; then ")
        append("chmod +x -- $target; rm -f -- $downloaded $backup; exec $target; xdg-open $downloaded; ")
        append("else [ \$have_backup -eq 1 ] && cp -f -- $backup $target 2>/dev/null; xdg-open $downloaded; fi")
    }
}

private fun singleQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
