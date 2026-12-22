package com.nuvio.app.features.player

import com.nuvio.app.features.p2p.P2pStreamingState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class PlayerUiPerfTest {

    private fun streaming(
        downloadSpeed: Long,
        downloadedBytes: Long,
        peers: Int = 10,
    ) = P2pStreamingState.Streaming(
        localUrl = "http://127.0.0.1/stream",
        downloadSpeed = downloadSpeed,
        uploadSpeed = 0L,
        peers = peers,
        seeds = 5,
        bufferProgress = 0.5f,
        totalProgress = 0.25f,
        downloadedBytes = downloadedBytes,
    )

    @Test
    fun statsThatRenderIdenticallyQuantizeEqual() {
        val first = streaming(downloadSpeed = 1_500_000L, downloadedBytes = 5_000_000L)
        val second = streaming(downloadSpeed = 1_510_000L, downloadedBytes = 5_010_000L)
        assertEquals(first.quantizedForPlayerUi(), second.quantizedForPlayerUi())
    }

    @Test
    fun statsAreThrottledButStructuralChangesAreImmediate() = runTest {
        val upstream = MutableStateFlow<P2pStreamingState>(P2pStreamingState.Idle)
        val emitted = mutableListOf<P2pStreamingState>()
        backgroundScope.launch {
            upstream.playerUiStates(statsIntervalMs = 60_000L).collect { emitted.add(it) }
        }
        runCurrent()
        assertEquals(listOf<P2pStreamingState>(P2pStreamingState.Idle), emitted)

        // Entering Streaming is structural: immediate.
        val first = streaming(downloadSpeed = 2_000_000L, downloadedBytes = 1_000_000L)
        upstream.value = first
        runCurrent()
        assertEquals(2, emitted.size)
        assertEquals(first.quantizedForPlayerUi(), emitted.last())

        // Pure stats publishes inside the interval are held back, and only
        // the latest one is flushed when the interval elapses.
        upstream.value = streaming(downloadSpeed = 3_000_000L, downloadedBytes = 2_000_000L)
        runCurrent()
        val latest = streaming(downloadSpeed = 4_000_000L, downloadedBytes = 3_000_000L, peers = 12)
        upstream.value = latest
        runCurrent()
        assertEquals(2, emitted.size)

        advanceTimeBy(60_001L)
        runCurrent()
        assertEquals(3, emitted.size)
        assertEquals(latest.quantizedForPlayerUi(), emitted.last())

        // An error never waits for the stats interval.
        upstream.value = P2pStreamingState.Error("boom")
        runCurrent()
        assertEquals(P2pStreamingState.Error("boom"), emitted.last())
    }

    @Test
    fun builderMemoHitsOnlyOnMatchingKeys() {
        val memo = PlayerBuilderMemo()
        val groups = listOf("a", "b")
        assertEquals(null, memo.cached<List<String>>(IdentityKey(groups), "all"))
        val stored = memo.store(listOf("item"), IdentityKey(groups), "all")
        assertEquals(stored, memo.cached<List<String>>(IdentityKey(groups), "all"))
        // A fresh list instance is a different input even when equal.
        assertEquals(null, memo.cached<List<String>>(IdentityKey(listOf("a", "b")), "all"))
        assertEquals(null, memo.cached<List<String>>(IdentityKey(groups), "other"))
    }
}
