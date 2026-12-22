package com.nuvio.app.core.concurrent

import com.nuvio.app.core.ui.AppPresenceState
import com.nuvio.app.core.ui.PresenceSnapshot
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlin.time.TimeSource

/**
 * Central scheduling gate that keeps background work from competing with
 * playback, especially on low-end hardware (Surface Go 2 class).
 *
 * Policy, applied by the call sites that own each kind of work:
 * - Always (every device): while the player is open, background concurrency
 *   is capped (stream scraping fan-out, sync steps, download transfers and
 *   resolutions, poster prefetch batches) and animated artwork behind the
 *   player freezes on its first frame. Playback bandwidth/CPU wins, but
 *   user-initiated or time-bound work (next-episode source search, the
 *   sources panel) still progresses at the capped rate.
 * - Performance mode only: nonessential work is deferred outright until
 *   playback ends (periodic/foreground sync pulls, smart-download source
 *   resolution, poster/dominant-colour prefetch) and download transfers are
 *   demoted to Queued. Everything resumes automatically when the player
 *   closes or performance mode is turned off; nothing is dropped.
 *
 * Playback signal: the player session hooks in SmartDownloadsManager
 * (onPlayerEntered / scheduleExitFlush, already called from the player's
 * DisposableEffect) report session entry/exit here, so private viewing —
 * which suppresses the Discord presence snapshot — is still gated. The
 * presence snapshot is a fallback for any path that plays without those
 * hooks. "Active" means the player is open, paused included: artwork and
 * shelves behind it are invisible either way, and deferred work resumes on
 * exit rather than flapping on every pause/resume.
 *
 * Two further startup policies live here so every owner shares one clock:
 * - Leftover-work cancellation: work started before pressing play that nobody
 *   cancels (a stream search still fanning out behind the player) registers a
 *   canceller via [registerLeftoverWorkCanceller]; on player entry in
 *   performance mode the gate runs them. Outside performance mode leftover
 *   work keeps running under the concurrency caps instead.
 * - First-seconds stagger: default-on startup jobs (subtitle AutoSync,
 *   skip segments, parental guide, scrobble) each call [awaitStartupStagger]
 *   with their slot instead of all firing into the buffering window. The
 *   subtitle/skip UI is already on screen, so the delay is invisible.
 */
internal object PlaybackWorkGate {
    /** Stagger slot for skip-segment / parental-guide fetches (not needed before then). */
    const val STARTUP_STAGGER_EARLY_MS = 12_000L
    const val STARTUP_STAGGER_EARLY_PERFORMANCE_MS = 15_000L

    /**
     * First-minute stagger slots for background work that is invisible
     * behind the player (C13). Spread across the first ~60 s so sync,
     * calendar, prefetch and leftover scraping do not all pile onto the
     * buffering window on a 2-core machine; performance mode slots are
     * later (and nonessential work there is deferred past playback
     * entirely, so the slot only matters if perf is toggled off mid-wait).
     * Work the user is actively waiting on (sources panel, next-episode
     * search, subtitle fan-out) never takes a slot.
     */
    const val STARTUP_STAGGER_SCRAPING_MS = 10_000L
    const val STARTUP_STAGGER_PREFETCH_MS = 20_000L
    const val STARTUP_STAGGER_PREFETCH_PERFORMANCE_MS = 30_000L
    const val STARTUP_STAGGER_CALENDAR_MS = 25_000L
    const val STARTUP_STAGGER_CALENDAR_PERFORMANCE_MS = 35_000L
    const val STARTUP_STAGGER_SYNC_MS = 40_000L
    const val STARTUP_STAGGER_SYNC_PERFORMANCE_MS = 55_000L

    /** Milliseconds left until the stagger slot for a session [ageMs] old. */
    fun startupStaggerRemainingMs(
        ageMs: Long,
        performanceMode: Boolean,
        performanceMs: Long,
        normalMs: Long,
    ): Long = ((if (performanceMode) performanceMs else normalMs) - ageMs).coerceAtLeast(0L)

    /**
     * Admission cap for leftover (pre-play) scraping during the first
     * seconds of playback: queued tasks wait out the buffering window,
     * then resume at the capped rate. A search started during playback
     * (sources panel / next episode) is time-bound and never staggered.
     */
    fun startupWindowAdmissionCap(
        startedDuringPlayback: Boolean,
        sessionAgeMs: Long?,
        staggerMs: Long,
        cappedCap: Int,
    ): Int = if (!startedDuringPlayback && sessionAgeMs != null && sessionAgeMs < staggerMs) {
        0
    } else {
        cappedCap.coerceAtLeast(0)
    }

    private val lock = SynchronizedObject()
    private var playerSessions = 0
    private var sessionStartedMark: TimeSource.Monotonic.ValueTimeMark? = null
    private val leftoverWorkCancellers = LinkedHashMap<String, () -> Unit>()

    private val _playbackActive = MutableStateFlow(false)

    /** True while a player session is open (session-hook signal). */
    val playbackActive: StateFlow<Boolean> = _playbackActive.asStateFlow()

    /** Synchronous check, including the presence fallback. */
    val isPlaybackActive: Boolean
        get() = _playbackActive.value ||
            (AppPresenceState.current.value as? PresenceSnapshot.Player)?.isPlaying == true

    /**
     * True when nonessential background work should wait for playback to end:
     * performance mode during playback. Cap-only behaviour applies otherwise.
     */
    val shouldDeferNonessentialWork: Boolean
        get() = isPlaybackActive && PerformanceSettingsRepository.isEnabled

    /** Performance mode, for work that runs inside playback and caps itself. */
    val isPerformanceMode: Boolean
        get() = PerformanceSettingsRepository.isEnabled

    /** Age of the open player session, or null when no session hook has fired. */
    val playbackSessionAgeMs: Long?
        get() = synchronized(lock) { sessionStartedMark }
            ?.elapsedNow()?.inWholeMilliseconds

    /** True during the first [windowMs] of the open player session. */
    fun isInPlaybackStartupWindow(windowMs: Long): Boolean =
        playbackSessionAgeMs?.let { it < windowMs } ?: false

    fun onPlayerSessionEntered() {
        val cancellers = synchronized(lock) {
            val firstSession = playerSessions == 0
            playerSessions += 1
            if (firstSession) sessionStartedMark = TimeSource.Monotonic.markNow()
            _playbackActive.value = true
            // Only the outermost entry cancels leftover pre-play work; a nested
            // session (episode switch inside the player) must not kill the
            // next-episode / sources-panel searches started during playback.
            if (firstSession && PerformanceSettingsRepository.isEnabled) {
                leftoverWorkCancellers.values.toList()
            } else {
                emptyList()
            }
        }
        // Outside the lock, and one bad canceller must not block the rest or
        // player entry itself. Cancellers must be non-blocking (launch their
        // own scope if cancellation is suspending).
        cancellers.forEach { canceller -> runCatching { canceller() } }
    }

    fun onPlayerSessionExited() {
        synchronized(lock) {
            playerSessions = (playerSessions - 1).coerceAtLeast(0)
            if (playerSessions == 0) {
                _playbackActive.value = false
                sessionStartedMark = null
            }
        }
    }

    /**
     * Registers [canceller] to run when the player is entered in performance
     * mode, for work started before playback that would otherwise run to
     * completion behind the player (e.g. the leftover stream search: its
     * completed results stay cached, so cancelling only the in-flight part
     * loses nothing). Re-registering the same [id] replaces the canceller.
     * Outside performance mode the work is capped, not cancelled.
     */
    fun registerLeftoverWorkCanceller(id: String, canceller: () -> Unit) {
        synchronized(lock) { leftoverWorkCancellers[id] = canceller }
    }

    fun unregisterLeftoverWorkCanceller(id: String) {
        synchronized(lock) { leftoverWorkCancellers.remove(id) }
    }

    /**
     * Suspends until the player session is at least [normalMs] old
     * ([performanceMs] in performance mode), spreading default-on startup
     * jobs out of the buffering window. Returns immediately when the slot
     * has already passed, when called outside playback in normal mode
     * (tests, manual triggers), or when the player closes mid-wait.
     * Turning performance mode off mid-wait shortens the slot to [normalMs].
     * Cancellation propagates.
     *
     * If performance mode is on but the session hook has not fired yet
     * (effect ordering at player entry), the slot is measured from this
     * call instead of being skipped.
     */
    suspend fun awaitStartupStagger(performanceMs: Long, normalMs: Long) {
        if (performanceMs <= 0L && normalMs <= 0L) return
        if (!isPlaybackActive && !isPerformanceMode) return
        var waitedMs = 0L
        // Captured once: the live session age already includes time spent
        // waiting here, so adding waitedMs to it would double-count.
        val ageAtCallMs = playbackSessionAgeMs ?: 0L
        var sawActive = isPlaybackActive
        while (true) {
            val remainingMs = startupStaggerRemainingMs(
                ageMs = ageAtCallMs + waitedMs,
                performanceMode = isPerformanceMode,
                performanceMs = performanceMs,
                normalMs = normalMs,
            )
            if (remainingMs <= 0L) return
            if (sawActive && !isPlaybackActive) return
            sawActive = sawActive || isPlaybackActive
            val sliceMs = minOf(STARTUP_STAGGER_POLL_MS, remainingMs)
            delay(sliceMs)
            waitedMs += sliceMs
        }
    }

    /**
     * Full background-work slot: first-minute stagger, then the
     * performance-mode deferral until playback ends. Outside playback in
     * normal mode both stages return immediately, so foreground/manual
     * triggers are never delayed.
     */
    suspend fun awaitBackgroundWorkSlot(performanceMs: Long, normalMs: Long) {
        awaitStartupStagger(performanceMs = performanceMs, normalMs = normalMs)
        awaitNonessentialWorkAllowed()
    }

    private const val STARTUP_STAGGER_POLL_MS = 250L

    /**
     * Suspends until nonessential work may run again (playback ended or
     * performance mode turned off). Returns immediately when not deferring.
     * Cancellation propagates, so callers keep their existing lifecycle.
     */
    suspend fun awaitNonessentialWorkAllowed() {
        if (!shouldDeferNonessentialWork) return
        combine(
            playbackActive,
            AppPresenceState.current,
            PerformanceSettingsRepository.effectiveEnabled,
        ) { sessionActive, presence, performanceMode ->
            performanceMode &&
                (sessionActive || (presence as? PresenceSnapshot.Player)?.isPlaying == true)
        }.first { deferring -> !deferring }
    }

    /**
     * Concurrency cap for a background fan-out: [normal] outside playback,
     * [duringPlayback] for every device while playing, and the tighter
     * [duringPlaybackPerformance] in performance mode.
     */
    fun cappedConcurrency(normal: Int, duringPlayback: Int, duringPlaybackPerformance: Int): Int =
        when {
            !isPlaybackActive -> normal
            PerformanceSettingsRepository.isEnabled -> duringPlaybackPerformance
            else -> duringPlayback
        }.coerceAtLeast(0)
}

/**
 * FIFO admission limiter whose cap is re-read while work queues, so a search
 * or resolution started before playback tightens when playback begins and
 * loosens again when it ends — a fixed [kotlinx.coroutines.sync.Semaphore]
 * cannot. A cap of 0 defers admission until the cap rises. Queued waiters
 * poll briefly; only queued (not running) work pays that, and cancellation
 * removes the waiter without disturbing the order of the rest.
 *
 * Not reentrant: nesting [withPermit] on the same limiter can deadlock at
 * cap 1. Layer it inside an existing semaphore to keep that semaphore's
 * admission order as the outer bound.
 */
internal class PlaybackConcurrencyLimiter(
    private val cap: () -> Int,
) {
    private val lock = SynchronizedObject()
    private val waiters = ArrayDeque<Long>()
    private var nextTicket = 0L
    private var active = 0

    suspend fun <T> withPermit(block: suspend () -> T): T {
        acquire()
        try {
            return block()
        } finally {
            synchronized(lock) { active -= 1 }
        }
    }

    private suspend fun acquire() {
        val ticket = synchronized(lock) {
            nextTicket += 1
            waiters.addLast(nextTicket)
            nextTicket
        }
        try {
            while (true) {
                val admitted = synchronized(lock) {
                    val limit = cap().coerceAtLeast(0)
                    // Only the first `limit` waiters may take a slot, so a
                    // later arrival never jumps an earlier one when the cap
                    // tightens mid-queue.
                    if (active < limit && waiters.indexOf(ticket) < limit) {
                        waiters.remove(ticket)
                        active += 1
                        true
                    } else {
                        false
                    }
                }
                if (admitted) return
                delay(ADMISSION_POLL_MS)
            }
        } catch (error: Throwable) {
            synchronized(lock) { waiters.remove(ticket) }
            throw error
        }
    }

    private companion object {
        const val ADMISSION_POLL_MS = 200L
    }
}
