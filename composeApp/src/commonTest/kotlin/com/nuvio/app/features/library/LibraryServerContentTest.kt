package com.nuvio.app.features.library

import com.nuvio.app.features.servers.FakeServerProvider
import com.nuvio.app.features.servers.ServerFailure
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.servers.installFakeServer
import com.nuvio.app.features.servers.removeFakeServer
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LibraryServerContentTest {
    @AfterTest
    fun tearDown() = removeFakeServer()

    @Test
    fun loadsAShelfForEverySelectedLibrary() = runTest {
        installFakeServer(FakeServerProvider(movieCount = 5))

        val shelves = loadServerShelves()

        assertEquals(listOf("Box · Movies", "Box · Shows"), shelves.map { it.ref.title })
        assertTrue(shelves.all { it.failure == null && it.section?.items?.size == 5 && it.section?.hasMore == false })
    }

    @Test
    fun reportsAFailingLibraryWithoutHidingTheOthers() = runTest {
        installFakeServer(FakeServerProvider(movieCount = 5).apply { failingLibraries += "20" })

        val (movies, shows) = loadServerShelves()

        assertEquals(5, movies.section?.items?.size)
        assertNull(shows.section)
        assertEquals(ServerFailure.UNREACHABLE, shows.failure)
    }

    @Test
    fun publishesShelvesIncrementally() = runTest {
        installFakeServer(FakeServerProvider(movieCount = 5))
        val partials = mutableListOf<List<LibraryServerShelf>>()

        val shelves = loadServerShelves(onPartialShelves = { partials += it })

        assertEquals(2, shelves.size)
        // At least the first completed shelf is published before the
        // full result, and partials only grow.
        assertTrue(partials.isNotEmpty())
        assertTrue(partials.zipWithNext().all { (a, b) -> b.size >= a.size })
        assertTrue(partials.all { partial -> partial.all { it.section?.items?.isNotEmpty() == true } })
    }

    @Test
    fun skipsDisabledServers() = runTest {
        val connection = installFakeServer()
        ServerRepository.setEnabled(connection.id, false)

        assertTrue(loadServerShelves().isEmpty())
    }
}
