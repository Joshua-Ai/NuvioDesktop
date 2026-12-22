package com.nuvio.app.features.library

import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LibraryPersistCoalescerTest {

    @Test
    fun `burst coalesces to the newest snapshot per profile`() = runTest {
        val written = mutableListOf<Pair<Int, Long>>()
        val coalescer = LibraryPersistCoalescer(backgroundScope, debounceMs = 200L) { snapshot ->
            val commit: () -> Unit = { written += snapshot.token.profileId to snapshot.revision }
            commit
        }

        coalescer.schedule(snapshot(profileId = 1, revision = 1L))
        coalescer.schedule(snapshot(profileId = 1, revision = 2L))
        coalescer.schedule(snapshot(profileId = 2, revision = 1L))
        advanceTimeBy(201L)
        runCurrent()

        assertEquals(setOf(1 to 2L, 2 to 1L), written.toSet())
    }

    @Test
    fun `invalidate drops the pending write so deletion cannot be resurrected`() = runTest {
        val written = mutableListOf<Int>()
        val coalescer = LibraryPersistCoalescer(backgroundScope, debounceMs = 200L) { snapshot ->
            val commit: () -> Unit = { written += snapshot.token.profileId }
            commit
        }

        coalescer.schedule(snapshot(profileId = 3, revision = 1L))
        var removed = false
        coalescer.invalidate(3) { removed = true }
        advanceTimeBy(201L)
        runCurrent()

        assertTrue(removed)
        assertTrue(written.isEmpty())

        // A recreated profile reusing the index can persist again.
        coalescer.schedule(snapshot(profileId = 3, revision = 2L))
        advanceTimeBy(201L)
        runCurrent()
        assertEquals(listOf(3), written)
    }

    @Test
    fun `invalidateAll drops every pending write`() = runTest {
        val written = mutableListOf<Int>()
        val coalescer = LibraryPersistCoalescer(backgroundScope, debounceMs = 200L) { snapshot ->
            val commit: () -> Unit = { written += snapshot.token.profileId }
            commit
        }

        coalescer.schedule(snapshot(profileId = 1, revision = 1L))
        coalescer.schedule(snapshot(profileId = 2, revision = 1L))
        coalescer.invalidateAll {}
        advanceTimeBy(201L)
        runCurrent()

        assertTrue(written.isEmpty())
    }

    private fun snapshot(profileId: Int, revision: Long): LibraryLocalSnapshot =
        LibraryLocalSnapshot(
            token = LibraryProfileToken(profileId = profileId, generation = 1L),
            revision = revision,
            contentRevision = revision,
            hasLoaded = true,
            isLoading = false,
            items = emptyList(),
            deltaCursorEventId = 0L,
            deltaInitialized = false,
            pendingUpsertKeys = emptyList(),
            pendingDeleteKeys = emptyList(),
        )
}
