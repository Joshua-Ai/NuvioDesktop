package com.nuvio.app.features.details

import com.nuvio.app.features.library.LibraryClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object ImdbEpisodeRatingsRepository {
    private data class CacheEntry(
        val episodes: List<ExternalEpisodeRating>,
        val expiresAtMs: Long,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()

    // Insertion-ordered; hits re-insert at the tail, so the head is the
    // least recently used entry. All access is under [mutex].
    private val cache = LinkedHashMap<String, CacheEntry>()
    private val inFlight = mutableMapOf<String, Deferred<List<ExternalEpisodeRating>>>()

    /**
     * Bumped by [clearCache] so a fetch that was in flight across a clear
     * cannot resurrect its entry afterwards.
     */
    @Volatile
    private var cacheGeneration = 0L

    // [imdbId] is retained for call-site symmetry with the OMDb path;
    // SeriesGraph itself is addressed by TMDB id only.
    internal suspend fun getEpisodeRatings(
        imdbId: String?,
        tmdbId: Int?,
        addonEpisodes: List<AddonEpisodeAirDate>,
    ): Map<Pair<Int, Int>, Double> =
        alignEpisodeRatings(addonEpisodes, getExternalEpisodes(tmdbId))

    private suspend fun getExternalEpisodes(
        tmdbId: Int?,
    ): List<ExternalEpisodeRating> {
        // SeriesGraph is fetched by TMDB id only, so the cache is keyed by
        // TMDB id too: keying by IMDb id cached an empty result for
        // imdb-only titles (blocking ratings once a TMDB mapping appeared)
        // and split one show across two entries. With no TMDB id there is
        // nothing to fetch and nothing is cached.
        val normalizedTmdbId = tmdbId?.takeIf { it > 0 } ?: return emptyList()
        val cacheKey = "tmdb:$normalizedTmdbId"
        val now = currentTimeMs()
        val generation = cacheGeneration

        val deferred = mutex.withLock {
            cache[cacheKey]?.let { cached ->
                if (cached.expiresAtMs > now) {
                    // Refresh LRU recency.
                    cache.remove(cacheKey)
                    cache[cacheKey] = cached
                    return cached.episodes
                }
                cache.remove(cacheKey)
            }
            inFlight[cacheKey] ?: scope.async {
                try {
                    fetchEpisodeRatings(tmdbId = normalizedTmdbId).also { episodes ->
                        mutex.withLock {
                            if (generation == cacheGeneration) {
                                cache[cacheKey] = CacheEntry(
                                    episodes = episodes,
                                    expiresAtMs = currentTimeMs() + CACHE_TTL_MS,
                                )
                                while (cache.size > MAX_CACHE_ENTRIES) {
                                    cache.remove(cache.keys.first())
                                }
                            }
                        }
                    }
                } finally {
                    mutex.withLock {
                        // Only remove our own entry: a clear + refetch may
                        // have replaced it while this fetch was running.
                        if (inFlight[cacheKey] === coroutineContext[Job]) {
                            inFlight.remove(cacheKey)
                        }
                    }
                }
            }.also { created ->
                inFlight[cacheKey] = created
            }
        }

        return try {
            deferred.await()
        } catch (e: CancellationException) {
            // clearCache() cancelling the shared fetch must not cancel the
            // caller; genuine caller cancellation still propagates.
            currentCoroutineContext().ensureActive()
            emptyList()
        }
    }

    fun clearCache() {
        cacheGeneration++
        scope.launch {
            mutex.withLock {
                cache.clear()
                val pending = inFlight.values.toList()
                inFlight.clear()
                pending.forEach { it.cancel() }
            }
        }
    }

    private suspend fun fetchEpisodeRatings(tmdbId: Int): List<ExternalEpisodeRating> =
        toEpisodeRatings(SeriesGraphApi.getSeasonRatings(tmdbId))

    private fun toEpisodeRatings(payload: List<SeriesGraphSeasonRatingsDto>): List<ExternalEpisodeRating> =
        payload.flatMap { season ->
            season.episodes.orEmpty().mapNotNull { episode ->
                ExternalEpisodeRating(
                    season = episode.seasonNumber ?: return@mapNotNull null,
                    episode = episode.episodeNumber ?: return@mapNotNull null,
                    airDate = episode.airDate,
                    rating = episode.voteAverage?.takeIf { it > 0.0 },
                )
            }
        }

    private fun currentTimeMs(): Long = LibraryClock.nowEpochMs()

    private const val CACHE_TTL_MS = 30L * 60L * 1000L

    /** Bounded for low-end hardware: one entry is a whole show's ratings. */
    private const val MAX_CACHE_ENTRIES = 32
}
