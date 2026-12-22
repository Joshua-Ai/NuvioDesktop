package com.nuvio.app.features.debrid

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

internal data class LocalDebridCachedItem(
    val name: String?,
    val size: Long?,
)

internal object LocalDebridService {
    suspend fun checkCached(
        account: DebridServiceCredential,
        hashes: List<String>,
    ): Map<String, LocalDebridCachedItem>? {
        // Chunked: one unchunked request for every hash can exceed the HTTP
        // response cap, and a truncated answer must not read as "nothing is
        // cached" (debrid-final2 D5). Any failed chunk fails the whole check
        // (null -> UNKNOWN upstream) rather than mislabelling its hashes.
        val normalized = hashes.map { it.trim().lowercase() }.filter { it.isNotBlank() }.distinct()
        if (normalized.isEmpty()) return emptyMap()
        val merged = mutableMapOf<String, LocalDebridCachedItem>()
        for (chunk in normalized.chunked(CACHE_CHECK_CHUNK_SIZE)) {
            val part = when (account.provider.id) {
                DebridProviders.TORBOX_ID -> checkTorboxCached(account.apiKey, chunk)
                DebridProviders.PREMIUMIZE_ID -> checkPremiumizeCached(account.apiKey, chunk)
                else -> return null
            } ?: return null
            merged.putAll(part)
        }
        return merged
    }

    suspend fun isCached(account: DebridServiceCredential, hash: String): Boolean? {
        val normalizedHash = hash.trim().lowercase().takeIf { it.isNotBlank() } ?: return null
        return checkCached(account, listOf(normalizedHash))?.containsKey(normalizedHash)
    }

    private suspend fun checkTorboxCached(
        apiKey: String,
        hashes: List<String>,
    ): Map<String, LocalDebridCachedItem>? {
        val normalizedHashes = hashes
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() }
            .distinct()
        if (normalizedHashes.isEmpty()) return emptyMap()
        val cached = requestTorboxCached(apiKey, normalizedHashes) ?: return null
        return resolveTorboxAliasMatches(cached, normalizedHashes) { hash ->
            requestTorboxCached(apiKey, listOf(hash))
        }
    }

    private suspend fun requestTorboxCached(
        apiKey: String,
        hashes: List<String>,
    ): Map<String, LocalDebridCachedItem>? =
        try {
            val response = TorboxApiClient.checkCached(apiKey = apiKey, hashes = hashes)
            // A successful status with an undecodable/truncated body is
            // UNKNOWN (null), never an empty map reading as NOT_CACHED.
            if (!response.isSuccessful || response.body == null || response.body.success == false) {
                null
            } else {
                response.body.data.orEmpty().mapKeys { it.key.lowercase() }.mapValues { (_, value) ->
                    LocalDebridCachedItem(
                        name = value.name,
                        size = value.size,
                    )
                }
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            null
        }

    private suspend fun checkPremiumizeCached(
        apiKey: String,
        hashes: List<String>,
    ): Map<String, LocalDebridCachedItem>? =
        try {
            val normalizedHashes = hashes
                .map { it.trim().lowercase() }
                .filter { it.isNotBlank() }
                .distinct()
            if (normalizedHashes.isEmpty()) return emptyMap()
            val sources = normalizedHashes.map { hash -> "magnet:?xt=urn:btih:$hash" }
            val response = PremiumizeApiClient.checkCache(apiKey = apiKey, items = sources)
            val body = response.body
            if (!response.isSuccessful || body == null || body.status.equals("error", ignoreCase = true)) {
                null
            } else {
                normalizedHashes.mapIndexedNotNull { index, hash ->
                    if (body.response?.getOrNull(index) != true) return@mapIndexedNotNull null
                    hash to LocalDebridCachedItem(
                        name = body.filename?.getOrNull(index),
                        size = body.filesize?.getOrNull(index)?.asLongOrNull(),
                    )
                }.toMap()
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            null
        }
}

private fun kotlinx.serialization.json.JsonElement?.asLongOrNull(): Long? {
    val primitive = this as? JsonPrimitive ?: return null
    return primitive.longOrNull ?: primitive.content.toLongOrNull()
}

/** Hashes per cache-check request; bounds request and response size (D5). */
internal const val CACHE_CHECK_CHUNK_SIZE = 100

/** Minimum number of single-hash probes spent hunting alias matches per batch. */
internal const val TORBOX_ALIAS_MIN_PROBES = 20

/** Alias probes run in chunks of this size, bounding concurrent requests. */
internal const val TORBOX_ALIAS_PROBE_CONCURRENCY = 4

/**
 * TorBox matches hashes through its alternative-hash index and answers with the
 * canonical hash as key, so an alias hit would otherwise read as a cache miss.
 *
 * Probing every hash missing from the batch answer to find which one(s) the
 * unknown keys belong to fans out unbounded: one alias hit in a 200-hash
 * search used to fire ~190 concurrent single-hash requests, most of them
 * re-asking about hashes the batch already answered "not cached" for. The
 * probe budget is therefore capped: at most [TORBOX_ALIAS_MIN_PROBES] probes,
 * scaled up to the unknown-key count when a batch legitimately contains more
 * alias hits than that, at most [TORBOX_ALIAS_PROBE_CONCURRENCY] at a time,
 * stopping as soon as every unknown key has been matched. Missing hashes are
 * probed in request order, so the earliest (highest-priority) streams win the
 * budget; an alias beyond the budget reads as not cached here but still
 * resolves on click via `add_only_if_cached`.
 */
internal suspend fun resolveTorboxAliasMatches(
    cached: Map<String, LocalDebridCachedItem>,
    requestedHashes: List<String>,
    fetchCached: suspend (String) -> Map<String, LocalDebridCachedItem>? = { null },
): Map<String, LocalDebridCachedItem> {
    val requested = requestedHashes.distinct()
    val requestedSet = requested.toSet()
    val unknownKeys = cached.keys.filterTo(mutableSetOf()) { it !in requestedSet }
    if (unknownKeys.isEmpty()) return cached
    // One requested hash: every returned entry can only be its match.
    if (requested.size == 1) {
        val item = cached.values.firstOrNull() ?: return cached
        return mapOf(requested.single() to item)
    }
    val resolved = cached.toMutableMap()
    val missing = requested.filter { it !in resolved }
    val probeBudget = minOf(missing.size, maxOf(TORBOX_ALIAS_MIN_PROBES, unknownKeys.size))
    val matchedUnknownKeys = mutableSetOf<String>()
    for (chunk in missing.take(probeBudget).chunked(TORBOX_ALIAS_PROBE_CONCURRENCY)) {
        if (matchedUnknownKeys.size >= unknownKeys.size) break
        val matches = coroutineScope {
            chunk.map { hash ->
                async {
                    val entry = try {
                        fetchCached(hash)?.entries?.firstOrNull()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        null
                    }
                    hash to entry
                }
            }.awaitAll()
        }
        matches.forEach { (hash, entry) ->
            if (entry != null) {
                resolved[hash] = entry.value
                if (entry.key in unknownKeys) matchedUnknownKeys += entry.key
            }
        }
    }
    return resolved
}
