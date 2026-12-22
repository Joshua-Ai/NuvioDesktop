package com.nuvio.app.features.downloads

import com.nuvio.app.features.details.findEmbeddedStreams
import com.nuvio.app.features.streams.StreamAutoPlaySource
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.concurrent.PlaybackConcurrencyLimiter
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.core.memory.AppMemoryRelief
import co.touchlab.kermit.Logger
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.player.skip.NextEpisodeInfo
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.streams.BingeGroupCacheRepository
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamSourcePrefillSelector
import com.nuvio.app.features.streams.runCatchingUnlessCancelled
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.smart_downloads_failed_episode_toast
import nuvio.composeapp.generated.resources.smart_downloads_failed_toast
import nuvio.composeapp.generated.resources.smart_downloads_queued_toast
import org.jetbrains.compose.resources.getString

internal const val SMART_DOWNLOAD_WATCHED_THRESHOLD = 0.90f
internal const val SMART_DOWNLOAD_RETRY_COOLDOWN_MS = 60_000L
private const val SMART_DOWNLOAD_SOURCE_TIMEOUT_MS = 30_000L
private const val SMART_DOWNLOAD_MIN_VALID_DURATION_MS = 30_000L
private const val SMART_DOWNLOAD_EXIT_FLUSH_GRACE_MS = 1_500L
private const val PROGRESS_ENTRY_SLACK_MS = 5_000L
internal const val MAX_SMART_DOWNLOAD_CANDIDATES = 4
private const val MAX_PENDING_SHOW_REQUESTS = 20
private const val MAX_CONCURRENT_SMART_RESOLUTIONS = 2

internal enum class SmartNextAttemptOutcome {
    QUEUED,
    ALREADY_DOWNLOADED,
    NO_NEXT_EPISODE,
    TRANSIENT_FAILURE,
    DEFERRED_OFFLINE,
}

internal class SmartNextAttemptTracker(
    private val retryCooldownMs: Long = SMART_DOWNLOAD_RETRY_COOLDOWN_MS,
) {
    private val terminalKeys = mutableSetOf<String>()
    private val inFlightKeys = mutableSetOf<String>()
    private val lastFailedAtMs = mutableMapOf<String, Long>()

    fun tryStart(
        triggerKey: String,
        nowMs: Long,
        bypassCooldown: Boolean = false,
    ): Boolean {
        if (triggerKey in terminalKeys || triggerKey in inFlightKeys) return false
        if (!bypassCooldown) {
            val lastFailed = lastFailedAtMs[triggerKey]
            if (lastFailed != null && (nowMs - lastFailed) in 0L until retryCooldownMs) {
                return false
            }
        }
        inFlightKeys.add(triggerKey)
        return true
    }

    fun finish(
        triggerKey: String,
        outcome: SmartNextAttemptOutcome,
        nowMs: Long,
    ) {
        inFlightKeys.remove(triggerKey)
        when (outcome) {
            SmartNextAttemptOutcome.QUEUED,
            SmartNextAttemptOutcome.ALREADY_DOWNLOADED,
            SmartNextAttemptOutcome.NO_NEXT_EPISODE,
            SmartNextAttemptOutcome.TRANSIENT_FAILURE,
            -> {
                terminalKeys.add(triggerKey)
                lastFailedAtMs.remove(triggerKey)
            }
            SmartNextAttemptOutcome.DEFERRED_OFFLINE -> {
                lastFailedAtMs.remove(triggerKey)
            }
        }
    }

    fun isQueued(triggerKey: String): Boolean = triggerKey in terminalKeys

    fun isInFlight(triggerKey: String): Boolean = triggerKey in inFlightKeys

    fun clear() {
        terminalKeys.clear()
        inFlightKeys.clear()
        lastFailedAtMs.clear()
    }
}

internal class SmartPendingDeletionTracker {
    private val pendingIds = mutableSetOf<String>()

    fun markWatched(downloadId: String) {
        pendingIds.add(downloadId)
    }

    fun unmarkWatched(downloadId: String) {
        pendingIds.remove(downloadId)
    }

    fun drainAll(autoDeleteEnabled: Boolean): List<String> {
        if (pendingIds.isEmpty()) return emptyList()
        val drained = pendingIds.toList()
        pendingIds.clear()
        return if (autoDeleteEnabled) drained else emptyList()
    }

    fun drainExcept(keepDownloadId: String?, autoDeleteEnabled: Boolean): List<String> {
        if (pendingIds.isEmpty()) return emptyList()
        val toDelete = pendingIds.filter { it != keepDownloadId }
        pendingIds.removeAll(toDelete.toSet())
        return if (autoDeleteEnabled) toDelete else emptyList()
    }

    fun isEmpty(): Boolean = pendingIds.isEmpty()

    fun size(): Int = pendingIds.size

    fun clear() {
        pendingIds.clear()
    }
}

object SmartDownloadsManager {
    private data class PendingNextEpisodeRequest(
        val showKey: String,
        val triggerKey: String,
        val completedDownload: DownloadItem?,
        val fallbackTitle: String,
        val fallbackPoster: String?,
        val fallbackBackground: String?,
        val fallbackLogo: String?,
        val bingeGroup: String?,
        val parentMetaId: String,
        val contentType: String,
        val currentSeason: Int,
        val currentEpisode: Int,
        val fallbackNextEpisode: NextEpisodeInfo?,
        val profileId: Int,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = SynchronizedObject()
    private val nextAttemptTracker = SmartNextAttemptTracker()
    private val pendingDeletions = SmartPendingDeletionTracker()
    private val pendingNextRequests = linkedMapOf<String, PendingNextEpisodeRequest>()
    // Dynamic cap: resolutions fan out into source searches, so during
    // playback only one runs at a time (every device); performance mode
    // defers them until playback ends (see enqueueNextEpisodeIfAvailable).
    private val resolutionLimiter = PlaybackConcurrencyLimiter {
        PlaybackWorkGate.cappedConcurrency(
            normal = if (PlaybackWorkGate.isPerformanceMode) 1 else MAX_CONCURRENT_SMART_RESOLUTIONS,
            duringPlayback = 1,
            duringPlaybackPerformance = 1,
        )
    }
    private var workJob = SupervisorJob(scope.coroutineContext[Job])
    private var sessionGeneration = 0L
    private var transportObserverStarted = false
    private var scheduledExitFlushJob: Job? = null
    private var progressObserverJob: Job? = null

    val settings: StateFlow<SmartDownloadsSettings>
        get() {
            DownloadsSettingsRepository.ensureLoaded()
            return DownloadsSettingsRepository.smartDownloads
        }

    fun setAutoDeleteWatched(enabled: Boolean) {
        DownloadsSettingsRepository.setSmartAutoDeleteWatched(enabled)
    }

    fun setAutoDownloadNext(enabled: Boolean) {
        DownloadsSettingsRepository.setSmartAutoDownloadNext(enabled)
    }

    fun setAutoDownloadTriggerPercent(percent: Int) {
        DownloadsSettingsRepository.setSmartAutoDownloadTriggerPercent(percent)
    }

    internal fun onAutoDeleteWatchedDisabled() {
        synchronized(lock) {
            scheduledExitFlushJob?.cancel()
            scheduledExitFlushJob = null
            pendingDeletions.clear()
        }
    }

    internal fun onAutoDownloadNextDisabled() {
        synchronized(lock) {
            pendingNextRequests.clear()
        }
    }

    fun clearLocalState() {
        val oldWorkJob = synchronized(lock) {
            sessionGeneration += 1L
            val previous = workJob
            workJob = SupervisorJob(scope.coroutineContext[Job])
            scheduledExitFlushJob?.cancel()
            scheduledExitFlushJob = null
            progressObserverJob?.cancel()
            progressObserverJob = null
            nextAttemptTracker.clear()
            pendingDeletions.clear()
            pendingNextRequests.clear()
            previous
        }
        oldWorkJob.cancel()
    }

    internal fun onPlayerEntered(
        sourceUrl: String,
        parentMetaId: String,
        season: Int?,
        episode: Int?,
        videoId: String,
    ) {
        // Player-session signal for the background-work gate (covers private
        // viewing, where the presence snapshot is suppressed).
        PlaybackWorkGate.onPlayerSessionEntered()
        // Shed browse caches before playback (swarm3 perf C1): details
        // metadata, idle stream-search sessions and most of the image cache
        // otherwise stay resident while the player/WebView compete for RAM
        // on low-end hardware. Runs after the gate so leftover-search
        // cancellation (performance mode) is already signalled; the latest
        // completed search is kept for the return to the stream list.
        AppMemoryRelief.beforePlayback()
        val enteringDownloadId = if (season != null && episode != null) {
            findCompletedDownloadInMemory(
                items = DownloadsRepository.uiState.value.items,
                sourceUrl = sourceUrl,
                parentMetaId = parentMetaId,
                season = season,
                episode = episode,
                videoId = videoId,
            )?.id
        } else if (isLocalDownloadSourceUrl(sourceUrl)) {
            // Movie download: still register it as playing, or a delete
            // during playback orphaned the locked file on Windows.
            DownloadsRepository.uiState.value.items.firstOrNull { item ->
                item.status == DownloadStatus.Completed &&
                    (item.localFileUri?.trim() == sourceUrl.trim() ||
                        (videoId.isNotBlank() && item.videoId == videoId))
            }?.id
        } else {
            null
        }
        DownloadsRepository.onDownloadPlaybackStarted(enteringDownloadId)
        val autoDeleteEnabled = DownloadsSettingsRepository.smartDownloads.value.autoDeleteWatched
        val idsToDelete = synchronized(lock) {
            scheduledExitFlushJob?.cancel()
            scheduledExitFlushJob = null
            pendingDeletions.drainExcept(enteringDownloadId, autoDeleteEnabled)
        }
        if (idsToDelete.isNotEmpty()) {
            DownloadsRepository.cancelDownloads(idsToDelete)
        }
        observePlaybackProgress(
            sourceUrl = sourceUrl,
            parentMetaId = parentMetaId,
            season = season,
            episode = episode,
            videoId = videoId,
        )
    }

    /**
     * Smart triggers must fire during playback, not only on pause/end/exit
     * flushes. The player persists watch progress on its periodic tick and
     * after seeks; observing those entries gives this manager the same
     * during-playback signal (within one persist interval of crossing the
     * trigger) without a player-side hook. Private viewing persists no
     * progress, and entries older than this session are ignored, so a
     * private session cannot trigger from a stale record. A direct
     * notifySmartDownloadsProgress() call from the player's tick/seek
     * paths would be more immediate and carry the binge group; the
     * attempt tracker dedupes if both fire.
     */
    private fun observePlaybackProgress(
        sourceUrl: String,
        parentMetaId: String,
        season: Int?,
        episode: Int?,
        videoId: String,
    ) {
        if (season == null || episode == null) return
        val sessionStartMs = DownloadsClock.nowEpochMs()
        synchronized(lock) {
            progressObserverJob?.cancel()
            progressObserverJob = scope.launch {
                // Per-video watermark: autoplay moves to the next episode
                // inside the same player session (onPlayerEntered is not
                // re-called), so pinning the observer to the entry
                // episode meant later episodes never triggered Smart
                // Downloads during playback. Follow fresh entries for
                // this show instead and derive season/episode/source
                // from the entry itself. Private viewing persists no
                // progress, so it still cannot trigger.
                val lastSeenByVideoId = mutableMapOf<String, Long>()
                WatchProgressRepository.uiState.collect { state ->
                    val entry = state.entries
                        .filter { candidate ->
                            (candidate.parentMetaId == parentMetaId ||
                                candidate.videoId == videoId) &&
                                candidate.seasonNumber != null &&
                                candidate.episodeNumber != null &&
                                candidate.lastUpdatedEpochMs >= sessionStartMs - PROGRESS_ENTRY_SLACK_MS &&
                                candidate.lastUpdatedEpochMs >
                                (lastSeenByVideoId[candidate.videoId] ?: 0L)
                        }
                        .maxByOrNull { it.lastUpdatedEpochMs }
                        ?: return@collect
                    lastSeenByVideoId[entry.videoId] = entry.lastUpdatedEpochMs
                    val entrySeason = entry.seasonNumber ?: return@collect
                    val entryEpisode = entry.episodeNumber ?: return@collect
                    val entrySourceUrl = entry.lastSourceUrl
                        ?.takeIf { it.isNotBlank() } ?: sourceUrl
                    withContext(Dispatchers.Main.immediate) {
                        // Keep the playing-download registry on the
                        // episode actually open after autoplay, so its
                        // delete defers until release.
                        findCompletedDownloadInMemory(
                            items = DownloadsRepository.uiState.value.items,
                            sourceUrl = entrySourceUrl,
                            parentMetaId = parentMetaId,
                            season = entrySeason,
                            episode = entryEpisode,
                            videoId = entry.videoId,
                        )?.let { DownloadsRepository.onDownloadPlaybackStarted(it.id) }
                        onPlaybackProgress(
                            sourceUrl = entrySourceUrl,
                            videoId = entry.videoId,
                            parentMetaId = parentMetaId,
                            contentType = entry.contentType,
                            season = entrySeason,
                            episode = entryEpisode,
                            positionMs = entry.lastPositionMs,
                            durationMs = entry.durationMs,
                            isEnded = entry.isCompleted,
                            title = entry.title,
                            poster = entry.poster,
                            background = entry.background,
                            logo = entry.logo,
                        )
                    }
                }
            }
        }
    }

    internal fun scheduleExitFlush() {
        // Player closed: deferred background work may resume. Before the
        // early return below, which only concerns pending deletions.
        PlaybackWorkGate.onPlayerSessionExited()
        synchronized(lock) {
            progressObserverJob?.cancel()
            progressObserverJob = null
            if (pendingDeletions.isEmpty() && !DownloadsRepository.hasDeferredDeletions()) {
                DownloadsRepository.onDownloadPlaybackEnded()
                return
            }
            scheduledExitFlushJob?.cancel()
            scheduledExitFlushJob = scope.launch {
                // Grace period for the async player release to actually
                // close the file before deleting it (Windows lock).
                delay(SMART_DOWNLOAD_EXIT_FLUSH_GRACE_MS)
                withContext(Dispatchers.Main.immediate) {
                    DownloadsRepository.onDownloadPlaybackEnded()
                    flushPendingWatchedDeletionsOnMain(cancelScheduledJob = false)
                }
            }
        }
    }

    fun flushPendingWatchedDeletions() {
        flushPendingWatchedDeletionsOnMain(cancelScheduledJob = true)
    }

    private fun flushPendingWatchedDeletionsOnMain(cancelScheduledJob: Boolean) {
        // Desktop has no mini-player keeping playback alive, so deletions flush on exit.
        val autoDeleteEnabled = DownloadsSettingsRepository.smartDownloads.value.autoDeleteWatched
        val idsToDelete = synchronized(lock) {
            // Never cancel a scheduled exit flush here: it also runs
            // onDownloadPlaybackEnded (deferred delete-while-playing),
            // and cancelling it stranded those deletions until the
            // next playback session. The scheduled flush drains an
            // empty tracker harmlessly.
            if (cancelScheduledJob && scheduledExitFlushJob?.isActive != true) {
                scheduledExitFlushJob = null
            }
            pendingDeletions.drainAll(autoDeleteEnabled)
        }
        if (idsToDelete.isNotEmpty()) {
            DownloadsRepository.cancelDownloads(idsToDelete)
        }
    }

    private fun ensureTransportObserverStarted() {
        val shouldStart = synchronized(lock) {
            if (transportObserverStarted) false else {
                transportObserverStarted = true
                true
            }
        }
        if (!shouldStart) return
        scope.launch {
            DownloadNetworkGuard.transportState.collect { onWifi ->
                if (!onWifi || !DownloadsSettingsRepository.smartDownloads.value.autoDownloadNext) return@collect
                val nowMs = DownloadsClock.nowEpochMs()
                val (generation, parentJob, requestsToRun) = synchronized(lock) {
                    if (pendingNextRequests.isEmpty()) {
                        Triple(sessionGeneration, workJob, emptyList())
                    } else {
                        val ready = pendingNextRequests.values.filter { req ->
                            nextAttemptTracker.tryStart(req.triggerKey, nowMs, bypassCooldown = true)
                        }
                        ready.forEach { pendingNextRequests.remove(it.showKey) }
                        Triple(sessionGeneration, workJob, ready)
                    }
                }
                requestsToRun.forEach { request ->
                    scope.launch(parentJob) {
                        enqueueNextEpisodeIfAvailable(request, generation)
                    }
                }
            }
        }
    }

    internal fun onPlaybackProgress(
        sourceUrl: String,
        videoId: String,
        parentMetaId: String,
        contentType: String,
        season: Int?,
        episode: Int?,
        positionMs: Long,
        durationMs: Long,
        isEnded: Boolean,
        fallbackNextEpisode: NextEpisodeInfo? = null,
        title: String = "",
        poster: String? = null,
        background: String? = null,
        logo: String? = null,
        currentBingeGroup: String? = null,
    ) {
        val currentSettings = settings.value
        if (!currentSettings.isEnabled) return
        if (season == null || episode == null) return

        val completedDownload = if (isLocalDownloadSourceUrl(sourceUrl)) {
            findCompletedDownloadInMemory(
                items = DownloadsRepository.uiState.value.items,
                sourceUrl = sourceUrl,
                parentMetaId = parentMetaId,
                season = season,
                episode = episode,
                videoId = videoId,
            )
        } else {
            null
        }
        if (completedDownload == null && !currentSettings.autoDownloadNext) return

        val reachedWatched = isSmartDownloadWatched(positionMs, durationMs, isEnded)
        val reachedAutoDownload = season > 0 && shouldTriggerSmartAutoDownload(
            positionMs = positionMs,
            durationMs = durationMs,
            isEnded = isEnded,
            triggerPercent = currentSettings.autoDownloadTriggerPercent,
        )

        if (!reachedWatched && completedDownload != null) {
            synchronized(lock) {
                pendingDeletions.unmarkWatched(completedDownload.id)
            }
        }

        if (!reachedWatched && !reachedAutoDownload) return

        if (reachedAutoDownload && currentSettings.autoDownloadNext) {
            ensureTransportObserverStarted()
        }

        val normalizedMetaId = parentMetaId.trim()
        val profileId = ProfileRepository.activeProfileId
        val showKey = "$profileId|$normalizedMetaId"
        val triggerKey = "${completedDownload?.id ?: videoId}|$normalizedMetaId|$season|$episode"
        val request = PendingNextEpisodeRequest(
            showKey = showKey,
            triggerKey = triggerKey,
            completedDownload = completedDownload,
            fallbackTitle = completedDownload?.title ?: title,
            fallbackPoster = completedDownload?.poster ?: poster,
            fallbackBackground = completedDownload?.background ?: background,
            fallbackLogo = completedDownload?.logo ?: logo,
            bingeGroup = completedDownload?.bingeGroup
                ?: currentBingeGroup?.trim()?.takeIf { it.isNotEmpty() },
            parentMetaId = normalizedMetaId,
            contentType = contentType.ifBlank { completedDownload?.parentMetaType.orEmpty() },
            currentSeason = season,
            currentEpisode = episode,
            fallbackNextEpisode = fallbackNextEpisode,
            profileId = profileId,
        )
        val nowMs = DownloadsClock.nowEpochMs()
        val onWifi = DownloadNetworkGuard.transportState.value
        val launchTarget: Pair<Long, Job>? = synchronized(lock) {
            if (reachedWatched && currentSettings.autoDeleteWatched && completedDownload != null) {
                pendingDeletions.markWatched(completedDownload.id)
            }
            if (!reachedAutoDownload || !currentSettings.autoDownloadNext ||
                nextAttemptTracker.isQueued(triggerKey) || nextAttemptTracker.isInFlight(triggerKey)
            ) {
                null
            } else if (onWifi) {
                val started = nextAttemptTracker.tryStart(triggerKey, nowMs, bypassCooldown = isEnded)
                if (started) {
                    if (pendingNextRequests[showKey]?.triggerKey == triggerKey) {
                        pendingNextRequests.remove(showKey)
                    }
                    sessionGeneration to workJob
                } else {
                    null
                }
            } else {
                putDeferredRequestLocked(request)
                null
            }
        }

        if (launchTarget != null) {
            val (generation, parentJob) = launchTarget
            scope.launch(parentJob) {
                enqueueNextEpisodeIfAvailable(request, generation)
            }
        }
    }

    private fun putDeferredRequestLocked(request: PendingNextEpisodeRequest) {
        val existing = pendingNextRequests[request.showKey]
        if (existing != null &&
            (existing.currentSeason > request.currentSeason ||
                (existing.currentSeason == request.currentSeason && existing.currentEpisode > request.currentEpisode))
        ) {
            return
        }
        pendingNextRequests.remove(request.showKey)
        pendingNextRequests[request.showKey] = request
        while (pendingNextRequests.size > MAX_PENDING_SHOW_REQUESTS) {
            val oldestKey = pendingNextRequests.keys.firstOrNull() ?: break
            pendingNextRequests.remove(oldestKey)
        }
    }

    private suspend fun enqueueNextEpisodeIfAvailable(
        request: PendingNextEpisodeRequest,
        generation: Long,
    ) {
        // Smart next-episode resolution is speculative background scraping:
        // in performance mode it waits for playback to end, then resumes.
        PlaybackWorkGate.awaitNonessentialWorkAllowed()
        resolutionLimiter.withPermit permit@{
            var outcome = SmartNextAttemptOutcome.TRANSIENT_FAILURE
            var deferForWifiReturn = false
            var attemptedEpisode: Pair<Int, Int>? = null
            try {
                if (!isCurrentSession(generation, request.profileId)) {
                    outcome = SmartNextAttemptOutcome.DEFERRED_OFFLINE
                    return@permit
                }
                if (request.currentSeason <= 0) {
                    outcome = SmartNextAttemptOutcome.NO_NEXT_EPISODE
                    return@permit
                }
                if (!DownloadNetworkGuard.transportState.value) {
                    outcome = SmartNextAttemptOutcome.DEFERRED_OFFLINE
                    deferForWifiReturn = true
                    return@permit
                }

                val parentMetaId = request.parentMetaId
                val contentType = request.contentType.ifBlank { "series" }
                val (storedMeta, peekedMeta, initialItems) = withContext(Dispatchers.Main.immediate) {
                    val items = DownloadsRepository.uiState.value.items
                    val showDownloads = items.filter { it.parentMetaId == parentMetaId }
                    val offlineMeta = DownloadsRepository.getOfflineMetadata(parentMetaId)?.toMetaDetails(showDownloads)
                    val peeked = MetaDetailsRepository.peek(contentType, parentMetaId)
                    Triple(offlineMeta, peeked, items)
                }

                var realMeta = if ((peekedMeta?.videos?.size ?: 0) > (storedMeta?.videos?.size ?: 0)) {
                    peekedMeta
                } else {
                    storedMeta ?: peekedMeta
                }
                var resolvedVideos = realMeta?.videos.orEmpty()
                var nextVideo = findNextEpisodeForSmartDownload(
                    videos = resolvedVideos,
                    currentSeason = request.currentSeason,
                    currentEpisode = request.currentEpisode,
                    isAlreadyDownloaded = { s, e -> hasActiveOrCompletedDownload(initialItems, parentMetaId, s, e) },
                ) ?: filterSmartFallbackNextEpisode(
                    fallback = request.fallbackNextEpisode,
                    currentSeason = request.currentSeason,
                    currentEpisode = request.currentEpisode,
                )
                var hadUnfilteredNext = findNextEpisodeForSmartDownload(
                    videos = resolvedVideos,
                    currentSeason = request.currentSeason,
                    currentEpisode = request.currentEpisode,
                ) != null

                var freshMetaFetched = false
                if (nextVideo == null && !hadUnfilteredNext) {
                    val fetchedMeta = runCatchingUnlessCancelled {
                        MetaDetailsRepository.fetch(
                            type = contentType,
                            id = parentMetaId,
                            cacheResult = false,
                        )
                    }.getOrNull()
                    if (fetchedMeta != null) {
                        freshMetaFetched = true
                        realMeta = fetchedMeta
                        resolvedVideos = fetchedMeta.videos
                        val latestItems = withContext(Dispatchers.Main.immediate) { DownloadsRepository.uiState.value.items }
                        nextVideo = findNextEpisodeForSmartDownload(
                            videos = resolvedVideos,
                            currentSeason = request.currentSeason,
                            currentEpisode = request.currentEpisode,
                            isAlreadyDownloaded = { s, e -> hasActiveOrCompletedDownload(latestItems, parentMetaId, s, e) },
                        )
                        hadUnfilteredNext = findNextEpisodeForSmartDownload(
                            videos = resolvedVideos,
                            currentSeason = request.currentSeason,
                            currentEpisode = request.currentEpisode,
                        ) != null
                    }
                }

                if (nextVideo == null) {
                    outcome = when {
                        hadUnfilteredNext -> SmartNextAttemptOutcome.ALREADY_DOWNLOADED
                        freshMetaFetched -> SmartNextAttemptOutcome.NO_NEXT_EPISODE
                        else -> SmartNextAttemptOutcome.TRANSIENT_FAILURE
                    }
                    return@permit
                }

                val nextSeason = nextVideo.season ?: request.currentSeason
                val nextEpisodeNumber = nextVideo.episode ?: return@permit
                if (nextSeason <= 0 || nextEpisodeNumber <= 0) {
                    outcome = SmartNextAttemptOutcome.NO_NEXT_EPISODE
                    return@permit
                }
                if (hasActiveOrCompletedDownload(DownloadsRepository.uiState.value.items, parentMetaId, nextSeason, nextEpisodeNumber)) {
                    outcome = SmartNextAttemptOutcome.ALREADY_DOWNLOADED
                    return@permit
                }

                val lookupMeta = realMeta ?: MetaDetails(
                    id = parentMetaId,
                    type = request.contentType.ifBlank { "series" },
                    name = request.fallbackTitle,
                    poster = request.fallbackPoster,
                    background = request.fallbackBackground,
                    logo = request.fallbackLogo,
                    videos = listOf(nextVideo),
                )
                val target = lookupMeta.batchTargetFor(nextVideo, nextSeason)
                attemptedEpisode = nextSeason to nextEpisodeNumber
                val streams = runCatchingUnlessCancelled {
                    loadSmartDownloadStreams(
                        type = lookupMeta.type,
                        videoId = target.streamVideoId,
                        season = target.season,
                        episode = target.episode,
                        parentMetaId = parentMetaId,
                        embeddedStreams = lookupMeta.findEmbeddedStreams(target.streamVideoId),
                    )
                }.getOrElse { emptyList() }
                if (streams.isEmpty()) return@permit

                if (!isCurrentSession(generation, request.profileId) ||
                    !DownloadsSettingsRepository.smartDownloads.value.autoDownloadNext
                ) {
                    outcome = SmartNextAttemptOutcome.DEFERRED_OFFLINE
                    return@permit
                }
                if (!DownloadNetworkGuard.transportState.value) {
                    outcome = SmartNextAttemptOutcome.DEFERRED_OFFLINE
                    deferForWifiReturn = true
                    return@permit
                }
                if (hasActiveOrCompletedDownload(DownloadsRepository.uiState.value.items, parentMetaId, nextSeason, nextEpisodeNumber)) {
                    outcome = SmartNextAttemptOutcome.ALREADY_DOWNLOADED
                    return@permit
                }

                val preferredResolution = DownloadsSettingsRepository.preferredResolution.value
                val preferredBingeGroup = request.bingeGroup ?: BingeGroupCacheRepository.get(parentMetaId)
                val candidates = rankSmartDownloadCandidates(
                    streams = streams,
                    preferredResolution = preferredResolution,
                    preferredBingeGroup = preferredBingeGroup,
                )
                if (candidates.isEmpty()) return@permit

                val resolvedStream = resolveNextCandidateStream(candidates, target) ?: return@permit

                if (!isCurrentSession(generation, request.profileId) ||
                    !DownloadsSettingsRepository.smartDownloads.value.autoDownloadNext
                ) {
                    outcome = SmartNextAttemptOutcome.DEFERRED_OFFLINE
                    return@permit
                }
                if (!DownloadNetworkGuard.transportState.value) {
                    outcome = SmartNextAttemptOutcome.DEFERRED_OFFLINE
                    deferForWifiReturn = true
                    return@permit
                }

                Logger.withTag("Downloads/Smart").i {
                    "Auto-queueing next episode S${nextSeason}E${nextEpisodeNumber} for ${lookupMeta.name}"
                }
                val enqueueOutcome = withContext(Dispatchers.Main.immediate) {
                    if (!isCurrentSession(generation, request.profileId) ||
                        !DownloadsSettingsRepository.smartDownloads.value.autoDownloadNext
                    ) {
                        SmartNextAttemptOutcome.DEFERRED_OFFLINE
                    } else if (hasActiveOrCompletedDownload(DownloadsRepository.uiState.value.items, parentMetaId, nextSeason, nextEpisodeNumber)) {
                        SmartNextAttemptOutcome.ALREADY_DOWNLOADED
                    } else {
                        val result = DownloadsRepository.enqueueFromStream(
                            contentType = lookupMeta.type,
                            videoId = target.streamVideoId,
                            parentMetaId = lookupMeta.id,
                            parentMetaType = lookupMeta.type,
                            title = lookupMeta.name,
                            logo = lookupMeta.logo,
                            poster = lookupMeta.poster,
                            background = lookupMeta.background,
                            seasonNumber = target.season,
                            episodeNumber = target.episode,
                            episodeTitle = nextVideo.title,
                            episodeThumbnail = nextVideo.thumbnail,
                            stream = resolvedStream,
                            episodeOverview = nextVideo.overview,
                            showMeta = realMeta,
                        )
                        if (result.isSuccess) {
                            runCatching {
                                getString(Res.string.smart_downloads_queued_toast, nextSeason, nextEpisodeNumber)
                            }.getOrNull()?.let(NuvioToastController::show)
                            SmartNextAttemptOutcome.QUEUED
                        } else {
                            Logger.withTag("Downloads/Smart").w {
                                "Enqueue returned ${result.name} for S${nextSeason}E${nextEpisodeNumber}"
                            }
                            SmartNextAttemptOutcome.TRANSIENT_FAILURE
                        }
                    }
                }
                outcome = enqueueOutcome
            } finally {
                val nowMs = DownloadsClock.nowEpochMs()
                if (outcome == SmartNextAttemptOutcome.TRANSIENT_FAILURE && isCurrentSession(generation, request.profileId)) {
                    notifySmartDownloadFailed(attemptedEpisode)
                }
                synchronized(lock) {
                    if (generation == sessionGeneration) {
                        nextAttemptTracker.finish(request.triggerKey, outcome, nowMs)
                        if (deferForWifiReturn &&
                            ProfileRepository.activeProfileId == request.profileId &&
                            DownloadsSettingsRepository.smartDownloads.value.autoDownloadNext
                        ) {
                            putDeferredRequestLocked(request)
                        }
                    }
                }
            }
        }
    }

    private suspend fun loadSmartDownloadStreams(
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        parentMetaId: String,
        embeddedStreams: List<StreamItem>,
    ): List<StreamItem> {
        val settings = DownloadsSettingsRepository.smartDownloads.value
        if (settings.searchesAllSources) {
            // Every downloadable source: built-in Usenet is excluded until an
            // engine-download path exists, because the candidate selector can
            // never pick a Usenet result (no direct URL until the engine
            // prepares a session-bound one). Searching it only held a source
            // slot and delayed queueing during playback (debrid-final2 I2).
            return DownloadStreamSourceLoader.loadStreams(
                type = type,
                videoId = videoId,
                season = season,
                episode = episode,
                embeddedStreams = embeddedStreams,
                timeoutMs = SMART_DOWNLOAD_SOURCE_TIMEOUT_MS,
                includeUsenet = false,
                parentMetaId = parentMetaId,
            )
        }
        val allowAddons = settings.sourceScope != StreamAutoPlaySource.ENABLED_PLUGINS_ONLY
        val allowPlugins = AppFeaturePolicy.pluginsEnabled &&
            settings.sourceScope != StreamAutoPlaySource.INSTALLED_ADDONS_ONLY
        return DownloadStreamSourceLoader.loadStreams(
            type = type,
            videoId = videoId,
            season = season,
            episode = episode,
            embeddedStreams = embeddedStreams,
            timeoutMs = SMART_DOWNLOAD_SOURCE_TIMEOUT_MS,
            includeAddon = { name -> allowAddons && (settings.selectedAddons.isEmpty() || name in settings.selectedAddons) },
            includePlugin = { name -> allowPlugins && (settings.selectedPlugins.isEmpty() || name in settings.selectedPlugins) },
        )
    }

    private suspend fun notifySmartDownloadFailed(episode: Pair<Int, Int>?) {
        val message = runCatching {
            if (episode != null) {
                getString(Res.string.smart_downloads_failed_episode_toast, episode.first, episode.second)
            } else {
                getString(Res.string.smart_downloads_failed_toast)
            }
        }.getOrNull() ?: return
        Logger.withTag("Downloads/Smart").w { message }
        withContext(Dispatchers.Main.immediate) { NuvioToastController.show(message, durationMillis = 4000L) }
    }

    private fun isCurrentSession(generation: Long, profileId: Int): Boolean =
        synchronized(lock) { generation == sessionGeneration } &&
            ProfileRepository.activeProfileId == profileId

    private suspend fun resolveNextCandidateStream(
        candidates: List<StreamItem>,
        target: BatchEpisodeTarget,
    ): StreamItem? {
        for (candidate in candidates) {
            val resolved = when {
                isDownloadableDirectUrl(candidate.playableDirectUrl) -> candidate
                DirectDebridPlaybackResolver.shouldResolveToPlayableStream(candidate) -> {
                    val result = DirectDebridPlaybackResolver.resolveToPlayableStream(
                        stream = candidate,
                        season = target.season,
                        episode = target.episode,
                    )
                    (result as? DirectDebridPlayableResult.Success)
                        ?.stream
                        ?.takeIf { isDownloadableDirectUrl(it.playableDirectUrl) }
                }
                else -> null
            }
            if (resolved != null) {
                return resolved
            }
        }
        return null
    }

    private fun hasActiveOrCompletedDownload(
        items: List<DownloadItem>,
        parentMetaId: String,
        season: Int,
        episode: Int,
    ): Boolean = items.any {
        it.parentMetaId == parentMetaId &&
            it.seasonNumber == season &&
            it.episodeNumber == episode &&
            it.status != DownloadStatus.Failed
    }

    internal fun pendingDeletionCount(): Int = synchronized(lock) { pendingDeletions.size() }
    internal fun pendingNextRequestCount(): Int = synchronized(lock) { pendingNextRequests.size }
}

internal fun isLocalDownloadSourceUrl(sourceUrl: String): Boolean =
    sourceUrl.startsWith("file:", ignoreCase = true) ||
        sourceUrl.startsWith("content:", ignoreCase = true)

internal fun findCompletedDownloadInMemory(
    items: List<DownloadItem>,
    sourceUrl: String,
    parentMetaId: String,
    season: Int,
    episode: Int,
    videoId: String,
): DownloadItem? {
    if (!isLocalDownloadSourceUrl(sourceUrl)) return null
    val normalizedSource = sourceUrl.trim()
    val completed = items.filter { it.status == DownloadStatus.Completed }
    if (completed.isEmpty()) return null
    completed.firstOrNull { it.localFileUri?.trim() == normalizedSource }?.let { return it }
    val normalizedMetaId = parentMetaId.trim()
    val normalizedVideoId = videoId.trim()
    return completed.firstOrNull {
        (normalizedMetaId.isNotEmpty() && it.parentMetaId == normalizedMetaId &&
            it.seasonNumber == season && it.episodeNumber == episode) ||
            (normalizedVideoId.isNotEmpty() && it.videoId == normalizedVideoId)
    }
}

internal fun filterSmartFallbackNextEpisode(
    fallback: NextEpisodeInfo?,
    currentSeason: Int,
    currentEpisode: Int,
): MetaVideo? {
    if (currentSeason <= 0) return null
    val info = fallback ?: return null
    if (!info.hasAired || info.season <= 0 || info.episode <= 0) return null
    val isStrictlyAfter = info.season > currentSeason ||
        (info.season == currentSeason && info.episode > currentEpisode)
    if (!isStrictlyAfter) return null
    return MetaVideo(
        id = info.videoId,
        title = info.title,
        released = info.released,
        thumbnail = info.thumbnail,
        season = info.season,
        episode = info.episode,
        overview = info.overview,
    )
}

internal fun rankSmartDownloadCandidates(
    streams: List<StreamItem>,
    preferredResolution: DownloadPreferredResolution,
    preferredBingeGroup: String?,
    maxCandidates: Int = MAX_SMART_DOWNLOAD_CANDIDATES,
): List<StreamItem> {
    if (streams.isEmpty() || maxCandidates <= 0) return emptyList()
    val result = mutableListOf<StreamItem>()
    val remaining = streams.toMutableList()
    val bingeKey = preferredBingeGroup?.trim()?.takeIf { it.isNotEmpty() }
    if (bingeKey != null) {
        val bingeRemaining = remaining.filter {
            it.behaviorHints.bingeGroup?.trim()?.equals(bingeKey, ignoreCase = true) == true
        }.toMutableList()
        while (result.size < maxCandidates && bingeRemaining.isNotEmpty()) {
            val pick = StreamSourcePrefillSelector.selectForBatch(bingeRemaining, preferredResolution)?.stream ?: break
            val bingeIdx = bingeRemaining.indexOfFirst { it === pick }
            if (bingeIdx < 0) break
            bingeRemaining.removeAt(bingeIdx)
            val remIdx = remaining.indexOfFirst { it === pick }
            if (remIdx >= 0) remaining.removeAt(remIdx)
            result.add(pick)
        }
    }
    while (result.size < maxCandidates && remaining.isNotEmpty()) {
        val pick = StreamSourcePrefillSelector.selectForBatch(remaining, preferredResolution)?.stream ?: break
        val remIdx = remaining.indexOfFirst { it === pick }
        if (remIdx < 0) break
        remaining.removeAt(remIdx)
        result.add(pick)
    }
    return result
}

internal fun isSmartDownloadWatched(
    positionMs: Long,
    durationMs: Long,
    isEnded: Boolean,
): Boolean {
    if (durationMs < SMART_DOWNLOAD_MIN_VALID_DURATION_MS) return false
    if (isEnded) return true
    if (positionMs <= 0L) return false
    val fraction = positionMs.toDouble() / durationMs.toDouble()
    return fraction >= SMART_DOWNLOAD_WATCHED_THRESHOLD.toDouble()
}

internal fun shouldTriggerSmartAutoDownload(
    positionMs: Long,
    durationMs: Long,
    isEnded: Boolean,
    triggerPercent: Int,
): Boolean {
    if (durationMs < SMART_DOWNLOAD_MIN_VALID_DURATION_MS) return false
    if (isEnded) return true
    if (positionMs <= 0L) return false
    val threshold = SmartDownloadsSettings.normalizeTriggerPercent(triggerPercent) / 100.0
    val fraction = positionMs.toDouble() / durationMs.toDouble()
    return fraction >= threshold
}

internal fun findNextEpisodeForSmartDownload(
    videos: List<MetaVideo>,
    currentSeason: Int,
    currentEpisode: Int,
    isAlreadyDownloaded: (season: Int, episode: Int) -> Boolean = { _, _ -> false },
): MetaVideo? {
    if (currentSeason <= 0) return null
    val regularEpisodes = videos
        .filter { video ->
            val s = video.season ?: 0
            val e = video.episode ?: 0
            s > 0 &&
                e > 0 &&
                ((s > currentSeason) || (s == currentSeason && e > currentEpisode)) &&
                PlayerNextEpisodeRules.hasEpisodeAired(video.released)
        }
        .sortedWith(compareBy<MetaVideo> { it.season ?: 0 }.thenBy { it.episode ?: 0 })
    if (regularEpisodes.isEmpty()) return null

    return regularEpisodes.firstOrNull { video ->
        val s = video.season ?: 0
        val e = video.episode ?: 0
        !isAlreadyDownloaded(s, e)
    }
}
