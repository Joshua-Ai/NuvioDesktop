package com.nuvio.app.core.perf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PerformanceCapsTest {

    @Test
    fun capsOnlyTightenInPerformanceMode() {
        assertEquals(
            PerformanceCaps.ImageMemoryCacheBytes,
            PerformanceCaps.imageMemoryCacheBytes(performanceMode = false),
        )
        assertEquals(
            PerformanceCaps.PerformanceImageMemoryCacheBytes,
            PerformanceCaps.imageMemoryCacheBytes(performanceMode = true),
        )
        assertTrue(
            PerformanceCaps.PerformanceImageMemoryCacheBytes < PerformanceCaps.ImageMemoryCacheBytes,
        )
        assertTrue(
            PerformanceCaps.PerformanceImageMaxRequests < PerformanceCaps.ImageMaxRequests,
        )
        assertTrue(
            PerformanceCaps.PerformanceImageMaxRequestsPerHost <
                PerformanceCaps.ImageMaxRequestsPerHost,
        )
        assertEquals(6, PerformanceCaps.posterPrefetchAheadCount(performanceMode = false))
        assertEquals(3, PerformanceCaps.posterPrefetchAheadCount(performanceMode = true))
    }

    @Test
    fun backgroundWorkDefersOnlyInPerformanceModeDuringPlayback() {
        assertTrue(PlaybackWorkGate.shouldDefer(performanceMode = true, playbackActive = true))
        assertFalse(PlaybackWorkGate.shouldDefer(performanceMode = true, playbackActive = false))
        assertFalse(PlaybackWorkGate.shouldDefer(performanceMode = false, playbackActive = true))
        assertFalse(PlaybackWorkGate.shouldDefer(performanceMode = false, playbackActive = false))
    }

    @Test
    fun cappedConcurrencyTiers() {
        fun cap(playbackActive: Boolean, performanceMode: Boolean) =
            PlaybackWorkGate.cappedConcurrency(
                normal = 8,
                duringPlayback = 4,
                duringPlaybackPerformance = 2,
                playbackActive = playbackActive,
                performanceMode = performanceMode,
            )
        assertEquals(8, cap(playbackActive = false, performanceMode = false))
        assertEquals(8, cap(playbackActive = false, performanceMode = true))
        assertEquals(4, cap(playbackActive = true, performanceMode = false))
        assertEquals(2, cap(playbackActive = true, performanceMode = true))
    }
}
