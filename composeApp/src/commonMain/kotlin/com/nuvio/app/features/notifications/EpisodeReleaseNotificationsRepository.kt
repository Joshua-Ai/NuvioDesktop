package com.nuvio.app.features.notifications

import co.touchlab.kermit.Logger
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.core.deeplink.buildMetaDeepLinkUrl
import com.nuvio.app.core.time.EpisodeReleaseDatePlatform
import com.nuvio.app.core.ui.AppPresenceState
import com.nuvio.app.core.ui.PresenceSnapshot
import com.nuvio.app.features.calendar.CalendarRepository
import com.nuvio.app.features.calendar.CalendarSeries
import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.library.LibraryUiState
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import kotlin.concurrent.Volatile

object EpisodeReleaseNotificationsRepository {
    private const val calendarWaitMs = 15_000L

    private val log = Logger.withTag("EpisodeReleaseNotifications")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val refreshMutex = Mutex()

    private val _uiState = MutableStateFlow(EpisodeReleaseNotificationsUiState())
    val uiState: StateFlow<EpisodeReleaseNotificationsUiState> = _uiState.asStateFlow()

    @Volatile
    private var hasLoaded = false
    @Volatile
    private var scheduledRequests: List<EpisodeReleaseNotificationRequest>? = null
    // Enhanced: library follows with their follow date, and the last built
    // requests per show for the cached-request fallback (see refresh).
    @Volatile
    private var trackedShowsByKey: Map<String, TrackedFollowedShow> = emptyMap()
    @Volatile
    private var cachedRequestsByShowKey: Map<String, List<EpisodeReleaseNotificationRequest>> = emptyMap()

    // Conflated so a burst of library/target changes queues one refresh,
    // not one per change (Enhanced).
    private val refreshRequests = Channel<Unit>(Channel.CONFLATED)

    init {
        // Unsupported platforms (e.g. desktop without a tray) never start
        // the calendar/library collectors: refreshOnTargetChanges() would
        // keep the calendar engine's shared target flows subscribed for the
        // whole session, recomputing on every watch-progress upsert and
        // bursting network + disk refreshes at playback start, for alerts
        // that can never fire.
        if (EpisodeReleaseNotificationPlatform.isSupported) {
            scope.launch {
                for (ignored in refreshRequests) {
                    runCatching { refreshScheduledNotifications() }
                        .onFailure { error ->
                            log.e(error) { "Failed to refresh episode release notifications" }
                        }
                }
            }
            scope.launch {
                LibraryRepository.uiState.collectLatest { state ->
                    if (!hasLoaded) return@collectLatest
                    val changed = reconcileTrackedShows(state)
                    if (changed) {
                        persist()
                        // Refresh itself defers until playback ends
                        // (awaitPlaybackEnded), so a library change made
                        // mid-playback costs only this map reconcile.
                        if (_uiState.value.isEnabled) {
                            requestRefresh()
                        }
                    }
                }
            }
            scope.launch {
                combine(
                    _uiState.map { it.isEnabled }.distinctUntilChanged(),
                    PlaybackWorkGate.playbackActive,
                    AppPresenceState.current,
                ) { enabled, playerSessionActive, presence ->
                    // Defer the calendar refresh chain while playback is
                    // active. Unsubscribing lets the calendar target flows
                    // stop recomputing; on playback exit the collector
                    // restarts and refreshOnTargetChanges() re-emits the
                    // current targets, so deferred work catches up instead
                    // of being dropped. Player-session state (paused
                    // included) avoids flapping on pause/resume.
                    enabled && !playerSessionActive &&
                        (presence as? PresenceSnapshot.Player)?.isPlaying != true
                }.distinctUntilChanged().collectLatest { shouldRun ->
                    if (!shouldRun) return@collectLatest
                    coroutineScope {
                        launch { CalendarRepository.refreshOnTargetChanges() }
                        CalendarRepository.completedRefreshes.collect { refreshScheduledNotifications() }
                    }
                }
            }
        }
    }

    private fun requestRefresh() {
        if (EpisodeReleaseNotificationPlatform.isSupported) {
            refreshRequests.trySend(Unit)
        }
    }

    fun ensureLoaded() {
        if (hasLoaded) return
        loadFromDisk()
        scope.launch {
            syncAuthorizationState(refreshIfEnabled = true)
        }
    }

    fun onProfileChanged() {
        loadFromDisk()
        scope.launch {
            syncAuthorizationState(refreshIfEnabled = true)
        }
    }

    /**
     * Profile deletion: erase the payload so a recreated index does not
     * inherit alerts-enabled/followed shows. If the deleted profile is
     * the active one, also disarm its device-global armed set.
     */
    fun removeProfileData(profileId: Int) {
        EpisodeReleaseNotificationsStorage.removePayload(profileId)
        if (ProfileRepository.activeProfileId == profileId) {
            hasLoaded = false
            trackedShowsByKey = emptyMap()
            cachedRequestsByShowKey = emptyMap()
            _uiState.value = EpisodeReleaseNotificationsUiState()
            scope.launch { clearScheduledNotifications() }
        }
    }

    fun clearLocalState() {
        hasLoaded = false
        trackedShowsByKey = emptyMap()
        cachedRequestsByShowKey = emptyMap()
        _uiState.value = EpisodeReleaseNotificationsUiState()
        scope.launch {
            clearScheduledNotifications()
        }
    }

    internal fun applyFromSyncEnabled(enabled: Boolean) {
        ensureLoaded()
        if (_uiState.value.isEnabled == enabled) return

        _uiState.value = _uiState.value.copy(
            isEnabled = enabled,
            isLoading = false,
            isSendingTest = false,
            statusMessage = null,
            errorMessage = null,
        )
        persist()

        // Keep the synced flag (so a later sync push does not clobber the
        // mobile setting), but do no calendar/notification work where the
        // platform can never deliver.
        requestRefresh()
    }

    fun setEnabled(enabled: Boolean) {
        ensureLoaded()
        scope.launch {
            if (!enabled) {
                clearScheduledNotifications()
                _uiState.value = _uiState.value.copy(
                    isEnabled = false,
                    isLoading = false,
                    scheduledCount = 0,
                    statusMessage = null,
                    errorMessage = null,
                )
                persist()
                return@launch
            }

            if (!EpisodeReleaseNotificationPlatform.isSupported) {
                // Never persist a forced "disabled" here: that would sync
                // back and turn off alerts on platforms that support them.
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    permissionGranted = false,
                    errorMessage = getString(Res.string.settings_notifications_permission_disabled),
                )
                return@launch
            }

            _uiState.value = _uiState.value.copy(
                isLoading = true,
                statusMessage = null,
                errorMessage = null,
            )

            val granted = runCatching { EpisodeReleaseNotificationPlatform.requestAuthorization() }
                .onFailure { error ->
                    log.e(error) { "Failed to request episode release notification permission" }
                }
                .getOrDefault(false)

            if (!granted) {
                _uiState.value = _uiState.value.copy(
                    isEnabled = false,
                    isLoading = false,
                    permissionGranted = false,
                    scheduledCount = 0,
                    statusMessage = null,
                    errorMessage = getString(Res.string.settings_notifications_permission_disabled),
                )
                persist()
                return@launch
            }

            _uiState.value = _uiState.value.copy(
                isEnabled = true,
                isLoading = false,
                permissionGranted = true,
                statusMessage = null,
                errorMessage = null,
            )
            persist()
            refreshScheduledNotifications()
        }
    }

    /** Enhanced: immediate test alert for the first saved show. */
    fun sendTestNotification() {
        ensureLoaded()
        scope.launch {
            if (!EpisodeReleaseNotificationPlatform.isSupported) {
                _uiState.value = _uiState.value.copy(
                    isSendingTest = false,
                    permissionGranted = false,
                    statusMessage = null,
                    errorMessage = getString(Res.string.settings_notifications_permission_disabled),
                )
                return@launch
            }
            val target = currentTestTarget()
            if (target == null) {
                _uiState.value = _uiState.value.copy(
                    isSendingTest = false,
                    statusMessage = null,
                    errorMessage = getString(Res.string.settings_notifications_test_requires_saved_show),
                )
                return@launch
            }

            _uiState.value = _uiState.value.copy(
                isSendingTest = true,
                statusMessage = null,
                errorMessage = null,
            )

            val granted = runCatching { EpisodeReleaseNotificationPlatform.requestAuthorization() }
                .onFailure { error ->
                    log.e(error) { "Failed to request permission for test notification" }
                }
                .getOrDefault(false)

            if (!granted) {
                _uiState.value = _uiState.value.copy(
                    isSendingTest = false,
                    permissionGranted = false,
                    statusMessage = null,
                    errorMessage = getString(Res.string.settings_notifications_permission_disabled),
                )
                return@launch
            }

            val request = EpisodeReleaseNotificationRequest(
                requestId = "episode-release-test-${ProfileRepository.activeProfileId}-${EpisodeReleaseDatePlatform.nowEpochMs()}",
                notificationTitle = target.name,
                notificationBody = getString(Res.string.notifications_test_preview_body),
                releaseDateIso = CurrentDateProvider.todayIsoDate(),
                deepLinkUrl = buildMetaDeepLinkUrl(type = target.type, id = target.id),
                backdropUrl = target.banner ?: target.poster,
            )

            runCatching {
                EpisodeReleaseNotificationPlatform.showTestNotification(request)
            }.onFailure { error ->
                log.e(error) { "Failed to send test notification" }
            }.onSuccess {
                _uiState.value = _uiState.value.copy(
                    isSendingTest = false,
                    permissionGranted = true,
                    statusMessage = getString(Res.string.notifications_test_sent_for, target.name),
                    errorMessage = null,
                )
            }.onFailure {
                _uiState.value = _uiState.value.copy(
                    isSendingTest = false,
                    permissionGranted = true,
                    statusMessage = null,
                    errorMessage = getString(Res.string.notifications_test_send_failed),
                )
            }
        }
    }

    fun refreshAsync() {
        ensureLoaded()
        requestRefresh()
    }

    private fun loadFromDisk() {
        hasLoaded = true
        scheduledRequests = null

        val payload = EpisodeReleaseNotificationsStorage.loadPayload().orEmpty().trim()
        val stored = payload.takeIf { it.isNotEmpty() }
            ?.let { rawPayload ->
                runCatching {
                    json.decodeFromString<StoredEpisodeReleaseNotificationsPayload>(rawPayload)
                }.onFailure { error ->
                    log.w { "Failed to decode episode release notifications payload: ${error.message}" }
                }.getOrNull()
            }

        trackedShowsByKey = buildMap {
            stored?.followedShows.orEmpty().forEach { trackedShow ->
                put(buildTrackedShowKey(trackedShow.contentType, trackedShow.contentId), trackedShow)
            }
        }
        cachedRequestsByShowKey = stored?.cachedRequests.orEmpty()

        _uiState.value = EpisodeReleaseNotificationsUiState(
            isEnabled = stored?.enabled ?: false,
            permissionGranted = false,
            scheduledCount = 0,
            testTargetTitle = null,
            errorMessage = null,
        )
        updateTestTargetState()
    }

    private fun persist() {
        EpisodeReleaseNotificationsStorage.savePayload(
            json.encodeToString(
                StoredEpisodeReleaseNotificationsPayload(
                    enabled = _uiState.value.isEnabled,
                    followedShows = trackedShowsByKey.values
                        .sortedWith(compareBy(TrackedFollowedShow::contentType, TrackedFollowedShow::contentId)),
                    cachedRequests = cachedRequestsByShowKey,
                ),
            ),
        )
    }

    private fun reconcileTrackedShows(state: LibraryUiState): Boolean {
        if (!state.isLoaded) return false

        val nextTrackedShows = linkedMapOf<String, TrackedFollowedShow>()
        state.items
            .filter { item -> isSeriesLibraryType(item.type) }
            .forEach { item ->
                val key = buildTrackedShowKey(item.type, item.id)
                nextTrackedShows[key] = trackedShowsByKey[key]
                    ?: TrackedFollowedShow(
                        contentId = item.id,
                        contentType = item.type,
                        followedOnIsoDate = inferFollowedOnIsoDate(item),
                    )
            }

        val changed = nextTrackedShows != trackedShowsByKey
        if (changed) {
            trackedShowsByKey = nextTrackedShows.toMap()
        }
        updateTestTargetState()
        return changed
    }

    private fun inferFollowedOnIsoDate(item: LibraryItem): String {
        if (item.savedAtEpochMs >= MinReasonableSavedAtEpochMs) {
            return EpisodeReleaseNotificationsClock.isoDateFromEpochMs(item.savedAtEpochMs)
        }
        return CurrentDateProvider.todayIsoDate()
    }

    private fun updateTestTargetState() {
        // LibraryRepository.ensureLoaded() can do disk/provider work; only
        // resolve the test target where notifications can actually fire.
        if (!EpisodeReleaseNotificationPlatform.isSupported) return
        _uiState.value = _uiState.value.copy(
            testTargetTitle = currentTestTarget()?.name,
        )
    }

    private fun currentTestTarget(): LibraryItem? {
        if (!LibraryRepository.uiState.value.isLoaded) {
            LibraryRepository.ensureLoaded()
        }
        val libraryItems = LibraryRepository.uiState.value.items
        return libraryItems.firstOrNull { item -> isSeriesLibraryType(item.type) }
            ?: libraryItems.firstOrNull()
    }

    private suspend fun syncAuthorizationState(refreshIfEnabled: Boolean) {
        val granted = runCatching { EpisodeReleaseNotificationPlatform.notificationsAuthorized() }
            .onFailure { error ->
                log.w { "Failed to read episode release notification permission: ${error.message}" }
            }
            .getOrDefault(false)

        _uiState.value = _uiState.value.copy(
            permissionGranted = granted,
            testTargetTitle = if (EpisodeReleaseNotificationPlatform.isSupported) {
                currentTestTarget()?.name
            } else {
                null
            },
            errorMessage = when {
                _uiState.value.isEnabled && !granted -> runBlocking { getString(Res.string.settings_notifications_permission_disabled) }
                else -> _uiState.value.errorMessage
            },
        )

        if (refreshIfEnabled && EpisodeReleaseNotificationPlatform.isSupported) {
            if (_uiState.value.isEnabled && granted) {
                refreshScheduledNotifications()
            } else {
                // The armed set is device-global and persisted: switching
                // to a profile with alerts disabled (or permission lost)
                // must disarm the previous profile's alerts, which
                // otherwise keep firing under the new profile. The
                // clear-on-disabled path inside refresh is unreachable
                // from here, so clear explicitly.
                clearScheduledNotifications()
                _uiState.value = _uiState.value.copy(scheduledCount = 0)
            }
        }
    }

    private suspend fun refreshScheduledNotifications() {
        if (!EpisodeReleaseNotificationPlatform.isSupported) return
        refreshMutex.withLock {
            val permissionGranted = runCatching { EpisodeReleaseNotificationPlatform.notificationsAuthorized() }
                .onFailure { error ->
                    log.w { "Failed to refresh episode release notification permission: ${error.message}" }
                }
                .getOrDefault(false)

            if (!_uiState.value.isEnabled || !permissionGranted) {
                clearScheduledNotifications()
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    permissionGranted = permissionGranted,
                    scheduledCount = 0,
                    testTargetTitle = currentTestTarget()?.name,
                    errorMessage = if (_uiState.value.isEnabled && !permissionGranted) {
                        runBlocking { getString(Res.string.settings_notifications_permission_disabled) }
                    } else {
                        null
                    },
                )
                return
            }

            // Calendar access (source loads + series/target computation) is
            // deferred until playback ends; direct callers (refreshAsync,
            // sync, enable) can land mid-playback even though the init
            // collector above is already playback-gated. Authorization and
            // the disabled clear above stay immediate.
            awaitPlaybackEnded()
            if (!_uiState.value.isEnabled) return

            _uiState.value = _uiState.value.copy(
                isLoading = true,
                permissionGranted = true,
                errorMessage = null,
            )

            LibraryRepository.ensureLoaded()
            if (reconcileTrackedShows(LibraryRepository.uiState.value)) {
                persist()
            }

            CalendarRepository.ensureSourcesLoaded()
            // A timeout/empty calendar (transient metadata failure, sources
            // not ready) must not wipe the schedule: buildRequestsByShow
            // falls back to the persisted per-show cached requests for
            // tracked shows the calendar could not supply (Enhanced).
            val series = withTimeoutOrNull(calendarWaitMs) { CalendarRepository.series.first() }
            val requestsByShowKey = buildRequestsByShow(series)
            cachedRequestsByShowKey = requestsByShowKey
            persist()

            val requests = requestsByShowKey.values
                .flatten()
                .distinctBy(EpisodeReleaseNotificationRequest::requestId)
                .sortedBy(EpisodeReleaseNotificationRequest::releaseDateIso)
            if (requests != scheduledRequests) {
                scheduledRequests = runCatching { EpisodeReleaseNotificationPlatform.scheduleEpisodeReleaseNotifications(requests) }
                    .onFailure { error ->
                        log.e(error) { "Failed to schedule episode release notifications" }
                    }
                    .map { requests }
                    .getOrNull()
            }

            _uiState.value = _uiState.value.copy(
                isLoading = false,
                permissionGranted = true,
                scheduledCount = if (scheduledRequests == requests) requests.size else 0,
                testTargetTitle = currentTestTarget()?.name,
                errorMessage = null,
            )
        }
    }

    private suspend fun awaitPlaybackEnded() {
        if (!PlaybackWorkGate.isPlaybackActive) return
        combine(
            PlaybackWorkGate.playbackActive,
            AppPresenceState.current,
        ) { playerSessionActive, presence ->
            playerSessionActive ||
                (presence as? PresenceSnapshot.Player)?.isPlaying == true
        }.first { playbackActive -> !playbackActive }
    }

    private suspend fun clearScheduledNotifications() {
        scheduledRequests = null
        runCatching { EpisodeReleaseNotificationPlatform.clearScheduledEpisodeReleaseNotifications() }
            .onFailure { error ->
                log.w { "Failed to clear scheduled episode release notifications: ${error.message}" }
            }
    }

    private fun buildRequestsByShow(
        series: List<CalendarSeries>?,
    ): Map<String, List<EpisodeReleaseNotificationRequest>> {
        val profileId = ProfileRepository.activeProfileId
        val todayIsoDate = CurrentDateProvider.todayIsoDate()
        val requestsByShowKey = linkedMapOf<String, List<EpisodeReleaseNotificationRequest>>()
        val presentShowKeys = mutableSetOf<String>()

        series.orEmpty().forEach { show ->
            val showKey = buildTrackedShowKey(show.contentType, show.contentId)
            presentShowKeys += showKey
            val followedOnIsoDate = trackedShowsByKey[showKey]?.followedOnIsoDate
            val built = show.episodes.mapNotNull { episode ->
                val releaseDate = releaseDateIso(episode.released)
                    ?.takeIf {
                        isEpisodeReleaseAlertEligible(
                            releaseDateIso = it,
                            todayIsoDate = todayIsoDate,
                            followedOnIsoDate = followedOnIsoDate,
                        )
                    }
                    ?: return@mapNotNull null

                EpisodeReleaseNotificationRequest(
                    requestId = buildEpisodeReleaseNotificationId(
                        profileId = profileId,
                        contentType = show.contentType,
                        contentId = show.contentId,
                        episodeId = episode.videoId,
                        releaseDateIso = releaseDate,
                    ),
                    notificationTitle = show.name.ifBlank { show.contentId },
                    notificationBody = buildEpisodeReleaseNotificationBody(
                        seasonNumber = episode.season,
                        episodeNumber = episode.episode,
                        episodeTitle = episode.title,
                    ),
                    releaseDateIso = releaseDate,
                    deepLinkUrl = buildMetaDeepLinkUrl(
                        type = show.contentType,
                        id = show.contentId,
                    ),
                    backdropUrl = show.background ?: episode.thumbnail ?: show.poster,
                )
            }
            // Sibling ids for one show can yield duplicate calendar entries.
            requestsByShowKey[showKey] = (requestsByShowKey[showKey].orEmpty() + built)
                .distinctBy(EpisodeReleaseNotificationRequest::requestId)
        }

        // Cached-request fallback (Enhanced): a tracked show missing from
        // this calendar snapshot (fetch failure / not yet refreshed) keeps
        // its last built requests instead of losing its alerts. Shows no
        // longer tracked are not resurrected from cache.
        trackedShowsByKey.forEach { (showKey, trackedShow) ->
            if (showKey in presentShowKeys) return@forEach
            val cached = cachedRequestsByShowKey[showKey].orEmpty().filter { request ->
                isEpisodeReleaseAlertEligible(
                    releaseDateIso = request.releaseDateIso,
                    todayIsoDate = todayIsoDate,
                    followedOnIsoDate = trackedShow.followedOnIsoDate,
                )
            }
            if (cached.isNotEmpty()) {
                requestsByShowKey[showKey] = cached
            }
        }

        return requestsByShowKey.filterValues { it.isNotEmpty() }
    }
}
