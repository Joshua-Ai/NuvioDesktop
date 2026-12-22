package com.nuvio.app.features.player.seekpreview

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Seek-thumbnail bucketing (tests-final2 C4: SeekThumbnail had zero tests).
 * Bucketing is what bounds generation work on low-end hardware: every hover
 * position must collapse onto a [SeekThumbnailBucketMs] grid inside the
 * stream duration, never outside it.
 */
class SeekThumbnailBucketTest {

    private val durationMs = 120_000L

    @Test
    fun `positions round to the nearest bucket`() {
        assertEquals(0L, seekThumbnailBucket(0L, durationMs))
        assertEquals(0L, seekThumbnailBucket(4_999L, durationMs))
        assertEquals(10_000L, seekThumbnailBucket(5_000L, durationMs))
        assertEquals(10_000L, seekThumbnailBucket(14_999L, durationMs))
        assertEquals(20_000L, seekThumbnailBucket(15_000L, durationMs))
        assertEquals(60_000L, seekThumbnailBucket(60_000L, durationMs))
    }

    @Test
    fun `positions outside the stream clamp into it`() {
        assertEquals(0L, seekThumbnailBucket(-30_000L, durationMs))
        assertEquals(durationMs, seekThumbnailBucket(durationMs, durationMs))
        assertEquals(durationMs, seekThumbnailBucket(durationMs + 30_000L, durationMs))
    }

    @Test
    fun `final partial bucket never exceeds a non-grid duration`() {
        // 95s stream: rounding 95s up would land on 100s, past the end.
        assertEquals(95_000L, seekThumbnailBucket(95_000L, 95_000L))
        assertEquals(90_000L, seekThumbnailBucket(94_000L, 95_000L))
        assertEquals(95_000L, seekThumbnailBucket(200_000L, 95_000L))
    }

    @Test
    fun `unknown duration yields the zero bucket`() {
        assertEquals(0L, seekThumbnailBucket(60_000L, 0L))
        assertEquals(0L, seekThumbnailBucket(60_000L, -1L))
    }

    @Test
    fun `cache caps stay consistent with the per-frame cap`() {
        // A single accepted frame must always fit in the cache, and the
        // frame-count cap must not be reachable only past the byte cap by
        // an order of magnitude (Surface Go 2 memory budget).
        assertTrue(SeekThumbnailMaxFrameBytes.toLong() <= SeekThumbnailMaxCachedBytes)
        assertTrue(SeekThumbnailBucketMs > 0L)
        assertTrue(SeekThumbnailMaxCachedFrames > 0)
    }
}
