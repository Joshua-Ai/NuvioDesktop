package com.nuvio.app.features.library

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object LibraryReleaseScheduleStorage {
    private const val payloadKey = "library_release_schedule_payload"
    private val store = DesktopStorage.store("nuvio_library_release_schedule")

    actual fun loadPayload(): String? =
        store.getString(ProfileScopedKey.of(payloadKey))

    actual fun savePayload(payload: String) {
        store.putString(ProfileScopedKey.of(payloadKey), payload)
    }

    actual fun removePayload(profileId: Int) {
        store.remove(ProfileScopedKey.of(payloadKey, profileId))
    }
}
