package com.nuvio.app.features.calendar

import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.concurrent.PlaybackConcurrencyLimiter
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.core.time.EpisodeReleaseDatePlatform
import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.ContinueWatchingEnrichmentCache
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesRepository
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

internal const val CALENDAR_FETCH_CONCURRENCY = 3
internal const val CALENDAR_FETCH_BATCH_SIZE = 6
private const val TARGETS_SHARE_TIMEOUT_MS = 5_000L
private const val SOURCE_WAIT_MS = 15_000L
private const val REFRESH_DEBOUNCE_MS = 500L
private const val TODAY_RECHECK_MS = 60_000L

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
object CalendarRepository {
    private data class Loaded(val profileId: Int, val snapshot: CalendarSnapshot)
    private data class SyncScope(val profileId: Int, val account: Boolean)
    private data class PendingRefresh(val all: Boolean = false, val ids: Set<String> = emptySet())

    private val log = Logger.withTag("Calendar")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val loadMutex = Mutex()
    private val loaded = MutableStateFlow<Loaded?>(null)
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val pendingRefresh = MutableStateFlow(PendingRefresh())
    private val viewModeUpdates = MutableSharedFlow<CalendarViewMode>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val viewModeChanges: Flow<CalendarViewMode> = viewModeUpdates.asSharedFlow()
    // Fetch fan-out tightens during playback (2, or 1 in performance mode)
    // instead of the fixed 3 competing with video on low-end hardware; the
    // limiter re-reads the cap while work queues, so a refresh started
    // before pressing play tightens when playback begins.
    private val fetchPermits = PlaybackConcurrencyLimiter {
        PlaybackWorkGate.cappedConcurrency(
            normal = CALENDAR_FETCH_CONCURRENCY,
            duringPlayback = 2,
            duringPlaybackPerformance = 1,
        )
    }
    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()
    private val _completedRefreshes = MutableStateFlow(0)
    val completedRefreshes: StateFlow<Int> = _completedRefreshes.asStateFlow()

    private val syncScope: Flow<SyncScope> = combine(
        AuthRepository.state,
        ProfileRepository.state.map { it.activeProfile?.profileIndex ?: ProfileRepository.activeProfileId },
    ) { auth, profileId ->
        when (auth) {
            AuthState.Loading -> null
            AuthState.Unauthenticated -> SyncScope(profileId, account = false)
            is AuthState.Authenticated -> SyncScope(profileId, account = !auth.isAnonymous)
        }
    }.filterNotNull().distinctUntilChanged()

    val premiereTargets: Flow<List<CalendarTarget>> = combine(
        LibraryRepository.uiState.map { it.items }.distinctUntilChanged(),
        WatchProgressRepository.uiState
            .map { state ->
                state.entries.mapTo(HashSet()) { it.parentMetaId } to
                    state.entries.mapNotNullTo(HashSet()) { videoSeriesId(it.videoId) }
            }
            .distinctUntilChanged(),
        WatchedRepository.uiState
            .map { state -> state.items.asSequence().filter { it.season != null }.mapTo(HashSet()) { it.id } }
            .distinctUntilChanged(),
    ) { library, (progressContentIds, progressSeriesIds), watchedContentIds ->
        calendarPremiereCandidates(
            library = library,
            progressContentIds = progressContentIds,
            progressSeriesIds = progressSeriesIds,
            watchedContentIds = watchedContentIds,
            siblings = WatchProgressRepository.showIdSiblings(),
            isDropped = WatchProgressRepository::isDroppedShow,
            currentYear = CurrentDateProvider.todayIsoDate().take(4).toIntOrNull() ?: 0,
        )
    }.distinctUntilChanged()
        .shareIn(scope, SharingStarted.WhileSubscribed(TARGETS_SHARE_TIMEOUT_MS), replay = 1)

    private val snapshots: Flow<CalendarSnapshot> = syncScope.flatMapLatest { current ->
        flow {
            ensureLoaded(current.profileId)
            emitAll(loaded.mapNotNull { state -> state?.takeIf { it.profileId == current.profileId }?.snapshot })
        }
    }

    private val upcomingIds: Flow<Set<String>> = combine(
        snapshots.map { snapshot ->
            val nowMs = EpisodeReleaseDatePlatform.nowEpochMs()
            snapshot.series.asSequence()
                .filter { series ->
                    series.episodes.any { episode -> (parseEpisodeReleaseEpochMs(episode.released) ?: 0L) > nowMs }
                }
                .mapTo(HashSet()) { it.contentId }
        },
        combine(
            syncScope,
            WatchProgressRepository.activeSourceState,
            ContinueWatchingEnrichmentCache.generation,
            ContinueWatchingEnrichmentCache.savedVersion,
        ) { current, source, _, _ ->
            ContinueWatchingEnrichmentCache.getNextUpSnapshot(current.profileId, source).asSequence()
                .filterNot { it.hasAired }
                .mapTo(HashSet()) { it.contentId }
        },
    ) { stored, continueWatching -> stored + continueWatching }
        .distinctUntilChanged()

    val targets: Flow<List<CalendarTarget>> = combine(
        LibraryRepository.uiState.map { it.items }.distinctUntilChanged(),
        WatchProgressRepository.uiState.map { it.entries }.distinctUntilChanged(),
        WatchedRepository.uiState.map { it.items }.distinctUntilChanged(),
        premiereTargets,
        upcomingIds,
    ) { library, progress, watched, premieres, upcoming ->
        val siblings = WatchProgressRepository.showIdSiblings()
        val followed = calendarTargets(
            library,
            progress,
            EpisodeReleaseDatePlatform.nowEpochMs(),
            WatchProgressRepository::isDroppedShow,
            watched,
            siblings,
            upcoming,
        )
        val followedIds = followed.flatMapTo(HashSet()) { siblings.validSiblingIds(it.contentId) }
        followed + premieres.filter { premiere ->
            siblings.validSiblingIds(premiere.contentId).none { it in followedIds }
        }
    }.distinctUntilChanged()
        .shareIn(scope, SharingStarted.WhileSubscribed(TARGETS_SHARE_TIMEOUT_MS), replay = 1)

    val series: Flow<List<CalendarSeries>> = combine(snapshots, targets) { snapshot, targets ->
        val byId = snapshot.series.associateBy { it.contentId }
        targets.mapNotNull { byId[it.contentId] }
    }.distinctUntilChanged()

    val premieres: Flow<List<CalendarSeries>> = combine(snapshots, premiereTargets) { snapshot, candidates ->
        val byId = snapshot.series.associateBy { it.contentId }
        candidates.mapNotNull { byId[it.contentId] }
    }.distinctUntilChanged()

    val premiereRefreshIds: Flow<Set<String>> = combine(snapshots, premiereTargets) { snapshot, candidates ->
        val byId = snapshot.series.associateBy { it.contentId }
        val nowMs = EpisodeReleaseDatePlatform.nowEpochMs()
        candidates.asSequence()
            .filter { target ->
                needsPremiereCheck(byId[target.contentId], nowMs) &&
                    isCalendarDue(byId[target.contentId], snapshot.retries[target.contentId]?.retryAt, nowMs)
            }
            .mapTo(HashSet()) { it.contentId }
    }.distinctUntilChanged()

    private val artwork: Flow<CalendarArtwork> = ContinueWatchingPreferencesRepository.uiState
        .map { CalendarArtwork(blurUnwatchedEpisodes = it.blurNextUp, useEpisodeThumbnails = it.useEpisodeThumbnails) }
        .distinctUntilChanged()

    private val watched: Flow<CalendarWatched> = combine(
        WatchedRepository.uiState.map { it.watchedKeys }.distinctUntilChanged(),
        WatchProgressRepository.uiState.map { it.entries }.distinctUntilChanged(),
    ) { watchedKeys, entries -> CalendarWatched(watchedKeys, completedCalendarEpisodes(entries)) }

    /**
     * Local "today", re-checked while subscribed so an app left open
     * overnight rolls over at midnight instead of grouping/badging by
     * yesterday. There is no platform local-midnight epoch helper, and a
     * once-a-minute check (only while a subscriber keeps uiState warm) is
     * cheaper and DST-proof compared to computing the offset.
     */
    private val today: Flow<Long> = flow {
        while (true) {
            emit(calendarToday())
            delay(TODAY_RECHECK_MS)
        }
    }.distinctUntilChanged()

    // Date parsing/bucketing depends only on the series and the day. Keeping
    // isRefreshing/artwork/watched out of this combine means a refresh toggle
    // or a watched write elsewhere no longer re-parses every episode date
    // and invalidates the whole calendar graph.
    private val baseUiState: Flow<CalendarUiState> = combine(series, today) { series, today ->
        buildCalendarUiState(series, today, isRefreshing = false, hasRefreshed = false)
    }.distinctUntilChanged()

    // Watched keys are only needed to blur unwatched thumbnails; with blur
    // off this stays empty and watched changes never rebuild the calendar.
    private val blurWatchedKeys: Flow<Set<String>> = combine(artwork, watched, baseUiState) { artwork, watched, base ->
        if (!artwork.blurUnwatchedEpisodes) {
            emptySet()
        } else {
            base.daysByDate.values.asSequence()
                .flatMap { it.entries }
                .filter(watched::contains)
                .mapTo(HashSet()) { it.key }
        }
    }.distinctUntilChanged()

    val uiState: StateFlow<CalendarUiState> = combine(
        baseUiState,
        isRefreshing,
        completedRefreshes,
        artwork,
        blurWatchedKeys,
    ) { base, refreshing, completed, artwork, watchedKeys ->
        base.copy(
            isRefreshing = refreshing,
            hasRefreshed = completed > 0,
            blurUnwatchedEpisodes = artwork.blurUnwatchedEpisodes,
            useEpisodeThumbnails = artwork.useEpisodeThumbnails,
            watchedKeys = watchedKeys,
        )
    }.distinctUntilChanged()
        .stateIn(
            scope,
            SharingStarted.WhileSubscribed(TARGETS_SHARE_TIMEOUT_MS),
            buildCalendarUiState(emptyList(), calendarToday(), isRefreshing = false, hasRefreshed = false),
        )

    init {
        scope.launch {
            for (request in requests) {
                val pending = pendingRefresh.getAndUpdate { PendingRefresh() }
                val only = if (pending.all) null else pending.ids
                if (only != null && only.isEmpty()) continue
                try {
                    runRefresh(only)
                } catch (error: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    log.w { "Calendar refresh cancelled: ${error.message}" }
                } catch (error: Exception) {
                    log.w { "Calendar refresh failed: ${error.message}" }
                } finally {
                    _isRefreshing.value = false
                    _completedRefreshes.value += 1
                }
            }
        }
    }

    fun ensureSourcesLoaded() {
        LibraryRepository.ensureLoaded()
        WatchProgressRepository.ensureLoaded()
        WatchedRepository.ensureLoaded()
        ContinueWatchingPreferencesRepository.ensureLoaded()
    }

    fun viewMode(): CalendarViewMode =
        CalendarViewMode.entries.firstOrNull { it.name == CalendarStorage.loadViewMode() } ?: CalendarViewMode.MONTH

    fun setViewMode(mode: CalendarViewMode) {
        CalendarStorage.saveViewMode(mode.name)
        viewModeUpdates.tryEmit(mode)
    }

    fun toggleViewMode(): CalendarViewMode {
        val mode = if (viewMode() == CalendarViewMode.MONTH) CalendarViewMode.AGENDA else CalendarViewMode.MONTH
        setViewMode(mode)
        return mode
    }

    fun refresh() {
        pendingRefresh.update { it.copy(all = true) }
        requests.trySend(Unit)
    }

    fun refresh(only: Set<String>) {
        if (only.isEmpty()) return
        pendingRefresh.update { it.copy(ids = it.ids + only) }
        requests.trySend(Unit)
    }

    suspend fun refreshOnTargetChanges() {
        targets
            .map { list -> list.mapTo(HashSet()) { it.contentId } }
            .distinctUntilChanged()
            .debounce(REFRESH_DEBOUNCE_MS)
            .collect { refresh() }
    }

    fun clearLocalState() {
        loaded.value = null
    }

    /** Profile deletion: a recreated index must not inherit the snapshot. */
    fun removeProfileData(profileId: Int) {
        CalendarStorage.removePayload(profileId)
        if (loaded.value?.profileId == profileId) loaded.value = null
    }

    suspend fun expireAll() {
        val current = withTimeoutOrNull(SOURCE_WAIT_MS) { syncScope.first() } ?: return
        val snapshot = ensureLoaded(current.profileId)
        save(
            current.profileId,
            snapshot.copy(series = snapshot.series.map { it.copy(nextRefreshAt = 0L) }, retries = emptyMap()),
        )
    }

    private suspend fun runRefresh(only: Set<String>?) {
        // Stagger the whole refresh (remote pull, schedule fetches, snapshot
        // saves) out of the first minute of playback (C13), and defer it
        // until playback ends in performance mode; outside it the fetch
        // concurrency cap above applies. Pending requests stay queued in
        // the conflated channel, so deferred work catches up on exit
        // instead of being dropped.
        PlaybackWorkGate.awaitBackgroundWorkSlot(
            performanceMs = PlaybackWorkGate.STARTUP_STAGGER_CALENDAR_PERFORMANCE_MS,
            normalMs = PlaybackWorkGate.STARTUP_STAGGER_CALENDAR_MS,
        )
        val current = withTimeoutOrNull(SOURCE_WAIT_MS) { syncScope.first() } ?: return
        var snapshot = ensureLoaded(current.profileId)
        if (only != null) {
            val scoped = withTimeoutOrNull(SOURCE_WAIT_MS) { targets.first() }
                ?.filter { it.contentId in only }
                ?: return
            val byId = snapshot.series.associateBy { it.contentId }
            val nowMs = EpisodeReleaseDatePlatform.nowEpochMs()
            if (scoped.none { isCalendarDue(byId[it.contentId], snapshot.retries[it.contentId]?.retryAt, nowMs) }) return
        }
        _isRefreshing.value = true
        if (current.account) snapshot = pullRemote(current, snapshot)

        val tracked = withTimeoutOrNull(SOURCE_WAIT_MS) { targets.first() } ?: return
        val startedAt = EpisodeReleaseDatePlatform.nowEpochMs()
        val byId = snapshot.series.associateBy { it.contentId }
        val due = tracked.filter { target ->
            (only == null || target.contentId in only) &&
                isCalendarDue(byId[target.contentId], snapshot.retries[target.contentId]?.retryAt, startedAt)
        }

        for (batch in due.chunked(CALENDAR_FETCH_BATCH_SIZE)) {
            if (syncScope.first() != current) return
            val results = coroutineScope {
                batch.map { target ->
                    async { fetchPermits.withPermit { target to fetchEpisodeSchedule(target) } }
                }.awaitAll()
            }
            snapshot = snapshot.withResults(results, EpisodeReleaseDatePlatform.nowEpochMs())
            save(current.profileId, snapshot)
        }

        if (current.account && snapshot.pending.isNotEmpty()) snapshot = pushPending(current, snapshot)
        val trackedIds = tracked.mapTo(HashSet()) { it.contentId }
        save(current.profileId, snapshot.pruned(trackedIds, EpisodeReleaseDatePlatform.nowEpochMs()))
    }

    private suspend fun pullRemote(current: SyncScope, snapshot: CalendarSnapshot): CalendarSnapshot {
        val rows = try {
            CalendarSync.pull(current.profileId, calendarPullSince(snapshot.cursor))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            onSyncFailure("pull", error)
            return snapshot
        }
        val merged = snapshot.withRemote(rows)
        save(current.profileId, merged)
        return merged
    }

    private suspend fun pushPending(current: SyncScope, snapshot: CalendarSnapshot): CalendarSnapshot {
        val rows = snapshot.series.filter { it.contentId in snapshot.pending }
        return try {
            CalendarSync.push(current.profileId, rows)
            snapshot.copy(pending = emptySet()).also { save(current.profileId, it) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            onSyncFailure("push", error)
            snapshot
        }
    }

    private suspend fun onSyncFailure(action: String, error: Exception) {
        log.w { "Calendar $action failed: ${error.message}" }
        AuthRepository.signOutIfSessionInvalid(error, "Calendar")
    }

    private suspend fun ensureLoaded(profileId: Int): CalendarSnapshot = loadMutex.withLock {
        loaded.value?.takeIf { it.profileId == profileId }?.snapshot
            ?: readSnapshot(profileId).also { loaded.value = Loaded(profileId, it) }
    }

    private fun readSnapshot(profileId: Int): CalendarSnapshot {
        val payload = CalendarStorage.loadPayload(profileId) ?: return CalendarSnapshot()
        return try {
            json.decodeFromString(CalendarSnapshot.serializer(), payload)
        } catch (error: Exception) {
            log.w { "Calendar snapshot unreadable: ${error.message}" }
            CalendarSnapshot()
        }
    }

    private suspend fun save(profileId: Int, snapshot: CalendarSnapshot) {
        val changed = loadMutex.withLock {
            val previous = loaded.value
            if (previous == null || previous.profileId != profileId || previous.snapshot == snapshot) {
                false
            } else {
                loaded.value = Loaded(profileId, snapshot)
                true
            }
        }
        if (changed) CalendarStorage.savePayload(profileId, json.encodeToString(CalendarSnapshot.serializer(), snapshot))
    }
}
