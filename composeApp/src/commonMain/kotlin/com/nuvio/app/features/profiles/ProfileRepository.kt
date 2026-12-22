package com.nuvio.app.features.profiles

import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.auth.isAnonymous
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.poster.CustomPosterUrlRepository
import com.nuvio.app.core.sync.ProfileSettingsSync
import com.nuvio.app.core.sync.putSyncOriginClientId
import com.nuvio.app.core.tracking.ensureTrackingProvidersRegistered
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.calendar.CalendarRepository
import com.nuvio.app.features.collection.CollectionMobileSettingsRepository
import com.nuvio.app.features.cloud.CloudLibraryRepository
import com.nuvio.app.features.cloud.WebDavRepository
import com.nuvio.app.features.collection.CollectionRepository
import com.nuvio.app.features.downloads.BatchDownloadCoordinator
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.SmartDownloadsManager
import com.nuvio.app.features.details.MetaScreenSettingsRepository
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.home.HomeRepository
import com.nuvio.app.core.ui.CardDepthStyleRepository
import com.nuvio.app.core.ui.PosterCardStyleRepository
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.library.LibraryDisplaySettingsRepository
import com.nuvio.app.features.livetv.LiveTvRepository
import com.nuvio.app.features.mdblist.MdbListSettingsRepository
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationsRepository
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.SubtitleDevicePreferencesRepository
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.ratings.UserRatingsRepository
import com.nuvio.app.features.search.SearchHistoryRepository
import com.nuvio.app.features.search.SearchRepository
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.settings.ThemeSettingsRepository
import com.nuvio.app.features.streams.PinnedStreamSourcesRepository
import com.nuvio.app.features.streams.SmartStreamSettingsRepository
import com.nuvio.app.features.streams.StreamBadgeSettingsRepository
import com.nuvio.app.features.tracking.TrackingProviderRegistry
import com.nuvio.app.features.tracking.TrackingSettingsRepository
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.trakt.TraktCommentsSettings
import com.nuvio.app.features.usenet.UsenetRepository
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString

@Serializable
private data class StoredProfilePayload(
    val userId: String,
    val activeProfileIndex: Int = 1,
    val hasEverSelectedProfile: Boolean = false,
    val rememberLastProfileEnabled: Boolean = false,
    val profiles: List<NuvioProfile> = emptyList(),
)

object ProfileRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("ProfileRepository")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val profileSwitchMutex = Mutex()
    private val profileCreationMutex = Mutex()
    private fun localizedString(resource: StringResource): String = runBlocking { getString(resource) }

    private val _state = MutableStateFlow(ProfileState())
    val state: StateFlow<ProfileState> = _state.asStateFlow()

    private var activeProfileIndex: Int = 1
    private var loadedCacheForUserId: String? = null

    // Profiles whose PIN was verified (or cleared via account-password
    // recovery) in this process session, with the verification time.
    // Editing/deleting a PIN-locked profile requires a fresh entry here
    // (see PIN_EDIT_VERIFICATION_TTL_MS), so no entry point into the
    // editor can bypass the lock and a PIN verified at startup does not
    // leave destructive actions unlocked for the life of the process;
    // switching away from a profile clears its entry entirely. The
    // picker still re-prompts on every edit.
    private val pinVerifiedAtEpochMs = mutableMapOf<Int, Long>()

    private fun markPinVerified(profileIndex: Int) {
        pinVerifiedAtEpochMs[profileIndex] = Clock.System.now().toEpochMilliseconds()
    }

    fun isPinUnlockedForEdit(profileIndex: Int): Boolean {
        if (isPinEditVerificationFresh(
                pinVerifiedAtEpochMs[profileIndex],
                Clock.System.now().toEpochMilliseconds(),
            )
        ) {
            return true
        }
        val profile = _state.value.profiles.find { it.profileIndex == profileIndex }
        // Unknown profile: fail closed rather than assume it has no PIN.
        return profile != null && !profile.pinEnabled
    }

    val activeProfileId: Int get() = activeProfileIndex

    fun setRememberLastProfileEnabled(enabled: Boolean) {
        if (_state.value.rememberLastProfileEnabled == enabled) return

        _state.value = _state.value.copy(rememberLastProfileEnabled = enabled)
        persist()
    }

    fun loadCachedProfiles(): Boolean {
        val stored = decodeStoredPayload() ?: return false
        loadedCacheForUserId = stored.userId
        applyStoredPayload(stored)
        ThemeSettingsRepository.onProfileChanged()
        return _state.value.profiles.isNotEmpty()
    }

    fun ensureLoaded(userId: String) {
        if (loadedCacheForUserId == userId && _state.value.isLoaded) return

        val stored = decodeStoredPayload()
        loadedCacheForUserId = userId
        if (stored == null) {
            _state.value = ProfileState()
            activeProfileIndex = 1
            return
        }

        if (stored.userId != userId) {
            _state.value = ProfileState()
            activeProfileIndex = 1
            pinVerifiedAtEpochMs.clear()
            return
        }

        applyStoredPayload(stored)
    }

    fun clearInMemory() {
        loadedCacheForUserId = null
        activeProfileIndex = 1
        pinVerifiedAtEpochMs.clear()
        _state.value = ProfileState()
    }

    suspend fun pullProfiles(): List<NuvioProfile>? {
        val authState = AuthRepository.state.value
        if (authState.isAnonymous) {
            if (!_state.value.isLoaded) {
                _state.value = _state.value.copy(isLoaded = true)
            }
            return _state.value.profiles
        }
        return try {
            val result = SupabaseProvider.client.postgrest.rpc("sync_pull_profiles")
            val profiles = result.decodeList<NuvioProfile>().sortedBy { it.profileIndex }
            if (AuthRepository.state.value != authState) return null
            val previousActiveIndex = activeProfileIndex
            _state.value = _state.value.copy(
                profiles = profiles,
                isLoaded = true,
                activeProfile = profiles.find { it.profileIndex == activeProfileIndex }
                    ?: profiles.firstOrNull(),
            )
            adoptResolvedActiveProfile(previousActiveIndex)
            profiles
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (AuthRepository.state.value != authState) return null
            if (AuthRepository.signOutIfSessionInvalid(e, "Profile pull")) return null
            log.e(e) { "Failed to pull profiles" }
            if (!_state.value.isLoaded) {
                _state.value = _state.value.copy(isLoaded = true)
            }
            null
        }
    }

    suspend fun preload(profileIndex: Int) {
        coroutineScope {
            launch { runCatching { WatchedRepository.preload(profileIndex) } }
            launch { runCatching { WatchProgressRepository.preload(profileIndex) } }
            if (com.nuvio.app.core.build.AppFeaturePolicy.pluginsEnabled) {
                launch { runCatching { PluginRepository.preload(profileIndex) } }
            }
        }
    }

    /**
     * Switches the active profile. A PIN-enabled target requires a PIN
     * verified earlier in this session (see [verifyPin]); the check lives
     * here, not only in UI callers, so a new entry point (deep link, tray,
     * shortcut, config import) cannot silently bypass the lock. Returns
     * false when the switch was refused.
     */
    suspend fun switchToProfile(profileIndex: Int): Boolean {
        // PIN check inside the mutex: checking before it let two racing
        // switches interleave so a switch landed after switching away
        // had cleared the verification (profiles-final2 S1).
        return profileSwitchMutex.withLock {
            val target = _state.value.profiles.find { it.profileIndex == profileIndex }
            if (target?.pinEnabled == true &&
                profileIndex != activeProfileIndex &&
                profileIndex !in pinVerifiedAtEpochMs
            ) {
                log.e { "Refusing to switch to PIN-locked profile $profileIndex without PIN verification" }
                return@withLock false
            }
            withContext(Dispatchers.Default) {
                selectProfile(profileIndex)
            }
            true
        }
    }

    private fun selectProfile(profileIndex: Int) {
        // Re-lock the profile being left: returning to it (or editing /
        // deleting it) requires the PIN again instead of riding on a
        // verification from earlier in the session.
        if (activeProfileIndex != profileIndex) {
            pinVerifiedAtEpochMs.remove(activeProfileIndex)
        }
        activeProfileIndex = profileIndex
        CollectionRepository.onProfileChanged()
        CollectionMobileSettingsRepository.onProfileChanged()
        CustomPosterUrlRepository.onProfileChanged()
        val selectedProfile = _state.value.profiles.find { it.profileIndex == profileIndex }
        _state.value = _state.value.copy(
            activeProfile = selectedProfile,
            hasEverSelectedProfile = selectedProfile != null || _state.value.hasEverSelectedProfile,
        )
        persist()
        WatchedRepository.onProfileChanged(profileIndex)
        TrackingSettingsRepository.onProfileChanged()
        ensureTrackingProvidersRegistered()
        TrackingProviderRegistry.onProfileChanged()
        LibraryRepository.onProfileChanged(profileIndex)
        LibraryDisplaySettingsRepository.onProfileChanged()
        WatchProgressRepository.onProfileChanged(profileIndex)
        AddonRepository.onProfileChanged(profileIndex)
        if (com.nuvio.app.core.build.AppFeaturePolicy.pluginsEnabled) {
            PluginRepository.onProfileChanged(profileIndex)
        }
        ThemeSettingsRepository.onProfileChanged()
        PosterCardStyleRepository.onProfileChanged()
        CardDepthStyleRepository.onProfileChanged()
        PlayerSettingsRepository.onProfileChanged()
        StreamBadgeSettingsRepository.onProfileChanged()
        PinnedStreamSourcesRepository.onProfileChanged()
        P2pSettingsRepository.onProfileChanged()
        UsenetRepository.onProfileChanged()
        HomeCatalogSettingsRepository.onProfileChanged()
        HomeRepository.clear()
        MetaScreenSettingsRepository.onProfileChanged()
        com.nuvio.app.features.shuffle.EpisodeShuffleRepository.onProfileChanged()
        ContinueWatchingPreferencesRepository.onProfileChanged()
        com.nuvio.app.features.watchprogress.ContinueWatchingCardDisplayRepository.onProfileChanged()
        com.nuvio.app.features.watchprogress.ContinueWatchingEnrichmentCache.onProfileChanged()
        EpisodeReleaseNotificationsRepository.onProfileChanged()
        TmdbSettingsRepository.onProfileChanged()
        MdbListSettingsRepository.onProfileChanged()
        com.nuvio.app.features.omdb.OmdbSettingsRepository.onProfileChanged()
        SearchHistoryRepository.onProfileChanged()
        SearchRepository.reset()
        DownloadsRepository.onProfileChanged()
        // New-feature singletons: without these, the previous profile's
        // LiveTV playlists/credentials, debrid API keys, smart-stream
        // settings and cloud items stayed live and were written back
        // under the new profile's scoped keys on the next save.
        SmartStreamSettingsRepository.onProfileChanged()
        DebridSettingsRepository.onProfileChanged()
        WebDavRepository.clearLocalState()
        CloudLibraryRepository.onProfileChanged()
        LiveTvRepository.onProfileChanged()
        UserRatingsRepository.onProfileChanged()
        // Per-profile download plans must not fire under the new profile.
        SmartDownloadsManager.clearLocalState()
        BatchDownloadCoordinator.clearLocalState()
        ServerRepository.onProfileChanged()
        // Trakt comments + app background are profile-scoped latches too:
        // reload synchronously here (before ProfileSettingsSync snapshots
        // its skip-signature), not only via sync-apply / the background
        // host effect, or the previous profile's values leak across the
        // switch and a spurious push can overwrite the remote blob
        // (settings-final3 C6/C8).
        TraktCommentsSettings.onProfileChanged()
        com.nuvio.app.core.ui.background.AppBackgroundRepository.onProfileChanged()
        ProfileSettingsSync.onProfileChanged()
    }

    private suspend fun pushProfiles(profiles: List<ProfilePushPayload>): Boolean {
        if (AuthRepository.state.value.isAnonymous) {
            applyPayloadsLocally(profiles)
            return true
        }
        try {
            val params = buildJsonObject {
                put("p_client_max_profiles", MAX_PROFILES)
                put("p_profiles", json.encodeToJsonElement(profiles))
                putSyncOriginClientId()
            }
            SupabaseProvider.client.postgrest.rpc("sync_push_profiles", params)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (!AuthRepository.signOutIfSessionInvalid(e, "Profile push")) {
                log.e(e) { "Failed to push profiles" }
            }
            return false
        }
        pullProfiles()
        return true
    }

    suspend fun createProfile(
        name: String,
        avatarColorHex: String,
        avatarId: String? = null,
        avatarUrl: String? = null,
        usesPrimaryAddons: Boolean = false,
    ): ProfileCreationResult = profileCreationMutex.withLock {
        val authState = AuthRepository.state.value as? AuthState.Authenticated
            ?: return@withLock ProfileCreationResult.SignInRequired
        val existing = if (authState.isAnonymous) {
            _state.value.profiles
        } else {
            pullProfiles()
        }
        if (AuthRepository.state.value != authState) return@withLock ProfileCreationResult.SignInRequired
        if (existing == null) return@withLock ProfileCreationResult.Failed
        val occupiedIndexes = existing.map { it.profileIndex }.toSet()
        val nextIndex = (1..MAX_PROFILES).firstOrNull { it !in occupiedIndexes }
            ?: return@withLock ProfileCreationResult.LimitReached

        val allPayloads = existing.map { profile ->
            ProfilePushPayload(
                profileIndex = profile.profileIndex,
                name = profile.name,
                avatarColorHex = profile.avatarColorHex,
                usesPrimaryAddons = profile.usesPrimaryAddons,
                usesPrimaryPlugins = profile.usesPrimaryPlugins,
                avatarId = profile.avatarId,
                avatarUrl = profile.avatarUrl,
                profileBackgroundId = profile.profileBackgroundId,
                profileBackgroundUrl = profile.profileBackgroundUrl,
            )
        } + ProfilePushPayload(
            profileIndex = nextIndex,
            name = name,
            avatarColorHex = avatarColorHex,
            usesPrimaryAddons = usesPrimaryAddons,
            avatarId = avatarId,
            avatarUrl = avatarUrl,
        )

        when {
            pushProfiles(allPayloads) -> ProfileCreationResult.Created
            AuthRepository.state.value != authState -> ProfileCreationResult.SignInRequired
            else -> ProfileCreationResult.Failed
        }
    }

    suspend fun updateProfile(
        profileIndex: Int,
        name: String,
        avatarColorHex: String,
        avatarId: String? = null,
        avatarUrl: String? = null,
        profileBackgroundId: String? = null,
        profileBackgroundUrl: String? = null,
        usesPrimaryAddons: Boolean = false,
    ): Boolean {
        if (!isPinUnlockedForEdit(profileIndex)) {
            log.e { "Refusing to update PIN-locked profile $profileIndex without PIN verification" }
            return false
        }
        if (_state.value.profiles.none { it.profileIndex == profileIndex }) return false
        val allPayloads = _state.value.profiles.map { profile ->
            if (profile.profileIndex == profileIndex) {
                ProfilePushPayload(
                    profileIndex = profileIndex,
                    name = name,
                    avatarColorHex = avatarColorHex,
                    usesPrimaryAddons = usesPrimaryAddons,
                    // Preserve the flag: the editor does not expose it,
                    // and omitting it defaulted to false, silently
                    // turning off "uses primary plugins" on every save.
                    usesPrimaryPlugins = profile.usesPrimaryPlugins,
                    avatarId = avatarId,
                    avatarUrl = avatarUrl,
                    profileBackgroundId = profileBackgroundId,
                    profileBackgroundUrl = profileBackgroundUrl,
                )
            } else {
                ProfilePushPayload(
                    profileIndex = profile.profileIndex,
                    name = profile.name,
                    avatarColorHex = profile.avatarColorHex,
                    usesPrimaryAddons = profile.usesPrimaryAddons,
                    usesPrimaryPlugins = profile.usesPrimaryPlugins,
                    avatarId = profile.avatarId,
                    avatarUrl = profile.avatarUrl,
                    profileBackgroundId = profile.profileBackgroundId,
                    profileBackgroundUrl = profile.profileBackgroundUrl,
                )
            }
        }

        return pushProfiles(allPayloads)
    }

    /**
     * Erases local per-profile data so a recreated profile reusing this
     * index does not inherit tracker tokens, LiveTV/WebDAV credentials,
     * debrid API keys, pins, cloud cache, collections, library, addons,
     * plugins or profile-scoped settings. Every erasure is by index and
     * unconditional: deleting a non-active profile must erase its stored
     * data too, not only the active profile's (profiles-final2 C1).
     */
    private fun removeLocalProfileData(profileIndex: Int) {
        runCatching { DebridSettingsRepository.removeProfile(profileIndex) }
        runCatching { WebDavRepository.removeProfile(profileIndex) }
        runCatching { ProfilePinCacheStorage.removePayload(profileIndex) }
        runCatching { ServerRepository.removeProfile(profileIndex) }
        runCatching { UsenetRepository.removeProfile(profileIndex) }
        runCatching { SubtitleDevicePreferencesRepository.removeProfile(profileIndex) }
        runCatching {
            ensureTrackingProvidersRegistered()
            TrackingProviderRegistry.removeStoredProfiles(listOf(profileIndex))
        }
        runCatching { LiveTvRepository.removeProfile(profileIndex) }
        runCatching { CloudLibraryRepository.removeProfile(profileIndex) }
        // Collections/GIF overrides and shuffle settings are per-profile
        // storage too: without erasure a recreated profile reusing this
        // index inherits them (and collections then sync back up).
        runCatching { CollectionRepository.removeProfileData(profileIndex) }
        runCatching {
            com.nuvio.app.features.shuffle.EpisodeShuffleRepository.removeProfileData(profileIndex)
        }
        // Library (items/statuses/display/release-schedule), calendar
        // snapshot and episode-alert payloads are index-scoped too; the
        // library payload is the largest of the set and would otherwise
        // be inherited (and pushed) by a recreated profile.
        runCatching { LibraryRepository.removeProfileData(profileIndex) }
        runCatching { CalendarRepository.removeProfileData(profileIndex) }
        runCatching { EpisodeReleaseNotificationsRepository.removeProfileData(profileIndex) }
        // Per-index erase APIs that exist but were never called
        // (profiles-final2 C1): addon list incl. config-token URLs,
        // pinned sources and smart-stream settings for a non-active
        // deleted profile. Unconditional: each erases by index and is
        // safe for the active profile too.
        runCatching { AddonRepository.removeProfile(profileIndex) }
        runCatching { PinnedStreamSourcesRepository.removeStored(profileIndex) }
        runCatching { SmartStreamSettingsRepository.removeStored(profileIndex) }
        // Plugin repositories/scrapers + cached code, app background/Glass,
        // continue-watching preferences and the trakt-comments flag are
        // index-scoped storage too; erase by index regardless of which
        // profile is active (plugin erase bypasses usesPrimaryPlugins, so
        // deleting a secondary profile never touches the primary's).
        runCatching { PluginRepository.removeProfile(profileIndex) }
        runCatching {
            com.nuvio.app.core.ui.background.AppBackgroundRepository
                .removeProfileData(profileIndex)
        }
        runCatching { ContinueWatchingPreferencesRepository.removeProfileData(profileIndex) }
        runCatching { TraktCommentsSettings.removeProfileData(profileIndex) }
    }

    /**
     * Deleting the active profile with no survivor to switch to: drop the
     * in-memory state of the profile-scoped singletons the delete sweep
     * covers, so the deleted profile's state cannot linger (or be written
     * back under a later-created profile's keys).
     */
    private fun clearDeletedActiveProfileState() {
        CloudLibraryRepository.onProfileChanged()
        LiveTvRepository.onProfileChanged()
        DebridSettingsRepository.clearLocalState()
        WebDavRepository.clearLocalState()
        CollectionRepository.clearLocalState()
        CollectionMobileSettingsRepository.clearLocalState()
        com.nuvio.app.features.shuffle.EpisodeShuffleRepository.clearLocalState()
        LibraryRepository.clearLocalState()
        LibraryDisplaySettingsRepository.clearLocalState()
        CalendarRepository.clearLocalState()
        EpisodeReleaseNotificationsRepository.clearLocalState()
        AddonRepository.clearLocalState()
        PluginRepository.clearLocalState()
        com.nuvio.app.core.ui.background.AppBackgroundRepository.clearLocalState()
        ContinueWatchingPreferencesRepository.clearLocalState()
        com.nuvio.app.features.watchprogress.ContinueWatchingCardDisplayRepository
            .clearLocalState()
        TraktCommentsSettings.clearLocalState()
    }

    suspend fun deleteProfile(profileIndex: Int): Boolean {
        if (!isPinUnlockedForEdit(profileIndex)) {
            log.e { "Refusing to delete PIN-locked profile $profileIndex without PIN verification" }
            return false
        }
        // The session verification is only dropped on success below, so
        // a failed delete can be retried without re-entering the PIN.
        val wasActive = _state.value.activeProfile?.profileIndex == profileIndex ||
            activeProfileIndex == profileIndex
        if (AuthRepository.state.value.isAnonymous) {
            val remaining = _state.value.profiles.filter { it.profileIndex != profileIndex }
            removeLocalProfileData(profileIndex)
            _state.value = _state.value.copy(
                profiles = remaining,
                activeProfile = if (wasActive) remaining.firstOrNull() else _state.value.activeProfile,
            )
            persist()
            // Route through the full switch fan-out: bare index reassignment
            // left every repository holding the deleted profile's state
            // while storage keys pointed at the surviving profile.
            val next = _state.value.activeProfile?.profileIndex
            if (wasActive && next != null) {
                selectProfile(next)
            } else if (wasActive) {
                clearDeletedActiveProfileState()
            }
            pinVerifiedAtEpochMs.remove(profileIndex)
            return true
        }
        return try {
            val params = buildJsonObject {
                put("p_profile_id", profileIndex)
                putSyncOriginClientId()
            }
            SupabaseProvider.client.postgrest.rpc("sync_delete_profile_data", params)
            pinVerifiedAtEpochMs.remove(profileIndex)
            removeLocalProfileData(profileIndex)
            pullProfiles()
            if (wasActive) {
                val survivor = _state.value.activeProfile?.profileIndex
                if (survivor != null) {
                    selectProfile(survivor)
                } else {
                    // No surviving profile to switch to: the deleted
                    // profile's in-memory state must not linger.
                    clearDeletedActiveProfileState()
                }
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (AuthRepository.signOutIfSessionInvalid(e, "Profile delete")) return false
            log.e(e) { "Failed to delete profile $profileIndex" }
            false
        }
    }

    suspend fun verifyPin(profileIndex: Int, pin: String): PinVerifyResult {
        // Anonymous sessions have no server account (same guard as
        // set/clear/recover): verify locally instead of firing an RPC
        // that can only fail and downgrade through the error path.
        val result = if (AuthRepository.state.value !is AuthState.Authenticated ||
            AuthRepository.state.value.isAnonymous
        ) {
            verifyPinLocally(profileIndex, pin)
        } else {
            runCatching {
                val params = buildJsonObject {
                    put("p_profile_id", profileIndex)
                    put("p_pin", pin)
                }
                val rpcResult = SupabaseProvider.client.postgrest.rpc("verify_profile_pin", params)
                rpcResult.decodeSingle<PinVerifyResult>().also { verifyResult ->
                    if (verifyResult.unlocked) {
                        pullProfiles()
                        rememberVerifiedPin(profileIndex = profileIndex, pin = pin)
                    } else {
                        // Count server-rejected attempts locally too, so
                        // toggling connectivity cannot reset the offline
                        // backoff.
                        recordFailedPinAttempt(profileIndex)
                    }
                }
            }.getOrElse { e ->
                if (e is CancellationException) throw e
                log.e(e) { "Failed to verify pin" }
                val errorText = e.message.orEmpty().lowercase()
                if ("lock" in errorText || "too many" in errorText || "retry" in errorText) {
                    // Server-side lockout: falling back to the local check
                    // would defeat it.
                    recordFailedPinAttempt(profileIndex)
                        ?: PinVerifyResult(unlocked = false, retryAfterSeconds = 60)
                } else {
                    verifyPinLocally(profileIndex, pin)
                }
            }
        }
        if (result.unlocked &&
            _state.value.profiles.find { it.profileIndex == profileIndex }?.pinEnabled == true
        ) {
            markPinVerified(profileIndex)
        }
        return result
    }

    suspend fun setPin(profileIndex: Int, pin: String, currentPin: String? = null): PinVerifyResult {
        // Anonymous sessions are Authenticated(isAnonymous = true) but
        // have no server account to store a PIN on; the RPC could only
        // fail, so refuse up front like clearPinWithPassword does.
        if (AuthRepository.state.value !is AuthState.Authenticated ||
            AuthRepository.state.value.isAnonymous
        ) {
            return PinVerifyResult(unlocked = false, message = getString(Res.string.profile_pin_set_requires_internet))
        }

        return try {
            val params = buildJsonObject {
                put("p_profile_id", profileIndex)
                put("p_pin", pin)
                currentPin?.let { put("p_current_pin", it) }
            }
            val rpcResult = SupabaseProvider.client.postgrest.rpc("set_profile_pin", params)
            // Rejection may arrive as a PinVerifyResult payload instead
            // of an error; only cache the PIN locally (offline unlock)
            // once the server has actually accepted it.
            val rejection = parsePinRpcRejection(rpcResult.data)
            if (rejection != null) {
                rejection.copy(
                    message = rejection.message
                        ?: getString(Res.string.profile_pin_set_failed),
                )
            } else {
                pullProfiles()
                rememberVerifiedPin(profileIndex = profileIndex, pin = pin)
                markPinVerified(profileIndex)
                PinVerifyResult(unlocked = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.e(e) { "Failed to set pin" }
            PinVerifyResult(unlocked = false, message = getString(Res.string.profile_pin_set_failed))
        }
    }

    suspend fun clearPin(profileIndex: Int, currentPin: String? = null): PinVerifyResult {
        if (AuthRepository.state.value !is AuthState.Authenticated ||
            AuthRepository.state.value.isAnonymous
        ) {
            return PinVerifyResult(unlocked = false, message = getString(Res.string.profile_pin_clear_requires_internet))
        }

        return try {
            val params = buildJsonObject {
                put("p_profile_id", profileIndex)
                currentPin?.let { put("p_current_pin", it) }
            }
            val rpcResult = SupabaseProvider.client.postgrest.rpc("clear_profile_pin", params)
            // As in setPin: a payload-reported rejection must not drop
            // the local PIN cache or report success.
            val rejection = parsePinRpcRejection(rpcResult.data)
            if (rejection != null) {
                rejection.copy(
                    message = rejection.message
                        ?: getString(Res.string.profile_pin_clear_failed),
                )
            } else {
                pullProfiles()
                ProfilePinCacheStorage.removePayload(profileIndex)
                // Keep edit access if the pull above did not refresh pinEnabled.
                markPinVerified(profileIndex)
                PinVerifyResult(unlocked = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.e(e) { "Failed to clear pin" }
            PinVerifyResult(unlocked = false, message = getString(Res.string.profile_pin_clear_failed))
        }
    }

    /**
     * Forgotten-PIN recovery: clears the profile PIN after proving account
     * ownership with the account password. Returns the outcome so the UI
     * can surface a wrong password / lockout instead of failing silently.
     */
    suspend fun clearPinWithPassword(profileIndex: Int, accountPassword: String): PinVerifyResult {
        // Anonymous sessions have no account password to recover with.
        if (AuthRepository.state.value !is AuthState.Authenticated ||
            AuthRepository.state.value.isAnonymous
        ) {
            return PinVerifyResult(
                unlocked = false,
                message = getString(Res.string.profile_pin_clear_requires_internet),
            )
        }
        return try {
            val params = buildJsonObject {
                put("p_account_password", accountPassword)
                put("p_profile_id", profileIndex)
            }
            val rpcResult = SupabaseProvider.client.postgrest
                .rpc("clear_profile_pin_with_account_password", params)
            // The RPC may report rejection as a PinVerifyResult payload
            // (like verify_profile_pin) instead of a PostgREST error; a
            // void/empty payload with no error means it cleared.
            val rejection = parsePinRpcRejection(rpcResult.data)
            if (rejection != null) {
                rejection.copy(
                    message = rejection.message
                        ?: getString(Res.string.profile_pin_clear_failed),
                )
            } else {
                pullProfiles()
                ProfilePinCacheStorage.removePayload(profileIndex)
                // Account-password proof also unlocks editing, even if the
                // pull above did not refresh pinEnabled.
                markPinVerified(profileIndex)
                PinVerifyResult(unlocked = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.e(e) { "Failed to clear pin with password" }
            PinVerifyResult(
                unlocked = false,
                message = getString(Res.string.profile_pin_clear_failed),
            )
        }
    }

    /**
     * Refreshes PIN lock flags from the server (e.g. a PIN set/cleared
     * on another device mid-session) and re-locks any profile whose lock
     * state changed, instead of riding on the stale cached flags and
     * session verification until the next full [pullProfiles]. Profiles
     * absent from the response are left unchanged, and any failure
     * leaves local state untouched.
     */
    suspend fun pullProfileLocks(): List<ProfileLockState> {
        val authState = AuthRepository.state.value
        if (authState !is AuthState.Authenticated || authState.isAnonymous) return emptyList()
        val locks = try {
            val result = SupabaseProvider.client.postgrest.rpc("sync_pull_profile_locks")
            result.decodeList<ProfileLockState>()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.e(e) { "Failed to pull profile locks" }
            return emptyList()
        }
        if (locks.isEmpty() || AuthRepository.state.value != authState) return locks
        val locksByIndex = locks.associateBy { it.profileIndex }
        var changed = false
        val updated = _state.value.profiles.map { profile ->
            val lock = locksByIndex[profile.profileIndex] ?: return@map profile
            if (lock.pinEnabled == profile.pinEnabled &&
                lock.pinLockedUntil == profile.pinLockedUntil
            ) {
                profile
            } else {
                changed = true
                if (lock.pinEnabled != profile.pinEnabled) {
                    pinVerifiedAtEpochMs.remove(profile.profileIndex)
                }
                profile.copy(
                    pinEnabled = lock.pinEnabled,
                    pinLockedUntil = lock.pinLockedUntil,
                )
            }
        }
        if (changed) {
            _state.value = _state.value.copy(
                profiles = updated,
                activeProfile = updated.find { it.profileIndex == activeProfileIndex }
                    ?: _state.value.activeProfile,
            )
            syncPinCache(updated)
            persist()
        }
        return locks
    }

    private fun applyPayloadsLocally(payloads: List<ProfilePushPayload>) {
        val authState = AuthRepository.state.value as? AuthState.Authenticated ?: return
        val existingByIndex = _state.value.profiles.associateBy { it.profileIndex }
        val profiles = payloads.map { p ->
            val existing = existingByIndex[p.profileIndex]
            NuvioProfile(
                id = existing?.id.orEmpty(),
                userId = authState.userId,
                profileIndex = p.profileIndex,
                name = p.name,
                avatarColorHex = p.avatarColorHex,
                avatarId = p.avatarId,
                avatarUrl = p.avatarUrl,
                profileBackgroundId = p.profileBackgroundId,
                profileBackgroundUrl = p.profileBackgroundUrl,
                usesPrimaryAddons = p.usesPrimaryAddons,
                usesPrimaryPlugins = p.usesPrimaryPlugins,
                // Server-owned fields the payload does not carry; keep
                // them instead of resetting pinEnabled/timestamps on
                // every local (anonymous) save.
                pinEnabled = existing?.pinEnabled ?: false,
                pinLockedUntil = existing?.pinLockedUntil,
                createdAt = existing?.createdAt.orEmpty(),
                updatedAt = existing?.updatedAt.orEmpty(),
            )
        }.sortedBy { it.profileIndex }
        val previousActiveIndex = activeProfileIndex
        _state.value = _state.value.copy(
            profiles = profiles,
            isLoaded = true,
            activeProfile = profiles.find { it.profileIndex == activeProfileIndex } ?: profiles.firstOrNull(),
        )
        syncPinCache(profiles)
        adoptResolvedActiveProfile(previousActiveIndex)
    }

    /**
     * If resolving the profile list moved the active profile (it vanished
     * remotely/locally), run the full switch fan-out instead of silently
     * reassigning the index: otherwise profile-scoped singletons that
     * latch on load (library display settings etc.) keep the deleted
     * profile's state and persist it under the new profile's key.
     */
    private fun adoptResolvedActiveProfile(previousActiveIndex: Int) {
        val resolved = _state.value.activeProfile?.profileIndex
        when {
            resolved == null -> persist()
            resolved != previousActiveIndex -> selectProfile(resolved)
            else -> {
                activeProfileIndex = resolved
                persist()
            }
        }
    }

    private fun decodeStoredPayload(): StoredProfilePayload? {
        val payload = ProfileStorage.loadPayload().orEmpty().trim()
        if (payload.isEmpty()) return null

        return runCatching {
            json.decodeFromString<StoredProfilePayload>(payload)
        }.getOrNull()
    }

    private fun applyStoredPayload(stored: StoredProfilePayload) {
        val profiles = stored.profiles.sortedBy { it.profileIndex }
        activeProfileIndex = stored.activeProfileIndex
        _state.value = ProfileState(
            profiles = profiles,
            activeProfile = profiles.find { it.profileIndex == activeProfileIndex } ?: profiles.firstOrNull(),
            isLoaded = profiles.isNotEmpty(),
            hasEverSelectedProfile = stored.hasEverSelectedProfile,
            rememberLastProfileEnabled = stored.rememberLastProfileEnabled,
        )
        _state.value.activeProfile?.let { activeProfileIndex = it.profileIndex }
        syncPinCache(profiles)
    }

    private fun rememberVerifiedPin(profileIndex: Int, pin: String) {
        val profile = _state.value.profiles.find { it.profileIndex == profileIndex }
        val salt = generateProfilePinSalt()
        val payload = CachedProfilePinPayload(
            salt = salt,
            digest = hashProfilePin(profileIndex = profileIndex, salt = salt, pin = pin),
            profileUpdatedAt = profile?.updatedAt.orEmpty(),
        )
        ProfilePinCacheStorage.savePayload(profileIndex, json.encodeToString(payload))
    }

    private fun verifyPinLocally(profileIndex: Int, pin: String): PinVerifyResult {
        val profile = _state.value.profiles.find { it.profileIndex == profileIndex }
        if (profile?.pinEnabled != true) {
            return PinVerifyResult(unlocked = true)
        }

        val payload = ProfilePinCacheStorage.loadPayload(profileIndex).orEmpty().trim()
        if (payload.isEmpty()) {
            return PinVerifyResult(
                unlocked = false,
                message = localizedString(Res.string.profile_pin_offline_verification_requires_online),
            )
        }

        val cached = runCatching {
            json.decodeFromString<CachedProfilePinPayload>(payload)
        }.getOrNull() ?: return PinVerifyResult(
            unlocked = false,
            message = localizedString(Res.string.profile_pin_offline_verification_requires_online),
        )

        if (
            cached.profileUpdatedAt.isNotBlank() &&
            profile.updatedAt.isNotBlank() &&
            cached.profileUpdatedAt != profile.updatedAt
        ) {
            ProfilePinCacheStorage.removePayload(profileIndex)
            return PinVerifyResult(
                unlocked = false,
                message = localizedString(Res.string.profile_pin_changed_requires_refresh),
            )
        }

        val nowMs = Clock.System.now().toEpochMilliseconds()
        if (cached.lockedUntilEpochMs > nowMs) {
            return PinVerifyResult(
                unlocked = false,
                retryAfterSeconds = ((cached.lockedUntilEpochMs - nowMs + 999L) / 1_000L)
                    .coerceAtLeast(1L).toInt(),
            )
        }

        val digest = hashProfilePin(profileIndex = profileIndex, salt = cached.salt, pin = pin)
        return if (profilePinDigestsEqual(digest, cached.digest)) {
            if (cached.failedAttempts != 0 || cached.lockedUntilEpochMs != 0L) {
                ProfilePinCacheStorage.savePayload(
                    profileIndex,
                    json.encodeToString(
                        cached.copy(failedAttempts = 0, lockedUntilEpochMs = 0L),
                    ),
                )
            }
            PinVerifyResult(unlocked = true)
        } else {
            recordFailedPinAttempt(profileIndex, cached)
                ?: PinVerifyResult(
                    unlocked = false,
                    message = localizedString(Res.string.pin_incorrect),
                )
        }
    }

    /**
     * Persists one more failed PIN attempt (with exponential lockout) in
     * the cached payload. Returns a locked-out result when this attempt
     * tripped the lockout, or null when the caller should report a plain
     * incorrect PIN. No-op without a cached payload.
     */
    private fun recordFailedPinAttempt(
        profileIndex: Int,
        knownPayload: CachedProfilePinPayload? = null,
    ): PinVerifyResult? {
        val cached = knownPayload ?: run {
            val raw = ProfilePinCacheStorage.loadPayload(profileIndex).orEmpty().trim()
            if (raw.isEmpty()) return null
            runCatching { json.decodeFromString<CachedProfilePinPayload>(raw) }
                .getOrNull() ?: return null
        }
        val failedAttempts = cached.failedAttempts + 1
        val lockSeconds = profilePinLockSeconds(failedAttempts)
        val lockedUntilEpochMs = if (lockSeconds > 0L) {
            Clock.System.now().toEpochMilliseconds() + lockSeconds * 1_000L
        } else {
            0L
        }
        ProfilePinCacheStorage.savePayload(
            profileIndex,
            json.encodeToString(
                cached.copy(
                    failedAttempts = failedAttempts,
                    lockedUntilEpochMs = lockedUntilEpochMs,
                ),
            ),
        )
        return if (lockSeconds > 0L) {
            PinVerifyResult(unlocked = false, retryAfterSeconds = lockSeconds.toInt())
        } else {
            null
        }
    }

    private fun syncPinCache(profiles: List<NuvioProfile>) {
        val profilesByIndex = profiles.associateBy { it.profileIndex }
        for (profileIndex in 1..MAX_PROFILES) {
            val profile = profilesByIndex[profileIndex]
            if (profile == null || !profile.pinEnabled) {
                ProfilePinCacheStorage.removePayload(profileIndex)
                continue
            }

            val raw = ProfilePinCacheStorage.loadPayload(profileIndex).orEmpty().trim()
            if (raw.isEmpty()) continue

            val cached = runCatching {
                json.decodeFromString<CachedProfilePinPayload>(raw)
            }.getOrNull() ?: run {
                ProfilePinCacheStorage.removePayload(profileIndex)
                continue
            }

            if (
                cached.profileUpdatedAt.isNotBlank() &&
                profile.updatedAt.isNotBlank() &&
                cached.profileUpdatedAt != profile.updatedAt
            ) {
                ProfilePinCacheStorage.removePayload(profileIndex)
            }
        }
    }

    private fun persist() {
        val authState = AuthRepository.state.value as? AuthState.Authenticated ?: return
        val state = _state.value
        ProfileStorage.savePayload(
            json.encodeToString(
                StoredProfilePayload(
                    userId = authState.userId,
                    activeProfileIndex = activeProfileIndex,
                    hasEverSelectedProfile = state.hasEverSelectedProfile,
                    rememberLastProfileEnabled = state.rememberLastProfileEnabled,
                    profiles = state.profiles,
                ),
            ),
        )
    }
}

@kotlinx.serialization.Serializable
data class ProfileLockState(
    @kotlinx.serialization.SerialName("profile_index") val profileIndex: Int,
    @kotlinx.serialization.SerialName("pin_enabled") val pinEnabled: Boolean = false,
    @kotlinx.serialization.SerialName("pin_locked_until") val pinLockedUntil: String? = null,
)
