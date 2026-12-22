package com.nuvio.app.features.trakt

import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.RawHttpResponse
import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.player.skip.SimklIdResolver
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TrackingExternalIds
import com.nuvio.app.features.tracking.TrackingMediaKind
import com.nuvio.app.features.tracking.TrackingMediaReference
import com.nuvio.app.features.tracking.TrackingMutationResult
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import com.nuvio.app.features.tracking.TrackingRatingException
import com.nuvio.app.features.tracking.TrackingRatingProvider
import com.nuvio.app.features.tracking.TrackingRatingRecord
import com.nuvio.app.features.tracking.TrackingRatingScope
import com.nuvio.app.features.tracking.TrackingRatingTarget
import com.nuvio.app.features.tracking.arrayOrEmpty
import com.nuvio.app.features.tracking.countersTotal
import com.nuvio.app.features.tracking.intOrNull
import com.nuvio.app.features.tracking.notFoundTotal
import com.nuvio.app.features.tracking.objectOrNull
import com.nuvio.app.features.tracking.parseTrackingExternalIds
import com.nuvio.app.features.tracking.toRatingTarget
import com.nuvio.app.features.tracking.toTrackingExternalIds
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Clock

private const val TRAKT_RATINGS_BASE_URL = "https://api.trakt.tv"
private const val TRAKT_RATINGS_MAX_PAGES = 50
private const val TRAKT_RATINGS_PAGE_LIMIT = 1_000
private const val TRAKT_RATINGS_CACHE_TTL_MS = 5 * 60_000L
private const val TRAKT_RATINGS_FAILURE_RETRY_MS = 60_000L
private const val TRAKT_RATINGS_ALIAS_LIMIT = 1_024

/**
 * Trakt personal ratings: `GET /sync/ratings/{type}`, `POST /sync/ratings` and
 * `POST /sync/ratings/remove`. Trakt rates movies, shows, seasons and episodes on 1–10.
 *
 * Ported from NuvioMobile-Enhanced's TraktRatingsProvider (canRate/normalize/fetchRatings/
 * setRating/removeRating below are that logic), adapted to Desktop's [TrackingRatingProvider]
 * interface like AniListRatingsProvider/WeTrakrRatingsProvider. Desktop reads the current
 * rating synchronously, so fetched records are cached in memory: movie/show ratings are
 * fetched when Trakt connects (and when Trakt is picked as the rating source),
 * season/episode ratings on first read, each scope at most once per
 * [TRAKT_RATINGS_CACHE_TTL_MS]. Cold reads fall back to the persisted Trakt sync
 * snapshot's ratings, and writes commit a mutation receipt to that snapshot, so a
 * rating survives restart and shows before the first fetch. [changes] emits whenever
 * the cache or the snapshot ratings change, so TrackingRatings.observe re-reads;
 * writes update the cache in place.
 */
object TraktRatingsProvider : TrackingRatingProvider {
    override val providerId = TrackingProviderId.TRAKT
    val supportedScopes = TrackingRatingScope.entries.toSet()

    private val log = Logger.withTag("TraktRatings")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val refreshMutex = Mutex()
    private val normalizeLock = SynchronizedObject()
    private val normalizing = mutableSetOf<String>()

    private data class RatingsCache(
        val profileId: Int = -1,
        val recordsByScope: Map<TrackingRatingScope, List<TrackingRatingRecord>> = emptyMap(),
        val loadedAtMs: Map<TrackingRatingScope, Long> = emptyMap(),
        // Original target key -> Trakt-coordinate target from normalize() (episode remapping,
        // anime season remapping), so synchronous reads can match fetched records.
        val normalizedAliases: Map<String, TrackingRatingTarget> = emptyMap(),
    )

    private val cache = MutableStateFlow(RatingsCache())

    init {
        scope.launch {
            TraktAuthRepository.isAuthenticated.collect { authenticated ->
                if (authenticated) {
                    refreshAsync(setOf(TrackingRatingScope.MOVIE, TrackingRatingScope.SHOW), force = false)
                } else {
                    cache.value = RatingsCache()
                }
            }
        }
    }

    fun canRate(target: TrackingRatingTarget): Boolean {
        if (target.scope !in supportedScopes) return false
        if (target.scope == TrackingRatingScope.SEASON && target.season == null) return false
        if (target.scope == TrackingRatingScope.EPISODE && (target.season == null || target.episode == null)) {
            return false
        }
        return target.ids.traktRequestIds() != null
    }

    suspend fun normalize(target: TrackingRatingTarget): TrackingRatingTarget {
        if (target.scope != TrackingRatingScope.EPISODE) return animeTarget(target)
        val catalog = target.catalog ?: return target
        val mapped = try {
            TraktEpisodeMappingService.resolveEpisodeMapping(
                contentId = catalog.contentId,
                contentType = catalog.contentType,
                videoId = catalog.videoId,
                season = target.season,
                episode = target.episode,
                episodeTitle = target.episodeTitle,
            )
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            null
        } ?: return target
        return target.copy(season = mapped.season, episode = mapped.episode)
    }

    private suspend fun animeTarget(target: TrackingRatingTarget): TrackingRatingTarget {
        if (target.kind != TrackingMediaKind.ANIME) return target
        val catalog = target.catalog ?: return target
        val catalogType = catalog.contentType.trim().lowercase()
        if (target.scope == TrackingRatingScope.SHOW && (catalogType == "movie" || catalogType == "film")) {
            return target.copy(scope = TrackingRatingScope.MOVIE)
        }
        val remapsSeason = target.scope == TrackingRatingScope.SHOW ||
            (target.scope == TrackingRatingScope.SEASON && target.season == 1)
        if (!remapsSeason) return target
        val catalogIds = parseTrackingExternalIds(catalog.contentId)
        if (!catalogIds.imdb.isNullOrBlank() || catalogIds.tmdb != null || !catalogIds.tvdb.isNullOrBlank() || catalogIds.trakt != null) {
            return target
        }
        val (source, id) = when {
            catalogIds.kitsu != null -> "kitsu" to catalogIds.kitsu
            catalogIds.mal != null -> "mal" to catalogIds.mal
            catalogIds.anilist != null -> "anilist" to catalogIds.anilist
            catalogIds.anidb != null -> "anidb" to catalogIds.anidb
            else -> return target
        }
        val resolved = try {
            SimklIdResolver.resolveIds(source, id.toString(), "anime")
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        } ?: return target
        val season = resolved.tvdbSeason?.takeIf { it > 1 } ?: return target
        val imdb = resolved.imdb?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) }
        return target.copy(
            scope = TrackingRatingScope.SEASON,
            season = season,
            ids = target.ids.mergeMissing(TrackingExternalIds(imdb = imdb)),
        )
    }

    suspend fun fetchRatings(profileId: Int, scope: TrackingRatingScope): List<TrackingRatingRecord> {
        val headers = headers(profileId)
        val type = when (scope) {
            TrackingRatingScope.MOVIE -> "movies"
            TrackingRatingScope.SHOW -> "shows"
            TrackingRatingScope.SEASON -> "seasons"
            TrackingRatingScope.EPISODE -> "episodes"
        }
        val rows = mutableListOf<JsonElement>()
        val first = request(
            "GET",
            "$TRAKT_RATINGS_BASE_URL/sync/ratings/$type?limit=$TRAKT_RATINGS_PAGE_LIMIT",
            headers,
        )
        rows += json.parseToJsonElement(first.body.ifBlank { "[]" }).arrayOrEmpty()
        val pageCount = first.header("X-Pagination-Page-Count")?.toIntOrNull() ?: 1
        val limit = first.header("X-Pagination-Limit")?.toIntOrNull()
        for (page in 2..pageCount.coerceAtMost(TRAKT_RATINGS_MAX_PAGES)) {
            val limitQuery = limit?.let { "&limit=$it" }.orEmpty()
            val response = request("GET", "$TRAKT_RATINGS_BASE_URL/sync/ratings/$type?page=$page$limitQuery", headers)
            rows += json.parseToJsonElement(response.body.ifBlank { "[]" }).arrayOrEmpty()
        }
        return rows.mapNotNull { row -> row.objectOrNull()?.let { traktRatingRecord(scope, it) } }
    }

    suspend fun setRating(profileId: Int, target: TrackingRatingTarget, rating: Int) {
        val response = request(
            method = "POST",
            url = "$TRAKT_RATINGS_BASE_URL/sync/ratings",
            headers = headers(profileId),
            body = buildTraktRatingBody(target, rating).toString(),
        )
        val payload = json.parseToJsonElement(response.body.ifBlank { "{}" }).objectOrNull()
        val added = payload?.get("added").countersTotal()
        if (added <= 0 || payload?.get("not_found").notFoundTotal() > 0) {
            throw TrackingRatingException("Trakt did not find this item")
        }
    }

    suspend fun removeRating(profileId: Int, target: TrackingRatingTarget) {
        val response = request(
            method = "POST",
            url = "$TRAKT_RATINGS_BASE_URL/sync/ratings/remove",
            headers = headers(profileId),
            body = buildTraktRatingBody(target, null).toString(),
        )
        val payload = json.parseToJsonElement(response.body.ifBlank { "{}" }).objectOrNull()
        // An empty/malformed body deleted nothing; only a positive deleted counter
        // (or an explicit not_found) proves the server processed the removal.
        if (payload?.get("deleted").countersTotal() <= 0 ||
            payload?.get("not_found").notFoundTotal() > 0
        ) {
            throw TrackingRatingException("Trakt did not find this item")
        }
    }

    // Desktop TrackingRatingProvider interface (Enhanced uses canRate/fetchRatings/setRating above).
    override val supportedRatingScopes: Set<TrackingRatingScope> get() = supportedScopes
    override val changes: Flow<Any?> = combine(
        cache,
        TraktSyncRepository.state.map { it.snapshot.ratings }.distinctUntilChanged(),
    ) { _, _ -> Unit }

    override fun supports(media: TrackingMediaReference): Boolean = canRate(media.toRatingTarget())

    override fun rating(media: TrackingMediaReference): Double? = ratingForTarget(media.toRatingTarget())

    override fun supportsRatingTarget(target: TrackingRatingTarget): Boolean = canRate(target)

    override fun ratingForTarget(target: TrackingRatingTarget): Double? {
        val profileId = ProfileRepository.activeProfileId
        val current = cache.value
        if (current.profileId != profileId) {
            refreshAsync(setOf(target.scope), force = false)
            return null
        }
        val effective = current.normalizedAliases[target.key] ?: target.also { normalizeAsync(it) }
        refreshAsync(setOf(effective.scope), force = false)
        val cached = current.recordsByScope[effective.scope]
            ?.firstOrNull { record -> record.matches(effective) }
            ?.rating
            ?.toDouble()
        if (cached != null) return cached
        // Snapshot fallback only while this scope's cache has never loaded; once loaded,
        // absence means removed — falling back would resurrect externally removed ratings.
        return if (effective.scope in current.loadedAtMs) null else snapshotRating(effective)
    }

    override suspend fun rate(
        profileId: Int,
        media: TrackingMediaReference,
        rating: Int?,
    ): TrackingMutationResult = rateTarget(profileId, media.toRatingTarget(), rating)

    override suspend fun rateTarget(
        profileId: Int,
        target: TrackingRatingTarget,
        rating: Int?,
    ): TrackingMutationResult = try {
        val normalized = normalize(target)
        if (rating == null) removeRating(profileId, normalized) else setRating(profileId, normalized, rating)
        applyToCache(profileId, target, normalized, rating)
        commitRatingReceipt(profileId, normalized, rating)
        TrackingMutationResult(attemptedCount = 1)
    } catch (error: TrackingRatingException) {
        TrackingMutationResult(attemptedCount = 1, notFoundCount = 1)
    }

    /** Persisted-snapshot rating for a cold cache; also kicks the engine load. */
    private fun snapshotRating(target: TrackingRatingTarget): Double? {
        TraktSyncRepository.ensureLoaded()
        val type = when (target.scope) {
            TrackingRatingScope.MOVIE -> TraktRatingType.MOVIE
            TrackingRatingScope.SHOW -> TraktRatingType.SHOW
            TrackingRatingScope.EPISODE -> TraktRatingType.EPISODE
            // The sync snapshot does not carry season ratings.
            TrackingRatingScope.SEASON -> return null
        }
        val ids = target.ids.toSyncIds() ?: return null
        return TraktSyncRepository.state.value.snapshot.ratings
            ?.firstOrNull { it.matches(type, ids, target.season, target.episode) }
            ?.rating
            ?.toDouble()
    }

    private suspend fun commitRatingReceipt(
        profileId: Int,
        target: TrackingRatingTarget,
        rating: Int?,
    ) {
        // Receipts apply to the active profile's snapshot only.
        if (profileId != ProfileRepository.activeProfileId) return
        val type = when (target.scope) {
            TrackingRatingScope.MOVIE -> TraktRatingType.MOVIE
            TrackingRatingScope.SHOW -> TraktRatingType.SHOW
            TrackingRatingScope.EPISODE -> TraktRatingType.EPISODE
            TrackingRatingScope.SEASON -> null
        }
        val ids = target.ids.toSyncIds()
        if (type == null || ids == null) {
            TraktSyncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
            return
        }
        TraktSyncRepository.commit(
            TraktMutationReceipt.RatingChanged(
                type = type,
                media = TraktSyncMedia(ids, target.title, target.year),
                rating = rating,
                ratedAtMs = nowMs(),
                season = target.season,
                number = target.episode,
            ),
        )
        TraktSyncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
    }

    override fun onEnabled() {
        refreshAsync(supportedScopes, force = true)
    }

    private fun refreshAsync(scopes: Set<TrackingRatingScope>, force: Boolean) {
        val profileId = ProfileRepository.activeProfileId
        val current = cache.value
        val now = nowMs()
        val stale = scopes.filter { ratingScope ->
            force || current.profileId != profileId ||
                now - (current.loadedAtMs[ratingScope] ?: 0L) > TRAKT_RATINGS_CACHE_TTL_MS
        }
        if (stale.isEmpty()) return
        scope.launch {
            refreshMutex.withLock {
                stale.forEach { ratingScope ->
                    val latest = cache.value
                    val fresh = latest.profileId == profileId &&
                        nowMs() - (latest.loadedAtMs[ratingScope] ?: 0L) <= TRAKT_RATINGS_CACHE_TTL_MS
                    if (!force && fresh) return@forEach
                    try {
                        val records = fetchRatings(profileId, ratingScope)
                        if (ProfileRepository.activeProfileId != profileId) return@withLock
                        cache.update { state ->
                            val base = if (state.profileId == profileId) state else RatingsCache(profileId = profileId)
                            base.copy(
                                recordsByScope = base.recordsByScope + (ratingScope to records),
                                loadedAtMs = base.loadedAtMs + (ratingScope to nowMs()),
                            )
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        log.w { "Failed to fetch Trakt ${ratingScope.name.lowercase()} ratings: ${error.message}" }
                        // Back off instead of leaving loadedAtMs unstamped: every read
                        // would otherwise enqueue another serial retry behind the mutex
                        // (a screen of episode cards against a failing endpoint).
                        if (ProfileRepository.activeProfileId == profileId) {
                            cache.update { state ->
                                if (state.profileId != profileId) {
                                    state
                                } else {
                                    state.copy(
                                        loadedAtMs = state.loadedAtMs + (ratingScope to
                                            nowMs() - TRAKT_RATINGS_CACHE_TTL_MS + TRAKT_RATINGS_FAILURE_RETRY_MS),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /** Resolves Trakt coordinates for [target] in the background so later reads can match. */
    private fun normalizeAsync(target: TrackingRatingTarget) {
        val needsNormalize = (target.scope == TrackingRatingScope.EPISODE && target.catalog != null) ||
            (target.kind == TrackingMediaKind.ANIME &&
                (target.scope == TrackingRatingScope.SHOW || target.scope == TrackingRatingScope.SEASON))
        if (!needsNormalize) return
        val key = target.key
        val started = synchronized(normalizeLock) {
            if (key in cache.value.normalizedAliases || !normalizing.add(key)) false else true
        }
        if (!started) return
        scope.launch {
            try {
                val normalized = normalize(target)
                cache.update { state ->
                    if (state.profileId != ProfileRepository.activeProfileId) {
                        state
                    } else {
                        val aliases = if (state.normalizedAliases.size >= TRAKT_RATINGS_ALIAS_LIMIT) {
                            emptyMap()
                        } else {
                            state.normalizedAliases
                        }
                        state.copy(normalizedAliases = aliases + (key to normalized))
                    }
                }
                if (normalized.scope != target.scope) {
                    refreshAsync(setOf(normalized.scope), force = false)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                log.w { "Failed to normalize Trakt rating target: ${error.message}" }
            } finally {
                synchronized(normalizeLock) { normalizing.remove(key) }
            }
        }
    }

    private fun applyToCache(
        profileId: Int,
        original: TrackingRatingTarget,
        normalized: TrackingRatingTarget,
        rating: Int?,
    ) {
        // Profile switched mid-write: resetting the cache to the old profile would
        // clobber the new profile's ratings state.
        if (profileId != ProfileRepository.activeProfileId) return
        cache.update { state ->
            val base = if (state.profileId == profileId) state else RatingsCache(profileId = profileId)
            val records = base.recordsByScope[normalized.scope].orEmpty()
                .filterNot { record -> record.matches(normalized) } +
                listOfNotNull(
                    rating?.let {
                        TrackingRatingRecord(
                            scope = normalized.scope,
                            ids = normalized.ids,
                            rating = it,
                            season = normalized.season,
                            episode = normalized.episode,
                        )
                    },
                )
            base.copy(
                recordsByScope = base.recordsByScope + (normalized.scope to records),
                normalizedAliases = base.normalizedAliases + (original.key to normalized),
            )
        }
    }

    private suspend fun headers(profileId: Int): Map<String, String> {
        if (profileId != ProfileRepository.activeProfileId) throw CancellationException("Trakt profile changed")
        return TraktAuthRepository.authorizedHeaders(profileId)
            ?: throw TrackingRatingException("Trakt is not connected")
    }

    private suspend fun request(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String = "",
    ): RawHttpResponse {
        val response = httpRequestRaw(
            method = method,
            url = url,
            headers = mapOf(
                "Accept" to "application/json",
                "Content-Type" to "application/json",
            ) + headers,
            body = body,
        )
        if (response.status !in 200..299) {
            throw TrackingRatingException("Trakt request failed (HTTP ${response.status})")
        }
        return response
    }

    private fun RawHttpResponse.header(name: String): String? =
        headers.entries.firstOrNull { (key, _) -> key.equals(name, ignoreCase = true) }
            ?.value
            ?.substringBefore(',')
            ?.trim()

    private fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()
}

internal fun buildTraktRatingBody(target: TrackingRatingTarget, rating: Int?): JsonObject {
    val ids = target.ids.traktRequestIds() ?: throw TrackingRatingException("Missing Trakt ids")
    val item = buildJsonObject {
        target.title?.let { put("title", it) }
        target.year?.let { put("year", it) }
        put("ids", ids)
        when (target.scope) {
            TrackingRatingScope.MOVIE, TrackingRatingScope.SHOW -> rating?.let { put("rating", it) }
            TrackingRatingScope.SEASON -> put(
                "seasons",
                JsonArray(listOf(buildJsonObject {
                    put("number", requireNotNull(target.season))
                    rating?.let { put("rating", it) }
                })),
            )
            TrackingRatingScope.EPISODE -> put(
                "seasons",
                JsonArray(listOf(buildJsonObject {
                    put("number", requireNotNull(target.season))
                    put("episodes", JsonArray(listOf(buildJsonObject {
                        put("number", requireNotNull(target.episode))
                        rating?.let { put("rating", it) }
                    })))
                })),
            )
        }
    }
    val group = if (target.scope == TrackingRatingScope.MOVIE) "movies" else "shows"
    return buildJsonObject { put(group, JsonArray(listOf(item))) }
}

internal fun traktRatingRecord(scope: TrackingRatingScope, row: JsonObject): TrackingRatingRecord? {
    val rating = row.intOrNull("rating") ?: return null
    return when (scope) {
        TrackingRatingScope.MOVIE -> TrackingRatingRecord(
            scope, row["movie"].objectOrNull()?.get("ids").toTrackingExternalIds(), rating,
        )
        TrackingRatingScope.SHOW -> TrackingRatingRecord(
            scope, row["show"].objectOrNull()?.get("ids").toTrackingExternalIds(), rating,
        )
        TrackingRatingScope.SEASON -> {
            val season = row["season"].objectOrNull()?.intOrNull("number") ?: return null
            TrackingRatingRecord(
                scope, row["show"].objectOrNull()?.get("ids").toTrackingExternalIds(), rating, season = season,
            )
        }
        TrackingRatingScope.EPISODE -> {
            val episode = row["episode"].objectOrNull() ?: return null
            TrackingRatingRecord(
                scope,
                row["show"].objectOrNull()?.get("ids").toTrackingExternalIds(),
                rating,
                season = episode.intOrNull("season") ?: return null,
                episode = episode.intOrNull("number") ?: return null,
            )
        }
    }
}

internal fun TrackingExternalIds.traktRequestIds(): JsonObject? {
    val value = buildJsonObject {
        trakt?.let { put("trakt", it) }
        imdb?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) }?.let { put("imdb", it) }
        tmdb?.let { put("tmdb", it) }
        tvdb?.trim()?.toLongOrNull()?.let { put("tvdb", it) }
    }
    return value.takeIf { it.isNotEmpty() }
}

private fun TrackingExternalIds.toSyncIds(): TraktSyncIds? = TraktSyncIds(
    trakt = trakt?.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt(),
    imdb = imdb?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) },
    tmdb = tmdb?.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt(),
    tvdb = tvdb?.trim()?.toIntOrNull(),
).takeIf(TraktSyncIds::hasAnyId)
