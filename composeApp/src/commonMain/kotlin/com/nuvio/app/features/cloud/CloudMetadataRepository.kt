package com.nuvio.app.features.cloud

import com.nuvio.app.core.storage.AppFileCache
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.features.profiles.MAX_PROFILES
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.tmdb.TmdbMetadataService
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.features.tmdb.buildTmdbUrl
import io.ktor.http.encodeURLParameter
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

@Serializable
data class CloudTitleMeta(
    val tmdbId: Int = 0,
    val imdbId: String? = null,
    val type: String = "movie",
    val name: String = "",
    val poster: String? = null,
    val background: String? = null,
    val year: Int? = null,
    val genreIds: List<Int>? = null,
    val checkedAtMs: Long = 0,
    val manual: Boolean = false,
    /** Earliest retry time for a not-found entry; 0 = legacy default. */
    val retryAfterMs: Long = 0,
) {
    val found: Boolean
        get() = tmdbId > 0

    val contentId: String
        get() = imdbId?.takeIf { it.startsWith("tt") } ?: "tmdb:$tmdbId"
}

internal data class CloudTitleFile(
    val item: CloudLibraryItem,
    val file: CloudLibraryFile,
    val parsed: CloudParsedTitle?,
)

internal fun CloudLibraryItem.cloudTitleFiles(): List<CloudTitleFile> {
    val files = playableFiles
    val fileParses = files.map { parseCloudTitleCached(it.name) }
    // A folder item holding several different movies must keep each
    // file's own title; the folder name only stands in when the files
    // parse to a single title (folder-per-movie) or not at all.
    val distinctTitles = fileParses.filterNotNull()
        .filter { !it.isSeries }
        .map { it.lookupKey }
        .distinct()
    val folderParse = parseCloudTitleCached(name)
    return files.mapIndexed { index, file ->
        val fromFile = fileParses[index]
        val parsed = when {
            fromFile == null -> folderParse
            fromFile.isSeries -> fromFile
            files.size > 1 && distinctTitles.size <= 1 -> folderParse ?: fromFile
            else -> fromFile
        }
        CloudTitleFile(item = this, file = file, parsed = parsed)
    }
}

object CloudMetadataRepository {
    // Fix-match overrides (manual entries) are per-profile user data, like
    // the cloud items cache and WebDAV connections: the file is
    // profile-scoped and the in-memory map reloads on profile switch, so one
    // profile's manual matches never leak into (or overwrite) another's.
    // The pre-scoping shared file is adopted once by the first profile to
    // load (single-profile users keep their matches) and then cleared; its
    // entries cannot be attributed to a profile after the fact.
    private const val LegacyCachePath = "cloud_library/title_metadata.json"
    private fun cachePath(profileId: Int): String =
        "cloud_library/${ProfileScopedKey.of("title_metadata", profileId)}.json"
    private const val RetryNotFoundMs = 3L * 24 * 60 * 60 * 1000
    // Transient failures (offline, 429, 5xx, bad TMDB key) retry soon;
    // only a successful empty search earns the 3-day not-found cache.
    private const val RetryTransientMs = 30L * 60 * 1000
    private const val MaxSearchResults = 12
    private const val FlushBatchSize = 24
    // Per-title lookup budget: one hung TMDB request (60s HTTP timeout)
    // must not stall its whole publish batch on low-end hardware.
    private const val LookupTimeoutMs = 10_000L
    // 429 backoff: stop the batch and retry much later than a generic
    // transient failure instead of hammering a rate-limited API.
    private const val RetryRateLimitedMs = 2L * 60 * 60 * 1000
    // Found-but-incomplete entries (missing imdbId/poster/genres) are
    // backfilled at most weekly per title, capped per request.
    private const val RetryBackfillMs = 7L * 24 * 60 * 60 * 1000
    private const val MaxBackfillPerRequest = 48
    private const val RequestRescanGuardMs = 60_000L

    // Poster/title cache eviction cap: the map is decoded synchronously on
    // first use and re-encoded whole on persist, so it must stay bounded on
    // low-end hardware. Manual (fix-match) entries are never evicted.
    private val maxCachedMetas: Int
        get() = if (PerformanceSettingsRepository.isEnabled) 3_000 else 6_000

    // TMDB lookups run with capped concurrency (lower in performance mode,
    // e.g. Surface Go 2) and publish in batches, so a large cloud library
    // neither floods the network nor recomposes the poster grid per title.
    // Results are cached on disk (see cachePath), so this only runs for
    // titles not matched before.
    private val lookupConcurrency: Int
        get() = if (PerformanceSettingsRepository.isEnabled) 2 else 4
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), CloudTitleMeta.serializer())
    private const val GenreCachePath = "cloud_library/tmdb_genres.json"
    private val genreSerializer = MapSerializer(Int.serializer(), String.serializer())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // SynchronizedObject, not a coroutine Mutex: clearing in-flight keys
    // from a finally/non-suspend hook must not itself suspend (a cancelled
    // withLock in finally leaked keys for the whole session).
    private val inFlightLock = SynchronizedObject()
    private val inFlight = mutableSetOf<String>()
    private val _metas = MutableStateFlow<Map<String, CloudTitleMeta>>(emptyMap())
    val metas: StateFlow<Map<String, CloudTitleMeta>> = _metas.asStateFlow()
    private var loadedProfileId: Int? = null
    private val loadLock = SynchronizedObject()
    // Rescan guard: request() is re-triggered after every published
    // batch and on every streams load; identical item sets within a
    // short window need no O(items x files) rescan (in-flight/cache
    // dedupe already covers the work). Cleared by override/reset.
    private var lastRequestSignature: String? = null
    private var lastRequestAtMs: Long = 0L
    private val requestJobsLock = SynchronizedObject()
    private val requestJobs = mutableSetOf<Job>()
    private val _genreNames = MutableStateFlow<Map<Int, String>>(emptyMap())
    val genreNames: StateFlow<Map<Int, String>> = _genreNames.asStateFlow()
    private var genreNamesRequested = false
    private val genreBackfillInFlight = mutableSetOf<String>()

    private fun ensureLoaded() {
        val profileId = ProfileRepository.activeProfileId
        if (loadedProfileId == profileId) return
        // Guard the load: concurrent first access (UI + streams thread
        // via metaFor) previously double-read and could publish the old
        // profile's map; loadedProfileId is set only after the read.
        val adoptedLegacy = synchronized(loadLock) {
            if (loadedProfileId == profileId) {
                false
            } else {
                loadForProfile(profileId)
            }
        }
        // Persist outside loadLock: persist() re-enters ensureLoaded().
        if (adoptedLegacy) persist(profileId)
    }

    /** Returns true when a legacy payload was adopted and needs persisting. */
    private fun loadForProfile(profileId: Int): Boolean {
        val scoped = runCatching {
            AppFileCache.read(cachePath(profileId))?.takeIf { it.isNotBlank() }
        }.getOrNull()
        val payload = scoped ?: runCatching {
            AppFileCache.read(LegacyCachePath)?.takeIf { it.isNotBlank() }
        }.getOrNull()?.also {
            // Adopted into this profile; clear the shared legacy file so no
            // other profile adopts (and leaks) the same matches.
            runCatching { AppFileCache.delete(LegacyCachePath) }
        }
        val restored = payload
            ?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }
            .orEmpty()
        // Replace, not merge: entries in memory belong to the old profile.
        _metas.value = pruneCloudMetas(restored, maxCachedMetas)
        loadedProfileId = profileId
        return scoped == null && restored.isNotEmpty()
    }

    /**
     * Profile-switch hook: cancel the old profile's lookup/genre jobs
     * and clear in-flight keys, or they block the new profile's
     * request() for the same titles (publish/persist guards prevented
     * cross-profile writes, not the blocking). The map itself reloads
     * lazily via [ensureLoaded].
     */
    fun onProfileChanged() {
        synchronized(requestJobsLock) { requestJobs.forEach { it.cancel() } }
        synchronized(inFlightLock) {
            inFlight.clear()
            genreBackfillInFlight.clear()
        }
        lastRequestSignature = null
    }

    internal fun metaFor(parsed: CloudParsedTitle?): CloudTitleMeta? {
        ensureLoaded()
        if (parsed == null) return null
        return _metas.value.cloudMetaFor(parsed)
    }

    /**
     * Profile-deletion hook: delete that profile's title metadata
     * (including manual fix-match overrides), not just the active
     * profile's, so a recreated profile reusing the index inherits none.
     */
    fun removeProfile(profileId: Int) {
        if (profileId == loadedProfileId || profileId == ProfileRepository.activeProfileId) {
            synchronized(requestJobsLock) { requestJobs.forEach { it.cancel() } }
            synchronized(inFlightLock) {
                inFlight.clear()
                genreBackfillInFlight.clear()
            }
            synchronized(loadLock) { loadedProfileId = null }
            _metas.value = emptyMap()
            lastRequestSignature = null
        }
        runCatching { AppFileCache.delete(cachePath(profileId)) }
    }

    /** Account-wipe hook: drop in-memory metas and every profile's file. */
    fun clearLocalState() {
        synchronized(requestJobsLock) { requestJobs.forEach { it.cancel() } }
        synchronized(inFlightLock) {
            inFlight.clear()
            genreBackfillInFlight.clear()
        }
        synchronized(loadLock) { loadedProfileId = null }
        lastRequestSignature = null
        _metas.value = emptyMap()
        _genreNames.value = emptyMap()
        genreNamesRequested = false
        (1..MAX_PROFILES).forEach { profileId ->
            runCatching { AppFileCache.delete(cachePath(profileId)) }
        }
        runCatching { AppFileCache.delete(LegacyCachePath) }
        runCatching { AppFileCache.delete(GenreCachePath) }
    }

    /** [request] plus a bounded wait for the lookups it triggered. */
    suspend fun requestAndAwait(items: List<CloudLibraryItem>, timeoutMs: Long) {
        request(items)
        // Join every in-flight batch: in-flight dedupe means this call's
        // titles may be owned by an earlier request's job.
        val jobs = synchronized(requestJobsLock) { requestJobs.toList() }
        if (jobs.isEmpty()) return
        withTimeoutOrNull(timeoutMs.coerceAtLeast(0L)) { jobs.forEach { it.join() } }
    }

    fun request(items: List<CloudLibraryItem>) {
        // Scan + first cache decode run on Dispatchers.Default (scope), not
        // the caller's (main) thread: metas publish in batches of 24, so a
        // synchronous O(items x files) scan per batch janked typing/scroll.
        val profileId = ProfileRepository.activeProfileId
        val job = scope.launch {
            if (ProfileRepository.activeProfileId != profileId) return@launch
            ensureLoaded()
            // Cheap identity signature (no per-file parse): skip the
            // full rescan when the same item set was just requested.
            val signature = buildString {
                append(profileId).append('|').append(items.size).append('|')
                var hash = 0
                items.forEach { hash = hash * 31 + it.stableKey.hashCode() }
                append(hash)
            }
            val nowMs = kotlin.time.Clock.System.now().toEpochMilliseconds()
            if (signature == lastRequestSignature &&
                nowMs - lastRequestAtMs in 0 until RequestRescanGuardMs
            ) {
                return@launch
            }
            lastRequestSignature = signature
            lastRequestAtMs = nowMs
            requestWanted(items, profileId)
        }
        synchronized(requestJobsLock) { requestJobs += job }
        job.invokeOnCompletion { synchronized(requestJobsLock) { requestJobs -= job } }
    }

    private suspend fun requestWanted(items: List<CloudLibraryItem>, profileId: Int) {
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        val wanted = items.asSequence()
            .flatMap { it.cloudTitleFiles().asSequence() }
            .mapNotNull { it.parsed }
            .distinctBy { it.lookupKey }
            .filter { parsed ->
                val cached = _metas.value[parsed.lookupKey]
                // A found/manual entry under any legacy key form already
                // answers this title; a legacy not-found does not block
                // re-matching under the normalized key.
                val legacy = parsed.legacyLookupKeys.firstNotNullOfOrNull { _metas.value[it] }
                when {
                    cached == null -> legacy == null || (!legacy.found && !legacy.manual)
                    // Found matches were never backfilled: a missing
                    // imdbId (fetch failure at match time) permanently
                    // broke cloud-as-source IMDb matching, a missing
                    // poster never filled, and empty genreIds excluded
                    // the title from genre facets forever. Backfill by
                    // tmdbId (never re-search, so the match cannot
                    // change), gated by retryAfterMs.
                    cached.found -> needsBackfill(cached) && now >= cached.retryAfterMs
                    cached.manual -> false
                    cached.retryAfterMs > 0 -> now >= cached.retryAfterMs
                    else -> now - cached.checkedAtMs > RetryNotFoundMs
                }
            }
            .toList()
        if (wanted.isEmpty()) return
        // Cap backfill work per request so a library full of incomplete
        // found entries cannot crowd out new-title matching; the rest
        // backfill on later requests.
        var backfillBudget = MaxBackfillPerRequest
        val cappedWanted = wanted.filter { parsed ->
            val cached = _metas.value[parsed.lookupKey]
            if (cached?.found == true) {
                if (backfillBudget <= 0) return@filter false
                backfillBudget--
            }
            true
        }
        run {
            val pending = synchronized(inFlightLock) {
                cappedWanted.filter { inFlight.add(it.lookupKey) }
            }
            try {
                val permits = Semaphore(lookupConcurrency)
                var rateLimited = false
                for (chunk in pending.chunked(FlushBatchSize)) {
                    if (rateLimited) break
                    if (ProfileRepository.activeProfileId != profileId) break
                    val batch = coroutineScope {
                        chunk.map { parsed ->
                            async {
                                permits.withPermit {
                                    val checkedAt =
                                        kotlin.time.Clock.System.now().toEpochMilliseconds()
                                    val cached = _metas.value[parsed.lookupKey]
                                    val meta = try {
                                        if (rateLimited) {
                                            // 429 seen in this batch: do not
                                            // keep hammering TMDB.
                                            transientMeta(checkedAt, RetryRateLimitedMs, cached)
                                        } else {
                                            withTimeoutOrNull(LookupTimeoutMs) {
                                                if (cached?.found == true) {
                                                    backfillMeta(cached, checkedAt)
                                                } else {
                                                    // Null = search succeeded
                                                    // but no acceptable match:
                                                    // cache not-found 3 days.
                                                    lookup(parsed) ?: CloudTitleMeta(
                                                        checkedAtMs = checkedAt,
                                                        retryAfterMs = checkedAt + RetryNotFoundMs,
                                                    )
                                                }
                                            } ?: transientMeta(checkedAt, RetryTransientMs, cached)
                                        }
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (error: Exception) {
                                        // Transient failure (offline, 429,
                                        // 5xx, invalid TMDB key): do not
                                        // poison matching for 3 days.
                                        val limited = isRateLimited(error)
                                        if (limited) rateLimited = true
                                        transientMeta(
                                            checkedAt,
                                            if (limited) RetryRateLimitedMs else RetryTransientMs,
                                            cached,
                                        )
                                    }
                                    parsed.lookupKey to meta
                                }
                            }
                        }.awaitAll().toMap()
                    }
                    publish(batch, profileId)
                }
                persist(profileId)
            } finally {
                synchronized(inFlightLock) {
                    inFlight.removeAll(pending.map { it.lookupKey }.toSet())
                }
            }
        }
    }

    private fun needsBackfill(meta: CloudTitleMeta): Boolean =
        meta.found && (meta.imdbId.isNullOrBlank() || meta.poster.isNullOrBlank() ||
            meta.genreIds.isNullOrEmpty())

    /**
     * Transient-failure entry. For a found entry being backfilled, keep
     * the match and only push the next backfill attempt out — a network
     * failure must never erase a good match.
     */
    private fun transientMeta(
        checkedAt: Long,
        retryMs: Long,
        cached: CloudTitleMeta?,
    ): CloudTitleMeta =
        if (cached?.found == true) {
            cached.copy(retryAfterMs = checkedAt + retryMs)
        } else {
            CloudTitleMeta(
                checkedAtMs = checkedAt,
                retryAfterMs = checkedAt + retryMs,
            )
        }

    private fun isRateLimited(error: Exception): Boolean {
        val message = error.message.orEmpty()
        return "429" in message || "too many requests" in message.lowercase()
    }

    /**
     * Fills missing imdbId/poster/background/genres for an already-found
     * match by tmdbId. Never re-searches, so the chosen match (manual
     * overrides included) cannot change underneath the user.
     */
    private suspend fun backfillMeta(
        cached: CloudTitleMeta,
        checkedAt: Long,
    ): CloudTitleMeta {
        var result = cached.copy(retryAfterMs = checkedAt + RetryBackfillMs)
        if (result.imdbId.isNullOrBlank()) {
            TmdbService.tmdbToImdb(result.tmdbId, result.type)?.let { imdb ->
                result = result.copy(imdbId = imdb)
            }
        }
        if (result.poster.isNullOrBlank() || result.background.isNullOrBlank() ||
            result.genreIds.isNullOrEmpty()
        ) {
            val endpoint = if (result.type == "series") "tv" else "movie"
            val details = fetch<TmdbDetails>("$endpoint/${result.tmdbId}")
            if (details != null) {
                result = result.copy(
                    poster = result.poster?.takeIf { it.isNotBlank() }
                        ?: details.posterPath?.let(::posterUrl),
                    background = result.background?.takeIf { it.isNotBlank() }
                        ?: details.backdropPath?.let(::backdropUrl),
                    genreIds = result.genreIds?.takeIf { it.isNotEmpty() }
                        ?: details.genres?.map { it.id },
                )
                details.genres?.let(::rememberGenreNames)
            }
        }
        return result
    }

    fun requestGenres(items: List<CloudLibraryItem>) {
        val profileId = ProfileRepository.activeProfileId
        if (!genreNamesRequested) {
            genreNamesRequested = true
            scope.launch { loadGenreNames() }
        }
        // Missing-genre scan off the caller thread, like request().
        // Tracked in requestJobs so profile switch/wipe cancels it too
        // (untracked genre jobs previously outlived both).
        val job = scope.launch {
            if (ProfileRepository.activeProfileId != profileId) return@launch
            ensureLoaded()
            requestMissingGenres(items, profileId)
        }
        synchronized(requestJobsLock) { requestJobs += job }
        job.invokeOnCompletion { synchronized(requestJobsLock) { requestJobs -= job } }
    }

    private suspend fun requestMissingGenres(items: List<CloudLibraryItem>, profileId: Int) {
        val current = _metas.value
        val missing = items.asSequence()
            .flatMap { it.cloudTitleFiles().asSequence() }
            .mapNotNull { it.parsed?.lookupKey }
            .distinct()
            .mapNotNull { key -> current[key]?.takeIf { it.found && it.genreIds == null }?.let { key to it } }
            .groupBy({ (_, meta) -> "${meta.type}:${meta.tmdbId}" }, { (key, _) -> key })
        if (missing.isEmpty()) return
        run {
            val pending = synchronized(inFlightLock) {
                missing.keys.filter { genreBackfillInFlight.add(it) }
            }
            try {
                pending.chunked(FlushBatchSize).forEach { chunk ->
                    val permits = Semaphore(lookupConcurrency)
                    val resolved = coroutineScope {
                        chunk.map { titleKey ->
                            async {
                                permits.withPermit { titleKey to fetchGenreIds(titleKey) }
                            }
                        }.awaitAll()
                            .mapNotNull { (titleKey, ids) -> ids?.let { titleKey to it } }
                            .toMap()
                    }
                    if (resolved.isNotEmpty() && ProfileRepository.activeProfileId == profileId) {
                        _metas.update { metas ->
                            metas + resolved.flatMap { (titleKey, ids) ->
                                missing[titleKey].orEmpty().mapNotNull { key ->
                                    metas[key]
                                        ?.takeIf { "${it.type}:${it.tmdbId}" == titleKey }
                                        ?.let { key to it.copy(genreIds = ids) }
                                }
                            }
                        }
                    }
                }
                persist(profileId)
            } finally {
                synchronized(inFlightLock) { genreBackfillInFlight.removeAll(pending.toSet()) }
            }
        }
    }

    private suspend fun fetchGenreIds(titleKey: String): List<Int>? {
        val endpoint = if (titleKey.startsWith("series:")) "tv" else "movie"
        val tmdbId = titleKey.substringAfter(':')
        val genres = try {
            fetch<TmdbGenres>("$endpoint/$tmdbId")?.genres
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        } ?: return null
        rememberGenreNames(genres)
        return genres.map { it.id }
    }

    private suspend fun loadGenreNames() {
        runCatching {
            AppFileCache.read(GenreCachePath)?.takeIf { it.isNotBlank() }
                ?.let { json.decodeFromString(genreSerializer, it) }
        }.getOrNull()?.let { cached -> _genreNames.update { cached + it } }
        var fetchedAny = false
        listOf("genre/movie/list", "genre/tv/list").forEach { endpoint ->
            val genres = runCatching { fetch<TmdbGenres>(endpoint)?.genres }.getOrNull()
                ?: return@forEach
            fetchedAny = true
            rememberGenreNames(genres)
        }
        if (!fetchedAny && _genreNames.value.isEmpty()) {
            // Offline first open previously latched genreNamesRequested
            // for the session and overwrote the cache with empty.
            genreNamesRequested = false
            return
        }
        if (_genreNames.value.isNotEmpty()) {
            runCatching {
                AppFileCache.write(
                    GenreCachePath,
                    json.encodeToString(genreSerializer, _genreNames.value),
                )
            }
        }
    }

    private fun rememberGenreNames(genres: List<TmdbGenre>) {
        val named = genres.mapNotNull { genre -> genre.name?.takeIf { it.isNotBlank() }?.let { genre.id to it } }
        if (named.isNotEmpty()) _genreNames.update { it + named }
    }

    private fun publish(batch: Map<String, CloudTitleMeta>, profileId: Int) {
        if (batch.isEmpty() || ProfileRepository.activeProfileId != profileId) return
        ensureLoaded()
        _metas.update { current ->
            pruneCloudMetas(
                current + batch.filter { (key, meta) ->
                    val existing = current[key]
                    // Manual overrides are never overwritten by auto
                    // results; a backfill of that same manual match
                    // (same tmdbId, manual flag preserved) may fill
                    // its missing imdbId/poster/genres.
                    existing?.manual != true ||
                        (meta.manual && meta.tmdbId == existing.tmdbId)
                },
                maxCachedMetas,
            )
        }
    }

    suspend fun search(query: String, series: Boolean): List<CloudTitleMeta> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        return if (series) {
            search<TvSearch>("search/tv", trimmed, null)?.results.orEmpty().take(MaxSearchResults).map { result ->
                CloudTitleMeta(
                    tmdbId = result.id,
                    type = "series",
                    name = result.name ?: trimmed,
                    poster = result.posterPath?.let(::searchPosterUrl),
                    background = result.backdropPath?.let(::backdropUrl),
                    year = result.firstAirDate?.take(4)?.toIntOrNull(),
                genreIds = result.genreIds,
                )
            }
        } else {
            search<MovieSearch>("search/movie", trimmed, null)?.results.orEmpty().take(MaxSearchResults).map { result ->
                CloudTitleMeta(
                    tmdbId = result.id,
                    type = "movie",
                    name = result.title ?: trimmed,
                    poster = result.posterPath?.let(::searchPosterUrl),
                    background = result.backdropPath?.let(::backdropUrl),
                    year = result.releaseDate?.take(4)?.toIntOrNull(),
                genreIds = result.genreIds,
                )
            }
        }
    }

    suspend fun override(lookupKeys: Collection<String>, chosen: CloudTitleMeta?) {
        ensureLoaded()
        // Capture the profile: a switch during the IMDb fetch must not
        // merge this profile's override into the new profile's map or
        // persist it under the new profile's file (or resurrect
        // metadata after profile deletion).
        val profileId = ProfileRepository.activeProfileId
        lastRequestSignature = null
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        val meta = chosen?.copy(
            checkedAtMs = now,
            manual = true,
            retryAfterMs = 0,
            poster = chosen?.poster?.replace("/w185/", "/w342/"),
        ) ?: CloudTitleMeta(checkedAtMs = now, manual = true)
        val allKeys = lookupKeys + lookupKeys.mapNotNull(::legacyLookupKeyOf)
        _metas.update { current -> current + allKeys.associateWith { meta } }
        // Whole-map encode+write off the caller's (UI) thread.
        withContext(Dispatchers.Default) { persist(profileId) }
        if (chosen == null || chosen.imdbId != null) return
        val imdb = TmdbService.tmdbToImdb(chosen.tmdbId, chosen.type) ?: return
        if (ProfileRepository.activeProfileId != profileId) return
        _metas.update { current ->
            current + allKeys.filter { current[it] == meta }.associateWith { meta.copy(imdbId = imdb) }
        }
        withContext(Dispatchers.Default) { persist(profileId) }
    }

    fun resetMatch(lookupKeys: Collection<String>) {
        ensureLoaded()
        val profileId = ProfileRepository.activeProfileId
        lastRequestSignature = null
        val allKeys = lookupKeys.toSet() + lookupKeys.mapNotNull(::legacyLookupKeyOf)
        _metas.update { current -> current - allKeys }
        scope.launch { persist(profileId) }
    }

    private fun persist(profileId: Int = ProfileRepository.activeProfileId) {
        // Never write one profile's metas under another profile's key.
        if (ProfileRepository.activeProfileId != profileId) return
        ensureLoaded()
        if (loadedProfileId != profileId) return
        val pruned = pruneCloudMetas(_metas.value, maxCachedMetas)
        if (pruned.size != _metas.value.size) _metas.value = pruned
        runCatching {
            AppFileCache.write(cachePath(profileId), json.encodeToString(serializer, pruned))
        }
    }

    private suspend fun lookup(parsed: CloudParsedTitle): CloudTitleMeta? {
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        return if (parsed.isSeries) {
            // Parsed year is often a season year, not the premiere
            // year: hard-filtering by first_air_date_year for season
            // > 1 let a same-name show premiered that year win. Only
            // filter when the season is unknown/1; scoring still
            // weighs the year (series-exempt from the remake rule).
            val yearFilter = parsed.year?.takeIf { (parsed.season ?: 1) <= 1 }
            val results = search<TvSearch>(
                "search/tv", parsed.title,
                yearFilter?.let { "first_air_date_year" to it.toString() },
            )?.results.orEmpty()
            val result = bestCloudMatch(
                parsed,
                results.map { candidate ->
                    CloudMatchCandidate(
                        titles = listOfNotNull(candidate.name, candidate.originalName),
                        year = candidate.firstAirDate?.take(4)?.toIntOrNull(),
                        value = candidate,
                    )
                },
            ) ?: yearFilter?.let {
                // Year-filtered search found nothing acceptable; retry
                // unfiltered and let scoring weigh the year.
                val unfiltered = search<TvSearch>("search/tv", parsed.title, null)?.results.orEmpty()
                bestCloudMatch(
                    parsed,
                    unfiltered.map { candidate ->
                        CloudMatchCandidate(
                            titles = listOfNotNull(candidate.name, candidate.originalName),
                            year = candidate.firstAirDate?.take(4)?.toIntOrNull(),
                            value = candidate,
                        )
                    },
                )
            } ?: return null
            // Shared id-mapping cache: details/hero lookups for the same
            // title reuse this instead of a second external_ids request.
            val imdb = TmdbService.tmdbToImdb(result.id, "tv")
            CloudTitleMeta(
                tmdbId = result.id,
                imdbId = imdb,
                type = "series",
                name = result.name ?: parsed.title,
                poster = result.posterPath?.let(::posterUrl),
                background = result.backdropPath?.let(::backdropUrl),
                year = result.firstAirDate?.take(4)?.toIntOrNull(),
                genreIds = result.genreIds,
                checkedAtMs = now,
            )
        } else {
            fun pick(results: List<MovieResult>): MovieResult? = bestCloudMatch(
                parsed,
                results.map { candidate ->
                    CloudMatchCandidate(
                        titles = listOfNotNull(candidate.title, candidate.originalTitle),
                        year = candidate.releaseDate?.take(4)?.toIntOrNull(),
                        value = candidate,
                    )
                },
            )
            val result = pick(
                search<MovieSearch>(
                    "search/movie", parsed.title,
                    parsed.year?.let { "year" to it.toString() },
                )?.results.orEmpty(),
            ) ?: parsed.year?.let {
                pick(search<MovieSearch>("search/movie", parsed.title, null)?.results.orEmpty())
            } ?: return null
            val imdb = TmdbService.tmdbToImdb(result.id, "movie")
            CloudTitleMeta(
                tmdbId = result.id,
                imdbId = imdb,
                type = "movie",
                name = result.title ?: parsed.title,
                poster = result.posterPath?.let(::posterUrl),
                background = result.backdropPath?.let(::backdropUrl),
                year = result.releaseDate?.take(4)?.toIntOrNull(),
                genreIds = result.genreIds,
                checkedAtMs = now,
            )
        }
    }

    private suspend inline fun <reified T> search(endpoint: String, query: String, extra: Pair<String, String>?): T? =
        fetch(endpoint, buildMap {
            put("query", query.encodeURLParameter())
            put("include_adult", "false")
            extra?.let { put(it.first, it.second) }
        })

    private suspend inline fun <reified T> fetch(endpoint: String, query: Map<String, String> = emptyMap()): T? {
        val url = buildTmdbUrl(endpoint, TmdbSettingsRepository.effectiveApiKey(), query)
        // Draw from the shared TMDB request budget (4/2) so a cloud refresh
        // overlapping browsing can't stack its own concurrency on top.
        return TmdbMetadataService.withRequestPermit {
            json.decodeFromString<T>(httpGetText(url))
        }
    }

    private fun posterUrl(path: String) = "https://image.tmdb.org/t/p/w342$path"
    // Fix-match rows are 40x60dp thumbs; w342 downloads were oversized.
    // override() upgrades the stored poster back to w342.
    private fun searchPosterUrl(path: String) = "https://image.tmdb.org/t/p/w185$path"
    private fun backdropUrl(path: String) = "https://image.tmdb.org/t/p/w780$path"

    @Serializable
    private data class MovieSearch(val results: List<MovieResult>? = null)

    @Serializable
    private data class MovieResult(
        val id: Int,
        val title: String? = null,
        @SerialName("original_title") val originalTitle: String? = null,
        @SerialName("poster_path") val posterPath: String? = null,
        @SerialName("backdrop_path") val backdropPath: String? = null,
        @SerialName("release_date") val releaseDate: String? = null,
        @SerialName("genre_ids") val genreIds: List<Int>? = null,
    )

    @Serializable
    private data class TvSearch(val results: List<TvResult>? = null)

    @Serializable
    private data class TvResult(
        val id: Int,
        val name: String? = null,
        @SerialName("original_name") val originalName: String? = null,
        @SerialName("poster_path") val posterPath: String? = null,
        @SerialName("backdrop_path") val backdropPath: String? = null,
        @SerialName("first_air_date") val firstAirDate: String? = null,
        @SerialName("genre_ids") val genreIds: List<Int>? = null,
    )

    @Serializable
    private data class TmdbDetails(
        @SerialName("poster_path") val posterPath: String? = null,
        @SerialName("backdrop_path") val backdropPath: String? = null,
        val genres: List<TmdbGenre>? = null,
    )

    @Serializable
    private data class TmdbGenre(val id: Int, val name: String? = null)

    @Serializable
    private data class TmdbGenres(val genres: List<TmdbGenre>? = null)
}

/**
 * Found meta for [parsed] under its current lookup key, falling back to
 * legacy key forms so matches cached (or manually fixed) before the key
 * carried a year / normalized title keep applying. A current-key entry
 * that exists but is not found (e.g. a manual unmatch) wins over any
 * legacy entry instead of resurrecting it.
 */
internal fun Map<String, CloudTitleMeta>.cloudMetaFor(parsed: CloudParsedTitle): CloudTitleMeta? {
    this[parsed.lookupKey]?.let { return it.takeIf { meta -> meta.found } }
    return parsed.legacyLookupKeys.firstNotNullOfOrNull { this[it] }?.takeIf { it.found }
}

/**
 * Evicts poster/title cache entries down to [maxEntries]. Manual fix-match
 * entries are user data and are never evicted (they may exceed the cap on
 * their own); among the rest, not-found entries go first, then the oldest
 * checked. Evicted titles simply re-lookup on next request.
 */
internal fun pruneCloudMetas(
    metas: Map<String, CloudTitleMeta>,
    maxEntries: Int,
): Map<String, CloudTitleMeta> {
    if (maxEntries <= 0 || metas.size <= maxEntries) return metas
    val manualCount = metas.values.count { it.manual }
    val keepNonManual = (maxEntries - manualCount).coerceAtLeast(0)
    val keptKeys = metas.entries
        .filter { !it.value.manual }
        .sortedWith(
            compareByDescending<Map.Entry<String, CloudTitleMeta>> { it.value.found }
                .thenByDescending { it.value.checkedAtMs },
        )
        .take(keepNonManual)
        .mapTo(mutableSetOf()) { it.key }
    return metas.filter { (key, meta) -> meta.manual || key in keptKeys }
}

/** Legacy (pre-year-in-key) form of a lookup key, or null if same. */
internal fun legacyLookupKeyOf(lookupKey: String): String? {
    val parts = lookupKey.split("|")
    if (parts.size != 3 || parts[2].isEmpty()) return null
    return "${parts[0]}|${parts[1]}|"
}

internal data class CloudMatchCandidate<T>(
    val titles: List<String>,
    val year: Int?,
    val value: T,
)

/**
 * Picks the best TMDB candidate for a parsed title instead of blindly
 * taking the first search result. Candidates are scored on normalized
 * title similarity and year proximity; below the threshold the title is
 * left unmatched (a wrong poster cached permanently is worse than none,
 * and fix-match remains available). Search order breaks ties.
 */
internal fun <T> bestCloudMatch(
    parsed: CloudParsedTitle,
    candidates: List<CloudMatchCandidate<T>>,
): T? {
    var best: T? = null
    var bestScore = MinCloudMatchScore
    for (candidate in candidates) {
        val score = cloudMatchScore(parsed, candidate.titles, candidate.year)
        if (score > bestScore) {
            bestScore = score
            best = candidate.value
        }
    }
    return best
}

private const val MinCloudMatchScore = 55

internal fun cloudMatchScore(
    parsed: CloudParsedTitle,
    candidateTitles: List<String>,
    candidateYear: Int?,
): Int {
    val wanted = parsed.normalizedTitle
    if (wanted.isEmpty()) return 0
    var titleScore = 0
    for (raw in candidateTitles) {
        val candidate = normalizeCloudTitle(raw)
        if (candidate.isEmpty()) continue
        val score = cloudTitleScore(wanted, candidate)
        if (score > titleScore) titleScore = score
    }
    if (titleScore == 0) return 0
    val wantedYear = parsed.year
    if (wantedYear == null || candidateYear == null) return titleScore
    val yearDiff = kotlin.math.abs(wantedYear - candidateYear)
    return when {
        yearDiff == 0 -> titleScore + 10
        yearDiff == 1 -> titleScore + 4
        // Exact title, very different year: a remake, not this file.
        // Series are exempt: the parsed year is often a season year,
        // not the premiere year TMDB reports.
        titleScore >= 100 && !parsed.isSeries ->
            if (yearDiff == 2) titleScore - 35 else MinCloudMatchScore - 1
        titleScore >= 100 -> titleScore - 25
        else -> titleScore - 40
    }
}

/**
 * Title-only similarity of two [normalizeCloudTitle] forms. Containment
 * must align to word boundaries: raw substring scoring matched "us"
 * against "house", "up" against "upstairs" and "her" against
 * "hereditary". Proper containment (a sequel/spin-off sharing the
 * wanted title as whole words, e.g. "dune" in "dune part two") scores
 * below [MinCloudMatchScore] on its own and only passes when the year
 * also matches exactly. Very short titles require an exact match.
 */
private fun cloudTitleScore(wanted: String, candidate: String): Int {
    if (candidate == wanted) return 100
    val shorter = if (wanted.length <= candidate.length) wanted else candidate
    if (shorter.replace(" ", "").length <= 3) return 0
    val wantedTokens = wanted.split(' ')
    val candidateTokens = candidate.split(' ')
    if (containsTokenRun(candidateTokens, wantedTokens) ||
        containsTokenRun(wantedTokens, candidateTokens)
    ) return 48
    return (tokenSimilarity(wanted, candidate) * 70).toInt()
}

/** True when [needle] occurs in [haystack] as a contiguous run of whole tokens. */
private fun containsTokenRun(haystack: List<String>, needle: List<String>): Boolean {
    if (needle.isEmpty() || needle.size >= haystack.size) return false
    return (0..haystack.size - needle.size).any { start ->
        haystack.subList(start, start + needle.size) == needle
    }
}

private fun tokenSimilarity(a: String, b: String): Double {
    val aTokens = a.split(' ').filter { it.isNotEmpty() }.toSet()
    val bTokens = b.split(' ').filter { it.isNotEmpty() }.toSet()
    if (aTokens.isEmpty() || bTokens.isEmpty()) return 0.0
    val intersection = aTokens.intersect(bTokens).size
    return 2.0 * intersection / (aTokens.size + bTokens.size)
}
