package com.nuvio.app.features.omdb

import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaScreenSettingsRepository
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.player.skip.SimklIdResolver
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.features.tracking.TrackingAnimeIdMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.time.Clock

/**
 * Per-episode IMDb ratings from OMDb (ported from NuvioMobile-Enhanced's
 * `OmdbEpisodeRatingsService`, 398 lines).
 *
 * Desktop adaptations:
 * - Enhanced mutated `MetaVideo.imdbRating`; Desktop's [MetaVideo] has no
 *   such field, so [ratingsFor] returns ratings keyed by video id and the
 *   details UI / rating map merge them at render time.
 * - The enable gate reads `MetaScreenSettingsRepository.useEpisodeRatings`
 *   (Enhanced: `TmdbSettings.useEpisodeRatings`) plus a personal API key.
 *   No key = feature off = no network at all.
 * - Performance mode (Surface Go 2): fetching still requires the explicit
 *   opt-in above, and then runs cheaper — season endpoint only (no
 *   per-episode fallback lookups), half the HTTP concurrency, smaller
 *   cache. Cached ratings are always served.
 * - All OMDb HTTP goes through one semaphore: Enhanced parallelised
 *   seasons unbounded and episode lookups per season, which could fan
 *   out to 100+ concurrent requests on a long-running show.
 *
 * Ratings are cached in memory and on disk ([OmdbEpisodeRatingsStorage]):
 * complete seasons for 7 days, incomplete ones (episodes still unrated)
 * for 12 hours, LRU-capped.
 */
internal object OmdbEpisodeRatingsService {
    private const val MaxCachedSeasons = 400
    private const val MaxCachedSeasonsPerformanceMode = 200
    private const val CompleteSeasonTtlMs = 7L * 24 * 60 * 60 * 1000
    private const val IncompleteSeasonTtlMs = 12L * 60 * 60 * 1000
    private const val MaxEpisodeLookupsPerSeason = 30
    private const val MaxConcurrentRequests = 6
    private const val AnimeMappingTimeoutMs = 15_000L
    private const val MaxAnimeMappingsPerMeta = 6
    private const val TvdbLookupTimeoutMs = 10_000L
    private val tvdbIdRegex = Regex("(?i)tvdb[:_](\\d+)")
    private val tvdbImdbCache = mutableMapOf<String, String?>()
    private val animeIdSources = setOf("kitsu", "mal", "anilist", "anidb")

    /** Global cap on concurrent OMDb requests (all seasons/shows). */
    private val requestGate = Semaphore(MaxConcurrentRequests)

    private data class EpisodeTarget(
        val imdbId: String,
        val season: Int,
        val episode: Int,
    )

    private data class AnimeVideoRef(
        val source: String,
        val id: Long,
        val episode: Int,
    )

    private val log = Logger.withTag("OmdbEpisodeRatings")
    private val json = Json { ignoreUnknownKeys = true }
    private val imdbIdRegex = Regex("tt\\d+")

    private val seasonCache = LinkedHashMap<String, CachedOmdbSeason>()
    private val cacheLock = Mutex()
    private var hasLoadedFromDisk = false

    val hasApiKey: Boolean
        get() = OmdbSettingsRepository.effectiveApiKey().isNotBlank()

    /**
     * Whether [ratingsFor] would fetch for [meta]: personal key entered
     * (explicit opt-in), episode ratings enabled in meta-screen settings,
     * and the title actually has addressable episodes.
     */
    fun shouldApply(meta: MetaDetails): Boolean {
        if (!hasApiKey) return false
        MetaScreenSettingsRepository.ensureLoaded()
        if (!MetaScreenSettingsRepository.uiState.value.useEpisodeRatings) return false
        return meta.type != "movie" &&
            meta.videos.any { video ->
                (video.season != null && video.episode != null) ||
                    (video.imdbSeason != null && video.imdbEpisode != null) ||
                    animeVideoRef(video.id) != null
            }
    }

    /**
     * IMDb rating per video id for [meta]'s episodes (empty when the
     * feature is off or nothing could be resolved). Handles addon IMDb
     * episode mapping (`imdbSeason`/`imdbEpisode`), TVDB-only ids (via
     * SIMKL) and anime ids (kitsu/mal/anilist/anidb via
     * [TrackingAnimeIdMapper]), as Enhanced did.
     */
    suspend fun ratingsFor(
        meta: MetaDetails,
        fallbackItemId: String,
    ): Map<String, Double> {
        if (!shouldApply(meta)) return emptyMap()
        val defaultImdbId = extractImdbId(meta.imdbId, meta.id, fallbackItemId)
            ?: resolveImdbFromTvdb(meta, fallbackItemId)
        val animeMappings = resolveAnimeMappings(meta)
        val targets = meta.videos.map { video ->
            targetFor(video = video, defaultImdbId = defaultImdbId, animeMappings = animeMappings)
        }
        if (targets.all { it == null }) return emptyMap()

        val nowIso = Clock.System.now().toString()
        val airedTargets = meta.videos.indices
            .filter { index ->
                val released = meta.videos[index].released?.takeIf { it.isNotBlank() }
                released == null || released <= nowIso
            }
            .mapNotNull { index -> targets[index] }

        val ratings = mutableMapOf<EpisodeTarget, Double>()
        targets.filterNotNull().groupBy { it.imdbId }.forEach { (imdbId, imdbTargets) ->
            val seasonRatings = fetchRatings(
                imdbId = imdbId,
                seasonNumbers = imdbTargets.map { it.season }.distinct(),
                airedEpisodesBySeason = airedTargets
                    .filter { it.imdbId == imdbId }
                    .groupBy({ it.season }, { it.episode })
                    .mapValues { (_, episodes) -> episodes.toSet() },
            )
            seasonRatings.forEach { (key, rating) ->
                ratings[EpisodeTarget(imdbId = imdbId, season = key.first, episode = key.second)] = rating
            }
        }
        if (ratings.isEmpty()) return emptyMap()
        return buildMap {
            meta.videos.forEachIndexed { index, video ->
                targets[index]?.let(ratings::get)?.let { rating -> put(video.id, rating) }
            }
        }
    }

    /**
     * Same ratings keyed by (season, episode) as displayed — the shape
     * Desktop's existing `episodeImdbRatings` (SeriesGraph) already uses
     * in MetaDetailsScreen, so OMDb results can override/fill that map
     * when a personal key is set. Anime remapping is preserved because
     * the key comes from each video's own season/episode.
     */
    suspend fun ratingsBySeasonEpisode(
        meta: MetaDetails,
        fallbackItemId: String,
    ): Map<Pair<Int, Int>, Double> {
        val byVideoId = ratingsFor(meta, fallbackItemId)
        if (byVideoId.isEmpty()) return emptyMap()
        return buildMap {
            meta.videos.forEach { video ->
                val season = video.season ?: return@forEach
                val episode = video.episode ?: return@forEach
                byVideoId[video.id]?.let { rating -> put(season to episode, rating) }
            }
        }
    }

    private fun targetFor(
        video: MetaVideo,
        defaultImdbId: String?,
        animeMappings: Map<Pair<String, Long>, TrackingAnimeIdMapper.AnimeImdbMapping>,
    ): EpisodeTarget? {
        val mappedSeason = video.imdbSeason
        val mappedEpisode = video.imdbEpisode?.takeIf { it > 0 }
        if (mappedSeason != null && mappedSeason >= 0 && mappedEpisode != null) {
            val imdbId = extractImdbId(video.imdbId) ?: defaultImdbId
            if (imdbId != null) {
                return EpisodeTarget(imdbId = imdbId, season = mappedSeason, episode = mappedEpisode)
            }
        }
        val animeRef = animeVideoRef(video.id)
        if (animeRef != null) {
            val mapping = animeMappings[animeRef.source to animeRef.id]
            if (mapping != null) {
                val (season, episode) = mapping.imdbEpisodeFor(animeRef.episode) ?: return null
                return EpisodeTarget(imdbId = mapping.imdb, season = season, episode = episode)
            }
        }
        val season = video.season ?: return null
        val episode = video.episode ?: return null
        val imdbId = defaultImdbId ?: return null
        return EpisodeTarget(imdbId = imdbId, season = season, episode = episode)
    }

    private fun extractTvdbId(meta: MetaDetails, fallbackItemId: String): String? =
        // Desktop MetaDetails has no tvdbId field (Enhanced did); the id
        // is recovered from the catalog/video ids when present.
        listOfNotNull(meta.id, fallbackItemId, meta.videos.firstOrNull()?.id)
            .firstNotNullOfOrNull { candidate ->
                tvdbIdRegex.find(candidate)?.groupValues?.getOrNull(1)?.takeIf { it.trimStart('0').isNotEmpty() }
            }

    private suspend fun resolveImdbFromTvdb(meta: MetaDetails, fallbackItemId: String): String? {
        val tvdbId = extractTvdbId(meta, fallbackItemId) ?: return null
        cacheLock.withLock {
            if (tvdbImdbCache.containsKey(tvdbId)) return tvdbImdbCache[tvdbId]
        }
        val resolved = withTimeoutOrNull(TvdbLookupTimeoutMs) {
            SimklIdResolver.resolveIds("tvdb", tvdbId)
        }
        val imdbId = extractImdbId(resolved?.imdb)
        if (resolved != null) {
            cacheLock.withLock { tvdbImdbCache[tvdbId] = imdbId }
        }
        if (imdbId == null) {
            log.w { "No IMDb id found for tvdb:$tvdbId" }
        }
        return imdbId
    }

    private suspend fun resolveAnimeMappings(
        meta: MetaDetails,
    ): Map<Pair<String, Long>, TrackingAnimeIdMapper.AnimeImdbMapping> {
        val refs = meta.videos
            .filter { video -> video.imdbSeason == null || video.imdbEpisode == null }
            .mapNotNull { video -> animeVideoRef(video.id) }
            .map { ref -> ref.source to ref.id }
            .distinct()
            .take(MaxAnimeMappingsPerMeta)
        if (refs.isEmpty()) return emptyMap()
        return refs.mapNotNull { ref ->
            val mapping = withTimeoutOrNull(AnimeMappingTimeoutMs) {
                TrackingAnimeIdMapper.animeImdbMapping(ref.first, ref.second)
            }
            if (mapping == null) {
                log.w { "No IMDb mapping found for anime ${ref.first}:${ref.second}" }
            }
            mapping?.let { ref to it }
        }.toMap()
    }

    private fun animeVideoRef(videoId: String): AnimeVideoRef? {
        val parts = videoId.trim().split(':')
        if (parts.size < 3) return null
        val source = parts[0].lowercase().takeIf { it in animeIdSources } ?: return null
        val id = parts[1].toLongOrNull()?.takeIf { it > 0L } ?: return null
        val episode = parts[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
        return AnimeVideoRef(source = source, id = id, episode = episode)
    }

    fun extractImdbId(vararg candidates: String?): String? =
        candidates.firstNotNullOfOrNull { candidate ->
            candidate?.let(imdbIdRegex::find)?.value
        }

    /**
     * Ratings for [seasonNumbers] of [imdbId], keyed by (season, episode).
     * Cache-first; see class doc for TTLs and the concurrency cap.
     */
    suspend fun fetchRatings(
        imdbId: String,
        seasonNumbers: List<Int>,
        airedEpisodesBySeason: Map<Int, Set<Int>> = emptyMap(),
    ): Map<Pair<Int, Int>, Double> = withContext(Dispatchers.Default) {
        val apiKey = OmdbSettingsRepository.effectiveApiKey()
        if (apiKey.isBlank()) return@withContext emptyMap()

        val normalizedSeasons = seasonNumbers.distinct().sorted()
        if (normalizedSeasons.isEmpty()) return@withContext emptyMap()

        cacheLock.withLock { ensureLoadedFromDisk() }

        // Season fetches fan out, but every HTTP request inside them is
        // bounded by requestGate, so a 20-season show cannot burst.
        val perSeason = coroutineScope {
            normalizedSeasons.map { season ->
                async {
                    season to fetchSeason(
                        imdbId = imdbId,
                        season = season,
                        apiKey = apiKey,
                        airedEpisodes = airedEpisodesBySeason[season].orEmpty(),
                    )
                }
            }.awaitAll()
        }

        perSeason.flatMap { (season, episodeRatings) ->
            episodeRatings.map { (episode, rating) -> (season to episode) to rating }
        }.toMap()
    }

    /**
     * One OMDb GET under the global concurrency cap. In performance mode
     * each request holds two permits, halving effective concurrency.
     */
    private suspend fun httpGetOmdb(url: String): String {
        if (!PerformanceSettingsRepository.isEnabled) {
            return requestGate.withPermit { httpGetText(url) }
        }
        requestGate.acquire()
        try {
            return requestGate.withPermit { httpGetText(url) }
        } finally {
            requestGate.release()
        }
    }

    private fun nowEpochMs(): Long = Clock.System.now().toEpochMilliseconds()

    private fun CachedOmdbSeason.isFresh(now: Long): Boolean {
        val ttl = if (missing.isEmpty()) CompleteSeasonTtlMs else IncompleteSeasonTtlMs
        return now - fetchedAt in 0..ttl
    }

    private fun ensureLoadedFromDisk() {
        if (hasLoadedFromDisk) return
        hasLoadedFromDisk = true
        val payload = OmdbEpisodeRatingsStorage.loadPayload()?.trim().orEmpty()
        if (payload.isEmpty()) return
        val decoded = runCatching { json.decodeFromString<Map<String, CachedOmdbSeason>>(payload) }.getOrNull()
            ?: runCatching { json.decodeFromString<Map<String, Map<Int, Double>>>(payload) }
                .getOrNull()
                ?.mapValues { (_, ratings) -> CachedOmdbSeason(ratings = ratings, fetchedAt = 0L) }
        if (decoded == null) {
            log.w { "Failed to load cached IMDb ratings" }
            return
        }
        seasonCache.putAll(decoded)
    }

    private fun persistToDisk() {
        val payload = runCatching { json.encodeToString<Map<String, CachedOmdbSeason>>(seasonCache) }
            .getOrNull() ?: return
        OmdbEpisodeRatingsStorage.savePayload(payload)
    }

    private suspend fun fetchSeason(
        imdbId: String,
        season: Int,
        apiKey: String,
        airedEpisodes: Set<Int>,
    ): Map<Int, Double> {
        val cacheKey = "$imdbId:$season"
        val cached = cacheLock.withLock { seasonCache[cacheKey] }
        val now = nowEpochMs()
        if (cached != null && cached.isFresh(now)) {
            val newlyAired = airedEpisodes - cached.ratings.keys - cached.missing.toSet()
            if (newlyAired.isEmpty()) return cached.ratings
        }

        val url = "https://www.omdbapi.com/?i=$imdbId&Season=$season&apikey=${encodeQueryValue(apiKey)}"
        val response = runCatching {
            json.decodeFromString<OmdbSeasonResponse>(httpGetOmdb(url))
        }.onFailure { error ->
            if (error is CancellationException) throw error
            log.w { "OMDb season request failed for $imdbId season $season: ${error.message}" }
        }.getOrNull() ?: return cached?.ratings.orEmpty()

        if (!response.response.equals("True", ignoreCase = true)) {
            log.w { "OMDb returned no season data for $imdbId season $season: ${response.error}" }
            return cached?.ratings.orEmpty()
        }

        val listedEpisodes = response.episodes.orEmpty()
            .mapNotNull { episode -> episode.episode?.toIntOrNull()?.let { it to episode } }
            .toMap()
        val seasonRatings = listedEpisodes
            .mapNotNull { (episodeNumber, episode) ->
                parseRating(episode.imdbRating)?.let { episodeNumber to it }
            }
            .toMap()

        val knownEpisodes = (airedEpisodes + listedEpisodes.keys).sorted()
        val unrated = knownEpisodes.filter { it !in seasonRatings }
        // Performance mode: one request per season is enough; skip the
        // per-episode fallback lookups (up to 30 extra requests/season).
        val lookups = if (PerformanceSettingsRepository.isEnabled) {
            emptyList()
        } else {
            unrated.take(MaxEpisodeLookupsPerSeason)
        }
        val lookedUpRatings = lookupEpisodeRatings(
            imdbId = imdbId,
            season = season,
            episodes = lookups,
            episodeImdbIds = listedEpisodes.mapValues { (_, episode) -> episode.imdbId },
            apiKey = apiKey,
        )

        val merged = cached?.ratings.orEmpty() + seasonRatings + lookedUpRatings
        val missing = knownEpisodes.filter { it !in merged }

        cacheLock.withLock {
            seasonCache.remove(cacheKey)
            seasonCache[cacheKey] = CachedOmdbSeason(
                ratings = merged,
                missing = missing,
                fetchedAt = now,
            )
            val maxCached = if (PerformanceSettingsRepository.isEnabled) {
                MaxCachedSeasonsPerformanceMode
            } else {
                MaxCachedSeasons
            }
            while (seasonCache.size > maxCached) {
                val oldestKey = seasonCache.keys.firstOrNull() ?: break
                seasonCache.remove(oldestKey)
            }
            persistToDisk()
        }
        return merged
    }

    private suspend fun lookupEpisodeRatings(
        imdbId: String,
        season: Int,
        episodes: List<Int>,
        episodeImdbIds: Map<Int, String?>,
        apiKey: String,
    ): Map<Int, Double> {
        if (episodes.isEmpty()) return emptyMap()
        return coroutineScope {
            episodes.map { episode ->
                async {
                    val episodeImdbId = episodeImdbIds[episode]
                        ?.takeIf { imdbIdRegex.matches(it) }
                    val url = if (episodeImdbId != null) {
                        "https://www.omdbapi.com/?i=$episodeImdbId&apikey=${encodeQueryValue(apiKey)}"
                    } else {
                        "https://www.omdbapi.com/?i=$imdbId&Season=$season&Episode=$episode" +
                            "&apikey=${encodeQueryValue(apiKey)}"
                    }
                    val detail = runCatching {
                        json.decodeFromString<OmdbEpisodeDetailResponse>(httpGetOmdb(url))
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                    }.getOrNull()
                    val rating = detail
                        ?.takeIf { it.response.equals("True", ignoreCase = true) }
                        ?.let { parseRating(it.imdbRating) }
                    rating?.let { episode to it }
                }
            }.awaitAll()
        }.filterNotNull().toMap()
    }

    private fun parseRating(raw: String?): Double? =
        raw?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("N/A", ignoreCase = true) }
            ?.toDoubleOrNull()
            ?.takeIf { it > 0.0 }

    /** Percent-encode a query value (API keys are user-typed). */
    private fun encodeQueryValue(value: String): String = buildString {
        for (byte in value.encodeToByteArray()) {
            val char = byte.toInt().toChar()
            if (char.isLetterOrDigit() || char in "-._~") {
                append(char)
            } else {
                append('%')
                append(byte.toInt().and(0xFF).toString(16).uppercase().padStart(2, '0'))
            }
        }
    }
}

@Serializable
internal data class CachedOmdbSeason(
    val ratings: Map<Int, Double> = emptyMap(),
    val missing: List<Int> = emptyList(),
    @SerialName("fetched_at") val fetchedAt: Long = 0L,
)

@Serializable
private data class OmdbSeasonResponse(
    @SerialName("Response") val response: String? = null,
    @SerialName("Error") val error: String? = null,
    @SerialName("Episodes") val episodes: List<OmdbEpisodeEntry>? = null,
)

@Serializable
private data class OmdbEpisodeEntry(
    @SerialName("Episode") val episode: String? = null,
    @SerialName("imdbRating") val imdbRating: String? = null,
    @SerialName("imdbID") val imdbId: String? = null,
)

@Serializable
private data class OmdbEpisodeDetailResponse(
    @SerialName("Response") val response: String? = null,
    @SerialName("imdbRating") val imdbRating: String? = null,
)
