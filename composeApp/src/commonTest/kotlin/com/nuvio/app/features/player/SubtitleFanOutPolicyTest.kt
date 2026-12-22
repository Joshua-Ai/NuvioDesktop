package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SubtitleFanOutPolicyTest {
    @Test
    fun fanOutCapScalesWithPlaybackAndPerformance() {
        assertEquals(4, subtitleFanOutCap(playbackActive = false, performanceMode = false))
        assertEquals(3, subtitleFanOutCap(playbackActive = true, performanceMode = false))
        assertEquals(2, subtitleFanOutCap(playbackActive = true, performanceMode = true))
        assertEquals(2, subtitleFanOutCap(playbackActive = false, performanceMode = true))
    }

    @Test
    fun hashSkippedOnlyForLoopbackInPerformanceMode() {
        // Local torrent engine in performance mode: no tail range read.
        assertFalse(shouldComputeSubtitleVideoHash(true, "http://127.0.0.1:11470/stream/abc"))
        assertFalse(shouldComputeSubtitleVideoHash(true, "http://localhost:8080/video.mkv"))
        assertFalse(shouldComputeSubtitleVideoHash(true, "http://[::1]:8080/video.mkv"))
        // Same sources outside performance mode still hash.
        assertTrue(shouldComputeSubtitleVideoHash(false, "http://127.0.0.1:11470/stream/abc"))
        // Remote sources hash in both modes.
        assertTrue(shouldComputeSubtitleVideoHash(true, "https://cdn.example.test/video.mkv"))
        assertTrue(shouldComputeSubtitleVideoHash(true, "https://user@cdn.example.test:8443/v"))
        // A hostname merely containing a loopback-looking label is remote.
        assertTrue(shouldComputeSubtitleVideoHash(true, "https://127.0.0.1.example.test/video.mkv"))
    }

    @Test
    fun loopbackDetectionHandlesMalformedUrls() {
        assertFalse(isLoopbackSourceUrl(""))
        assertFalse(isLoopbackSourceUrl("not-a-url"))
        assertTrue(isLoopbackSourceUrl("http://127.5.0.9:9000/stream"))
    }
}
