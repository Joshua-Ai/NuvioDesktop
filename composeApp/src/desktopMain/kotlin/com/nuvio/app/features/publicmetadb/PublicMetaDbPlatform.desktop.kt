package com.nuvio.app.features.publicmetadb

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.features.profiles.MAX_PROFILES

// Profile-scoped payload in a DesktopStorage secure store: encrypted at rest with an
// OS-held key (DPAPI / Keychain / Secret Service; see DesktopCredentialKey).
internal actual object PlatformPublicMetaDbAuthPersistence : PublicMetaDbAuthPersistence {
    private const val payloadKey = "publicmetadb_auth_payload"
    private val store = DesktopStorage.secureStore("nuvio_publicmetadb_auth")

    actual override fun read(profileId: Int): String? =
        store.getString(ProfileScopedKey.of(payloadKey, profileId))

    actual override fun write(profileId: Int, value: String?) {
        store.putString(ProfileScopedKey.of(payloadKey, profileId), value)
    }

    actual override fun clear() {
        store.removeAll((1..MAX_PROFILES).map { ProfileScopedKey.of(payloadKey, it) })
    }
}
internal actual object PlatformPublicMetaDbSyncStorage : PublicMetaDbSyncStorage {
    private const val payloadKey = "publicmetadb_sync_snapshot"
    private val store = DesktopStorage.store("nuvio_publicmetadb_sync")

    actual override suspend fun load(profileId: Int): String? =
        store.getString(ProfileScopedKey.of(payloadKey, profileId))

    actual override suspend fun save(profileId: Int, payload: String, checkScope: () -> Unit) {
        checkScope()
        store.putString(ProfileScopedKey.of(payloadKey, profileId), payload)
    }

    actual override suspend fun remove(profileId: Int, checkScope: () -> Unit) {
        checkScope()
        store.remove(ProfileScopedKey.of(payloadKey, profileId))
    }

    actual fun clearAll() {
        store.removeAll((1..MAX_PROFILES).map { ProfileScopedKey.of(payloadKey, it) })
    }
}
