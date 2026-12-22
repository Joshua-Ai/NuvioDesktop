@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.nuvio.app.core.storage

import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Security.SecItemDelete
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import kotlinx.cinterop.ptr
import com.nuvio.app.features.profiles.MAX_PROFILES

internal actual object PlatformLocalAccountDataCleaner {
    private val plainKeys = listOf(
        "profile_payload",
        "avatar_catalog_payload",
        "anonymous_user_id",
        "member_access_payload",
        "client_instance_id",
        "server_custom_enabled",
        "server_backend_url",
        "server_publishable_key",
        "server_email_password_auth",
        "server_tv_login",
        "server_watch_party",
        "server_discovery_url",
    )
    private val profilePinCachePrefixes = listOf("profile_pin_cache_")
    private val profileIndexedPrefixes = listOf(
        "installed_manifest_urls_",
        "plugins_state_",
        "library_payload_",
        "watched_payload_",
        "watch_progress_payload_",
    )
    private val profileScopedBaseKeys = listOf(
        "episode_shuffle",
        "catalog_settings_payload",
        "discover_catalog_key",
        "continue_watching_preferences_payload",
        "poster_card_style_payload",
        "episode_release_notifications_payload",
        "episode_release_notification_scheduled_ids",
        "calendar_payload",
        "calendar_view_mode",
        "selected_theme",
        "amoled_enabled",
        "show_loading_overlay",
        "preferred_audio_language",
        "secondary_preferred_audio_language",
        "preferred_subtitle_language",
        "secondary_preferred_subtitle_language",
        "subtitle_text_color",
        "subtitle_outline_enabled",
        "subtitle_font_size_sp",
        "subtitle_bottom_offset",
        "stream_reuse_last_link_enabled",
        "stream_reuse_last_link_cache_hours",
        "stream_badge_rules",
        "show_file_size_badges",
        "stream_badge_placement",
        "debrid_stream_badge_rules",
        "p2p_enabled",
        "enable_upload",
        "hide_torrent_stats",
        "mdblist_enabled",
        "mdblist_api_key",
        "mdblist_use_imdb",
        "mdblist_use_tmdb",
        "mdblist_use_tomatoes",
        "mdblist_use_metacritic",
        "mdblist_use_trakt",
        "mdblist_use_letterboxd",
        "mdblist_use_audience",
        "mdblist_use_mal",
        "trakt_auth_payload",
        "simkl_auth_metadata",
        "simkl_sync_snapshot",
        "trakt_library_payload",
        "trakt_settings_payload",
        "library_display_settings_payload",
        "pending_watch_progress_source",
        "collection_mobile_settings_payload",
        "collections_payload",
        // Dirty flag must go with the payload: surviving it makes the
        // next account look empty-but-dirty and push empty over its
        // remote collections (collections-final2 C14).
        "collections_dirty",
        // Credential-bearing keys (API keys / passwords embedded in payloads).
        "debrid_torbox_api_key",
        "debrid_real_debrid_api_key",
        "introdb_api_key",
        "animeskip_client_id",
        "omdb_api_key",
        "tmdb_api_key",
        "webdav_connections",
        "playlist_url",
        "playlists_blob",
        "epg_sources_blob",
        "stalker_settings",
        "xtream_settings",
        // App-background config (may carry a credentialed URL).
        "enhanced_local_app_background",
    )

    // Tracking sync snapshots live in their own defaults suites.
    private val syncSuites = listOf(
        "nuvio_anilist_sync",
        "nuvio_mdblist_sync",
        "nuvio_publicmetadb_sync",
        "nuvio_wetrakr_sync",
    )

    // Tracking/server credentials live in the Keychain, one service per provider,
    // one account per profile; deleting by service removes every profile.
    private val keychainServices = listOf(
        "com.nuvio.media.anilist",
        "com.nuvio.media.mdblist",
        "com.nuvio.media.publicmetadb",
        "com.nuvio.media.servers",
        "com.nuvio.media.simkl",
        "com.nuvio.media.wetrakr",
    )

    actual fun wipe() {
        val defaults = NSUserDefaults.standardUserDefaults

        plainKeys.forEach(defaults::removeObjectForKey)

        (1..MAX_PROFILES).forEach { profileId ->
            profileIndexedPrefixes.forEach { prefix ->
                defaults.removeObjectForKey("$prefix$profileId")
            }
            profilePinCachePrefixes.forEach { prefix ->
                defaults.removeObjectForKey("$prefix$profileId")
            }
            profileScopedBaseKeys.forEach { baseKey ->
                defaults.removeObjectForKey("${baseKey}_$profileId")
            }
        }

        for (key in defaults.dictionaryRepresentation().keys) {
            val keyString = key as? String ?: continue
            if (
                keyString.startsWith("stream_link_") ||
                keyString.startsWith("cw_enrichment_cache_") ||
                // Supabase session payloads (current protected-store keys and
                // auth-kt's legacy "<backendUrl>-session" plaintext keys).
                // AuthRepository re-saves its flags after the wipe, so the
                // pending/had-session flags are removed here too.
                keyString.startsWith("supabase_session:") ||
                keyString.endsWith("-session") ||
                keyString == "sign_out_pending" ||
                keyString == "had_account_session" ||
                keyString == "signed_out_notice"
            ) {
                defaults.removeObjectForKey(keyString)
            }
        }

        syncSuites.forEach { suite ->
            NSUserDefaults(suiteName = suite).removePersistentDomainForName(suite)
        }
        keychainServices.forEach(::deleteKeychainService)

        val scraperCodePath = "${NSHomeDirectory()}/Library/Application Support/nuvio_plugin_scrapers"
        if (NSFileManager.defaultManager.fileExistsAtPath(scraperCodePath)) {
            NSFileManager.defaultManager.removeItemAtPath(scraperCodePath, null)
        }
        val membershipPath = "${NSHomeDirectory()}/Library/Application Support/NuvioMembership"
        if (NSFileManager.defaultManager.fileExistsAtPath(membershipPath)) {
            NSFileManager.defaultManager.removeItemAtPath(membershipPath, null)
        }
        com.nuvio.app.features.downloads.DownloadsStorage.clearUnfinishedDownloads()
    }

    private fun deleteKeychainService(service: String) {
        val serviceRef = CFStringCreateWithCString(null, service, kCFStringEncodingUTF8) ?: return
        val query = CFDictionaryCreateMutable(
            null,
            0L,
            kCFTypeDictionaryKeyCallBacks.ptr,
            kCFTypeDictionaryValueCallBacks.ptr,
        )
        if (query == null) {
            CFRelease(serviceRef)
            return
        }
        try {
            CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionarySetValue(query, kSecAttrService, serviceRef)
            SecItemDelete(query)
        } finally {
            CFRelease(query)
            CFRelease(serviceRef)
        }
    }
}
