package com.nuvio.app.features.debrid

import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamDebridCacheState
import com.nuvio.app.features.streams.StreamDebridCacheStatus
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.epochMs
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/** One hash's cache-check answer; [known] false means the check failed (UNKNOWN, never NOT_CACHED). */
internal data class AvailabilityOutcome(
    val item: LocalDebridCachedItem?,
    val known: Boolean,
)

/**
 * Short-lived LRU of hash -> cache state, keyed by provider + key fingerprint
 * + hash (debrid-final2 D6). The same hash arriving from several addons, a
 * reopened search, or batch downloads re-checking per episode must not each
 * spend a provider request. Only known answers are stored; a failed check
 * (UNKNOWN) is never memoised, so the next group can retry it.
 */
internal class DebridAvailabilityMemo(
    private val maxEntries: Int = MAX_MEMO_ENTRIES,
    private val ttlMs: Long = MEMO_TTL_MS,
) {
    private data class Entry(val item: LocalDebridCachedItem?, val atMs: Long)

    private val guard = SynchronizedObject()
    // Insertion-ordered; hits re-insert at the tail, head is evicted first.
    private val entries = mutableMapOf<String, Entry>()

    fun get(key: String, nowMs: Long): AvailabilityOutcome? = synchronized(guard) {
        val entry = entries[key] ?: return@synchronized null
        if (nowMs - entry.atMs !in 0..ttlMs) {
            entries.remove(key)
            return@synchronized null
        }
        entries.remove(key)
        entries[key] = entry
        AvailabilityOutcome(item = entry.item, known = true)
    }

    fun put(key: String, item: LocalDebridCachedItem?, nowMs: Long) {
        synchronized(guard) {
            entries.remove(key)
            entries[key] = Entry(item, nowMs)
            while (entries.size > maxEntries) {
                entries.remove(entries.keys.first())
            }
        }
    }

    fun clear() {
        synchronized(guard) { entries.clear() }
    }

    companion object {
        const val MAX_MEMO_ENTRIES = 512
        const val MEMO_TTL_MS = 5 * 60 * 1_000L
    }
}

object LocalDebridAvailabilityService {
    private val memo = DebridAvailabilityMemo()
    private val inFlightGuard = SynchronizedObject()
    private val inFlight = mutableMapOf<String, CompletableDeferred<AvailabilityOutcome>>()

    /** Profile switch / wipe / delete, via the resolver's clear hook: no answer outlives its key. */
    fun clearMemo() {
        memo.clear()
        // In-flight checks are left to finish for their callers; their keys
        // carry the old key's fingerprint, so nothing can join or reuse them
        // under a different account, and checkHashes only memoises while the
        // account still matches (see below).
    }

    fun hasPendingCacheCheck(
        groups: List<AddonStreamGroup>,
        eligibleGroupIds: Set<String>? = null,
    ): Boolean {
        cacheCheckAccount() ?: return false
        return groups
            .filter { group -> eligibleGroupIds == null || group.addonId in eligibleGroupIds }
            .any { group ->
                group.streams.any { stream ->
                    stream.localAvailabilityHash() != null &&
                        stream.debridCacheStatus?.state !in FINAL_CACHE_STATES
                }
            }
    }

    fun markChecking(
        groups: List<AddonStreamGroup>,
        eligibleGroupIds: Set<String>? = null,
    ): List<AddonStreamGroup> {
        val account = cacheCheckAccount() ?: return groups
        return groups.updateAvailabilityStatus(eligibleGroupIds) { stream ->
            if (stream.localAvailabilityHash() == null || stream.debridCacheStatus?.state == StreamDebridCacheState.CACHED) {
                stream
            } else {
                stream.copy(
                    debridCacheStatus = StreamDebridCacheStatus(
                        providerId = account.provider.id,
                        providerName = account.provider.displayName,
                        state = StreamDebridCacheState.CHECKING,
                    ),
                )
            }
        }
    }

    suspend fun annotateCachedAvailability(
        groups: List<AddonStreamGroup>,
        eligibleGroupIds: Set<String>? = null,
    ): List<AddonStreamGroup> {
        val account = cacheCheckAccount() ?: return groups
        val hashes = groups
            .filter { group -> eligibleGroupIds == null || group.addonId in eligibleGroupIds }
            .flatMap { group ->
                group.streams.mapNotNull { stream ->
                    stream.localAvailabilityHash()
                        ?.takeUnless { stream.debridCacheStatus?.state in FINAL_CACHE_STATES }
                }
            }
            .distinct()
        if (hashes.isEmpty()) return groups

        val outcomes = checkHashes(account, hashes)

        return groups.updateAvailabilityStatus(eligibleGroupIds) { stream ->
            val hash = stream.localAvailabilityHash() ?: return@updateAvailabilityStatus stream
            if (stream.debridCacheStatus?.state in FINAL_CACHE_STATES) return@updateAvailabilityStatus stream
            val outcome = outcomes[hash]
            stream.copy(
                debridCacheStatus = StreamDebridCacheStatus(
                    providerId = account.provider.id,
                    providerName = account.provider.displayName,
                    state = when {
                        outcome == null || !outcome.known -> StreamDebridCacheState.UNKNOWN
                        outcome.item == null -> StreamDebridCacheState.NOT_CACHED
                        else -> StreamDebridCacheState.CACHED
                    },
                    cachedName = outcome?.item?.name,
                    cachedSize = outcome?.item?.size,
                ),
            )
        }
    }

    /**
     * Identifies the account used for cache checks, without the raw key, so a source search
     * checked with another account or none is not reused. 64-bit fingerprint,
     * as in the resolver's cache key: a 32-bit hashCode collision would reuse
     * another key's checked session.
     */
    fun cacheCheckConfiguration(): String =
        cacheCheckAccount()?.let { account -> "${account.provider.id}:${account.apiKey.trim().stableFingerprint()}" } ?: "none"

    suspend fun isCached(hash: String): Boolean? {
        val account = cacheCheckAccount() ?: return null
        val normalized = hash.trim().lowercase().takeIf { it.isNotBlank() } ?: return null
        val outcome = checkHashes(account, listOf(normalized))[normalized] ?: return null
        return if (outcome.known) outcome.item != null else null
    }

    /**
     * Memoised, in-flight-deduped cache check (D6): hashes already answered
     * within the TTL are not re-asked, and a hash another group is checking
     * right now is awaited instead of checked twice. This coroutine leads
     * only the hashes nobody else claimed, and computes them before awaiting
     * anyone else's, so overlapping batches cannot deadlock each other.
     */
    private suspend fun checkHashes(
        account: DebridServiceCredential,
        hashes: List<String>,
    ): Map<String, AvailabilityOutcome> {
        val accountKey = "${account.provider.id}:${account.apiKey.trim().stableFingerprint()}"
        val prefix = "$accountKey:"
        val outcomes = mutableMapOf<String, AvailabilityOutcome>()
        val remaining = mutableListOf<String>()
        val now = epochMs()
        for (hash in hashes) {
            val hit = memo.get(prefix + hash, now)
            if (hit != null) outcomes[hash] = hit else remaining += hash
        }
        if (remaining.isEmpty()) return outcomes

        val leaderHashes = mutableListOf<String>()
        val leaderDeferreds = mutableMapOf<String, CompletableDeferred<AvailabilityOutcome>>()
        val waiters = mutableMapOf<String, CompletableDeferred<AvailabilityOutcome>>()
        synchronized(inFlightGuard) {
            for (hash in remaining) {
                val existing = inFlight[prefix + hash]
                if (existing != null) {
                    waiters[hash] = existing
                } else {
                    val deferred = CompletableDeferred<AvailabilityOutcome>()
                    inFlight[prefix + hash] = deferred
                    leaderHashes += hash
                    leaderDeferreds[hash] = deferred
                }
            }
        }

        if (leaderHashes.isNotEmpty()) {
            var cancelled: CancellationException? = null
            val cached = try {
                LocalDebridService.checkCached(account = account, hashes = leaderHashes)
            } catch (error: CancellationException) {
                cancelled = error
                null
            } catch (_: Exception) {
                null
            }
            // A clear/profile switch during the check must not let the old
            // key's answers back into the memo.
            val stillCurrentAccount = cacheCheckConfiguration() == accountKey
            val finishedAt = epochMs()
            synchronized(inFlightGuard) {
                for (hash in leaderHashes) {
                    if (inFlight[prefix + hash] === leaderDeferreds[hash]) {
                        inFlight.remove(prefix + hash)
                    }
                }
            }
            for (hash in leaderHashes) {
                val outcome = if (cached == null) {
                    AvailabilityOutcome(item = null, known = false)
                } else {
                    AvailabilityOutcome(item = cached[hash], known = true)
                }
                if (outcome.known && stillCurrentAccount) {
                    memo.put(prefix + hash, outcome.item, finishedAt)
                }
                outcomes[hash] = outcome
                // Followers get UNKNOWN on leader cancellation, not a
                // CancellationException that would cancel them too.
                leaderDeferreds[hash]?.complete(outcome)
            }
            cancelled?.let { throw it }
        }

        for ((hash, deferred) in waiters) {
            outcomes[hash] = deferred.await()
        }
        return outcomes
    }

    private fun cacheCheckAccount(): DebridServiceCredential? {
        val settings = DebridSettingsRepository.snapshot()
        if (!settings.canResolvePlayableLinks) return null
        return settings.activeResolverCredential
            ?.takeIf { credential -> credential.provider.supports(DebridProviderCapability.LocalTorrentCacheCheck) }
    }
}

private val FINAL_CACHE_STATES = setOf(
    StreamDebridCacheState.CACHED,
    StreamDebridCacheState.NOT_CACHED,
)

internal fun StreamItem.localAvailabilityHash(): String? =
    infoHash
        ?.trim()
        ?.lowercase()
        ?.takeIf { isInstalledAddonStream && needsLocalDebridResolve && it.isNotBlank() }

private fun List<AddonStreamGroup>.updateAvailabilityStatus(
    eligibleGroupIds: Set<String>?,
    transform: (StreamItem) -> StreamItem,
): List<AddonStreamGroup> =
    map { group ->
        if (eligibleGroupIds != null && group.addonId !in eligibleGroupIds) return@map group
        var changed = false
        val updatedStreams = group.streams.map { stream ->
            val updated = transform(stream)
            if (updated != stream) changed = true
            updated
        }
        if (changed) group.copy(streams = updatedStreams) else group
    }
