package com.nuvio.app.core.concurrent

import com.nuvio.app.core.ui.AppPresenceState
import com.nuvio.app.core.ui.PresenceSnapshot
import com.nuvio.app.features.settings.PerformanceMode
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackWorkGateTest {
    @Test
    fun playerSessionsAreRefcounted() {
        assertFalse(PlaybackWorkGate.playbackActive.value)
        PlaybackWorkGate.onPlayerSessionEntered()
        PlaybackWorkGate.onPlayerSessionEntered()
        try {
            assertTrue(PlaybackWorkGate.playbackActive.value)
            PlaybackWorkGate.onPlayerSessionExited()
            assertTrue(PlaybackWorkGate.playbackActive.value)
        } finally {
            PlaybackWorkGate.onPlayerSessionExited()
        }
        assertFalse(PlaybackWorkGate.playbackActive.value)
        // An unmatched exit never drives the count negative.
        PlaybackWorkGate.onPlayerSessionExited()
        assertFalse(PlaybackWorkGate.playbackActive.value)
    }

    @Test
    fun limiterDefersAtCapZeroAndResumesWhenCapRises() = runTest {
        var cap = 0
        val limiter = PlaybackConcurrencyLimiter { cap }
        var ran = false
        val job = async { limiter.withPermit { ran = true } }
        advanceTimeBy(1_000)
        runCurrent()
        assertFalse(ran)

        cap = 1
        advanceTimeBy(1_000)
        runCurrent()
        job.await()
        assertTrue(ran)
    }

    @Test
    fun limiterTightensMidQueueAndKeepsFifoOrder() = runTest {
        var cap = 2
        val limiter = PlaybackConcurrencyLimiter { cap }
        val admitted = mutableListOf<String>()
        val releases = listOf("a", "b", "c", "d").associateWith { CompletableDeferred<Unit>() }
        val jobs = releases.map { (name, release) ->
            async {
                limiter.withPermit {
                    admitted += name
                    release.await()
                }
            }
        }
        runCurrent()
        assertEquals(listOf("a", "b"), admitted)

        // Playback starts: cap tightens, so freeing one slot admits nobody
        // while one unit is still running.
        cap = 1
        releases.getValue("a").complete(Unit)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf("a", "b"), admitted)

        releases.getValue("b").complete(Unit)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf("a", "b", "c"), admitted)

        // Playback ends: the cap widens and the queue drains in order.
        cap = 2
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf("a", "b", "c", "d"), admitted)

        releases.getValue("c").complete(Unit)
        releases.getValue("d").complete(Unit)
        jobs.forEach { it.await() }
    }

    @Test
    fun cancelledWaiterLeavesQueueWithoutBlockingOthers() = runTest {
        var cap = 1
        val limiter = PlaybackConcurrencyLimiter { cap }
        val release = CompletableDeferred<Unit>()
        val first = async { limiter.withPermit { release.await() } }
        runCurrent()
        val cancelled = async { limiter.withPermit { "cancelled" } }
        val admitted = async { limiter.withPermit { "admitted" } }
        runCurrent()

        cancelled.cancel()
        release.complete(Unit)
        advanceTimeBy(1_000)
        runCurrent()
        first.await()
        assertEquals("admitted", admitted.await())
        cap = 0
    }

    /** Runs [block] with a forced performance mode, restoring the user's. */
    private fun withPerformanceMode(mode: PerformanceMode, block: () -> Unit) {
        val original = PerformanceSettingsRepository.mode.value
        PerformanceSettingsRepository.setMode(mode)
        try {
            block()
        } finally {
            PerformanceSettingsRepository.setMode(original)
        }
    }

    @Test
    fun presenceFallbackCountsOnlyAPlayingPlayer() {
        val original = AppPresenceState.current.value
        try {
            AppPresenceState.publish(null)
            assertFalse(PlaybackWorkGate.isPlaybackActive)
            AppPresenceState.publish(
                PresenceSnapshot.Player(
                    title = "Movie", episodeLabel = null, posterUrl = null,
                    isPlaying = false, positionMs = 0L, durationMs = 100L,
                ),
            )
            // Paused presence alone does not gate; the session hook is what
            // covers a paused-but-open player.
            assertFalse(PlaybackWorkGate.isPlaybackActive)
            AppPresenceState.publish(
                PresenceSnapshot.Player(
                    title = "Movie", episodeLabel = null, posterUrl = null,
                    isPlaying = true, positionMs = 0L, durationMs = 100L,
                ),
            )
            assertTrue(PlaybackWorkGate.isPlaybackActive)
            AppPresenceState.publish(PresenceSnapshot.Tab(com.nuvio.app.AppScreenTab.Home))
            assertFalse(PlaybackWorkGate.isPlaybackActive)
        } finally {
            AppPresenceState.publish(original)
        }
    }

    @Test
    fun cappedConcurrencyTightensInPlaybackAndFurtherInPerformanceMode() {
        withPerformanceMode(PerformanceMode.Off) {
            assertEquals(8, PlaybackWorkGate.cappedConcurrency(8, 3, 1))
            assertFalse(PlaybackWorkGate.shouldDeferNonessentialWork)
            PlaybackWorkGate.onPlayerSessionEntered()
            try {
                assertEquals(3, PlaybackWorkGate.cappedConcurrency(8, 3, 1))
                // Cap-only outside performance mode: nothing is deferred.
                assertFalse(PlaybackWorkGate.shouldDeferNonessentialWork)
            } finally {
                PlaybackWorkGate.onPlayerSessionExited()
            }
        }
        withPerformanceMode(PerformanceMode.On) {
            // Performance mode alone (no playback) neither caps nor defers.
            assertEquals(8, PlaybackWorkGate.cappedConcurrency(8, 3, 1))
            assertFalse(PlaybackWorkGate.shouldDeferNonessentialWork)
            PlaybackWorkGate.onPlayerSessionEntered()
            try {
                assertEquals(1, PlaybackWorkGate.cappedConcurrency(8, 3, 1))
                assertTrue(PlaybackWorkGate.shouldDeferNonessentialWork)
                // A zero/negative cap stays a deferral, never a negative limit.
                assertEquals(0, PlaybackWorkGate.cappedConcurrency(8, 3, -2))
            } finally {
                PlaybackWorkGate.onPlayerSessionExited()
            }
            assertFalse(PlaybackWorkGate.shouldDeferNonessentialWork)
        }
    }

    @Test
    fun awaitNonessentialWorkAllowedResumesWhenPlaybackEnds() = runTest {
        val original = PerformanceSettingsRepository.mode.value
        PerformanceSettingsRepository.setMode(PerformanceMode.On)
        PlaybackWorkGate.onPlayerSessionEntered()
        try {
            var resumed = false
            val job = launch {
                PlaybackWorkGate.awaitNonessentialWorkAllowed()
                resumed = true
            }
            runCurrent()
            assertFalse(resumed)

            PlaybackWorkGate.onPlayerSessionExited()
            runCurrent()
            assertTrue(resumed)
            job.join()
        } finally {
            // Balance the session count if an assertion above failed early.
            if (PlaybackWorkGate.playbackActive.value) {
                PlaybackWorkGate.onPlayerSessionExited()
            }
            PerformanceSettingsRepository.setMode(original)
        }
    }

    @Test
    fun awaitNonessentialWorkAllowedReturnsImmediatelyWhenNotDeferring() = runTest {
        // Set/restore directly (not withPerformanceMode): its block is not a
        // suspend lambda, so the suspend gate call cannot live inside it.
        val original = PerformanceSettingsRepository.mode.value
        PerformanceSettingsRepository.setMode(PerformanceMode.Off)
        // Even mid-playback, cap-only mode must not block the caller.
        PlaybackWorkGate.onPlayerSessionEntered()
        try {
            PlaybackWorkGate.awaitNonessentialWorkAllowed()
        } finally {
            PlaybackWorkGate.onPlayerSessionExited()
            PerformanceSettingsRepository.setMode(original)
        }
    }

    @Test
    fun leftoverWorkCancellerRunsOnlyOnOutermostEntryInPerformanceMode() {
        var cancels = 0
        PlaybackWorkGate.registerLeftoverWorkCanceller("test-leftover") { cancels += 1 }
        try {
            // Normal mode: leftover work is capped, not cancelled.
            withPerformanceMode(PerformanceMode.Off) {
                PlaybackWorkGate.onPlayerSessionEntered()
                PlaybackWorkGate.onPlayerSessionExited()
            }
            assertEquals(0, cancels)

            withPerformanceMode(PerformanceMode.On) {
                PlaybackWorkGate.onPlayerSessionEntered()
                assertEquals(1, cancels)
                // Nested entry (episode switch) must not re-cancel work
                // started during playback.
                PlaybackWorkGate.onPlayerSessionEntered()
                assertEquals(1, cancels)
                PlaybackWorkGate.onPlayerSessionExited()
                PlaybackWorkGate.onPlayerSessionExited()
            }
        } finally {
            PlaybackWorkGate.unregisterLeftoverWorkCanceller("test-leftover")
            while (PlaybackWorkGate.playbackActive.value) {
                PlaybackWorkGate.onPlayerSessionExited()
            }
        }
    }

    @Test
    fun startupStaggerWaitsForItsSlotAndSkipsOutsidePlayback() = runTest {
        val original = PerformanceSettingsRepository.mode.value
        try {
            // Outside playback in normal mode: no wait (tests/manual work).
            PerformanceSettingsRepository.setMode(PerformanceMode.Off)
            PlaybackWorkGate.awaitStartupStagger(performanceMs = 45_000, normalMs = 8_000)

            PerformanceSettingsRepository.setMode(PerformanceMode.On)
            PlaybackWorkGate.onPlayerSessionEntered()
            var released = false
            val job = launch {
                PlaybackWorkGate.awaitStartupStagger(performanceMs = 45_000, normalMs = 8_000)
                released = true
            }
            runCurrent()
            advanceTimeBy(44_000)
            runCurrent()
            assertFalse(released)
            advanceTimeBy(2_000)
            runCurrent()
            assertTrue(released)
            job.join()
        } finally {
            while (PlaybackWorkGate.playbackActive.value) {
                PlaybackWorkGate.onPlayerSessionExited()
            }
            PerformanceSettingsRepository.setMode(original)
        }
    }

    @Test
    fun startupStaggerRemainingAndSlotsAreOrdered() {
        assertEquals(15_000L, PlaybackWorkGate.startupStaggerRemainingMs(0L, true, 15_000L, 12_000L))
        assertEquals(12_000L, PlaybackWorkGate.startupStaggerRemainingMs(0L, false, 15_000L, 12_000L))
        assertEquals(0L, PlaybackWorkGate.startupStaggerRemainingMs(20_000L, true, 15_000L, 12_000L))
        // C13 slots spread across the first minute, perf later than normal.
        assertTrue(PlaybackWorkGate.STARTUP_STAGGER_SCRAPING_MS < PlaybackWorkGate.STARTUP_STAGGER_PREFETCH_MS)
        assertTrue(PlaybackWorkGate.STARTUP_STAGGER_PREFETCH_MS < PlaybackWorkGate.STARTUP_STAGGER_CALENDAR_MS)
        assertTrue(PlaybackWorkGate.STARTUP_STAGGER_CALENDAR_MS < PlaybackWorkGate.STARTUP_STAGGER_SYNC_MS)
        assertTrue(PlaybackWorkGate.STARTUP_STAGGER_SYNC_MS <= 60_000L)
        assertTrue(
            PlaybackWorkGate.STARTUP_STAGGER_SYNC_PERFORMANCE_MS >
                PlaybackWorkGate.STARTUP_STAGGER_SYNC_MS,
        )
    }

    @Test
    fun leftoverScrapingWaitsOutStartupWindowOnly() {
        // Leftover search queued tasks pause in the first seconds...
        assertEquals(
            0,
            PlaybackWorkGate.startupWindowAdmissionCap(
                startedDuringPlayback = false,
                sessionAgeMs = 2_000L,
                staggerMs = PlaybackWorkGate.STARTUP_STAGGER_SCRAPING_MS,
                cappedCap = 3,
            ),
        )
        // ...then resume at the playback cap.
        assertEquals(
            3,
            PlaybackWorkGate.startupWindowAdmissionCap(
                startedDuringPlayback = false,
                sessionAgeMs = PlaybackWorkGate.STARTUP_STAGGER_SCRAPING_MS,
                staggerMs = PlaybackWorkGate.STARTUP_STAGGER_SCRAPING_MS,
                cappedCap = 3,
            ),
        )
        // Sources-panel / next-episode searches are never staggered.
        assertEquals(
            3,
            PlaybackWorkGate.startupWindowAdmissionCap(
                startedDuringPlayback = true,
                sessionAgeMs = 0L,
                staggerMs = PlaybackWorkGate.STARTUP_STAGGER_SCRAPING_MS,
                cappedCap = 3,
            ),
        )
        // No session clock (presence fallback only): capped, not blocked.
        assertEquals(
            3,
            PlaybackWorkGate.startupWindowAdmissionCap(
                startedDuringPlayback = false,
                sessionAgeMs = null,
                staggerMs = PlaybackWorkGate.STARTUP_STAGGER_SCRAPING_MS,
                cappedCap = 3,
            ),
        )
    }

    @Test
    fun startupStaggerReleasesWhenPlayerCloses() = runTest {
        val original = PerformanceSettingsRepository.mode.value
        try {
            PerformanceSettingsRepository.setMode(PerformanceMode.On)
            PlaybackWorkGate.onPlayerSessionEntered()
            var released = false
            val job = launch {
                PlaybackWorkGate.awaitStartupStagger(performanceMs = 45_000, normalMs = 8_000)
                released = true
            }
            runCurrent()
            advanceTimeBy(1_000)
            runCurrent()
            assertFalse(released)
            PlaybackWorkGate.onPlayerSessionExited()
            advanceTimeBy(1_000)
            runCurrent()
            assertTrue(released)
            job.join()
        } finally {
            while (PlaybackWorkGate.playbackActive.value) {
                PlaybackWorkGate.onPlayerSessionExited()
            }
            PerformanceSettingsRepository.setMode(original)
        }
    }
}
