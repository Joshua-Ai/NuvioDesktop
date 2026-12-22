package com.nuvio.app.features.details

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Bounded, lock-guarded LRU for details metadata (ported from
 * NuvioMobile-Enhanced). Entries are capped by count and by total weight
 * (episode count), so bulk hydration (insights, calendar, shuffle, hover
 * trailers) cannot grow the cache for the whole process lifetime, and
 * concurrent readers/writers on Main/Default/caller scopes cannot corrupt
 * it. Eviction only ever costs a refetch.
 */
internal class MetaCacheLru<V : Any>(
    private val maxEntries: Int,
    private val maxWeight: Int = Int.MAX_VALUE,
    private val weigh: (V) -> Int = { 1 },
) {
    private val lock = SynchronizedObject()
    private val entries = LinkedHashMap<String, V>()
    private var totalWeight = 0

    val size: Int
        get() = synchronized(lock) { entries.size }

    operator fun get(key: String): V? = synchronized(lock) {
        val value = entries.remove(key) ?: return@synchronized null
        entries[key] = value
        value
    }

    operator fun set(key: String, value: V) {
        synchronized(lock) { putLocked(key, value) }
    }

    /**
     * Atomic read-modify-write: [transform] receives the current value (or
     * null) and returns its replacement, under the lock, so a concurrent
     * enrichment/fetch cannot lose each other's update the way a separate
     * get + set could. Keep [transform] cheap and non-blocking.
     */
    fun update(key: String, transform: (V?) -> V) {
        synchronized(lock) { putLocked(key, transform(entries[key])) }
    }

    private fun putLocked(key: String, value: V) {
        entries.remove(key)?.let { totalWeight -= weigh(it) }
        entries[key] = value
        totalWeight += weigh(value)
        while (entries.size > 1 && (entries.size > maxEntries || totalWeight > maxWeight)) {
            val eldest = entries.keys.firstOrNull() ?: break
            entries.remove(eldest)?.let { totalWeight -= weigh(it) }
        }
    }

    fun snapshotValues(): List<V> = synchronized(lock) { entries.values.toList() }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            totalWeight = 0
        }
    }

    fun retainOnly(key: String?) {
        synchronized(lock) {
            val kept = key?.let { entries[it] }
            entries.clear()
            totalWeight = 0
            if (key != null && kept != null) {
                entries[key] = kept
                totalWeight = weigh(kept)
            }
        }
    }
}
