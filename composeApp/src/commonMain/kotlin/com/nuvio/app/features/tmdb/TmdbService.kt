package com.nuvio.app.features.tmdb

import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

object TmdbService {
    private val log = Logger.withTag("TmdbService")
    private val json = Json { ignoreUnknownKeys = true }
    private val imdbToTmdbCache = linkedMapOf<String, String>()
    private val tmdbToImdbCache = linkedMapOf<String, String>()

    /** True misses (TMDB answered, no match) so unmatchable ids don't re-hit TMDB per open. */
    private val negativeCache = linkedMapOf<String, TimeMark>()
    private val cacheMutex = Mutex()

    /** Shared scope for in-flight deduped lookups; outlives any single caller. */
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val inFlightMutex = Mutex()
    private val inFlight = mutableMapOf<String, Deferred<*>>()

    private fun MutableMap<String, String>.putBounded(key: String, value: String) {
        val cap = if (PerformanceSettingsRepository.isEnabled) 256 else 512
        remove(key)
        put(key, value)
        while (size > cap) remove(keys.first())
    }

    /** Caller must hold [cacheMutex]. */
    private fun isNegativelyCached(key: String): Boolean {
        val markedAt = negativeCache[key] ?: return false
        if (markedAt.elapsedNow() < NEGATIVE_CACHE_TTL) return true
        negativeCache.remove(key)
        return false
    }

    /** Caller must hold [cacheMutex]. */
    private fun putNegative(key: String) {
        negativeCache.remove(key)
        negativeCache[key] = TimeSource.Monotonic.markNow()
        while (negativeCache.size > 256) negativeCache.remove(negativeCache.keys.first())
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> dedupeInFlight(key: String, block: suspend () -> T): T {
        val deferred = inFlightMutex.withLock {
            (inFlight[key] as? Deferred<T>) ?: serviceScope.async { block() }.also { created ->
                inFlight[key] = created
                created.invokeOnCompletion {
                    serviceScope.launch {
                        inFlightMutex.withLock {
                            if (inFlight[key] === created) inFlight.remove(key)
                        }
                    }
                }
            }
        }
        return deferred.await()
    }

    suspend fun ensureTmdbId(videoId: String, mediaType: String, fallbackImdbId: String? = null): String? {
        val apiKey = TmdbSettingsRepository.effectiveApiKey()

        val normalized = videoId
            .removePrefix("tmdb:")
            .removePrefix("movie:")
            .removePrefix("series:")
            .substringBefore(':')
            .substringBefore('/')
            .trim()

        if (normalized.isBlank()) return null
        if (normalized.all(Char::isDigit)) return normalized
        if (normalized.startsWith("tt", ignoreCase = true)) {
            return imdbToTmdb(imdbId = normalized, mediaType = mediaType, apiKey = apiKey)
        }

        // Fallback: use the IMDB ID supplied by the addon's meta response
        val normalizedFallback = fallbackImdbId
            ?.trim()
            ?.substringBefore(':')
            ?.takeIf { it.startsWith("tt", ignoreCase = true) }
        if (normalizedFallback != null) {
            return imdbToTmdb(imdbId = normalizedFallback, mediaType = mediaType, apiKey = apiKey)
        }

        return null
    }

    suspend fun tmdbToImdb(tmdbId: Int, mediaType: String): String? {
        val apiKey = TmdbSettingsRepository.effectiveApiKey()

        val cacheKey = "$tmdbId:${normalizeMediaType(mediaType)}"
        cacheMutex.withLock {
            tmdbToImdbCache[cacheKey]?.let { return it }
            if (isNegativelyCached("tmdb:$cacheKey")) return null
        }

        val endpoint = when (normalizeMediaType(mediaType)) {
            "tv" -> "tv/$tmdbId/external_ids"
            else -> "movie/$tmdbId/external_ids"
        }
        val body = fetch<TmdbExternalIdsResponse>(endpoint = endpoint, apiKey = apiKey) ?: return null
        val imdbId = body.imdbId?.trim()?.takeIf(String::isNotBlank)
        if (imdbId == null) {
            cacheMutex.withLock { putNegative("tmdb:$cacheKey") }
            return null
        }

        cacheMutex.withLock {
            tmdbToImdbCache.putBounded(cacheKey, imdbId)
            imdbToTmdbCache.putBounded("$imdbId:${normalizeMediaType(mediaType)}", tmdbId.toString())
        }
        return imdbId
    }

    private suspend fun imdbToTmdb(imdbId: String, mediaType: String, apiKey: String): String? {
        val normalizedType = normalizeMediaType(mediaType)
        val cacheKey = "$imdbId:$normalizedType"
        cacheMutex.withLock {
            imdbToTmdbCache[cacheKey]?.let { return it }
            if (isNegativelyCached("imdb:$cacheKey")) return null
        }

        val body = fetch<TmdbFindResponse>(
            endpoint = "find/$imdbId",
            apiKey = apiKey,
            query = mapOf("external_source" to "imdb_id"),
        ) ?: return null

        val resultId = when (normalizedType) {
            "movie" -> body.movieResults.firstOrNull()?.id
            "tv" -> body.tvResults.firstOrNull()?.id
            else -> body.movieResults.firstOrNull()?.id ?: body.tvResults.firstOrNull()?.id
        }?.takeIf { it > 0 }?.toString()

        if (resultId != null) {
            cacheMutex.withLock {
                imdbToTmdbCache.putBounded(cacheKey, resultId)
                tmdbToImdbCache.putBounded("$resultId:$normalizedType", imdbId)
            }
        } else {
            // TMDB answered with no match (fetch failures return earlier and
            // are not negative-cached, so transient errors retry normally).
            cacheMutex.withLock { putNegative("imdb:$cacheKey") }
            log.d { "No TMDB ID found for $imdbId ($normalizedType)" }
        }

        return resultId
    }

    private suspend inline fun <reified T> fetch(
        endpoint: String,
        apiKey: String,
        query: Map<String, String> = emptyMap(),
    ): T? {
        val url = buildTmdbUrl(endpoint = endpoint, apiKey = apiKey, query = query)
        // Dedupe identical concurrent lookups (hero + details + ratings for
        // the same title) and draw from the shared TMDB request budget
        // instead of firing uncapped requests beside it. The dedupe key
        // excludes the api key; the result does not depend on which key
        // asked. Permit is held only across the HTTP leaf call.
        val dedupeKey = endpoint + "?" + query.entries.joinToString("&") { (k, v) -> "$k=$v" }
        return dedupeInFlight(dedupeKey) {
            TmdbMetadataService.withRequestPermit {
                runCatching {
                    json.decodeFromString<T>(httpGetText(url))
                }.onFailure { error ->
                    log.w { "TMDB request failed for $endpoint: ${error.message}" }
                }.getOrNull()
            }
        }
    }

    private val NEGATIVE_CACHE_TTL = 30.minutes

    internal fun normalizeMediaType(mediaType: String): String =
        when (mediaType.trim().lowercase()) {
            "movie", "film" -> "movie"
            "tv", "series", "show", "tvshow" -> "tv"
            else -> mediaType.trim().lowercase()
        }
}

internal fun buildTmdbUrl(
    endpoint: String,
    apiKey: String,
    query: Map<String, String> = emptyMap(),
): String {
    val params = linkedMapOf("api_key" to apiKey)
    query.forEach { (key, value) ->
        if (value.isNotBlank()) {
            params[key] = value
        }
    }
    return buildString {
        append("https://api.themoviedb.org/3/")
        append(endpoint.removePrefix("/"))
        if (params.isNotEmpty()) {
            append("?")
            append(params.entries.joinToString("&") { (key, value) -> "$key=$value" })
        }
    }
}

@Serializable
private data class TmdbFindResponse(
    @SerialName("movie_results") val movieResults: List<TmdbExternalResult> = emptyList(),
    @SerialName("tv_results") val tvResults: List<TmdbExternalResult> = emptyList(),
)

@Serializable
private data class TmdbExternalResult(
    val id: Int,
)

@Serializable
private data class TmdbExternalIdsResponse(
    @SerialName("imdb_id") val imdbId: String? = null,
)
