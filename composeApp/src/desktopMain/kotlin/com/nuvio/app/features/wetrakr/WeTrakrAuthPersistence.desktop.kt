package com.nuvio.app.features.wetrakr

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.features.profiles.MAX_PROFILES

// Profile-scoped payload in a DesktopStorage secure store: encrypted at rest with an
// OS-held key (DPAPI / Keychain / Secret Service; see DesktopCredentialKey).
internal actual object PlatformWeTrakrAuthPersistence : WeTrakrAuthPersistence {
    private const val payloadKey = "wetrakr_auth_payload"
    private val store = DesktopStorage.secureStore("nuvio_wetrakr_auth")

    actual override fun read(profileId: Int): String? =
        store.getString(ProfileScopedKey.of(payloadKey, profileId))

    actual override fun write(profileId: Int, value: String?) {
        store.putString(ProfileScopedKey.of(payloadKey, profileId), value)
    }

    actual override fun clear() {
        store.removeAll((1..MAX_PROFILES).map { ProfileScopedKey.of(payloadKey, it) })
    }
}
