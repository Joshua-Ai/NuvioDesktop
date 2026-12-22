package com.nuvio.app.core.ui

import com.nuvio.app.core.concurrent.PlaybackWorkGate
import kotlin.test.Test
import kotlin.test.assertEquals

class PosterPrefetchPolicyTest {
    @Test
    fun noPrefetchInFirstSecondsOfPlayback() {
        assertEquals(
            0,
            PosterPrefetchPolicy.batchCount(
                requested = 6,
                performanceMode = false,
                playbackActive = true,
                playbackSessionAgeMs = 1_000L,
            ),
        )
        assertEquals(
            0,
            PosterPrefetchPolicy.batchCount(
                requested = 6,
                performanceMode = true,
                playbackActive = true,
                playbackSessionAgeMs = PlaybackWorkGate.STARTUP_STAGGER_PREFETCH_MS,
            ),
        )
    }

    @Test
    fun prefetchResumesCappedAfterStaggerSlot() {
        assertEquals(
            PosterPrefetchPolicy.DuringPlaybackBatchCount,
            PosterPrefetchPolicy.batchCount(
                requested = 6,
                performanceMode = false,
                playbackActive = true,
                playbackSessionAgeMs = PlaybackWorkGate.STARTUP_STAGGER_PREFETCH_MS,
            ),
        )
        // Outside playback the requested batch is untouched.
        assertEquals(
            6,
            PosterPrefetchPolicy.batchCount(
                requested = 6,
                performanceMode = false,
                playbackActive = false,
                playbackSessionAgeMs = null,
            ),
        )
        // Performance browsing cap unchanged.
        assertEquals(
            PosterPrefetchPolicy.PerformanceModeBatchCount,
            PosterPrefetchPolicy.batchCount(
                requested = 6,
                performanceMode = true,
                playbackActive = false,
                playbackSessionAgeMs = null,
            ),
        )
    }
}
