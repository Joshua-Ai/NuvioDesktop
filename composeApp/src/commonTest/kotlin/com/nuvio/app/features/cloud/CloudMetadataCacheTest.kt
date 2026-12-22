package com.nuvio.app.features.cloud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CloudMetadataCacheTest {
    private fun meta(
        tmdbId: Int = 1,
        checkedAtMs: Long = 0,
        manual: Boolean = false,
    ) = CloudTitleMeta(tmdbId = tmdbId, checkedAtMs = checkedAtMs, manual = manual)

    @Test
    fun `under cap is unchanged`() {
        val metas = mapOf("a" to meta(), "b" to meta())
        assertEquals(metas, pruneCloudMetas(metas, maxEntries = 2))
    }

    @Test
    fun `manual fix-match entries are never evicted`() {
        val metas = mapOf(
            "manual-old" to meta(checkedAtMs = 1, manual = true),
            "manual-unmatched" to meta(tmdbId = 0, checkedAtMs = 2, manual = true),
            "found-new" to meta(checkedAtMs = 100),
            "found-old" to meta(checkedAtMs = 50),
        )
        val pruned = pruneCloudMetas(metas, maxEntries = 3)
        assertEquals(setOf("manual-old", "manual-unmatched", "found-new"), pruned.keys)
    }

    @Test
    fun `not-found entries evict before found, oldest first`() {
        val metas = mapOf(
            "not-found-new" to meta(tmdbId = 0, checkedAtMs = 100),
            "found-old" to meta(checkedAtMs = 10),
            "found-new" to meta(checkedAtMs = 90),
        )
        val pruned = pruneCloudMetas(metas, maxEntries = 2)
        assertEquals(setOf("found-old", "found-new"), pruned.keys)
    }

    @Test
    fun `manual entries may exceed the cap alone`() {
        val metas = (1..5).associate { "m$it" to meta(checkedAtMs = it.toLong(), manual = true) } +
            ("auto" to meta(checkedAtMs = 100))
        val pruned = pruneCloudMetas(metas, maxEntries = 2)
        assertEquals(5, pruned.size)
        assertTrue(pruned.values.all { it.manual })
    }
}
