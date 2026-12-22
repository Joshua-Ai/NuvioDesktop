package com.nuvio.app.features.mdblist

import co.touchlab.kermit.Logger
import com.nuvio.app.features.details.MetaExternalRating
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal class MdbListRatingsRepository(
    private val client: MdbListRatingsClient,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private data class RequestKey(
        val mediaType: String,
        val imdbId: String,
        val credential: MdbListRatingsCredential,
    )

    private data class CachedRatings(
        val ratings: List<MetaExternalRating>,
        val cachedAt: TimeMark,
        val ttl: Duration,
    )

    private val log = Logger.withTag("MdbListRatings")
    private val lock = SynchronizedObject()
    // Insertion-ordered + bounded + TTL'd: hero/details browsing otherwise
    // accumulates every title's ratings for the whole session, and an
    // empty-but-successful result would hide later-arriving ratings forever.
    private val cache = linkedMapOf<RequestKey, CachedRatings>()
    private val inFlight = mutableMapOf<RequestKey, CompletableDeferred<List<MetaExternalRating>>>()
    private val pending = mutableMapOf<RequestKey, CompletableDeferred<List<MetaExternalRating>>>()
    private var batchScheduled = false

    suspend fun getRatings(
        mediaType: String,
        imdbId: String,
        credential: MdbListRatingsCredential,
        providers: List<String>,
    ): List<MetaExternalRating> {
        if (providers.isEmpty()) return emptyList()
        client.checkCredential(credential)
        val key = RequestKey(mediaType, imdbId, credential)
        val deferred = synchronized(lock) {
            cache[key]?.let { cached ->
                if (cached.cachedAt.elapsedNow() < cached.ttl) {
                    return selectRatings(cached.ratings, providers)
                }
                cache.remove(key)
            }
            inFlight[key] ?: CompletableDeferred<List<MetaExternalRating>>().also { created ->
                inFlight[key] = created
                pending[key] = created
                if (!batchScheduled) {
                    batchScheduled = true
                    scope.launch {
                        delay(BATCH_WINDOW_MS)
                        flushPending()
                    }
                }
            }
        }
        val ratings = deferred.await()
        client.checkCredential(credential)
        return selectRatings(ratings, providers)
    }

    /** Memory-relief hook: drop cached ratings (in-flight work is untouched). */
    fun trimCache() {
        synchronized(lock) { cache.clear() }
    }

    fun clearCache() {
        synchronized(lock) {
            cache.clear()
            pending.clear()
            inFlight.values.forEach { it.cancel() }
            inFlight.clear()
        }
    }

    private suspend fun flushPending() {
        val requests = synchronized(lock) {
            batchScheduled = false
            pending.toList().also { pending.clear() }
        }
        requests.groupBy { (key, _) -> key.mediaType to key.credential }.values.forEach { group ->
            group.chunked(MAX_BATCH_SIZE).forEach { fetchBatch(it) }
        }
    }

    private suspend fun fetchBatch(requests: List<Pair<RequestKey, CompletableDeferred<List<MetaExternalRating>>>>) {
        val batch = synchronized(lock) { requests.filter { (key, deferred) -> inFlight[key] === deferred } }
        val first = batch.firstOrNull()?.first ?: return
        try {
            client.checkCredential(first.credential)
            val ratings = if (batch.size == 1) {
                mapOf(first.imdbId to parseMdbListRatings(client.getMedia(first.mediaType, first.imdbId, first.credential)))
            } else {
                parseMdbListRatingsBatch(client.getMediaBatch(first.mediaType, batch.map { it.first.imdbId }, first.credential))
            }
            client.checkCredential(first.credential)
            synchronized(lock) {
                batch.forEach { (key, deferred) ->
                    if (inFlight[key] === deferred) {
                        val result = ratings[key.imdbId].orEmpty()
                        cache.remove(key)
                        cache[key] = CachedRatings(
                            ratings = result,
                            cachedAt = TimeSource.Monotonic.markNow(),
                            ttl = if (result.isEmpty()) EMPTY_CACHE_TTL else CACHE_TTL,
                        )
                        val cap = if (PerformanceSettingsRepository.isEnabled) {
                            PERFORMANCE_MAX_CACHE_ENTRIES
                        } else {
                            MAX_CACHE_ENTRIES
                        }
                        while (cache.size > cap) cache.remove(cache.keys.first())
                        inFlight.remove(key)
                        deferred.complete(result)
                    }
                }
            }
        } catch (error: Throwable) {
            if (error !is CancellationException) log.w { "MDBList ratings request failed for ${batch.size} items" }
            synchronized(lock) {
                batch.forEach { (key, deferred) ->
                    if (inFlight[key] === deferred) inFlight.remove(key)
                    if (error is CancellationException) deferred.completeExceptionally(error)
                    else deferred.complete(emptyList())
                }
            }
        }
    }

    private fun selectRatings(ratings: List<MetaExternalRating>, providers: List<String>): List<MetaExternalRating> =
        providers.mapNotNull { provider -> ratings.firstOrNull { it.source == provider } }

    private companion object {
        const val MAX_BATCH_SIZE = 200
        const val BATCH_WINDOW_MS = 50L
        const val MAX_CACHE_ENTRIES = 512
        const val PERFORMANCE_MAX_CACHE_ENTRIES = 256
        val CACHE_TTL: Duration = 24.hours
        val EMPTY_CACHE_TTL: Duration = 1.hours
    }
}
