package com.nuvio.app.features.livetv

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.features.profiles.MAX_PROFILES

internal actual object LiveTvStorage {
    private const val playlistUrlKey = "playlist_url"
    private const val playlistsBlobKey = "playlists_blob"
    private const val favoriteChannelIdsBlobKey = "favorite_channel_ids_blob"
    private const val lastWatchedChannelIdKey = "last_watched_channel_id"
    private const val recentChannelIdsBlobKey = "recent_channel_ids"
    private const val channelViewModeKey = "channel_view_mode"
    private const val navigationEnabledKey = "navigation_enabled"
    private const val stalkerSettingsKey = "stalker_settings"
    private const val xtreamSettingsKey = "xtream_settings"
    private const val epgSourcesBlobKey = "epg_sources_blob"
    private const val epgAutoDetectEnabledKey = "epg_auto_detect_enabled"

    private val store = DesktopStorage.secureStore("nuvio_live_tv")

    private val baseKeys = listOf(
        playlistUrlKey,
        playlistsBlobKey,
        favoriteChannelIdsBlobKey,
        lastWatchedChannelIdKey,
        recentChannelIdsBlobKey,
        channelViewModeKey,
        navigationEnabledKey,
        stalkerSettingsKey,
        xtreamSettingsKey,
        epgSourcesBlobKey,
        epgAutoDetectEnabledKey,
    )

    actual fun loadPlaylistUrl(): String? =
        store.getString(ProfileScopedKey.of(playlistUrlKey))

    actual fun savePlaylistUrl(url: String) {
        store.putString(ProfileScopedKey.of(playlistUrlKey), url)
    }

    actual fun loadPlaylistsBlob(): String? =
        store.getString(ProfileScopedKey.of(playlistsBlobKey))

    actual fun savePlaylistsBlob(blob: String) {
        store.putString(ProfileScopedKey.of(playlistsBlobKey), blob)
    }

    actual fun loadFavoriteChannelIdsBlob(): String? =
        store.getString(ProfileScopedKey.of(favoriteChannelIdsBlobKey))

    actual fun saveFavoriteChannelIdsBlob(blob: String) {
        store.putString(ProfileScopedKey.of(favoriteChannelIdsBlobKey), blob)
    }

    actual fun loadLastWatchedChannelId(): String? =
        store.getString(ProfileScopedKey.of(lastWatchedChannelIdKey))

    actual fun saveLastWatchedChannelId(channelId: String) {
        store.putString(ProfileScopedKey.of(lastWatchedChannelIdKey), channelId)
    }

    actual fun loadRecentChannelIdsBlob(): String? =
        store.getString(ProfileScopedKey.of(recentChannelIdsBlobKey))

    actual fun saveRecentChannelIdsBlob(blob: String) {
        store.putString(ProfileScopedKey.of(recentChannelIdsBlobKey), blob)
    }

    actual fun loadChannelViewMode(): String? =
        store.getString(ProfileScopedKey.of(channelViewModeKey))

    actual fun saveChannelViewMode(mode: String) {
        store.putString(ProfileScopedKey.of(channelViewModeKey), mode)
    }

    actual fun loadNavigationEnabled(): Boolean? =
        store.getBoolean(ProfileScopedKey.of(navigationEnabledKey))

    actual fun saveNavigationEnabled(enabled: Boolean) {
        store.putBoolean(ProfileScopedKey.of(navigationEnabledKey), enabled)
    }

    actual fun loadStalkerSettings(): LiveTvStalkerSettings =
        store.getString(ProfileScopedKey.of(stalkerSettingsKey))
            ?.split('\u001F')
            ?.let { LiveTvStalkerSettings(it.getOrNull(0).orEmpty(), it.getOrNull(1).orEmpty(), it.getOrNull(2).orEmpty(), it.getOrNull(3).orEmpty(), it.getOrNull(4) != "false") }
            ?: LiveTvStalkerSettings()

    actual fun saveStalkerSettings(settings: LiveTvStalkerSettings) {
        store.putString(
            ProfileScopedKey.of(stalkerSettingsKey),
            listOf(settings.portalUrl, settings.macAddress, settings.username, settings.password, settings.isEnabled)
                .joinToString("\u001F"),
        )
    }

    actual fun loadXtreamSettings(): LiveTvXtreamSettings =
        store.getString(ProfileScopedKey.of(xtreamSettingsKey))
            ?.split('\u001F')
            ?.let { LiveTvXtreamSettings(it.getOrNull(0).orEmpty(), it.getOrNull(1).orEmpty(), it.getOrNull(2).orEmpty(), it.getOrNull(3) != "false") }
            ?: LiveTvXtreamSettings()

    actual fun saveXtreamSettings(settings: LiveTvXtreamSettings) {
        store.putString(
            ProfileScopedKey.of(xtreamSettingsKey),
            listOf(settings.serverUrl, settings.username, settings.password, settings.isEnabled)
                .joinToString("\u001F"),
        )
    }

    actual fun publishNavigationVisibility(visible: Boolean) = Unit

    actual fun loadEpgSourcesBlob(): String? =
        store.getString(ProfileScopedKey.of(epgSourcesBlobKey))

    actual fun saveEpgSourcesBlob(blob: String) {
        store.putString(ProfileScopedKey.of(epgSourcesBlobKey), blob)
    }

    actual fun loadEpgAutoDetectEnabled(): Boolean? =
        store.getBoolean(ProfileScopedKey.of(epgAutoDetectEnabledKey))

    actual fun saveEpgAutoDetectEnabled(enabled: Boolean) {
        store.putBoolean(ProfileScopedKey.of(epgAutoDetectEnabledKey), enabled)
    }

    actual fun clearAllProfiles(profileIds: IntRange) {
        if (profileIds.isEmpty()) return
        // Only an account wipe (every profile) may clear the whole store,
        // including any unscoped keys written by older versions. Deleting
        // one profile must not destroy the other profiles' playlists and
        // provider credentials (livetv-final C1).
        if (profileIds.first <= 1 && profileIds.last >= MAX_PROFILES) {
            store.clear()
            return
        }
        store.removeAll(
            profileIds.flatMap { profileId ->
                baseKeys.map { baseKey -> ProfileScopedKey.of(baseKey, profileId) }
            },
        )
    }
}
