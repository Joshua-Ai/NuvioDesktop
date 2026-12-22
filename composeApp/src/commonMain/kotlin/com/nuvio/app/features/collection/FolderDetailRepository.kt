package com.nuvio.app.features.collection

import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.catalog.CATALOG_PAGE_SIZE
import com.nuvio.app.features.catalog.CatalogPage
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.catalog.fetchCatalogPage
import com.nuvio.app.features.catalog.mergeCatalogItems
import com.nuvio.app.features.catalog.nextCatalogPaginationState
import com.nuvio.app.features.catalog.supportsPagination
import com.nuvio.app.core.concurrent.PlaybackConcurrencyLimiter
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.core.poster.withCustomPosterUrls
import com.nuvio.app.core.i18n.localizedMediaTypeLabel
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.filterReleasedItems
import com.nuvio.app.features.home.stableKey
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.features.trakt.TraktPublicListSourceResolver
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.collections_folder_addon_not_found
import nuvio.composeapp.generated.resources.collections_folder_trakt_movie_list
import nuvio.composeapp.generated.resources.collections_folder_trakt_series_list
import nuvio.composeapp.generated.resources.collections_tab_all
import nuvio.composeapp.generated.resources.home_catalog_default_title
import org.jetbrains.compose.resources.getString

data class FolderTab(
    val label: String,
    val typeLabel: String = "",
    val source: CollectionSource? = null,
    val sourceKey: String? = null,
    val manifestUrl: String? = null,
    val type: String = "",
    val catalogId: String = "",
    val genre: String? = null,
    val supportsPagination: Boolean = false,
    val items: List<MetaPreview> = emptyList(),
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    val nextSkip: Int? = null,
    val consecutiveDuplicatePages: Int = 0,
    val error: String? = null,
    val isAllTab: Boolean = false,
    // Perf-mode tabbed folders defer non-visible tabs; tracked on the
    // tab itself so loading status can exclude them atomically.
    val isDeferred: Boolean = false,
) {
    val canLoadMore: Boolean
        get() = supportsPagination && nextSkip != null
}

data class FolderDetailUiState(
    val folder: CollectionFolder? = null,
    val collectionTitle: String = "",
    val viewMode: FolderViewMode = FolderViewMode.TABBED_GRID,
    val tabs: List<FolderTab> = emptyList(),
    val selectedTabIndex: Int = 0,
    val isLoading: Boolean = true,
    val showAllTab: Boolean = true,
) {
    val selectedTab: FolderTab?
        get() = tabs.getOrNull(selectedTabIndex)

    val selectedTabCanLoadMore: Boolean
        get() {
            val currentTab = selectedTab ?: return false
            return if (currentTab.isAllTab) {
                tabs.any { !it.isAllTab && it.canLoadMore && it.error == null }
            } else {
                // An errored tab must not auto-retry forever at fetch
                // latency; retry is explicit (retrySelectedTab).
                currentTab.canLoadMore && currentTab.error == null
            }
        }

    val selectedTabIsLoadingMore: Boolean
        get() {
            val currentTab = selectedTab ?: return false
            return if (currentTab.isAllTab) {
                tabs.any { !it.isAllTab && it.isLoadingMore }
            } else {
                currentTab.isLoadingMore
            }
        }
}

object FolderDetailRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("FolderDetailRepository")

    private val _uiState = MutableStateFlow(FolderDetailUiState())
    val uiState: StateFlow<FolderDetailUiState> = _uiState.asStateFlow()

    private val loadJobs = mutableMapOf<Int, Job>()
    private var activeCollectionId: String? = null
    private var activeFolderId: String? = null
    private var activeShowCatalogType: Boolean? = null

    // Bumped on clear()/re-initialize so a superseded load can never write
    // into the next folder's tabs (its index would point at a different tab).
    private var generation = 0

    // Bounds concurrent source fetches for the current folder. Recreated per
    // initialize() so cancelled loads from a previous folder holding permits
    // cannot starve the new folder. Performance mode (Surface Go 2) gets 2.
    private var loadSemaphore = Semaphore(MAX_CONCURRENT_SOURCE_LOADS)

    // Playback gate for background source fetches: while the player is
    // open, folder loads left running behind it collapse to one at a
    // time (and defer outright in performance mode, below).
    private val playbackLimiter = PlaybackConcurrencyLimiter {
        PlaybackWorkGate.cappedConcurrency(
            normal = MAX_CONCURRENT_SOURCE_LOADS,
            duringPlayback = 1,
            duringPlaybackPerformance = 1,
        )
    }

    fun initialize(collectionId: String, folderId: String) {
        val current = _uiState.value
        val showCatalogType = HomeCatalogSettingsRepository.snapshot().showCatalogType
        val collection = CollectionRepository.getCollection(collectionId)
        val folder = collection?.folders?.find { it.id == folderId }
        // Cache hit only when the folder content is unchanged: comparing ids
        // alone served stale tabs after editing a folder's sources/title.
        if (
            collection != null &&
            folder != null &&
            activeCollectionId == collectionId &&
            activeFolderId == folderId &&
            activeShowCatalogType == showCatalogType &&
            current.folder == folder &&
            current.collectionTitle == collection.title &&
            current.viewMode == collection.folderViewMode &&
            current.showAllTab == (collection.showAllTab &&
                folder.resolvedSources.count {
                    it.isTmdb || it.isTrakt || it.addonCatalogSource() != null
                } > 1) &&
            current.tabs.isNotEmpty()
        ) {
            return
        }

        clear()
        activeCollectionId = collectionId
        activeFolderId = folderId
        activeShowCatalogType = showCatalogType
        val performanceMode = PerformanceSettingsRepository.isEnabled
        loadSemaphore = Semaphore(
            if (performanceMode) {
                MAX_CONCURRENT_SOURCE_LOADS_PERFORMANCE
            } else {
                MAX_CONCURRENT_SOURCE_LOADS
            },
        )

        if (collection == null || folder == null) {
            _uiState.value = FolderDetailUiState(isLoading = false)
            return
        }

        // Sources with no usable catalog (blank addon fields from a
        // remote/legacy payload) get no tab; the load loop below must
        // iterate the same filtered list or tabIndex drifts by one for
        // every skipped source and errors/loads land on wrong tabs.
        val sources = folder.resolvedSources.filter {
            it.isTmdb || it.isTrakt || it.addonCatalogSource() != null
        }
        val showAll = collection.showAllTab && sources.size > 1
        val addons = AddonRepository.uiState.value.addons

        val tabs = buildList {
            if (showAll) {
                add(
                    FolderTab(
                        label = runBlocking { getString(Res.string.collections_tab_all) },
                        isAllTab = true,
                        isLoading = true,
                    ),
                )
            }
            sources.forEachIndexed { sourceIndex, source ->
                if (source.isTmdb) {
                    val mediaType = TmdbCollectionMediaType.fromString(source.mediaType)
                    val type = if (mediaType == TmdbCollectionMediaType.TV) "series" else "movie"
                    add(
                        FolderTab(
                            label = source.title?.takeIf { it.isNotBlank() } ?: "TMDB",
                            typeLabel = "TMDB",
                            source = source,
                            sourceKey = source.catalogRouteKey(),
                            type = type,
                            catalogId = tmdbCatalogId(source),
                            supportsPagination = source.tmdbSourceType !in setOf(
                                TmdbCollectionSourceType.COLLECTION.name,
                                TmdbCollectionSourceType.PERSON.name,
                                TmdbCollectionSourceType.DIRECTOR.name,
                            ),
                            isLoading = true,
                        ),
                    )
                } else if (source.isTrakt) {
                    val mediaType = TmdbCollectionMediaType.fromString(source.mediaType)
                    val type = if (mediaType == TmdbCollectionMediaType.TV) "series" else "movie"
                    val typeLabel = runBlocking {
                        getString(
                            if (mediaType == TmdbCollectionMediaType.TV) {
                                Res.string.collections_folder_trakt_series_list
                            } else {
                                Res.string.collections_folder_trakt_movie_list
                            },
                        )
                    }
                    add(
                        FolderTab(
                            label = source.title?.takeIf { it.isNotBlank() } ?: "Trakt",
                            typeLabel = typeLabel,
                            source = source,
                            sourceKey = source.catalogRouteKey(),
                            type = type,
                            catalogId = traktCatalogId(source),
                            supportsPagination = true,
                            isLoading = true,
                        ),
                    )
                } else {
                    val catalogSource = source.addonCatalogSource() ?: return@forEachIndexed
                    val resolvedCatalog = addons.findCollectionCatalog(catalogSource)
                    val addon = resolvedCatalog?.addon
                    val catalog = resolvedCatalog?.catalog
                    val typeLabel = localizedMediaTypeLabel(catalogSource.type)
                    add(
                        FolderTab(
                            label = folderCatalogTabLabel(
                                catalogName = catalog?.name ?: catalogSource.catalogId,
                                typeLabel = typeLabel,
                                genre = catalogSource.genre,
                                showCatalogType = showCatalogType,
                                withType = { name, type ->
                                    runBlocking { getString(Res.string.home_catalog_default_title, name, type) }
                                },
                            ),
                            typeLabel = typeLabel,
                            source = source,
                            sourceKey = source.catalogRouteKey(),
                            manifestUrl = addon?.manifestUrl,
                            type = catalogSource.type,
                            catalogId = catalogSource.catalogId,
                            genre = catalogSource.genre,
                            supportsPagination = catalog?.supportsPagination() == true,
                            isLoading = true,
                        ),
                    )
                }
            }
        }

        _uiState.value = FolderDetailUiState(
            folder = folder,
            collectionTitle = collection.title,
            viewMode = collection.folderViewMode,
            tabs = tabs,
            selectedTabIndex = 0,
            isLoading = true,
            showAllTab = showAll,
        )

        // In performance mode a tabbed folder without an All tab only shows
        // one source at a time, so defer the rest until their tab is
        // selected instead of fetching every source up front. With an All
        // tab (or rows layout) every source is visible: the semaphore above
        // bounds concurrency instead, in source order.
        val deferNonVisibleTabs = performanceMode &&
            collection.folderViewMode == FolderViewMode.TABBED_GRID &&
            !showAll

        if (deferNonVisibleTabs) {
            _uiState.update { current ->
                current.copy(
                    tabs = current.tabs.mapIndexed { index, tab ->
                        if (index > 0) tab.copy(isDeferred = true) else tab
                    },
                    // Deferred tabs are not "loading" from the user's
                    // point of view; the folder is ready when tab 0 is.
                    isLoading = current.tabs.firstOrNull()?.isLoading == true,
                )
            }
        }

        // Load catalog data for each source
        sources.forEachIndexed { sourceIndex, source ->
            val tabIndex = if (showAll) sourceIndex + 1 else sourceIndex
            if (deferNonVisibleTabs && sourceIndex > 0) {
                return@forEachIndexed
            }
            val catalogSource = source.addonCatalogSource()
            val resolvedCatalog = catalogSource?.let { addons.findCollectionCatalog(it) }
            if (!source.isTmdb && !source.isTrakt && resolvedCatalog == null) {
                updateTab(tabIndex) {
                    it.copy(
                        isLoading = false,
                        error = runBlocking {
                            getString(Res.string.collections_folder_addon_not_found, catalogSource?.addonId.orEmpty())
                        },
                    )
                }
                return@forEachIndexed
            }

            loadTabPage(tabIndex, reset = true)
        }

        // All-addon-not-found (or no usable sources) never reaches a
        // load completion, so rebuild here or the All tab spins forever.
        rebuildAllTab(generation)
        if (sources.isEmpty() || _uiState.value.tabs.none { !it.isAllTab && it.isLoading && !it.isDeferred }) {
            _uiState.update { it.copy(isLoading = false) }
        }
    }

    fun selectTab(index: Int) {
        var shouldLoad = false
        _uiState.update { current ->
            if (index !in current.tabs.indices) return@update current
            val tab = current.tabs[index]
            shouldLoad = tab.isDeferred ||
                (tab.error != null && tab.items.isEmpty() && !tab.isLoading)
            current.copy(
                selectedTabIndex = index,
                tabs = current.tabs.mapIndexed { i, t ->
                    if (i == index && t.isDeferred) t.copy(isDeferred = false) else t
                },
            )
        }
        if (shouldLoad) loadTabPage(index, reset = true)
    }

    /** Explicit retry for an errored selected tab (initial or page). */
    fun retrySelectedTab() {
        val current = _uiState.value
        val selectedTab = current.selectedTab ?: return
        if (selectedTab.isAllTab) {
            current.tabs.forEachIndexed { index, tab ->
                if (!tab.isAllTab && tab.error != null && !tab.isLoading && !tab.isLoadingMore) {
                    loadTabPage(index, reset = tab.items.isEmpty())
                }
            }
            return
        }
        if (!selectedTab.isLoading && !selectedTab.isLoadingMore) {
            loadTabPage(
                current.selectedTabIndex,
                reset = selectedTab.items.isEmpty() || selectedTab.nextSkip == null,
            )
        }
    }

    fun clear() {
        generation++
        loadJobs.values.forEach { it.cancel() }
        loadJobs.clear()
        activeCollectionId = null
        activeFolderId = null
        activeShowCatalogType = null
        _uiState.value = FolderDetailUiState()
    }

    fun loadMoreSelectedTab() {
        val current = _uiState.value
        val selectedTab = current.selectedTab ?: return
        if (selectedTab.isAllTab) {
            current.tabs.forEachIndexed { index, tab ->
                if (!tab.isAllTab && tab.canLoadMore && tab.error == null &&
                    !tab.isLoading && !tab.isLoadingMore
                ) {
                    loadTabPage(index, reset = false)
                }
            }
            return
        }

        if (selectedTab.canLoadMore && selectedTab.error == null &&
            !selectedTab.isLoading && !selectedTab.isLoadingMore
        ) {
            loadTabPage(current.selectedTabIndex, reset = false)
        }
    }

    private fun updateTab(index: Int, transform: (FolderTab) -> FolderTab) {
        _uiState.update { current ->
            val updatedTabs = current.tabs.toMutableList()
            if (index !in updatedTabs.indices) return@update current
            updatedTabs[index] = transform(updatedTabs[index])

            val allDone = updatedTabs.none { !it.isAllTab && it.isLoading && !it.isDeferred }
            current.copy(
                tabs = updatedTabs,
                isLoading = !allDone,
            )
        }
    }

    private fun loadTabPage(index: Int, reset: Boolean) {
        val currentTab = _uiState.value.tabs.getOrNull(index) ?: return
        val requestedSkip = if (reset) 0 else currentTab.nextSkip ?: return
        val currentSource = currentTab.source
        if (
            currentSource?.isTmdb != true &&
            currentSource?.isTrakt != true &&
            currentTab.manifestUrl == null
        ) {
            updateTab(index) {
                it.copy(
                    isLoading = false,
                    isLoadingMore = false,
                    error = runBlocking {
                        getString(
                            Res.string.collections_folder_addon_not_found,
                            currentSource?.addonId.orEmpty(),
                        )
                    },
                )
            }
            rebuildAllTab(generation)
            return
        }

        updateTab(index) { tab ->
            if (reset) {
                tab.copy(
                    items = emptyList(),
                    isLoading = true,
                    isLoadingMore = false,
                    isDeferred = false,
                    nextSkip = null,
                    consecutiveDuplicatePages = 0,
                    error = null,
                )
            } else {
                tab.copy(
                    isLoadingMore = true,
                    error = null,
                )
            }
        }

        loadJobs.remove(index)?.cancel()
        val loadGeneration = generation
        val semaphore = loadSemaphore
        val job = scope.launch {
            try {
                // Bounded fan-out: a folder with many sources must not fire
                // every catalog/TMDB/Trakt fetch at once (2 cores on a Go 2).
                val page = semaphore.withPermit {
                    // Behind the player this is background work: defer
                    // in performance mode, single-file otherwise. The
                    // generation check after still drops stale results.
                    PlaybackWorkGate.awaitNonessentialWorkAllowed()
                    playbackLimiter.withPermit {
                    val source = currentTab.source
                    when {
                        source?.isTmdb == true -> TmdbCollectionSourceResolver.resolve(
                            source = source,
                            page = if (reset) 1 else requestedSkip,
                        )

                        source?.isTrakt == true -> TraktPublicListSourceResolver.resolve(
                            source = source,
                            page = if (reset) 1 else requestedSkip,
                        )

                        else -> fetchCatalogPage(
                            manifestUrl = requireNotNull(currentTab.manifestUrl),
                            type = currentTab.type,
                            catalogId = currentTab.catalogId,
                            genre = currentTab.genre,
                            skip = requestedSkip.takeIf { it > 0 },
                        )
                    }.withUnreleasedFilter()
                    }
                }
                if (loadGeneration != generation) return@launch
                val posterPattern = com.nuvio.app.core.poster.CustomPosterUrlRepository.let { repo ->
                    repo.ensureLoaded()
                    repo.patternForScreen(com.nuvio.app.core.poster.CustomPosterScreen.COLLECTIONS)
                }
                if (loadGeneration != generation) return@launch
                updateTab(index) { tab ->
                    val mergedItems = if (reset) {
                        page.items
                    } else {
                        mergeCatalogItems(tab.items, page.items)
                    }.withCustomPosterUrls(posterPattern)
                    val supportsPagination = tab.supportsPagination || page.rawItemCount >= CATALOG_PAGE_SIZE
                    val loadedNewItems = reset || mergedItems.size > tab.items.size
                    val paginationState = nextCatalogPaginationState(
                        supportsPagination = supportsPagination,
                        requestedSkip = requestedSkip,
                        page = page,
                        loadedNewItems = loadedNewItems,
                        consecutiveDuplicatePages = if (reset) 0 else tab.consecutiveDuplicatePages,
                    )
                    tab.copy(
                        items = mergedItems,
                        supportsPagination = supportsPagination,
                        isLoading = false,
                        isLoadingMore = false,
                        nextSkip = paginationState.nextSkip,
                        consecutiveDuplicatePages = paginationState.consecutiveDuplicatePages,
                        error = null,
                    )
                }
                rebuildAllTab(loadGeneration)
            } catch (error: CancellationException) {
                // Never stamp a cancelled load's failure into the folder
                // that replaced it (runCatching used to swallow this).
                throw error
            } catch (error: Exception) {
                if (loadGeneration != generation) return@launch
                log.e(error) { "Failed to load source ${currentTab.catalogId}" }
                updateTab(index) { tab ->
                    tab.copy(
                        isLoading = false,
                        isLoadingMore = false,
                        nextSkip = if (reset) null else tab.nextSkip,
                        error = error.message?.takeIf { it.isNotBlank() } ?: "Failed to load",
                    )
                }
                rebuildAllTab(loadGeneration)
            }
        }
        loadJobs[index] = job
    }

    /**
     * Round-robin All merge folded into a single atomic state update
     * with the generation check inside it: the previous read-modify-
     * write raced concurrent tab completions (losing items/loading
     * flags) and a superseded folder's job could merge into its
     * replacement.
     */
    private fun rebuildAllTab(expectedGeneration: Int) {
        _uiState.update { current ->
            if (expectedGeneration != generation || !current.showAllTab) {
                return@update current
            }
            val allTabIndex = current.tabs.indexOfFirst { it.isAllTab }
            if (allTabIndex < 0) return@update current
            val sourceTabs = current.tabs.filter { !it.isAllTab }
            val merged = mergeAllTabItems(sourceTabs)
            val updatedTabs = current.tabs.toMutableList()
            updatedTabs[allTabIndex] = updatedTabs[allTabIndex].copy(
                items = merged,
                isLoading = sourceTabs.any { it.isLoading && !it.isDeferred },
                isLoadingMore = sourceTabs.any { it.isLoadingMore },
                // Surface the first error only when nothing loaded;
                // partial failures keep their per-tab error state.
                error = sourceTabs.firstOrNull { it.error != null }?.error
                    .takeIf { merged.isEmpty() },
            )
            current.copy(
                tabs = updatedTabs,
                isLoading = sourceTabs.any { it.isLoading && !it.isDeferred },
            )
        }
    }

    fun getCatalogSectionsForRows(): List<HomeCatalogSection> {
        val current = _uiState.value
        val folder = current.folder ?: return emptyList()
        val collectionId = activeCollectionId ?: return emptyList()

        return current.tabs.withIndex()
            .filter { (_, tab) -> !tab.isAllTab && tab.items.isNotEmpty() }
            .mapNotNull { (tabIndex, tab) ->
            val directSource = tab.source?.let { it.isTmdb || it.isTrakt } == true
            val target = if (directSource) {
                val sourceKey = tab.sourceKey ?: return@mapNotNull null
                CatalogTarget.CollectionSource(
                    collectionId = collectionId,
                    folderId = folder.id,
                    sourceKey = sourceKey,
                    contentType = tab.type,
                    supportsPagination = tab.supportsPagination,
                )
            } else {
                val manifestUrl = tab.manifestUrl ?: return@mapNotNull null
                CatalogTarget.Addon(
                    manifestUrl = manifestUrl,
                    contentType = tab.type,
                    catalogId = tab.catalogId,
                    genre = tab.genre,
                    supportsPagination = tab.supportsPagination,
                )
            }
            HomeCatalogSection(
                key = "folder_${folder.id}_${tab.sourceKey ?: tab.label}_$tabIndex",
                title = tab.label,
                subtitle = tab.typeLabel,
                addonName = "",
                target = target,
                items = tab.items,
                availableItemCount = tab.items.size,
                hasMore = tab.canLoadMore,
            )
        }
    }
}

private const val MAX_CONCURRENT_SOURCE_LOADS = 4
private const val MAX_CONCURRENT_SOURCE_LOADS_PERFORMANCE = 2

private fun Boolean?.orFalse(): Boolean = this == true

private fun CatalogPage.withUnreleasedFilter(): CatalogPage {
    if (!HomeCatalogSettingsRepository.snapshot().hideUnreleasedContent) return this
    val filteredItems = items.filterReleasedItems(CurrentDateProvider.todayIsoDate())
    return if (filteredItems.size == items.size) this else copy(items = filteredItems)
}

private fun tmdbCatalogId(source: CollectionSource): String =
    buildString {
        append("tmdb_")
        append(source.tmdbSourceType?.lowercase().orEmpty())
        source.tmdbId?.let {
            append("_")
            append(it)
        }
        append("_")
        append(source.mediaType?.lowercase().orEmpty())
    }

private fun traktCatalogId(source: CollectionSource): String =
    listOf(
        "trakt",
        "list",
        source.traktListId?.toString().orEmpty(),
        source.mediaType?.lowercase().orEmpty(),
        TraktListSort.normalize(source.sortBy),
        TraktSortHow.normalize(source.sortHow),
    ).joinToString("_")

/**
 * A folder tab's label: the catalog name and its genre, followed by the type when "Show catalog
 * type" is on. [withType] formats it like a home row title ("Popular · Drama - Movies"), as NuvioTV
 * does in folders.
 */
internal fun folderCatalogTabLabel(
    catalogName: String,
    typeLabel: String,
    genre: String?,
    showCatalogType: Boolean,
    withType: (name: String, type: String) -> String,
): String {
    val name = if (genre != null) "$catalogName · $genre" else catalogName
    return if (showCatalogType && typeLabel.isNotBlank()) withType(name, typeLabel) else name
}

/**
 * Round-robin merge of source tabs for the All tab: interleaves in
 * source order (grouping stays balanced instead of first-source-
 * first), deduping by stable key keeping the earliest occurrence.
 */
internal fun mergeAllTabItems(sourceTabs: List<FolderTab>): List<MetaPreview> {
    val merged = mutableListOf<MetaPreview>()
    val seenKeys = mutableSetOf<String>()
    val iterators = sourceTabs.map { it.items.iterator() }
    var hasMore = true
    while (hasMore) {
        hasMore = false
        for (iterator in iterators) {
            if (iterator.hasNext()) {
                val item = iterator.next()
                if (seenKeys.add(item.stableKey())) {
                    merged.add(item)
                }
                hasMore = true
            }
        }
    }
    return merged
}
