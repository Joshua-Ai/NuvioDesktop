package com.nuvio.app.features.player.skip

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ContentEndPercentTest {
    private fun interval(type: String, start: Double) =
        SkipInterval(startTime = start, endTime = start + 60.0, type = type, provider = "introdb")

    @Test
    fun creditsMarkerBecomesContentEndPercent() {
        val intervals = listOf(interval("intro", 30.0), interval("outro", 1_500.0))
        assertEquals(83.33333333333333, intervals.contentEndPercent(durationMs = 1_800_000L)!!, 1e-9)
        assertEquals(
            90.0,
            listOf(interval("movie-credits", 5_400.0)).contentEndPercent(durationMs = 6_000_000L)!!,
            1e-9,
        )
    }

    @Test
    fun noUsableMarkerIsNull() {
        assertNull(listOf(interval("intro", 30.0)).contentEndPercent(durationMs = 1_800_000L))
        assertNull(listOf(interval("outro", 1_900.0)).contentEndPercent(durationMs = 1_800_000L))
        assertNull(listOf(interval("outro", 0.0)).contentEndPercent(durationMs = 1_800_000L))
        assertNull(emptyList<SkipInterval>().contentEndPercent(durationMs = 0L))
        assertNull(contentEndPercentAt(null, durationMs = 1_800_000L))
    }

    @Test
    fun toleranceReadsMarkerFiveSecondsEarly() {
        // 5s of a 30-minute episode is 0.277... percent.
        assertEquals(83.05555555555556, 83.33333333333333.contentEndWithTolerance(1_800_000L)!!, 1e-9)
        assertNull((null as Double?).contentEndWithTolerance(1_800_000L))
        assertEquals(0.0, 0.1.contentEndWithTolerance(1_800_000L)!!, 1e-9)
    }
}
