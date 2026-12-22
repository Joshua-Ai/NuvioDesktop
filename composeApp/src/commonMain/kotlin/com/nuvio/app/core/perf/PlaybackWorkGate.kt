package com.nuvio.app.core.perf

import com.nuvio.app.core.ui.AppPresenceState
import com.nuvio.app.core.ui.PresenceSnapshot
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

/**
 * Simple playback background-work gate for low-end hardware.
 *
 * While the player is open, nonessential background work (speculative
 * poster prefetch and similar) is deferred in performance mode so it does
 * not compete with playback for CPU/bandwidth on a 2-core machine; it
 * resumes automatically when playback ends or performance mode is turned
 * off. Nothing is dropped, only delayed, and user-initiated work should
 * not take this gate.
 *
 * The playback signal is the existing [AppPresenceState] player snapshot
 * (published by the player runtime, cleared back to tab/details on exit),
 * so no new session hooks are needed. "Active" means the player is open,
 * paused included: shelves behind it are invisible either way, and gating
 * on open/close avoids flapping on every pause/resume.
 */
internal object PlaybackWorkGate {
    /** True while a player session is open (paused included). */
    val isPlaybackActive: Boolean
        get() = AppPresenceState.current.value is PresenceSnapshot.Player

    /**
     * True when nonessential background work should wait for playback to
     * end: performance mode during playback.
     */
    val shouldDeferNonessentialWork: Boolean
        get() = shouldDefer(
            performanceMode = PerformanceSettingsRepository.isEnabled,
            playbackActive = isPlaybackActive,
        )

    internal fun shouldDefer(performanceMode: Boolean, playbackActive: Boolean): Boolean =
        performanceMode && playbackActive

    /**
     * Suspends until nonessential work may run again (playback ended or
     * performance mode turned off). Returns immediately when not deferring.
     * Cancellation propagates, so callers keep their existing lifecycle.
     */
    suspend fun awaitNonessentialWorkAllowed() {
        if (!shouldDeferNonessentialWork) return
        combine(
            AppPresenceState.current,
            PerformanceSettingsRepository.effectiveEnabled,
        ) { presence, performanceMode ->
            shouldDefer(
                performanceMode = performanceMode,
                playbackActive = presence is PresenceSnapshot.Player,
            )
        }.first { deferring -> !deferring }
    }

    /**
     * Concurrency cap for a background fan-out: [normal] outside playback,
     * [duringPlayback] for every device while playing, and the tighter
     * [duringPlaybackPerformance] in performance mode.
     */
    fun cappedConcurrency(normal: Int, duringPlayback: Int, duringPlaybackPerformance: Int): Int =
        cappedConcurrency(
            normal = normal,
            duringPlayback = duringPlayback,
            duringPlaybackPerformance = duringPlaybackPerformance,
            playbackActive = isPlaybackActive,
            performanceMode = PerformanceSettingsRepository.isEnabled,
        )

    internal fun cappedConcurrency(
        normal: Int,
        duringPlayback: Int,
        duringPlaybackPerformance: Int,
        playbackActive: Boolean,
        performanceMode: Boolean,
    ): Int = when {
        !playbackActive -> normal
        performanceMode -> duringPlaybackPerformance
        else -> duringPlayback
    }.coerceAtLeast(0)
}
