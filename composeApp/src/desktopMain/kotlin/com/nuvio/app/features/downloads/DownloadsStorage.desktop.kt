package com.nuvio.app.features.downloads

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.features.profiles.MAX_PROFILES
import java.io.File

internal actual object DownloadsStorage {
    // Payload key predates the Enhanced port; keep it so existing desktop
    // downloads survive. New keys follow the Enhanced naming.
    private const val payloadKey = "downloads"
    private const val offlineMetadataKey = "downloads_offline_metadata"
    private const val downloadLocationUriKey = "download_location_uri"
    private const val knownDownloadDirsKey = "known_download_dirs"
    private const val corruptPayloadBackupKey = "downloads_corrupt_backup"

    private val store = DesktopStorage.secureStore("nuvio_downloads")

    actual fun loadPayload(): String? =
        store.getString(ProfileScopedKey.of(payloadKey))

    actual fun savePayload(payload: String) {
        quarantineCorruptPayload(ProfileScopedKey.of(payloadKey))
        store.putString(ProfileScopedKey.of(payloadKey), payload)
    }

    /**
     * A corrupt/undecodable payload decodes to empty; the next save
     * would silently overwrite the only copy of the records. Keep the
     * first corrupt copy under a backup key before overwriting
     * (downloads-final2 M10). Completed files on disk are untouched
     * either way.
     */
    @Volatile
    private var lastQuarantineCheckedHash: Int = 0

    private fun quarantineCorruptPayload(key: String) {
        val existing = store.getString(key)?.takeIf { it.isNotBlank() } ?: return
        // Persist runs per progress tick; don't re-parse the whole
        // payload each time when it hasn't changed since the check.
        val hash = existing.hashCode()
        if (hash == lastQuarantineCheckedHash) return
        lastQuarantineCheckedHash = hash
        if (DownloadsCodec.isDecodable(existing)) return
        val backupKey = key.replace(payloadKey, corruptPayloadBackupKey)
        if (store.getString(backupKey).isNullOrBlank()) {
            store.putString(backupKey, existing)
        }
    }

    actual fun loadOfflineMetadataPayload(): String? =
        store.getString(ProfileScopedKey.of(offlineMetadataKey))

    actual fun saveOfflineMetadataPayload(payload: String) {
        store.putString(ProfileScopedKey.of(offlineMetadataKey), payload)
    }

    /** On desktop the stored value is a plain absolute directory path. */
    actual fun getDownloadLocationUri(): String? =
        store.getString(ProfileScopedKey.of(downloadLocationUriKey))

    actual fun setDownloadLocationUri(uri: String?) {
        // Remember both sides of a location change: partials and completed
        // files stay in the previous directory, and the downloader must
        // still find them for resume adoption, lookup, and cancel cleanup
        // after a restart.
        val previous = getDownloadLocationUri()
        store.putString(ProfileScopedKey.of(downloadLocationUriKey), uri)
        rememberDownloadDirs(listOfNotNull(previous, uri))
    }

    /** Every download directory this profile has used, oldest first. */
    internal fun loadKnownDownloadDirs(): List<String> =
        store.getStringSet(ProfileScopedKey.of(knownDownloadDirsKey))?.toList().orEmpty()

    private fun rememberDownloadDirs(directories: List<String>) {
        val known = loadKnownDownloadDirs().toMutableList()
        // Verbatim paths (no trim); re-selecting a known directory
        // refreshes its recency so eviction drops truly stale dirs.
        directories.filter { it.isNotBlank() }.forEach { directory ->
            known.remove(directory)
            known += directory
        }
        while (known.size > MaxKnownDownloadDirs) known.removeAt(0)
        if (known != loadKnownDownloadDirs()) {
            store.putStringSet(ProfileScopedKey.of(knownDownloadDirsKey), known.toSet())
        }
    }

    /** Download records for every profile (sign-out cleanup, confinement). */
    internal fun loadAllDownloadItems(): List<DownloadItem> =
        (1..MAX_PROFILES).flatMap { profileId ->
            val payload = store.getString(ProfileScopedKey.of(payloadKey, profileId))
                ?: return@flatMap emptyList()
            DownloadsCodec.decodePayload(payload).items
        }

    /** Current + remembered download directories for every profile. */
    internal fun loadAllRememberedDownloadDirs(): List<String> =
        (1..MAX_PROFILES).flatMap { profileId ->
            listOfNotNull(
                store.getString(ProfileScopedKey.of(downloadLocationUriKey, profileId)),
            ) + store.getStringSet(ProfileScopedKey.of(knownDownloadDirsKey, profileId))
                .orEmpty()
        }.filter { it.isNotBlank() }.distinct()

    private fun downloadDirsForProfile(profileId: Int): List<File> =
        (listOfNotNull(
            store.getString(ProfileScopedKey.of(downloadLocationUriKey, profileId)),
        ) + store.getStringSet(ProfileScopedKey.of(knownDownloadDirsKey, profileId)).orEmpty())
            .filter { it.isNotBlank() }
            .map { File(it) }
            .filter { it.isAbsolute }
            .distinctBy { it.absolutePath }

    /**
     * Sign-out cleanup: unfinished records and their partials go, completed
     * downloads stay (Android/iOS parity). Each profile's partials are
     * removed from that profile's own directories, not the active
     * profile's. The desktop account cleaner calls this (and
     * clearUnfinishedTransfers) before DesktopStorage.wipe(), which
     * excludes the default downloads subtree so the completed files kept
     * here are not deleted by the wipe (downloads-final H1). Completed
     * records do not survive sign-out: this store is encrypted and its
     * key is deleted, so kept files remain on disk without records.
     */
    actual fun clearUnfinishedDownloads() {
        (1..MAX_PROFILES).forEach { profileId ->
            val key = ProfileScopedKey.of(payloadKey, profileId)
            val payload = store.getString(key) ?: return@forEach
            val items = DownloadsCodec.decodePayload(payload).items
            val directories = downloadDirsForProfile(profileId) +
                DownloadsPlatformDownloader.candidateDownloadsDirsAllProfiles()
            items.filter { it.status != DownloadStatus.Completed }
                .forEach {
                    DownloadsPlatformDownloader.removePartialFileFrom(
                        directories.distinctBy { dir -> dir.absolutePath },
                        it.fileName,
                    )
                }
            quarantineCorruptPayload(key)
            store.putString(
                key,
                DownloadsCodec.encodePayload(items.filter { it.status == DownloadStatus.Completed }),
            )
        }
    }
}

private const val MaxKnownDownloadDirs = 16
