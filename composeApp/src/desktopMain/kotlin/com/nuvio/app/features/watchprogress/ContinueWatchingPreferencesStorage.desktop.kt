package com.nuvio.app.features.watchprogress

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object ContinueWatchingPreferencesStorage {
    private val store = DesktopStorage.store("nuvio_continue_watching_preferences")

    actual fun loadPayload(): String? =
        store.getString(ProfileScopedKey.of("continue_watching_preferences"))

    actual fun savePayload(payload: String) {
        store.putString(ProfileScopedKey.of("continue_watching_preferences"), payload)
    }

    actual fun loadCardDisplayPayload(): String? =
        store.getString(ProfileScopedKey.of("continue_watching_card_display_payload"))

    actual fun saveCardDisplayPayload(payload: String) {
        store.putString(ProfileScopedKey.of("continue_watching_card_display_payload"), payload)
    }

    actual fun removeProfile(profileId: Int) {
        store.remove(ProfileScopedKey.of("continue_watching_preferences", profileId))
        store.remove(ProfileScopedKey.of("continue_watching_card_display_payload", profileId))
    }
}
