package com.nuvio.app.features.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Bounded metadata LRU (Enhanced parity): entry/weight caps, recency,
 * and the before-playback trim retaining only the on-screen title.
 */
class MetaCacheLruTest {

    @Test
    fun `entry cap evicts eldest and get refreshes recency`() {
        val cache = MetaCacheLru<String>(maxEntries = 2)
        cache["a"] = "A"
        cache["b"] = "B"
        assertEquals("A", cache["a"])
        cache["c"] = "C"
        assertNull(cache["b"])
        assertEquals("A", cache["a"])
        assertEquals("C", cache["c"])
        assertEquals(2, cache.size)
    }

    @Test
    fun `weight cap evicts until within budget but keeps the newest entry`() {
        val cache = MetaCacheLru<Int>(maxEntries = 30, maxWeight = 10, weigh = { it })
        cache["big"] = 8
        cache["next"] = 8
        assertNull(cache["big"])
        assertEquals(8, cache["next"])
        // A single entry heavier than the cap is kept (evicting it would
        // make the on-screen title uncacheable).
        cache["huge"] = 50
        assertEquals(50, cache["huge"])
        assertEquals(1, cache.size)
    }

    @Test
    fun `retainOnly keeps only the active title and clear empties`() {
        val cache = MetaCacheLru<String>(maxEntries = 30)
        cache["a"] = "A"
        cache["b"] = "B"
        cache.retainOnly("b")
        assertNull(cache["a"])
        assertEquals("B", cache["b"])
        cache.retainOnly(null)
        assertEquals(0, cache.size)
        cache["a"] = "A"
        cache.clear()
        assertEquals(0, cache.size)
    }

    @Test
    fun `update replaces atomically and reweighs`() {
        val cache = MetaCacheLru<Int>(maxEntries = 30, maxWeight = 5, weigh = { it })
        cache["a"] = 3
        cache.update("a") { (it ?: 0) + 1 }
        assertEquals(4, cache["a"])
        cache.update("b") { 4 }
        assertNull(cache["a"])
        assertEquals(4, cache["b"])
    }
}
