package com.nuvio.app.core.storage

import android.content.Context

internal actual object PlatformLocalAccountDataCleaner {
    private val preferenceNames = listOf(
        "episode_shuffle",
        "nuvio_addons",
        "nuvio_library",
        "nuvio_library_display_settings",
        "nuvio_home_catalog_settings",
        "nuvio_player_settings",
        "torrent_settings",
        "nuvio_profile_cache",
        "nuvio_avatar_cache",
        "nuvio_profile_pin_cache",
        "nuvio_theme_settings",
        "nuvio_poster_card_style",
        "nuvio_debrid_settings",
        "nuvio_mdblist_settings",
        "nuvio_mdblist_auth",
        "nuvio_mdblist_sync",
        "nuvio_auth",
        "nuvio_trakt_auth",
        "nuvio_simkl_auth",
        "nuvio_simkl_sync",
        "nuvio_trakt_library",
        "nuvio_trakt_settings",
        "nuvio_watched",
        "nuvio_stream_link_cache",
        "nuvio_stream_badge_settings",
        "nuvio_continue_watching_preferences",
        "nuvio_cw_enrichment",
        "nuvio_episode_release_notifications",
        "nuvio_episode_release_notifications_platform",
        "nuvio_calendar",
        "nuvio_watch_progress",
        "nuvio_discover_selection",
        "nuvio_collection_mobile_settings",
        "nuvio_collections",
        "nuvio_plugins",
        "nuvio_member_access",
        "app_icon_settings",
        "nuvio_anilist_auth",
        "nuvio_anilist_sync",
        "nuvio_app_background",
        "nuvio_audio_sync_settings",
        "nuvio_autosync_settings",
        "nuvio_binge_group_cache",
        "nuvio_card_depth_style",
        "nuvio_custom_poster_url",
        "nuvio_downloads",
        "nuvio_downloads_settings",
        "nuvio_interface_font",
        "nuvio_library_release_schedule",
        "nuvio_live_tv",
        "nuvio_meta_screen_settings",
        "nuvio_network",
        "nuvio_omdb_episode_ratings",
        "nuvio_omdb_settings",
        "nuvio_player_track_preferences",
        "nuvio_publicmetadb_auth",
        "nuvio_publicmetadb_sync",
        "nuvio_resume_prompt",
        "nuvio_search_history",
        "nuvio_season_view_mode",
        // "nuvio_sentry_settings" deliberately absent: crash-report opt-out
        // is a device setting, not account data (sentry-final C2); the
        // filesDir tombstone remains as belt-and-braces for older wipes.
        "nuvio_servers",
        "nuvio_smart_stream_settings",
        // "nuvio_subtitle_device_preferences" deliberately absent: per-device
        // subtitle preferences survive an account wipe.
        "nuvio_sync_client_identity",
        "nuvio_tmdb_settings",
        "nuvio_trakt_comments",
        "nuvio_user_ratings",
        "nuvio_watched_threshold",
        "nuvio_webdav",
        "nuvio_wetrakr_auth",
        "nuvio_wetrakr_sync",
        "server_configuration",
        "usenet_indexer_state",
        "usenet_performance",
        "usenet_source_stats",
        "usenet_sources",
        "usenet_unplayable_releases",
    )

    private var appContext: Context? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    actual fun wipe() {
        val context = appContext ?: return
        preferenceNames.forEach { name ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply()
        }
        // Sessions persisted by auth-kt's default SettingsSessionManager in
        // the default SharedPreferences ("<backendUrl>-session" keys) were
        // outside the store list above and survived the wipe (swarm3 C1).
        // New sessions live in "nuvio_auth", cleared above.
        val legacyPrefs = context.getSharedPreferences(
            "${context.packageName}_preferences",
            Context.MODE_PRIVATE,
        )
        val legacyEditor = legacyPrefs.edit()
        legacyPrefs.all.keys
            .filter { it.endsWith("-session") }
            .forEach(legacyEditor::remove)
        legacyEditor.commit()
        context.filesDir.resolve("nuvio_plugin_scrapers").deleteRecursively()
        // Queued Sentry envelopes are the signed-out account's crash
        // reports; desktop already purged them, Android did not (C2).
        // The opt-out tombstone in filesDir is deliberately kept.
        runCatching { context.cacheDir.resolve("sentry").deleteRecursively() }
        com.nuvio.app.features.downloads.DownloadsStorage.clearUnfinishedDownloads()
        com.nuvio.app.features.downloads.DownloadsPlatformDownloader.clearUnfinishedTransfers()
    }
}
