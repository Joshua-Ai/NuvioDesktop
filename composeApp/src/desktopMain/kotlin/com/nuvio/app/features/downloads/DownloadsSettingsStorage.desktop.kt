package com.nuvio.app.features.downloads

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object DownloadsSettingsStorage {
    private const val allowMobileDataDownloadsKey = "allow_mobile_data_downloads"
    private const val showDownloadButtonKey = "show_download_button"

    // Profile-scoped on desktop, matching DownloadsStorage; the settings
    // repository reloads on profile change.
    private val store by lazy { DesktopStorage.store("nuvio_downloads_settings") }

    actual fun loadAllowMobileDataDownloads(): Boolean? =
        store.getBoolean(ProfileScopedKey.of(allowMobileDataDownloadsKey))

    actual fun saveAllowMobileDataDownloads(enabled: Boolean) {
        store.putBoolean(ProfileScopedKey.of(allowMobileDataDownloadsKey), enabled)
    }

    actual fun loadShowDownloadButton(): Boolean? =
        store.getBoolean(ProfileScopedKey.of(showDownloadButtonKey))

    actual fun saveShowDownloadButton(enabled: Boolean) {
        store.putBoolean(ProfileScopedKey.of(showDownloadButtonKey), enabled)
    }

    actual fun loadString(key: String): String? =
        store.getString(ProfileScopedKey.of(key))

    actual fun saveString(key: String, value: String) {
        store.putString(ProfileScopedKey.of(key), value)
    }

    actual fun loadInt(key: String): Int? =
        store.getInt(ProfileScopedKey.of(key))

    actual fun saveInt(key: String, value: Int) {
        store.putInt(ProfileScopedKey.of(key), value)
    }
}
