package com.nuvio.app.features.ratings

import com.nuvio.app.core.storage.DesktopStorage

internal actual object UserRatingsStorage {
    // Profile-scoped keys in a device-local store, matching the Android/iOS actuals:
    // rating preferences are not part of the profile sync payload.
    private val store by lazy { DesktopStorage.store("nuvio_user_ratings") }

    private fun key(profileId: Int) = "disabled_providers_$profileId"

    actual fun loadDisabledProviders(profileId: Int): String? =
        runCatching { store.getString(key(profileId)) }.getOrNull()

    actual fun saveDisabledProviders(profileId: Int, value: String) {
        runCatching { store.putString(key(profileId), value) }
    }

    private fun enabledKey(profileId: Int) = "in_app_rating_enabled_$profileId"

    actual fun loadInAppRatingEnabled(profileId: Int): Boolean? =
        runCatching { store.getBoolean(enabledKey(profileId)) }.getOrNull()

    actual fun saveInAppRatingEnabled(profileId: Int, enabled: Boolean) {
        runCatching { store.putBoolean(enabledKey(profileId), enabled) }
    }
}
