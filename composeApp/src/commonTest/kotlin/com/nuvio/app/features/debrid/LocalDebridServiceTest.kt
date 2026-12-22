package com.nuvio.app.features.debrid

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LocalDebridServiceTest {
    private val canonical = "7db44b3713094e622246b715de410bb9b6d91230"
    private val requested = "b72ca5570c56c2387526b6aab184f0cf0075cff0"

    @Test
    fun exactMatchesStayUntouchedWithoutExtraRequests() = runTest {
        val cached = mapOf("abc123" to LocalDebridCachedItem(name = "exact.mkv", size = 1L))

        val resolved = resolveTorboxAliasMatches(cached, listOf("abc123")) {
            error("no extra request expected")
        }

        assertEquals(cached, resolved)
    }

    @Test
    fun singleAliasedAnswerMapsBackToTheRequestedHash() = runTest {
        val item = LocalDebridCachedItem(name = "aliased.mkv", size = 2L)

        val resolved = resolveTorboxAliasMatches(mapOf(canonical to item), listOf(requested)) {
            error("no extra request expected")
        }

        assertEquals(mapOf(requested to item), resolved)
    }

    @Test
    fun onlyTheHashesMissingFromABatchAreAskedAgain() = runTest {
        val exact = LocalDebridCachedItem(name = "exact.mkv", size = 3L)
        val aliased = LocalDebridCachedItem(name = "aliased.mkv", size = 2L)
        val asked = mutableListOf<String>()

        val resolved = resolveTorboxAliasMatches(
            cached = mapOf("abc123" to exact, canonical to aliased),
            requestedHashes = listOf("abc123", requested),
        ) { hash ->
            asked += hash
            mapOf(canonical to aliased)
        }

        assertEquals(listOf(requested), asked)
        assertEquals(mapOf("abc123" to exact, canonical to aliased, requested to aliased), resolved)
    }

    @Test
    fun oneAliasHitDoesNotFanOutToEveryMissingHash() = runTest {
        val aliased = LocalDebridCachedItem(name = "aliased.mkv", size = 2L)
        val requestedHashes = (0 until 200).map { "hash$it" }
        val asked = mutableListOf<String>()

        val resolved = resolveTorboxAliasMatches(
            cached = mapOf(canonical to aliased),
            requestedHashes = requestedHashes,
        ) { hash ->
            asked += hash
            null
        }

        // Capped at the minimum probe budget, earliest hashes first, instead
        // of one request per missing hash.
        assertEquals(requestedHashes.take(TORBOX_ALIAS_MIN_PROBES), asked)
        assertEquals(mapOf(canonical to aliased), resolved)
    }

    @Test
    fun probeBudgetScalesWithTheUnknownKeyCount() = runTest {
        val item = LocalDebridCachedItem(name = "aliased.mkv", size = 2L)
        val cached = (0 until 30).associate { "canonical$it" to item }
        val asked = mutableListOf<String>()

        resolveTorboxAliasMatches(
            cached = cached,
            requestedHashes = (0 until 100).map { "hash$it" },
        ) { hash ->
            asked += hash
            null
        }

        assertEquals(30, asked.size)
    }

    @Test
    fun probingStopsOnceEveryUnknownKeyIsMatched() = runTest {
        val aliased = LocalDebridCachedItem(name = "aliased.mkv", size = 2L)
        val requestedHashes = (0 until 100).map { "hash$it" }
        val asked = mutableListOf<String>()

        val resolved = resolveTorboxAliasMatches(
            cached = mapOf(canonical to aliased),
            requestedHashes = requestedHashes,
        ) { hash ->
            asked += hash
            if (hash == requestedHashes.first()) mapOf(canonical to aliased) else null
        }

        // Only the first concurrency chunk is probed before the single
        // unknown key is accounted for.
        assertEquals(requestedHashes.take(TORBOX_ALIAS_PROBE_CONCURRENCY), asked)
        assertEquals(aliased, resolved[requestedHashes.first()])
    }

    @Test
    fun aliasProbesAreConcurrencyCapped() = runTest {
        val aliased = LocalDebridCachedItem(name = "aliased.mkv", size = 2L)
        var inFlight = 0
        var maxInFlight = 0

        resolveTorboxAliasMatches(
            cached = mapOf(canonical to aliased),
            requestedHashes = (0 until 100).map { "hash$it" },
        ) {
            inFlight++
            if (inFlight > maxInFlight) maxInFlight = inFlight
            delay(10)
            inFlight--
            null
        }

        assertTrue(maxInFlight in 2..TORBOX_ALIAS_PROBE_CONCURRENCY, "maxInFlight=$maxInFlight")
    }
}
