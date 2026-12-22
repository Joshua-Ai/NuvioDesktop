package com.nuvio.app.features.streams

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object SmartStreamSettingsStorage {
    private const val settingsKey = "smart_stream_sort_filter_settings"
    private val store = DesktopStorage.store("nuvio_smart_stream_settings")

    actual fun load(): String? = store.getString(ProfileScopedKey.of(settingsKey))

    actual fun save(value: String) {
        store.putString(ProfileScopedKey.of(settingsKey), value)
    }

    actual fun remove(profileId: Int) {
        store.remove(ProfileScopedKey.of(settingsKey, profileId))
    }
}
