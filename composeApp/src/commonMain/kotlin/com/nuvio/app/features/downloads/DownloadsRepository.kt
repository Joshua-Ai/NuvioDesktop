package com.nuvio.app.features.downloads

import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.core.sync.AppForegroundMonitor
import com.nuvio.app.core.sync.AppVisibility
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.features.p2p.buildP2pMagnetUri
import com.nuvio.app.features.player.SubtitleRequestExtras
import com.nuvio.app.features.player.addonSubtitleRequests
import com.nuvio.app.features.streams.StreamItem
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

object DownloadsRepository {
    private val _uiState = MutableStateFlow(DownloadsUiState())
    val uiState: StateFlow<DownloadsUiState> = _uiState.asStateFlow()

    private val _hasUnseenCompleted = MutableStateFlow(false)
    val hasUnseenCompleted: StateFlow<Boolean> = _hasUnseenCompleted.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val activeHandles = mutableMapOf<String, DownloadsTaskHandle>()

    // Progress persists are coalesced off the main thread (C10): encoding
    // and writing the whole list every few seconds on Main competed with
    // playback. Status-transition persists stay synchronous; a generation
    // counter under [persistLock] stops a stale async snapshot from
    // overwriting a newer synchronous one.
    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val persistLock = SynchronizedObject()
    private var persistGeneration = 0L
    private var pendingProgressPersist: Pair<Long, List<DownloadItem>>? = null
    private var progressPersistJob: Job? = null

    // Downloads the player currently has open, and deletions deferred until
    // it releases them. Deleting a playing file fails on Windows (sharing
    // violation) and unlinks it on POSIX; either way the record must not
    // be dropped while the file remains, or it becomes an untracked
    // multi-GB orphan. SmartDownloadsManager registers playback start/end.
    private val playingDownloadIds = mutableSetOf<String>()
    private val deferredDeletionIds = mutableSetOf<String>()
    private val deferredOrphanFiles = mutableListOf<Pair<String?, String>>()
    private var deferredDeletionRetries = 0

    internal fun onDownloadPlaybackStarted(downloadId: String?) {
        if (downloadId != null) playingDownloadIds += downloadId
    }

    internal fun onDownloadPlaybackEnded() {
        playingDownloadIds.clear()
        if (!hasLoaded) return
        val orphans = deferredOrphanFiles.toList()
        deferredOrphanFiles.clear()
        orphans.forEach { (uri, fileName) ->
            val fileGone = uri == null || DownloadsPlatformDownloader.removeFile(uri)
            val partialGone = DownloadsPlatformDownloader.removePartialFile(fileName)
            // Still locked (Windows player/scanner releasing slowly):
            // keep it tracked for the bounded retry below instead of
            // orphaning a multi-GB file whose record is already gone.
            if (!fileGone || !partialGone) deferredOrphanFiles += uri to fileName
        }
        val deferred = deferredDeletionIds.toList()
        deferredDeletionIds.clear()
        if (deferred.isNotEmpty()) cancelDownloads(deferred)
        scheduleDeferredDeletionRetry()
    }

    /**
     * A delete that failed only because the file was still locked must
     * not wait for the next playback session to be retried. Bounded:
     * after [MaxDeferredDeletionRetries] the record stays with its
     * delete-failed error for a manual retry.
     */
    private fun scheduleDeferredDeletionRetry() {
        if (!hasDeferredDeletions() || playingDownloadIds.isNotEmpty()) {
            deferredDeletionRetries = 0
            return
        }
        if (deferredDeletionRetries >= MaxDeferredDeletionRetries) return
        deferredDeletionRetries += 1
        val attempt = deferredDeletionRetries
        scope.launch {
            delay(DeferredDeletionRetryDelayMs * attempt)
            if (hasLoaded && playingDownloadIds.isEmpty() && hasDeferredDeletions()) {
                onDownloadPlaybackEnded()
            }
        }
    }

    internal fun hasDeferredDeletions(): Boolean =
        deferredDeletionIds.isNotEmpty() || deferredOrphanFiles.isNotEmpty()

    // Monotonic per-start generation. Cancelling a handle is asynchronous, so
    // a stopped transfer's callbacks can arrive after the same download was
    // resumed; only callbacks from the current generation may mutate state
    // (a stale onPaused would otherwise pause the fresh transfer and drop
    // its handle).
    private val downloadGenerations = mutableMapOf<String, Long>()
    private var nextDownloadGeneration = 0L
    private var hasLoaded = false
    private var isObservingInputs = false
    private var nextDownloadOrdinal = 0L
    private val lastProgressPersistAt = mutableMapOf<String, Long>()

    fun ensureLoaded() {
        if (hasLoaded) return
        loadFromDisk()
        observeInputs()
    }

    /** Restarts queued downloads when limits or network transport allow them again. */
    private fun observeInputs() {
        if (isObservingInputs) return
        isObservingInputs = true
        var lastAllowMobile: Boolean? = null
        // Performance mode caps concurrency at 1 and playback caps/defers
        // transfers (see DownloadQueuePolicy), so toggling either must
        // re-evaluate the queue like a limit change does: entering playback
        // demotes excess running transfers to Queued, leaving it lets queued
        // transfers start again without waiting for a completion.
        // The download location is deliberately not observed: running
        // transfers keep the directory they started in, and queued ones pick
        // up the new location when they start.
        combine(
            DownloadsSettingsRepository.concurrencyLimits,
            DownloadsSettingsRepository.allowMobileDataDownloads,
            DownloadNetworkGuard.transportState,
            PerformanceSettingsRepository.effectiveEnabled,
            PlaybackWorkGate.playbackActive,
        ) { limits, allowMobile, _, performanceEnabled, playbackActive ->
            QueueInputs(limits, allowMobile, isDownloadNetworkAllowed(), performanceEnabled, playbackActive)
        }
            .distinctUntilChanged()
            .onEach { (_, allowMobile, networkAllowed, _, _) ->
                if (!hasLoaded) return@onEach
                // Running transfers keep the network rule they started with, so restart them when it
                // changes. Where a restart loses progress (iOS), only do so when the rule gets stricter.
                val ruleChanged = lastAllowMobile != null && lastAllowMobile != allowMobile
                val becameWifiOnly = lastAllowMobile == true && !allowMobile
                lastAllowMobile = allowMobile
                if (!networkAllowed || becameWifiOnly || (ruleChanged && DownloadsPlatformDownloader.restartKeepsProgress)) {
                    val runningIds = _uiState.value.items
                        .filter { it.status == DownloadStatus.Downloading }
                        .mapTo(mutableSetOf()) { it.id }
                    setStatus(runningIds, DownloadStatus.Queued)
                }
                // Enforce shrunken limits on already-running transfers, not
                // just on new starts. Only where a restart keeps progress:
                // elsewhere grandfathering beats losing downloaded bytes.
                if (DownloadsPlatformDownloader.restartKeepsProgress) {
                    val excessIds = DownloadQueuePolicy.current()
                        .excessDownloading(_uiState.value.items)
                        .mapTo(mutableSetOf()) { it.id }
                    setStatus(excessIds, DownloadStatus.Queued)
                }
                advanceDownloadQueue()
            }
            .launchIn(scope)
        AppForegroundMonitor.events()
            .onEach { visibility -> if (visibility == AppVisibility.Foreground && hasLoaded) advanceDownloadQueue() }
            .launchIn(scope)
    }

    fun onProfileChanged() {
        SmartDownloadsManager.clearLocalState()
        DownloadsSettingsRepository.onProfileChanged()
        // Transfers belong to the previous profile. Stop them without
        // persisting (storage now points at the new profile); their records
        // stay Downloading in the old profile and resume on return, and the
        // generation guard drops their late callbacks.
        cancelActiveHandles()
        loadFromDisk()
    }

    private fun cancelActiveHandles() {
        activeHandles.values.forEach(DownloadsTaskHandle::cancel)
        activeHandles.clear()
        downloadGenerations.clear()
        lastProgressPersistAt.clear()
    }

    fun markCompletedSeen() {
        _hasUnseenCompleted.value = false
    }

    /**
     * Resets in-memory state on sign-out, cancelling live transfers.
     * Must run BEFORE the platform storage wipe (a running transfer would
     * otherwise keep writing into the tree being deleted), and the wipe
     * must keep completed downloads: DownloadsStorage.clearUnfinishedDownloads
     * plus DownloadsPlatformDownloader.clearUnfinishedTransfers remove only
     * unfinished records/partials, matching Android/iOS.
     */
    fun clearLocalState() {
        cancelActiveHandles()
        playingDownloadIds.clear()
        deferredDeletionIds.clear()
        deferredOrphanFiles.clear()
        deferredDeletionRetries = 0
        hasLoaded = false
        // Settings (custom location, Smart auto-delete) must not survive
        // sign-out in memory (downloads-final2 N-S1).
        DownloadsSettingsRepository.clearLocalState()
        _hasUnseenCompleted.value = false
        OfflineMetadataRepository.clear()
        SmartDownloadsManager.clearLocalState()
        _uiState.value = DownloadsUiState()
        notifyLiveStatusPlatform()
    }

    fun getOfflineMetadata(showId: String): StoredOfflineMeta? {
        ensureLoaded()
        return OfflineMetadataRepository[showId]
    }

    fun findPlayableDownloadByVideoId(videoId: String?): DownloadItem? {
        ensureLoaded()
        val normalizedVideoId = videoId?.trim().orEmpty()
        if (normalizedVideoId.isBlank()) return null
        return _uiState.value.items.firstOrNull { item ->
            item.videoId == normalizedVideoId && item.hasPlayableLocalFile()
        }
    }

    fun findPlayableDownload(
        parentMetaId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
        videoId: String? = null,
    ): DownloadItem? {
        ensureLoaded()
        val items = _uiState.value.items
        val normalizedParentMetaId = parentMetaId.trim()

        findPlayableDownloadByVideoId(videoId)?.let { return it }

        return if (seasonNumber != null && episodeNumber != null) {
            items.firstOrNull { item ->
                item.parentMetaId == normalizedParentMetaId &&
                    item.seasonNumber == seasonNumber &&
                    item.episodeNumber == episodeNumber &&
                    item.hasPlayableLocalFile()
            }
        } else {
            items.firstOrNull { item ->
                item.parentMetaId == normalizedParentMetaId &&
                    item.seasonNumber == null &&
                    item.episodeNumber == null &&
                    item.hasPlayableLocalFile()
            }
        }
    }

    fun playableLocalFileUri(item: DownloadItem): String? {
        ensureLoaded()
        if (item.status != DownloadStatus.Completed) return null
        val resolvedUri = DownloadsPlatformDownloader.resolveLocalFileUri(
            localFileUri = item.localFileUri,
            destinationFileName = item.fileName,
        ) ?: return null

        if (resolvedUri != item.localFileUri) {
            mutateItem(item.id) { current ->
                if (current.fileName == item.fileName) {
                    current.copy(
                        localFileUri = resolvedUri,
                        updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                    )
                } else {
                    current
                }
            }
        }

        return resolvedUri
    }

    fun enqueueFromStream(
        contentType: String,
        videoId: String,
        parentMetaId: String,
        parentMetaType: String,
        title: String,
        logo: String?,
        poster: String?,
        background: String?,
        seasonNumber: Int?,
        episodeNumber: Int?,
        episodeTitle: String?,
        episodeThumbnail: String?,
        stream: StreamItem,
        episodeOverview: String? = null,
        showMeta: MetaDetails? = null,
    ): DownloadEnqueueResult {
        ensureLoaded()

        val directUrl = stream.playableDirectUrl
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val torrentSource = if (directUrl == null) {
            val infoHash = stream.p2pInfoHash ?: return DownloadEnqueueResult.MissingUrl
            if (!P2pSettingsRepository.isVisible) {
                return DownloadEnqueueResult.UnsupportedFormat
            }
            P2pSettingsRepository.ensureLoaded()
            if (!P2pSettingsRepository.uiState.value.p2pEnabled) {
                return DownloadEnqueueResult.P2pDisabled
            }
            DownloadTorrentSource(
                infoHash = infoHash,
                fileIdx = stream.p2pFileIdx,
                filename = stream.behaviorHints.filename,
                trackers = stream.p2pTrackers,
            )
        } else {
            null
        }
        val sourceUrl = directUrl
            ?: torrentSource?.let { buildP2pMagnetUri(it.infoHash, it.trackers) }
            ?: return DownloadEnqueueResult.MissingUrl

        // A ClearKey file would be stored encrypted, with no keys to play it back.
        if ((torrentSource == null && !sourceUrl.isSupportedDownloadUrl()) || stream.behaviorHints.clearKeys != null) {
            return DownloadEnqueueResult.UnsupportedFormat
        }

        val now = DownloadsClock.nowEpochMs()
        val logicalKey = buildLogicalKey(
            parentMetaId = parentMetaId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )

        updateOfflineMetadata(
            meta = showMeta,
            parentMetaId = parentMetaId,
            parentMetaType = parentMetaType,
            title = title,
            logo = logo,
            poster = poster,
            background = background,
            videoId = videoId,
            episodeTitle = episodeTitle,
            episodeThumbnail = episodeThumbnail,
            episodeOverview = episodeOverview,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )
        val resolvedEpisodeThumbnail = episodeThumbnail ?: showMeta?.videos
            ?.firstOrNull { it.season == seasonNumber && it.episode == episodeNumber }
            ?.thumbnail

        val replacement = prepareReplacement(logicalKey)
        val replacedExisting = replacement.hadExisting
        val currentItems = _uiState.value.items.toMutableList()
        replacement.removeItemId?.let { removeId ->
            currentItems.removeAll { item -> item.id == removeId }
        }
        val downloadId = nextDownloadId(now)
        val fileName = buildFileName(
            title = title,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = episodeTitle,
            fallbackTitle = stream.streamLabel,
            sourceUrl = sourceUrl,
            sourceFileName = stream.behaviorHints.filename,
            downloadId = downloadId,
        )

        val queuedItem = DownloadItem(
            id = downloadId,
            contentType = contentType,
            parentMetaId = parentMetaId,
            parentMetaType = parentMetaType,
            videoId = videoId,
            title = title,
            logo = logo,
            poster = poster,
            background = background,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = episodeTitle,
            episodeThumbnail = resolvedEpisodeThumbnail,
            streamTitle = stream.streamLabel,
            streamSubtitle = stream.streamSubtitle,
            providerName = stream.addonName,
            providerAddonId = stream.addonId,
            bingeGroup = stream.behaviorHints.bingeGroup?.trim()?.takeIf { it.isNotEmpty() },
            sourceUrl = sourceUrl,
            sourceHeaders = sanitizeRequestHeaders(stream.behaviorHints.proxyHeaders?.request),
            sourceResponseHeaders = sanitizeResponseHeaders(stream.behaviorHints.proxyHeaders?.response),
            torrentSource = torrentSource,
            subtitleRequests = addonSubtitleRequests(
                type = contentType,
                videoId = videoId,
                extras = SubtitleRequestExtras.from(stream.behaviorHints, sourceUrl),
            ),
            sourceSubtitles = stream.externalSubtitles,
            localFileUri = null,
            fileName = fileName,
            status = DownloadStatus.Queued,
            downloadedBytes = 0L,
            totalBytes = null,
            errorMessage = null,
            replacesDownloadId = replacement.replacesDownloadId,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
        )
        currentItems.add(0, queuedItem)
        publish(currentItems)
        persist()
        advanceDownloadQueue()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: queuedItem

        return if (item.status == DownloadStatus.Queued) {
            DownloadEnqueueResult.Queued
        } else if (replacedExisting) {
            DownloadEnqueueResult.Replaced
        } else {
            DownloadEnqueueResult.Started
        }
    }

    private fun updateOfflineMetadata(
        meta: MetaDetails?, parentMetaId: String, parentMetaType: String, title: String,
        logo: String?, poster: String?, background: String?, videoId: String, episodeTitle: String?,
        episodeThumbnail: String?, episodeOverview: String?, seasonNumber: Int?, episodeNumber: Int?,
    ) {
        if (meta != null) {
            OfflineMetadataRepository.merge(meta)
        } else {
            OfflineMetadataRepository.recordBasic(
                showId = parentMetaId, type = parentMetaType, title = title, logo = logo,
                poster = poster, background = background,
                episode = if (seasonNumber != null && episodeNumber != null) StoredDownloadedVideoMeta(
                    id = videoId, title = episodeTitle.orEmpty(), thumbnail = episodeThumbnail,
                    season = seasonNumber, episode = episodeNumber, overview = episodeOverview,
                ) else null,
            )
        }
    }

    private data class ReplacementPlan(
        val hadExisting: Boolean,
        val removeItemId: String?,
        val replacesDownloadId: String?,
    )

    /**
     * Prepares enqueueing a download for a title that may already have
     * one (downloads-final2 M5). A completed download is NOT deleted
     * here: it stays playable, linked from the new item via
     * [DownloadItem.replacesDownloadId], and is removed only when the
     * replacement succeeds — a failed/cancelled replacement used to
     * destroy the only copy. An unfinished download is cancelled and
     * its partial dropped as before, carrying any replaces-link it
     * held over to the new item.
     */
    private fun prepareReplacement(logicalKey: String): ReplacementPlan {
        val items = _uiState.value.items
        val existing = items.firstOrNull { it.logicalContentKey == logicalKey }
            ?: return ReplacementPlan(hadExisting = false, removeItemId = null, replacesDownloadId = null)
        if (existing.status == DownloadStatus.Completed) {
            return ReplacementPlan(
                hadExisting = true,
                removeItemId = null,
                replacesDownloadId = existing.id,
            )
        }
        // The completed copy this unfinished download was replacing (or
        // a legacy completed duplicate) must survive this enqueue too.
        val completedToKeep = items.firstOrNull { candidate ->
            candidate.id == existing.replacesDownloadId &&
                candidate.status == DownloadStatus.Completed
        } ?: items.firstOrNull { candidate ->
            candidate.id != existing.id &&
                candidate.logicalContentKey == logicalKey &&
                candidate.status == DownloadStatus.Completed
        }
        dropHandle(existing.id)?.cancel()
        val uri = existing.localFileUri
        if (existing.id in playingDownloadIds) {
            deferredOrphanFiles += uri to existing.fileName
        } else {
            val fileGone = uri == null || DownloadsPlatformDownloader.removeFile(uri)
            val partialGone = DownloadsPlatformDownloader.removePartialFile(existing.fileName)
            if (!fileGone || !partialGone) {
                deferredOrphanFiles += uri to existing.fileName
            }
        }
        return ReplacementPlan(
            hadExisting = true,
            removeItemId = existing.id,
            replacesDownloadId = completedToKeep?.id,
        )
    }

    /**
     * Removes the completed download a successful replacement superseded.
     * Runs only after the new file is in place; a still-playing old file
     * is deferred like other deletions instead of orphaned.
     */
    private fun removeReplacedDownload(replacedId: String, keepId: String) {
        if (replacedId == keepId) return
        val old = _uiState.value.items.firstOrNull { it.id == replacedId } ?: return
        val uri = playableLocalFileUri(old) ?: old.localFileUri
        if (old.id in playingDownloadIds) {
            deferredOrphanFiles += uri to old.fileName
        } else {
            val fileGone = uri == null || DownloadsPlatformDownloader.removeFile(uri)
            val partialGone = DownloadsPlatformDownloader.removePartialFile(old.fileName)
            if (!fileGone || !partialGone) {
                deferredOrphanFiles += uri to old.fileName
            }
        }
        publish(_uiState.value.items.filterNot { it.id == replacedId })
        persist()
    }

    /** Starts queued downloads until the concurrency limits or network policy stop it. */
    fun advanceDownloadQueue() {
        ensureLoaded()
        val policy = DownloadQueuePolicy.current()
        val items = _uiState.value.items.toMutableList()
        val started = mutableListOf<DownloadItem>()
        while (true) {
            val next = policy.nextToStart(items) ?: break
            val replacement = next.copy(status = DownloadStatus.Downloading, updatedAtEpochMs = DownloadsClock.nowEpochMs(), errorMessage = null)
            val index = items.indexOfFirst { it.id == next.id }
            if (index < 0) break
            items[index] = replacement
            started += replacement
        }
        if (started.isNotEmpty()) {
            publish(items)
            persist()
            started.forEach(::startDownload)
        }
    }

    fun pauseDownload(downloadId: String) {
        pauseDownloads(listOf(downloadId))
    }

    fun pauseActiveDownloads() {
        pauseActiveDownloadsMatching { true }
    }

    /** Pauses the download if it is running or queued; otherwise resumes or retries it. */
    fun togglePause(downloadId: String) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        if (item.isActive) pauseDownload(downloadId) else resumeDownload(downloadId)
    }

    /** Pauses every active episode of [showId], or resumes them all when none is active. */
    fun toggleShowPause(showId: String) {
        val isAnyActive = _uiState.value.items.any { it.parentMetaId == showId && it.isActive }
        if (isAnyActive) pauseActiveDownloadsMatching { it.parentMetaId == showId } else resumeOrRetrySeriesDownloads(showId)
    }

    /** Pauses every matching active item in one update before advancing the queue. */
    private fun pauseActiveDownloadsMatching(predicate: (DownloadItem) -> Boolean) {
        ensureLoaded()
        val current = _uiState.value.items
        val targets = current.filter { it.isActive && predicate(it) }
        if (targets.isEmpty()) return
        val ids = targets.mapTo(mutableSetOf()) { it.id }
        setStatus(ids, DownloadStatus.Paused)
        advanceDownloadQueue()
    }

    private fun setStatus(ids: Set<String>, status: DownloadStatus) {
        if (ids.isEmpty()) return
        val current = _uiState.value.items
        ids.forEach { dropHandle(it)?.cancel() }
        val now = DownloadsClock.nowEpochMs()
        publish(current.map { item ->
            if (item.id in ids) item.copy(status = status, updatedAtEpochMs = now, errorMessage = null) else item
        })
        persist()
    }

    /** Resumes paused episodes of [seriesId] and retries its failed ones. */
    private fun resumeOrRetrySeriesDownloads(seriesId: String) {
        ensureLoaded()
        _uiState.value.items
            .filter { it.parentMetaId == seriesId && it.isResumable }
            .map { it.id }
            .let(::resumeDownloads)
    }

    /** Resumes every paused download and retries every failed one. */
    fun resumeOrRetryAllDownloads() {
        ensureLoaded()
        _uiState.value.items
            .filter { it.isResumable }
            .map { it.id }
            .let(::resumeDownloads)
    }

    fun resumePausedDownloads() {
        ensureLoaded()
        _uiState.value.items
            .filter { it.status == DownloadStatus.Paused }
            .map { it.id }
            .forEach(::resumeDownload)
    }

    fun resumeDownload(downloadId: String) {
        resumeDownloads(listOf(downloadId))
    }

    // Failed downloads currently re-resolving a fresh source URL, so a
    // second retry tap does not start a duplicate addon search.
    private val reResolvingDownloadIds = mutableSetOf<String>()

    /**
     * Requeues paused and failed downloads; the queue starts items in
     * persisted creation order. A failed direct download first
     * re-resolves its source (downloads-final2 M8): signed URLs expire
     * (401/403/410), and requeueing the stored URL failed forever.
     * The fresh stream must match the original provider and
     * binge-group/label (see [rankedReResolveCandidates]); when no
     * confident match is found the stored URL is retried as before.
     * Paused downloads requeue immediately — their URL usually still
     * works and resume must not wait on an addon search.
     */
    fun resumeDownloads(ids: Collection<String>) {
        ensureLoaded()
        val current = _uiState.value.items
        val itemsById = current.associateBy { it.id }
        val toResume = ids.distinct().mapNotNull { itemsById[it] }.filter { it.isResumable }
        if (toResume.isEmpty()) return

        val (failedDirect, immediate) = toResume.partition { item ->
            item.status == DownloadStatus.Failed && item.torrentSource == null
        }
        if (immediate.isNotEmpty()) {
            queueResumedDownloads(immediate, freshStreams = emptyMap())
        }
        val toReResolve = failedDirect.filter { reResolvingDownloadIds.add(it.id) }
        if (toReResolve.isEmpty()) return
        scope.launch {
            try {
                // Sequential: retry-all must not fan out one addon
                // search per failed episode on low-end hardware.
                for (item in toReResolve) {
                    val fresh = try {
                        withContext(Dispatchers.Default) { reResolveFreshStream(item) }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Throwable) {
                        null
                    }
                    // The item may have been deleted, replaced, or
                    // belong to a previous profile by now; only queue
                    // the exact failed record we re-resolved for.
                    val stillFailed = _uiState.value.items
                        .firstOrNull { it.id == item.id }
                        ?.let { it.status == DownloadStatus.Failed && it.sourceUrl == item.sourceUrl }
                        ?: false
                    if (stillFailed) {
                        queueResumedDownloads(
                            listOf(item),
                            freshStreams = fresh?.let { mapOf(item.id to it) }.orEmpty(),
                        )
                    }
                }
            } finally {
                toReResolve.forEach { reResolvingDownloadIds.remove(it.id) }
            }
        }
    }

    private fun queueResumedDownloads(
        items: List<DownloadItem>,
        freshStreams: Map<String, StreamItem>,
    ) {
        val now = DownloadsClock.nowEpochMs()
        val resetById = items.associate { item ->
            val fresh = freshStreams[item.id]
            val freshUrl = fresh?.playableDirectUrl?.trim()?.takeIf { it.isNotBlank() }
            item.id to item.copy(
                status = DownloadStatus.Queued,
                errorMessage = null,
                localFileUri = null,
                sourceUrl = freshUrl ?: item.sourceUrl,
                sourceHeaders = if (fresh != null && freshUrl != null) {
                    sanitizeRequestHeaders(fresh.behaviorHints.proxyHeaders?.request)
                } else {
                    item.sourceHeaders
                },
                sourceResponseHeaders = if (fresh != null && freshUrl != null) {
                    sanitizeResponseHeaders(fresh.behaviorHints.proxyHeaders?.response)
                } else {
                    item.sourceResponseHeaders
                },
                sourceSubtitles = fresh?.externalSubtitles
                    ?.takeIf { it.isNotEmpty() } ?: item.sourceSubtitles,
                updatedAtEpochMs = now,
            )
        }
        publish(_uiState.value.items.map { resetById[it.id] ?: it })
        persist()
        advanceDownloadQueue()
    }

    /** Fresh stream for a failed download, or null to retry the stored URL. */
    private suspend fun reResolveFreshStream(item: DownloadItem): StreamItem? {
        val streams = DownloadStreamSourceLoader.loadStreams(
            type = item.parentMetaType,
            videoId = item.videoId,
            season = item.seasonNumber,
            episode = item.episodeNumber,
            embeddedStreams = emptyList(),
            timeoutMs = ReResolveSourceTimeoutMs,
            includeUsenet = false,
            parentMetaId = item.parentMetaId,
        )
        for (candidate in rankedReResolveCandidates(item, streams)) {
            if (isDownloadableDirectUrl(candidate.playableDirectUrl)) return candidate
            if (DirectDebridPlaybackResolver.shouldResolveToPlayableStream(candidate)) {
                val resolved = DirectDebridPlaybackResolver.resolveToPlayableStream(
                    stream = candidate,
                    season = item.seasonNumber,
                    episode = item.episodeNumber,
                )
                val stream = (resolved as? DirectDebridPlayableResult.Success)?.stream
                if (stream != null && isDownloadableDirectUrl(stream.playableDirectUrl)) {
                    return stream
                }
            }
        }
        return null
    }

    fun pauseDownloads(downloadIds: Collection<String>) {
        pauseActiveDownloadsMatching { it.id in downloadIds }
    }

    internal fun reattachBackgroundDownload(downloadId: String) {
        if (!hasLoaded) return
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        dropHandle(downloadId)?.cancel()
        val restored = DownloadsPlatformDownloader.restoreItem(item)
        replaceItem(restored)
        persist()
        if (restored.status == DownloadStatus.Downloading) startDownload(restored)
    }

    fun cancelDownload(downloadId: String) {
        cancelDownloads(listOf(downloadId))
    }

    fun cancelDownloads(downloadIds: Collection<String>) {
        ensureLoaded()
        val ids = downloadIds.toSet()
        val current = _uiState.value.items
        val targets = current.filter { it.id in ids }
        if (targets.isEmpty()) return
        val deletedIds = mutableSetOf<String>()
        val failedIds = mutableSetOf<String>()
        targets.forEach { item ->
            if (item.id in playingDownloadIds) {
                // Still open in the player (manual delete while playing, or
                // Smart auto-delete flushed before release on exit): defer
                // until playback ends instead of orphaning the file.
                deferredDeletionIds += item.id
                return@forEach
            }
            dropHandle(item.id)?.cancel()
            val uri = DownloadsPlatformDownloader.resolveLocalFileUri(item.localFileUri, item.fileName)
                ?: item.localFileUri
            val fileGone = uri == null || DownloadsPlatformDownloader.removeFile(uri)
            val partialGone = DownloadsPlatformDownloader.removePartialFile(item.fileName)
            if (fileGone && partialGone) {
                deletedIds += item.id
                deferredDeletionIds -= item.id
            } else {
                // Locked (Windows player/scanner) or outside the download
                // dirs: keep the record so the file stays tracked and the
                // delete can be retried, instead of claiming success.
                failedIds += item.id
                deferredDeletionIds += item.id
            }
        }
        val remainingItems = current
            .filterNot { it.id in deletedIds }
            .map { item ->
                if (item.id in failedIds) {
                    item.copy(
                        errorMessage = runBlocking { getString(Res.string.downloads_delete_failed_retry) },
                        updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                    )
                } else {
                    item
                }
            }
        targets.filter { it.id in deletedIds }.map { it.parentMetaId }.distinct()
            .forEach { parentId ->
                if (remainingItems.none { it.parentMetaId == parentId }) {
                    OfflineMetadataRepository.remove(parentId)
                }
            }
        val wasDownloading = targets.any {
            it.id in deletedIds && it.status == DownloadStatus.Downloading
        }
        publish(remainingItems)
        persist()
        if (wasDownloading) {
            advanceDownloadQueue()
        }
    }

    private fun loadFromDisk() {
        OfflineMetadataRepository.reload()
        _hasUnseenCompleted.value = false
        hasLoaded = true
        val payload = DownloadsStorage.loadPayload().orEmpty().trim()
        if (payload.isEmpty()) {
            OfflineMetadataRepository.ensureLoaded()
            _uiState.value = DownloadsUiState()
            OfflineMetadataRepository.setDownloads(emptyList())
            notifyLiveStatusPlatform()
            return
        }

        val decoded = DownloadsCodec.decodePayload(payload)
        OfflineMetadataRepository.migrateLegacy(decoded.showMetadata)

        var shouldPersistNormalized = false
        val normalized = decoded.items
            .map { item ->
                val statusNormalized = DownloadsPlatformDownloader.restoreItem(item)

                val localUriNormalized = normalizeCompletedLocalFileUri(statusNormalized)
                if (localUriNormalized != item) {
                    shouldPersistNormalized = true
                }
                localUriNormalized
            }

        // Keep the oldest downloads running (queue order, not list order,
        // which is newest-first) up to the current limits -- performance
        // mode keeps exactly one -- and queue the rest for resume from
        // their partial files when a slot frees.
        val excessIds = DownloadQueuePolicy.current()
            .excessDownloading(normalized)
            .mapTo(mutableSetOf()) { it.id }
        val queuedNormalized = normalized.map { item ->
            if (item.id in excessIds) {
                shouldPersistNormalized = true
                DownloadsPlatformDownloader.pauseRestoredItem(item)
                item.copy(status = DownloadStatus.Queued)
            } else {
                item
            }
        }

        _uiState.value = DownloadsUiState(queuedNormalized)
        OfflineMetadataRepository.setDownloads(queuedNormalized)
        notifyLiveStatusPlatform()
        if (shouldPersistNormalized) {
            persist()
        }
        queuedNormalized
            .filter { it.status == DownloadStatus.Downloading && it.id !in activeHandles }
            .forEach(::startDownload)
        advanceDownloadQueue()
    }

    private fun startDownload(item: DownloadItem) {
        val request = DownloadPlatformRequest(item)
        val generation = ++nextDownloadGeneration
        downloadGenerations[item.id] = generation
        fun isCurrentGeneration() = downloadGenerations[item.id] == generation

        val handle = DownloadsPlatformDownloader.start(
            request = request,
            onProgress = { downloadedBytes, totalBytes ->
                scope.launch {
                    if (!isCurrentGeneration()) return@launch
                    mutateItem(item.id) { current ->
                        if (current.status != DownloadStatus.Downloading) {
                            current
                        } else {
                            current.copy(
                                downloadedBytes = downloadedBytes.coerceAtLeast(0L),
                                totalBytes = totalBytes?.takeIf { it > 0L },
                                updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                                errorMessage = null,
                            )
                        }
                    }
                }
            },
            onSuccess = { localFileUri, totalBytes ->
                scope.launch {
                    if (!isCurrentGeneration()) return@launch
                    dropHandle(item.id)
                    mutateItem(item.id) { current ->
                        if (current.status != DownloadStatus.Downloading) return@mutateItem current
                        current.copy(
                            status = DownloadStatus.Completed,
                            localFileUri = localFileUri,
                            downloadedBytes = if (totalBytes != null && totalBytes > 0L) {
                                totalBytes
                            } else {
                                current.downloadedBytes
                            },
                            totalBytes = totalBytes?.takeIf { it > 0L } ?: current.totalBytes,
                            errorMessage = null,
                            replacesDownloadId = null,
                            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                        )
                    }
                    // Only now that the replacement file is in place
                    // may the superseded completed copy go (M5).
                    val completed = _uiState.value.items
                        .firstOrNull { it.id == item.id }
                        ?.status == DownloadStatus.Completed
                    if (completed) {
                        item.replacesDownloadId?.let { replacedId ->
                            removeReplacedDownload(replacedId, keepId = item.id)
                        }
                    }
                    advanceDownloadQueue()
                }
            },
            onFailure = { message ->
                scope.launch {
                    if (!isCurrentGeneration()) return@launch
                    dropHandle(item.id)
                    mutateItem(item.id) { current ->
                        if (current.status != DownloadStatus.Downloading) {
                            current
                        } else {
                            current.copy(
                                status = DownloadStatus.Failed,
                                errorMessage = message.ifBlank { runBlocking { getString(Res.string.download_failed) } },
                                updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                            )
                        }
                    }
                    advanceDownloadQueue()
                }
            },
            onPaused = {
                scope.launch {
                    if (!isCurrentGeneration()) return@launch
                    dropHandle(item.id)
                    mutateItem(item.id) { current ->
                        if (current.status != DownloadStatus.Downloading) return@mutateItem current
                        current.copy(status = DownloadStatus.Paused, errorMessage = null)
                    }
                    advanceDownloadQueue()
                }
            },
            onQueued = {
                scope.launch {
                    if (!isCurrentGeneration()) return@launch
                    dropHandle(item.id)
                    mutateItem(item.id) { current ->
                        if (current.status == DownloadStatus.Downloading) current.copy(status = DownloadStatus.Queued, errorMessage = null) else current
                    }
                }
            },
        )

        // A platform may report a terminal state synchronously from start();
        // its callback already dropped this generation, so don't resurrect a
        // dead handle over it.
        if (isCurrentGeneration()) {
            activeHandles[item.id] = handle
        } else {
            handle.cancel()
        }
    }

    private fun mutateItem(downloadId: String, transform: (DownloadItem) -> DownloadItem) {
        var changed = false
        val updated = _uiState.value.items.map { item ->
            if (item.id == downloadId) {
                changed = true
                transform(item)
            } else {
                item
            }
        }

        if (changed) {
            publish(updated)
            val item = updated.firstOrNull { it.id == downloadId }
            when {
                item == null || item.status != DownloadStatus.Downloading -> persist()
                shouldPersistProgress(item) -> persistProgressCoalesced(updated)
            }
        }
    }

    /** Forgets a transfer's handle and its progress-save timestamp. */
    private fun dropHandle(downloadId: String): DownloadsTaskHandle? {
        lastProgressPersistAt.remove(downloadId)
        downloadGenerations.remove(downloadId)
        return activeHandles.remove(downloadId)
    }

    private fun shouldPersistProgress(item: DownloadItem): Boolean {
        val now = DownloadsClock.nowEpochMs()
        val previous = lastProgressPersistAt[item.id] ?: 0L
        val intervalMs = downloadProgressPersistIntervalMs(
            playbackActive = PlaybackWorkGate.isPlaybackActive,
            performanceMode = PlaybackWorkGate.isPerformanceMode,
        )
        if (now - previous < intervalMs) return false
        lastProgressPersistAt[item.id] = now
        return true
    }

    private fun replaceItem(item: DownloadItem) {
        val updated = _uiState.value.items.map { existing ->
            if (existing.id == item.id) item else existing
        }
        publish(updated)
    }

    private fun publish(items: List<DownloadItem>) {
        val previousStatuses = _uiState.value.items.associate { it.id to it.status }
        if (items.any { it.status == DownloadStatus.Completed && previousStatuses[it.id].let { status -> status != null && status != DownloadStatus.Completed } }) {
            _hasUnseenCompleted.value = true
        }
        _uiState.value = DownloadsUiState(
            items = items,
        )
        OfflineMetadataRepository.setDownloads(items)
        notifyLiveStatusPlatform()
    }

    private fun notifyLiveStatusPlatform() {
        runCatching {
            DownloadsLiveStatusPlatform.onItemsChanged(_uiState.value.items)
        }
    }

    private fun persist() {
        val items = _uiState.value.items
        synchronized(persistLock) {
            persistGeneration += 1
            pendingProgressPersist = null
            DownloadsStorage.savePayload(DownloadsCodec.encodePayload(items))
        }
    }

    /** Latest-snapshot-wins async persist for download progress ticks. */
    private fun persistProgressCoalesced(items: List<DownloadItem>) {
        val shouldLaunch = synchronized(persistLock) {
            persistGeneration += 1
            pendingProgressPersist = persistGeneration to items
            progressPersistJob?.isActive != true
        }
        if (!shouldLaunch) return
        val job = persistScope.launch {
            while (true) {
                val pending = synchronized(persistLock) {
                    pendingProgressPersist.also { pendingProgressPersist = null }
                } ?: break
                val payload = DownloadsCodec.encodePayload(pending.second)
                synchronized(persistLock) {
                    // A newer persist (sync or async) supersedes this one.
                    if (pending.first == persistGeneration) {
                        DownloadsStorage.savePayload(payload)
                    }
                }
            }
        }
        synchronized(persistLock) {
            // The job may already have drained and finished; only track it
            // while active so the next tick launches a fresh one.
            progressPersistJob = job.takeIf { it.isActive }
        }
        // A tick that landed between the drain loop's last check and job
        // completion saw an active job and did not launch; pick it up here
        // instead of stranding it until the next progress tick.
        job.invokeOnCompletion {
            val stranded = synchronized(persistLock) { pendingProgressPersist }
            if (stranded != null) persistProgressCoalesced(stranded.second)
        }
    }

    private fun nextDownloadId(nowEpochMs: Long): String {
        nextDownloadOrdinal += 1L
        return buildString {
            append(nowEpochMs.toString(36))
            append('_')
            append(nextDownloadOrdinal.toString(36))
        }
    }

    private fun normalizeCompletedLocalFileUri(item: DownloadItem): DownloadItem {
        if (item.status != DownloadStatus.Completed) return item
        val resolvedUri = DownloadsPlatformDownloader.resolveLocalFileUri(
            localFileUri = item.localFileUri,
            destinationFileName = item.fileName,
        ) ?: return item
        return if (resolvedUri != item.localFileUri) {
            item.copy(localFileUri = resolvedUri)
        } else {
            item
        }
    }
}

private const val ReResolveSourceTimeoutMs = 30_000L

/**
 * Streams that confidently are the same source a failed download came
 * from, best match first (M8 re-resolve). Strict on purpose: silently
 * swapping to a different quality/language encode would also invalidate
 * the partial file. Requires the same provider (addon id, or name for
 * legacy records) plus a binge-group or stream-label match.
 */
internal fun rankedReResolveCandidates(
    item: DownloadItem,
    streams: List<StreamItem>,
): List<StreamItem> =
    streams
        .filter { stream ->
            stream.behaviorHints.clearKeys == null &&
                (isDownloadableDirectUrl(stream.playableDirectUrl) || stream.clientResolve != null)
        }
        .mapNotNull { stream ->
            val sameAddon = item.providerAddonId != null && stream.addonId == item.providerAddonId
            val sameProviderName = stream.addonName == item.providerName
            if (!sameAddon && !sameProviderName) return@mapNotNull null
            val sameBingeGroup = item.bingeGroup != null &&
                stream.behaviorHints.bingeGroup?.trim()?.takeIf { it.isNotEmpty() } == item.bingeGroup
            val sameLabel = stream.streamLabel == item.streamTitle
            if (!sameBingeGroup && !sameLabel) return@mapNotNull null
            val score = (if (sameAddon) 4 else 0) +
                (if (sameBingeGroup) 3 else 0) +
                (if (sameLabel) 2 else 0) +
                (if (sameProviderName) 1 else 0)
            stream to score
        }
        .sortedByDescending { it.second }
        .map { it.first }

internal fun DownloadItem.hasPlayableLocalFile(): Boolean =
    status == DownloadStatus.Completed &&
        DownloadsPlatformDownloader.resolveLocalFileUri(
            localFileUri = localFileUri,
            destinationFileName = fileName,
        ) != null

private data class QueueInputs(
    val limits: Map<DownloadConcurrencyLimit, Int>,
    val allowMobile: Boolean,
    val networkAllowed: Boolean,
    val performanceEnabled: Boolean,
    val playbackActive: Boolean,
)

@Serializable
internal data class StoredDownloadsPayload(
    val items: List<DownloadItem> = emptyList(),
    val showMetadata: Map<String, StoredOfflineMeta> = emptyMap(),
)

@Serializable
private data class StoredDownloadItemsPayload(val items: List<DownloadItem> = emptyList())

internal object DownloadsCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun decodePayload(payload: String): StoredDownloadsPayload = runCatching {
        val root = json.parseToJsonElement(payload) as? kotlinx.serialization.json.JsonObject
            ?: return StoredDownloadsPayload()
        val seenIds = mutableSetOf<String>()
        val seenLogicalKeys = mutableSetOf<String>()
        val seenFileNames = mutableSetOf<String>()
        val items = (root["items"] as? kotlinx.serialization.json.JsonArray).orEmpty()
            .mapNotNull { element -> runCatching { json.decodeFromJsonElement<DownloadItem>(element) }.getOrNull() }
            // Duplicate ids/logical keys (tampered or double-written
            // payload) made replace/cancel act on every match and the
            // queue start the same file twice; keep the first (newest).
            // One exception: the completed copy a kept download is
            // replacing shares its logical key legitimately until the
            // replacement succeeds (M5), so it must survive a restart.
            .let { decoded ->
                val kept = mutableListOf<DownloadItem>()
                for (item in decoded) {
                    if (!seenIds.add(item.id)) continue
                    val isReplacedCopy = kept.any { it.replacesDownloadId == item.id }
                    if (seenLogicalKeys.add(item.logicalContentKey) || isReplacedCopy) {
                        kept += item
                    }
                }
                kept
            }
            .map { item ->
                // Stored names are a trust boundary: a tampered/restored
                // payload must not smuggle a path traversal into the
                // platform layer's file operations.
                var safeName = sanitizedStoredDownloadFileName(item.fileName, item.id)
                if (!seenFileNames.add(safeName)) {
                    // Two records sharing one file name would delete/
                    // resume each other's bytes; disambiguate the later.
                    val dot = safeName.lastIndexOf('.')
                    safeName = if (dot > 0) {
                        safeName.substring(0, dot) + "_" + item.id + safeName.substring(dot)
                    } else {
                        safeName + "_" + item.id
                    }
                    seenFileNames.add(safeName)
                }
                if (safeName == item.fileName) item else item.copy(fileName = safeName)
            }
        val metadata = runCatching {
            root["showMetadata"]?.let { json.decodeFromJsonElement<Map<String, StoredOfflineMeta>>(it) }.orEmpty()
        }.getOrDefault(emptyMap())
        StoredDownloadsPayload(items = items, showMetadata = metadata)
    }.getOrDefault(StoredDownloadsPayload())

    /** True when [payload] parses as a downloads payload object. */
    fun isDecodable(payload: String): Boolean = runCatching {
        json.parseToJsonElement(payload) is kotlinx.serialization.json.JsonObject
    }.getOrDefault(false)

    fun encodePayload(items: Collection<DownloadItem>): String =
        json.encodeToString(StoredDownloadItemsPayload(items = items.toList()))
}


/**
 * Reduces a stored file name to a bare name: any directory components
 * (either separator, drive or UNC prefix) are stripped, and a name that
 * leaves nothing usable falls back to a generated one.
 */
internal fun sanitizedStoredDownloadFileName(fileName: String, downloadId: String): String {
    val bare = fileName
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .substringAfterLast(':')
        .trim()
    // Reject names the platform layer would refuse or Windows would
    // alias (trailing dot/space, reserved device names, our own
    // .part/.part.meta suffixes): such a record was undeletable forever.
    val reserved = bare.substringBefore('.').uppercase() in WindowsReservedNames
    if (bare.isNotBlank() && bare != "." && bare != ".." && '\u0000' !in bare &&
        !bare.endsWith(".") && !bare.endsWith(".part", ignoreCase = true) &&
        !bare.endsWith(".part.meta", ignoreCase = true) && !reserved
    ) {
        return bare
    }
    val safeId = downloadId.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        .ifBlank { "item" }
    return "download_$safeId.mp4"
}

private fun sanitizeRequestHeaders(headers: Map<String, String>?): Map<String, String> =
    headers
        .orEmpty()
        .mapNotNull { (key, value) ->
            val normalizedKey = key.trim()
            val normalizedValue = value.trim()
            if (
                normalizedKey.isBlank() ||
                normalizedValue.isBlank() ||
                // Hop-by-hop / framing headers and CR/LF must never reach
                // the HTTP client: Host/Content-Length/Connection from a
                // stream's proxy headers broke or smuggled the request,
                // and an illegal header failed the whole download.
                normalizedKey.any { it <= ' ' || it == ':' } ||
                normalizedValue.any { it == '\r' || it == '\n' || it == '\u0000' } ||
                normalizedKey.lowercase() in BlockedRequestHeaders
            ) {
                null
            } else {
                normalizedKey to normalizedValue
            }
        }
        .toMap()

private fun sanitizeResponseHeaders(headers: Map<String, String>?): Map<String, String> =
    headers
        .orEmpty()
        .mapNotNull { (key, value) ->
            val normalizedKey = key.trim()
            val normalizedValue = value.trim()
            if (normalizedKey.isBlank() || normalizedValue.isBlank()) {
                null
            } else {
                normalizedKey to normalizedValue
            }
        }
        .toMap()

internal fun buildLogicalKey(
    parentMetaId: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
): String = if (seasonNumber != null && episodeNumber != null) {
    "${parentMetaId.trim()}|$seasonNumber|$episodeNumber"
} else {
    "${parentMetaId.trim()}|movie"
}

private fun buildFileName(
    title: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
    fallbackTitle: String,
    sourceUrl: String,
    sourceFileName: String?,
    downloadId: String,
): String {
    val baseTitle = if (seasonNumber != null && episodeNumber != null) {
        buildString {
            append(title)
            append(" S")
            append(seasonNumber.toString().padStart(2, '0'))
            append('E')
            append(episodeNumber.toString().padStart(2, '0'))
            if (!episodeTitle.isNullOrBlank()) {
                append(' ')
                append(episodeTitle)
            }
        }
    } else {
        title.ifBlank { fallbackTitle }
    }

    val extension = sourceUrl.fileExtensionFromUrl()
        ?: sourceFileName?.fileExtensionFromUrl()
        ?: "mp4"
    return buildString {
        append(baseTitle.sanitizeFileName().ifBlank { "download" }.take(92))
        append('_')
        append(downloadId)
        append('.')
        append(extension)
    }
}

private fun String.sanitizeFileName(): String =
    trim().replace(Regex("[^A-Za-z0-9._ -]"), "_")

private fun String.fileExtensionFromUrl(): String? {
    val withoutQuery = substringBefore('?').substringBefore('#')
    val suffix = withoutQuery.substringAfterLast('.', missingDelimiterValue = "")
        .lowercase()
        .trim()

    return suffix.takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) }
}

internal fun String.isSupportedDownloadUrl(): Boolean {
    val normalized = trim().lowercase()
    if (normalized.startsWith("magnet:")) return false
    if (normalized.endsWith(".m3u8") || normalized.contains(".m3u8?")) return false
    if (normalized.endsWith(".mpd") || normalized.contains(".mpd?")) return false
    if (normalized.endsWith(".torrent") || normalized.contains(".torrent?")) return false
    return normalized.startsWith("http://") || normalized.startsWith("https://")
}

private const val MaxDeferredDeletionRetries = 5
private const val DeferredDeletionRetryDelayMs = 2_000L
private val WindowsReservedNames = setOf(
    "CON", "PRN", "AUX", "NUL",
    "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
    "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
)
private val BlockedRequestHeaders = setOf(
    "accept-encoding", "range", "if-range", "host", "content-length",
    "connection", "transfer-encoding", "te", "trailer", "upgrade",
    "expect", "keep-alive", "proxy-connection",
)
