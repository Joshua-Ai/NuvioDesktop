package com.nuvio.app.features.home

import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.catalog.CatalogPage
import com.nuvio.app.features.catalog.fetchCatalogPage
import com.nuvio.app.features.catalog.mergeCatalogItems
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.core.poster.CustomPosterUrlRepository
import com.nuvio.app.core.poster.reapplyCustomPosterUrls
import com.nuvio.app.core.poster.withCustomPosterUrls
import com.nuvio.app.features.collection.Collection
import com.nuvio.app.features.collection.CollectionRepository
import com.nuvio.app.features.collection.CollectionSource
import com.nuvio.app.features.collection.TmdbCollectionSourceResolver
import com.nuvio.app.features.collection.catalogRouteKey
import com.nuvio.app.features.collection.findCollectionCatalog
import com.nuvio.app.features.servers.ServerCatalog
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.features.trakt.TraktPublicListSourceResolver
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import com.nuvio.app.isDesktop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.absoluteValue
import kotlin.time.Clock
import kotlin.random.Random

object HomeRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    private var activeJob: Job? = null
    private var activeRequestKey: String? = null
    private var loadedRequestKey: String? = null
    private var currentRequestKey: String? = null
    private var currentDefinitions: List<HomeCatalogDefinition> = emptyList()
    private var cachedSections: Map<String, HomeCatalogSection> = emptyMap()
    private var cachedCollectionHeroItems: List<MetaPreview> = emptyList()
    private var collectionHeroJob: Job? = null
    private var collectionHeroRequestKey: String? = null
    private var lastPublishedCatalogHeroEmpty: Boolean = true
    private var lastErrorMessage: String? = null
    private var lastFailedCatalogCount: Int = 0
    private var lastPublishedEntries: List<Pair<String, HomeCatalogSection>> = emptyList()
    // Publish memoization: publishCurrentState runs on every catalog
    // completion batch, and re-transforming every row (poster overlay,
    // release filter, title copy, hero flatMap+distinct) each time is
    // O(rows x items) churn that also breaks Compose identity skipping.
    // Entries are validated by source-section identity, so a refetched
    // row (new instance) always recomputes.
    private var publishMemo: Map<String, PublishMemoEntry> = emptyMap()
    private var heroMemoSources: List<HomeCatalogSection> = emptyList()
    private var heroMemoPattern: String? = null
    private var heroMemoTodayIsoDate: String? = null
    private var heroMemoRequestKey: String? = null
    private var heroMemoItems: List<MetaPreview>? = null
    private var preloadedSnapshot: HomeSnapshot? = null
    private var snapshotGeneration = 0
    private var snapshotSaveJob: Job? = null

    /** Instant-home: load the persisted snapshot ahead of [clear]/refresh. */
    fun preloadSnapshot() {
        val profileKey = HomeSnapshotStore.currentProfileKey() ?: return
        preloadedSnapshot = HomeSnapshotStore.load(profileKey)
    }

    fun refresh(
        addons: List<ManagedAddon>,
        force: Boolean = false,
        definitions: List<HomeCatalogDefinition>? = null,
    ) {
        val activeAddons = addons.enabledAddons()
        val requests = definitions ?: buildHomeCatalogDefinitions(activeAddons)
        currentDefinitions = requests
        val requestCacheKeys = requests.mapTo(mutableSetOf(), HomeCatalogDefinition::cacheKey)
        cachedSections = cachedSections.filterKeys(requestCacheKeys::contains)
        // Sorted: the server's addon list can come back in another order, which does not change
        // what the home has to load (rows are ordered by the home settings when published).
        val requestKey = requests.map(HomeCatalogDefinition::cacheKey).sorted().joinToString(separator = "|")
        currentRequestKey = requestKey

        if (!force && activeRequestKey == requestKey && _uiState.value.isLoading) return
        if (!force && loadedRequestKey == requestKey && !_uiState.value.isLoading) {
            // Same catalogs as the rows already loaded, for example after an addon was renamed:
            // show the new names without fetching every catalog again.
            publishCurrentState(isLoading = false, requestKey = requestKey)
            return
        }
        loadedRequestKey = null
        activeRequestKey = requestKey
        snapshotGeneration++
        if (cachedSections.isEmpty() && _uiState.value.sections.isEmpty()) {
            restoreSnapshot()
        }

        if (requests.isEmpty()) {
            activeJob?.cancel()
            activeJob = null
            activeRequestKey = null
            cachedSections = emptyMap()
            lastErrorMessage = null
            lastFailedCatalogCount = 0
            publishCurrentState(
                isLoading = false,
                requestKey = requestKey,
            )
            ensureCollectionHeroFallback(
                addons = activeAddons,
                forceRefresh = force,
                refreshSources = true,
                requestKey = requestKey,
            )
            return
        }

        activeJob?.cancel()
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        activeJob = scope.launch {
            val settingsSnapshot = HomeCatalogSettingsRepository.snapshot()
            val prioritizedRequests = prioritizeDefinitions(
                definitions = requests,
                snapshot = settingsSnapshot,
            )
            val loadedSections = linkedMapOf<String, HomeCatalogSection>().apply {
                putAll(cachedSections)
            }
            val heroSourceKeys = prioritizedRequests
                .filter { definition ->
                    settingsSnapshot.heroEnabled &&
                        settingsSnapshot.preferences[definition.key]?.heroSourceEnabled != false
                }
                .mapTo(mutableSetOf(), HomeCatalogDefinition::cacheKey)
            val attemptedKeys = mutableSetOf<String>()
            val desktopContinuations = mutableMapOf<String, DesktopRowContinuation>()
            var heroSourcesPublished = false
            var firstErrorMessage: String? = null
            var failedCatalogCount = 0
            // Performance mode halves catalog fan-out; during playback it
            // tightens further so a background refresh never competes with
            // 1080p decode on Go 2-class hardware. Beauty is untouched:
            // the same rows arrive, just fewer at a time.
            val fetchBatchSize = homeCatalogFetchBatchSize(
                performanceMode = PerformanceSettingsRepository.isEnabled,
                playbackActive = PlaybackWorkGate.isPlaybackActive,
            )

            // Up to fetchBatchSize catalogs load at a time, in priority order, and a
            // slot goes to the next catalog as soon as its own one answers. With fixed batches one
            // slow addon held back every row after it until it answered. The first rows are still
            // published together, once all of them have answered, so the top of the home does not
            // shift while it fills in.
            val firstRowKeys = prioritizedRequests
                .take(fetchBatchSize)
                .mapTo(mutableSetOf(), HomeCatalogDefinition::cacheKey)
            val finished = Channel<Pair<HomeCatalogDefinition, Result<LoadedHomeRow>>>(Channel.UNLIMITED)
            val slots = Semaphore(fetchBatchSize)
            val fetches = prioritizedRequests.map { request ->
                launch {
                    slots.withPermit {
                        val result = try {
                            Result.success(request.toRow(forceRefresh = force))
                        } catch (error: Throwable) {
                            if (error is kotlinx.coroutines.CancellationException) throw error
                            Result.failure(error)
                        }
                        finished.send(request to result)
                    }
                }
            }
            var firstRowsPublished = false
            var finishedSincePublish = 0

            repeat(prioritizedRequests.size) {
                val (request, result) = finished.receive()
                if (activeRequestKey != requestKey) {
                    fetches.forEach(Job::cancel)
                    return@launch
                }

                result.getOrNull()?.let { row ->
                    val cacheKey = request.cacheKey
                    val earlier = loadedSections[cacheKey]
                    if (!force && earlier != null && earlier.continuesWith(row.section)) {
                        desktopContinuations.remove(cacheKey)
                    } else {
                        loadedSections[cacheKey] = row.section
                        val continuation = row.continuation
                        if (continuation != null) {
                            desktopContinuations[cacheKey] = continuation
                        } else {
                            desktopContinuations.remove(cacheKey)
                        }
                    }
                }
                if (result.isFailure) failedCatalogCount++
                if (firstErrorMessage == null) {
                    firstErrorMessage = result.exceptionOrNull()?.message
                }
                attemptedKeys += request.cacheKey
                finishedSincePublish++
                val heroSourcesResolved = attemptedKeys.containsAll(heroSourceKeys)
                val firstRowsReady = attemptedKeys.containsAll(firstRowKeys)
                cachedSections = loadedSections.toMap()
                lastErrorMessage = firstErrorMessage
                lastFailedCatalogCount = failedCatalogCount
                if (
                    (firstRowsReady && !firstRowsPublished) ||
                    (
                        firstRowsPublished &&
                            finishedSincePublish >= fetchBatchSize * HOME_CATALOG_PUBLISH_INTERVAL
                        ) ||
                    (firstRowsReady && heroSourcesResolved && !heroSourcesPublished)
                ) {
                    publishCurrentState(
                        isLoading = true,
                        requestKey = requestKey,
                        heroSourcesResolved = heroSourcesResolved,
                    )
                    heroSourcesPublished = heroSourcesResolved
                    firstRowsPublished = true
                    finishedSincePublish = 0
                }
            }

            if (activeRequestKey != requestKey) return@launch

            cachedSections = loadedSections.toMap()
            lastErrorMessage = firstErrorMessage
            lastFailedCatalogCount = failedCatalogCount
            activeRequestKey = null
            // A partial failure is not "loaded": the next refresh trigger
            // retries instead of presenting missing rows as final forever.
            loadedRequestKey = requestKey.takeIf { failedCatalogCount == 0 }
            publishCurrentState(
                isLoading = false,
                requestKey = requestKey,
            )
            scheduleSnapshotSave()
            ensureCollectionHeroFallback(
                addons = activeAddons,
                forceRefresh = force,
                refreshSources = true,
                requestKey = requestKey,
            )
            if (desktopContinuations.isNotEmpty()) {
                completeDesktopRows(
                    definitions = prioritizedRequests,
                    continuations = desktopContinuations,
                    requestKey = requestKey,
                    forceRefresh = force,
                )
            }
        }
    }

    fun applyCurrentSettings() {
        publishCurrentState(
            isLoading = _uiState.value.isLoading,
            requestKey = currentRequestKey,
        )
        ensureCollectionHeroFallback(
            addons = AddonRepository.uiState.value.addons.enabledAddons(),
            forceRefresh = false,
            refreshSources = false,
            requestKey = currentRequestKey,
        )
    }

    fun clear() {
        activeJob?.cancel()
        activeJob = null
        activeRequestKey = null
        loadedRequestKey = null
        currentRequestKey = null
        currentDefinitions = emptyList()
        cachedSections = emptyMap()
        cachedCollectionHeroItems = emptyList()
        collectionHeroJob?.cancel()
        collectionHeroJob = null
        collectionHeroRequestKey = null
        lastPublishedCatalogHeroEmpty = true
        lastErrorMessage = null
        lastFailedCatalogCount = 0
        lastPublishedEntries = emptyList()
        publishMemo = emptyMap()
        heroMemoSources = emptyList()
        heroMemoItems = null
        snapshotSaveJob?.cancel()
        snapshotSaveJob = null
        _uiState.value = HomeUiState()
        restoreSnapshot()
    }

    private fun restoreSnapshot() {
        val profileKey = HomeSnapshotStore.currentProfileKey() ?: return
        val generation = ++snapshotGeneration
        val preloaded = preloadedSnapshot?.takeIf { it.profileKey == profileKey }
        preloadedSnapshot = null
        if (preloaded != null) {
            applySnapshot(preloaded)
            return
        }
        scope.launch {
            val loaded = HomeSnapshotStore.load(profileKey) ?: return@launch
            if (generation != snapshotGeneration || cachedSections.isNotEmpty()) return@launch
            applySnapshot(loaded)
        }
    }

    private fun applySnapshot(snapshot: HomeSnapshot) {
        if (snapshot.sections.isEmpty() || cachedSections.isNotEmpty()) return
        // Snapshot targets are redacted on disk; re-resolve from the
        // definitions already known (publish re-resolves again, so a
        // definition arriving later still fills the target in).
        val definitionsByCacheKey = currentDefinitions.associateBy(HomeCatalogDefinition::cacheKey)
        val resolvedSections = snapshot.sections.map { (cacheKey, section) ->
            cacheKey to section.resolveSnapshotTarget(definitionsByCacheKey[cacheKey])
        }
        cachedSections = resolvedSections.toMap()
        _uiState.value = HomeUiState(
            isLoading = true,
            heroItems = snapshot.heroItems,
            sections = resolvedSections.map { (_, section) -> section },
        )
    }

    private fun scheduleSnapshotSave() {
        val profileKey = HomeSnapshotStore.currentProfileKey() ?: return
        val entries = lastPublishedEntries
        if (entries.isEmpty()) return
        val heroItems = _uiState.value.heroItems
        snapshotSaveJob?.cancel()
        snapshotSaveJob = scope.launch {
            delay(HOME_SNAPSHOT_SAVE_DELAY_MS)
            HomeSnapshotStore.save(
                profileKey = profileKey,
                savedAtMillis = Clock.System.now().toEpochMilliseconds(),
                sections = entries,
                heroItems = heroItems,
            )
        }
    }

    private fun publishCurrentState(
        isLoading: Boolean,
        requestKey: String?,
        heroSourcesResolved: Boolean = !isLoading,
        keepHeroItems: Boolean = false,
    ) {
        val snapshot = HomeCatalogSettingsRepository.snapshot()
        val preferences = snapshot.preferences
        val todayIsoDate = if (snapshot.hideUnreleasedContent) CurrentDateProvider.todayIsoDate() else null
        CustomPosterUrlRepository.ensureLoaded()
        val posterPattern = CustomPosterUrlRepository.patternForScreen(com.nuvio.app.core.poster.CustomPosterScreen.HOME)
        fun HomeCatalogSection.withReleaseFilter(): HomeCatalogSection =
            if (todayIsoDate == null) this else filterReleasedItems(todayIsoDate)
        fun HomeCatalogSection.withPosterOverlay(): HomeCatalogSection {
            val overlaid = items.reapplyCustomPosterUrls(posterPattern)
            // Identity when nothing changed (the blank-pattern default):
            // a fresh section copy per row per publish defeats Compose
            // skipping for every visible row on every catalog completion.
            return if (overlaid === items) this else copy(items = overlaid)
        }

        val nextPublishMemo = mutableMapOf<String, PublishMemoEntry>()
        val entries = currentDefinitions
            .sortedBy { definition -> preferences[definition.key]?.order ?: Int.MAX_VALUE }
            .mapNotNull { definition ->
                val preference = preferences[definition.key]
                if (preference?.enabled == false) return@mapNotNull null

                val source = cachedSections[definition.cacheKey] ?: return@mapNotNull null
                val customTitle = preference?.customTitle.orEmpty()
                val title = customTitle.ifBlank { definition.titleFor(snapshot.showCatalogType) }
                val memoized = publishMemo[definition.cacheKey]?.takeIf { entry ->
                    entry.source === source &&
                        entry.posterPattern == posterPattern &&
                        entry.todayIsoDate == todayIsoDate &&
                        entry.title == title &&
                        entry.addonName == definition.addonName
                }
                if (memoized != null) {
                    nextPublishMemo[definition.cacheKey] = memoized
                    return@mapNotNull definition.cacheKey to memoized.result
                }
                val section = source
                    .resolveSnapshotTarget(definition)
                    .withPosterOverlay()
                    .withReleaseFilter()
                if (section.items.isEmpty()) return@mapNotNull null
                val result = if (
                    section.title == title &&
                    section.subtitle == definition.addonName &&
                    section.addonName == definition.addonName
                ) {
                    section
                } else {
                    section.copy(
                        title = title,
                        // The addon name is not part of the cache key, so a rename shows up here.
                        subtitle = definition.addonName,
                        addonName = definition.addonName,
                    )
                }
                nextPublishMemo[definition.cacheKey] = PublishMemoEntry(
                    source = source,
                    posterPattern = posterPattern,
                    todayIsoDate = todayIsoDate,
                    title = title,
                    addonName = definition.addonName,
                    result = result,
                )
                definition.cacheKey to result
            }
        publishMemo = nextPublishMemo
        if (entries.isNotEmpty() || currentDefinitions.isNotEmpty()) {
            lastPublishedEntries = entries
        }
        val sections = entries.map { (_, section) -> section }

        if (snapshot.heroEnabled && !heroSourcesResolved) {
            val pendingState = HomeUiState(
                isLoading = isLoading,
                heroItems = _uiState.value.heroItems,
                sections = sections,
                errorMessage = if (sections.isEmpty()) lastErrorMessage else null,
                failedCatalogCount = lastFailedCatalogCount,
            )
            if (_uiState.value != pendingState) _uiState.value = pendingState
            return
        }

        val catalogHeroItems = if (snapshot.heroEnabled) {
            val heroSources = currentDefinitions
                .filter { definition -> preferences[definition.key]?.heroSourceEnabled != false }
                .mapNotNull { definition -> cachedSections[definition.cacheKey] }
            val memoizedHero = heroMemoItems?.takeIf {
                heroMemoRequestKey == requestKey &&
                    heroMemoPattern == posterPattern &&
                    heroMemoTodayIsoDate == todayIsoDate &&
                    heroMemoSources.size == heroSources.size &&
                    heroMemoSources.indices.all { index -> heroMemoSources[index] === heroSources[index] }
            }
            memoizedHero ?: run {
                val heroRandom = Random((requestKey?.hashCode() ?: 0).absoluteValue + 1)
                selectHomeHeroItems(
                    candidates = heroSources
                        .flatMap { section -> section.withPosterOverlay().withReleaseFilter().items },
                    random = heroRandom,
                    limit = HOME_HERO_ITEM_LIMIT,
                ).also { selected ->
                    heroMemoSources = heroSources
                    heroMemoPattern = posterPattern
                    heroMemoTodayIsoDate = todayIsoDate
                    heroMemoRequestKey = requestKey
                    heroMemoItems = selected
                }
            }
        } else {
            emptyList()
        }
        lastPublishedCatalogHeroEmpty = snapshot.heroEnabled && catalogHeroItems.isEmpty()
        val currentHeroItems = _uiState.value.heroItems
        val heroItems = when {
            !snapshot.heroEnabled -> emptyList()
            keepHeroItems && currentHeroItems.isNotEmpty() -> currentHeroItems
            else -> catalogHeroItems.ifEmpty { cachedCollectionHeroItems }
        }

        val nextState = HomeUiState(
            isLoading = isLoading,
            heroItems = heroItems,
            sections = sections,
            errorMessage = if (sections.isEmpty()) lastErrorMessage else null,
            failedCatalogCount = lastFailedCatalogCount,
        )
        if (_uiState.value != nextState) _uiState.value = nextState
    }

    private suspend fun HomeCatalogDefinition.toRow(forceRefresh: Boolean): LoadedHomeRow {
        serverConnectionId?.let { connectionId -> return LoadedHomeRow(toServerSection(connectionId)) }
        CustomPosterUrlRepository.ensureLoaded()
        val pattern = CustomPosterUrlRepository.patternForScreen(com.nuvio.app.core.poster.CustomPosterScreen.HOME)
        val performanceMode = PerformanceSettingsRepository.isEnabled
        val page = fetchCatalogPage(
            manifestUrl = manifestUrl,
            type = type,
            catalogId = catalogId,
            maxItems = if (isDesktop) {
                desktopHomeRowItemLimit(performanceMode)
            } else {
                HOME_CATALOG_PREVIEW_FETCH_LIMIT
            },
            forceRefresh = forceRefresh,
        )
        val items = if (pattern.isNotBlank()) page.items.withCustomPosterUrls(pattern) else page.items
        if (items.isEmpty()) {
            return LoadedHomeRow(HomeCatalogSection(
                key = key,
                title = defaultTitle,
                subtitle = addonName,
                addonName = addonName,
                target = CatalogTarget.Addon(
                    manifestUrl = manifestUrl,
                    contentType = type,
                    catalogId = catalogId,
                    supportsPagination = supportsPagination,
                ),
                items = emptyList(),
                availableItemCount = 0,
                hasMore = false,
            ))
        }

        val section = HomeCatalogSection(
            key = key,
            title = defaultTitle,
            subtitle = addonName,
            addonName = addonName,
            target = CatalogTarget.Addon(
                manifestUrl = manifestUrl,
                contentType = type,
                catalogId = catalogId,
                supportsPagination = supportsPagination,
            ),
            items = items,
            availableItemCount = page.rawItemCount,
            hasMore = supportsPagination && page.nextSkip != null,
        )
        return LoadedHomeRow(
            section = section,
            continuation = if (isDesktop) {
                desktopRowContinuation(
                    supportsPagination,
                    page,
                    items.size,
                    itemLimit = desktopHomeRowItemLimit(performanceMode),
                )
            } else {
                null
            },
        )
    }

    /** Fetches the pages of a desktop row after the ones already loaded, up to the row limit. */
    private suspend fun HomeCatalogDefinition.fetchDesktopRowRest(
        continuation: DesktopRowContinuation,
        loadedItemCount: Int,
        forceRefresh: Boolean,
    ): CatalogPage {
        val performanceMode = PerformanceSettingsRepository.isEnabled
        val itemLimit = desktopHomeRowItemLimit(performanceMode)
        val maxPages = desktopHomeRowMaxPages(performanceMode)
        var items = emptyList<MetaPreview>()
        var rawItemCount = 0
        var nextSkip: Int? = continuation.nextSkip
        var pagesFetched = continuation.pagesFetched
        while (
            nextSkip != null &&
            loadedItemCount + items.size < itemLimit &&
            pagesFetched < maxPages
        ) {
            val page = fetchCatalogPage(
                manifestUrl = manifestUrl,
                type = type,
                catalogId = catalogId,
                skip = nextSkip,
                maxItems = itemLimit - loadedItemCount - items.size,
                forceRefresh = forceRefresh,
            )
            items = mergeCatalogItems(items, page.items)
            rawItemCount += page.rawItemCount
            nextSkip = page.nextSkip
            pagesFetched++
        }
        return CatalogPage(
            items = items,
            rawItemCount = rawItemCount,
            nextSkip = nextSkip,
        )
    }

    /**
     * Completes desktop rows that were shown with their first page only, a batch at a time,
     * publishing after each batch. Stops when a newer home load has started.
     */
    private suspend fun completeDesktopRows(
        definitions: List<HomeCatalogDefinition>,
        continuations: Map<String, DesktopRowContinuation>,
        requestKey: String,
        forceRefresh: Boolean,
    ) = coroutineScope {
        val pending = definitions.mapNotNull { definition ->
            continuations[definition.cacheKey]?.let { continuation -> definition to continuation }
        }
        val completionBatchSize = homeCatalogFetchBatchSize(
            performanceMode = PerformanceSettingsRepository.isEnabled,
            playbackActive = PlaybackWorkGate.isPlaybackActive,
        )
        pending.chunked(completionBatchSize).forEach { batch ->
            if (currentRequestKey != requestKey) return@coroutineScope
            // Row completion is pure preload: in performance mode it waits
            // for playback to end instead of contending with 1080p decode.
            PlaybackWorkGate.awaitNonessentialWorkAllowed()
            if (currentRequestKey != requestKey) return@coroutineScope
            val pages = batch.map { (definition, continuation) ->
                async {
                    val loadedItemCount = cachedSections[definition.cacheKey]?.items?.size
                        ?: return@async null
                    try {
                        val page = definition.fetchDesktopRowRest(
                            continuation,
                            loadedItemCount,
                            forceRefresh,
                        )
                        Triple(definition.cacheKey, continuation, page)
                    } catch (error: Throwable) {
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        null
                    }
                }
            }.awaitAll().filterNotNull()
            if (currentRequestKey != requestKey) return@coroutineScope

            val pattern = CustomPosterUrlRepository.patternForScreen(
                com.nuvio.app.core.poster.CustomPosterScreen.HOME,
            )
            val updated = cachedSections.toMutableMap()
            var changed = false
            pages.forEach { (cacheKey, continuation, page) ->
                val section = updated[cacheKey] ?: return@forEach
                val laterItems = if (pattern.isNotBlank()) page.items.withCustomPosterUrls(pattern) else page.items
                val extended = section.extendedWith(
                    page.copy(items = laterItems),
                    continuation,
                    itemLimit = desktopHomeRowItemLimit(PerformanceSettingsRepository.isEnabled),
                )
                if (extended != section) {
                    updated[cacheKey] = extended
                    changed = true
                }
            }
            if (changed) {
                cachedSections = updated
                // The hero was picked when the home appeared; growing rows must not reshuffle it.
                publishCurrentState(isLoading = false, requestKey = requestKey, keepHeroItems = true)
            }
        }
    }

    private class LoadedHomeRow(
        val section: HomeCatalogSection,
        /** Set for desktop rows shown with their first page only. */
        val continuation: DesktopRowContinuation? = null,
    )

    private suspend fun HomeCatalogDefinition.toServerSection(connectionId: String): HomeCatalogSection {
        val target = CatalogTarget.Server(connectionId, catalogId, type)
        val page = ServerCatalog.page(target, skip = 0, limit = HOME_CATALOG_PREVIEW_FETCH_LIMIT)
        return HomeCatalogSection(
            key = key,
            title = defaultTitle,
            subtitle = addonName,
            addonName = addonName,
            target = target,
            items = page.items,
            availableItemCount = page.rawItemCount,
            hasMore = page.nextSkip != null,
        )
    }

    private fun ensureCollectionHeroFallback(
        addons: List<ManagedAddon>,
        forceRefresh: Boolean,
        refreshSources: Boolean,
        requestKey: String?,
    ) {
        if (!lastPublishedCatalogHeroEmpty) return
        val snapshot = HomeCatalogSettingsRepository.snapshot()
        if (!snapshot.heroEnabled) return
        val collections = enabledCollectionsForHero(snapshot)
        if (collections.isEmpty()) {
            cachedCollectionHeroItems = emptyList()
            collectionHeroRequestKey = null
            return
        }

        val nextRequestKey = collectionHeroRequestKey(
            collections = collections,
            addons = addons,
            snapshot = snapshot,
            requestKey = requestKey,
        )
        if (!refreshSources && collectionHeroRequestKey == nextRequestKey) return

        collectionHeroJob?.cancel()
        collectionHeroRequestKey = nextRequestKey
        cachedCollectionHeroItems = emptyList()
        publishCurrentState(
            isLoading = _uiState.value.isLoading,
            requestKey = requestKey,
        )

        collectionHeroJob = scope.launch {
            val sources = collectionHeroSources(collections)
            val sourceResults = sources.map { source ->
                async {
                    runCatching {
                        source.resolveCollectionHeroItems(
                            addons = addons,
                            forceRefresh = forceRefresh,
                        )
                    }.getOrDefault(emptyList())
                }
            }.awaitAll()
            val random = Random((nextRequestKey.hashCode()).absoluteValue + 7)
            cachedCollectionHeroItems = roundRobinCollectionHeroItems(sourceResults)
                .distinctBy { item -> item.stableKey() }
                .shuffled(random)
                .take(HOME_HERO_ITEM_LIMIT)
            publishCurrentState(
                isLoading = _uiState.value.isLoading,
                requestKey = requestKey,
            )
        }
    }

    private fun enabledCollectionsForHero(snapshot: HomeCatalogSettingsSnapshot): List<Collection> {
        val preferences = snapshot.preferences
        return CollectionRepository.collections.value
            .filter { collection ->
                collection.folders.isNotEmpty() &&
                    preferences["collection_${collection.id}"]?.enabled != false
            }
            .sortedBy { collection ->
                preferences["collection_${collection.id}"]?.order ?: Int.MAX_VALUE
            }
    }

    private fun collectionHeroSources(collections: List<Collection>): List<CollectionSource> =
        collections
            .flatMap { collection -> collection.folders }
            .flatMap { folder -> folder.resolvedSources }
            .take(HOME_COLLECTION_HERO_SOURCE_LIMIT)

    private suspend fun CollectionSource.resolveCollectionHeroItems(
        addons: List<ManagedAddon>,
        forceRefresh: Boolean,
    ): List<MetaPreview> {
        val page = when {
            isTmdb -> TmdbCollectionSourceResolver.resolve(source = this, page = 1)
            isTrakt -> TraktPublicListSourceResolver.resolve(source = this, page = 1)
            else -> {
                val catalogSource = addonCatalogSource() ?: return emptyList()
                val resolvedCatalog = addons.findCollectionCatalog(catalogSource) ?: return emptyList()
                fetchCatalogPage(
                    manifestUrl = resolvedCatalog.addon.manifestUrl,
                    type = catalogSource.type,
                    catalogId = catalogSource.catalogId,
                    genre = catalogSource.genre,
                    maxItems = HOME_COLLECTION_HERO_SOURCE_ITEM_LIMIT,
                    forceRefresh = forceRefresh,
                )
            }
        }
        val items = page.items
        return if (HomeCatalogSettingsRepository.snapshot().hideUnreleasedContent) {
            items.filterReleasedItems(CurrentDateProvider.todayIsoDate())
        } else {
            items
        }
    }

    private fun roundRobinCollectionHeroItems(sourceResults: List<List<MetaPreview>>): List<MetaPreview> {
        val iterators = sourceResults.filter { it.isNotEmpty() }.map { it.iterator() }
        if (iterators.isEmpty()) return emptyList()
        val merged = mutableListOf<MetaPreview>()
        var hasMore = true
        while (hasMore && merged.size < HOME_COLLECTION_HERO_SOURCE_LIMIT * HOME_COLLECTION_HERO_SOURCE_ITEM_LIMIT) {
            hasMore = false
            iterators.forEach { iterator ->
                if (iterator.hasNext()) {
                    merged.add(iterator.next())
                    hasMore = true
                }
            }
        }
        return merged
    }

    private fun collectionHeroRequestKey(
        collections: List<Collection>,
        addons: List<ManagedAddon>,
        snapshot: HomeCatalogSettingsSnapshot,
        requestKey: String?,
    ): String = buildString {
        append(requestKey.orEmpty())
        append("|hideUnreleased=")
        append(snapshot.hideUnreleasedContent)
        append("|collections=")
        collections.forEach { collection ->
            val preference = snapshot.preferences["collection_${collection.id}"]
            append(collection.id)
            append(":")
            append(preference?.order ?: Int.MAX_VALUE)
            append(":")
            collection.folders.forEach { folder ->
                append(folder.id)
                append("[")
                folder.resolvedSources.forEach { source ->
                    append(collectionSourceKey(source))
                    append(",")
                }
                append("]")
            }
            append(";")
        }
        append("|addons=")
        addons.forEach { addon ->
            append(addon.manifest?.id.orEmpty())
            append(":")
            append(addon.manifestUrl)
            append(":")
            append(addon.manifest?.catalogs?.size ?: 0)
            append(";")
        }
    }

    private fun collectionSourceKey(source: CollectionSource): String =
        source.catalogRouteKey()
}

private const val HOME_HERO_ITEM_LIMIT = 8
private const val HOME_COLLECTION_HERO_SOURCE_LIMIT = 6
private const val HOME_COLLECTION_HERO_SOURCE_ITEM_LIMIT = 8
private const val HOME_CATALOG_FETCH_BATCH_SIZE = 4
private const val HOME_CATALOG_FETCH_BATCH_SIZE_PERFORMANCE_MODE = 2
private const val HOME_CATALOG_FETCH_BATCH_SIZE_PLAYBACK = 2
private const val HOME_CATALOG_FETCH_BATCH_SIZE_PLAYBACK_PERFORMANCE_MODE = 1

/** Catalog fan-out bound; see the refresh call site for the rationale. */
internal fun homeCatalogFetchBatchSize(performanceMode: Boolean, playbackActive: Boolean): Int =
    when {
        playbackActive && performanceMode -> HOME_CATALOG_FETCH_BATCH_SIZE_PLAYBACK_PERFORMANCE_MODE
        playbackActive -> HOME_CATALOG_FETCH_BATCH_SIZE_PLAYBACK
        performanceMode -> HOME_CATALOG_FETCH_BATCH_SIZE_PERFORMANCE_MODE
        else -> HOME_CATALOG_FETCH_BATCH_SIZE
    }

/**
 * Picks up to [limit] distinct hero items without shuffling the whole
 * candidate pool (every hero-source row x up to a full desktop row) on
 * every publish. Small pools keep the exact shuffled behaviour; large
 * pools sample distinct indexes, which is O(limit) expected retries.
 */
internal fun selectHomeHeroItems(
    candidates: List<MetaPreview>,
    random: Random,
    limit: Int,
): List<MetaPreview> {
    if (limit <= 0 || candidates.isEmpty()) return emptyList()
    val distinct = candidates.distinctBy(MetaPreview::stableKey)
    if (distinct.size <= limit) return distinct.shuffled(random)
    if (distinct.size <= limit * 4) return distinct.shuffled(random).take(limit)
    val pickedIndexes = HashSet<Int>(limit * 2)
    val picked = ArrayList<MetaPreview>(limit)
    while (picked.size < limit) {
        val index = random.nextInt(distinct.size)
        if (pickedIndexes.add(index)) picked += distinct[index]
    }
    return picked
}
private const val HOME_CATALOG_PREVIEW_FETCH_LIMIT = 18
private const val HOME_CATALOG_PUBLISH_INTERVAL = 2
private const val HOME_SNAPSHOT_SAVE_DELAY_MS = 1_500L

private fun prioritizeDefinitions(
    definitions: List<HomeCatalogDefinition>,
    snapshot: HomeCatalogSettingsSnapshot,
): List<HomeCatalogDefinition> {
    val orderedDefinitions = definitions.sortedBy { definition ->
        snapshot.preferences[definition.key]?.order ?: Int.MAX_VALUE
    }
    val (priority, remainder) = orderedDefinitions.partition { definition ->
        val preference = snapshot.preferences[definition.key]
        if (preference == null) {
            true
        } else {
            preference.enabled || (snapshot.heroEnabled && preference.heroSourceEnabled)
        }
    }
    return priority + remainder
}

private class PublishMemoEntry(
    val source: HomeCatalogSection,
    val posterPattern: String,
    val todayIsoDate: String?,
    val title: String,
    val addonName: String,
    val result: HomeCatalogSection,
)
