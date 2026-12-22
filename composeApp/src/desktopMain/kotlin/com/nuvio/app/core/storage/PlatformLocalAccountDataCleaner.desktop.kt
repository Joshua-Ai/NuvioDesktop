package com.nuvio.app.core.storage

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Comparator
import java.util.prefs.Preferences

internal actual object PlatformLocalAccountDataCleaner {

    /**
     * Account-derived subtrees of [DesktopStorage.cacheDir]: seek-thumbnail
     * frames, subtitle caches, member assets, profile insight, Sentry and
     * engine/usenet payloads, the AppFileCache tree. These survived sign-out
     * because only `rootDir` was wiped (swarm3 C3). Device-level versioned
     * native payloads (jna, quickjs, native-player-bridge, player-ui,
     * anime4k, nuvio-usenet, the nuvio-engine library) are kept.
     */
    private val accountCacheSubtrees = listOf(
        "nuvio_file_cache",
        "seek-thumbnails",
        "seek-thumbnails-tmp",
        "subtitles",
        "external-subtitles",
        "rtl-subtitles",
        "subtitle-font-active",
        "audiosync",
        "gif-cache",
        "member_profile_backgrounds",
        "member_profile_avatars",
        "profile_insight",
        "sentry",
        // Persisted early-crash buffer: account A's crash must not replay
        // under account B (sentry-final C2). "sentry-opted-out" is
        // deliberately absent: the opt-out is a device setting.
        "sentry-early-crashes.txt",
        "usenet-nzb",
        // P2P engine payload (streamed content); the engine library beside
        // it under nuvio-engine/ is a device-level versioned install.
        "nuvio-engine/payload",
    )

    actual fun wipe() {
        // Per-device subtitle preferences survive an account wipe (Enhanced
        // parity); everything else under the app-data dir is removed.
        val devicePrefsFile = DesktopStorage.rootDir
            .resolve("nuvio_subtitle_device_preferences.properties")
        val preserved = runCatching {
            if (Files.exists(devicePrefsFile)) Files.readAllBytes(devicePrefsFile) else null
        }.getOrNull()
        // Downloads (downloads-final H1): remove unfinished transfers and
        // partials in every profile/location, keep completed files.
        // DesktopStorage.wipe() excludes the default downloads subtree, so
        // completed default-location downloads survive like custom-location
        // ones (Android/iOS parity); records do not survive (encrypted
        // store + key are wiped). Transfers first, while the unfinished
        // records they match partials against still exist; each step is
        // best-effort so a downloads failure never blocks the account wipe.
        runCatching {
            com.nuvio.app.features.downloads.DownloadsPlatformDownloader.clearUnfinishedTransfers()
        }
        runCatching {
            com.nuvio.app.features.downloads.DownloadsStorage.clearUnfinishedDownloads()
        }
        DesktopStorage.wipe()
        if (preserved != null) {
            runCatching {
                Files.createDirectories(DesktopStorage.rootDir)
                Files.write(devicePrefsFile, preserved)
            }
        }
        wipeAccountCaches()
        purgeLegacySupabaseSessions()
    }

    private fun wipeAccountCaches() {
        accountCacheSubtrees.forEach { subtree ->
            deleteRecursively(DesktopStorage.cacheDir.resolve(subtree))
        }
        // Coil disk cache (artwork incl. profile backgrounds) lives in the
        // system temp dir, outside cacheDir.
        runCatching {
            deleteRecursively(
                Paths.get(System.getProperty("java.io.tmpdir"))
                    .resolve("coil3_desktop_image_cache"),
            )
        }
    }

    /**
     * Sessions persisted by auth-kt's default SettingsSessionManager in
     * `java.util.prefs.Preferences.userRoot()` (Windows registry /
     * `~/.java/.userPrefs`) — outside the app-data dir, so the wipe above
     * never touched the plaintext refresh token (swarm3 C1). New sessions
     * live in the encrypted auth store; this only removes legacy entries.
     */
    private fun purgeLegacySupabaseSessions() {
        runCatching {
            val preferences = Preferences.userRoot()
            val legacyKeys = preferences.keys().filter { it.endsWith("-session") }
            if (legacyKeys.isNotEmpty()) {
                legacyKeys.forEach(preferences::remove)
                preferences.flush()
            }
        }
    }

    /** Best-effort recursive delete; symlinks are removed, not followed. */
    private fun deleteRecursively(root: Path) {
        runCatching {
            if (!Files.exists(root) && !Files.isSymbolicLink(root)) return
            if (!Files.isDirectory(root) || Files.isSymbolicLink(root)) {
                Files.deleteIfExists(root)
                return
            }
            Files.walk(root).use { stream ->
                stream
                    .sorted(Comparator.reverseOrder())
                    .forEach { path -> runCatching { Files.deleteIfExists(path) } }
            }
        }
    }
}
