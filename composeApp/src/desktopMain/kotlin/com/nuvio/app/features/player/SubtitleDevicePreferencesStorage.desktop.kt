package com.nuvio.app.features.player

import com.nuvio.app.core.storage.DesktopStorage

/**
 * Per-device subtitle preferences live in their own desktop store, separate
 * from the synced player-settings store, keyed by profile.
 */
internal actual object SubtitleDevicePreferencesStorage {
    private const val keyPrefix = "subtitle_device_preferences_v1_"
    private val store = DesktopStorage.store("nuvio_subtitle_device_preferences")

    actual fun load(profileId: Int): String? = store.getString("$keyPrefix$profileId")

    actual fun save(profileId: Int, value: String) = store.putString("$keyPrefix$profileId", value)

    actual fun saveForMigration(profileId: Int, value: String) = save(profileId, value)

    actual fun remove(profileId: Int) = store.remove("$keyPrefix$profileId")
}
