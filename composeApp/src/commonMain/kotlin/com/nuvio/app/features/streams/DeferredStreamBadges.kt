package com.nuvio.app.features.streams

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Matches stream badges after their group is on screen, so a large badge pack no longer holds
 * the list back: matching every stream against every filter can take seconds. Streams are
 * matched in the order they were queued, a batch at a time across the cores of [scope], and each
 * batch's badges go to [onMatched], keyed by [StreamBadgeMatcher.matchKey], to be merged into
 * what is shown.
 */
internal class DeferredStreamBadges(
    private val scope: CoroutineScope,
    private val rules: StreamBadgeRules,
    private val onMatched: (Map<String, List<StreamBadge>>, Set<String>) -> Unit,
) {
    /** For callers that merge into every group (player sources panel). */
    constructor(
        scope: CoroutineScope,
        rules: StreamBadgeRules,
        onMatched: (Map<String, List<StreamBadge>>) -> Unit,
    ) : this(scope, rules, { matched, _ -> onMatched(matched) })

    private val lock = SynchronizedObject()
    private class Pending(val stream: StreamItem, val groupIds: MutableSet<String>)
    private val pending = LinkedHashMap<String, Pending>()
    private var batchesDelivered = 0
    private var worker: Job? = null

    /**
     * Returns [group] with the badges already known. Streams that [matchNow] are matched here,
     * before the group is shown; the others are queued and get theirs through [onMatched].
     */
    fun present(
        group: AddonStreamGroup,
        matchNow: (StreamItem) -> Boolean = { false },
    ): AddonStreamGroup {
        if (group.streams.isEmpty() || !StreamBadgePresentation.hasFilters(rules)) return group
        val queued = LinkedHashMap<String, StreamItem>()
        val streams = group.streams.map { stream ->
            val key = StreamBadgeMatcher.matchKey(stream)
            val badges = StreamBadgePresentation.cachedBadges(key, rules)
                ?: if (matchNow(stream)) StreamBadgePresentation.match(stream, key, rules) else null
            if (badges == null) {
                queued.getOrPut(key) { stream }
                stream
            } else {
                StreamBadgePresentation.withBadges(stream, badges)
            }
        }
        if (queued.isNotEmpty()) {
            synchronized(lock) {
                queued.forEach { (key, stream) ->
                    pending.getOrPut(key) { Pending(stream, mutableSetOf()) }.groupIds += group.addonId
                }
            }
            resume()
        }
        return group.copy(streams = streams)
    }

    /** Stops matching until [resume]; the queued streams stay queued. */
    fun pause() {
        synchronized(lock) {
            worker?.cancel()
            worker = null
        }
    }

    /** Matches the queued streams, if it isn't already. */
    fun resume() {
        synchronized(lock) {
            if (worker?.isActive == true || pending.isEmpty()) return
            worker = scope.launch { drain() }
        }
    }

    /** Stops matching and forgets the queued streams. */
    fun cancel() {
        synchronized(lock) {
            worker?.cancel()
            worker = null
            pending.clear()
        }
    }

    private suspend fun drain() {
        val self = currentCoroutineContext().job
        while (true) {
            val batch = synchronized(lock) {
                // First batch stays small so above-the-fold badges land fast;
                // later batches coalesce so each merge/recomposition chain
                // runs per 32 streams instead of per 8 (streams-perf C1).
                val size = if (batchesDelivered == 0) FIRST_BATCH_SIZE else BATCH_SIZE
                val next = pending.entries.take(size).map { it.key to it.value }
                // Leaving here, under the lock, lets the next present() start a new worker.
                if (next.isEmpty() && worker === self) worker = null
                next
            }
            if (batch.isEmpty()) return
            // Cap badge regex work so it cannot occupy every core on a
            // 2C/4T machine while fan-out parsing/ranking also needs CPU.
            // A semaphore on the scope's own dispatcher (Dispatchers.Default
            // in production) rather than a limitedParallelism view of
            // Dispatchers.Default: batches are awaited one at a time, so the
            // permit count is the same bound, and the work stays in the
            // caller's context instead of escaping to a dispatcher the
            // caller does not control.
            val matchPermits = Semaphore(if (PerformanceSettingsRepository.isEnabled) 1 else 2)
            val matched = coroutineScope {
                batch.map { (key, pendingStream) ->
                    val stream = pendingStream.stream
                    async {
                        matchPermits.withPermit {
                            val job = currentCoroutineContext().job
                            // Queued again by a group that came back while it was matched: already known.
                            val badges = StreamBadgePresentation.cachedBadges(key, rules)
                                ?: StreamBadgePresentation.match(stream, key, rules) { job.ensureActive() }
                            key to badges
                        }
                    }
                }.awaitAll()
            }
            currentCoroutineContext().ensureActive()
            val groupIds = batch.flatMapTo(mutableSetOf()) { it.second.groupIds }
            synchronized(lock) { batch.forEach { (key, _) -> pending.remove(key) } }
            batchesDelivered += 1
            val found = matched.filter { (_, badges) -> badges.isNotEmpty() }.toMap()
            if (found.isNotEmpty()) onMatched(found, groupIds)
        }
    }

    private companion object {
        // Streams matched before the batch's badges are shown; the list shows its first ones first.
        const val FIRST_BATCH_SIZE = 8
        const val BATCH_SIZE = 32
    }
}
