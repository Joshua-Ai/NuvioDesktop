package com.nuvio.app.features.settings

import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.core.network.DnsProvider
import com.nuvio.app.core.network.DnsSettingsRepository
import com.nuvio.app.core.poster.CustomPosterScreen
import com.nuvio.app.core.poster.CustomPosterUrlRepository
import com.nuvio.app.core.poster.CustomPosterUrlStorage
import com.nuvio.app.core.sync.PROFILE_DEBRID_SETTINGS_FEATURE
import com.nuvio.app.core.sync.PROFILE_MDBLIST_SETTINGS_FEATURE
import com.nuvio.app.core.sync.PROFILE_PLAYER_SETTINGS_FEATURE
import com.nuvio.app.core.sync.PROFILE_TMDB_SETTINGS_FEATURE
import com.nuvio.app.core.sync.decodeSyncBoolean
import com.nuvio.app.core.sync.decodeSyncInt
import com.nuvio.app.core.sync.decodeSyncString
import com.nuvio.app.core.sync.encodeSyncBoolean
import com.nuvio.app.core.sync.encodeSyncInt
import com.nuvio.app.core.sync.encodeSyncString
import com.nuvio.app.core.sync.preservingLocalProfileCredentials
import com.nuvio.app.core.sync.withoutProfileCredentials
import com.nuvio.app.core.ui.AppFont
import com.nuvio.app.core.ui.CardDepthStyleRepository
import com.nuvio.app.core.ui.CardDepthStyleStorage
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.PosterCardStyleRepository
import com.nuvio.app.core.ui.PosterCardStyleStorage
import com.nuvio.app.core.ui.background.AppBackgroundRepository
import com.nuvio.app.core.ui.background.AppBackgroundSource
import com.nuvio.app.core.ui.background.GlassUiPreset
import com.nuvio.app.features.autosync.AutoSyncPreferencesRepository
import com.nuvio.app.features.cloud.CloudLibraryViewSettings
import com.nuvio.app.features.cloud.CloudMetadataRepository
import com.nuvio.app.features.cloud.CloudTitleMeta
import com.nuvio.app.features.collection.CollectionMobileSettingsRepository
import com.nuvio.app.features.collection.CollectionMobileSettingsStorage
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DebridSettingsStorage
import com.nuvio.app.features.details.MetaScreenSettingsRepository
import com.nuvio.app.features.details.MetaScreenSettingsStorage
import com.nuvio.app.features.details.SeasonViewMode
import com.nuvio.app.features.details.SeasonViewModeStorage
import com.nuvio.app.features.downloads.DownloadConcurrencyLimit
import com.nuvio.app.features.downloads.DownloadPreferredResolution
import com.nuvio.app.features.downloads.DownloadsSettingsRepository
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.HomeCatalogSettingsSyncService
import com.nuvio.app.features.home.HomeHeroStyle
import com.nuvio.app.features.home.HomeRepository
import com.nuvio.app.features.home.SyncHomeCatalogPayload
import com.nuvio.app.features.library.LibraryDisplaySettingsRepository
import com.nuvio.app.features.livetv.LiveTvRepository
import com.nuvio.app.features.livetv.LiveTvStorage
import com.nuvio.app.features.library.LibraryDisplaySettingsStorage
import com.nuvio.app.features.mdblist.MdbListMetadataService
import com.nuvio.app.features.mdblist.MdbListSettingsRepository
import com.nuvio.app.features.mdblist.MdbListSettingsStorage
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationsRepository
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.p2p.P2pSettingsStorage
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.PlayerSettingsStorage
import com.nuvio.app.features.player.SubtitleDevicePreferencesRepository
import com.nuvio.app.features.player.SubtitleStyleState
import com.nuvio.app.features.player.decodeSubtitleAppearance
import com.nuvio.app.features.player.encode
import com.nuvio.app.features.player.subtitleColorFromStorage
import com.nuvio.app.features.player.toStorageHexString
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.search.SearchHistoryRepository
import com.nuvio.app.features.ratings.UserRatingsRepository
import com.nuvio.app.features.shuffle.EpisodeShuffleRepository
import com.nuvio.app.features.shuffle.EpisodeShuffleSettings
import com.nuvio.app.features.streams.PinnedStreamSourcesRepository
import com.nuvio.app.features.streams.SmartAudio
import com.nuvio.app.features.streams.SmartCodec
import com.nuvio.app.features.streams.SmartHdrFilter
import com.nuvio.app.features.streams.SmartResolution
import com.nuvio.app.features.streams.SmartResolutionLimit
import com.nuvio.app.features.streams.SmartSortMode
import com.nuvio.app.features.streams.SmartSource
import com.nuvio.app.features.streams.SmartStreamFilters
import com.nuvio.app.features.streams.SmartStreamSettingsRepository
import com.nuvio.app.features.streams.StreamAutoPlaySource
import com.nuvio.app.features.streams.StreamBadgeSettingsRepository
import com.nuvio.app.features.streams.StreamBadgeSettingsStorage
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.tmdb.TmdbSettingsStorage
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingSettingsRepository
import com.nuvio.app.features.trakt.TraktCommentsSettings
import com.nuvio.app.features.trakt.TraktCommentsStorage
import com.nuvio.app.features.trakt.TraktSettingsStorage
import com.nuvio.app.features.updater.AppUpdaterPlatform
import com.nuvio.app.features.updater.UpdateChannel
import com.nuvio.app.features.updater.UpdatePreferences
import com.nuvio.app.features.watching.domain.WatchedThresholdSettings
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesRepository
import com.nuvio.app.features.watchprogress.ContinueWatchingCardDisplayRepository
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_backup_import_done
import nuvio.composeapp.generated.resources.settings_backup_import_failed
import nuvio.composeapp.generated.resources.settings_backup_import_partial_sections
import org.jetbrains.compose.resources.getString
import kotlin.time.Clock

/**
 * Settings export/import (ported from NuvioMobile-Enhanced, hardened for Desktop).
 *
 * Coverage: every settings group that already has a profile sync payload
 * (theme, poster/card styles, custom poster, player, stream badges, debrid,
 * TMDB, MDBList, meta screen, collection layout, continue watching, tracking
 * preferences, Trakt comments, episode-release alerts) plus the Enhanced
 * general/home/library-display/auto-sync/details/P2P/Discord/plugin-toggle
 * sections, continue-watching card display, app background/glass (URL only
 * when it carries no credential; local image files never travel), the DNS
 * provider, and the ported settings that live in neither sync nor the old
 * file (backup-restore audit C2): smart-stream sort/filters/auto-play,
 * watched threshold, Live TV non-credential preferences (navigation, EPG
 * auto-detect, channel view, favorite/recent channel ids — never playlist
 * URLs or provider credentials), cloud-library poster/list mode, app
 * language, and the custom interface font *name* (the font file itself
 * cannot travel; a mismatch on import reports partial so the user knows
 * to re-pick it, same for a local background image).
 *
 * This is a settings file, not a full backup (audit C1): library, watch
 * progress/history, addons, collections and Live TV sources restore only
 * through account sync, so an anonymous user's copy of those is not in
 * here. The backup UI copy says so. A few sections are device-global
 * rather than per-profile (DNS provider, update channel, Discord, P2P,
 * download/search-history toggles inside `general`, app language/font,
 * watched threshold — its storage has no profile scoping):
 * importing a file applies them to the whole device (audit C4).
 *
 * NEVER exported (and stripped again on import, so even an Enhanced
 * "include sensitive info" file cannot inject them):
 * - passwords, API keys, tokens, secrets, client/application ids of any kind
 *   (recursive key scrub, on top of the sync credential policy);
 * - provider sign-ins/auth (Trakt/SIMKL/AniList/WeTrakr/PublicMetaDB/debrid
 *   keys, IntroDB/AnimeSkip keys, Discord application id);
 * - WebDAV connections/passwords and media-server credentials;
 * - Live TV sources (Xtream/Stalker credentials live there);
 * - addon and plugin repository URLs (manifest URLs can embed config tokens;
 *   only plugin/scraper on-off toggles travel);
 * - collections, library/watch data, search history entries, download
 *   location, performance mode and other per-device state;
 * - the Nuvio account itself.
 *
 * Cross-app (config-transfer audit): the six sync-payload sections are
 * exported under BOTH names, each in its native shape — Desktop
 * `theme_settings`/`player_settings`/`stream_badge_settings`/
 * `debrid_settings`/`tmdb_settings`/`mdblist_settings` (prefixed sync keys)
 * and Enhanced `theme`/`player`/`stream_badges`/`debrid`/`tmdb`/`mdblist`
 * (unprefixed/renamed keys) — and import accepts either name, translating
 * inner keys. Import merges over local values and refuses a section with
 * zero recognized keys, so a foreign/empty section can never wipe local
 * settings to defaults. Desktop-only sections (`collection_layout`,
 * `continue_watching_card_display`, `app_background`,
 * `tracking_preferences`, `trakt_comments`) and Enhanced-only keys
 * (language/nav-bar, mobile player options) are one-way by design;
 * unrecognized non-empty sections count toward a "partial" result.
 */
internal object SettingsConfigTransfer {
    private const val FORMAT = "nuvio_settings_config"
    private const val VERSION = 1
    private const val KEY_SETTINGS = "settings"
    private const val COLLECTION_KEY_PREFIX = "collection_"
    private const val DISMISSED_NEXT_UP_KEYS = "dismissedNextUpKeys"
    private const val MAX_IMPORT_CHARS = 4_000_000

    // ---- cross-app key translation (config-transfer audit C1-C4) ----
    // Enhanced config sections use unprefixed / differently named inner keys;
    // Desktop sync payloads use prefixed / renamed ones. Maps are
    // Enhanced key -> Desktop sync key; export inverts them.
    private val PLAYER_KEY_RENAMES = mapOf(
        "anime_skip_enabled" to "animeskip_enabled",
        "anime_skip_client_id" to "animeskip_client_id",
        "map_d_v7_to_hevc" to "map_dv7_to_hevc",
        "next_episode_threshold_percent" to "next_episode_threshold_percent_v2",
        "next_episode_threshold_minutes_before_end" to "next_episode_threshold_minutes_before_end_v2",
    )
    private val BADGE_KEY_RENAMES = mapOf(
        "show_in_player" to "show_badges_in_player",
    )
    private val DEBRID_KEY_RENAMES = listOf(
        "enabled", "cloud_library_enabled", "preferred_resolver_provider_id",
        "instant_playback_preparation_limit", "stream_max_results", "stream_sort_mode",
        "stream_minimum_quality", "stream_dolby_vision_filter", "stream_hdr_filter",
        "stream_codec_filter", "stream_preferences", "stream_name_template",
        "stream_description_template",
    ).associateWith { "debrid_$it" }
    private val TMDB_KEY_RENAMES = listOf(
        "enabled", "language", "use_trailers", "use_artwork", "prefer_original_artwork",
        "use_basic_info", "use_details", "use_credits", "use_productions", "use_networks",
        "use_episodes", "use_season_posters", "use_more_like_this", "use_collections",
    ).associateWith { "tmdb_$it" }
    private val MDBLIST_KEY_RENAMES = listOf(
        "enabled", "use_imdb", "use_tmdb", "use_tomatoes", "use_metacritic", "use_trakt",
        "use_letterboxd", "use_audience", "use_mal", "show_on_hero", "rating_order",
    ).associateWith { "mdblist_$it" }

    private val THEME_SYNC_KEYS = setOf(
        "selected_theme", "custom_theme_colors", "amoled_enabled",
        "liquid_glass_native_tab_bar_enabled", "desktop_navigation_layout", "nav_bar_style",
        "nav_bar_glow_enabled", "show_catalog_accent_enabled",
        "dynamic_artwork_background_enabled",
    )
    private val BADGE_SYNC_KEYS = setOf(
        "stream_badge_rules", "show_file_size_badges", "show_addon_logo", "show_stream_search",
        "show_badges_in_player", "player_badge_source", "stream_background_mode",
        "stream_badge_placement", "pinned_stream_sources",
    )
    // Enhanced player keys with no Desktop counterpart; a player section
    // carrying only these (plus credentials, already scrubbed) recognizes
    // nothing and must not replace local settings.
    private val ENHANCED_ONLY_PLAYER_KEYS = setOf(
        "use_legacy_player_layout", "external_player_enabled", "external_player_id",
        "custom_playback_buffers_enabled", "playback_min_buffer_seconds",
        "playback_max_buffer_seconds", "playback_start_buffer_seconds",
        "playback_rebuffer_seconds", "playback_back_buffer_seconds",
        "playback_target_buffer_mb", "vod_disk_cache_enabled", "vod_disk_cache_auto_size",
        "vod_disk_cache_size_mb", "android_anime_upscale_enabled",
        "android_anime_line_sharpen_enabled", "android_audio_passthrough_enabled",
        "exo_native_memory_enabled", "use_libmpv_ass", "seek_preview_mobile_data_enabled",
        // Device-local Anime4K (Enhanced): never exported, and a file
        // carrying them must not apply them or count as recognized.
        // (seek_preview_enabled, by contrast, does travel: it is part of
        // the player sync payload exported/imported above.)
        "anime_preset_index", "anime_all_media",
    )

    private val KNOWN_SECTIONS = setOf(
        "theme_settings", "theme", "poster_card_style", "custom_poster", "card_depth_style",
        "player_settings", "player", "stream_badge_settings", "stream_badges",
        "debrid_settings", "debrid", "tmdb_settings", "tmdb", "mdblist_settings", "mdblist",
        "meta_screen", "collection_layout", "continue_watching",
        "continue_watching_card_display", "app_background", "tracking_preferences",
        "trakt_comments", "subtitle_auto_sync", "subtitle_device_style", "details",
        "library_display", "home", "general", "p2p", "discord_rpc", "plugins",
        "smart_streams", "watched_threshold", "live_tv_preferences",
        "cloud_library_view", "app_font", "app_language",
        // Credential-free per-profile user data (backup-final2 C3 tail):
        // manual cloud fix-matches, ratings preferences, per-show shuffle.
        "cloud_fix_matches", "ratings_preferences", "shuffle_shows",
    )

    // Sections that apply to the whole device, not just the profile
    // (audit C4). `general` is listed because it carries the DNS
    // provider, update channel and download/search-history toggles.
    private val DEVICE_GLOBAL_SECTIONS = listOf(
        "general", "p2p", "discord_rpc", "app_language", "app_font",
        "watched_threshold",
    )

    internal val knownSectionNames: Set<String> get() = KNOWN_SECTIONS

    // Sections whose value is an opaque JSON-string payload, not an object.
    private val OPAQUE_PAYLOAD_SECTIONS = setOf(
        "poster_card_style", "card_depth_style", "meta_screen",
        "collection_layout", "continue_watching", "tracking_preferences",
        "library_display",
    )

    /**
     * Renames keys per [renames]; unmapped keys pass through. When both a
     * source and its target key are present, the target (native) value wins.
     */
    internal fun remapKeys(payload: JsonObject, renames: Map<String, String>): JsonObject {
        if (renames.isEmpty() || payload.keys.none { it in renames }) return payload
        val out = LinkedHashMap<String, JsonElement>()
        for ((key, value) in payload) {
            val target = renames[key]
            if (target == null) {
                out[key] = value
            } else if (target !in payload) {
                out[target] = value
            }
        }
        return JsonObject(out)
    }

    private fun isEmptySection(value: JsonElement): Boolean = when (value) {
        is JsonObject -> value.isEmpty()
        is JsonArray -> value.isEmpty()
        is JsonPrimitive -> value.contentOrNull.isNullOrBlank()
        else -> false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val _isImporting = MutableStateFlow(false)
    val isImporting: StateFlow<Boolean> = _isImporting.asStateFlow()

    // Pre-import snapshot of the current settings (audit C3), kept only in
    // memory: import is otherwise irreversible, and a snapshot file on disk
    // would be one more copy of the user's settings to leak. It is a plain
    // export, so it carries no credentials either. Cleared on undo.
    // The snapshot belongs to the profile that imported (backup-final C2):
    // import always targets the active profile, so undoing after a profile
    // switch would apply one profile's settings to another. Undo is only
    // offered/applied while that profile is active again, and
    // LocalAccountDataCleaner clears it on sign-out/account wipe so it can
    // never resurrect a wiped account's settings into a fresh one.
    private var undoSnapshot: String? = null
    private var undoOwnerProfileId: Int? = null
    // Stable identity of the owning profile, not just its index
    // (backup-final2 N1): profile indices are reused after deletion, so an
    // index-only owner would offer the deleted profile's snapshot to a
    // newly created profile that happens to reuse the index. Server id /
    // creation timestamp distinguish them; both are absent only for a
    // never-synced local profile, where name+index is the best available
    // identity and a same-name recreate remains a documented residual
    // (clearing on delete would need a ProfileRepository hook, which is
    // outside the backup scope of this change).
    private var undoOwnerIdentity: String? = null
    private val _undoAvailable = MutableStateFlow(false)
    val undoAvailable: StateFlow<Boolean> = _undoAvailable.asStateFlow()

    fun isUndoAvailableForProfile(profileId: Int): Boolean {
        if (undoSnapshot == null || undoOwnerProfileId != profileId) return false
        val owner = undoOwnerIdentity ?: return true
        // Identity can only be checked against the active profile; a
        // non-active index match is already refused by the id check above
        // when the caller passes the active id (the backup UI does).
        return profileId != ProfileRepository.activeProfileId ||
            owner == currentProfileIdentity()
    }

    internal fun stableProfileIdentity(
        serverId: String?,
        userId: String?,
        createdAt: String?,
        name: String?,
        profileIndex: Int,
    ): String = listOf(
        serverId.orEmpty().trim(),
        userId.orEmpty().trim(),
        createdAt.orEmpty().trim(),
        name.orEmpty().trim().lowercase(),
        profileIndex.toString(),
    ).joinToString("|")

    private fun currentProfileIdentity(): String {
        val profile = ProfileRepository.state.value.activeProfile
        return stableProfileIdentity(
            serverId = profile?.id,
            userId = profile?.userId,
            createdAt = profile?.createdAt,
            name = profile?.name,
            profileIndex = ProfileRepository.activeProfileId,
        )
    }

    fun isUndoAvailableForActiveProfile(): Boolean =
        isUndoAvailableForProfile(ProfileRepository.activeProfileId)

    fun clearUndoSnapshot() {
        undoSnapshot = null
        undoOwnerProfileId = null
        undoOwnerIdentity = null
        _undoAvailable.value = false
    }

    /** Filesystem-safe profile slug for the export filename (audit C4). */
    internal fun profileSlug(name: String?, profileIndex: Int): String {
        val slug = name.orEmpty().lowercase()
            .map { if (it.isLetterOrDigit()) it else '-' }
            .joinToString("")
            .replace(Regex("-+"), "-")
            .trim('-')
            .take(32)
            .trim('-')
        return slug.ifBlank { "profile-$profileIndex" }
    }

    private fun activeProfileName(): String? =
        ProfileRepository.state.value.activeProfile?.name?.trim()?.takeIf(String::isNotEmpty)

    fun exportFileName(): String {
        val date = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        val slug = profileSlug(activeProfileName(), ProfileRepository.activeProfileId)
        return "nuvio-settings-$slug-$date.json"
    }

    fun export(): String {
        // Gated in the object, not only in the backup UI (audit C5): an
        // export mid-import would capture half-applied state. The
        // pre-import snapshot uses exportInternal() directly.
        check(!_isImporting.value) { "export during import" }
        return exportInternal()
    }

    private fun exportInternal(): String {
        ensureRepositoriesLoaded()
        // Sync-payload sections (same payloads ProfileSettingsSync moves),
        // each emitted under its Desktop name and its Enhanced name/shape.
        val themePayload = ThemeSettingsStorage.exportToSyncPayload()
        val playerPayload = withoutProfileCredentials(
            PROFILE_PLAYER_SETTINGS_FEATURE,
            PlayerSettingsStorage.exportToSyncPayload(),
        )
        val badgePayload = StreamBadgeSettingsStorage.exportToSyncPayload()
        val debridPayload = withoutProfileCredentials(
            PROFILE_DEBRID_SETTINGS_FEATURE,
            DebridSettingsStorage.exportToSyncPayload(),
        )
        val tmdbPayload = withoutProfileCredentials(
            PROFILE_TMDB_SETTINGS_FEATURE,
            TmdbSettingsStorage.exportToSyncPayload(),
        )
        val mdblistPayload = withoutProfileCredentials(
            PROFILE_MDBLIST_SETTINGS_FEATURE,
            MdbListSettingsStorage.exportToSyncPayload(),
        )
        val settings = buildJsonObject {
            put("theme_settings", themePayload)
            put("theme", themePayload)
            put("poster_card_style", exportPayload(PosterCardStyleStorage.loadPayload()))
            put("custom_poster", exportCustomPosterSettings())
            put("card_depth_style", exportPayload(CardDepthStyleStorage.loadPayload()))
            put("player_settings", playerPayload)
            put("player", remapKeys(playerPayload, PLAYER_KEY_RENAMES.entries.associate { it.value to it.key }))
            put("stream_badge_settings", badgePayload)
            put("stream_badges", remapKeys(badgePayload, BADGE_KEY_RENAMES.entries.associate { it.value to it.key }))
            put("debrid_settings", debridPayload)
            put("debrid", remapKeys(debridPayload, DEBRID_KEY_RENAMES.entries.associate { it.value to it.key }))
            put("tmdb_settings", tmdbPayload)
            put("tmdb", remapKeys(tmdbPayload, TMDB_KEY_RENAMES.entries.associate { it.value to it.key }))
            put("mdblist_settings", mdblistPayload)
            put("mdblist", remapKeys(mdblistPayload, MDBLIST_KEY_RENAMES.entries.associate { it.value to it.key }))
            put("meta_screen", exportPayload(MetaScreenSettingsStorage.loadPayload()))
            put("collection_layout", exportPayload(CollectionMobileSettingsStorage.loadPayload()))
            put("continue_watching", exportContinueWatchingSettings())
            put("continue_watching_card_display", exportContinueWatchingCardDisplay())
            put("app_background", exportAppBackgroundSettings())
            put("tracking_preferences", exportPayload(TraktSettingsStorage.loadPayload()))
            put("trakt_comments", TraktCommentsStorage.exportToSyncPayload())
            // Enhanced extra sections that exist on Desktop.
            put("subtitle_auto_sync", exportAutoSyncSettings())
            // Per-device subtitle style travels only in explicit config transfer,
            // never in profile sync (see PlayerSettingsStorage syncKeys).
            exportSubtitleDeviceStyle()?.let { put("subtitle_device_style", it) }
            put("details", exportDetailsSettings())
            put("library_display", exportPayload(LibraryDisplaySettingsStorage.loadPayload()))
            put("home", exportHomeSettings())
            put("general", exportGeneralSettings())
            put("p2p", exportP2pSettings())
            put("discord_rpc", exportDiscordSettings())
            if (AppFeaturePolicy.pluginsEnabled) {
                put("plugins", exportPlugins())
            }
            // Ported settings in neither sync nor the old file (audit C2).
            put("smart_streams", exportSmartStreamSettings())
            put("watched_threshold", buildJsonObject {
                put("percent", WatchedThresholdSettings.currentPercent())
            })
            put("live_tv_preferences", exportLiveTvPreferences())
            put("cloud_library_view", buildJsonObject {
                put("poster_mode", CloudLibraryViewSettings.posterMode.value)
            })
            AppFont.installedName()?.trim()?.takeIf(String::isNotEmpty)?.let { fontName ->
                // Name only: the font file cannot travel (audit C2).
                put("app_font", buildJsonObject { put("custom_font_name", fontName) })
            }
            put("app_language", buildJsonObject {
                put("code", ThemeSettingsRepository.selectedAppLanguage.value.code)
            })
            // Credential-free per-profile user data (backup-final2 C3):
            // manual cloud fix-matches (lookup keys + chosen meta ids,
            // never poster/background URLs or file paths), ratings
            // preferences, and per-show shuffle settings.
            put("cloud_fix_matches", exportCloudFixMatches())
            put("ratings_preferences", exportRatingsPreferences())
            put("shuffle_shows", exportShuffleShows())
        }
        val root = buildJsonObject {
            put("format", FORMAT)
            put("version", VERSION)
            put("app_version", AppVersionConfig.VERSION_NAME)
            put("exported_at", Clock.System.now().toString())
            // Which profile this file belongs to (audit C4): shown in the
            // import confirmation, since import applies to the active one.
            activeProfileName()?.let { put("profile_name", it) }
            put("profile_index", ProfileRepository.activeProfileId)
            // Machine-readable device-global list (audit C4), mirroring
            // the _note prose so a future importer/UI can warn precisely.
            put(
                "device_global_sections",
                buildJsonArray {
                    DEVICE_GLOBAL_SECTIONS.forEach { add(JsonPrimitive(it)) }
                },
            )
            // JSON has no comments (audit C6): six sections appear twice,
            // once under each app's name/shape; hand-editing one copy
            // diverges silently because each app reads its own name first.
            put(
                "_note",
                "Settings only, never credentials. Library, watch data, addons, " +
                    "collections and Live TV sources are not included; they restore " +
                    "through account sync. Sections theme/player/stream_badges/" +
                    "debrid/tmdb/mdblist duplicate theme_settings/player_settings/" +
                    "stream_badge_settings/debrid_settings/tmdb_settings/" +
                    "mdblist_settings in the other app's shape - edit both copies " +
                    "or neither. DNS, update channel, Discord, P2P, download and " +
                    "search-history toggles, app language, font and watched " +
                    "threshold apply to the " +
                    "whole device, not just this profile. Local font/background " +
                    "image files are not included.",
            )
            // Belt and braces: scrub again so a future section cannot leak a
            // credential by accident.
            put(KEY_SETTINGS, scrubCredentials(settings))
        }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    fun parse(content: String): SettingsConfigImport? {
        if (content.length > MAX_IMPORT_CHARS) return null
        val root = runCatching {
            json.parseToJsonElement(content.removePrefix("\uFEFF").trim()) as? JsonObject
        }.getOrNull() ?: return null
        if (root.string("format") != FORMAT) return null
        // Enhanced accepts a missing/0 version; align so a file it accepts
        // is not rejected here. Future versions still refuse.
        val version = root.int("version") ?: 0
        if (version > VERSION) return null
        val settings = root[KEY_SETTINGS] as? JsonObject ?: return null
        // Never apply credentials from a file, whatever produced it.
        // Metadata is display-only in the confirm dialog (audit C3/C4);
        // cap it so a crafted file cannot flood the dialog.
        return SettingsConfigImport(
            settings = scrubCredentials(settings) as JsonObject,
            exportedAt = root.string("exported_at")?.trim()?.take(64)?.takeIf(String::isNotEmpty),
            appVersion = root.string("app_version")?.trim()?.take(64)?.takeIf(String::isNotEmpty),
            profileName = root.string("profile_name")?.trim()?.take(64)?.takeIf(String::isNotEmpty),
            profileIndex = root.int("profile_index")?.takeIf { it in 1..64 },
        )
    }

    fun startImport(settings: JsonObject) = startImport(settings, snapshotBefore = true)

    /** Restores the settings snapshot taken before the last import (C3). */
    fun undoLastImport() {
        if (_isImporting.value) return
        // Wrong-profile undo guard (backup-final C2): refuse rather than
        // apply the snapshot to whichever profile happens to be active.
        if (!isUndoAvailableForActiveProfile()) return
        val snapshot = undoSnapshot ?: return
        val parsed = parse(snapshot) ?: return
        clearUndoSnapshot()
        startImport(parsed.settings, snapshotBefore = false)
    }

    private fun startImport(settings: JsonObject, snapshotBefore: Boolean) {
        if (_isImporting.value) return
        _isImporting.value = true
        if (snapshotBefore) {
            // Snapshot first so a wrong/old file is undoable (audit C3).
            undoSnapshot = runCatching { exportInternal() }.getOrNull()
            undoOwnerProfileId =
                ProfileRepository.activeProfileId.takeIf { undoSnapshot != null }
            undoOwnerIdentity =
                currentProfileIdentity().takeIf { undoSnapshot != null }
            _undoAvailable.value = undoSnapshot != null
        }
        scope.launch {
            // Names of the sections that failed/were skipped, so "partial"
            // says what was lost instead of just that something was (C3).
            val failedSections = try {
                importAll(settings)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                null
            } finally {
                _isImporting.value = false
            }
            NuvioToastController.show(
                when {
                    failedSections == null ->
                        getString(Res.string.settings_backup_import_failed)
                    failedSections.isNotEmpty() -> getString(
                        Res.string.settings_backup_import_partial_sections,
                        failedSections.joinToString(", ").take(160),
                    )
                    else -> getString(Res.string.settings_backup_import_done)
                },
            )
        }
    }

    private suspend fun importAll(settings: JsonObject): List<String> {
        ensureRepositoriesLoaded()
        // Transactional validate-before-apply: every known section is
        // structurally validated (types, enum names, opaque payloads
        // parse, new-section entries well-formed and within caps) before
        // ANY section is applied, so a malformed section can never
        // half-apply and then fail. Invalid sections are skipped and
        // reported as partial; the pre-import snapshot/undo remains the
        // rollback for everything that did apply. Merge semantics: a
        // section/field absent from the file keeps its local value;
        // present fields replace (sync sections merge over the local
        // payload key-by-key, cloud fix-matches and shuffle merge
        // entry-by-entry and never delete local entries absent from
        // the file).
        val invalidSections = validateImportSections(settings)
        val failedSections = invalidSections.toMutableList()
        suspend fun section(key: String, block: suspend (JsonElement) -> Unit) {
            if (key in invalidSections) return
            val value = settings[key] ?: return
            try {
                block(value)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                failedSections += key
            }
        }

        // Cross-app sync-payload section: accept the Desktop name or the
        // Enhanced name, translate Enhanced inner keys to Desktop sync keys,
        // and refuse a payload with zero recognized keys — replaceFromSync
        // Payload first deletes every local sync key, so an untranslated or
        // empty foreign section would wipe local settings (audit C1/C2).
        // The block receives the translated payload merged over the local
        // one, so keys the other app does not carry keep their local value
        // instead of resetting (partial-overlap wipe, audit C2-C4).
        suspend fun syncSection(
            desktopKey: String,
            enhancedKey: String,
            renames: Map<String, String>,
            recognizedKeys: Set<String>?,
            localPayload: () -> JsonObject,
            block: suspend (JsonObject) -> Unit,
        ) {
            if (desktopKey in invalidSections && enhancedKey in invalidSections) return
            val value = settings[desktopKey]?.takeIf { desktopKey !in invalidSections }
                ?: settings[enhancedKey]?.takeIf { enhancedKey !in invalidSections }
                ?: return
            try {
                val translated = remapKeys(value.jsonObject, renames)
                val recognized = if (recognizedKeys != null) {
                    translated.keys.count { it in recognizedKeys }
                } else {
                    translated.keys.count { it !in ENHANCED_ONLY_PLAYER_KEYS }
                }
                if (recognized == 0) {
                    failedSections += desktopKey
                    return
                }
                block(JsonObject(localPayload() + translated))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                failedSections += desktopKey
            }
        }

        syncSection(
            "theme_settings", "theme", emptyMap(), THEME_SYNC_KEYS,
            localPayload = { ThemeSettingsStorage.exportToSyncPayload() },
        ) { merged ->
            ThemeSettingsStorage.replaceFromSyncPayload(merged)
            ThemeSettingsRepository.onProfileChanged()
        }
        // Enhanced carries the app language inside `theme` (sync-encoded);
        // Desktop used to drop it silently (audit C2/S5). An explicit
        // app_language section below wins over this legacy location.
        section("theme") { value ->
            val theme = value.jsonObject
            if (settings["app_language"] == null) {
                val code = runCatching { theme.decodeSyncString("selected_app_language") }
                    .getOrNull() ?: theme.string("selected_app_language")
                code?.let { applyAppLanguage(it) }
            }
            // Keys inside a known section that Desktop does not recognize
            // are dropped; count that as partial instead of full success.
            val unrecognized = theme.keys - THEME_SYNC_KEYS - "selected_app_language"
            if (unrecognized.any { !isEmptySection(theme.getValue(it)) }) {
                failedSections += "theme (unrecognized keys)"
            }
        }
        section("poster_card_style") { value ->
            value.payloadOrNull()?.let(PosterCardStyleStorage::savePayload)
            PosterCardStyleRepository.onProfileChanged()
        }
        section("custom_poster") { value -> importCustomPosterSettings(value.jsonObject) }
        section("card_depth_style") { value ->
            value.payloadOrNull()?.let(CardDepthStyleStorage::savePayload)
            CardDepthStyleRepository.onProfileChanged()
        }
        syncSection(
            "player_settings", "player", PLAYER_KEY_RENAMES, recognizedKeys = null,
            localPayload = { PlayerSettingsStorage.exportToSyncPayload() },
        ) { merged ->
            val localIntroDbApiKey = PlayerSettingsStorage.loadIntroDbApiKey()
            PlayerSettingsStorage.replaceFromSyncPayload(
                preservingLocalProfileCredentials(
                    PROFILE_PLAYER_SETTINGS_FEATURE,
                    merged,
                    PlayerSettingsStorage.exportToSyncPayload(),
                ),
            )
            localIntroDbApiKey?.let(PlayerSettingsStorage::saveIntroDbApiKey)
            PlayerSettingsRepository.onProfileChanged()
            // Older exports carried subtitle style inside player_settings; it no
            // longer syncs, so route those keys into the per-device record.
            // A subtitle_device_style section (imported later) wins over these.
            importSubtitleDeviceStyle(merged)
        }
        syncSection(
            "stream_badge_settings", "stream_badges", BADGE_KEY_RENAMES, BADGE_SYNC_KEYS,
            localPayload = { StreamBadgeSettingsStorage.exportToSyncPayload() },
        ) { merged ->
            StreamBadgeSettingsStorage.replaceFromSyncPayload(merged)
            StreamBadgeSettingsRepository.onProfileChanged()
            PinnedStreamSourcesRepository.onProfileChanged()
            SmartStreamSettingsRepository.onProfileChanged()
        }
        syncSection(
            "debrid_settings", "debrid", DEBRID_KEY_RENAMES, DEBRID_KEY_RENAMES.values.toSet(),
            localPayload = { DebridSettingsStorage.exportToSyncPayload() },
        ) { merged ->
            DebridSettingsStorage.replaceFromSyncPayload(
                preservingLocalProfileCredentials(
                    PROFILE_DEBRID_SETTINGS_FEATURE,
                    merged,
                    DebridSettingsStorage.exportToSyncPayload(),
                ),
            )
            DebridSettingsRepository.onProfileChanged()
        }
        syncSection(
            "tmdb_settings", "tmdb", TMDB_KEY_RENAMES, TMDB_KEY_RENAMES.values.toSet(),
            localPayload = { TmdbSettingsStorage.exportToSyncPayload() },
        ) { merged ->
            TmdbSettingsStorage.replaceFromSyncPayload(
                preservingLocalProfileCredentials(
                    PROFILE_TMDB_SETTINGS_FEATURE,
                    merged,
                    TmdbSettingsStorage.exportToSyncPayload(),
                ),
            )
            TmdbSettingsRepository.onProfileChanged()
        }
        syncSection(
            "mdblist_settings", "mdblist", MDBLIST_KEY_RENAMES, MDBLIST_KEY_RENAMES.values.toSet(),
            localPayload = { MdbListSettingsStorage.exportToSyncPayload() },
        ) { merged ->
            MdbListSettingsStorage.replaceFromSyncPayload(
                preservingLocalProfileCredentials(
                    PROFILE_MDBLIST_SETTINGS_FEATURE,
                    merged,
                    MdbListSettingsStorage.exportToSyncPayload(),
                ),
            )
            MdbListMetadataService.clearCache()
            MdbListSettingsRepository.onProfileChanged()
        }
        section("meta_screen") { value ->
            value.payloadOrNull()?.let(MetaScreenSettingsStorage::savePayload)
            MetaScreenSettingsRepository.onProfileChanged()
        }
        section("collection_layout") { value ->
            value.payloadOrNull()?.let(CollectionMobileSettingsStorage::savePayload)
            CollectionMobileSettingsRepository.onProfileChanged()
        }
        section("continue_watching") { value -> importContinueWatchingSettings(value) }
        section("continue_watching_card_display") { value -> importContinueWatchingCardDisplay(value.jsonObject) }
        section("app_background") { value -> importAppBackgroundSettings(value.jsonObject) }
        section("tracking_preferences") { value ->
            value.payloadOrNull()?.let(TraktSettingsStorage::savePayload)
            TrackingSettingsRepository.onProfileChanged()
        }
        section("trakt_comments") { value ->
            TraktCommentsStorage.replaceFromSyncPayload(value.jsonObject)
            TraktCommentsSettings.onProfileChanged()
        }
        section("subtitle_auto_sync") { value -> importAutoSyncSettings(value.jsonObject) }
        section("subtitle_device_style") { value -> importSubtitleDeviceStyle(value.jsonObject) }
        section("details") { value -> importDetailsSettings(value.jsonObject) }
        section("library_display") { value ->
            value.payloadOrNull()?.let(LibraryDisplaySettingsStorage::savePayload)
            LibraryDisplaySettingsRepository.onProfileChanged()
        }
        section("general") { value -> importGeneralSettings(value.jsonObject) }
        section("p2p") { value -> importP2pSettings(value.jsonObject) }
        section("discord_rpc") { value -> importDiscordSettings(value.jsonObject) }
        if (AppFeaturePolicy.pluginsEnabled) {
            section("plugins") { value -> importPlugins(value.jsonObject) }
        }
        section("smart_streams") { value -> importSmartStreamSettings(value.jsonObject) }
        section("watched_threshold") { value ->
            val percent = value.jsonObject.int("percent") ?: error("missing percent")
            WatchedThresholdSettings.setPercent(percent)
            // setPercent clamps; an out-of-range file value only partly applied.
            if (percent !in WatchedThresholdSettings.options.first()..WatchedThresholdSettings.options.last()) {
                error("watched threshold out of range")
            }
        }
        section("live_tv_preferences") { value -> importLiveTvPreferences(value.jsonObject) }
        section("cloud_library_view") { value ->
            value.jsonObject.boolean("poster_mode")?.let { posterMode ->
                if (CloudLibraryViewSettings.posterMode.value != posterMode) {
                    CloudLibraryViewSettings.toggle()
                }
            }
        }
        section("app_font") { value ->
            // The font file never travels; only flag a name mismatch so the
            // user knows to re-pick it instead of silently reverting (C2).
            val wanted = value.jsonObject.string("custom_font_name")?.trim()
            if (!wanted.isNullOrEmpty() && wanted != AppFont.installedName()?.trim()) {
                error("custom font file not included")
            }
        }
        section("app_language") { value ->
            value.jsonObject.string("code")?.let { applyAppLanguage(it) }
        }
        section("cloud_fix_matches") { value -> importCloudFixMatches(value.jsonObject) }
        section("ratings_preferences") { value -> importRatingsPreferences(value.jsonObject) }
        section("shuffle_shows") { value -> importShuffleShows(value.jsonObject) }
        section("home") { value -> importHomeSettings(value.jsonObject) }
        HomeRepository.applyCurrentSettings()
        // Unrecognized (or deliberately excluded credential-bearing) sections
        // with actual content mean the import was only partial; say so
        // instead of reporting full success (audit C7). Empty sections
        // (e.g. Enhanced's credential-free "omdb": {}) do not count.
        failedSections += settings.entries
            .filter { (key, value) -> key !in KNOWN_SECTIONS && !isEmptySection(value) }
            .map { it.key }
        return failedSections.distinct()
    }

    private fun ensureRepositoriesLoaded() {
        ThemeSettingsRepository.ensureLoaded()
        PosterCardStyleRepository.ensureLoaded()
        CustomPosterUrlRepository.ensureLoaded()
        CardDepthStyleRepository.ensureLoaded()
        PlayerSettingsRepository.ensureLoaded()
        AutoSyncPreferencesRepository.ensureLoaded()
        StreamBadgeSettingsRepository.ensureLoaded()
        DebridSettingsRepository.ensureLoaded()
        TmdbSettingsRepository.ensureLoaded()
        MdbListSettingsRepository.ensureLoaded()
        MetaScreenSettingsRepository.ensureLoaded()
        EpisodeShuffleRepository.ensureLoaded()
        ContinueWatchingPreferencesRepository.ensureLoaded()
        ContinueWatchingCardDisplayRepository.ensureLoaded()
        AppBackgroundRepository.ensureLoaded()
        LibraryDisplaySettingsRepository.ensureLoaded()
        EpisodeReleaseNotificationsRepository.ensureLoaded()
        DownloadsSettingsRepository.ensureLoaded()
        SearchHistoryRepository.ensureLoaded()
        DnsSettingsRepository.ensureLoaded()
        DiscordRichPresenceRepository.ensureLoaded()
        TrackingSettingsRepository.ensureLoaded()
        TraktCommentsSettings.ensureLoaded()
        CollectionMobileSettingsRepository.ensureLoaded()
        SmartStreamSettingsRepository.ensureLoaded()
        LiveTvRepository.ensureLoaded()
        // Ratings prefs sync their profile lazily; cloud metas load via
        // metaFor(null) in exportCloudFixMatches (ensureLoaded is private
        // there, and metaFor triggers it before the null check).
        UserRatingsRepository.isInAppRatingEnabled()
    }

    // ---- credential scrubbing ----

    private val credentialKeyTokens = setOf(
        "password", "passwd", "pwd", "token", "secret", "credential", "credentials",
        "apikey", "auth", "authorization", "privatekey", "accesskey", "sessionkey",
        "cookie", "bearer",
    )

    private fun isCredentialKey(key: String): Boolean {
        val normalized = key.lowercase()
        if (normalized in setOf("application_id", "client_id", "api_key")) return true
        val tokens = normalized.split('_', '-', '.').filter { it.isNotEmpty() }
        if (tokens.any { it in credentialKeyTokens }) return true
        // Joined forms like "apiKey" / "accessToken".
        // e.g. "animeskip_client_id" / "discord_application_id".
        if ("client" in tokens && "id" in tokens) return true
        if ("application" in tokens && "id" in tokens) return true
        val joined = normalized.replace("_", "").replace("-", "").replace(".", "")
        return joined.endsWith("apikey") || joined.endsWith("token") ||
            joined.endsWith("password") || joined.endsWith("secret") ||
            joined.endsWith("clientid") || joined.endsWith("applicationid")
    }

    private fun scrubCredentials(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(
            element.entries
                .filterNot { (key, _) -> isCredentialKey(key) }
                .associate { (key, value) -> key to scrubCredentials(value) },
        )
        is JsonArray -> JsonArray(element.map(::scrubCredentials))
        else -> element
    }

    // ---- small sections ----

    // Opaque payload sections travel as JSON strings, which the structural
    // scrub cannot see into; scrub credential keys inside them too, on both
    // export and import, so a hand-crafted file cannot smuggle one through.
    internal fun scrubPayloadString(payload: String): String {
        val parsed = runCatching { json.parseToJsonElement(payload) }.getOrNull() ?: return payload
        if (parsed !is JsonObject && parsed !is JsonArray) return payload
        return json.encodeToString(JsonElement.serializer(), scrubCredentials(parsed))
    }

    private fun exportPayload(payload: String?): JsonElement =
        JsonPrimitive(scrubPayloadString(payload?.trim().orEmpty()))

    private fun JsonElement.payloadOrNull(): String? =
        (this as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
            ?.let(::scrubPayloadString)

    private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.boolean(key: String): Boolean? = (get(key) as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.int(key: String): Int? = (get(key) as? JsonPrimitive)?.intOrNull

    private fun JsonObject.strings(key: String): List<String> =
        (get(key) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

    private fun exportCustomPosterSettings(): JsonObject = buildJsonObject {
        // A poster URL pattern can carry a key in its query string; drop the
        // pattern rather than export a possible credential.
        val pattern = CustomPosterUrlStorage.loadPattern().orEmpty().trim()
        val looksCredentialed = urlLooksCredentialed(pattern)
        put("pattern", if (looksCredentialed) "" else pattern)
        CustomPosterUrlStorage.loadEnabledScreens()?.let { screens ->
            put("enabled_screens", buildJsonArray { screens.sorted().forEach { add(JsonPrimitive(it)) } })
        }
    }

    private fun urlLooksCredentialed(url: String): Boolean {
        val lower = url.lowercase()
        // userinfo ("https://user:pass@host/…") or a credential query param.
        if (Regex("://[^/@\\s]+@").containsMatchIn(lower)) return true
        return listOf(
            "key=", "token=", "apikey=", "api_key=", "auth=", "secret=",
            "password=", "passwd=", "client_id=", "application_id=",
            "access_token=", "signature=", "sig=", "cookie=", "session=",
        ).any { marker -> lower.contains(marker) }
    }

    private fun importCustomPosterSettings(payload: JsonObject) {
        // Only overwrite fields actually present: an empty/partial section
        // must not wipe the existing pattern/screens.
        if ("pattern" in payload) {
            val pattern = payload.string("pattern")?.trim().orEmpty()
            if (pattern.isNotEmpty() && urlLooksCredentialed(pattern)) {
                error("custom poster pattern looked credentialed")
            }
            CustomPosterUrlStorage.savePattern(pattern.ifBlank { null })
        }
        if (payload["enabled_screens"] is JsonArray) {
            // [] is a real state (all screens off), not "unset".
            CustomPosterUrlStorage.saveEnabledScreens(
                CustomPosterScreen.storedKeys(payload.strings("enabled_screens").toSet()),
            )
        }
        CustomPosterUrlRepository.onProfileChanged()
    }

    private fun exportSubtitleDeviceStyle(): JsonObject? {
        val style = SubtitleDevicePreferencesRepository.load(ProfileRepository.activeProfileId)
            ?: return null
        return buildJsonObject {
            put("subtitle_text_color", encodeSyncString(style.textColor.toStorageHexString()))
            put("subtitle_background_color", encodeSyncString(style.backgroundColor.toStorageHexString()))
            put("subtitle_outline_color", encodeSyncString(style.outlineColor.toStorageHexString()))
            put("subtitle_outline_enabled", encodeSyncBoolean(style.outlineEnabled))
            put("subtitle_outline_width", encodeSyncInt(style.outlineWidth))
            put("subtitle_appearance", encodeSyncString(style.appearance.encode()))
            put("subtitle_bold", encodeSyncBoolean(style.bold))
            put("subtitle_font_size_sp", encodeSyncInt(style.fontSizeSp))
            put("subtitle_bottom_offset", encodeSyncInt(style.bottomOffset))
            put("subtitle_strip_sdh", encodeSyncBoolean(style.stripSdh))
            put("subtitle_use_forced_subtitles", encodeSyncBoolean(style.useForcedSubtitles))
            put(
                "subtitle_show_only_preferred_languages",
                encodeSyncBoolean(style.showOnlyPreferredLanguages),
            )
        }
    }

    private fun importSubtitleDeviceStyle(payload: JsonObject) {
        val profileId = ProfileRepository.activeProfileId
        val current = SubtitleDevicePreferencesRepository.load(profileId)
            ?: SubtitleStyleState.DEFAULT
        val imported = current.copy(
            textColor = payload.decodeSyncString("subtitle_text_color")
                ?.let(::subtitleColorFromStorage) ?: current.textColor,
            backgroundColor = payload.decodeSyncString("subtitle_background_color")
                ?.let(::subtitleColorFromStorage) ?: current.backgroundColor,
            outlineColor = payload.decodeSyncString("subtitle_outline_color")
                ?.let(::subtitleColorFromStorage) ?: current.outlineColor,
            outlineEnabled = payload.decodeSyncBoolean("subtitle_outline_enabled")
                ?: current.outlineEnabled,
            outlineWidth = payload.decodeSyncInt("subtitle_outline_width")
                ?: current.outlineWidth,
            appearance = payload.decodeSyncString("subtitle_appearance")
                ?.let(::decodeSubtitleAppearance) ?: current.appearance,
            bold = payload.decodeSyncBoolean("subtitle_bold") ?: current.bold,
            fontSizeSp = payload.decodeSyncInt("subtitle_font_size_sp") ?: current.fontSizeSp,
            bottomOffset = payload.decodeSyncInt("subtitle_bottom_offset")
                ?: current.bottomOffset,
            stripSdh = payload.decodeSyncBoolean("subtitle_strip_sdh") ?: current.stripSdh,
            useForcedSubtitles = payload.decodeSyncBoolean("subtitle_use_forced_subtitles")
                ?: current.useForcedSubtitles,
            showOnlyPreferredLanguages =
                payload.decodeSyncBoolean("subtitle_show_only_preferred_languages")
                    ?: current.showOnlyPreferredLanguages,
        )
        if (imported != current) {
            SubtitleDevicePreferencesRepository.save(profileId, imported)
            PlayerSettingsRepository.onProfileChanged()
        }
    }

    private fun exportAutoSyncSettings(): JsonObject = buildJsonObject {
        put("start_on_playback", AutoSyncPreferencesRepository.preferredSubtitleAutoSyncOnStart.value)
        put("aggressive_mode", AutoSyncPreferencesRepository.aggressiveMode.value)
        put("tolerance_ms", AutoSyncPreferencesRepository.syncToleranceMs.value)
    }

    private fun importAutoSyncSettings(payload: JsonObject) {
        payload.boolean("start_on_playback")?.let(AutoSyncPreferencesRepository::setPreferredSubtitleAutoSyncOnStart)
        payload.boolean("aggressive_mode")?.let(AutoSyncPreferencesRepository::setAggressiveMode)
        payload.int("tolerance_ms")?.let(AutoSyncPreferencesRepository::setSyncToleranceMs)
    }

    private fun exportDetailsSettings(): JsonObject = buildJsonObject {
        put("episode_shuffle_available", EpisodeShuffleRepository.uiState.value.available)
        SeasonViewModeStorage.load()?.let { put("season_view_mode", SeasonViewMode.persist(it)) }
    }

    private fun importDetailsSettings(payload: JsonObject) {
        payload.boolean("episode_shuffle_available")?.let { available ->
            if (EpisodeShuffleRepository.uiState.value.available != available) {
                EpisodeShuffleRepository.setAvailable(available)
            }
        }
        SeasonViewMode.parse(payload.string("season_view_mode"))?.let(SeasonViewModeStorage::save)
    }

    private fun exportContinueWatchingSettings(): JsonElement {
        val payload = ContinueWatchingPreferencesStorage.loadPayload()?.trim().orEmpty()
        if (payload.isEmpty()) return JsonPrimitive("")
        val parsed = runCatching { json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
            ?: return JsonPrimitive(payload)
        // Dismissed Next-Up keys are watch data, not a setting.
        return JsonPrimitive(
            json.encodeToString(
                JsonObject.serializer(),
                scrubCredentials(JsonObject(parsed - DISMISSED_NEXT_UP_KEYS)) as JsonObject,
            ),
        )
    }

    private fun importContinueWatchingSettings(value: JsonElement) {
        val imported = value.payloadOrNull() ?: return
        val importedObject = runCatching { json.parseToJsonElement(imported) as? JsonObject }.getOrNull()
        val merged = if (importedObject == null) {
            imported
        } else {
            val localDismissed = ContinueWatchingPreferencesStorage.loadPayload()
                ?.let { local -> runCatching { json.parseToJsonElement(local) as? JsonObject }.getOrNull() }
                ?.get(DISMISSED_NEXT_UP_KEYS)
            val result = (scrubCredentials(importedObject) as JsonObject).toMutableMap()
            if (localDismissed != null) result[DISMISSED_NEXT_UP_KEYS] = localDismissed else result.remove(DISMISSED_NEXT_UP_KEYS)
            json.encodeToString(JsonObject.serializer(), JsonObject(result))
        }
        ContinueWatchingPreferencesStorage.savePayload(merged)
        ContinueWatchingPreferencesRepository.onProfileChanged()
    }

    private fun exportContinueWatchingCardDisplay(): JsonObject = buildJsonObject {
        val state = ContinueWatchingCardDisplayRepository.uiState.value
        put("show_title", state.showTitle)
        put("show_status_badge", state.showStatusBadge)
    }

    private fun importContinueWatchingCardDisplay(payload: JsonObject) {
        payload.boolean("show_title")?.let(ContinueWatchingCardDisplayRepository::setShowTitle)
        payload.boolean("show_status_badge")?.let(ContinueWatchingCardDisplayRepository::setShowStatusBadge)
    }

    private fun exportAppBackgroundSettings(): JsonObject = buildJsonObject {
        // Reload first: config is profile-scoped and the host effect may not
        // have fired yet after a profile switch (stale-profile export).
        AppBackgroundRepository.reload()
        val config = AppBackgroundRepository.config.value
        put("glass_enabled", config.glassEnabled)
        put("glass_preset", config.glassPreset.name)
        // A local image file cannot travel; a URL can, unless it carries a
        // credential in its query string or userinfo.
        put("background_source", config.source.name)
        if (config.source == AppBackgroundSource.URL && !urlLooksCredentialed(config.url)) {
            put("background_url", config.url)
        }
        // LOCAL: only the source name travels, so import can report partial
        // instead of silently keeping whatever background is there (C2).
    }

    private fun importAppBackgroundSettings(payload: JsonObject) {
        // Reload first so partial updates merge onto the active profile's
        // config, not a stale in-memory one saved under its key.
        AppBackgroundRepository.reload()
        payload.boolean("glass_enabled")?.let(AppBackgroundRepository::setGlassEnabled)
        payload.string("glass_preset")
            ?.let { stored -> GlassUiPreset.entries.firstOrNull { it.name == stored } }
            ?.let(AppBackgroundRepository::setGlassPreset)
        val url = payload.string("background_url")?.trim()
            ?.takeIf {
                it.isNotBlank() && !urlLooksCredentialed(it) &&
                    it.startsWith("https://", ignoreCase = true)
            }
        when {
            // setUrl also switches the source to URL (audit S4, verified).
            url != null -> AppBackgroundRepository.setUrl(url)
            payload.string("background_source") == AppBackgroundSource.NONE.name ->
                AppBackgroundRepository.clear()
            payload.string("background_source") == AppBackgroundSource.LOCAL.name ->
                error("local background image not included")
            payload.string("background_url") != null ->
                error("background url was credentialed or not https")
        }
    }

    private fun exportHomeSettings(): JsonObject {
        val state = HomeCatalogSettingsRepository.uiState.value
        val snapshot = HomeCatalogSettingsRepository.snapshot()
        val catalogs = HomeCatalogSettingsRepository.exportToSyncPayload().let { payload ->
            payload.copy(items = payload.items.filterNot { it.isCollection || it.key.startsWith(COLLECTION_KEY_PREFIX) })
        }
        return buildJsonObject {
            put("hero_enabled", snapshot.heroEnabled)
            put("hero_style", snapshot.heroStyle.storageValue)
            put("hero_trailer_start_delay_seconds", state.heroTrailerStartDelaySeconds)
            put("hero_trailer_start_unmuted", state.heroTrailerStartUnmuted)
            put(
                "hero_sources",
                buildJsonArray {
                    snapshot.preferences
                        .filter { (key, preference) -> preference.heroSourceEnabled && !key.startsWith(COLLECTION_KEY_PREFIX) }
                        .keys
                        .sorted()
                        .forEach { add(JsonPrimitive(it)) }
                },
            )
            put("catalogs", json.encodeToJsonElement(SyncHomeCatalogPayload.serializer(), catalogs))
        }
    }

    private fun importHomeSettings(payload: JsonObject) {
        (payload["catalogs"] as? JsonObject)?.let { catalogsJson ->
            val catalogs = json.decodeFromJsonElement(SyncHomeCatalogPayload.serializer(), catalogsJson)
            HomeCatalogSettingsRepository.applyFromRemote(
                catalogs.copy(items = catalogs.items.filterNot { it.isCollection || it.key.startsWith(COLLECTION_KEY_PREFIX) }),
            )
        }
        payload.boolean("hero_enabled")?.let(HomeCatalogSettingsRepository::setHeroEnabled)
        payload.string("hero_style")?.let { HomeCatalogSettingsRepository.setHeroStyle(HomeHeroStyle.fromStorageValue(it)) }
        payload.int("hero_trailer_start_delay_seconds")?.let(HomeCatalogSettingsRepository::setHeroTrailerStartDelaySeconds)
        payload.boolean("hero_trailer_start_unmuted")?.let(HomeCatalogSettingsRepository::setHeroTrailerStartUnmuted)
        if (payload["hero_sources"] is JsonArray) {
            val heroSources = payload.strings("hero_sources").toSet()
            HomeCatalogSettingsRepository.snapshot().preferences
                .filter { (key, preference) -> preference.heroSourceEnabled && key !in heroSources }
                .keys
                .forEach { HomeCatalogSettingsRepository.setHeroSourceEnabled(it, false) }
            heroSources.forEach { HomeCatalogSettingsRepository.setHeroSourceEnabled(it, true) }
        }
        HomeCatalogSettingsSyncService.triggerPush()
    }

    private fun exportGeneralSettings(): JsonObject = buildJsonObject {
        put("episode_release_alerts_enabled", EpisodeReleaseNotificationsRepository.uiState.value.isEnabled)
        put("allow_mobile_data_downloads", DownloadsSettingsRepository.allowMobileDataDownloads.value)
        put("show_download_button", DownloadsSettingsRepository.showDownloadButton.value)
        put("smart_downloads_enabled", DownloadsSettingsRepository.smartDownloadsPreferences.value.enabled)
        put("smart_downloads_auto_delete_watched", DownloadsSettingsRepository.smartDownloadsPreferences.value.autoDeleteWatched)
        put("smart_downloads_auto_download_next", DownloadsSettingsRepository.smartDownloadsPreferences.value.autoDownloadNext)
        put("smart_downloads_auto_download_trigger_percent", DownloadsSettingsRepository.smartDownloadsPreferences.value.autoDownloadTriggerPercent)
        put("smart_downloads_source_scope", DownloadsSettingsRepository.smartDownloadsPreferences.value.sourceScope.name)
        put(
            "smart_downloads_selected_addons",
            buildJsonArray {
                DownloadsSettingsRepository.smartDownloadsPreferences.value.selectedAddons.sorted()
                    .forEach { add(JsonPrimitive(it)) }
            },
        )
        put(
            "smart_downloads_selected_plugins",
            buildJsonArray {
                DownloadsSettingsRepository.smartDownloadsPreferences.value.selectedPlugins.sorted()
                    .forEach { add(JsonPrimitive(it)) }
            },
        )
        put("background_downloads", DownloadsSettingsRepository.backgroundDownloads.value)
        put("preferred_download_resolution", DownloadsSettingsRepository.preferredResolution.value.name)
        DownloadConcurrencyLimit.entries.forEach { limit ->
            put(limit.storageKey, DownloadsSettingsRepository.concurrencyLimit(limit))
        }
        // Only the on/off choice; the search terms themselves never travel.
        put("search_history_enabled", SearchHistoryRepository.enabled.value)
        if (DnsSettingsRepository.isSupported) {
            put("dns_provider", DnsSettingsRepository.provider.value.storageId)
        }
        if (AppUpdaterPlatform.isSupported) {
            put("update_channel", UpdatePreferences.shared.channel.value.storedValue)
        }
    }

    private fun importGeneralSettings(payload: JsonObject) {
        payload.boolean("episode_release_alerts_enabled")?.let(EpisodeReleaseNotificationsRepository::applyFromSyncEnabled)
        payload.boolean("allow_mobile_data_downloads")?.let(DownloadsSettingsRepository::setAllowMobileDataDownloads)
        payload.boolean("show_download_button")?.let(DownloadsSettingsRepository::setShowDownloadButton)
        payload.boolean("smart_downloads_enabled")?.let(DownloadsSettingsRepository::setSmartDownloadsEnabled)
        payload.boolean("smart_downloads_auto_delete_watched")?.let(DownloadsSettingsRepository::setSmartAutoDeleteWatched)
        payload.boolean("smart_downloads_auto_download_next")?.let(DownloadsSettingsRepository::setSmartAutoDownloadNext)
        payload.int("smart_downloads_auto_download_trigger_percent")?.let(DownloadsSettingsRepository::setSmartAutoDownloadTriggerPercent)
        payload.string("smart_downloads_source_scope")
            ?.let { stored -> StreamAutoPlaySource.entries.firstOrNull { it.name == stored } }
            ?.let(DownloadsSettingsRepository::setSmartSourceScope)
        if (payload["smart_downloads_selected_addons"] is JsonArray) {
            DownloadsSettingsRepository.setSmartSelectedAddons(payload.strings("smart_downloads_selected_addons").toSet())
        }
        if (payload["smart_downloads_selected_plugins"] is JsonArray) {
            DownloadsSettingsRepository.setSmartSelectedPlugins(payload.strings("smart_downloads_selected_plugins").toSet())
        }
        payload.boolean("background_downloads")?.let(DownloadsSettingsRepository::setBackgroundDownloads)
        payload.string("preferred_download_resolution")?.let {
            DownloadsSettingsRepository.setPreferredResolution(DownloadPreferredResolution.fromStorage(it))
        }
        DownloadConcurrencyLimit.entries.forEach { limit ->
            payload.int(limit.storageKey)?.let { DownloadsSettingsRepository.setConcurrencyLimit(limit, it) }
        }
        payload.boolean("search_history_enabled")?.let(SearchHistoryRepository::setEnabled)
        if (DnsSettingsRepository.isSupported) {
            payload.string("dns_provider")?.let { DnsSettingsRepository.setProvider(DnsProvider.fromStorage(it)) }
        }
        if (AppUpdaterPlatform.isSupported) {
            UpdateChannel.fromStoredValue(payload.string("update_channel"))?.let(UpdatePreferences.shared::setChannel)
        }
    }

    private fun exportP2pSettings(): JsonObject = buildJsonObject {
        P2pSettingsStorage.loadP2pEnabled()?.let { put("p2p_enabled", it) }
        P2pSettingsStorage.loadEnableUpload()?.let { put("enable_upload", it) }
        P2pSettingsStorage.loadHideTorrentStats()?.let { put("hide_torrent_stats", it) }
        P2pSettingsStorage.loadTorrentProfile()?.let { put("torrent_profile", it) }
        P2pSettingsStorage.loadCacheSize()?.let { put("cache_size", it) }
    }

    private fun importP2pSettings(payload: JsonObject) {
        payload.boolean("p2p_enabled")?.let(P2pSettingsStorage::saveP2pEnabled)
        payload.boolean("enable_upload")?.let(P2pSettingsStorage::saveEnableUpload)
        payload.boolean("hide_torrent_stats")?.let(P2pSettingsStorage::saveHideTorrentStats)
        payload.string("torrent_profile")?.let(P2pSettingsStorage::saveTorrentProfile)
        payload.string("cache_size")?.let(P2pSettingsStorage::saveCacheSize)
        P2pSettingsRepository.onProfileChanged()
    }

    private fun exportDiscordSettings(): JsonObject = buildJsonObject {
        put("enabled", DiscordRichPresenceRepository.enabled.value)
        put(
            "settings",
            json.encodeToJsonElement(
                DiscordRichPresenceSettings.serializer(),
                DiscordRichPresenceRepository.settings.value,
            ),
        )
    }

    private fun importDiscordSettings(payload: JsonObject) {
        // Desktop shape: {enabled, settings:{...}}. Enhanced files carry the
        // settings fields at the top level; accept those too (unknown fields
        // are ignored, and application_id was already scrubbed).
        val settingsElement = (payload["settings"] as? JsonObject) ?: payload
        val settings = runCatching {
            json.decodeFromJsonElement(DiscordRichPresenceSettings.serializer(), settingsElement)
        }.getOrNull()
        if (settings != null) {
            DiscordRichPresenceRepository.setActivityType(DiscordActivityType.fromValue(settings.activityType))
            DiscordRichPresenceRepository.setShowTitleAsName(settings.showTitleAsName)
            DiscordRichPresenceRepository.setShowPoster(settings.showPoster)
            DiscordRichPresenceRepository.setShowPlaybackState(settings.showPlaybackState)
            DiscordRichPresenceRepository.setShowTimestamps(settings.showTimestamps)
            DiscordRichPresenceRepository.setShowImdbButton(settings.showImdbButton)
            DiscordRichPresenceRepository.setHideOnPause(settings.hideOnPause)
        }
        payload.boolean("enabled")?.let(DiscordRichPresenceRepository::setEnabled)
    }

    // ---- ported settings with no sync payload (audit C2) ----

    private fun exportSmartStreamSettings(): JsonObject {
        val settings = SmartStreamSettingsRepository.state.value
        val filters = settings.filters
        fun <T : Enum<T>> names(values: Set<T>) =
            buildJsonArray { values.map { it.name }.sorted().forEach { add(JsonPrimitive(it)) } }
        return buildJsonObject {
            put("sort_mode", settings.sortMode.name)
            put("remember_choices", settings.rememberChoices)
            put("resolution_limit", settings.resolutionLimit.name)
            put("auto_play", settings.autoPlay)
            put("smart_sorting", settings.smartSorting)
            put("filter_resolutions", names(filters.resolutions))
            put("filter_hdr", names(filters.hdr))
            put("filter_codecs", names(filters.codecs))
            put("filter_audio", names(filters.audio))
            put("filter_sources", names(filters.sources))
            filters.maxSizeGb?.let { put("filter_max_size_gb", it) }
            put("filter_instant_only", filters.instantOnly)
            put("filter_hide_low_quality", filters.hideLowQuality)
        }
    }

    private fun importSmartStreamSettings(payload: JsonObject) {
        var fullyApplied = true
        fun <T : Enum<T>> enumValue(key: String, entries: List<T>, current: T): T {
            val name = payload.string(key) ?: return current
            return entries.firstOrNull { it.name == name } ?: run {
                fullyApplied = false
                current
            }
        }
        fun <T : Enum<T>> enumSet(key: String, entries: List<T>, current: Set<T>): Set<T> {
            if (payload[key] !is JsonArray) return current
            val names = payload.strings(key)
            val parsed = entries.filter { it.name in names }.toSet()
            if (parsed.size != names.distinct().size) fullyApplied = false
            return parsed
        }
        SmartStreamSettingsRepository.update { current ->
            val filters = current.filters
            current.copy(
                sortMode = enumValue("sort_mode", SmartSortMode.entries, current.sortMode),
                rememberChoices = payload.boolean("remember_choices") ?: current.rememberChoices,
                resolutionLimit = enumValue(
                    "resolution_limit", SmartResolutionLimit.entries, current.resolutionLimit,
                ),
                autoPlay = payload.boolean("auto_play") ?: current.autoPlay,
                smartSorting = payload.boolean("smart_sorting") ?: current.smartSorting,
                filters = SmartStreamFilters(
                    resolutions = enumSet("filter_resolutions", SmartResolution.entries, filters.resolutions),
                    hdr = enumSet("filter_hdr", SmartHdrFilter.entries, filters.hdr),
                    codecs = enumSet("filter_codecs", SmartCodec.entries, filters.codecs),
                    audio = enumSet("filter_audio", SmartAudio.entries, filters.audio),
                    sources = enumSet("filter_sources", SmartSource.entries, filters.sources),
                    maxSizeGb = if ("filter_max_size_gb" in payload) {
                        payload.int("filter_max_size_gb")?.takeIf { it > 0 }
                    } else {
                        filters.maxSizeGb
                    },
                    instantOnly = payload.boolean("filter_instant_only") ?: filters.instantOnly,
                    hideLowQuality = payload.boolean("filter_hide_low_quality") ?: filters.hideLowQuality,
                ),
            )
        }
        if (!fullyApplied) error("unrecognized smart stream values")
    }

    /**
     * Channel ids are hashes / provider stream ids, never URLs. Reject
     * anything URL-shaped so a crafted file cannot plant a credentialed
     * playlist/stream URL in the favorites blob and have a later export
     * carry it back out.
     */
    internal fun sanitizeChannelIds(ids: List<String>): List<String> =
        ids.map(String::trim)
            .filter { id ->
                id.isNotEmpty() && id.length <= 128 &&
                    id.none { it.isWhitespace() } &&
                    "://" !in id && '?' !in id && '@' !in id
            }
            .distinct()
            .take(2_000)

    private fun exportLiveTvPreferences(): JsonObject {
        // Non-credential prefs only: playlist URLs and Xtream/Stalker
        // settings stay behind, exactly like the sources themselves.
        val state = LiveTvRepository.uiState.value
        return buildJsonObject {
            put("navigation_enabled", state.isNavigationEnabled)
            put("epg_auto_detect_enabled", state.isEpgAutoDetectEnabled)
            put("channel_view_mode", if (state.isChannelGridEnabled) "grid" else "list")
            put(
                "favorite_channel_ids",
                buildJsonArray {
                    sanitizeChannelIds(state.favoriteChannelIds.sorted())
                        .forEach { add(JsonPrimitive(it)) }
                },
            )
            put(
                "recent_channel_ids",
                buildJsonArray {
                    sanitizeChannelIds(state.recentChannelIds)
                        .forEach { add(JsonPrimitive(it)) }
                },
            )
        }
    }

    private fun importLiveTvPreferences(payload: JsonObject) {
        payload.boolean("navigation_enabled")?.let(LiveTvRepository::setNavigationEnabled)
        payload.boolean("epg_auto_detect_enabled")?.let(LiveTvRepository::setEpgAutoDetectEnabled)
        payload.string("channel_view_mode")?.let { mode ->
            when (mode) {
                "grid" -> LiveTvRepository.setChannelGridEnabled(true)
                "list" -> LiveTvRepository.setChannelGridEnabled(false)
                else -> error("unrecognized channel view mode")
            }
        }
        if (payload["favorite_channel_ids"] is JsonArray) {
            val wanted = sanitizeChannelIds(payload.strings("favorite_channel_ids")).toSet()
            // No bulk setter exists; toggle the difference so the loaded
            // in-memory state and the stored blob stay in agreement.
            val current = LiveTvRepository.uiState.value.favoriteChannelIds
            (current - wanted).forEach(LiveTvRepository::toggleFavoriteChannel)
            (wanted - current).forEach(LiveTvRepository::toggleFavoriteChannel)
        }
        if (payload["recent_channel_ids"] is JsonArray) {
            // Storage-only: LiveTvRepository has no recents setter/reload,
            // so a loaded repository keeps showing its in-memory recents
            // until the next profile load. Persisted value is correct.
            val recents = sanitizeChannelIds(payload.strings("recent_channel_ids")).take(30)
            LiveTvStorage.saveRecentChannelIdsBlob(recents.joinToString("\n"))
        }
    }

    private fun applyAppLanguage(code: String) {
        val language = AppLanguage.entries.firstOrNull { it.code.equals(code.trim(), ignoreCase = true) }
            ?: error("unrecognized app language")
        ThemeSettingsRepository.setAppLanguage(language)
    }


    // ---- validate-before-apply (transactional import) ----

    /**
     * Structural validation of every known section present in [settings],
     * run before anything is applied. Returns the names of sections that
     * must be skipped (reported as partial). Unknown sections are not
     * invalid here; they are reported separately as unrecognized.
     * Deliberately conservative: only shapes that would throw or
     * half-apply mid-section are rejected; unknown inner keys are
     * ignored by the importers as before (forward compatibility).
     */
    internal fun validateImportSections(settings: JsonObject): List<String> {
        val invalid = mutableListOf<String>()
        for ((key, value) in settings) {
            if (key !in KNOWN_SECTIONS) continue
            val ok = when {
                key in OPAQUE_PAYLOAD_SECTIONS || key == "continue_watching" -> {
                    val payload = (value as? JsonPrimitive)?.contentOrNull?.trim()
                    payload.isNullOrEmpty() ||
                        runCatching { json.parseToJsonElement(payload) }
                            .getOrNull() is JsonObject
                }
                value !is JsonObject -> false
                key == "cloud_fix_matches" -> decodeCloudFixMatches(value) != null
                key == "ratings_preferences" -> decodeRatingsPreferences(value) != null
                key == "shuffle_shows" -> decodeShuffleShows(value) != null
                key == "watched_threshold" -> value.int("percent") != null
                key == "app_language" -> value.string("code")?.let { code ->
                    AppLanguage.entries.any { it.code.equals(code.trim(), ignoreCase = true) }
                } ?: true
                key == "live_tv_preferences" -> value.string("channel_view_mode")
                    ?.let { it == "grid" || it == "list" } ?: true
                key == "smart_streams" -> smartStreamValuesValid(value)
                else -> true
            }
            if (!ok) invalid += key
        }
        return invalid
    }

    private fun smartStreamValuesValid(payload: JsonObject): Boolean {
        fun <T : Enum<T>> enumOk(key: String, entries: List<T>): Boolean =
            payload.string(key)?.let { name -> entries.any { it.name == name } } ?: true
        fun <T : Enum<T>> setOk(key: String, entries: List<T>): Boolean {
            if (payload[key] !is JsonArray) return payload[key] == null
            return payload.strings(key).all { name -> entries.any { it.name == name } }
        }
        return enumOk("sort_mode", SmartSortMode.entries) &&
            enumOk("resolution_limit", SmartResolutionLimit.entries) &&
            setOk("filter_resolutions", SmartResolution.entries) &&
            setOk("filter_hdr", SmartHdrFilter.entries) &&
            setOk("filter_codecs", SmartCodec.entries) &&
            setOk("filter_audio", SmartAudio.entries) &&
            setOk("filter_sources", SmartSource.entries)
    }

    // ---- cloud fix-matches / ratings prefs / per-show shuffle (C3) ----

    // Caps keep a crafted file from turning import into unbounded work
    // on low-end hardware (Surface Go 2); real manual-match/shuffle
    // counts are far below these.
    private const val MAX_CLOUD_FIX_MATCH_KEYS = 2_000
    private const val MAX_SHUFFLE_SHOWS = 1_000

    internal data class CloudFixMatchEntry(
        val keys: List<String>,
        val meta: CloudTitleMeta,
    )

    private fun isValidLookupKey(key: String): Boolean =
        key.length in 3..200 && '|' in key &&
            "://" !in key && key.none { it.isISOControl() }

    internal fun encodeCloudFixMatches(entries: List<CloudFixMatchEntry>): JsonObject =
        buildJsonObject {
            put(
                "entries",
                buildJsonArray {
                    entries.forEach { entry ->
                        add(
                            buildJsonObject {
                                put(
                                    "keys",
                                    buildJsonArray {
                                        entry.keys.sorted().forEach { add(JsonPrimitive(it)) }
                                    },
                                )
                                put("tmdb_id", entry.meta.tmdbId)
                                entry.meta.imdbId?.let { put("imdb_id", it) }
                                put("type", entry.meta.type)
                                put("name", entry.meta.name.take(200))
                                entry.meta.year?.let { put("year", it) }
                                entry.meta.genreIds?.take(20)?.let { genres ->
                                    put(
                                        "genre_ids",
                                        buildJsonArray { genres.forEach { add(JsonPrimitive(it)) } },
                                    )
                                }
                                // poster/background URLs deliberately omitted:
                                // they are re-derivable cache, not user data,
                                // and URLs are a credential-smuggling vector.
                            },
                        )
                    }
                },
            )
        }

    /** Null = structurally invalid section (skip whole section). */
    internal fun decodeCloudFixMatches(payload: JsonObject): List<CloudFixMatchEntry>? {
        val array = payload["entries"] as? JsonArray ?: return null
        var totalKeys = 0
        val out = mutableListOf<CloudFixMatchEntry>()
        for (element in array) {
            val entry = element as? JsonObject ?: return null
            val keys = entry.strings("keys").distinct()
            if (keys.isEmpty() || keys.any { !isValidLookupKey(it) }) return null
            totalKeys += keys.size
            if (totalKeys > MAX_CLOUD_FIX_MATCH_KEYS) return null
            val tmdbId = entry.int("tmdb_id") ?: return null
            if (tmdbId < 0) return null
            val type = entry.string("type") ?: "movie"
            if (type !in setOf("movie", "series", "tv")) return null
            val imdbId = entry.string("imdb_id")
            if (imdbId != null && !Regex("tt[0-9]+").matches(imdbId)) return null
            val year = entry.int("year")
            if (year != null && year !in 1800..2200) return null
            out += CloudFixMatchEntry(
                keys = keys,
                meta = CloudTitleMeta(
                    tmdbId = tmdbId,
                    imdbId = imdbId,
                    type = type,
                    name = entry.string("name")?.take(200).orEmpty(),
                    year = year,
                    genreIds = (entry["genre_ids"] as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }
                        ?.take(20),
                    manual = true,
                ),
            )
        }
        return out
    }

    private fun exportCloudFixMatches(): JsonObject {
        // metaFor(null) triggers the repository's private ensureLoaded()
        // for the active profile before returning null.
        CloudMetadataRepository.metaFor(null)
        val manual = CloudMetadataRepository.metas.value
            .filter { (key, meta) -> meta.manual && isValidLookupKey(key) }
        // Group keys sharing one chosen meta (override() writes the same
        // meta under every lookup/legacy key) to keep the file small.
        val grouped = manual.entries.groupBy { (_, meta) ->
            listOf(
                meta.tmdbId.toString(), meta.imdbId.orEmpty(), meta.type,
                meta.name, meta.year?.toString().orEmpty(),
            ).joinToString("|")
        }
        val entries = grouped.values
            .map { group ->
                CloudFixMatchEntry(
                    keys = group.map { it.key }.sorted(),
                    meta = group.first().value,
                )
            }
            .sortedBy { it.keys.firstOrNull().orEmpty() }
        var budget = MAX_CLOUD_FIX_MATCH_KEYS
        val capped = entries.mapNotNull { entry ->
            if (budget <= 0) return@mapNotNull null
            val keys = entry.keys.take(budget)
            budget -= keys.size
            entry.copy(keys = keys)
        }
        return encodeCloudFixMatches(capped)
    }

    private suspend fun importCloudFixMatches(payload: JsonObject) {
        val entries = decodeCloudFixMatches(payload) ?: error("invalid cloud fix-matches")
        // Merge: file entries win per lookup key; local manual matches
        // absent from the file are kept (never a replace/wipe).
        // tmdbId 0 = manual unmatch. Note override() resolves a missing
        // IMDb id over the network for found entries; entries exported
        // by Desktop normally carry imdb_id once resolved.
        entries.forEach { entry ->
            CloudMetadataRepository.override(
                entry.keys,
                entry.meta.takeIf { it.tmdbId > 0 },
            )
        }
    }

    internal data class RatingsPreferences(
        val inAppRatingEnabled: Boolean?,
        val disabledProviders: List<String>?,
    )

    internal fun encodeRatingsPreferences(prefs: RatingsPreferences): JsonObject =
        buildJsonObject {
            prefs.inAppRatingEnabled?.let { put("in_app_rating_enabled", it) }
            prefs.disabledProviders?.let { disabled ->
                put(
                    "disabled_providers",
                    buildJsonArray { disabled.sorted().forEach { add(JsonPrimitive(it)) } },
                )
            }
        }

    internal fun decodeRatingsPreferences(payload: JsonObject): RatingsPreferences? {
        val disabled = payload["disabled_providers"]
        if (disabled != null && disabled !is JsonArray) return null
        val disabledIds = disabled?.let { payload.strings("disabled_providers") }
        if (disabledIds != null &&
            disabledIds.any { it.length !in 1..32 || it.any { c -> c.isWhitespace() } }
        ) {
            return null
        }
        return RatingsPreferences(
            inAppRatingEnabled = payload.boolean("in_app_rating_enabled"),
            disabledProviders = disabledIds?.distinct(),
        )
    }

    private fun exportRatingsPreferences(): JsonObject {
        UserRatingsRepository.isInAppRatingEnabled() // syncs profile
        val state = UserRatingsRepository.uiState.value
        return encodeRatingsPreferences(
            RatingsPreferences(
                inAppRatingEnabled = state.inAppRatingEnabled,
                disabledProviders = state.disabledProviders.map { it.storageId },
            ),
        )
    }

    private fun importRatingsPreferences(payload: JsonObject) {
        val prefs = decodeRatingsPreferences(payload) ?: error("invalid ratings preferences")
        prefs.inAppRatingEnabled?.let(UserRatingsRepository::setInAppRatingEnabled)
        prefs.disabledProviders?.let { disabledIds ->
            // Present field = complete disabled set (field-level replace,
            // like other sections); unknown ids report partial.
            val known = TrackingProviderId.entries.associateBy { it.storageId }
            val unknown = disabledIds.filter { it !in known }
            TrackingProviderId.entries.forEach { provider ->
                UserRatingsRepository.setProviderEnabled(
                    provider,
                    provider.storageId !in disabledIds,
                )
            }
            if (unknown.isNotEmpty()) error("unknown rating providers: $unknown")
        }
    }

    internal fun encodeShuffleShows(shows: Map<String, EpisodeShuffleSettings>): JsonObject =
        buildJsonObject {
            put(
                "shows",
                buildJsonObject {
                    shows.entries.sortedBy { it.key }.forEach { (contentId, settings) ->
                        put(
                            contentId,
                            buildJsonObject {
                                put("enabled", settings.enabled)
                                put("include_watched", settings.includeWatched)
                            },
                        )
                    }
                },
            )
        }

    internal fun decodeShuffleShows(
        payload: JsonObject,
    ): Map<String, EpisodeShuffleSettings>? {
        val shows = payload["shows"] as? JsonObject ?: return null
        if (shows.size > MAX_SHUFFLE_SHOWS) return null
        val out = LinkedHashMap<String, EpisodeShuffleSettings>()
        for ((contentId, value) in shows) {
            if (contentId.isBlank() || contentId.length > 200 ||
                "://" in contentId || contentId.any { it.isWhitespace() }
            ) {
                return null
            }
            val entry = value as? JsonObject ?: return null
            out[contentId] = EpisodeShuffleSettings(
                enabled = entry.boolean("enabled") ?: false,
                includeWatched = entry.boolean("include_watched") ?: false,
            )
        }
        return out
    }

    private fun exportShuffleShows(): JsonObject {
        EpisodeShuffleRepository.ensureLoaded()
        val shows = EpisodeShuffleRepository.uiState.value.shows
            .entries.sortedBy { it.key }.take(MAX_SHUFFLE_SHOWS)
            .associate { it.key to it.value }
        return encodeShuffleShows(shows)
    }

    private fun importShuffleShows(payload: JsonObject) {
        val shows = decodeShuffleShows(payload) ?: error("invalid shuffle shows")
        EpisodeShuffleRepository.ensureLoaded()
        val profileId = ProfileRepository.activeProfileId
        val current = EpisodeShuffleRepository.uiState.value.shows
        // Merge per show; local shows absent from the file are kept.
        // Skip unchanged entries: save() re-persists the whole profile,
        // so no-op writes are pure cost on low-end hardware.
        shows.forEach { (contentId, settings) ->
            if (current[contentId] != settings) {
                EpisodeShuffleRepository.save(contentId, settings, profileId)
            }
        }
    }

    private fun exportPlugins(): JsonObject {
        val state = PluginRepository.uiState.value
        return buildJsonObject {
            put("plugins_enabled", state.pluginsEnabled)
            put("group_streams_by_repository", state.groupStreamsByRepository)
            // Repository URLs are deliberately excluded: manifest URLs can
            // embed configuration tokens.
            put(
                "scrapers",
                buildJsonObject {
                    state.scrapers.forEach { scraper -> put(scraper.id, scraper.enabled) }
                },
            )
        }
    }

    private fun importPlugins(payload: JsonObject) {
        // Any "repositories" URLs in the file are ignored on purpose (see
        // exportPlugins); only toggles for already-installed scrapers apply.
        (payload["scrapers"] as? JsonObject)?.forEach { (id, value) ->
            val enabled = (value as? JsonPrimitive)?.booleanOrNull ?: return@forEach
            PluginRepository.uiState.value.scrapers.firstOrNull { it.id == id }
                ?.takeIf { it.enabled != enabled }
                ?.let { PluginRepository.toggleScraper(id, enabled) }
        }
        payload.boolean("group_streams_by_repository")?.let(PluginRepository::setGroupStreamsByRepository)
        payload.boolean("plugins_enabled")?.let(PluginRepository::setPluginsEnabled)
    }
}

internal class SettingsConfigImport(
    val settings: JsonObject,
    val exportedAt: String? = null,
    val appVersion: String? = null,
    val profileName: String? = null,
    val profileIndex: Int? = null,
)
