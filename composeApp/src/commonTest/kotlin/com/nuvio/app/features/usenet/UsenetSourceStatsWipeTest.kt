package com.nuvio.app.features.usenet

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UsenetSourceStatsWipeTest {
    private class FakeStorage : UsenetStatsStorage {
        var stored: String? = null
        var clearAllCalls = 0
        override fun load(): String? = stored
        override fun save(value: String) { stored = value }
        override fun clear() { stored = null }
        override fun clearAll() { clearAllCalls += 1; stored = null }
        override fun loadPreference(name: String): String? = null
        override fun savePreference(name: String, value: String) = Unit
    }

    @Test
    fun `wipe queues its storage clear after an already queued save`() {
        val storage = FakeStorage()
        val queue = mutableListOf<() -> Unit>()
        val stats = UsenetSourceStats(storage, now = { 1_000_000L }, offsetMs = { 0L }) { queue.add(it) }

        stats.indexerRequest("idx", null, RequestOutcome.ANSWERED, 5)
        stats.flush()
        stats.wipe()
        // Nothing has run yet: the clear must not jump the queue (U2), or the
        // queued save landing after it would resurrect the wiped stats.
        assertEquals(0, storage.clearAllCalls)
        queue.forEach { it() }
        assertEquals(1, storage.clearAllCalls)
        assertNull(storage.stored)
        assertNull(stats.indexer("idx", StatsPeriod.ALL_TIME, StatsContent.ALL))
    }

    @Test
    fun `forgetCredentials drops attributions without touching counts`() {
        val storage = FakeStorage()
        val stats = UsenetSourceStats(storage, now = { 1_000_000L }, offsetMs = { 0L }) { it() }

        stats.remember(listOf("https://indexer.example/nzb?apikey=secret"), "idx", null)
        stats.forgetCredentials()
        stats.grabbed("https://indexer.example/nzb?apikey=secret")

        assertNull(stats.indexer("idx", StatsPeriod.ALL_TIME, StatsContent.ALL))
    }
}
