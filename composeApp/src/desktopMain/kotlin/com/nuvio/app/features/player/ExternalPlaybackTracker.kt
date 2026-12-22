package com.nuvio.app.features.player

import com.nuvio.app.features.tracking.TRACKING_COMPLETION_BAR_PERCENT
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.watching.domain.isShortPlaceholderDuration
import com.nuvio.app.features.watching.domain.shouldStoreProgress
import com.nuvio.app.features.watchprogress.WatchProgressPlaybackSession
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class ExternalPlaybackTracker(
    private val session: WatchProgressPlaybackSession,
    private val scope: CoroutineScope,
) {
    private var last: ExternalPlaybackSample? = null
    private var sampledAt = 0L
    private var savedAt: Long? = null
    private var seekJob: Job? = null
    private var pendingEvent: Job? = null

    // Scrobble-contract state for this external run, mirroring the in-app player: one playback
    // id, where it began, and whether a session below the completion bar ever opened. A run that
    // only ever sat above the bar is sessionless, so its pause/stop cannot double-record a watch
    // on trackers that record on stop.
    private val scrobblePlaybackId = nextScrobblePlaybackId()
    private var startPositionMs = 0L
    private var startProgressPercent: Double? = null
    private var hasOpenedScrobbleSession = false
    private var hasActiveScrobble = false
    private var hasSentStartAboveCompletionBar = false
    private var trackersPrepared = false

    fun update(sample: ExternalPlaybackSample, nowMs: Long = System.nanoTime() / 1_000_000L) {
        if (sample.durationMs <= 0 || isShortPlaceholderDuration(sample.durationMs)) return
        val previous = last
        if (previous?.ended == true || sample.positionMs < 0L) return
        if (previous == null && !sample.ended && (!sample.playing || sample.positionMs == 0L)) return
        val elapsed = (nowMs - sampledAt).coerceAtLeast(0L)
        val position = if (sample.ended) sample.durationMs else sample.positionMs.coerceAtMost(sample.durationMs)
        val current = sample.copy(positionMs = position)
        last = current
        sampledAt = nowMs
        if (startProgressPercent == null && current.durationMs > 0L) {
            startPositionMs = current.positionMs
            startProgressPercent =
                current.positionMs.toDouble() / current.durationMs.toDouble() * 100.0
        }
        if (current.ended) {
            seekJob?.cancel()
            return
        }
        val transition = previous?.playing != current.playing
        val jump = current.positionMs - (previous?.positionMs ?: current.positionMs)
        val sought = if (current.playing) {
            jump < -2_000L || jump > elapsed * 2 + 2_000L
        } else {
            jump != 0L
        }
        if (transition) {
            seekJob?.cancel()
            enqueue(current, if (current.playing) TrackingScrobbleAction.START else TrackingScrobbleAction.PAUSE)
        } else if (sought) {
            seekJob?.cancel()
            seekJob = scope.launch {
                delay(PlayerSeekProgressSyncDebounceMs)
                val latest = last ?: return@launch
                save(latest, syncRemote = true)
                val percent = latest.positionMs.toFloat() / latest.durationMs * 100
                if (shouldUpdateTrackingScrobbleAfterSeek(latest.playing, percent)) {
                    enqueue(latest, TrackingScrobbleAction.STOP, seek = true)
                    enqueue(latest, TrackingScrobbleAction.START, seek = true)
                }
            }
        }
        val due = savedAt?.let { nowMs - it >= 10_000L } ?: true
        if (transition || (current.playing && due && seekJob?.isActive != true)) {
            save(current, syncRemote = !current.playing)
        }
    }

    private fun save(sample: ExternalPlaybackSample, syncRemote: Boolean) {
        if (!shouldStoreProgress(sample.positionMs, sample.durationMs)) return
        savedAt = sampledAt
        WatchProgressRepository.upsertPlaybackProgress(
            session = session,
            snapshot = PlayerPlaybackSnapshot(
                positionMs = sample.positionMs,
                durationMs = sample.durationMs,
                isPlaying = sample.playing,
                isLoading = false,
            ),
            syncRemote = syncRemote,
        )
    }

    private fun enqueue(sample: ExternalPlaybackSample, action: TrackingScrobbleAction, seek: Boolean = false) {
        val percent = if (sample.durationMs > 0L) {
            sample.positionMs.toFloat() / sample.durationMs * 100f
        } else {
            0f
        }
        val aboveBar = percent.toDouble() >= TRACKING_COMPLETION_BAR_PERCENT
        val sessionless: Boolean
        var prepareTrackers = false
        when (action) {
            TrackingScrobbleAction.START -> {
                if (aboveBar && !hasOpenedScrobbleSession) {
                    sessionless = true
                    hasSentStartAboveCompletionBar = true
                } else {
                    sessionless = false
                    hasOpenedScrobbleSession = true
                    hasActiveScrobble = true
                    hasSentStartAboveCompletionBar = false
                }
                if (!trackersPrepared) {
                    trackersPrepared = true
                    prepareTrackers = true
                }
            }
            TrackingScrobbleAction.PAUSE -> {
                sessionless = !hasActiveScrobble && hasSentStartAboveCompletionBar
                hasActiveScrobble = false
                hasSentStartAboveCompletionBar = false
            }
            TrackingScrobbleAction.STOP -> {
                sessionless = if (seek) {
                    false
                } else {
                    isSessionlessStop(
                        hasOpenedSession = hasOpenedScrobbleSession,
                        hasActiveScrobble = hasActiveScrobble,
                        hasStartAboveCompletionBar = hasSentStartAboveCompletionBar,
                        progressPercent = percent,
                    )
                }
                if (!seek) {
                    hasActiveScrobble = false
                    hasSentStartAboveCompletionBar = false
                }
            }
        }
        val hasPlaybackSession = hasOpenedScrobbleSession
        val startPercent = startProgressPercent
        val previous = pendingEvent
        pendingEvent = scope.launch {
            previous?.join()
            sendExternalPlaybackEvent(
                session = session,
                action = action,
                positionMs = sample.positionMs,
                durationMs = sample.durationMs,
                seek = seek,
                sessionless = sessionless,
                hasPlaybackSession = hasPlaybackSession,
                startProgressPercent = startPercent,
                playbackId = scrobblePlaybackId,
                prepareTrackers = prepareTrackers,
            )
        }
    }

    suspend fun finish(): ExternalPlaybackResult? {
        seekJob?.cancel()
        val sample = last ?: return null
        if (pendingEvent?.isActive == true) save(sample, syncRemote = false)
        pendingEvent?.join()
        last = null
        if (sample.positionMs == 0L) {
            enqueue(sample.copy(positionMs = 0L), TrackingScrobbleAction.STOP)
            pendingEvent?.join()
        }
        return ExternalPlaybackResult(
            positionMs = sample.positionMs,
            durationMs = sample.durationMs,
            endedByUser = !sample.ended,
            playbackSession = session,
            startPositionMs = startPositionMs,
            scrobblePlaybackId = scrobblePlaybackId,
        )
    }
}
