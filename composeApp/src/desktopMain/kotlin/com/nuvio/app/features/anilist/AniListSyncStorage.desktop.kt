package com.nuvio.app.features.anilist

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.features.profiles.MAX_PROFILES

internal actual object PlatformAniListSyncStorage : AniListSyncStorage {
    private const val payloadKey = "anilist_sync_snapshot"
    private val store = DesktopStorage.store("nuvio_anilist_sync")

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
