package com.nuvio.app.core.sync

import co.touchlab.kermit.Logger
import com.nuvio.app.isDesktop
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.features.collection.CollectionMobileSettingsRepository
import com.nuvio.app.features.collection.CollectionMobileSettingsStorage
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DebridSettingsStorage
import com.nuvio.app.features.details.MetaScreenSettingsStorage
import com.nuvio.app.features.details.MetaScreenSettingsRepository
import com.nuvio.app.features.mdblist.MdbListMetadataService
import com.nuvio.app.features.mdblist.MdbListSettingsStorage
import com.nuvio.app.features.mdblist.MdbListSettingsRepository
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationsRepository
import com.nuvio.app.features.player.PlayerSettingsStorage
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.core.ui.CardDepthStyleRepository
import com.nuvio.app.core.ui.background.AppBackgroundRepository
import com.nuvio.app.core.ui.background.AppBackgroundSource
import com.nuvio.app.core.ui.background.GlassUiPreset
import com.nuvio.app.core.ui.CardDepthStyleStorage
import com.nuvio.app.core.ui.PosterCardStyleRepository
import com.nuvio.app.core.poster.CustomPosterUrlRepository
import com.nuvio.app.core.poster.CustomPosterUrlStorage
import com.nuvio.app.core.ui.PosterCardStyleStorage
import com.nuvio.app.features.settings.ThemeSettingsStorage
import com.nuvio.app.features.settings.ThemeSettingsRepository
import com.nuvio.app.features.streams.PinnedStreamSourcesRepository
import com.nuvio.app.features.streams.SmartStreamSettingsRepository
import com.nuvio.app.features.streams.StreamBadgeSettingsRepository
import com.nuvio.app.features.streams.StreamBadgeSettingsStorage
import com.nuvio.app.features.tmdb.TmdbSettingsStorage
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.trakt.TraktCommentsStorage
import com.nuvio.app.features.trakt.TraktCommentsSettings
import com.nuvio.app.features.trakt.TraktSettingsStorage
import com.nuvio.app.features.tracking.TrackingSettingsRepository
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesStorage
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesRepository
import com.nuvio.app.features.watchprogress.ContinueWatchingCardDisplayRepository
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

private const val PUSH_DEBOUNCE_MS = 500L
private const val SUPPORTED_SETTINGS_BLOB_VERSION = 4
private const val MAX_REMOTE_SETTINGS_BLOB_CHARS = 1_000_000
private const val MAX_PUSH_RETRY_ATTEMPTS = 4

/** Identity a sync operation was scheduled for; profile index alone is not
 *  identity — a same-index account switch must invalidate in-flight work. */
internal data class ProfileSyncScope(val userId: String, val profileId: Int)

internal enum class SettingsPullDecision {
    ApplyRemote, AlreadyInSync, PushLocalDirty, KeepLocalEmptyRemote, RejectNewerVersion,
}

/**
 * Pure conflict decision for the whole-blob settings sync.
 * - A blob from a newer build is never applied (it would clear keys this
 *   build does not know) and never pushed over.
 * - Local edits made since the last successful sync (dirty) win over a
 *   differing remote instead of being silently overwritten by the pull.
 * - An empty/default remote never wipes a non-empty local blob (an RLS
 *   fault returning a default row is indistinguishable from a reset);
 *   local is kept and re-seeded upward.
 */
internal fun decideSettingsPull(
    localSignature: String,
    remoteSignature: String,
    lastSyncedSignature: String?,
    remoteIsEmptyDefault: Boolean,
    localIsEmptyDefault: Boolean,
    remoteVersion: Int,
    supportedVersion: Int = SUPPORTED_SETTINGS_BLOB_VERSION,
): SettingsPullDecision = when {
    remoteVersion > supportedVersion -> SettingsPullDecision.RejectNewerVersion
    remoteSignature == localSignature -> SettingsPullDecision.AlreadyInSync
    remoteIsEmptyDefault && !localIsEmptyDefault -> SettingsPullDecision.KeepLocalEmptyRemote
    lastSyncedSignature != null && localSignature != lastSyncedSignature &&
        remoteSignature != lastSyncedSignature -> SettingsPullDecision.PushLocalDirty
    else -> SettingsPullDecision.ApplyRemote
}

/** FNV-1a hash so signatures never retain settings (or credential) text. */
internal fun hashSyncSignature(text: String): String {
    var hash = -3750763034362895579L // FNV offset basis
    for (ch in text) {
        hash = hash xor ch.code.toLong()
        hash *= 1099511628211L // FNV prime
    }
    return text.length.toString() + ":" + hash.toString(16)
}

object ProfileSettingsSync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("ProfileSettingsSync")
    private val syncMutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var isApplyingRemoteBlob: Boolean = false

    @Volatile
    private var isServerSyncInFlight: Boolean = false

    @Volatile
    private var skipNextPushSignature: String? = null

    private var observeJob: Job? = null
    private var deferredPushJob: Job? = null

    @Volatile
    private var lastSyncedSignature: String? = null

    @Volatile
    private var lastSyncedScope: ProfileSyncScope? = null

    private fun currentScope(profileId: Int): ProfileSyncScope? {
        val state = AuthRepository.state.value as? AuthState.Authenticated ?: return null
        if (state.isAnonymous || ProfileRepository.activeProfileId != profileId) return null
        return ProfileSyncScope(state.userId, profileId)
    }

    private val profileSettingsPlatform: String
        get() = if (isDesktop) DESKTOP_SYNC_PLATFORM else MOBILE_SYNC_PLATFORM

    fun startObserving() {
        if (observeJob?.isActive == true) return
        ensureRepositoriesLoaded()
        ProviderCredentialSync.startObserving()
        MediaServerSync.startObserving()
        observeLocalChangesAndPush()
    }

    fun clearAccountState() {
        observeJob?.cancel()
        observeJob = null
        deferredPushJob?.cancel()
        deferredPushJob = null
        skipNextPushSignature = null
        lastSyncedSignature = null
        lastSyncedScope = null
        ProviderCredentialSync.clearAccountState()
        MediaServerSync.clearAccountState()
    }

    fun onProfileChanged() {
        if (observeJob?.isActive != true) return
        // The newly loaded profile is the baseline: loading it must not
        // push it over the account, and a retry queued for the previous
        // profile/account must not fire under the new identity.
        deferredPushJob?.cancel()
        deferredPushJob = null
        val signature = currentObservedStateSignature()
        skipNextPushSignature = signature
        lastSyncedSignature = signature
        lastSyncedScope = currentScope(ProfileRepository.activeProfileId)
        ProviderCredentialSync.onProfileChanged()
    }

    /**
     * Pulls and applies the remote blob. Returns true only when a remote
     * blob was applied; false for benign no-ops (no remote, already in
     * sync, identity moved, local dirty/empty-remote kept and pushed).
     * Throws on RPC/decode/version failure so SyncManager does not record
     * freshness for a failed pull.
     */
    suspend fun pull(profileId: Int): Boolean {
        ensureRepositoriesLoaded()
        val scopeAtStart = currentScope(profileId) ?: return false
        return syncMutex.withLock {
            if (currentScope(profileId) != scopeAtStart) return@withLock false
            isServerSyncInFlight = true
            try {
                val localBlob = exportSettingsBlob()
                if (currentScope(profileId) != scopeAtStart) return@withLock false
                val localSignature = buildSignature(localBlob)

                val params = buildJsonObject {
                    put("p_profile_id", profileId)
                    put("p_platform", profileSettingsPlatform)
                }
                val result = SupabaseProvider.client.postgrest.rpc("sync_pull_profile_settings_blob", params)
                if (currentScope(profileId) != scopeAtStart) return@withLock false
                val response = result.decodeList<SettingsBlobResponse>().firstOrNull()
                val remoteJson = response?.settingsJson

                if (remoteJson == null) {
                    log.i { "pull(profileId=$profileId) — no remote settings blob found" }
                    // Seed upward so a first device establishes the blob.
                    pushToRemoteLocked(scopeAtStart, localBlob)
                    lastSyncedSignature = localSignature
                    lastSyncedScope = scopeAtStart
                    return@withLock false
                }
                check(remoteJson.toString().length <= MAX_REMOTE_SETTINGS_BLOB_CHARS) {
                    "Remote settings blob too large"
                }

                val remoteBlob = json.decodeFromJsonElement(
                    MobileProfileSettingsBlob.serializer(), remoteJson,
                )
                val remoteSignature = buildSignature(remoteBlob)
                val baseline = lastSyncedSignature
                    ?.takeIf { lastSyncedScope == scopeAtStart }
                when (decideSettingsPull(
                    localSignature = localSignature,
                    remoteSignature = remoteSignature,
                    lastSyncedSignature = baseline,
                    remoteIsEmptyDefault = remoteBlob.features == MobileProfileSettingsFeatures(),
                    localIsEmptyDefault = localBlob.features == MobileProfileSettingsFeatures(),
                    remoteVersion = remoteBlob.version,
                )) {
                    SettingsPullDecision.RejectNewerVersion -> error(
                        "Remote settings blob version ${remoteBlob.version} is newer than supported",
                    )
                    SettingsPullDecision.AlreadyInSync -> {
                        lastSyncedSignature = localSignature
                        lastSyncedScope = scopeAtStart
                        false
                    }
                    SettingsPullDecision.PushLocalDirty,
                    SettingsPullDecision.KeepLocalEmptyRemote -> {
                        // Never let a pull erase unsynced local edits (or a
                        // non-empty local blob facing an empty remote).
                        pushToRemoteLocked(scopeAtStart, localBlob)
                        lastSyncedSignature = localSignature
                        lastSyncedScope = scopeAtStart
                        false
                    }
                    SettingsPullDecision.ApplyRemote -> {
                        if (currentScope(profileId) != scopeAtStart) return@withLock false
                        isApplyingRemoteBlob = true
                        try {
                            applyRemoteBlob(remoteBlob)
                        } finally {
                            isApplyingRemoteBlob = false
                        }
                        if (currentScope(profileId) != scopeAtStart) return@withLock false
                        val appliedSignature = currentObservedStateSignature()
                        skipNextPushSignature = appliedSignature
                        lastSyncedSignature = appliedSignature
                        lastSyncedScope = scopeAtStart
                        log.i { "pull(profileId=$profileId) — applied remote settings blob" }
                        true
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                log.e(error) { "pull(profileId=$profileId) — FAILED" }
                throw error
            } finally {
                isServerSyncInFlight = false
            }
        }
    }

    suspend fun pushCurrentProfileToRemote(): Boolean {
        ensureRepositoriesLoaded()
        val profileId = ProfileRepository.activeProfileId
        val scopeAtStart = currentScope(profileId) ?: return false
        return syncMutex.withLock {
            try {
                if (currentScope(profileId) != scopeAtStart) return@withLock false
                val blob = exportSettingsBlob()
                if (currentScope(profileId) != scopeAtStart) return@withLock false
                pushToRemoteLocked(scopeAtStart, blob)
                if (currentScope(profileId) == scopeAtStart) {
                    lastSyncedSignature = buildSignature(blob)
                    lastSyncedScope = scopeAtStart
                }
                true
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                log.e(error) { "pushCurrentProfileToRemote() — FAILED" }
                false
            }
        }
    }

    @OptIn(FlowPreview::class)
    private fun observeLocalChangesAndPush() {
        val signatureFlows = listOf(
            ThemeSettingsRepository.selectedThemePreference.map { "theme" },
            ThemeSettingsRepository.customThemePreference.map { "custom_theme_colors" },
            ThemeSettingsRepository.amoledEnabled.map { "amoled" },
            ThemeSettingsRepository.liquidGlassNativeTabBarEnabled.map { "liquid_glass_tab_bar" },
            ThemeSettingsRepository.desktopNavigationLayout.map { "desktop_navigation_layout" },
            ThemeSettingsRepository.navBarGlowEnabled.map { "nav_bar_glow_enabled" },
            ThemeSettingsRepository.navBarStyle.map { "nav_bar_style" },
            ThemeSettingsRepository.dynamicArtworkBackgroundEnabled.map { "dynamic_artwork_background_enabled" },
            ThemeSettingsRepository.showCatalogAccentEnabled.map { "show_catalog_accent_enabled" },
            AppBackgroundRepository.config.map { "app_background_settings" },
            PosterCardStyleRepository.uiState.map { "poster_card_style" },
            CustomPosterUrlRepository.pattern.map { "custom_poster_url" },
            CustomPosterUrlRepository.enabledScreens.map { "custom_poster_screens" },
            CardDepthStyleRepository.uiState.map { "card_depth_style" },
            PlayerSettingsRepository.uiState.map { "player" },
            StreamBadgeSettingsRepository.uiState.map { "stream_badges" },
            DebridSettingsRepository.uiState.map { "debrid" },
            TmdbSettingsRepository.uiState.map { "tmdb" },
            MdbListSettingsRepository.uiState.map { "mdblist" },
            MetaScreenSettingsRepository.uiState.map { "meta" },
            CollectionMobileSettingsRepository.uiState.map { "collection_mobile_settings" },
            ContinueWatchingPreferencesRepository.uiState.map { "continue_watching" },
            ContinueWatchingCardDisplayRepository.uiState.map { "continue_watching_card_display" },
            // Pinned sources ride the badge payload; without this flow +
            // signature line pin/unpin alone never pushed (C2).
            PinnedStreamSourcesRepository.pinnedSourceIds.map { "pinned_stream_sources" },
            TrackingSettingsRepository.uiState.map { "trakt_settings" },
            TraktCommentsSettings.enabled.map { "trakt_comments" },
            EpisodeReleaseNotificationsRepository.uiState.map { "episode_release_alerts" },
            // Sign-in must flush edits made while anonymous/offline.
            AuthRepository.state.map { "auth" },
        )

        observeJob = scope.launch {
            if (lastSyncedSignature == null) {
                lastSyncedSignature = currentObservedStateSignature()
                lastSyncedScope = currentScope(ProfileRepository.activeProfileId)
            }
            combine(signatureFlows) { }
                .drop(1)
                .debounce(PUSH_DEBOUNCE_MS)
                .collect {
                    val signature = currentObservedStateSignature()
                    if (signature == skipNextPushSignature) {
                        skipNextPushSignature = null
                        lastSyncedSignature = signature
                        lastSyncedScope = currentScope(ProfileRepository.activeProfileId)
                        return@collect
                    }
                    val profileId = ProfileRepository.activeProfileId
                    val scopeNow = currentScope(profileId)
                    if (scopeNow != null && lastSyncedScope != null &&
                        scopeNow != lastSyncedScope
                    ) {
                        // Identity changed since the baseline: adopt the
                        // current settings as the new baseline and let the
                        // pull reconcile, rather than pushing the previous
                        // account's (or a just-wiped) blob over this account.
                        lastSyncedSignature = signature
                        lastSyncedScope = scopeNow
                        return@collect
                    }
                    if (signature == lastSyncedSignature && scopeNow == lastSyncedScope) {
                        return@collect
                    }
                    // Anonymous, mid-pull/apply, or playback-deferred: keep
                    // the edit dirty and retry instead of dropping it (the
                    // auth flow / deferred job re-fires the push).
                    if (scopeNow == null || isApplyingRemoteBlob || isServerSyncInFlight ||
                        PlaybackWorkGate.shouldDeferNonessentialWork
                    ) {
                        scheduleDeferredPush()
                        return@collect
                    }
                    if (!pushCurrentProfileToRemote()) scheduleDeferredPush()
                }
        }
    }

    /**
     * Single bounded retry/deferral job: waits out playback (performance
     * mode), then pushes if the settings are still dirty under the same
     * identity, backing off on failure. Nothing is queued per-change, so
     * Go 2 cost is one sleeping coroutine.
     */
    private fun scheduleDeferredPush() {
        if (deferredPushJob?.isActive == true) return
        deferredPushJob = scope.launch {
            var attempt = 0
            while (attempt < MAX_PUSH_RETRY_ATTEMPTS) {
                PlaybackWorkGate.awaitNonessentialWorkAllowed()
                if (isApplyingRemoteBlob || isServerSyncInFlight) {
                    delay(1_000L)
                    continue
                }
                val profileId = ProfileRepository.activeProfileId
                val scopeNow = currentScope(profileId)
                if (scopeNow == null) {
                    // Anonymous: stay dirty; the auth flow re-triggers.
                    return@launch
                }
                if (lastSyncedScope != null && scopeNow != lastSyncedScope) {
                    // Queued under a previous identity; do not push under
                    // the new one. The collector/pull re-baselines.
                    return@launch
                }
                val signature = currentObservedStateSignature()
                if (signature == lastSyncedSignature && scopeNow == lastSyncedScope) {
                    return@launch
                }
                if (pushCurrentProfileToRemote()) return@launch
                attempt += 1
                delay(15_000L * attempt)
            }
        }
    }

    private suspend fun pushToRemoteLocked(scopeAtStart: ProfileSyncScope, blob: MobileProfileSettingsBlob) {
        check(currentScope(scopeAtStart.profileId) == scopeAtStart) {
            "Profile settings sync identity changed before push"
        }
        val params = buildJsonObject {
            put("p_profile_id", scopeAtStart.profileId)
            put("p_platform", profileSettingsPlatform)
            put("p_settings_json", json.encodeToJsonElement(MobileProfileSettingsBlob.serializer(), blob))
            putSyncOriginClientId()
        }
        SupabaseProvider.client.postgrest.rpc("sync_push_profile_settings_blob", params)
        log.d { "pushToRemoteLocked(profileId=${scopeAtStart.profileId}) — success" }
    }

    private fun exportSettingsBlob(): MobileProfileSettingsBlob {
        ensureRepositoriesLoaded()
        return MobileProfileSettingsBlob(
            features = MobileProfileSettingsFeatures(
                themeSettings = withoutProfileCredentials("theme_settings", ThemeSettingsStorage.exportToSyncPayload()),
                posterCardStyleSettingsPayload = scrubSyncPayloadString(PosterCardStyleStorage.loadPayload().orEmpty().trim()),
                customPosterUrlPattern = scrubSyncPayloadString(CustomPosterUrlStorage.loadPattern().orEmpty().trim()),
                // Null (never set) exports blank; explicit none exports the
                // NONE marker so "all off" survives the round-trip.
                customPosterEnabledScreens = CustomPosterUrlStorage.loadEnabledScreens()
                    ?.let { com.nuvio.app.core.poster.CustomPosterScreen.storedKeys(it) }
                    ?.joinToString(",").orEmpty(),
                cardDepthStyleSettingsPayload = scrubSyncPayloadString(CardDepthStyleStorage.loadPayload().orEmpty().trim()),
                playerSettings = withoutProfileCredentials(
                    PROFILE_PLAYER_SETTINGS_FEATURE,
                    PlayerSettingsStorage.exportToSyncPayload(),
                ),
                streamBadgeSettings = withoutProfileCredentials("stream_badge_settings", StreamBadgeSettingsStorage.exportToSyncPayload()),
                debridSettings = withoutProfileCredentials(
                    PROFILE_DEBRID_SETTINGS_FEATURE,
                    DebridSettingsStorage.exportToSyncPayload(),
                ),
                tmdbSettings = withoutProfileCredentials(
                    PROFILE_TMDB_SETTINGS_FEATURE,
                    TmdbSettingsStorage.exportToSyncPayload(),
                ),
                mdbListSettings = withoutProfileCredentials(
                    PROFILE_MDBLIST_SETTINGS_FEATURE,
                    MdbListSettingsStorage.exportToSyncPayload(),
                ),
                metaScreenSettingsPayload = scrubSyncPayloadString(MetaScreenSettingsStorage.loadPayload().orEmpty().trim()),
                collectionMobileSettingsPayload = scrubSyncPayloadString(CollectionMobileSettingsStorage.loadPayload().orEmpty().trim()),
                continueWatchingSettingsPayload = scrubSyncPayloadString(ContinueWatchingPreferencesStorage.loadPayload().orEmpty().trim()),
                continueWatchingCardDisplaySettings = withoutProfileCredentials(
                    "continue_watching_card_display_settings",
                    buildJsonObject {
                        val cardDisplay = ContinueWatchingCardDisplayRepository.uiState.value
                        put("show_title", cardDisplay.showTitle)
                        put("show_status_badge", cardDisplay.showStatusBadge)
                    },
                ),
                traktSettingsPayload = scrubSyncPayloadString(TraktSettingsStorage.loadPayload().orEmpty().trim()),
                traktCommentsSettings = withoutProfileCredentials("trakt_comments_settings", TraktCommentsStorage.exportToSyncPayload()),
                notificationsSettings = NotificationsSettingsPayload(
                    episodeReleaseAlertsEnabled = EpisodeReleaseNotificationsRepository.uiState.value.isEnabled,
                ),
                appBackgroundSettings = withoutProfileCredentials("app_background_settings", exportAppBackgroundSettings()),
            ),
        )
    }

    private fun applyRemoteBlob(blob: MobileProfileSettingsBlob) {
        // Legacy/other-client blobs are scrubbed on the way in too, and
        // local device-only credentials are preserved (never overwritten).
        ThemeSettingsStorage.replaceFromSyncPayload(
            preservingLocalProfileCredentials(
                "theme_settings", blob.features.themeSettings,
                ThemeSettingsStorage.exportToSyncPayload(),
            ),
        )
        ThemeSettingsRepository.onProfileChanged()

        PosterCardStyleStorage.savePayload(scrubSyncPayloadString(blob.features.posterCardStyleSettingsPayload))
        PosterCardStyleRepository.onProfileChanged()

        CustomPosterUrlStorage.savePattern(scrubSyncPayloadString(blob.features.customPosterUrlPattern).ifBlank { null })
        val remoteScreenKeys = blob.features.customPosterEnabledScreens
            .takeIf { it.isNotBlank() }
            ?.split(",")
            ?.toSet()
        CustomPosterUrlStorage.saveEnabledScreens(
            com.nuvio.app.core.poster.CustomPosterScreen.storedKeys(remoteScreenKeys),
        )
        CustomPosterUrlRepository.onProfileChanged()
        com.nuvio.app.features.home.HomeRepository.applyCurrentSettings()

        CardDepthStyleStorage.savePayload(scrubSyncPayloadString(blob.features.cardDepthStyleSettingsPayload))
        CardDepthStyleRepository.onProfileChanged()

        val localPlayerSettings = PlayerSettingsStorage.exportToSyncPayload()
        val localIntroDbApiKey = PlayerSettingsStorage.loadIntroDbApiKey()
        PlayerSettingsStorage.replaceFromSyncPayload(
            preservingLocalProfileCredentials(
                PROFILE_PLAYER_SETTINGS_FEATURE,
                blob.features.playerSettings,
                localPlayerSettings,
            ),
        )
        localIntroDbApiKey?.let(PlayerSettingsStorage::saveIntroDbApiKey)
        PlayerSettingsRepository.onProfileChanged()

        StreamBadgeSettingsStorage.replaceFromSyncPayload(
            preservingLocalProfileCredentials(
                "stream_badge_settings", blob.features.streamBadgeSettings,
                StreamBadgeSettingsStorage.exportToSyncPayload(),
            ),
        )
        StreamBadgeSettingsRepository.onProfileChanged()
        PinnedStreamSourcesRepository.onProfileChanged()
        SmartStreamSettingsRepository.onProfileChanged()

        DebridSettingsStorage.replaceFromSyncPayload(
            preservingLocalProfileCredentials(
                PROFILE_DEBRID_SETTINGS_FEATURE,
                blob.features.debridSettings,
                DebridSettingsStorage.exportToSyncPayload(),
            ),
        )
        DebridSettingsRepository.onProfileChanged()

        TmdbSettingsStorage.replaceFromSyncPayload(
            preservingLocalProfileCredentials(
                PROFILE_TMDB_SETTINGS_FEATURE,
                blob.features.tmdbSettings,
                TmdbSettingsStorage.exportToSyncPayload(),
            ),
        )
        TmdbSettingsRepository.onProfileChanged()

        MdbListSettingsStorage.replaceFromSyncPayload(
            preservingLocalProfileCredentials(
                PROFILE_MDBLIST_SETTINGS_FEATURE,
                blob.features.mdbListSettings,
                MdbListSettingsStorage.exportToSyncPayload(),
            ),
        )
        MdbListMetadataService.clearCache()
        MdbListSettingsRepository.onProfileChanged()

        MetaScreenSettingsStorage.savePayload(scrubSyncPayloadString(blob.features.metaScreenSettingsPayload))
        MetaScreenSettingsRepository.onProfileChanged()

        CollectionMobileSettingsStorage.savePayload(scrubSyncPayloadString(blob.features.collectionMobileSettingsPayload))
        CollectionMobileSettingsRepository.onProfileChanged()

        ContinueWatchingPreferencesStorage.savePayload(scrubSyncPayloadString(blob.features.continueWatchingSettingsPayload))
        ContinueWatchingPreferencesRepository.onProfileChanged()

        // Absent/empty in older blobs: preserve local card display (C3).
        blob.features.continueWatchingCardDisplaySettings.takeIf { it.isNotEmpty() }?.let { payload ->
            (payload["show_title"] as? JsonPrimitive)?.booleanOrNull
                ?.let(ContinueWatchingCardDisplayRepository::setShowTitle)
            (payload["show_status_badge"] as? JsonPrimitive)?.booleanOrNull
                ?.let(ContinueWatchingCardDisplayRepository::setShowStatusBadge)
        }

        TraktSettingsStorage.savePayload(scrubSyncPayloadString(blob.features.traktSettingsPayload))
        TrackingSettingsRepository.onProfileChanged()

        TraktCommentsStorage.replaceFromSyncPayload(
            preservingLocalProfileCredentials(
                "trakt_comments_settings", blob.features.traktCommentsSettings,
                TraktCommentsStorage.exportToSyncPayload(),
            ),
        )
        TraktCommentsSettings.onProfileChanged()

        EpisodeReleaseNotificationsRepository.applyFromSyncEnabled(blob.features.notificationsSettings.episodeReleaseAlertsEnabled)

        applyAppBackgroundSettings(withoutProfileCredentials("app_background_settings", blob.features.appBackgroundSettings))
    }

    /**
     * Glass + background follow the profile. A local image file cannot
     * travel (device-local; only its source name is exported so the
     * receiving device keeps whatever local image it has), and a URL
     * carrying credentials never leaves the device. Mirrors the
     * config-transfer section of the same name/shape.
     */
    private fun exportAppBackgroundSettings(): JsonObject {
        // Storage is profile-scoped; reload so a just-switched profile
        // exports its own config, not the previous profile's in-memory one.
        AppBackgroundRepository.reload()
        val config = AppBackgroundRepository.config.value
        return buildJsonObject {
            put("glass_enabled", config.glassEnabled)
            put("glass_preset", config.glassPreset.name)
            put("background_source", config.source.name)
            // https-only, matching apply + imageModel: exporting an http
            // URL only to have apply silently drop it loses the setting
            // on the receiving device without telling anyone (C8).
            if (config.source == AppBackgroundSource.URL &&
                config.url.startsWith("https://", ignoreCase = true) &&
                !urlLooksCredentialed(config.url)
            ) {
                put("background_url", config.url)
            }
        }
    }

    private fun applyAppBackgroundSettings(payload: JsonObject) {
        // Absent in blobs written by older/other clients: preserve the
        // local config instead of clearing it on every pull.
        if (payload.isEmpty()) return
        (payload["glass_enabled"] as? JsonPrimitive)?.booleanOrNull
            ?.let(AppBackgroundRepository::setGlassEnabled)
        (payload["glass_preset"] as? JsonPrimitive)?.contentOrNull
            ?.let { stored -> GlassUiPreset.entries.firstOrNull { it.name == stored } }
            ?.let(AppBackgroundRepository::setGlassPreset)
        val url = (payload["background_url"] as? JsonPrimitive)?.contentOrNull?.trim()
            ?.takeIf {
                // Synced values are https-only (cleartext + credentialed
                // URLs must not be planted by a sync blob).
                it.startsWith("https://", ignoreCase = true) && !urlLooksCredentialed(it)
            }
        when {
            url != null -> AppBackgroundRepository.setUrl(url)
            (payload["background_source"] as? JsonPrimitive)?.contentOrNull ==
                AppBackgroundSource.NONE.name -> AppBackgroundRepository.clear()
            // LOCAL: device-local image; keep this device's background.
            else -> Unit
        }
    }

    private fun urlLooksCredentialed(url: String): Boolean = syncUrlLooksCredentialed(url)

    private fun ensureRepositoriesLoaded() {
        ThemeSettingsRepository.ensureLoaded()
        PosterCardStyleRepository.ensureLoaded()
        CustomPosterUrlRepository.ensureLoaded()
        CardDepthStyleRepository.ensureLoaded()
        PlayerSettingsRepository.ensureLoaded()
        StreamBadgeSettingsRepository.ensureLoaded()
        DebridSettingsRepository.ensureLoaded()
        TmdbSettingsRepository.ensureLoaded()
        MdbListSettingsRepository.ensureLoaded()
        MetaScreenSettingsRepository.ensureLoaded()
        CollectionMobileSettingsRepository.ensureLoaded()
        ContinueWatchingPreferencesRepository.ensureLoaded()
        ContinueWatchingCardDisplayRepository.ensureLoaded()
        PinnedStreamSourcesRepository.ensureLoaded()
        TrackingSettingsRepository.ensureLoaded()
        TraktCommentsSettings.ensureLoaded()
        EpisodeReleaseNotificationsRepository.ensureLoaded()
        AppBackgroundRepository.ensureLoaded()
    }

    private fun buildSignature(blob: MobileProfileSettingsBlob): String =
        hashSyncSignature(json.encodeToString(MobileProfileSettingsBlob.serializer(), blob))

    /**
     * Derived from the exported (credential-scrubbed) blob itself, so the
     * push trigger can never drift from the payload: every exported
     * setting triggers, credential-only edits do not, and no credential
     * text is retained in a signature string.
     */
    private fun currentObservedStateSignature(): String = buildSignature(exportSettingsBlob())
}

@Serializable
private data class MobileProfileSettingsBlob(
    val version: Int = 4,
    val features: MobileProfileSettingsFeatures = MobileProfileSettingsFeatures(),
)

@Serializable
private data class MobileProfileSettingsFeatures(
    @SerialName("theme_settings") val themeSettings: JsonObject = JsonObject(emptyMap()),
    @SerialName("poster_card_style_settings_payload") val posterCardStyleSettingsPayload: String = "",
    @SerialName("custom_poster_url_pattern") val customPosterUrlPattern: String = "",
    @SerialName("custom_poster_enabled_screens") val customPosterEnabledScreens: String = "",
    @SerialName("card_depth_style_settings_payload") val cardDepthStyleSettingsPayload: String = "",
    @SerialName("player_settings") val playerSettings: JsonObject = JsonObject(emptyMap()),
    @SerialName("stream_badge_settings") val streamBadgeSettings: JsonObject = JsonObject(emptyMap()),
    @SerialName("debrid_settings") val debridSettings: JsonObject = JsonObject(emptyMap()),
    @SerialName("tmdb_settings") val tmdbSettings: JsonObject = JsonObject(emptyMap()),
    @SerialName("mdblist_settings") val mdbListSettings: JsonObject = JsonObject(emptyMap()),
    @SerialName("meta_screen_settings_payload") val metaScreenSettingsPayload: String = "",
    @SerialName("collection_mobile_settings_payload") val collectionMobileSettingsPayload: String = "",
    @SerialName("continue_watching_settings_payload") val continueWatchingSettingsPayload: String = "",
    @SerialName("continue_watching_card_display_settings") val continueWatchingCardDisplaySettings: JsonObject = JsonObject(emptyMap()),
    @SerialName("trakt_settings_payload") val traktSettingsPayload: String = "",
    @SerialName("trakt_comments_settings") val traktCommentsSettings: JsonObject = JsonObject(emptyMap()),
    @SerialName("notifications_settings") val notificationsSettings: NotificationsSettingsPayload = NotificationsSettingsPayload(),
    @SerialName("app_background_settings") val appBackgroundSettings: JsonObject = JsonObject(emptyMap()),
)

@Serializable
private data class NotificationsSettingsPayload(
    @SerialName("episode_release_alerts_enabled") val episodeReleaseAlertsEnabled: Boolean = false,
)

@Serializable
private data class SettingsBlobResponse(
    @SerialName("profile_id") val profileId: Int = 0,
    @SerialName("settings_json") val settingsJson: JsonObject? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)
