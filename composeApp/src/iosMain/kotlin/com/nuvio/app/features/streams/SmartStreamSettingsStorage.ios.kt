package com.nuvio.app.features.streams

import com.nuvio.app.core.storage.ProfileScopedKey
import platform.Foundation.NSUserDefaults

internal actual object SmartStreamSettingsStorage {
    private const val key = "smart_stream_sort_filter_settings"

    actual fun load(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(key))

    actual fun save(value: String) {
        NSUserDefaults.standardUserDefaults.setObject(value, forKey = ProfileScopedKey.of(key))
    }

    actual fun remove(profileId: Int) {
        NSUserDefaults.standardUserDefaults
            .removeObjectForKey(ProfileScopedKey.of(key, profileId))
    }
}
