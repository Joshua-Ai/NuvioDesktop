package com.nuvio.app.features.livetv

import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.userId
import com.nuvio.app.core.network.isBlockedUntrustedHost
import com.nuvio.app.core.network.untrustedUrlHost
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.player.PlaybackDrm
import com.nuvio.app.features.player.PlaybackDrmRegistry
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.parseKodiDrm
import com.nuvio.app.features.profiles.MAX_PROFILES
import com.nuvio.app.features.profiles.ProfileRepository
import io.ktor.http.decodeURLQueryComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_unable_to_play_stream
import org.jetbrains.compose.resources.getString
import kotlin.random.Random
import kotlin.time.Clock

/**
 * Playlist-supplied EPG URLs are auto-fetched, so a hostile playlist must
 * not aim them at the LAN/metadata endpoints or fan out unboundedly.
 * User-entered EPG sources are not filtered (local guides are legitimate).
 */
internal fun sanitizeAutoDetectedEpgUrls(urls: List<String>): List<String> =
    urls.distinct()
        .filter { url ->
            val scheme = url.substringBefore("://", "").lowercase()
            if (scheme != "http" && scheme != "https") return@filter false
            // Shared guard: also blocks non-canonical numeric forms
            // (127.1, 0x7f000001) and IPv6 loopback/ULA/link-local that
            // the old prefix checks missed.
            val host = untrustedUrlHost(url)
            host != null && !isBlockedUntrustedHost(host)
        }
        .take(3)

/** Non-reversible in-memory key: source URLs/MACs carry credentials. */
internal fun liveTvHashedKey(prefix: String, value: String): String =
    "$prefix:${value.length}:${value.hashCode()}:${value.reversed().hashCode()}"

object LiveTvRepository {
    private val log = Logger.withTag("LiveTvRepository")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _uiState = MutableStateFlow(LiveTvUiState())
    val uiState: StateFlow<LiveTvUiState> = _uiState.asStateFlow()

    private var hasLoaded = false
    private var loadedProfileId: Int? = null
    private var loadedUserId: String? = null
    private var profileWatcherStarted = false
    private var channelsRequested = false
    private var channelsSignature: String? = null
    private var refreshJob: Job? = null
    private var restoredEpg: LiveTvCachedEpg? = null
    private var epgJob: Job? = null
    private var detectedEpgUrls: List<String> = emptyList()
    private val epgGuideCache = mutableMapOf<String, LiveTvCachedEpgGuide>()

    /**
     * Bumped on every profile/account reset. Async refresh/EPG/cache work
     * captures it at start and re-checks before applying state or writing
     * cache files: cancellation alone cannot stop a blocking encode/write
     * already running in Dispatchers.Default, and without this a pre-switch
     * save could land in the new profile (or survive an account wipe).
     */
    private var stateGeneration = 0

    fun ensureLoaded() {
        startProfileWatcher()
        val profileId = ProfileRepository.activeProfileId
        val userId = AuthRepository.state.value.userId
        if (hasLoaded && (loadedProfileId != profileId || loadedUserId != userId)) {
            // Profile/account changed since state was read: in-memory
            // playlists, credentials, favorites and channels belong to the
            // previous profile and must never be shown or written back
            // under the new one (storage keys are profile-scoped).
            resetInMemoryState()
        }
        if (hasLoaded) return
        hasLoaded = true
        loadedProfileId = profileId
        loadedUserId = userId
        val playlists = loadSavedPlaylists()
        _uiState.value = LiveTvUiState(
            playlistUrl = playlists.firstEnabledUrlSource(),
            playlists = playlists,
            stalkerSettings = LiveTvStorage.loadStalkerSettings(),
            xtreamSettings = LiveTvStorage.loadXtreamSettings(),
            favoriteChannelIds = loadFavoriteChannelIds(),
            lastWatchedChannelId = LiveTvStorage.loadLastWatchedChannelId(),
            recentChannelIds = loadRecentChannelIds(),
            isChannelGridEnabled = LiveTvStorage.loadChannelViewMode() == "grid",
            isNavigationEnabled = LiveTvStorage.loadNavigationEnabled() ?: true,
            epgSources = decodeEpgSources(LiveTvStorage.loadEpgSourcesBlob().orEmpty()),
            isEpgAutoDetectEnabled = LiveTvStorage.loadEpgAutoDetectEnabled() ?: true,
        )
        publishNavigationVisibility()
    }

    /**
     * Live TV is not wired into ProfileRepository's onProfileChanged list
     * or the account cleaner, so it watches profile/auth state itself and
     * reloads on change. This also keeps navigation visibility correct
     * after a switch without waiting for the tab to be opened.
     */
    private fun startProfileWatcher() {
        if (profileWatcherStarted) return
        profileWatcherStarted = true
        scope.launch {
            ProfileRepository.state.collect {
                if (hasLoaded && loadedProfileId != ProfileRepository.activeProfileId) {
                    ensureLoaded()
                }
            }
        }
        scope.launch {
            AuthRepository.state.collect { auth ->
                if (hasLoaded && loadedUserId != auth.userId) {
                    ensureLoaded()
                }
            }
        }
    }

    /** Hook for ProfileRepository.selectProfile; the watcher above also covers it. */
    fun onProfileChanged() {
        if (hasLoaded) ensureLoaded()
    }

    /**
     * Account-wipe hook for LocalAccountDataCleaner: clears in-memory state
     * and every profile's stored Live TV data (playlists, Xtream/Stalker
     * credentials, favorites/recents, EPG sources) and cache files, so
     * nothing survives into the next account on this device.
     */
    fun clearLocalState() {
        resetInMemoryState()
        LiveTvStorage.clearAllProfiles(1..MAX_PROFILES)
        LiveTvCacheStore.clearAllProfiles(1..MAX_PROFILES)
        publishNavigationVisibility()
    }

    /** Profile-deletion hook: wipe that profile's stored LiveTV data + cache. */
    fun removeProfile(profileId: Int) {
        if (loadedProfileId == profileId) resetInMemoryState()
        LiveTvStorage.clearAllProfiles(profileId..profileId)
        LiveTvCacheStore.clearAllProfiles(profileId..profileId)
    }

    private fun resetInMemoryState() {
        stateGeneration++
        // Registered ClearKeys/license URLs belong to the previous
        // profile/account; never retain them across a switch or wipe.
        PlaybackDrmRegistry.clear()
        refreshJob?.cancel()
        refreshJob = null
        epgJob?.cancel()
        epgJob = null
        hasLoaded = false
        loadedProfileId = null
        loadedUserId = null
        channelsRequested = false
        channelsSignature = null
        restoredEpg = null
        detectedEpgUrls = emptyList()
        epgGuideCache.clear()
        clearLiveTvPortalSession()
        LiveTvSportsRepository.resetForProfileChange()
        LiveTvSportsAddonRepository.resetForProfileChange()
        LiveTvOnDemandRepository.resetForProfileChange()
        _uiState.value = LiveTvUiState()
    }

    fun ensureChannelsLoaded() {
        ensureLoaded()
        if (channelsRequested) return
        channelsRequested = true
        val state = _uiState.value
        if (!state.hasPlaylist) return
        val signature = liveTvChannelSourceSignature(state)
        val generation = stateGeneration
        val profileId = ProfileRepository.activeProfileId
        _uiState.value = state.copy(isLoading = true, errorMessage = null)
        refreshJob = scope.launch {
            val cachedChannels = withContext(Dispatchers.Default) { LiveTvCacheStore.loadChannels(profileId) }
                ?.takeIf { it.signature == signature && it.channels.isNotEmpty() }
            if (generation != stateGeneration) return@launch
            restoredEpg = withContext(Dispatchers.Default) { LiveTvCacheStore.loadEpg(profileId) }
            if (generation != stateGeneration) return@launch
            if (cachedChannels != null && liveTvChannelSourceSignature(_uiState.value) == signature) {
                detectedEpgUrls = sanitizeAutoDetectedEpgUrls(cachedChannels.epgUrls)
                channelsSignature = signature
                _uiState.value = _uiState.value.copy(
                    channels = cachedChannels.channels,
                    isLoading = false,
                    errorMessage = null,
                )
                refreshEpg(force = false)
                return@launch
            }
            refresh()
        }
    }

    fun savePlaylistUrl(url: String) {
        ensureLoaded()
        val normalized = url.trim()
        val playlists = if (normalized.isBlank()) {
            emptyList()
        } else {
            listOf(createUrlPlaylist(normalized))
        }
        persistPlaylists(playlists)
        _uiState.value = _uiState.value.copy(
            playlistUrl = playlists.firstEnabledUrlSource(),
            playlists = playlists,
            channels = emptyList(),
            isLoading = false,
            errorMessage = null,
        )
        publishNavigationVisibility()
        if (playlists.isNotEmpty()) {
            refresh()
        }
    }

    fun addPlaylistUrl(url: String) {
        addPlaylistUrl(name = null, url = url)
    }

    fun addPlaylistUrl(name: String?, url: String) {
        ensureLoaded()
        val normalized = url.trim()
        if (normalized.isBlank()) return

        if (normalized.length > LiveTvLimits.maxSourceUrlChars) return
        val current = _uiState.value.playlists
        if (current.size >= LiveTvLimits.maxPlaylists) return
        if (current.any { it.type == LiveTvPlaylistType.Url && it.source.equals(normalized, ignoreCase = true) }) {
            return
        }

        val playlists = current + createUrlPlaylist(normalized, name)
        persistPlaylists(playlists)
        _uiState.value = _uiState.value.copy(
            playlistUrl = playlists.firstEnabledUrlSource(),
            playlists = playlists,
            errorMessage = null,
        )
        publishNavigationVisibility()
        refresh()
    }

    fun addLocalPlaylist(fileName: String?, content: String) {
        addLocalPlaylist(name = null, fileName = fileName, content = content)
    }

    fun addLocalPlaylist(name: String?, fileName: String?, content: String) {
        ensureLoaded()
        val normalizedContent = content.trim()
        if (normalizedContent.isBlank()) return
        // Stored whole in the settings blob and re-parsed on refresh, so a
        // local playlist gets the same size bound as a fetched one.
        if (normalizedContent.length > LiveTvLimits.playlistMaxBytes) {
            log.w { "Local playlist rejected: ${normalizedContent.length} chars over cap" }
            return
        }
        val currentPlaylists = _uiState.value.playlists
        if (currentPlaylists.size >= LiveTvLimits.maxPlaylists) return
        val localAggregate = currentPlaylists
            .filter { it.type == LiveTvPlaylistType.LocalFile }
            .sumOf { it.source.length }
        if (localAggregate + normalizedContent.length > LiveTvLimits.maxLocalPlaylistsAggregateBytes) {
            log.w { "Local playlist rejected: aggregate local sources over cap" }
            return
        }

        val fallbackName = name?.trim()?.takeIf(String::isNotBlank)
            ?: fileName
                ?.let { file -> file.substringBeforeLast('.', missingDelimiterValue = file) }
                ?.trim()
                ?.takeIf(String::isNotBlank)
            ?: "Local playlist"
        val playlist = LiveTvPlaylist(
            id = stablePlaylistId("local:${fallbackName}:${normalizedContent.hashCode()}:${Random.nextInt()}", _uiState.value.playlists.size),
            name = fallbackName,
            type = LiveTvPlaylistType.LocalFile,
            source = normalizedContent,
            isEnabled = true,
        )
        val playlists = _uiState.value.playlists + playlist
        persistPlaylists(playlists)
        _uiState.value = _uiState.value.copy(
            playlistUrl = playlists.firstEnabledUrlSource(),
            playlists = playlists,
            errorMessage = null,
        )
        publishNavigationVisibility()
        refresh()
    }

    fun updatePlaylist(playlistId: String, name: String, source: String) {
        ensureLoaded()
        val current = _uiState.value.playlists
        val existing = current.firstOrNull { it.id == playlistId } ?: return
        val normalizedName = name.trim().ifBlank { existing.name }
        val normalizedSource = source.trim()
        if (normalizedSource.isBlank()) return
        // Same bounds as add: an edit must not smuggle in an oversized
        // local source or a payload-length URL the add paths reject.
        when (existing.type) {
            LiveTvPlaylistType.Url ->
                if (normalizedSource.length > LiveTvLimits.maxSourceUrlChars) return
            LiveTvPlaylistType.LocalFile -> {
                if (normalizedSource.length > LiveTvLimits.playlistMaxBytes) return
                val othersAggregate = current
                    .filter { it.id != playlistId && it.type == LiveTvPlaylistType.LocalFile }
                    .sumOf { it.source.length }
                if (othersAggregate + normalizedSource.length >
                    LiveTvLimits.maxLocalPlaylistsAggregateBytes
                ) return
            }
        }
        if (existing.type == LiveTvPlaylistType.Url && current.any {
                it.id != playlistId &&
                    it.type == LiveTvPlaylistType.Url &&
                    it.source.equals(normalizedSource, ignoreCase = true)
            }
        ) {
            return
        }

        val playlists = current.map { playlist ->
            if (playlist.id == playlistId) {
                playlist.copy(
                    name = normalizedName,
                    source = normalizedSource,
                )
            } else {
                playlist
            }
        }
        persistPlaylists(playlists)
        _uiState.value = _uiState.value.copy(
            playlistUrl = playlists.firstEnabledUrlSource(),
            playlists = playlists,
            errorMessage = null,
        )
        publishNavigationVisibility()
        refresh()
    }

    fun removePlaylist(playlistId: String) {
        ensureLoaded()
        val playlists = _uiState.value.playlists.filterNot { it.id == playlistId }
        persistPlaylists(playlists)
        _uiState.value = _uiState.value.copy(
            playlistUrl = playlists.firstEnabledUrlSource(),
            playlists = playlists,
            channels = emptyList(),
            isLoading = false,
            errorMessage = null,
        )
        publishNavigationVisibility()
        if (playlists.any { it.isEnabled }) {
            refresh()
        }
    }

    fun setPlaylistEnabled(playlistId: String, isEnabled: Boolean) {
        ensureLoaded()
        val current = _uiState.value.playlists
        if (current.none { it.id == playlistId }) return

        val playlists = current.map { playlist ->
            if (playlist.id == playlistId) {
                playlist.copy(isEnabled = isEnabled)
            } else {
                playlist
            }
        }
        persistPlaylists(playlists)
        _uiState.value = _uiState.value.copy(
            playlistUrl = playlists.firstEnabledUrlSource(),
            playlists = playlists,
            channels = emptyList(),
            isLoading = false,
            errorMessage = null,
        )
        publishNavigationVisibility()
        if (playlists.any { it.isEnabled }) {
            refresh()
        }
    }

    fun setNavigationEnabled(enabled: Boolean) {
        ensureLoaded()
        if (_uiState.value.isNavigationEnabled == enabled) return

        LiveTvStorage.saveNavigationEnabled(enabled)
        _uiState.value = _uiState.value.copy(isNavigationEnabled = enabled)
        publishNavigationVisibility()
    }

    fun saveStalkerSettings(settings: LiveTvStalkerSettings) {
        ensureLoaded()
        val normalized = settings.copy(
            portalUrl = settings.portalUrl.trim().trimEnd('/'),
            macAddress = settings.macAddress.trim().uppercase(),
            username = settings.username.trim(),
            password = settings.password.trim(),
        )
        LiveTvStorage.saveStalkerSettings(normalized)
        _uiState.value = _uiState.value.copy(stalkerSettings = normalized, errorMessage = null)
        publishNavigationVisibility()
        refresh()
    }

    fun saveXtreamSettings(settings: LiveTvXtreamSettings) {
        ensureLoaded()
        val normalized = settings.copy(
            serverUrl = settings.serverUrl.trim().trimEnd('/').substringBefore("/player_api.php").trimEnd('/'),
            username = settings.username.trim(),
            password = settings.password.trim(),
        )
        LiveTvStorage.saveXtreamSettings(normalized)
        _uiState.value = _uiState.value.copy(xtreamSettings = normalized, errorMessage = null)
        publishNavigationVisibility()
        refresh()
    }

    fun removeStalker() = saveStalkerSettings(LiveTvStalkerSettings())
    fun removeXtream() = saveXtreamSettings(LiveTvXtreamSettings())

    fun reloadChannels() {
        refresh()
    }

    fun reloadEpg() {
        refreshEpg(force = true)
    }

    /**
     * Makes [channel] playable: resolves Stalker portal links, registers
     * DRM for the engine, and records the channel as watched/recents
     * (initial click and in-player switch alike, but not when the desktop
     * DRM gate will block it).
     *
     * Throws [LiveTvPlaybackException] after showing an error toast when a
     * Stalker link cannot be resolved; callers must abort rather than fall
     * back to the unresolved channel. Prefer [prepareForPlaybackOrNull].
     *
     * DRM is gated by platform/engine capability, not by name: only local
     * ClearKey pairs play anywhere today (desktop mpv has no CDM; the
     * Android/iOS engines likewise consume ClearKey only), so a Widevine /
     * license-URL channel is blocked honestly on every platform via
     * [isDrmBlockedOnThisPlatform] and is neither registered nor marked
     * watched. See [forThisPlatformPlayback].
     */
    suspend fun prepareForPlayback(channel: LiveTvChannel): LiveTvChannel {
        ensureLoaded()
        val playable = try {
            if (channel.stalkerCommand.isNullOrBlank()) {
                channel
            } else {
                preparePortalChannelForPlayback(channel, _uiState.value.stalkerSettings)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log.w { "Failed to prepare live channel for playback (${error::class.simpleName})" }
            NuvioToastController.show(getString(Res.string.player_unable_to_play_stream))
            throw if (error is LiveTvPlaybackException) {
                error
            } else {
                LiveTvPlaybackException("Could not prepare ${channel.name} for playback.", error)
            }
        }
        if (!playable.isDrmBlockedOnThisPlatform) {
            PlaybackDrmRegistry.register(playable.streamUrl, playable.drm)
            // Recorded here so the initial click counts, not only an
            // in-player zap; markChannelWatched itself honours private
            // viewing.
            markChannelWatched(playable)
        }
        return playable.forThisPlatformPlayback()
    }

    /**
     * [prepareForPlayback] for launch sites: null means preparation failed
     * (the error toast is already shown) and playback must be aborted —
     * never fall back to the unresolved channel.
     */
    suspend fun prepareForPlaybackOrNull(channel: LiveTvChannel): LiveTvChannel? =
        try {
            prepareForPlayback(channel)
        } catch (error: CancellationException) {
            throw error
        } catch (_: LiveTvPlaybackException) {
            null
        }

    fun refresh() {
        ensureLoaded()
        val currentState = _uiState.value
        val playlists = currentState.playlists
        if (!currentState.hasPlaylist) {
            _uiState.value = _uiState.value.copy(
                playlistUrl = "",
                playlists = emptyList(),
                channels = emptyList(),
                isLoading = false,
                errorMessage = null,
            )
            publishNavigationVisibility()
            return
        }

        val enabledPlaylists = playlists.filter { it.isEnabled }
        val hasEnabledPortal = (currentState.xtreamSettings.isConfigured && currentState.xtreamSettings.isEnabled) ||
            (currentState.stalkerSettings.isConfigured && currentState.stalkerSettings.isEnabled)
        if (enabledPlaylists.isEmpty() && !hasEnabledPortal) {
            _uiState.value = _uiState.value.copy(
                playlistUrl = "",
                playlists = playlists,
                channels = emptyList(),
                isLoading = false,
                errorMessage = null,
            )
            return
        }

        channelsRequested = true
        val signature = liveTvChannelSourceSignature(currentState)
        val generation = stateGeneration
        val profileId = ProfileRepository.activeProfileId
        _uiState.value = _uiState.value.copy(isLoading = true, errorMessage = null)
        refreshJob?.cancel()
        refreshJob = scope.launch {
            val loadedChannels = mutableListOf<LiveTvChannel>()
            val failedPlaylistNames = mutableListOf<String>()
            val playlistEpgUrls = mutableListOf<String>()

            // Bounded fetch size and bounded parallelism (serialized in
            // performance mode): several large playlists/portals at once
            // is exactly what stalls a Surface Go 2 during refresh. The
            // same channels load, just with less peak memory/CPU.
            val fetchPermits = Semaphore(LiveTvLimits.playlistFetchConcurrency)
            val playlistResults = enabledPlaylists.map { playlist ->
                async {
                    fetchPermits.withPermit {
                        runCatching {
                            val payload = when (playlist.type) {
                                LiveTvPlaylistType.Url -> liveTvHttpGetTextBounded(
                                    playlist.source,
                                    emptyMap(),
                                    LiveTvLimits.playlistMaxBytes,
                                )
                                LiveTvPlaylistType.LocalFile -> playlist.source
                                    .also { content ->
                                        require(content.length <= LiveTvLimits.playlistMaxBytes) {
                                            "Local playlist larger than cap"
                                        }
                                    }
                            }
                            withContext(Dispatchers.Default) {
                                parseM3uEpgUrls(payload) to parseM3uPlaylist(payload, playlist)
                            }
                        }
                    }
                }
            }
            val xtreamResult = if (currentState.xtreamSettings.isConfigured && currentState.xtreamSettings.isEnabled) {
                async {
                    fetchPermits.withPermit {
                        runCatching { withContext(Dispatchers.Default) { fetchXtreamChannels(currentState.xtreamSettings) } }
                    }
                }
            } else {
                null
            }
            val stalkerResult = if (currentState.stalkerSettings.isConfigured && currentState.stalkerSettings.isEnabled) {
                async {
                    fetchPermits.withPermit {
                        runCatching { withContext(Dispatchers.Default) { fetchStalkerChannels(currentState.stalkerSettings) } }
                    }
                }
            } else {
                null
            }

            enabledPlaylists.zip(playlistResults.awaitAll()).forEach { (playlist, result) ->
                result.fold(
                    onSuccess = { (epgUrls, channels) ->
                        playlistEpgUrls += epgUrls
                        loadedChannels += channels
                    },
                    onFailure = { error ->
                        if (error is CancellationException) throw error
                        failedPlaylistNames += playlist.name
                        // Throwable not passed to the logger: playlist/Xtream/Stalker request
                        // URLs carry credentials and can appear in exception messages.
                        log.w { "Failed to load live TV playlist ${playlist.name} (${error::class.simpleName})" }
                    },
                )
            }

            xtreamResult?.await()?.fold(
                onSuccess = { loadedChannels += it },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    failedPlaylistNames += "Xtream"
                    log.w { "Failed to load Xtream provider (${error::class.simpleName})" }
                },
            )
            stalkerResult?.await()?.fold(
                onSuccess = { loadedChannels += it },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    failedPlaylistNames += "Stalker Portal"
                    log.w { "Failed to load Stalker provider (${error::class.simpleName})" }
                },
            )

            // Profile/account changed while fetching: these channels (and
            // any cache write below) belong to the previous profile.
            if (generation != stateGeneration) return@launch
            val fetchedChannels = withContext(Dispatchers.Default) {
                loadedChannels.distinctBy { it.streamUrl }.take(LiveTvLimits.maxChannelsTotal)
            }
            if (generation != stateGeneration) return@launch
            val previousChannels = _uiState.value.channels
            val keepPrevious = fetchedChannels.isEmpty() &&
                failedPlaylistNames.isNotEmpty() &&
                previousChannels.isNotEmpty() &&
                channelsSignature == signature
            val channels = if (keepPrevious) previousChannels else fetchedChannels
            _uiState.value = _uiState.value.copy(
                playlistUrl = playlists.firstEnabledUrlSource(),
                playlists = playlists,
                channels = channels,
                isLoading = false,
                errorMessage = when {
                    channels.isEmpty() && failedPlaylistNames.isNotEmpty() -> "Playlist could not be loaded."
                    channels.isEmpty() -> "No channels found in these playlists."
                    failedPlaylistNames.isNotEmpty() -> "Some playlists could not be loaded: ${failedPlaylistNames.joinToString()}"
                    else -> null
                },
            )
            if (!keepPrevious) {
                val channelsChanged = previousChannels.isNotEmpty() &&
                    withContext(Dispatchers.Default) { previousChannels != fetchedChannels }
                if (channelsChanged) restoredEpg = null
                detectedEpgUrls = sanitizeAutoDetectedEpgUrls(playlistEpgUrls)
                channelsSignature = signature
                if (fetchedChannels.isNotEmpty()) {
                    val epgUrls = detectedEpgUrls
                    val savedAt = Clock.System.now().toEpochMilliseconds()
                    if (generation == stateGeneration) {
                        withContext(Dispatchers.Default) {
                            // Explicit profile path + generation re-check
                            // immediately before the blocking write.
                            if (generation == stateGeneration) {
                                LiveTvCacheStore.saveChannels(profileId, signature, savedAt, epgUrls, fetchedChannels)
                            }
                        }
                    }
                }
            }
            refreshEpg(force = false)
        }
    }

    fun addEpgSource(name: String?, url: String) {
        ensureLoaded()
        val normalized = url.trim()
        if (normalized.isBlank() || normalized.length > LiveTvLimits.maxSourceUrlChars) return
        val current = _uiState.value.epgSources
        if (current.size >= LiveTvLimits.maxEpgSources) return
        if (current.any { it.url.equals(normalized, ignoreCase = true) }) return
        val source = LiveTvEpgSource(
            id = stableEpgSourceId(normalized, current.size),
            name = name?.trim()?.takeIf(String::isNotBlank) ?: epgSourceNameFromUrl(normalized),
            url = normalized,
        )
        updateEpgSources(current + source)
    }

    fun removeEpgSource(sourceId: String) {
        ensureLoaded()
        updateEpgSources(_uiState.value.epgSources.filterNot { it.id == sourceId })
    }

    fun setEpgSourceEnabled(sourceId: String, isEnabled: Boolean) {
        ensureLoaded()
        val current = _uiState.value.epgSources
        if (current.none { it.id == sourceId }) return
        updateEpgSources(current.map { source -> if (source.id == sourceId) source.copy(isEnabled = isEnabled) else source })
    }

    fun setEpgAutoDetectEnabled(enabled: Boolean) {
        ensureLoaded()
        if (_uiState.value.isEpgAutoDetectEnabled == enabled) return
        LiveTvStorage.saveEpgAutoDetectEnabled(enabled)
        _uiState.value = _uiState.value.copy(isEpgAutoDetectEnabled = enabled)
        refreshEpg(force = false)
    }

    fun refreshEpg(force: Boolean = true) {
        ensureLoaded()
        val state = _uiState.value
        // User sources are built first, so capping keeps those and drops
        // excess auto-detected guides instead of retaining all of them.
        val requests = buildEpgRequests(state).take(LiveTvLimits.maxEpgGuides)
        epgJob?.cancel()
        epgGuideCache.keys.retainAll(requests.map { it.cacheKey }.toSet())
        if (force) {
            // Do not keep the old guides resident while their replacements
            // download/parse; that doubles peak EPG memory on a refresh
            // (in every mode, not just performance mode).
            epgGuideCache.clear()
        }
        val generation = stateGeneration
        val profileId = ProfileRepository.activeProfileId
        if (state.channels.isEmpty() || requests.isEmpty()) {
            _uiState.value = state.copy(
                epgPrograms = emptyMap(),
                isEpgLoading = false,
                epgErrorMessage = null,
            )
            return
        }

        if (!force && applyRestoredEpg()) return
        val epgSignature = liveTvEpgSignature(state, requests)

        _uiState.value = state.copy(isEpgLoading = true, epgErrorMessage = null)
        epgJob = scope.launch {
            val nowMillis = Clock.System.now().toEpochMilliseconds()
            val failedGuideNames = mutableListOf<String>()
            // Guide fetches/parses are the heaviest Live TV work: cap how
            // many run at once (1 in performance mode) so several
            // auto-detected guides cannot spike memory/CPU together.
            val guidePermits = Semaphore(LiveTvLimits.epgGuideConcurrency)
            val deferredGuides = requests.map { request ->
                val cached = epgGuideCache[request.cacheKey]
                    ?.takeIf { !force && nowMillis - it.loadedAtMillis < LIVE_TV_EPG_CACHE_TTL_MILLIS }
                if (cached != null) {
                    async { Result.success(cached.guide) }
                } else {
                    async {
                        guidePermits.withPermit {
                            runCatching { withContext(Dispatchers.Default) { request.load(nowMillis) } }
                        }
                    }
                }
            }
            // Await in request order (first guide wins per channel, as
            // before) and match each guide as it arrives, so unmatched
            // programs from earlier guides are released instead of every
            // parsed guide staying resident until all have loaded.
            val channels = _uiState.value.channels
            val programs = mutableMapOf<String, List<LiveTvEpgProgram>>()
            var retainedPrograms = 0
            for ((request, deferred) in requests.zip(deferredGuides)) {
                val guide = deferred.await().getOrElse { error ->
                    if (error is CancellationException) throw error
                    failedGuideNames += request.label
                    log.w { "Failed to load live TV guide ${request.label} (${error::class.simpleName})" }
                    continue
                }
                if (generation != stateGeneration) return@launch
                if (!LiveTvLimits.isPerformanceMode &&
                    epgGuideCache[request.cacheKey]?.guide !== guide
                ) {
                    // Cap total retained guide programmes, not just guide
                    // count: 12 guides x 150k programmes resident atop the
                    // matched copy is the memory blow-up, perf mode or not.
                    val guidePrograms = guide.programsByEpgKey.values.sumOf { it.size } +
                        guide.programsByChannelId.values.sumOf { it.size }
                    val cachedPrograms = epgGuideCache.values.sumOf { cached ->
                        cached.guide.programsByEpgKey.values.sumOf { it.size } +
                            cached.guide.programsByChannelId.values.sumOf { it.size }
                    }
                    if (cachedPrograms + guidePrograms <= LiveTvLimits.maxEpgProgramsTotal) {
                        epgGuideCache[request.cacheKey] = LiveTvCachedEpgGuide(guide, nowMillis)
                    }
                }
                if (retainedPrograms < LiveTvLimits.maxEpgProgramsTotal) {
                    val unmatched = channels.filter { it.id !in programs }
                    val matched = withContext(Dispatchers.Default) {
                        matchEpgToChannels(unmatched, listOf(guide))
                    }
                    for ((channelId, list) in matched) {
                        if (retainedPrograms >= LiveTvLimits.maxEpgProgramsTotal) break
                        val kept = list.take(LiveTvLimits.maxEpgProgramsTotal - retainedPrograms)
                        programs[channelId] = kept
                        retainedPrograms += kept.size
                    }
                }
            }
            if (generation != stateGeneration) return@launch
            if (LiveTvLimits.isPerformanceMode) {
                // Matched programs are retained for the UI and the disk
                // cache; keeping every full guide resident as well doubles
                // EPG memory for a TTL shortcut. Refetch instead.
                epgGuideCache.clear()
            }
            _uiState.value = _uiState.value.copy(
                epgPrograms = programs,
                isEpgLoading = false,
                epgErrorMessage = if (failedGuideNames.isNotEmpty()) {
                    "Some guides could not be loaded: ${failedGuideNames.joinToString()}"
                } else {
                    null
                },
            )
            if (programs.isNotEmpty()) {
                restoredEpg = LiveTvCachedEpg(epgSignature, nowMillis, programs)
                if (generation == stateGeneration) {
                    withContext(Dispatchers.Default) {
                        if (generation == stateGeneration) {
                            LiveTvCacheStore.saveEpg(profileId, epgSignature, nowMillis, programs)
                        }
                    }
                }
            }
        }
    }

    private fun applyRestoredEpg(): Boolean {
        val state = _uiState.value
        val restored = restoredEpg ?: return false
        if (state.channels.isEmpty()) return false
        val requests = buildEpgRequests(state).take(LiveTvLimits.maxEpgGuides)
        if (requests.isEmpty()) return false
        if (restored.signature != liveTvEpgSignature(state, requests)) return false
        if (Clock.System.now().toEpochMilliseconds() - restored.savedAtMillis >= LIVE_TV_EPG_CACHE_TTL_MILLIS) return false
        _uiState.value = state.copy(
            epgPrograms = restored.programs,
            isEpgLoading = false,
            epgErrorMessage = null,
        )
        return true
    }

    private fun buildEpgRequests(state: LiveTvUiState): List<LiveTvEpgRequest> {
        val urls = linkedMapOf<String, String>()
        state.epgSources.filter { it.isEnabled }.forEach { source -> urls.getOrPut(source.url) { source.name } }
        if (state.isEpgAutoDetectEnabled) {
            detectedEpgUrls.forEach { url -> urls.getOrPut(url) { epgSourceNameFromUrl(url) } }
            if (state.xtreamSettings.isConfigured && state.xtreamSettings.isEnabled) {
                urls.getOrPut(xtreamEpgUrl(state.xtreamSettings)) { "Xtream" }
            }
        }
        return buildList {
            urls.forEach { (url, label) ->
                // Hashed: Xtream EPG URLs embed the account password and
                // must not sit in a long-lived in-memory key.
                add(LiveTvEpgRequest(cacheKey = liveTvHashedKey("xmltv", url), label = label) { nowMillis -> fetchXmltvGuide(url, nowMillis) })
            }
            val stalkerSettings = state.stalkerSettings
            if (state.isEpgAutoDetectEnabled && stalkerSettings.isConfigured && stalkerSettings.isEnabled) {
                add(
                    LiveTvEpgRequest(
                        cacheKey = liveTvHashedKey(
                            "stalker",
                            "${stalkerSettings.portalUrl}:${stalkerSettings.macAddress}",
                        ),
                        label = "Stalker Portal",
                    ) { nowMillis ->
                        fetchStalkerEpgGuide(
                            settings = stalkerSettings,
                            windowStartMillis = nowMillis - LIVE_TV_EPG_PAST_WINDOW_MILLIS,
                            windowEndMillis = nowMillis + LIVE_TV_EPG_FUTURE_WINDOW_MILLIS,
                        )
                    },
                )
            }
        }
    }

    private fun updateEpgSources(sources: List<LiveTvEpgSource>) {
        LiveTvStorage.saveEpgSourcesBlob(encodeEpgSources(sources))
        _uiState.value = _uiState.value.copy(epgSources = sources)
        refreshEpg(force = false)
    }

    fun toggleFavoriteChannel(channelId: String) {
        ensureLoaded()
        val favorites = _uiState.value.favoriteChannelIds
            .let { current ->
                if (channelId in current) {
                    current - channelId
                } else {
                    current + channelId
                }
            }
        persistFavoriteChannelIds(favorites)
        _uiState.value = _uiState.value.copy(favoriteChannelIds = favorites)
    }

    fun markChannelWatched(channel: LiveTvChannel) {
        ensureLoaded()
        // Private viewing records nothing: no recents, no last-watched,
        // on the initial click or on an in-player zap alike.
        PlayerSettingsRepository.ensureLoaded()
        if (PlayerSettingsRepository.uiState.value.privateViewingEnabled) return
        LiveTvStorage.saveLastWatchedChannelId(channel.id)
        val recents = (listOf(channel.id) + _uiState.value.recentChannelIds.filterNot { it == channel.id })
            .take(LIVE_TV_MAX_RECENT_CHANNELS)
        LiveTvStorage.saveRecentChannelIdsBlob(recents.joinToString("\n"))
        _uiState.value = _uiState.value.copy(
            lastWatchedChannelId = channel.id,
            recentChannelIds = recents,
        )
    }

    fun setChannelGridEnabled(enabled: Boolean) {
        ensureLoaded()
        LiveTvStorage.saveChannelViewMode(if (enabled) "grid" else "list")
        _uiState.value = _uiState.value.copy(isChannelGridEnabled = enabled)
    }

    fun clearRecentChannels() {
        ensureLoaded()
        LiveTvStorage.saveRecentChannelIdsBlob("")
        _uiState.value = _uiState.value.copy(recentChannelIds = emptyList())
    }

    private fun loadRecentChannelIds(): List<String> =
        LiveTvStorage.loadRecentChannelIdsBlob()
            .orEmpty()
            .lineSequence()
            .map(String::trim)
            .filter(String::isNotBlank)
            .distinct()
            .take(LIVE_TV_MAX_RECENT_CHANNELS)
            .toList()

    private fun publishNavigationVisibility() {
        LiveTvStorage.publishNavigationVisibility(_uiState.value.showInNavigation)
    }

    private fun loadSavedPlaylists(): List<LiveTvPlaylist> {
        val saved = decodePlaylists(LiveTvStorage.loadPlaylistsBlob().orEmpty())
        if (saved.isNotEmpty()) return saved

        val legacyUrl = LiveTvStorage.loadPlaylistUrl()?.trim().orEmpty()
        return if (legacyUrl.isBlank()) emptyList() else listOf(createUrlPlaylist(legacyUrl))
    }

    private fun persistPlaylists(playlists: List<LiveTvPlaylist>) {
        LiveTvStorage.savePlaylistsBlob(encodePlaylists(playlists))
        LiveTvStorage.savePlaylistUrl(playlists.firstUrlSource())
    }

    private fun loadFavoriteChannelIds(): Set<String> =
        LiveTvStorage.loadFavoriteChannelIdsBlob()
            .orEmpty()
            .lineSequence()
            .map(String::trim)
            .filter(String::isNotBlank)
            .toSet()

    private fun persistFavoriteChannelIds(channelIds: Set<String>) {
        LiveTvStorage.saveFavoriteChannelIdsBlob(channelIds.sorted().joinToString("\n"))
    }
}

private const val LIVE_TV_MAX_RECENT_CHANNELS = 30

private const val LIVE_TV_EPG_CACHE_TTL_MILLIS = 24L * 60L * 60L * 1000L

private fun liveTvEpgSignature(state: LiveTvUiState, requests: List<LiveTvEpgRequest>): String =
    liveTvChannelSourceSignature(state) + "#" + requests.joinToString("|") { it.cacheKey }.let { "${it.length}:${it.hashCode()}" }

internal data class LiveTvCachedEpgGuide(
    val guide: LiveTvEpgGuide,
    val loadedAtMillis: Long,
)

internal class LiveTvEpgRequest(
    val cacheKey: String,
    val label: String,
    val load: suspend (Long) -> LiveTvEpgGuide,
)

internal fun parseM3uEpgUrls(payload: String): List<String> {
    val header = payload.lineSequence()
        .map(String::trim)
        .firstOrNull(String::isNotBlank)
        ?: return emptyList()
    if (!header.startsWith("#EXTM3U", ignoreCase = true)) return emptyList()
    return listOf("url-tvg", "x-tvg-url", "tvg-url")
        .mapNotNull { key -> readM3uAttribute(header, key) }
        .flatMap { value -> value.split(',') }
        .map(String::trim)
        .filter { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
        .distinct()
}

internal fun parseM3uPlaylist(
    payload: String,
    playlist: LiveTvPlaylist? = null,
): List<LiveTvChannel> {
    val channels = mutableListOf<LiveTvChannel>()
    var pendingInfo: M3uInfo? = null
    val pendingHeaders = LinkedHashMap<String, String>()
    var pendingStreamType: String? = null
    val pendingDrm = PendingKodiDrm()

    payload.lineSequence()
        .map(String::trim)
        .filter(String::isNotBlank)
        .forEach { line ->
            when {
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    val info = parseExtInf(line)
                    pendingInfo = info
                    info.headers.forEach { (key, value) -> pendingHeaders.putM3uHeader(key, value) }
                }
                line.startsWith("#EXTVLCOPT", ignoreCase = true) -> {
                    parseVlcOption(line.substringAfter(':', missingDelimiterValue = ""))
                        ?.let { (key, value) -> pendingHeaders.putM3uHeader(key, value) }
                }
                line.startsWith("#EXTHTTP", ignoreCase = true) -> {
                    parseExtHttp(line.substringAfter(':', missingDelimiterValue = ""))
                        .forEach { (key, value) -> pendingHeaders.putM3uHeader(key, value) }
                }
                line.startsWith("#KODIPROP", ignoreCase = true) -> {
                    parseKodiProp(line.substringAfter(':', missingDelimiterValue = ""), pendingHeaders, pendingDrm)
                        ?.let { pendingStreamType = it }
                }
                line.startsWith("#") -> Unit
                else -> {
                    val (streamUrl, urlHeaders) = splitM3uStreamUrl(line)
                    if (streamUrl.isBlank()) return@forEach
                    urlHeaders.forEach { (key, value) -> pendingHeaders.putM3uHeader(key, value) }
                    val info = pendingInfo
                    val name = info?.name?.takeIf(String::isNotBlank)
                        ?: streamUrl.substringAfterLast('/').substringBefore('?').ifBlank { "Channel" }
                    if (channels.size >= LiveTvLimits.maxChannelsPerSource) return@forEach
                    channels += LiveTvChannel(
                        id = stableChannelId(streamUrl, channels.size),
                        name = name,
                        streamUrl = streamUrl,
                        logoUrl = info?.logoUrl?.takeIf(String::isNotBlank),
                        group = info?.group?.takeIf(String::isNotBlank),
                        playlistId = playlist?.id,
                        playlistName = playlist?.name,
                        // The playlist's own headers win; otherwise the channel opens as VLC does.
                        headers = defaultLiveTvStreamHeaders(streamUrl) + pendingHeaders,
                        streamType = pendingStreamType,
                        epgId = info?.epgId?.takeIf(String::isNotBlank),
                        drm = pendingDrm.build(),
                    )
                    pendingInfo = null
                    pendingHeaders.clear()
                    pendingStreamType = null
                    pendingDrm.clear()
                }
            }
        }

    return channels.distinctBy { it.streamUrl }
}

private data class M3uInfo(
    val name: String,
    val logoUrl: String?,
    val group: String?,
    val epgId: String? = null,
    val headers: Map<String, String> = emptyMap(),
)

private fun parseExtInf(line: String): M3uInfo {
    val name = line.substring(extInfNameDelimiterIndex(line) + 1)
        .trim()
        .ifBlank {
            readM3uAttribute(line, "tvg-name").orEmpty()
        }
    val headers = buildMap {
        (readM3uAttribute(line, "http-user-agent") ?: readM3uAttribute(line, "user-agent"))
            ?.let { put("User-Agent", it) }
        (
            readM3uAttribute(line, "http-referrer")
                ?: readM3uAttribute(line, "http-referer")
                ?: readM3uAttribute(line, "referrer")
                ?: readM3uAttribute(line, "referer")
            )?.let { put("Referer", it) }
    }
    return M3uInfo(
        name = name,
        logoUrl = readM3uAttribute(line, "tvg-logo"),
        group = readM3uAttribute(line, "group-title"),
        epgId = readM3uAttribute(line, "tvg-id"),
        headers = headers,
    )
}

private fun extInfNameDelimiterIndex(line: String): Int {
    var inQuotes = false
    line.forEachIndexed { index, char ->
        when {
            char == '"' -> inQuotes = !inQuotes
            char == ',' && !inQuotes -> return index
        }
    }
    return line.lastIndex
}

private fun parseVlcOption(option: String): Pair<String, String>? {
    val key = option.substringBefore('=', missingDelimiterValue = "").trim().lowercase()
    val value = option.substringAfter('=', missingDelimiterValue = "").trim().trim('"')
    if (value.isBlank()) return null
    return when (key) {
        "http-user-agent" -> "User-Agent" to value
        "http-referrer", "http-referer" -> "Referer" to value
        "http-origin" -> "Origin" to value
        "http-cookie" -> "Cookie" to value
        else -> null
    }
}

private fun parseExtHttp(json: String): Map<String, String> = runCatching {
    val element = m3uJson.parseToJsonElement(json.trim()) as? JsonObject ?: return emptyMap()
    element.mapNotNull { (key, value) ->
        val content = (value as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
        content?.let { key.trim() to it }
    }.toMap()
}.getOrDefault(emptyMap())

private class PendingKodiDrm {
    var licenseType: String? = null
    var licenseKey: String? = null

    fun build(): PlaybackDrm? = parseKodiDrm(licenseType, licenseKey, ::parseM3uHeaderQuery)

    fun clear() {
        licenseType = null
        licenseKey = null
    }
}

private fun parseKodiProp(
    property: String,
    headers: MutableMap<String, String>,
    drm: PendingKodiDrm,
): String? {
    val key = property.substringBefore('=', missingDelimiterValue = "").trim().lowercase()
    val value = property.substringAfter('=', missingDelimiterValue = "").trim()
    if (value.isBlank()) return null
    return when (key) {
        "inputstream.adaptive.manifest_type" -> when (value.lowercase()) {
            "mpd", "dash" -> "dash"
            "hls", "m3u8" -> "hls"
            "ism", "isml", "smoothstreaming" -> "ss"
            else -> null
        }
        "mimetype" -> when {
            value.contains("mpegurl", ignoreCase = true) -> "hls"
            value.contains("dash", ignoreCase = true) -> "dash"
            else -> null
        }
        "inputstream.adaptive.stream_headers",
        "inputstream.adaptive.common_headers",
        "inputstream.adaptive.manifest_headers" -> {
            parseM3uHeaderQuery(value).forEach { (headerKey, headerValue) -> headers.putM3uHeader(headerKey, headerValue) }
            null
        }
        "inputstream.adaptive.license_type" -> {
            drm.licenseType = value
            null
        }
        "inputstream.adaptive.license_key" -> {
            drm.licenseKey = value
            null
        }
        "inputstream.adaptive.drm_legacy" -> {
            val parts = value.split('|', limit = 2)
            drm.licenseType = parts.first()
            drm.licenseKey = parts.getOrNull(1)
            null
        }
        else -> null
    }
}

private fun splitM3uStreamUrl(line: String): Pair<String, Map<String, String>> {
    val separator = line.indexOf('|')
    if (separator < 0) return line.trim() to emptyMap()
    return line.substring(0, separator).trim() to parseM3uHeaderQuery(line.substring(separator + 1))
}

private fun parseM3uHeaderQuery(query: String): Map<String, String> =
    query.split('&')
        .mapNotNull { parameter ->
            val key = parameter.substringBefore('=', missingDelimiterValue = "").trim().decodeM3uComponent()
            val value = parameter.substringAfter('=', missingDelimiterValue = "").trim().trim('"').decodeM3uComponent()
            if (key.isBlank() || value.isBlank()) null else key to value
        }
        .toMap()

private fun String.decodeM3uComponent(): String =
    if ('%' in this) runCatching { decodeURLQueryComponent() }.getOrDefault(this) else this

private fun MutableMap<String, String>.putM3uHeader(rawKey: String, value: String) {
    val trimmedValue = value.trim()
    if (trimmedValue.isBlank()) return
    val key = when (rawKey.trim().lowercase()) {
        "user-agent", "useragent", "http-user-agent" -> "User-Agent"
        "referer", "referrer", "http-referer", "http-referrer" -> "Referer"
        "origin", "http-origin" -> "Origin"
        "cookie", "http-cookie" -> "Cookie"
        else -> rawKey.trim()
    }
    if (key.isBlank() || key.any { it.isWhitespace() || it == ':' }) return
    keys.firstOrNull { it.equals(key, ignoreCase = true) }?.let(::remove)
    put(key, trimmedValue)
}

private val m3uJson = Json { ignoreUnknownKeys = true; isLenient = true }

private fun readM3uAttribute(line: String, key: String): String? {
    val marker = "$key=\""
    val start = line.indexOf(marker, ignoreCase = true)
    if (start < 0) return null
    val valueStart = start + marker.length
    val valueEnd = line.indexOf('"', startIndex = valueStart).takeIf { it >= 0 } ?: return null
    return line.substring(valueStart, valueEnd).trim()
}

private fun createUrlPlaylist(url: String, customName: String? = null): LiveTvPlaylist =
    LiveTvPlaylist(
        id = stablePlaylistId(url, 0),
        name = customName?.trim()?.takeIf(String::isNotBlank) ?: playlistNameFromUrl(url),
        type = LiveTvPlaylistType.Url,
        source = url,
    )

private fun playlistNameFromUrl(url: String): String {
    val trimmed = url.trim()
    val fileName = trimmed
        .substringBefore('?')
        .substringAfterLast('/')
        .substringBeforeLast('.', missingDelimiterValue = "")
        .trim()
    if (fileName.isNotBlank()) return fileName

    return trimmed
        .substringAfter("://", missingDelimiterValue = trimmed)
        .substringBefore('/')
        .trim()
        .ifBlank { "M3U playlist" }
}

private fun List<LiveTvPlaylist>.firstUrlSource(): String =
    firstOrNull { it.type == LiveTvPlaylistType.Url }?.source.orEmpty()

private fun List<LiveTvPlaylist>.firstEnabledUrlSource(): String =
    firstOrNull { it.isEnabled && it.type == LiveTvPlaylistType.Url }?.source.orEmpty()

private fun decodePlaylistEnabled(value: String?): Boolean =
    value?.equals("false", ignoreCase = true) != true

private const val playlistRecordSeparator = "\u001E"
private const val playlistFieldSeparator = "\u001F"

private fun encodePlaylists(playlists: List<LiveTvPlaylist>): String =
    playlists.joinToString(playlistRecordSeparator) { playlist ->
        listOf(
            playlist.id,
            playlist.name,
            playlist.type.name,
            playlist.source,
            playlist.isEnabled.toString(),
        ).joinToString(playlistFieldSeparator) { escapePlaylistField(it) }
    }

private fun decodePlaylists(blob: String): List<LiveTvPlaylist> =
    blob
        .split(playlistRecordSeparator)
        .mapNotNull { record ->
            if (record.isBlank()) return@mapNotNull null
            val fields = record.split(playlistFieldSeparator).map(::unescapePlaylistField)
            val type = fields.getOrNull(2)?.let { raw ->
                runCatching { LiveTvPlaylistType.valueOf(raw) }.getOrNull()
            } ?: return@mapNotNull null
            LiveTvPlaylist(
                id = fields.getOrNull(0)?.takeIf(String::isNotBlank) ?: return@mapNotNull null,
                name = fields.getOrNull(1)?.takeIf(String::isNotBlank) ?: "M3U playlist",
                type = type,
                source = fields.getOrNull(3)?.takeIf(String::isNotBlank) ?: return@mapNotNull null,
                isEnabled = decodePlaylistEnabled(fields.getOrNull(4)),
            )
        }

private fun escapePlaylistField(value: String): String =
    value
        .replace("%", "%25")
        .replace(playlistRecordSeparator, "%1E")
        .replace(playlistFieldSeparator, "%1F")

private fun unescapePlaylistField(value: String): String =
    value
        .replace("%1F", playlistFieldSeparator)
        .replace("%1E", playlistRecordSeparator)
        .replace("%25", "%")

private fun encodeEpgSources(sources: List<LiveTvEpgSource>): String =
    sources.joinToString(playlistRecordSeparator) { source ->
        listOf(
            source.id,
            source.name,
            source.url,
            source.isEnabled.toString(),
        ).joinToString(playlistFieldSeparator) { escapePlaylistField(it) }
    }

private fun decodeEpgSources(blob: String): List<LiveTvEpgSource> =
    blob
        .split(playlistRecordSeparator)
        .mapNotNull { record ->
            if (record.isBlank()) return@mapNotNull null
            val fields = record.split(playlistFieldSeparator).map(::unescapePlaylistField)
            val url = fields.getOrNull(2)?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            LiveTvEpgSource(
                id = fields.getOrNull(0)?.takeIf(String::isNotBlank) ?: return@mapNotNull null,
                name = fields.getOrNull(1)?.takeIf(String::isNotBlank) ?: epgSourceNameFromUrl(url),
                url = url,
                isEnabled = decodePlaylistEnabled(fields.getOrNull(3)),
            )
        }

private fun epgSourceNameFromUrl(url: String): String {
    val trimmed = url.trim()
    val fileName = trimmed
        .substringBefore('?')
        .substringAfterLast('/')
        .removeSuffix(".gz")
        .removeSuffix(".GZ")
        .substringBeforeLast('.', missingDelimiterValue = "")
        .trim()
    if (fileName.isNotBlank() && !fileName.equals("xmltv", ignoreCase = true)) return fileName

    return trimmed
        .substringAfter("://", missingDelimiterValue = trimmed)
        .substringBefore('/')
        .trim()
        .ifBlank { "EPG" }
}

private fun stableEpgSourceId(source: String, index: Int): String =
    "epg:${source.hashCode().toUInt().toString(16)}:$index"

private fun stableChannelId(streamUrl: String, index: Int): String =
    "live:${streamUrl.hashCode().toUInt().toString(16)}:$index"

private fun stablePlaylistId(source: String, index: Int): String =
    "playlist:${source.hashCode().toUInt().toString(16)}:$index"
