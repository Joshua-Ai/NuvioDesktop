package com.nuvio.app.features.trakt

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey

/**
 * Desktop actual for the Trakt sync snapshot store, mirroring the Android/iOS
 * actuals: one profile-scoped slot each for the persisted snapshot, the
 * playback-only delta payload, and the addon episode mappings. Writing a full
 * snapshot invalidates the playback delta (it is keyed to the previous
 * snapshot revision), matching the other platforms.
 */
internal actual object TraktSyncStorage {
    private val store = DesktopStorage.store("nuvio_trakt_sync")
    private val mappingsStore = DesktopStorage.store("nuvio_trakt_episode_mappings")

    private const val payloadKey = "trakt_sync_snapshot"
    private const val playbackKey = "trakt_sync_playback"
    private const val mappingsKey = "trakt_episode_mappings"

    actual fun loadPayload(profileId: Int): String? =
        store.getString(ProfileScopedKey.of(payloadKey, profileId))

    actual fun savePayload(profileId: Int, payload: String) {
        store.putString(ProfileScopedKey.of(payloadKey, profileId), payload)
        store.remove(ProfileScopedKey.of(playbackKey, profileId))
    }

    actual fun loadPlayback(profileId: Int): String? =
        store.getString(ProfileScopedKey.of(playbackKey, profileId))

    actual fun savePlayback(profileId: Int, payload: String) {
        store.putString(ProfileScopedKey.of(playbackKey, profileId), payload)
    }

    actual fun loadEpisodeMappings(profileId: Int): String? =
        mappingsStore.getString(ProfileScopedKey.of(mappingsKey, profileId))

    actual fun saveEpisodeMappings(profileId: Int, payload: String) {
        mappingsStore.putString(ProfileScopedKey.of(mappingsKey, profileId), payload)
    }

    actual fun removeProfile(profileId: Int) {
        store.remove(ProfileScopedKey.of(payloadKey, profileId))
        store.remove(ProfileScopedKey.of(playbackKey, profileId))
        mappingsStore.remove(ProfileScopedKey.of(mappingsKey, profileId))
    }
}
