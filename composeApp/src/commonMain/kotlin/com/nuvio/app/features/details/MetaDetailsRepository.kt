package com.nuvio.app.features.details

import co.touchlab.kermit.Logger
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.addons.fetchAddonResponseText
import com.nuvio.app.core.poster.withCustomPosterUrls
import com.nuvio.app.features.addons.supportsResource
import com.nuvio.app.core.network.NetworkStatusRepository
import com.nuvio.app.features.downloads.OfflineMetadataRepository
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.filterReleasedItems
import com.nuvio.app.features.mdblist.MdbListMetadataService
import com.nuvio.app.features.mdblist.MdbListSettingsRepository
import com.nuvio.app.features.servers.ServerCatalog
import com.nuvio.app.features.servers.ServerItemRef
import com.nuvio.app.features.servers.ServerUserStateProjection
import com.nuvio.app.features.servers.message
import com.nuvio.app.features.servers.serverFailure
import com.nuvio.app.features.tmdb.TMDB_RECOMMENDATIONS_PAGE_SIZE
import com.nuvio.app.features.tmdb.TmdbMetadataService
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.trakt.TraktAuthRepository
import com.nuvio.app.features.trakt.TraktConnectionMode
import com.nuvio.app.features.trakt.TraktRelatedRepository
import com.nuvio.app.features.trakt.MoreLikeThisSourcePreference
import com.nuvio.app.features.tracking.TrackingSettingsRepository
import com.nuvio.app.features.trakt.shouldUseTraktMoreLikeThis
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

object MetaDetailsRepository {
    private data class CachedMetaEntry(
        val baseMeta: MetaDetails,
        val metaScreenMeta: MetaDetails? = null,
        val metaScreenSettingsFingerprint: String? = null,
    )

    private val log = Logger.withTag("MetaDetailsRepo")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _uiState = MutableStateFlow(MetaDetailsUiState())
    val uiState: StateFlow<MetaDetailsUiState> = _uiState.asStateFlow()
    @Volatile
    private var activeRequestKey: String? = null

    /**
     * Monotonic load generation (C3): every load that actually starts or
     * publishes synchronously claims a new generation, and async
     * completions may only write [_uiState] while their generation is
     * still current. Without this a slow load for title A finishing after
     * navigating to B overwrote B's loading/error/meta state (and
     * [clear] could be undone by an in-flight load resurrecting state).
     * No-op returns (already-in-flight dedupe) must NOT claim, or they
     * would orphan the load they deduped against. Cache writes from
     * stale loads are kept — they are keyed by title.
     */
    @Volatile
    private var loadGeneration = 0L

    private fun claimLoad(requestKey: String): Long {
        val generation = ++loadGeneration
        activeRequestKey = requestKey
        return generation
    }

    private fun isCurrentLoad(generation: Long, requestKey: String): Boolean =
        generation == loadGeneration && activeRequestKey == requestKey

    // Bounded weighted LRU (Enhanced parity): at most 30 titles / 1,500
    // cached episodes, lock-guarded for Main/Default/caller-scope access.
    // Entries hold two full MetaDetails copies, so an unbounded map fed by
    // bulk hydration would grow for the whole session on low-end hardware.
    private val cachedMetaByRequestKey = MetaCacheLru<CachedMetaEntry>(
        maxEntries = MAX_CACHED_META_ENTRIES,
        maxWeight = MAX_CACHED_META_VIDEOS,
        weigh = { entry -> 1 + maxOf(entry.baseMeta.videos.size, entry.metaScreenMeta?.videos?.size ?: 0) },
    )

    fun load(type: String, id: String) {
        log.d { "load() called — type=$type id=$id" }
        val requestKey = "$type:$id"
        ServerItemRef.parse(id)?.let { ref ->
            loadServerMeta(requestKey, ref)
            return
        }
        val currentState = _uiState.value
        val mdbListSettings = MdbListSettingsRepository.snapshot()
        val metaScreenSettingsFingerprint = buildMetaScreenSettingsFingerprint(mdbListSettings)

        cachedMetaByRequestKey[requestKey]?.let { cachedEntry ->
            cachedEntry.metaScreenMeta
                ?.takeIf { cachedEntry.metaScreenSettingsFingerprint == metaScreenSettingsFingerprint }
                ?.let { cachedMeta ->
                    claimLoad(requestKey)
                    _uiState.value = MetaDetailsUiState(meta = cachedMeta.withUnreleasedFilter())
                    return
                }

            val cachedBaseMeta = cachedEntry.baseMeta
            if (!shouldEnrichForMetaScreen(cachedBaseMeta, id, mdbListSettings)) {
                claimLoad(requestKey)
                _uiState.value = MetaDetailsUiState(meta = cachedBaseMeta.withUnreleasedFilter())
                return
            }

            if (currentState.isLoading && activeRequestKey == requestKey) {
                log.d { "Meta screen enrichment already in flight — type=$type id=$id" }
                return
            }

            val generation = claimLoad(requestKey)
            _uiState.value = MetaDetailsUiState(
                isLoading = true,
                meta = cachedBaseMeta,
            )

            scope.launch {
                val enrichedMeta = withContext(Dispatchers.Default) {
                    enrichForMetaScreen(
                        requestKey = requestKey,
                        meta = cachedBaseMeta,
                        fallbackItemId = id,
                        fallbackItemType = type,
                        settings = mdbListSettings,
                        settingsFingerprint = metaScreenSettingsFingerprint,
                    )
                }
                if (isCurrentLoad(generation, requestKey)) {
                    _uiState.value = MetaDetailsUiState(meta = enrichedMeta.withUnreleasedFilter())
                }
            }
            return
        }

        // Downloaded titles open from their saved metadata when offline, and show it while
        // refreshing otherwise, instead of failing with no addon/TMDB meta.
        val savedOfflineMeta = OfflineMetadataRepository.getSavedMetaDetails(id)
        if (savedOfflineMeta != null && NetworkStatusRepository.uiState.value.isOfflineLike) {
            publishSavedOfflineMeta(
                savedOfflineMeta, type, id, requestKey, claimLoad(requestKey), "Offline",
            )
            return
        }
        if (savedOfflineMeta != null &&
            (currentState.meta?.type != type || currentState.meta.id != id)
        ) {
            log.d { "Using saved download metadata while refreshing for type=$type id=$id" }
            _uiState.value = MetaDetailsUiState(
                isLoading = true,
                meta = savedOfflineMeta.withUnreleasedFilter(),
            )
        }

        if (currentState.meta?.type == type && currentState.meta.id == id && !currentState.isLoading) {
            log.d { "Skipping reload for cached meta — type=$type id=$id" }
            claimLoad(requestKey)
            return
        }

        if (currentState.isLoading && activeRequestKey == requestKey) {
            log.d { "Request already in flight — type=$type id=$id" }
            return
        }

        val generation = claimLoad(requestKey)
        if (savedOfflineMeta == null) {
            _uiState.value = MetaDetailsUiState(isLoading = true)
        }

        scope.launch {
            val metaLookupId = resolveMetaLookupId(itemId = id, itemType = type)
            val manifests = findReadyMetaManifests(type = type, id = metaLookupId)

            if (manifests.isEmpty()) {
                val tmdbMeta = tryFetchTmdbFallbackMeta(type = type, id = id)
                if (tmdbMeta != null) {
                    publishLoadedMeta(
                        requestKey = requestKey,
                        generation = generation,
                        meta = tmdbMeta,
                        fallbackItemId = id,
                        fallbackItemType = type,
                        mdbListSettings = mdbListSettings,
                        metaScreenSettingsFingerprint = metaScreenSettingsFingerprint,
                    )
                    return@launch
                }

                if (publishSavedOfflineMeta(
                        savedOfflineMeta, type, id, requestKey, generation, "No addon or TMDB meta",
                    )
                ) {
                    return@launch
                }

                log.w { "No addon provides meta for type=$type id=$id" }
                val errorMessage = getString(Res.string.details_no_addon_meta)
                if (isCurrentLoad(generation, requestKey)) {
                    _uiState.value = MetaDetailsUiState(errorMessage = errorMessage)
                    activeRequestKey = null
                }
                return@launch
            }

            val result = withContext(Dispatchers.Default) {
                resolveMetaFromManifests(type, manifests) { manifest ->
                    tryFetchMeta(manifest, type, metaLookupId, includeMdbList = false)
                }
            }
            if (result != null) {
                publishLoadedMeta(
                    requestKey = requestKey,
                    generation = generation,
                    meta = result,
                    fallbackItemId = metaLookupId,
                    fallbackItemType = type,
                    mdbListSettings = mdbListSettings,
                    metaScreenSettingsFingerprint = metaScreenSettingsFingerprint,
                )
                return@launch
            }

            val tmdbMeta = tryFetchTmdbFallbackMeta(type = type, id = id)
            if (tmdbMeta != null) {
                publishLoadedMeta(
                    requestKey = requestKey,
                    generation = generation,
                    meta = tmdbMeta,
                    fallbackItemId = id,
                    fallbackItemType = type,
                    mdbListSettings = mdbListSettings,
                    metaScreenSettingsFingerprint = metaScreenSettingsFingerprint,
                )
                return@launch
            }

            if (publishSavedOfflineMeta(
                    savedOfflineMeta,
                    type,
                    id,
                    requestKey,
                    generation,
                    "Failed to load meta from all providers",
                )
            ) {
                return@launch
            }

            val errorMessage = getString(Res.string.details_load_failed_all_addons)
            if (isCurrentLoad(generation, requestKey)) {
                _uiState.value = MetaDetailsUiState(errorMessage = errorMessage)
                activeRequestKey = null
            }
        }
    }

    /** Publishes saved offline details as the final metadata fallback. */
    private fun publishSavedOfflineMeta(
        savedMeta: MetaDetails?,
        type: String,
        id: String,
        requestKey: String,
        generation: Long,
        reason: String,
    ): Boolean {
        savedMeta ?: return false
        // Stale load: suppress the publish but report the fallback as
        // consumed so the caller doesn't fall through to an error state
        // for a title that is no longer on screen.
        if (!isCurrentLoad(generation, requestKey)) return true
        log.i { "$reason, using saved download metadata type=$type id=$id" }
        _uiState.value = MetaDetailsUiState(meta = savedMeta.withUnreleasedFilter())
        return true
    }

    fun peek(type: String, id: String): MetaDetails? {
        val requestKey = "$type:$id"
        val currentMeta = _uiState.value.meta?.takeIf { it.type == type && it.id == id }
        if (currentMeta != null) return currentMeta

        val metaScreenSettingsFingerprint = buildMetaScreenSettingsFingerprint(MdbListSettingsRepository.snapshot())
        val cachedEntry = cachedMetaByRequestKey[requestKey]
            ?: return OfflineMetadataRepository.getSavedMetaDetails(id)?.withUnreleasedFilter()
        val cachedMeta = cachedEntry.metaScreenMeta
            ?.takeIf { cachedEntry.metaScreenSettingsFingerprint == metaScreenSettingsFingerprint }
            ?: cachedEntry.baseMeta
        return cachedMeta.withUnreleasedFilter()
    }

    /** Drops every cached title; the on-screen state is untouched. */
    fun clearCachedMetadata() {
        cachedMetaByRequestKey.clear()
    }

    /**
     * Memory-relief trim (Enhanced parity): keep only the title currently
     * on screen so returning to it stays instant, and shed the rest before
     * playback / under memory pressure. Evicted titles simply refetch.
     */
    fun trimCachedMetadata() {
        cachedMetaByRequestKey.retainOnly(activeRequestKey)
    }

    fun clear() {
        // Bump the generation so in-flight loads cannot resurrect state
        // after sign-out / settings clear.
        loadGeneration++
        activeRequestKey = null
        cachedMetaByRequestKey.clear()
        _uiState.value = MetaDetailsUiState()
    }

    suspend fun fetch(type: String, id: String, cacheResult: Boolean = true): MetaDetails? {
        val requestKey = "$type:$id"
        cachedMetaByRequestKey[requestKey]?.let { return it.baseMeta }
        ServerItemRef.parse(id)?.let { ref ->
            return runCatching { ServerCatalog.details(ref).meta }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
                ?.also { if (cacheResult) cachedMetaByRequestKey[requestKey] = CachedMetaEntry(baseMeta = it) }
        }

        val metaLookupId = resolveMetaLookupId(itemId = id, itemType = type)
        val manifests = findReadyMetaManifests(type = type, id = metaLookupId)

        val meta = resolveMetaFromManifests(type, manifests) { manifest ->
            withTimeoutOrNull(FETCH_TIMEOUT_MS) {
                tryFetchMeta(manifest, type, metaLookupId, includeMdbList = false)
            }
        }

        return (meta ?: tryFetchTmdbFallbackMeta(type = type, id = id))?.also { result ->
            if (cacheResult) {
                cachedMetaByRequestKey[requestKey] = CachedMetaEntry(baseMeta = result)
            }
        }
    }

    private fun loadServerMeta(requestKey: String, ref: ServerItemRef) {
        if (_uiState.value.isLoading && activeRequestKey == requestKey) return
        val generation = claimLoad(requestKey)
        _uiState.value = MetaDetailsUiState(
            isLoading = true,
            meta = cachedMetaByRequestKey[requestKey]?.baseMeta,
        )
        scope.launch {
            val result = runCatching { ServerCatalog.details(ref) }
            if (!isCurrentLoad(generation, requestKey)) return@launch
            result.fold(
                onSuccess = { details ->
                    val meta = details.meta
                    ServerUserStateProjection.apply(details)
                    cachedMetaByRequestKey[requestKey] = CachedMetaEntry(baseMeta = meta)
                    _uiState.value = MetaDetailsUiState(meta = meta)
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    log.w { "Server details failed: ${error.serverFailure()}" }
                    val cached = cachedMetaByRequestKey[requestKey]?.baseMeta
                    val errorMessage = if (cached == null) {
                        getString(error.serverFailure().message())
                    } else {
                        null
                    }
                    // getString suspends: re-check before writing.
                    if (isCurrentLoad(generation, requestKey)) {
                        _uiState.value = MetaDetailsUiState(
                            meta = cached,
                            errorMessage = errorMessage,
                        )
                        if (cached == null) activeRequestKey = null
                    }
                },
            )
        }
    }

    private const val MAX_CACHED_META_ENTRIES = 30
    private const val MAX_CACHED_META_VIDEOS = 1_500
    private const val FETCH_TIMEOUT_MS = 5_000L
    private const val METADATA_PROVIDER_READY_TIMEOUT_MS = 10_000L
    private const val TMDB_ENRICH_TIMEOUT_MS = 5_000L
    private const val MDBLIST_ENRICH_TIMEOUT_MS = 5_000L

    private suspend fun tryFetchMeta(
        manifest: AddonManifest,
        type: String,
        id: String,
        includeMdbList: Boolean,
    ): MetaDetails? {
        val url = buildAddonResourceUrl(
            manifestUrl = manifest.transportUrl,
            resource = "meta",
            type = type,
            id = id,
        )

        return try {
            TmdbSettingsRepository.ensureLoaded()
            log.d { "Fetching meta from host=${url.urlHostForLog()} type=$type" }
            val payload = fetchAddonResponseText(url)
            // Payload content is never logged: embedded streams can carry signed/tokenised URLs.
            log.d { "Raw payload length=${payload.length}" }
            val result = MetaDetailsParser.parse(payload)
            if (includeMdbList) MdbListSettingsRepository.ensureLoaded()
            val mdbListSettings = if (includeMdbList) MdbListSettingsRepository.snapshot() else null
            // MDBList needs only the imdb id, which is usually known before
            // TMDB enrichment, so run both concurrently instead of stacking
            // two 5 s timeouts. When the imdb id might only appear via TMDB
            // enrichment, keep the sequential path below.
            val enriched = coroutineScope {
                val mdbListDeferred = mdbListSettings
                    ?.takeIf { MdbListMetadataService.shouldFetchForMeta(result, id, it) }
                    ?.let { settings ->
                        async {
                            withTimeoutOrNull(MDBLIST_ENRICH_TIMEOUT_MS) {
                                MdbListMetadataService.enrichMeta(
                                    meta = result,
                                    fallbackItemId = id,
                                    settings = settings,
                                ).externalRatings
                            }
                        }
                    }
                val tmdbEnriched = withTimeoutOrNull(TMDB_ENRICH_TIMEOUT_MS) {
                    TmdbMetadataService.enrichMeta(
                        meta = result,
                        fallbackItemId = id,
                        settings = TmdbSettingsRepository.snapshot(),
                    )
                } ?: result
                val titledMeta = tmdbEnriched.withOriginalTitleIfPreferred(fallbackItemId = id)
                when {
                    mdbListDeferred != null -> {
                        val ratings = mdbListDeferred.await()
                        if (ratings != null) {
                            titledMeta.copy(externalRatings = ratings)
                        } else {
                            titledMeta
                        }
                    }
                    mdbListSettings != null -> {
                        withTimeoutOrNull(MDBLIST_ENRICH_TIMEOUT_MS) {
                            MdbListMetadataService.enrichMeta(
                                meta = titledMeta,
                                fallbackItemId = id,
                                settings = mdbListSettings,
                            )
                        } ?: titledMeta
                    }
                    else -> titledMeta
                }
            }
            log.d { "Parsed meta: type=${enriched.type}, name=${enriched.name}, videos=${enriched.videos.size}" }
            if (enriched.videos.isNotEmpty()) {
                val first = enriched.videos.first()
                log.d { "First video: id=${first.id} title=${first.title} s=${first.season} e=${first.episode} embeddedStreams=${first.streams.size}" }
            }
            enriched
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            log.e { "Failed to fetch/parse meta from host=${url.urlHostForLog()} (${e::class.simpleName})" }
            null
        }
    }

    private suspend fun findReadyMetaManifests(type: String, id: String): List<AddonManifest> {
        AddonRepository.initialize()

        findMetaManifests(AddonRepository.uiState.value, type, id).takeIf { it.isNotEmpty() }?.let { return it }

        if (!AddonRepository.uiState.value.hasPendingEnabledAddonManifests()) {
            return emptyList()
        }

        val readyState = withTimeoutOrNull(METADATA_PROVIDER_READY_TIMEOUT_MS) {
            AddonRepository.uiState.first { state ->
                findMetaManifests(state, type, id).isNotEmpty() ||
                    !state.hasPendingEnabledAddonManifests()
            }
        } ?: AddonRepository.uiState.value

        return findMetaManifests(readyState, type, id)
    }

    private fun findMetaManifests(state: com.nuvio.app.features.addons.AddonsUiState, type: String, id: String): List<AddonManifest> =
        state.addons
            .enabledAddons()
            .mapNotNull { it.manifest }
            .filter { manifest -> manifest.supportsResource("meta", type, id) }

    private fun com.nuvio.app.features.addons.AddonsUiState.hasPendingEnabledAddonManifests(): Boolean =
        addons.enabledAddons().any { addon -> addon.manifest == null && addon.isRefreshing }

    private suspend fun resolveMetaLookupId(itemId: String, itemType: String): String {
        val tmdbId = itemId
            .takeIf { it.startsWith("tmdb:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.substringBefore(':')
            ?.toIntOrNull()
            ?: return itemId

        return withTimeoutOrNull(FETCH_TIMEOUT_MS) {
            TmdbService.tmdbToImdb(tmdbId = tmdbId, mediaType = itemType)
        }
            ?.takeIf { it.isNotBlank() }
            ?: itemId
    }

    private suspend fun tryFetchTmdbFallbackMeta(type: String, id: String): MetaDetails? =
        withTimeoutOrNull(TMDB_ENRICH_TIMEOUT_MS) {
            TmdbMetadataService.fetchStandaloneMeta(
                type = type,
                id = id,
                settings = TmdbSettingsRepository.snapshot(),
            )
        }?.withOriginalTitleIfPreferred(fallbackItemId = id)

    private suspend fun publishLoadedMeta(
        requestKey: String,
        generation: Long,
        meta: MetaDetails,
        fallbackItemId: String,
        fallbackItemType: String,
        mdbListSettings: com.nuvio.app.features.mdblist.MdbListSettings,
        metaScreenSettingsFingerprint: String,
    ) {
        val cachedEntry = CachedMetaEntry(baseMeta = meta)
        cachedMetaByRequestKey[requestKey] = cachedEntry
        OfflineMetadataRepository.onMetaLoaded(meta)

        if (!shouldEnrichForMetaScreen(meta, fallbackItemId, mdbListSettings)) {
            if (isCurrentLoad(generation, requestKey)) {
                _uiState.value = MetaDetailsUiState(meta = meta.withUnreleasedFilter())
            }
            return
        }

        if (isCurrentLoad(generation, requestKey)) {
            _uiState.value = MetaDetailsUiState(
                isLoading = true,
                meta = meta,
            )
        }
        val enrichedMeta = withContext(Dispatchers.Default) {
            enrichForMetaScreen(
                requestKey = requestKey,
                meta = meta,
                fallbackItemId = fallbackItemId,
                fallbackItemType = fallbackItemType,
                settings = mdbListSettings,
                settingsFingerprint = metaScreenSettingsFingerprint,
            )
        }
        // Atomic merge: a concurrent fetch may have refreshed baseMeta
        // while enrichment ran; don't clobber it with the stale entry.
        cachedMetaByRequestKey.update(requestKey) { current ->
            (current ?: cachedEntry).copy(
                metaScreenMeta = enrichedMeta,
                metaScreenSettingsFingerprint = metaScreenSettingsFingerprint,
            )
        }
        if (isCurrentLoad(generation, requestKey)) {
            _uiState.value = MetaDetailsUiState(meta = enrichedMeta.withUnreleasedFilter())
        }
    }

    private suspend fun enrichForMetaScreen(
        requestKey: String,
        meta: MetaDetails,
        fallbackItemId: String,
        fallbackItemType: String,
        settings: com.nuvio.app.features.mdblist.MdbListSettings,
        settingsFingerprint: String,
    ): MetaDetails {
        val mdbListEnrichedMeta = withTimeoutOrNull(MDBLIST_ENRICH_TIMEOUT_MS) {
            MdbListMetadataService.enrichMeta(
                meta = meta,
                fallbackItemId = fallbackItemId,
                settings = settings,
            )
        } ?: meta
        val enrichedMeta = applyMoreLikeThisSource(
            meta = mdbListEnrichedMeta,
            fallbackItemId = fallbackItemId,
            fallbackItemType = fallbackItemType,
        ).withOriginalTitleIfPreferred(fallbackItemId = fallbackItemId)

        cachedMetaByRequestKey.update(requestKey) { current ->
            current?.copy(
                metaScreenMeta = enrichedMeta,
                metaScreenSettingsFingerprint = settingsFingerprint,
            ) ?: CachedMetaEntry(
                baseMeta = meta,
                metaScreenMeta = enrichedMeta,
                metaScreenSettingsFingerprint = settingsFingerprint,
            )
        }

        return enrichedMeta
    }

    private suspend fun applyMoreLikeThisSource(
        meta: MetaDetails,
        fallbackItemId: String,
        fallbackItemType: String,
    ): MetaDetails {
        TrackingSettingsRepository.ensureLoaded()
        TraktAuthRepository.ensureLoaded()
        TmdbSettingsRepository.ensureLoaded()

        val trackingSettings = TrackingSettingsRepository.uiState.value
        val isTraktAuthenticated = TraktAuthRepository.uiState.value.mode == TraktConnectionMode.CONNECTED

        // Simkl source
        if (shouldUseSimklMoreLikeThis(trackingSettings.moreLikeThisSource) &&
            supportsMoreLikeThis(meta, fallbackItemType)
        ) {
            val items = runCatching {
                com.nuvio.app.features.simkl.SimklRelatedRepository.getRelated(
                    meta = meta,
                    fallbackItemId = fallbackItemId,
                    fallbackItemType = fallbackItemType,
                )
            }.onFailure { error ->
                log.w { "Failed to load Simkl related titles for ${meta.id}: ${InAppLogger.throwableSummary(error)}" }
            }.getOrDefault(emptyList())

            return meta.copy(
                moreLikeThis = items,
                moreLikeThisSource = MoreLikeThisSource.SIMKL.takeIf { items.isNotEmpty() },
                // SIMKL related titles are a single unpaged list, so there is no View All grid.
                moreLikeThisHasMore = false,
            )
        }

        // Trakt source
        val shouldUseTrakt = shouldUseTraktMoreLikeThis(
            isAuthenticated = isTraktAuthenticated,
            source = trackingSettings.moreLikeThisSource,
        ) && supportsMoreLikeThis(meta, fallbackItemType)

        if (shouldUseTrakt) {
            val page = runCatching {
                TraktRelatedRepository.getRelated(
                    itemId = meta.id,
                    itemType = meta.type,
                    fallbackItemId = fallbackItemId,
                    fallbackItemType = fallbackItemType,
                )
            }.onFailure { error ->
                log.w { "Failed to load Trakt related titles for ${meta.id}: ${InAppLogger.throwableSummary(error)}" }
            }.getOrDefault(MoreLikeThisPage())

            return meta.copy(
                moreLikeThis = page.items,
                moreLikeThisSource = MoreLikeThisSource.TRAKT.takeIf { page.items.isNotEmpty() },
                moreLikeThisHasMore = page.hasMore,
            )
        }

        val tmdbSettings = TmdbSettingsRepository.snapshot()
        if (!tmdbSettings.enabled || !tmdbSettings.useMoreLikeThis) {
            return meta.copy(
                moreLikeThis = emptyList(),
                moreLikeThisSource = null,
                moreLikeThisHasMore = false,
            )
        }

        return meta.copy(
            moreLikeThisSource = MoreLikeThisSource.TMDB.takeIf { meta.moreLikeThis.isNotEmpty() },
            moreLikeThisHasMore = meta.moreLikeThis.size >= TMDB_RECOMMENDATIONS_PAGE_SIZE,
        )
    }

    /**
     * Original-language title (Enhanced `TmdbTitleLanguage.ORIGINAL` parity for
     * the details screen). Desktop split that toggle into the artwork-only
     * [com.nuvio.app.features.tmdb.TmdbSettings.preferOriginalArtwork]; until a
     * dedicated title-language setting exists outside this package, the same
     * preference also switches the details title to TMDB's original title.
     * On a cold enrichment cache (e.g. meta came from the metadata LRU or
     * an offline copy without TMDB enrichment) this triggers enrichment
     * instead of silently keeping the localized title while the artwork
     * switches to original-language. Falls back to the localized/addon
     * name when unavailable.
     */
    private suspend fun MetaDetails.withOriginalTitleIfPreferred(
        fallbackItemId: String,
    ): MetaDetails {
        TmdbSettingsRepository.ensureLoaded()
        val settings = TmdbSettingsRepository.snapshot()
        if (!settings.enabled || !settings.preferOriginalArtwork) return this
        val tmdbId = withTimeoutOrNull(TMDB_ENRICH_TIMEOUT_MS) {
            TmdbService.ensureTmdbId(id, type, fallbackImdbId = imdbId)
                ?: TmdbService.ensureTmdbId(fallbackItemId, type, fallbackImdbId = imdbId)
        } ?: return this
        var base = this
        var originalTitle = TmdbMetadataService.cachedOriginalTitle(tmdbId, type)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        if (originalTitle == null) {
            // Cold cache: fetch enrichment (also applies original-language
            // artwork) and re-read. Warm-cache paths above stay free, so
            // the tryFetchMeta route does not enrich twice.
            base = withTimeoutOrNull(TMDB_ENRICH_TIMEOUT_MS) {
                TmdbMetadataService.enrichMeta(
                    meta = this@withOriginalTitleIfPreferred,
                    fallbackItemId = fallbackItemId,
                    settings = settings,
                )
            } ?: this
            originalTitle = TmdbMetadataService.cachedOriginalTitle(tmdbId, type)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
        }
        val title = originalTitle ?: return base
        return if (title == base.name) base else base.copy(name = title)
    }

    private fun shouldFetchMdbListOnMetaScreen(
        meta: MetaDetails,
        fallbackItemId: String,
        settings: com.nuvio.app.features.mdblist.MdbListSettings,
    ): Boolean = MdbListMetadataService.shouldFetchForMeta(
        meta = meta,
        fallbackItemId = fallbackItemId,
        settings = settings,
    )

    private fun shouldEnrichForMetaScreen(
        meta: MetaDetails,
        fallbackItemId: String,
        settings: com.nuvio.app.features.mdblist.MdbListSettings,
    ): Boolean {
        if (shouldFetchMdbListOnMetaScreen(meta, fallbackItemId, settings)) return true
        TmdbSettingsRepository.ensureLoaded()
        val tmdbSettings = TmdbSettingsRepository.snapshot()
        if (tmdbSettings.enabled && tmdbSettings.preferOriginalArtwork) return true
        return shouldApplyMoreLikeThisSource(meta)
    }

    private fun shouldApplyMoreLikeThisSource(meta: MetaDetails): Boolean {
        TrackingSettingsRepository.ensureLoaded()
        TraktAuthRepository.ensureLoaded()
        TmdbSettingsRepository.ensureLoaded()

        val trackingSettings = TrackingSettingsRepository.uiState.value
        val isTraktAuthenticated = TraktAuthRepository.uiState.value.mode == TraktConnectionMode.CONNECTED
        val tmdbSettings = TmdbSettingsRepository.snapshot()
        return shouldUseTraktMoreLikeThis(
            isAuthenticated = isTraktAuthenticated,
            source = trackingSettings.moreLikeThisSource,
        ) || !tmdbSettings.enabled || !tmdbSettings.useMoreLikeThis || meta.moreLikeThisSource == null && meta.moreLikeThis.isNotEmpty()
    }

    private fun buildMetaScreenSettingsFingerprint(
        settings: com.nuvio.app.features.mdblist.MdbListSettings,
    ): String {
        TrackingSettingsRepository.ensureLoaded()
        TraktAuthRepository.ensureLoaded()
        TmdbSettingsRepository.ensureLoaded()
        val providers = settings.enabledProvidersInPriorityOrder().joinToString(",")
        val trackingSettings = TrackingSettingsRepository.uiState.value
        val traktAuthMode = TraktAuthRepository.uiState.value.mode
        val tmdbSettings = TmdbSettingsRepository.snapshot()
        return buildString {
            append("${settings.enabled}:${settings.apiKey.trim()}:$providers")
            append("|mdblist_account=${settings.accountScope.takeUnless { settings.hasApiKey }}")
            append("|more_like=${trackingSettings.moreLikeThisSource}:$traktAuthMode")
            append("|tmdb=${tmdbSettings.enabled}:${tmdbSettings.useMoreLikeThis}:${tmdbSettings.language}:${tmdbSettings.preferOriginalArtwork}")
        }
    }

    private fun supportsMoreLikeThis(meta: MetaDetails, fallbackItemType: String): Boolean =
        normalizeMoreLikeThisType(meta.type) != null || normalizeMoreLikeThisType(fallbackItemType) != null

    private fun shouldUseSimklMoreLikeThis(source: MoreLikeThisSourcePreference): Boolean {
        if (source != MoreLikeThisSourcePreference.SIMKL) return false
        com.nuvio.app.features.simkl.SimklAuthRepository.ensureLoaded()
        return com.nuvio.app.features.simkl.SimklAuthRepository.isAuthenticated.value
    }

    internal suspend fun <T> resolveMetaFromManifests(
        requestedType: String,
        manifests: List<T>,
        fetchMeta: suspend (T) -> MetaDetails?,
    ): MetaDetails? {
        val isSeries = normalizeMoreLikeThisType(requestedType) == "series"
        var preferred: MetaDetails? = null
        for (manifest in manifests) {
            val meta = fetchMeta(manifest) ?: continue
            if (!isSeries) return meta
            val series = if (meta.type == "series") meta else meta.copy(type = "series")
            if (series.groupedEpisodesForDisplay().isEmpty()) {
                if (preferred == null) preferred = meta
                continue
            }
            val first = preferred ?: return series
            return first.copy(
                type = "series",
                name = first.name.ifBlank { series.name },
                poster = first.poster?.takeIf { it.isNotBlank() } ?: series.poster,
                background = first.background?.takeIf { it.isNotBlank() } ?: series.background,
                logo = first.logo?.takeIf { it.isNotBlank() } ?: series.logo,
                description = first.description?.takeIf { it.isNotBlank() } ?: series.description,
                imdbId = first.imdbId?.takeIf { it.isNotBlank() } ?: series.imdbId,
                defaultVideoId = first.defaultVideoId?.takeIf { it.isNotBlank() } ?: series.defaultVideoId,
                videos = series.videos,
                seasonPosters = series.seasonPosters + first.seasonPosters,
                hasScheduledVideos = first.hasScheduledVideos || series.hasScheduledVideos,
            )
        }
        return preferred
    }

    private fun normalizeMoreLikeThisType(value: String?): String? =
        when (value?.trim()?.lowercase()) {
            "movie", "film" -> "movie"
            "series", "show", "tv", "tvshow" -> "series"
            else -> null
        }

    private fun MetaDetails.withUnreleasedFilter(): MetaDetails {
        val posterPattern = com.nuvio.app.core.poster.CustomPosterUrlRepository.let {
            it.ensureLoaded()
            it.patternForScreen(com.nuvio.app.core.poster.CustomPosterScreen.DETAILS)
        }
        val base = withCustomPosterUrls(posterPattern)
        if (!HomeCatalogSettingsRepository.snapshot().hideUnreleasedContent) return base
        val todayIsoDate = CurrentDateProvider.todayIsoDate()
        val releasedMoreLikeThis = base.moreLikeThis.filterReleasedItems(todayIsoDate)
        return base.copy(
            moreLikeThis = releasedMoreLikeThis,
            moreLikeThisSource = base.moreLikeThisSource.takeIf { releasedMoreLikeThis.isNotEmpty() },
            moreLikeThisHasMore = base.moreLikeThisHasMore && releasedMoreLikeThis.isNotEmpty(),
            collectionItems = base.collectionItems.filterReleasedItems(todayIsoDate),
        )
    }

   
    fun findEmbeddedStreams(videoId: String): List<com.nuvio.app.features.streams.StreamItem> =
        _uiState.value.meta?.findEmbeddedStreams(videoId).orEmpty()
}

/** Streams the addon embedded in this title's metadata for [videoId], if any. */
internal fun MetaDetails.findEmbeddedStreams(videoId: String): List<com.nuvio.app.features.streams.StreamItem> {
    val videosWithStreams = videos.filter { it.streams.isNotEmpty() }
    if (videosWithStreams.isEmpty()) return emptyList()

    val directMatch = videosWithStreams.firstOrNull { it.id == videoId }
    if (directMatch != null) return directMatch.streams

    val parts = videoId.split(":")
    if (parts.size >= 3) {
        val season = parts[parts.size - 2].toIntOrNull()
        val episode = parts[parts.size - 1].toIntOrNull()
        if (season != null && episode != null) {
            val episodeMatch = videosWithStreams.firstOrNull { it.season == season && it.episode == episode }
            if (episodeMatch != null) return episodeMatch.streams
        }
    }

    val prefixMatch = videosWithStreams.firstOrNull { it.id.startsWith("$videoId:") }
    if (prefixMatch != null) return prefixMatch.streams

    if (videoId == id && videosWithStreams.size == 1) {
        return videosWithStreams.first().streams
    }

    if (videoId == id && videosWithStreams.isNotEmpty()) {
        return videosWithStreams.flatMap { it.streams }
    }

    return emptyList()
}

/**
 * Host only, for logs: addon manifest/resource URLs routinely embed the
 * user's addon configuration (including debrid API keys) in the path, so
 * neither the path nor the query may be logged.
 */
private fun String.urlHostForLog(): String =
    substringAfter("://", this).substringBefore('/').substringBefore('?')
        .substringBefore('#').substringAfterLast('@').ifBlank { "<unknown>" }
