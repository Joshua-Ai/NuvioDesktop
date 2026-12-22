package com.nuvio.app.features.streams

import android.app.Application
import com.nuvio.app.features.servers.ServerStreamSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StreamSearchSessionsTest {
    private var loads = 0

    @Before
    fun reset() = runBlocking {
        StreamSearchSessions.clear()
        loads = 0
    }

    @Test
    fun aSecondSearchForTheSameEpisodeReusesTheResults() = runBlocking {
        val first = StreamSearchSessions.search(PROFILE, targets(), forceRefresh = false).toList()
        val second = StreamSearchSessions.search(PROFILE, targets(), forceRefresh = false).toList()

        assertEquals(1, loads)
        assertEquals(first, second)
    }

    @Test
    fun forceRefreshStartsANewSearch() = runBlocking {
        StreamSearchSessions.search(PROFILE, targets(), forceRefresh = false).toList()
        StreamSearchSessions.search(PROFILE, targets(), forceRefresh = true).toList()

        assertEquals(2, loads)
    }

    @Test
    fun anotherEpisodeIsASeparateSearch() = runBlocking {
        StreamSearchSessions.search(PROFILE, targets(episode = 1), forceRefresh = false).toList()
        StreamSearchSessions.search(PROFILE, targets(episode = 2), forceRefresh = false).toList()

        assertEquals(2, loads)
    }

    @Test
    fun anotherProfileIsASeparateSearch() = runBlocking {
        StreamSearchSessions.search(PROFILE, targets(), forceRefresh = false).toList()
        StreamSearchSessions.search(PROFILE + 1, targets(), forceRefresh = false).toList()

        assertEquals(2, loads)
    }

    @Test
    fun aChangedSourceSetupIsASeparateSearch() = runBlocking {
        StreamSearchSessions.search(PROFILE, targets(), forceRefresh = false).toList()
        StreamSearchSessions.search(PROFILE, targets(sourceId = "server:other"), forceRefresh = false).toList()

        assertEquals(2, loads)
    }

    @Test
    fun cancellingInFlightSessionsKeepsCompletedResultsCached() = runBlocking {
        val first = StreamSearchSessions.search(PROFILE, targets(), forceRefresh = false).toList()

        StreamSearchSessions.cancelInFlightSessions()
        val second = StreamSearchSessions.search(PROFILE, targets(), forceRefresh = false).toList()

        assertEquals(1, loads)
        assertEquals(first, second)
    }

    @Test
    fun cancellingInFlightSessionsStopsTheSearchAndDoesNotJoinTheDeadSession() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val blockingTargets = StreamSearchTargets(
            type = "series",
            videoId = "tt2026:1:1",
            season = 1,
            episode = 1,
            streamAddons = emptyList(),
            serverSources = listOf(
                ServerStreamSource(addonId = "server:test", addonName = "Server", preferred = false) {
                    loads++
                    started.complete(Unit)
                    release.await()
                    listOf(StreamItem(name = "1080p", url = "https://example.com/1.mkv", addonName = "Server", addonId = "server:test"))
                },
            ),
            pluginProviderGroups = emptyList(),
        )
        val inFlight = async {
            StreamSearchSessions.search(PROFILE, blockingTargets, forceRefresh = false).toList()
        }
        withTimeout(5_000) { started.await() }

        // Leftover-work cancellation at player entry: the collector completes
        // with whatever arrived instead of the search running on behind the
        // player, and the next search starts fresh rather than joining the
        // cancelled session.
        StreamSearchSessions.cancelInFlightSessions()
        withTimeout(5_000) { inFlight.await() }
        release.complete(Unit)
        StreamSearchSessions.search(PROFILE, blockingTargets, forceRefresh = false).toList()

        assertEquals(2, loads)
    }

    private fun targets(episode: Int = 1, sourceId: String = "server:test") = StreamSearchTargets(
        type = "series",
        videoId = "tt2026:1:$episode",
        season = 1,
        episode = episode,
        streamAddons = emptyList(),
        serverSources = listOf(
            ServerStreamSource(addonId = sourceId, addonName = "Server", preferred = false) {
                loads++
                listOf(StreamItem(name = "1080p", url = "https://example.com/$episode.mkv", addonName = "Server", addonId = sourceId))
            },
        ),
        pluginProviderGroups = emptyList(),
    )

    private companion object {
        const val PROFILE = 1
    }
}
