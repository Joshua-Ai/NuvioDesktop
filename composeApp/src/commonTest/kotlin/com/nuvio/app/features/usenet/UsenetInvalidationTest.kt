package com.nuvio.app.features.usenet

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UsenetInvalidationTest {
    private class FakeStorage : UsenetStatsStorage {
        var stored: String? = null
        override var generation = 0
        override fun load(): String? = stored
        override fun save(value: String) { stored = value }
        override fun clear() { stored = null }
        override fun clearAll() { stored = null; generation += 1 }
        override fun loadPreference(name: String): String? = null
        override fun savePreference(name: String, value: String) = Unit
    }

    @Test
    fun `a read landing before the queued wipe clear does not resurrect counts`() {
        val storage = FakeStorage()
        val queue = mutableListOf<() -> Unit>()
        val stats = UsenetSourceStats(storage, now = { 1_000_000L }, offsetMs = { 0L }) { queue.add(it) }

        stats.indexerRequest("idx", null, RequestOutcome.ANSWERED, 5)
        stats.flush()
        queue.forEach { it() }
        queue.clear()

        stats.wipe()
        // The clear is still queued; this read must see empty counts, not
        // reload the pre-wipe snapshot still sitting in storage (U2).
        assertNull(stats.indexer("idx", StatsPeriod.ALL_TIME, StatsContent.ALL))
        queue.forEach { it() }
        assertNull(storage.stored)
        assertNull(stats.indexer("idx", StatsPeriod.ALL_TIME, StatsContent.ALL))
    }

    @Test
    fun `stale indexers are those removed rotated or disabled`() {
        val kept = UsenetIndexer(id = "a", name = "A", apiUrl = "https://a.example", apiKey = "k1")
        val renamed = kept.copy(name = "A2", priority = 5)
        val rotated = UsenetIndexer(id = "b", name = "B", apiUrl = "https://b.example", apiKey = "k2")
        val rotatedNew = rotated.copy(apiKey = "k3")
        val removed = UsenetIndexer(id = "c", name = "C", apiUrl = "https://c.example", apiKey = "k4")
        val disabled = UsenetIndexer(id = "d", name = "D", apiUrl = "https://d.example", apiKey = "k5")

        val stale = staleIndexers(
            previous = listOf(kept, rotated, removed, disabled),
            updated = listOf(renamed, rotatedNew, disabled.copy(enabled = false)),
        )

        assertEquals(listOf("b", "c", "d"), stale.map { it.id })
    }
}
