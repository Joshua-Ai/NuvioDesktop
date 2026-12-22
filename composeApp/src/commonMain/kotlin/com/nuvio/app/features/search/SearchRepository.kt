package com.nuvio.app.features.search

import co.touchlab.kermit.Logger
import com.nuvio.app.core.i18n.localizedMediaTypeLabel
import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonExtraProperty
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.addons.firstEnabledManifestError
import com.nuvio.app.features.addons.hasPendingEnabledManifests
import com.nuvio.app.features.servers.ServerCatalog
import com.nuvio.app.features.servers.ServerMediaKind
import com.nuvio.app.features.servers.serverMessage
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.catalog.CatalogPage
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.catalog.buildCatalogUrl
import com.nuvio.app.features.catalog.fetchCatalogPage
import com.nuvio.app.features.catalog.mergeCatalogItems
import com.nuvio.app.features.catalog.nextCatalogPaginationState
import com.nuvio.app.features.catalog.supportsPagination
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.filterReleasedItems
import com.nuvio.app.core.concurrent.PlaybackConcurrencyLimiter
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.core.poster.CustomPosterScreen
import com.nuvio.app.core.poster.CustomPosterUrlRepository
import com.nuvio.app.core.poster.withCustomPosterUrls
import com.nuvio.app.core.time.EpisodeReleaseDatePlatform
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

internal fun <T> canReuseRequestState(
    forceRefresh: Boolean,
    requestKey: T,
    cachedRequestKey: T?,
    previousFailed: Boolean = false,
): Boolean = !forceRefresh && !previousFailed && requestKey == cachedRequestKey

/** Shortest query that may fan out to every search catalog. */
internal const val SEARCH_MIN_QUERY_LENGTH = 2

/** Longest query sent to catalogs / kept in history and request keys. */
internal const val SEARCH_MAX_QUERY_LENGTH = 128

internal fun normalizeSearchQuery(query: String): String =
    query.trim().take(SEARCH_MAX_QUERY_LENGTH)

/**
 * Concurrent catalog loaders for one search. Performance mode (Surface Go 2
 * class) halves the fan-out; while playback is open a single loader may run
 * so a search started before the player cannot compete with it. Queued
 * loaders are cancelled with their search instead of running as zombies.
 */
internal fun searchConcurrencyCap(performanceMode: Boolean, playbackActive: Boolean): Int = when {
    playbackActive -> 1
    performanceMode -> 2
    else -> 4
}

internal fun searchSectionItemCap(performanceMode: Boolean): Int = if (performanceMode) 30 else 60

internal fun discoverRetainedItemCap(performanceMode: Boolean): Int = if (performanceMode) 300 else 1_000

/**
 * Total sources one search may fan out to (addon catalogs + server
 * searches). Concurrency was already capped, but the queued-loader count
 * itself was unbounded: dozens of installed catalogs meant dozens of
 * polling waiters and retained sections per keystroke-pause.
 */
internal fun searchSourceCap(performanceMode: Boolean): Int = if (performanceMode) 16 else 32

/** Discover catalog options retained for the filter dropdowns. */
internal fun discoverSourceCap(performanceMode: Boolean): Int = if (performanceMode) 128 else 256

/** Genre options retained per discover catalog (dropdown + request key). */
internal const val DISCOVER_GENRE_OPTION_CAP = 100

/**
 * Empty catalogs are a successful "no hits", not a failure: only a search
 * where every source errored is [SearchEmptyStateReason.RequestFailed].
 */
internal fun resolveSearchEmptyReason(
    sectionCount: Int,
    emptySourceCount: Int,
    failedSourceCount: Int,
    hasPendingAddonManifests: Boolean,
): SearchEmptyStateReason? = when {
    sectionCount > 0 -> null
    hasPendingAddonManifests -> null
    failedSourceCount > 0 && emptySourceCount == 0 -> SearchEmptyStateReason.RequestFailed
    else -> SearchEmptyStateReason.NoResults
}

internal fun resolveDiscoverCatalog(
    sources: List<DiscoverCatalogOption>,
    preferredCatalogKey: String?,
    currentCatalogKey: String?,
): DiscoverCatalogOption? =
    sources.firstOrNull { it.key == preferredCatalogKey }
        // Keys gained a manifest-URL hash segment so two addons sharing a
        // manifest id no longer conflate; a stored pre-hash key
        // ("id:type:catalog") still resolves to its first match.
        ?: sources.firstOrNull { it.legacyKey() == preferredCatalogKey }
        ?: sources.firstOrNull { it.key == currentCatalogKey }
        ?: sources.firstOrNull()

/** The pre-hash form of a discover key: drops the second ':' segment. */
private fun DiscoverCatalogOption.legacyKey(): String {
    val first = key.indexOf(':')
    if (first < 0) return key
    val second = key.indexOf(':', first + 1)
    if (second < 0) return key
    return key.substring(0, first) + key.substring(second)
}

private data class DiscoverRequestKey(
    val sources: List<DiscoverCatalogOption>,
    val hideUnreleasedContent: Boolean,
    val hasPendingAddonManifests: Boolean,
    val customPosterPattern: String,
    val performanceMode: Boolean,
)

private const val SEARCH_REUSE_TTL_MS = 5 * 60_000L

object SearchRepository {
    private val log = Logger.withTag("SearchRepository")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()
    private val _discoverUiState = MutableStateFlow(DiscoverUiState())
    val discoverUiState: StateFlow<DiscoverUiState> = _discoverUiState.asStateFlow()

    private var activeJob: Job? = null
    private var activeDiscoverJob: Job? = null
    private var lastRequestKey: String? = null
    private var lastSearchFailed: Boolean = false
    private var lastSearchCompletedAtMs: Long = 0L
    private var discoverSources: List<DiscoverCatalogOption> = emptyList()
    private var lastDiscoverRequestKey: DiscoverRequestKey? = null
    private var lastDiscoverFailed: Boolean = false

    // Monotonic guards: a superseded/cancelled request whose non-suspending
    // completion block runs late must never overwrite newer state.
    private val searchGeneration = atomic(0L)
    private val discoverGeneration = atomic(0L)

    // Shared across search + discover so overlapping generations and the
    // discover page cannot stack fan-outs; the cap is re-read while queued,
    // so it tightens the moment playback starts.
    private val catalogLimiter = PlaybackConcurrencyLimiter {
        searchConcurrencyCap(
            performanceMode = PerformanceSettingsRepository.isEnabled,
            playbackActive = PlaybackWorkGate.isPlaybackActive,
        )
    }

    private fun customPosterPattern(): String {
        CustomPosterUrlRepository.ensureLoaded()
        return CustomPosterUrlRepository.patternForScreen(CustomPosterScreen.SEARCH)
    }

    fun search(
        query: String,
        addons: List<ManagedAddon>,
        forceRefresh: Boolean = false,
    ) {
        val normalizedQuery = normalizeSearchQuery(query)
        if (normalizedQuery.length < SEARCH_MIN_QUERY_LENGTH) {
            // A 1-character query must not fan out to every catalog.
            clear()
            return
        }

        val enabledAddons = addons.enabledAddons()
        val hasPendingAddonManifests = enabledAddons.hasPendingEnabledManifests()
        val addonManifestErrorMessage = enabledAddons.firstEnabledManifestError()
        val activeAddons = enabledAddons.filter { it.manifest != null }
        val serverSearches = ServerCatalog.searchTargets()
        if (activeAddons.isEmpty() && serverSearches.isEmpty()) {
            searchGeneration.incrementAndGet()
            activeJob?.cancel()
            lastRequestKey = null
            lastSearchFailed = false
            _uiState.value = SearchUiState(
                isLoading = hasPendingAddonManifests,
                emptyStateReason = when {
                    hasPendingAddonManifests -> null
                    addonManifestErrorMessage != null -> SearchEmptyStateReason.RequestFailed
                    else -> SearchEmptyStateReason.NoActiveAddons
                },
                errorMessage = addonManifestErrorMessage,
            )
            return
        }

        val requests = buildSearchRequests(
            addons = activeAddons,
            query = normalizedQuery,
        )
        if (requests.isEmpty() && serverSearches.isEmpty()) {
            searchGeneration.incrementAndGet()
            activeJob?.cancel()
            lastRequestKey = null
            lastSearchFailed = false
            _uiState.value = SearchUiState(
                isLoading = hasPendingAddonManifests,
                emptyStateReason = if (hasPendingAddonManifests) null else SearchEmptyStateReason.NoSearchCatalogs,
            )
            return
        }

        // Bound total fan-out, not just concurrency. Server searches keep
        // their budget first (the user's own libraries); section order in
        // the UI is unchanged.
        val sourceCap = searchSourceCap(PerformanceSettingsRepository.isEnabled)
        val cappedServerSearches = serverSearches.take(sourceCap)
        val cappedRequests = requests.take((sourceCap - cappedServerSearches.size).coerceAtLeast(0))

        val requestKey = buildString {
            append(normalizedQuery.lowercase())
            append('|')
            append(HomeCatalogSettingsRepository.snapshot().hideUnreleasedContent)
            append('|')
            append(hasPendingAddonManifests)
            append('|')
            append(PerformanceSettingsRepository.isEnabled)
            append('|')
            append(customPosterPattern())
            append('|')
            append(
                cappedRequests.joinToString(separator = "|") { request ->
                    val transportUrl = request.addon.manifest?.transportUrl ?: request.addon.manifestUrl
                    "$transportUrl:${request.type}:${request.catalogId}:${request.catalogName}"
                },
            )
            cappedServerSearches.forEach { ref ->
                append("|server:${ref.connection.id}:${ref.kind.contentType}:")
                append(ref.connection.selectedLibraries(ref.kind).joinToString(",") { it.id })
            }
        }
        val itemCap = searchSectionItemCap(PerformanceSettingsRepository.isEnabled)
        val loaders: List<suspend () -> HomeCatalogSection?> =
            cappedRequests.map { request -> suspend { request.toSection(forceRefresh = forceRefresh, itemCap = itemCap) } } +
                cappedServerSearches.map { ref ->
                    suspend {
                        val section = ServerCatalog.searchSection(ref, normalizedQuery)
                        // Empty is a successful no-hit, not a failure.
                        section.takeIf { it.items.isNotEmpty() }
                            ?.copy(items = section.items.take(itemCap))
                    }
                }
        val reuseAgeMs = EpisodeReleaseDatePlatform.nowEpochMs() - lastSearchCompletedAtMs
        val previousStillFresh = activeJob?.isActive == true || reuseAgeMs in 0 until SEARCH_REUSE_TTL_MS
        if (previousStillFresh &&
            canReuseRequestState(forceRefresh, requestKey, lastRequestKey, previousFailed = lastSearchFailed)
        ) {
            return
        }
        lastRequestKey = requestKey
        lastSearchFailed = false

        val generation = searchGeneration.incrementAndGet()
        activeJob?.cancel()
        _uiState.value = SearchUiState(isLoading = true)

        activeJob = scope.launch {
            val resultChannel = Channel<IndexedSearchResult>(Channel.UNLIMITED)
            val jobs = loaders.mapIndexed { index, load ->
                launch {
                    runCatching { catalogLimiter.withPermit { load() } }
                        .fold(
                            onSuccess = { section ->
                                // A loader that finished after cancellation
                                // (non-cancellable parse) must not publish.
                                if (generation == searchGeneration.value) {
                                    resultChannel.trySend(
                                        IndexedSearchResult(index = index, section = section),
                                    )
                                }
                            },
                            onFailure = { error ->
                                if (error is CancellationException) throw error
                                if (generation == searchGeneration.value) {
                                    resultChannel.trySend(
                                        IndexedSearchResult(index = index, error = error),
                                    )
                                }
                            },
                        )
                }
            }
            val closeChannelJob = launch {
                jobs.joinAll()
                resultChannel.close()
            }
            val results = arrayOfNulls<IndexedSearchResult>(loaders.size)

            try {
                for (result in resultChannel) {
                    if (generation != searchGeneration.value) return@launch
                    results[result.index] = result
                    val sections = results.orderedSections()
                    if (sections.isNotEmpty()) {
                        _uiState.value = SearchUiState(
                            isLoading = true,
                            sections = sections,
                            failedSourceCount = results.count { it?.error != null },
                        )
                    }
                }
            } finally {
                closeChannelJob.cancel()
                resultChannel.close()
            }

            // Superseded while the last results were landing: write nothing.
            currentCoroutineContext().ensureActive()
            if (generation != searchGeneration.value) return@launch

            val completedResults = results.filterNotNull()
            val sections = results.orderedSections()
            val failedCount = completedResults.count { it.error != null }
            val emptyCount = completedResults.count { it.error == null && it.section == null }
            val firstFailure = completedResults.firstNotNullOfOrNull { result ->
                result.error?.let { it.serverMessage() ?: it.message }
            }
            val emptyReason = resolveSearchEmptyReason(
                sectionCount = sections.size,
                emptySourceCount = emptyCount,
                failedSourceCount = failedCount,
                hasPendingAddonManifests = hasPendingAddonManifests,
            )
            // Any failure blocks same-key reuse, so re-entering the tab or
            // re-typing the query retries instead of replaying the failure.
            lastSearchFailed = failedCount > 0
            lastSearchCompletedAtMs = EpisodeReleaseDatePlatform.nowEpochMs()

            _uiState.value = SearchUiState(
                isLoading = sections.isEmpty() && hasPendingAddonManifests,
                sections = sections,
                emptyStateReason = emptyReason,
                errorMessage = if (emptyReason == SearchEmptyStateReason.RequestFailed) firstFailure else null,
                failedSourceCount = failedCount,
            )
        }
    }

    fun clear() {
        searchGeneration.incrementAndGet()
        activeJob?.cancel()
        lastRequestKey = null
        lastSearchFailed = false
        _uiState.value = SearchUiState()
    }

    /**
     * The search screen went away (tab switch, details, playback): cancel
     * in-flight search/discover work so queued and running loaders do not
     * leak into playback. Completed state is kept for a cheap return; an
     * interrupted request forgets its reuse key so returning retries it.
     */
    fun cancelInFlight() {
        if (activeJob?.isActive == true) {
            searchGeneration.incrementAndGet()
            activeJob?.cancel()
            activeJob = null
            lastRequestKey = null
            lastSearchFailed = false
            _uiState.value = _uiState.value.copy(isLoading = false)
        }
        if (activeDiscoverJob?.isActive == true) {
            discoverGeneration.incrementAndGet()
            activeDiscoverJob?.cancel()
            activeDiscoverJob = null
            // With items already loaded, keep the reuse key so returning
            // resumes pagination instead of resetting to page 1; an
            // interrupted first page must retry from scratch.
            if (_discoverUiState.value.items.isEmpty()) {
                lastDiscoverRequestKey = null
            }
            lastDiscoverFailed = false
            _discoverUiState.value = _discoverUiState.value.copy(isLoading = false)
        }
    }

    fun reset() {
        searchGeneration.incrementAndGet()
        discoverGeneration.incrementAndGet()
        activeJob?.cancel()
        activeDiscoverJob?.cancel()
        lastRequestKey = null
        lastSearchFailed = false
        discoverSources = emptyList()
        lastDiscoverRequestKey = null
        lastDiscoverFailed = false
        _uiState.value = SearchUiState()
        _discoverUiState.value = DiscoverUiState()
    }

    fun refreshDiscover(
        addons: List<ManagedAddon>,
        forceRefresh: Boolean = false,
    ) {
        val enabledAddons = addons.enabledAddons()
        val hasPendingAddonManifests = enabledAddons.hasPendingEnabledManifests()
        val addonManifestErrorMessage = enabledAddons.firstEnabledManifestError()
        val activeAddons = enabledAddons.filter { it.manifest != null }
        val serverLibraries = ServerCatalog.titleLibraries()
        if (activeAddons.isEmpty() && serverLibraries.isEmpty()) {
            discoverGeneration.incrementAndGet()
            activeDiscoverJob?.cancel()
            discoverSources = emptyList()
            lastDiscoverRequestKey = null
            log.d { "Discover refresh aborted: no active addons" }
            _discoverUiState.value = DiscoverUiState(
                isLoading = hasPendingAddonManifests,
                emptyStateReason = when {
                    hasPendingAddonManifests -> null
                    addonManifestErrorMessage != null -> DiscoverEmptyStateReason.RequestFailed
                    else -> DiscoverEmptyStateReason.NoActiveAddons
                },
                errorMessage = addonManifestErrorMessage,
            )
            return
        }

        val sources = (buildDiscoverSources(activeAddons) + serverLibraries.filter { it.library.kind != ServerMediaKind.MIXED }.map { ref ->
            DiscoverCatalogOption(
                key = ref.target.let { "server:${it.connectionId}:${it.libraryId}" },
                addonName = ServerRepository.sourceLabel(ref.connection),
                manifestUrl = "",
                type = ref.library.kind.contentType,
                catalogId = ref.library.id,
                catalogName = ref.title,
                supportsPagination = true,
                server = ref.target,
            )
        }).distinctBy { it.key }
            .take(discoverSourceCap(PerformanceSettingsRepository.isEnabled))
        val current = _discoverUiState.value
        val hideUnreleasedContent = HomeCatalogSettingsRepository.snapshot().hideUnreleasedContent
        val requestKey = DiscoverRequestKey(
            sources = sources,
            hideUnreleasedContent = hideUnreleasedContent,
            hasPendingAddonManifests = hasPendingAddonManifests,
            customPosterPattern = customPosterPattern(),
            performanceMode = PerformanceSettingsRepository.isEnabled,
        )
        if (canReuseRequestState(
                forceRefresh,
                requestKey,
                lastDiscoverRequestKey,
                previousFailed = lastDiscoverFailed,
            )
        ) {
            log.d {
                "Reusing discover state type=${current.selectedType} catalog=${current.selectedCatalogKey} " +
                    "genre=${current.selectedGenre ?: "<all>"} items=${current.items.size} nextSkip=${current.nextSkip}"
            }
            return
        }

        discoverSources = sources
        lastDiscoverRequestKey = requestKey
        lastDiscoverFailed = false
        if (sources.isEmpty()) {
            discoverGeneration.incrementAndGet()
            activeDiscoverJob?.cancel()
            log.d { "Discover refresh found no compatible discover catalogs" }
            _discoverUiState.value = DiscoverUiState(
                isLoading = hasPendingAddonManifests,
                emptyStateReason = if (hasPendingAddonManifests) null else DiscoverEmptyStateReason.NoDiscoverCatalogs,
            )
            return
        }

        val preferredCatalogKey = DiscoverSelectionStorage.loadCatalogKey()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val selectedCatalog = requireNotNull(
            resolveDiscoverCatalog(
                // Stable sort: preferred/current still win, the fallback is
                // the first movie (then series, anime) catalog instead of
                // whatever addon happened to enumerate first.
                sources = sources.sortedBy { it.type.typeSortKey() },
                preferredCatalogKey = preferredCatalogKey,
                currentCatalogKey = current.selectedCatalogKey,
            ),
        )
        val typeOptions = sources.map { it.type }.distinct().sortedBy { it.typeSortKey() }
        val selectedType = selectedCatalog.type
        val catalogOptions = sources.filter { it.type == selectedType }
        val selectedGenre = selectedCatalog.resolveGenreSelection(current.selectedGenre)

        _discoverUiState.value = DiscoverUiState(
            typeOptions = typeOptions,
            selectedType = selectedType,
            catalogOptions = catalogOptions,
            selectedCatalogKey = selectedCatalog.key,
            selectedGenre = selectedGenre,
            items = emptyList(),
            isLoading = false,
            nextSkip = null,
            emptyStateReason = null,
            errorMessage = null,
        )

        log.d {
            "Discover refresh prepared type=$selectedType catalog=${selectedCatalog.key} " +
                "genre=${selectedGenre ?: "<all>"} sources=${sources.size}"
        }

        loadDiscoverFeed(
            reset = true,
            forceRefresh = forceRefresh,
        )
    }

    fun selectDiscoverType(type: String) {
        val current = _discoverUiState.value
        if (current.selectedType == type) return

        val catalogOptions = discoverSources.filter { it.type == type }
        val selectedCatalog = catalogOptions.firstOrNull() ?: run {
            _discoverUiState.value = current.copy(
                selectedType = type,
                catalogOptions = emptyList(),
                selectedCatalogKey = null,
                selectedGenre = null,
                items = emptyList(),
                isLoading = false,
                nextSkip = null,
                emptyStateReason = DiscoverEmptyStateReason.NoDiscoverCatalogs,
                errorMessage = null,
            )
            return
        }

        _discoverUiState.value = current.copy(
            selectedType = type,
            catalogOptions = catalogOptions,
            selectedCatalogKey = selectedCatalog.key,
            selectedGenre = selectedCatalog.resolveGenreSelection(null),
            items = emptyList(),
            isLoading = false,
            nextSkip = null,
            emptyStateReason = null,
            errorMessage = null,
        )
        DiscoverSelectionStorage.saveCatalogKey(selectedCatalog.key)
        loadDiscoverFeed(
            reset = true,
            forceRefresh = false,
        )
    }

    fun selectDiscoverCatalog(catalogKey: String) {
        val current = _discoverUiState.value
        if (current.selectedCatalogKey == catalogKey) return

        val selectedCatalog = current.catalogOptions.firstOrNull { it.key == catalogKey } ?: return
        _discoverUiState.value = current.copy(
            selectedCatalogKey = selectedCatalog.key,
            selectedGenre = selectedCatalog.resolveGenreSelection(null),
            items = emptyList(),
            isLoading = false,
            nextSkip = null,
            emptyStateReason = null,
            errorMessage = null,
        )
        DiscoverSelectionStorage.saveCatalogKey(selectedCatalog.key)
        loadDiscoverFeed(
            reset = true,
            forceRefresh = false,
        )
    }

    fun selectDiscoverGenre(genre: String?) {
        val current = _discoverUiState.value
        val selectedCatalog = current.selectedCatalog ?: return
        val normalizedGenre = selectedCatalog.resolveGenreSelection(genre)
        if (current.selectedGenre == normalizedGenre) return

        _discoverUiState.value = current.copy(
            selectedGenre = normalizedGenre,
            items = emptyList(),
            isLoading = false,
            nextSkip = null,
            emptyStateReason = null,
            errorMessage = null,
        )
        loadDiscoverFeed(
            reset = true,
            forceRefresh = false,
        )
    }

    fun loadMoreDiscover() {
        val current = _discoverUiState.value
        if (current.isLoading || current.nextSkip == null) return
        loadDiscoverFeed(
            reset = false,
            forceRefresh = false,
        )
    }

    private fun buildSearchRequests(
        addons: List<ManagedAddon>,
        query: String,
    ): List<SearchCatalogRequest> =
        addons.mapNotNull { addon ->
            val manifest = addon.manifest ?: return@mapNotNull null
            addon to manifest
        }.flatMap { (addon, manifest) ->
            manifest.catalogs
                .filter { catalog -> catalog.supportsSearch() }
                .map { catalog ->
                    SearchCatalogRequest(
                        addon = addon,
                        catalogId = catalog.id,
                        catalogName = catalog.name,
                        type = catalog.type,
                        query = query,
                        supportsPagination = catalog.supportsPagination(),
                    )
                }
        }

    private fun buildDiscoverSources(addons: List<ManagedAddon>): List<DiscoverCatalogOption> =
        addons.mapNotNull { addon ->
            val manifest = addon.manifest ?: return@mapNotNull null
            addon to manifest
        }.flatMap { (addon, manifest) ->
            manifest.catalogs
                .filter { catalog -> catalog.supportsDiscover() }
                .map { catalog ->
                    val genreExtra = catalog.genreExtra()
                    DiscoverCatalogOption(
                        key = "${manifest.id}:${addon.manifestUrl.hashCode()}:${catalog.type}:${catalog.id}",
                        addonName = addon.displayTitle,
                        manifestUrl = addon.manifestUrl,
                        type = catalog.type,
                        catalogId = catalog.id,
                        catalogName = catalog.name,
                        genreOptions = genreExtra?.options.orEmpty().distinct().take(DISCOVER_GENRE_OPTION_CAP),
                        genreRequired = genreExtra?.isRequired == true,
                        supportsPagination = catalog.supportsPagination(),
                    )
                }
        }

    /** Null when the catalog legitimately has no hits for the query. */
    private suspend fun SearchCatalogRequest.toSection(
        forceRefresh: Boolean,
        itemCap: Int,
    ): HomeCatalogSection? {
        val manifest = requireNotNull(addon.manifest)
        val page = fetchCatalogPage(
            manifestUrl = manifest.transportUrl,
            type = type,
            catalogId = catalogId,
            search = query,
            maxItems = itemCap,
            forceRefresh = forceRefresh,
        )
        // Cancelled while fetching/parsing: skip the filter/overlay pass.
        currentCoroutineContext().ensureActive()
        val filteredPage = page.withUnreleasedFilter()
        if (filteredPage.items.isEmpty()) return null
        val items = filteredPage.items.withCustomPosterUrls(customPosterPattern())

        return HomeCatalogSection(
            key = "${manifest.id}:${manifest.transportUrl.hashCode()}:search:$type:$catalogId:${query.lowercase()}",
            title = getString(Res.string.discover_catalog_context, catalogName, type.displayLabel()),
            subtitle = addon.displayTitle,
            addonName = addon.displayTitle,
            target = CatalogTarget.Addon(
                manifestUrl = manifest.transportUrl,
                contentType = type,
                catalogId = catalogId,
                supportsPagination = supportsPagination,
            ),
            items = items,
            availableItemCount = filteredPage.rawItemCount,
            hasMore = supportsPagination && filteredPage.nextSkip != null,
        )
    }

    private fun loadDiscoverFeed(
        reset: Boolean,
        forceRefresh: Boolean,
    ) {
        val generation = discoverGeneration.incrementAndGet()
        activeDiscoverJob?.cancel()
        val current = _discoverUiState.value
        val selectedCatalog = current.selectedCatalog ?: return
        val requestedSkip = if (reset) 0 else current.nextSkip ?: return
        val requestUrl = if (selectedCatalog.server != null) {
            selectedCatalog.key
        } else {
            buildCatalogUrl(
                manifestUrl = selectedCatalog.manifestUrl,
                type = selectedCatalog.type,
                catalogId = selectedCatalog.catalogId,
                genre = current.selectedGenre,
                search = null,
                skip = requestedSkip.takeIf { it > 0 },
            )
        }

        log.d {
            "Discover request reset=$reset addon=${selectedCatalog.addonName} type=${selectedCatalog.type} " +
                "catalogId=${selectedCatalog.catalogId} catalogKey=${selectedCatalog.key} " +
                "genre=${current.selectedGenre ?: "<all>"} skip=$requestedSkip url=$requestUrl"
        }

        _discoverUiState.value = current.copy(
            isLoading = true,
            items = if (reset) emptyList() else current.items,
            nextSkip = if (reset) null else current.nextSkip,
            consecutiveDuplicatePages = if (reset) 0 else current.consecutiveDuplicatePages,
            loadMoreFailed = false,
            emptyStateReason = null,
            errorMessage = null,
        )

        activeDiscoverJob = scope.launch {
            runCatching {
                catalogLimiter.withPermit {
                    val server = selectedCatalog.server
                    if (server != null) {
                        ServerCatalog.page(server, skip = requestedSkip)
                    } else {
                        fetchCatalogPage(
                            manifestUrl = selectedCatalog.manifestUrl,
                            type = selectedCatalog.type,
                            catalogId = selectedCatalog.catalogId,
                            genre = current.selectedGenre,
                            skip = requestedSkip.takeIf { it > 0 },
                            // Bound parse materialisation; rawItemCount
                            // still drives pagination math, and retained
                            // items were already capped at this value.
                            maxItems = discoverRetainedItemCap(
                                PerformanceSettingsRepository.isEnabled,
                            ),
                            forceRefresh = forceRefresh,
                        )
                    }.withUnreleasedFilter()
                }
            }.fold(
                onSuccess = { page ->
                    if (generation != discoverGeneration.value) return@fold
                    val latest = _discoverUiState.value
                    if (latest.selectedCatalogKey != selectedCatalog.key || latest.selectedGenre != current.selectedGenre) {
                        return@fold
                    }
                    // Overlay only the incoming page; re-mapping every
                    // retained item per page made pagination O(n^2).
                    val retainedCap = discoverRetainedItemCap(PerformanceSettingsRepository.isEnabled)
                    val incoming = page.items.take(retainedCap)
                        .withCustomPosterUrls(customPosterPattern())
                    val mergedItems = mergeCatalogItems(
                        if (reset) emptyList() else latest.items,
                        incoming,
                    ).take(retainedCap)
                    // Trust the manifest's skip extra; inferring pagination
                    // from a large page re-requests page 1 from catalogs
                    // that cannot page.
                    val loadedNewItems = reset || mergedItems.size > latest.items.size
                    val paginationState = nextCatalogPaginationState(
                        supportsPagination = selectedCatalog.supportsPagination &&
                            mergedItems.size < retainedCap,
                        requestedSkip = requestedSkip,
                        page = page,
                        loadedNewItems = loadedNewItems,
                        consecutiveDuplicatePages = if (reset) 0 else latest.consecutiveDuplicatePages,
                    )
                    log.d {
                        "Discover response catalogKey=${selectedCatalog.key} returned=${page.items.size} " +
                            "merged=${mergedItems.size} rawItemCount=${page.rawItemCount} nextSkip=${page.nextSkip} " +
                            "sample=${page.items.previewNames()}"
                    }
                    lastDiscoverFailed = false
                    _discoverUiState.value = latest.copy(
                        items = mergedItems,
                        isLoading = false,
                        nextSkip = paginationState.nextSkip,
                        consecutiveDuplicatePages = paginationState.consecutiveDuplicatePages,
                        loadMoreFailed = false,
                        emptyStateReason = if (mergedItems.isEmpty()) DiscoverEmptyStateReason.NoResults else null,
                        errorMessage = null,
                    )
                },
                onFailure = { error ->
                    if (error is CancellationException) {
                        log.d {
                            "Discover request cancelled catalogKey=${selectedCatalog.key} addon=${selectedCatalog.addonName} " +
                                "type=${selectedCatalog.type} catalogId=${selectedCatalog.catalogId} " +
                                "genre=${current.selectedGenre ?: "<all>"} skip=$requestedSkip"
                        }
                        return@fold
                    }
                    if (generation != discoverGeneration.value) return@fold

                    val latest = _discoverUiState.value
                    if (latest.selectedCatalogKey != selectedCatalog.key || latest.selectedGenre != current.selectedGenre) {
                        return@fold
                    }
                    log.e(error) {
                        "Discover request failed catalogKey=${selectedCatalog.key} addon=${selectedCatalog.addonName} " +
                            "type=${selectedCatalog.type} catalogId=${selectedCatalog.catalogId} " +
                            "genre=${current.selectedGenre ?: "<all>"} skip=$requestedSkip url=$requestUrl"
                    }
                    // A failed first page blocks same-key reuse so returning
                    // to the tab retries; a failed later page keeps its
                    // items and does not masquerade as an empty feed.
                    if (reset) lastDiscoverFailed = true
                    _discoverUiState.value = latest.copy(
                        items = if (reset) emptyList() else latest.items,
                        isLoading = false,
                        // Preserve nextSkip on a load-more failure so the
                        // footer retry can re-request the same page; a
                        // transient error used to truncate the feed for good.
                        nextSkip = if (reset) null else latest.nextSkip,
                        loadMoreFailed = !reset,
                        emptyStateReason = if (reset || latest.items.isEmpty()) {
                            DiscoverEmptyStateReason.RequestFailed
                        } else {
                            null
                        },
                        errorMessage = error.message ?: getString(Res.string.discover_empty_load_failed_message),
                    )
                },
            )
        }
    }
}

private data class IndexedSearchResult(
    val index: Int,
    val section: HomeCatalogSection? = null,
    val error: Throwable? = null,
)

private fun Array<IndexedSearchResult?>.orderedSections(): List<HomeCatalogSection> =
    mapNotNull { result -> result?.section }

private fun CatalogPage.withUnreleasedFilter(): CatalogPage {
    if (!HomeCatalogSettingsRepository.snapshot().hideUnreleasedContent) return this
    val filteredItems = items.filterReleasedItems(CurrentDateProvider.todayIsoDate())
    return if (filteredItems.size == items.size) this else copy(items = filteredItems)
}

private data class SearchCatalogRequest(
    val addon: ManagedAddon,
    val catalogId: String,
    val catalogName: String,
    val type: String,
    val query: String,
    val supportsPagination: Boolean,
)

private fun AddonCatalog.supportsSearch(): Boolean =
    extra.any { property -> property.name.equals("search", ignoreCase = true) } &&
        extra.none { property ->
            property.isRequired && !property.name.equals("search", ignoreCase = true)
        }

private fun AddonCatalog.supportsDiscover(): Boolean {
    if (extra.any { property ->
            property.name.equals("search", ignoreCase = true) && property.isRequired
        }
    ) {
        return false
    }

    return extra.none { property ->
        when {
            property.name.equals("genre", ignoreCase = true) ->
                property.isRequired && property.options.isEmpty()
            property.name.equals("skip", ignoreCase = true) -> false
            property.name.equals("search", ignoreCase = true) -> false
            else -> property.isRequired
        }
    }
}

private fun AddonCatalog.genreExtra(): AddonExtraProperty? =
    extra.firstOrNull { property -> property.name.equals("genre", ignoreCase = true) }

private fun DiscoverCatalogOption.resolveGenreSelection(requestedGenre: String?): String? =
    when {
        genreOptions.isEmpty() -> null
        requestedGenre != null && genreOptions.contains(requestedGenre) -> requestedGenre
        genreRequired -> genreOptions.firstOrNull()
        else -> null
    }

private fun List<MetaPreview>.previewNames(limit: Int = 5): String {
    if (isEmpty()) return "[]"
    return take(limit).joinToString(prefix = "[", postfix = if (size > limit) ", ...]" else "]") { item ->
        item.name
    }
}

private fun String.displayLabel(): String =
    localizedMediaTypeLabel(this)

private fun String.typeSortKey(): String =
    when (lowercase()) {
        "movie" -> "0_movie"
        "series" -> "1_series"
        "anime" -> "2_anime"
        else -> "9_$this"
    }
