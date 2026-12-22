package com.nuvio.app.features.debrid

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DebridFinal2FixesTest {

    @Test
    fun memoReturnsKnownAnswersIncludingNotCachedUntilTtl() {
        val memo = DebridAvailabilityMemo(maxEntries = 4, ttlMs = 1_000L)
        val item = LocalDebridCachedItem(name = "a.mkv", size = 1L)
        memo.put("torbox:fp:hash1", item, nowMs = 100L)
        memo.put("torbox:fp:hash2", null, nowMs = 100L)

        assertEquals(item, memo.get("torbox:fp:hash1", nowMs = 500L)?.item)
        // A known NOT_CACHED (null item) is a hit, not a miss.
        val notCached = memo.get("torbox:fp:hash2", nowMs = 500L)
        assertTrue(notCached?.known == true && notCached.item == null)
        // Another key's fingerprint never matches.
        assertNull(memo.get("torbox:other:hash1", nowMs = 500L))
        // Expired entries are misses.
        assertNull(memo.get("torbox:fp:hash1", nowMs = 1_101L))
    }

    @Test
    fun memoEvictsLeastRecentlyUsedAndClears() {
        val memo = DebridAvailabilityMemo(maxEntries = 2, ttlMs = 10_000L)
        memo.put("a", null, nowMs = 0L)
        memo.put("b", null, nowMs = 0L)
        memo.get("a", nowMs = 1L) // touch: b is now coldest
        memo.put("c", null, nowMs = 2L)
        assertNull(memo.get("b", nowMs = 3L))
        assertTrue(memo.get("a", nowMs = 3L) != null)
        memo.clear()
        assertNull(memo.get("a", nowMs = 3L))
    }

    @Test
    fun retryAfterIsParsedAndCappedWithoutOverflow() {
        assertEquals(120_000L, retryAfterMs("120"))
        assertEquals(15 * 60 * 1_000L, retryAfterMs("999999999999"))
        assertNull(retryAfterMs(null))
        assertNull(retryAfterMs("Wed, 21 Oct 2015 07:28:00 GMT"))
        assertNull(retryAfterMs("0"))
        assertNull(retryAfterMs("-5"))
    }

    @Test
    fun truncatedBodiesAreDetectedDistinctly() {
        assertTrue(isTruncatedRawBody("{\"success\":true\n...[truncated]"))
        assertFalse(isTruncatedRawBody("{\"success\":true}"))
        assertFalse(isTruncatedRawBody(""))
        // A truncated response carries no partial decode (D5).
        val response = DebridApiResponse<String>(status = 200, body = null, rawBody = "x\n...[truncated]", truncated = true)
        assertTrue(response.truncated && response.body == null)
    }

    @Test
    fun preparerPermitsDropForPerformanceModeAndPlayback() {
        assertEquals(3, preparerPermits(performanceMode = false, playbackActive = false))
        assertEquals(2, preparerPermits(performanceMode = true, playbackActive = false))
        assertEquals(2, preparerPermits(performanceMode = false, playbackActive = true))
        assertEquals(2, preparerPermits(performanceMode = true, playbackActive = true))
    }

    @Test
    fun rateLimitCooldownIsPerProviderAndKeyAndExpires() {
        DebridRateLimit.clear()
        try {
            assertFalse(DebridRateLimit.isCoolingDown("torbox", "key-a", nowMs = 0L))
            DebridRateLimit.recordRateLimited("torbox", "key-a", retryAfterHeader = "60", nowMs = 0L)
            assertTrue(DebridRateLimit.isCoolingDown("torbox", "key-a", nowMs = 59_000L))
            assertFalse(DebridRateLimit.isCoolingDown("torbox", "key-b", nowMs = 1_000L))
            assertFalse(DebridRateLimit.isCoolingDown("premiumize", "key-a", nowMs = 1_000L))
            assertFalse(DebridRateLimit.isCoolingDown("torbox", "key-a", nowMs = 60_000L))
            // No Retry-After: the default minute applies.
            DebridRateLimit.recordRateLimited("torbox", "key-a", retryAfterHeader = null, nowMs = 100_000L)
            assertTrue(DebridRateLimit.isCoolingDown("torbox", "key-a", nowMs = 159_000L))
            assertFalse(DebridRateLimit.isCoolingDown("torbox", "key-a", nowMs = 160_000L))
        } finally {
            DebridRateLimit.clear()
        }
    }
}
