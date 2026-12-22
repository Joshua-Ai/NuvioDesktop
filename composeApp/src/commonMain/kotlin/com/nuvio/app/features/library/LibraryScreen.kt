package com.nuvio.app.features.library

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import com.nuvio.app.core.ui.nuvioDesktopDragScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.ViewAgenda
import com.nuvio.app.core.ui.DisintegratingContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.ScreenActivityEffect
import com.nuvio.app.core.i18n.localizedByteUnit
import com.nuvio.app.core.network.NetworkCondition
import com.nuvio.app.core.network.NetworkStatusRepository
import com.nuvio.app.core.ui.DisintegrationRequest
import com.nuvio.app.core.ui.NuvioDropdownChip
import com.nuvio.app.core.ui.NuvioDropdownOption
import com.nuvio.app.core.ui.NuvioNetworkOfflineCard
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.NuvioShelfSection
import com.nuvio.app.core.ui.NuvioViewAllPillSize
import com.nuvio.app.core.ui.ScopedDisintegrationTracker
import com.nuvio.app.core.ui.SkeletonBlock
import com.nuvio.app.core.ui.nuvioConsumePointerEvents
import com.nuvio.app.core.ui.posterGridColumnCountForViewport
import com.nuvio.app.features.home.components.posterGridColumnCountForWidth
import com.nuvio.app.isDesktop
import com.nuvio.app.core.ui.rememberPosterCardStyleUiState
import com.nuvio.app.core.ui.shimmer
import com.nuvio.app.core.ui.LocalVerticalBarPadding
import com.nuvio.app.core.ui.nuvioHorizontalScrollBleed
import com.nuvio.app.features.cloud.CloudLibraryFile
import com.nuvio.app.features.cloud.CloudLibraryItem
import com.nuvio.app.features.cloud.CloudLibraryItemType
import com.nuvio.app.features.cloud.CloudLibraryRepository
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.features.cloud.CloudLibraryUiState
import com.nuvio.app.features.cloud.CloudLibraryViewSettings
import com.nuvio.app.features.cloud.CloudMetadataRepository
import com.nuvio.app.features.cloud.CloudTitleMeta
import com.nuvio.app.features.cloud.TorboxCloudConnectDialog
import com.nuvio.app.features.debrid.DebridProviders
import com.nuvio.app.features.downloads.DownloadDeleteConfirmation
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadsQueueDialog
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.DownloadsUiState
import com.nuvio.app.features.downloads.OpenDownloadsFolderButton
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.HomeEmptyStateCard
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.home.components.HomePosterCard
import com.nuvio.app.features.home.components.HomeSkeletonRow
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watching.application.WatchingState
import com.nuvio.app.core.poster.CustomPosterScreen
import com.nuvio.app.core.poster.CustomPosterUrlRepository
import com.nuvio.app.core.poster.withCustomPosterUrl
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
fun LibraryScreen(
    modifier: Modifier = Modifier,
    topChromePadding: Dp? = null,
    scrollToTopRequests: Flow<Unit> = emptyFlow(),
    onPosterClick: ((LibraryItem) -> Unit)? = null,
    onPosterLongClick: ((LibraryItem, LibrarySection) -> Unit)? = null,
    onSectionViewAllClick: ((LibrarySection, LibrarySortOption) -> Unit)? = null,
    onCloudFilePlay: ((CloudLibraryItem, CloudLibraryFile) -> Unit)? = null,
    onConnectCloudClick: (() -> Unit)? = null,
    onConnectTrackingClick: (() -> Unit)? = null,
    onCatalogClick: ((HomeCatalogSection) -> Unit)? = null,
    onPreviewClick: ((MetaPreview) -> Unit)? = null,
    onPreviewLongClick: ((MetaPreview) -> Unit)? = null,
    onDownloadsClick: (() -> Unit)? = null,
    onOpenDownload: ((DownloadItem) -> Unit)? = null,
    onCalendarClick: (() -> Unit)? = null,
    disintegrationRequest: DisintegrationRequest<String>? = null,
) {
    val uiState by remember {
        LibraryRepository.ensureLoadedAsync()
        LibraryRepository.uiState
    }.collectAsStateWithLifecycle()
    val libraryPosterPattern by remember {
        CustomPosterUrlRepository.ensureLoaded()
        CustomPosterUrlRepository.pattern
    }.collectAsStateWithLifecycle()
    val libraryPosterScreens by CustomPosterUrlRepository.enabledScreens.collectAsStateWithLifecycle()
    val effectivePosterPattern = remember(libraryPosterPattern, libraryPosterScreens) {
        if (CustomPosterScreen.LIBRARY in libraryPosterScreens) libraryPosterPattern else ""
    }
    val cloudSettings by remember {
        DebridSettingsRepository.ensureLoaded()
        DebridSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val watchedUiState by remember {
        WatchedRepository.ensureLoaded()
        WatchedRepository.uiState
    }.collectAsStateWithLifecycle()
    val fullyWatchedSeriesKeys by WatchedRepository.fullyWatchedSeriesKeys.collectAsStateWithLifecycle()
    val displaySettings by remember {
        LibraryDisplaySettingsRepository.ensureLoaded()
        LibraryDisplaySettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val networkStatusUiState by NetworkStatusRepository.uiState.collectAsStateWithLifecycle()
    var observedOfflineState by remember { mutableStateOf(false) }
    val serversUiState by remember {
        ServerRepository.ensureLoaded()
        ServerRepository.uiState
    }.collectAsStateWithLifecycle()
    val hasServers = serversUiState.connections.any { it.enabled }
    // Persisted in display settings (profile-scoped, config-transferable), as on Enhanced.
    val sourceMode = displaySettings.viewMode
        .takeUnless { it == LibraryViewMode.Servers && !hasServers }
        ?: LibraryViewMode.Saved
    // Cloud flows are only collected in the Cloud tab (same isolation as Downloaded
    // below), so background TMDB matching never recomposes Saved/Downloaded/Servers
    // on low-end hardware. StateFlows replay their current value on tab entry.
    val cloudUiState = if (sourceMode == LibraryViewMode.Cloud) {
        CloudLibraryRepository.uiState.collectAsStateWithLifecycle().value
    } else {
        CloudLibraryUiState()
    }
    val cloudTitleMetas = if (sourceMode == LibraryViewMode.Cloud) {
        CloudMetadataRepository.metas.collectAsStateWithLifecycle().value
    } else {
        emptyMap()
    }
    val cloudPosterMode = if (sourceMode == LibraryViewMode.Cloud) {
        CloudLibraryViewSettings.posterMode.collectAsStateWithLifecycle().value
    } else {
        true
    }
    val cloudGenreNames = if (sourceMode == LibraryViewMode.Cloud) {
        CloudMetadataRepository.genreNames.collectAsStateWithLifecycle().value
    } else {
        emptyMap()
    }
    // Only collected in the Downloaded tab, so download progress ticks never recompose
    // the Saved/Cloud/Servers library (perf on low-end hardware).
    val downloadsUiState = if (sourceMode == LibraryViewMode.Downloaded) {
        remember {
            DownloadsRepository.ensureLoaded()
            DownloadsRepository.uiState
        }.collectAsStateWithLifecycle().value
    } else {
        DownloadsUiState()
    }
    // Screen filter/search state is per-profile: keying rememberSaveable on
    // the profile stops profile A's cloud search/filters (and a provider id
    // B lacks) leaking into profile B.
    val profileState by ProfileRepository.state.collectAsStateWithLifecycle()
    val libraryProfileId = profileState.activeProfile?.profileIndex ?: ProfileRepository.activeProfileId
    var showActiveQueuedDialog by rememberSaveable { mutableStateOf(false) }
    var downloadPendingDeletionIds by remember { mutableStateOf<List<String>?>(null) }
    var serverShelvesRequest by remember { mutableStateOf(0) }
    // Keyed reset: re-entry, revision change, retry, or a profile switch
    // must show the skeleton, never the previous load's (or previous
    // profile's) shelves while the new load is in flight.
    var serverShelves by remember(
        libraryProfileId,
        serversUiState.revision,
        serverShelvesRequest,
        sourceMode,
    ) { mutableStateOf<List<LibraryServerShelf>?>(null) }
    var selectedProviderId by rememberSaveable(libraryProfileId) { mutableStateOf<String?>(null) }
    var cloudMediaTypeName by rememberSaveable(libraryProfileId) { mutableStateOf<String?>(null) }
    var cloudGenreId by rememberSaveable(libraryProfileId) { mutableStateOf<Int?>(null) }
    var cloudYear by rememberSaveable(libraryProfileId) { mutableStateOf<Int?>(null) }
    var cloudWatchedName by rememberSaveable(libraryProfileId) { mutableStateOf(LibraryWatchedFilter.ALL.name) }
    var cloudSearchQuery by rememberSaveable(libraryProfileId) { mutableStateOf("") }
    val cloudMetaFilter = remember(cloudMediaTypeName, cloudGenreId, cloudYear, cloudWatchedName) {
        CloudLibraryMetaFilter(
            mediaType = CloudMediaType.entries.firstOrNull { it.name == cloudMediaTypeName },
            genreId = cloudGenreId,
            year = cloudYear,
            watched = LibraryWatchedFilter.entries.firstOrNull { it.name == cloudWatchedName }
                ?: LibraryWatchedFilter.ALL,
        )
    }
    val cloudMetasByItem = remember(sourceMode, cloudUiState.items, cloudTitleMetas) {
        if (sourceMode == LibraryViewMode.Cloud) {
            cloudUiState.items.associate { item -> item.stableKey to item.titleMetas(cloudTitleMetas) }
        } else {
            emptyMap()
        }
    }
    val cloudIsWatched = remember(watchedUiState.watchedKeys, fullyWatchedSeriesKeys) {
        { meta: CloudTitleMeta ->
            if (meta.mediaType == CloudMediaType.Series) {
                WatchedRepository.isFullyWatchedSeries(meta.contentId, "series")
            } else {
                WatchedRepository.isWatched(meta.contentId, "movie")
            }
        }
    }
    // Memoized here because cloudLibraryContent is a LazyListScope extension and
    // cannot remember: provider/meta/search filtering over a multi-thousand-item
    // cloud library must not re-run on every recomposition (Go 2 typing jank).
    // Facets do not depend on the query, so they stay off the keystroke path.
    val cloudProviderItems = remember(sourceMode, cloudUiState.items, selectedProviderId) {
        if (sourceMode == LibraryViewMode.Cloud) {
            cloudUiState.items.filter { item -> selectedProviderId == null || item.providerId == selectedProviderId }
        } else {
            emptyList()
        }
    }
    // Watched state only affects facets/filtering when the watched filter is
    // active; otherwise a stable lambda keeps watched emissions from
    // invalidating both memos.
    val effectiveCloudIsWatched = remember(cloudMetaFilter.watched, cloudIsWatched) {
        if (cloudMetaFilter.watched == LibraryWatchedFilter.ALL) {
            { _: CloudTitleMeta -> false }
        } else {
            cloudIsWatched
        }
    }
    val cloudFacets = remember(cloudProviderItems, cloudMetasByItem, cloudMetaFilter, effectiveCloudIsWatched) {
        cloudLibraryFacets(cloudProviderItems, cloudMetasByItem, cloudMetaFilter, effectiveCloudIsWatched)
    }
    val cloudFilteredItems = remember(
        cloudProviderItems,
        cloudMetasByItem,
        cloudMetaFilter,
        effectiveCloudIsWatched,
        cloudSearchQuery,
    ) {
        val typeFilteredItems =
            cloudProviderItems.filterByMeta(cloudMetasByItem, cloudMetaFilter, effectiveCloudIsWatched)
        // Local filter over the already-loaded library. Matches the item name or any of its
        // file names, since the useful identifier is often in the filename, not the title.
        val trimmedQuery = cloudSearchQuery.trim()
        if (trimmedQuery.isEmpty()) {
            typeFilteredItems
        } else {
            typeFilteredItems.filter { item ->
                item.name.contains(trimmedQuery, ignoreCase = true) ||
                    item.files.any { file -> file.name.contains(trimmedQuery, ignoreCase = true) }
            }
        }
    }
    val cloudPosterEntries = remember(sourceMode, cloudPosterMode, cloudFilteredItems, cloudTitleMetas) {
        if (sourceMode == LibraryViewMode.Cloud && cloudPosterMode) {
            buildCloudPosterEntries(cloudFilteredItems, cloudTitleMetas)
        } else {
            emptyList()
        }
    }
    LaunchedEffect(sourceMode == LibraryViewMode.Cloud, cloudUiState.items, cloudTitleMetas.size) {
        if (sourceMode == LibraryViewMode.Cloud) {
            // Batched/cached TMDB matching (capped concurrency in
            // CloudMetadataRepository) so poster mode and the type/genre/
            // year/watched filters work in list mode too.
            CloudMetadataRepository.request(cloudUiState.items)
            CloudMetadataRepository.requestGenres(cloudUiState.items)
        }
    }
    var selectedCloudItemKey by rememberSaveable(libraryProfileId) { mutableStateOf<String?>(null) }
    var showTorboxConnectDialog by rememberSaveable { mutableStateOf(false) }
    val torboxConnected = cloudSettings.apiKeyFor(DebridProviders.TORBOX_ID).isNotBlank()
    var libraryGenre by rememberSaveable(libraryProfileId) { mutableStateOf<String?>(null) }
    var libraryYear by rememberSaveable(libraryProfileId) { mutableStateOf<String?>(null) }
    var libraryWatchedFilterName by rememberSaveable(libraryProfileId) {
        mutableStateOf(LibraryWatchedFilter.ALL.name)
    }
    val libraryWatchedFilter = remember(libraryWatchedFilterName) {
        runCatching { LibraryWatchedFilter.valueOf(libraryWatchedFilterName) }.getOrDefault(LibraryWatchedFilter.ALL)
    }
    val coroutineScope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    ScreenActivityEffect(listState) { screenActive ->
        if (!screenActive) listState.stopScroll()
    }
    val isRemoteSource = uiState.sourceMode != LibrarySourceMode.LOCAL
    val effectiveSortOption = effectiveLibrarySortOption(
        selected = displaySettings.sortOption,
        sourceMode = uiState.sourceMode,
    )
    val showsLibrarySections = sourceMode.showsLibrarySections
    // Sections only depend on which titles have downloads, not on progress bytes, so they
    // are not rebuilt on every progress tick in the Downloaded tab.
    // Structural signature, not just contentIds: a new episode of an
    // existing show or offline metadata arriving must rebuild sections,
    // while progress-byte ticks must not.
    val downloadedSignature = remember(downloadsUiState.items) {
        downloadsUiState.items.groupBy { it.contentId }.map { (contentId, downloads) ->
            listOf(
                contentId,
                downloads.size.toString(),
                downloads.maxOf { it.updatedAtEpochMs }.toString(),
                (DownloadsRepository.getOfflineMetadata(contentId) != null).toString(),
                downloads.first().title,
                downloads.first().poster.orEmpty(),
            ).joinToString("|")
        }
    }
    val currentModeSections = remember(sourceMode, uiState.sections, uiState.items, downloadedSignature) {
        if (sourceMode == LibraryViewMode.Downloaded) {
            buildDownloadedSections(
                savedSections = uiState.sections,
                savedItems = uiState.items,
                downloadItems = downloadsUiState.items,
                offlineMetadataFor = DownloadsRepository::getOfflineMetadata,
            )
        } else {
            uiState.sections
        }
    }
    // Grouped once per downloads change; badge lookups per visible poster are map reads,
    // with no per-item scanning or network work.
    val downloadsByContentId = remember(downloadsUiState.items) {
        downloadsUiState.items.groupBy { it.contentId }
    }
    val activeDownloadItemFor: ((LibraryItem) -> ActiveDownloadCard?)? =
        if (sourceMode == LibraryViewMode.Downloaded) {
            remember(downloadsByContentId) {
                { item: LibraryItem ->
                    activeDownloadShelfItem(item, downloadsByContentId[item.id].orEmpty())
                }
            }
        } else {
            null
        }
    val onActiveDownloadTogglePause: (ActiveDownloadCard) -> Unit = { activeItem ->
        val movie = activeItem.movieDownload
        if (movie != null) {
            DownloadsRepository.togglePause(movie.id)
        } else {
            DownloadsRepository.toggleShowPause(activeItem.contentId)
        }
    }
    val effectivePosterLongClick: ((LibraryItem, LibrarySection) -> Unit)? =
        if (sourceMode == LibraryViewMode.Downloaded) {
            { item, _ ->
                val matchingDownloads = downloadsByContentId[item.id].orEmpty()
                if (matchingDownloads.isNotEmpty()) {
                    downloadPendingDeletionIds = matchingDownloads.map { it.id }
                }
            }
        } else {
            onPosterLongClick
        }
    val orderListKeys = if (!showsLibrarySections) emptyList() else {
        if (displaySettings.layoutMode == LibraryLayoutMode.HORIZONTAL) currentModeSections.map { it.type }
        else listOfNotNull(currentModeSections.firstOrNull { it.type == displaySettings.selectedSectionKey }?.type
            ?: currentModeSections.firstOrNull()?.type)
    }
    val providerOrders = rememberLibraryProviderOrders(uiState.sourceMode, orderListKeys, effectiveSortOption)
    val visibleSortOption = if (providerOrders.failed) LibrarySortOption.DEFAULT else effectiveSortOption
    val sortedSections = remember(currentModeSections, displaySettings, uiState.sourceMode, sourceMode, providerOrders) {
        if (showsLibrarySections && displaySettings.layoutMode == LibraryLayoutMode.HORIZONTAL) {
            sortLibrarySections(
                sections = currentModeSections,
                selected = visibleSortOption,
                sourceMode = uiState.sourceMode,
                providerOrders = providerOrders.ranks,
            )
        } else {
            emptyList()
        }
    }
    val verticalProjection = remember(
        currentModeSections,
        uiState.sourceMode,
        libraryGenre,
        libraryYear,
        libraryWatchedFilter,
        watchedUiState.watchedKeys,
        fullyWatchedSeriesKeys,
        displaySettings,
        sourceMode,
        providerOrders,
    ) {
        if (showsLibrarySections && displaySettings.layoutMode == LibraryLayoutMode.VERTICAL) {
            buildLibraryVerticalProjection(
                sections = currentModeSections,
                sourceMode = uiState.sourceMode,
                selectedSectionKey = displaySettings.selectedSectionKey,
                selectedType = displaySettings.selectedType,
                sortOption = visibleSortOption,
                providerOrders = providerOrders.ranks,
                selectedGenre = libraryGenre,
                selectedYear = libraryYear,
                watchedFilter = libraryWatchedFilter,
                isWatched = { item ->
                    WatchingState.isPosterWatched(
                        watchedKeys = watchedUiState.watchedKeys,
                        item = item.toMetaPreview(),
                        fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                    )
                },
            )
        } else {
            LibraryVerticalProjection(
                availableSections = emptyList(),
                selectedSectionKey = null,
                availableTypes = emptyList(),
                selectedType = null,
                entries = emptyList(),
            )
        }
    }
    val retryLibraryLoad: () -> Unit = {
        NetworkStatusRepository.requestRefresh(force = true)
        coroutineScope.launch {
            LibraryRepository.pullFromServer(
                profileId = ProfileRepository.activeProfileId,
                refreshIntent = TrackingRefreshIntent.USER_INITIATED,
            )
        }
    }

    ScreenActivityEffect(networkStatusUiState.condition, isRemoteSource) { screenActive ->
        if (!screenActive) return@ScreenActivityEffect
        when (networkStatusUiState.condition) {
            NetworkCondition.NoInternet,
            NetworkCondition.ServersUnreachable,
            -> {
                observedOfflineState = true
            }

            NetworkCondition.Online -> {
                if (!observedOfflineState) return@ScreenActivityEffect
                observedOfflineState = false
                if (isRemoteSource) {
                    coroutineScope.launch {
                        LibraryRepository.pullFromServer(ProfileRepository.activeProfileId)
                    }
                }
            }

            NetworkCondition.Unknown,
            NetworkCondition.Checking,
            -> Unit
        }
    }

    ScreenActivityEffect(scrollToTopRequests) { screenActive ->
        if (!screenActive) return@ScreenActivityEffect
        scrollToTopRequests.collect {
            listState.animateScrollToItem(0)
        }
    }

    LaunchedEffect(sourceMode, serversUiState.revision, serverShelvesRequest, libraryProfileId) {
        if (sourceMode == LibraryViewMode.Servers) {
            serverShelves = loadServerShelves(onPartialShelves = { serverShelves = it })
        }
    }

    ScreenActivityEffect(sourceMode, cloudSettings.cloudLibraryEnabled, cloudSettings.providerApiKeys) { screenActive ->
        if (screenActive && sourceMode == LibraryViewMode.Cloud) {
            CloudLibraryRepository.ensureLoaded()
            selectedCloudItemKey = null
        }
    }

    val disintegration = remember { LibraryDisintegrationHolder() }
    val librarySectionsDisplay = if (
        showsLibrarySections &&
        displaySettings.layoutMode == LibraryLayoutMode.HORIZONTAL &&
        (uiState.isLoaded || sourceMode == LibraryViewMode.Downloaded) &&
        sortedSections.isNotEmpty()
    ) {
        disintegration.sync(
            sourceMode = uiState.sourceMode,
            sections = sortedSections,
            previewLimit = LIBRARY_SECTION_PREVIEW_LIMIT,
            request = disintegrationRequest,
        )
    } else {
        disintegration.reset()
        emptyList()
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        // Captured: stickyHeader's LazyItemScope shadows the BoxWithConstraints receiver.
        val libraryMaxWidth = maxWidth
        val posterCardStyle = rememberPosterCardStyleUiState()
        val gridColumns = remember(maxWidth, maxHeight, posterCardStyle.widthDp, isDesktop) {
            if (isDesktop) {
                posterGridColumnCountForViewport(maxWidth, maxHeight, posterCardStyle.widthDp)
            } else {
                posterGridColumnCountForWidth(maxWidth)
            }
        }

        val cloudPosterRows = remember(cloudPosterEntries, gridColumns) {
            cloudPosterEntries.chunked(gridColumns.coerceAtLeast(1))
        }

        NuvioScreen(
            modifier = Modifier.fillMaxSize(),
            horizontalPadding = 0.dp,
            topPadding = if (topChromePadding != null) 0.dp else null,
            listState = listState,
        ) {
            stickyHeader {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .nuvioHorizontalScrollBleed(LocalVerticalBarPadding.current),
                ) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(MaterialTheme.colorScheme.background)
                            .nuvioConsumePointerEvents(),
                    )
                    androidx.compose.foundation.layout.Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(LocalVerticalBarPadding.current),
                    ) {
                        NuvioScreenHeader(
                            title = if (sourceMode == LibraryViewMode.Downloaded) {
                                stringResource(Res.string.compose_settings_root_downloads_title)
                            } else if (sourceMode != LibraryViewMode.Saved) {
                                stringResource(Res.string.library_title)
                            } else {
                                when (uiState.sourceMode) {
                                    LibrarySourceMode.LOCAL -> stringResource(Res.string.library_title)
                                    LibrarySourceMode.TRAKT -> stringResource(Res.string.library_trakt_title)
                                    LibrarySourceMode.SIMKL -> stringResource(Res.string.library_simkl_title)
                                    LibrarySourceMode.MDBLIST -> stringResource(Res.string.library_mdblist_title)
                                    LibrarySourceMode.ANILIST -> stringResource(Res.string.library_anilist_title)
                                    LibrarySourceMode.WETRAKR -> stringResource(Res.string.library_wetrakr_title)
                                    LibrarySourceMode.PUBLICMETADB -> stringResource(Res.string.library_publicmetadb_title)
                                }
                            },
                            modifier = Modifier.padding(horizontal = 16.dp),
                            topPadding = topChromePadding,
                            actions = {
                                if (showsLibrarySections) {
                                    if (sourceMode == LibraryViewMode.Saved) {
                                        LibraryListManagementButton()
                                    }
                                    val targetLayout = if (displaySettings.layoutMode == LibraryLayoutMode.HORIZONTAL) {
                                        LibraryLayoutMode.VERTICAL
                                    } else {
                                        LibraryLayoutMode.HORIZONTAL
                                    }
                                    IconButton(
                                        onClick = {
                                            LibraryDisplaySettingsRepository.setLayoutMode(targetLayout)
                                        },
                                    ) {
                                        Crossfade(
                                            targetState = targetLayout,
                                            animationSpec = tween(durationMillis = 140),
                                            label = "libraryLayoutAction",
                                        ) { animatedTargetLayout ->
                                            Icon(
                                                imageVector = if (animatedTargetLayout == LibraryLayoutMode.VERTICAL) {
                                                    Icons.Rounded.GridView
                                                } else {
                                                    Icons.Rounded.ViewAgenda
                                                },
                                                contentDescription = if (animatedTargetLayout == LibraryLayoutMode.VERTICAL) {
                                                    stringResource(Res.string.library_layout_show_vertical)
                                                } else {
                                                    stringResource(Res.string.library_layout_show_horizontal)
                                                },
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                                if (sourceMode == LibraryViewMode.Downloaded) {
                                    OpenDownloadsFolderButton()
                                    if (downloadsUiState.activeItems.isNotEmpty()) {
                                        IconButton(
                                            onClick = { showActiveQueuedDialog = true },
                                            modifier = Modifier.size(40.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Schedule,
                                                contentDescription = stringResource(
                                                    Res.string.downloads_show_active_queued,
                                                ),
                                                modifier = Modifier.size(22.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                                if (onCalendarClick != null) {
                                    IconButton(onClick = onCalendarClick) {
                                        Icon(
                                            imageVector = Icons.Rounded.CalendarMonth,
                                            contentDescription = stringResource(Res.string.calendar_title),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                if (onDownloadsClick != null) {
                                    LibraryDownloadsButton(onClick = onDownloadsClick)
                                }
                            },
                        )
                        var savedSourcePickerVisible by remember { mutableStateOf(false) }
                        LibrarySourceSwitch(
                            selectedMode = sourceMode,
                            savedLabel = if (uiState.sourceMode == LibrarySourceMode.LOCAL) {
                                null
                            } else {
                                com.nuvio.app.features.settings.librarySourceModeLabel(uiState.sourceMode)
                            },
                            showServers = hasServers,
                            onModeSelected = { mode ->
                                if (mode == LibraryViewMode.Saved && sourceMode == LibraryViewMode.Saved) {
                                    // Re-tapping Saved opens the tracking source picker
                                    // (Local / Trakt / Simkl / MDBList / AniList / WeTrakr / PublicMetaDB).
                                    savedSourcePickerVisible = true
                                } else {
                                    LibraryDisplaySettingsRepository.setViewMode(mode)
                                }
                            },
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        if (savedSourcePickerVisible) {
                            LibrarySavedSourcePicker(
                                selectedSource = uiState.sourceMode,
                                isTablet = libraryMaxWidth >= 600.dp,
                                onConnectClick = onConnectTrackingClick,
                                onDismiss = { savedSourcePickerVisible = false },
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                }
            }

            if (sourceMode == LibraryViewMode.Cloud) {
                cloudLibraryContent(
                    uiState = cloudUiState,
                    posterMode = cloudPosterMode,
                    titleMetas = cloudTitleMetas,
                    gridColumns = gridColumns,
                    onOpenTitle = { preview -> onPreviewClick?.invoke(preview) },
                    onToggleViewMode = CloudLibraryViewSettings::toggle,
                    selectedProviderId = selectedProviderId,
                    metaFilter = cloudMetaFilter,
                    facets = cloudFacets,
                    filteredItems = cloudFilteredItems,
                    posterRows = cloudPosterRows,
                    genreNames = cloudGenreNames,
                    selectedCloudItemKey = selectedCloudItemKey,
                    searchQuery = cloudSearchQuery,
                    onSearchQueryChange = {
                        cloudSearchQuery = it
                        selectedCloudItemKey = null
                    },
                    onProviderSelected = {
                        selectedProviderId = it
                        selectedCloudItemKey = null
                    },
                    onMetaFilterChange = { filter ->
                        cloudMediaTypeName = filter.mediaType?.name
                        cloudGenreId = filter.genreId
                        cloudYear = filter.year
                        cloudWatchedName = filter.watched.name
                        selectedCloudItemKey = null
                    },
                    onItemSelected = { item ->
                        val playableFiles = item.playableFiles
                        when {
                            playableFiles.size == 1 -> onCloudFilePlay?.invoke(item, playableFiles.first())
                            playableFiles.size > 1 -> selectedCloudItemKey = item.stableKey
                        }
                    },
                    onFileSelected = { item, file -> onCloudFilePlay?.invoke(item, file) },
                    onBackToItems = { selectedCloudItemKey = null },
                    onRefresh = { CloudLibraryRepository.refresh() },
                    onConnectCloudClick = onConnectCloudClick,
                    onConnectTorboxApiKeyClick = if (torboxConnected) null else {
                        { showTorboxConnectDialog = true }
                    },
                )
            } else if (sourceMode == LibraryViewMode.Servers) {
                serverLibraryContent(
                    shelves = serverShelves,
                    watchedKeys = watchedUiState.watchedKeys,
                    fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                    onCatalogClick = onCatalogClick,
                    onPosterClick = onPreviewClick,
                    onPosterLongClick = onPreviewLongClick,
                    onRetry = { serverShelvesRequest++ },
                )
            } else {
                when {
                    sourceMode == LibraryViewMode.Saved &&
                        (!uiState.isLoaded || (uiState.isLoading && uiState.sections.isEmpty())) -> {
                        if (displaySettings.layoutMode == LibraryLayoutMode.VERTICAL) {
                            libraryVerticalSkeletonItems(gridColumns)
                        } else {
                            items(3) {
                                HomeSkeletonRow(
                                    horizontalPadding = 16.dp,
                                )
                            }
                        }
                    }

                    sourceMode == LibraryViewMode.Saved &&
                        !uiState.errorMessage.isNullOrBlank() && uiState.sections.isEmpty() -> {
                        item {
                            if (networkStatusUiState.isOfflineLike) {
                                NuvioNetworkOfflineCard(
                                    condition = networkStatusUiState.condition,
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    onRetry = retryLibraryLoad,
                                )
                            } else {
                                HomeEmptyStateCard(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    title = when (uiState.sourceMode) {
                                        LibrarySourceMode.LOCAL -> stringResource(Res.string.library_load_failed)
                                        LibrarySourceMode.TRAKT -> stringResource(Res.string.library_trakt_load_failed)
                                        LibrarySourceMode.SIMKL -> stringResource(Res.string.library_simkl_load_failed)
                                        LibrarySourceMode.MDBLIST -> stringResource(Res.string.library_mdblist_load_failed)
                                        LibrarySourceMode.ANILIST -> stringResource(Res.string.library_anilist_load_failed)
                                        LibrarySourceMode.WETRAKR -> stringResource(Res.string.library_wetrakr_load_failed)
                                        LibrarySourceMode.PUBLICMETADB -> stringResource(Res.string.library_publicmetadb_load_failed)
                                    },
                                    message = uiState.errorMessage.orEmpty(),
                                    actionLabel = stringResource(Res.string.action_retry),
                                    onActionClick = retryLibraryLoad,
                                )
                            }
                        }
                    }

                    currentModeSections.isEmpty() -> {
                        item {
                            HomeEmptyStateCard(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                title = if (sourceMode == LibraryViewMode.Downloaded) {
                                    stringResource(Res.string.downloads_empty_library_title)
                                } else when (uiState.sourceMode) {
                                    LibrarySourceMode.LOCAL -> stringResource(Res.string.library_empty_title)
                                    LibrarySourceMode.TRAKT -> stringResource(Res.string.library_trakt_empty_title)
                                    LibrarySourceMode.SIMKL -> stringResource(Res.string.library_simkl_empty_title)
                                    LibrarySourceMode.MDBLIST -> stringResource(Res.string.library_mdblist_empty_title)
                                    LibrarySourceMode.ANILIST -> stringResource(Res.string.library_anilist_empty_title)
                                    LibrarySourceMode.WETRAKR -> stringResource(Res.string.library_wetrakr_empty_title)
                                    LibrarySourceMode.PUBLICMETADB -> stringResource(Res.string.library_publicmetadb_empty_title)
                                },
                                message = if (sourceMode == LibraryViewMode.Downloaded) {
                                    stringResource(Res.string.downloads_empty_library_message)
                                } else when (uiState.sourceMode) {
                                    LibrarySourceMode.LOCAL -> stringResource(Res.string.library_empty_message)
                                    LibrarySourceMode.TRAKT -> stringResource(Res.string.library_trakt_empty_message)
                                    LibrarySourceMode.SIMKL -> stringResource(Res.string.library_simkl_empty_message)
                                    LibrarySourceMode.MDBLIST -> stringResource(Res.string.library_mdblist_empty_message)
                                    LibrarySourceMode.ANILIST -> stringResource(Res.string.library_anilist_empty_message)
                                    LibrarySourceMode.WETRAKR -> stringResource(Res.string.library_wetrakr_empty_message)
                                    LibrarySourceMode.PUBLICMETADB -> stringResource(Res.string.library_publicmetadb_empty_message)
                                },
                            )
                        }
                    }

                    else -> {
                        if (sourceMode == LibraryViewMode.Saved &&
                            !uiState.errorMessage.isNullOrBlank() && uiState.sections.isNotEmpty()
                        ) {
                            item(key = "library-saved-error-banner") {
                                HomeEmptyStateCard(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    title = stringResource(Res.string.library_load_failed),
                                    message = uiState.errorMessage.orEmpty(),
                                    actionLabel = stringResource(Res.string.action_retry),
                                    onActionClick = retryLibraryLoad,
                                )
                            }
                        }
                        item(
                            key = "library-saved-controls:$sourceMode:${uiState.sourceMode}:" +
                                "${displaySettings.layoutMode}:$effectiveSortOption",
                        ) {
                            LibrarySavedControls(
                                layoutMode = displaySettings.layoutMode,
                                sourceMode = uiState.sourceMode,
                                sortOption = effectiveSortOption,
                                verticalProjection = verticalProjection,
                                watchedFilter = libraryWatchedFilter,
                                onSectionSelected = LibraryDisplaySettingsRepository::setSelectedSection,
                                onTypeSelected = LibraryDisplaySettingsRepository::setSelectedType,
                                onGenreSelected = { genre -> libraryGenre = genre },
                                onYearSelected = { year -> libraryYear = year },
                                onWatchedFilterSelected = { filter -> libraryWatchedFilterName = filter.name },
                                onSortSelected = LibraryDisplaySettingsRepository::setSortOption,
                                modifier = libraryContentTransitionModifier()
                                    .padding(horizontal = 16.dp),
                            )
                        }
                        when (displaySettings.layoutMode) {
                            LibraryLayoutMode.HORIZONTAL -> librarySections(
                                displaySections = librarySectionsDisplay,
                                watchedKeys = watchedUiState.watchedKeys,
                                fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                                sortOption = effectiveSortOption,
                                posterPattern = effectivePosterPattern,
                                onPosterClick = onPosterClick,
                                onSectionViewAllClick = if (sourceMode == LibraryViewMode.Downloaded) {
                                    null
                                } else {
                                    onSectionViewAllClick
                                },
                                onPosterLongClick = effectivePosterLongClick,
                                onDisintegrated = disintegration::onExited,
                                activeDownloadItemFor = activeDownloadItemFor,
                                onActiveDownloadTogglePause = onActiveDownloadTogglePause,
                            )
                            LibraryLayoutMode.VERTICAL -> if (verticalProjection.entries.isEmpty()) {
                                // Filtered-to-empty: controls alone over a
                                // blank grid gave no explanation or way out.
                                item(key = "library-vertical-no-matches") {
                                    HomeEmptyStateCard(
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                        title = stringResource(Res.string.discover_empty_no_results_title),
                                        message = stringResource(Res.string.discover_empty_no_results_message),
                                        actionLabel = stringResource(Res.string.action_clear),
                                        onActionClick = {
                                            libraryGenre = null
                                            libraryYear = null
                                            libraryWatchedFilterName = LibraryWatchedFilter.ALL.name
                                            LibraryDisplaySettingsRepository.setSelectedType(null)
                                        },
                                    )
                                }
                            } else libraryVerticalContent(
                                projection = verticalProjection,
                                columns = gridColumns,
                                watchedKeys = watchedUiState.watchedKeys,
                                fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                                posterPattern = effectivePosterPattern,
                                onPosterClick = onPosterClick,
                                onPosterLongClick = effectivePosterLongClick,
                                activeDownloadItemFor = activeDownloadItemFor,
                                onActiveDownloadTogglePause = onActiveDownloadTogglePause,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showTorboxConnectDialog) {
        TorboxCloudConnectDialog(
            onDismiss = { showTorboxConnectDialog = false },
            onConnected = { selectedCloudItemKey = null },
        )
    }

    if (showActiveQueuedDialog) {
        DownloadsQueueDialog(
            onDismissRequest = { showActiveQueuedDialog = false },
            onOpenDownload = onOpenDownload,
        )
    }

    val pendingDeletionIds = downloadPendingDeletionIds
    if (!pendingDeletionIds.isNullOrEmpty()) {
        DownloadDeleteConfirmation(
            count = pendingDeletionIds.size,
            onConfirm = {
                DownloadsRepository.cancelDownloads(pendingDeletionIds)
                downloadPendingDeletionIds = null
            },
            onDismiss = { downloadPendingDeletionIds = null },
        )
    }

    CloudFixMatch.entry?.let { entry ->
        CloudFixMatchSheet(entry = entry, onDismiss = { CloudFixMatch.entry = null })
    }
}

private fun LazyListScope.cloudLibraryContent(
    uiState: CloudLibraryUiState,
    posterMode: Boolean,
    titleMetas: Map<String, CloudTitleMeta>,
    gridColumns: Int,
    onOpenTitle: (MetaPreview) -> Unit,
    onToggleViewMode: () -> Unit,
    selectedProviderId: String?,
    metaFilter: CloudLibraryMetaFilter,
    facets: CloudLibraryFacets,
    filteredItems: List<CloudLibraryItem>,
    posterRows: List<List<CloudPosterEntry>>,
    genreNames: Map<Int, String>,
    selectedCloudItemKey: String?,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onProviderSelected: (String?) -> Unit,
    onMetaFilterChange: (CloudLibraryMetaFilter) -> Unit,
    onItemSelected: (CloudLibraryItem) -> Unit,
    onFileSelected: (CloudLibraryItem, CloudLibraryFile) -> Unit,
    onBackToItems: () -> Unit,
    onRefresh: () -> Unit,
    onConnectCloudClick: (() -> Unit)?,
    onConnectTorboxApiKeyClick: (() -> Unit)? = null,
) {
    when {
        !uiState.isLoaded -> {
            cloudLibrarySkeletonItems()
        }

        !uiState.isEnabled -> {
            item {
                HomeEmptyStateCard(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    title = stringResource(Res.string.cloud_library_disabled_title),
                    message = stringResource(Res.string.cloud_library_disabled_message),
                    actionLabel = stringResource(Res.string.cloud_library_disabled_action),
                    onActionClick = onConnectCloudClick,
                )
            }
            cloudLibraryTorboxApiKeyConnectItem(onConnectTorboxApiKeyClick)
        }

        !uiState.hasConnectedProvider && uiState.isRefreshing -> {
            cloudLibrarySkeletonItems()
        }

        !uiState.hasConnectedProvider -> {
            item {
                HomeEmptyStateCard(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    title = stringResource(Res.string.cloud_library_connect_title),
                    message = stringResource(Res.string.cloud_library_connect_message),
                    actionLabel = stringResource(Res.string.cloud_library_connect_action),
                    onActionClick = onConnectCloudClick,
                )
            }
            cloudLibraryTorboxApiKeyConnectItem(onConnectTorboxApiKeyClick)
        }

        else -> {
            // Provider/meta/search filtering and facets are memoized by the caller
            // (see cloudFilteredItems/cloudFacets); this scope cannot remember.
            val hasActiveFilter = selectedProviderId != null || metaFilter.isActive || searchQuery.isNotBlank()
            val selectedItem = filteredItems.firstOrNull { it.stableKey == selectedCloudItemKey }

            if (selectedItem != null) {
                item {
                    CloudLibraryFilePicker(
                        item = selectedItem,
                        onBack = onBackToItems,
                        onFileSelected = { file -> onFileSelected(selectedItem, file) },
                    )
                }
            } else {
                item {
                    CloudLibraryToolbar(
                        uiState = uiState,
                        selectedProviderId = selectedProviderId,
                        metaFilter = metaFilter,
                        facets = facets,
                        genreNames = genreNames,
                        onProviderSelected = onProviderSelected,
                        onMetaFilterChange = onMetaFilterChange,
                        onRefresh = onRefresh,
                        posterMode = posterMode,
                        onToggleViewMode = onToggleViewMode,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }

                item(key = "cloud-library-search") {
                    CloudLibrarySearchField(
                        query = searchQuery,
                        onQueryChange = onSearchQueryChange,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }

                val visibleProviderStates = uiState.providers.filter { providerState ->
                    selectedProviderId == null || providerState.providerId == selectedProviderId
                }
                val failedProviderStates = visibleProviderStates.filter { providerState ->
                    !providerState.errorMessage.isNullOrBlank() && providerState.items.isEmpty()
                }
                failedProviderStates.forEach { providerState ->
                    item(key = "cloud-error-${providerState.providerId}") {
                        HomeEmptyStateCard(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            title = stringResource(Res.string.cloud_library_load_failed, providerState.providerName),
                            message = providerState.errorMessage.orEmpty(),
                            actionLabel = stringResource(Res.string.action_retry),
                            onActionClick = onRefresh,
                        )
                    }
                }

                // Partial results (e.g. WebDAV crawl caps): non-blocking
                // banner above the items that did load. Previously this
                // warning rode in errorMessage and was never rendered
                // when items existed.
                visibleProviderStates
                    .filter { providerState -> !providerState.warningMessage.isNullOrBlank() }
                    .forEach { providerState ->
                        item(key = "cloud-warning-${providerState.providerId}") {
                            HomeEmptyStateCard(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                title = stringResource(
                                    Res.string.cloud_library_partial_title,
                                    providerState.providerName,
                                ),
                                message = providerState.warningMessage.orEmpty(),
                                actionLabel = stringResource(Res.string.action_retry),
                                onActionClick = onRefresh,
                            )
                        }
                    }

                if (uiState.isRefreshing && filteredItems.isEmpty()) {
                    cloudLibrarySkeletonItems()
                } else if (filteredItems.isEmpty() && failedProviderStates.isEmpty()) {
                    item {
                        HomeEmptyStateCard(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            title = stringResource(
                                if (hasActiveFilter) {
                                    Res.string.cloud_library_no_matches_title
                                } else {
                                    Res.string.cloud_library_empty_title
                                },
                            ),
                            message = stringResource(
                                if (hasActiveFilter) {
                                    Res.string.cloud_library_no_matches_message
                                } else {
                                    Res.string.cloud_library_empty_message
                                },
                            ),
                            actionLabel = if (hasActiveFilter) null else stringResource(Res.string.action_retry),
                            onActionClick = if (hasActiveFilter) null else onRefresh,
                        )
                    }
                } else if (posterMode) {
                    cloudPosterGrid(
                        rows = posterRows,
                        columns = gridColumns,
                        onOpenTitle = onOpenTitle,
                        onOpenItem = onItemSelected,
                    )
                } else {
                    items(
                        items = filteredItems,
                        key = { item -> item.stableKey },
                    ) { item ->
                        CloudLibraryRow(
                            item = item,
                            onClick = { onItemSelected(item) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudLibrarySearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        placeholder = { Text(stringResource(Res.string.cloud_library_search_label)) },
        leadingIcon = {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
            )
        },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(Res.string.compose_search_clear),
                    )
                }
            }
        },
    )
}

private fun LazyListScope.cloudLibraryTorboxApiKeyConnectItem(
    onClick: (() -> Unit)?,
) {
    if (onClick == null) return
    item(key = "cloud-library-connect-torbox-api-key") {
        DialogButton(
            text = stringResource(Res.string.cloud_library_connect_torbox_api_key),
            onClick = onClick,
            modifier = Modifier
                .padding(start = 16.dp, end = 16.dp, top = 12.dp)
                .fillMaxWidth(),
            style = DialogButtonStyle.Secondary,
        )
    }
}

private fun LazyListScope.cloudLibrarySkeletonItems() {
    item(key = "cloud-library-skeleton-toolbar") {
        CloudLibrarySkeletonToolbar(
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
    items(3) {
        CloudLibrarySkeletonRow()
    }
}

@Composable
private fun LibrarySourceSwitch(
    selectedMode: LibraryViewMode,
    savedLabel: String? = null,
    showServers: Boolean,
    onModeSelected: (LibraryViewMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LibraryChip(
            label = savedLabel ?: stringResource(Res.string.library_source_saved),
            selected = selectedMode == LibraryViewMode.Saved,
            onClick = { onModeSelected(LibraryViewMode.Saved) },
        )
        LibraryChip(
            label = stringResource(Res.string.library_source_downloaded),
            selected = selectedMode == LibraryViewMode.Downloaded,
            onClick = { onModeSelected(LibraryViewMode.Downloaded) },
        )
        LibraryChip(
            label = stringResource(Res.string.library_source_cloud),
            selected = selectedMode == LibraryViewMode.Cloud,
            onClick = { onModeSelected(LibraryViewMode.Cloud) },
        )
        if (showServers) {
            LibraryChip(
                label = stringResource(Res.string.library_source_servers),
                selected = selectedMode == LibraryViewMode.Servers,
                onClick = { onModeSelected(LibraryViewMode.Servers) },
            )
        }
    }
}

@Composable
private fun CloudLibraryToolbar(
    uiState: CloudLibraryUiState,
    selectedProviderId: String?,
    metaFilter: CloudLibraryMetaFilter,
    facets: CloudLibraryFacets,
    genreNames: Map<Int, String>,
    onProviderSelected: (String?) -> Unit,
    onMetaFilterChange: (CloudLibraryMetaFilter) -> Unit,
    onRefresh: () -> Unit,
    posterMode: Boolean,
    onToggleViewMode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val providerOptions = buildList {
        add(NuvioDropdownOption(key = "", label = stringResource(Res.string.cloud_library_provider_all)))
        addAll(
            uiState.providers.map { provider ->
                NuvioDropdownOption(
                    key = provider.providerId,
                    label = provider.providerName,
                )
            },
        )
    }
    val selectedProviderName = uiState.providers
        .firstOrNull { provider -> provider.providerId == selectedProviderId }
        ?.providerName
        ?: stringResource(Res.string.cloud_library_provider_all)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val filterScrollState = rememberScrollState()
            Row(
                modifier = Modifier
                    .weight(1f)
                    .nuvioDesktopDragScroll(filterScrollState)
                    .horizontalScroll(filterScrollState),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NuvioDropdownChip(
                    title = stringResource(Res.string.cloud_library_select_provider),
                    label = selectedProviderName,
                    selectedKey = selectedProviderId.orEmpty(),
                    options = providerOptions,
                    enabled = providerOptions.size > 1,
                    onSelected = { option ->
                        onProviderSelected(option.key.ifBlank { null })
                    },
                )
                CloudLibraryMetaFilterChips(
                    filter = metaFilter,
                    facets = facets,
                    genreNames = genreNames,
                    onFilterChange = onMetaFilterChange,
                )
            }
            IconButton(onClick = onToggleViewMode) {
                Icon(
                    imageVector = if (posterMode) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                    contentDescription = stringResource(
                        if (posterMode) Res.string.cloud_library_view_list else Res.string.cloud_library_view_posters,
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onRefresh) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = stringResource(Res.string.cloud_library_refresh),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun LibraryChip(
    label: String,
    selected: Boolean,
    loading: Boolean = false,
    error: Boolean = false,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = if (selected) colorScheme.primaryContainer else colorScheme.surfaceContainerLow,
        border = if (selected) BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.45f)) else null,
    ) {
        Text(
            text = label,
            modifier = Modifier
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .shimmer(loading),
            style = MaterialTheme.typography.labelMedium,
            color = when {
                error -> colorScheme.error
                selected -> colorScheme.onPrimaryContainer
                else -> colorScheme.onSurfaceVariant
            },
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CloudLibraryRow(
    item: CloudLibraryItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val playableCount = item.playableFiles.size
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clickable(enabled = playableCount > 0, onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = cloudLibrarySubtitle(item),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = cloudLibraryStatusLine(item),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (playableCount > 0) {
                    IconButton(onClick = onClick) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(Res.string.action_play),
                        )
                    }
                }
            }
            item.progressFraction?.takeIf { it in 0f..0.999f }?.let { progress ->
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CloudLibraryFilePicker(
    item: CloudLibraryItem,
    onBack: () -> Unit,
    onFileSelected: (CloudLibraryFile) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(Res.string.action_back),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(Res.string.cloud_library_file_picker_title),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            val files = item.playableFiles
            if (files.isEmpty()) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.cloud_library_no_files_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(Res.string.cloud_library_no_files_message),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                files.forEach { file ->
                    CloudLibraryFileRow(
                        file = file,
                        onClick = { onFileSelected(file) },
                    )
                }
            }
        }
    }
}

@Composable
private fun CloudLibraryFileRow(
    file: CloudLibraryFile,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.58f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(18.dp),
                    imageVector = Icons.AutoMirrored.Filled.InsertDriveFile,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    modifier = Modifier.weight(1f),
                    text = file.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = file.sizeBytes?.let { size -> formatCloudBytes(size) }.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = stringResource(Res.string.cloud_library_play_file),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun cloudLibrarySubtitle(item: CloudLibraryItem): String {
    val fileLine = when (val playableCount = item.playableFiles.size) {
        0 -> stringResource(Res.string.cloud_library_no_playable_files)
        1 -> item.playableFiles.first().name
        else -> stringResource(Res.string.cloud_library_playable_file_count, playableCount)
    }
    return listOf(item.providerName, cloudLibraryTypeLabel(item.type), fileLine).joinToString(" • ")
}

@Composable
private fun cloudLibraryStatusLine(item: CloudLibraryItem): String {
    val fallback = if (item.playableFiles.isEmpty()) {
        stringResource(Res.string.cloud_library_no_playable_files)
    } else {
        stringResource(Res.string.cloud_library_status_ready)
    }
    return listOfNotNull(
        item.status?.toDisplayStatus(),
        item.sizeBytes?.let(::formatCloudBytes),
        item.progressFraction?.let { "${(it * 100f).toInt()}%" },
    ).joinToString(" • ").ifBlank { fallback }
}

@Composable
private fun cloudLibraryTypeLabel(type: CloudLibraryItemType): String =
    when (type) {
        CloudLibraryItemType.Torrent -> stringResource(Res.string.cloud_library_type_torrents)
        CloudLibraryItemType.Usenet -> stringResource(Res.string.cloud_library_type_usenet)
        CloudLibraryItemType.WebDownload -> stringResource(Res.string.cloud_library_type_web)
        CloudLibraryItemType.File -> stringResource(Res.string.cloud_library_type_files)
    }

private fun formatCloudBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 ${localizedByteUnit("B")}"
    val kib = 1024.0
    val mib = kib * 1024.0
    val gib = mib * 1024.0
    val value = bytes.toDouble()
    return when {
        value >= gib -> "${((value / gib) * 10.0).toInt() / 10.0} ${localizedByteUnit("GB")}"
        value >= mib -> "${((value / mib) * 10.0).toInt() / 10.0} ${localizedByteUnit("MB")}"
        value >= kib -> "${((value / kib) * 10.0).toInt() / 10.0} ${localizedByteUnit("KB")}"
        else -> "$bytes ${localizedByteUnit("B")}"
    }
}

private fun String.toDisplayStatus(): String =
    replace('_', ' ')
        .lowercase()
        .replaceFirstChar { it.titlecase() }

@Composable
private fun CloudLibrarySkeletonToolbar(
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SkeletonBlock(width = 112.dp, height = 36.dp, cornerRadius = 12.dp)
            SkeletonBlock(width = 92.dp, height = 36.dp, cornerRadius = 12.dp)
        }
    }
}

@Composable
private fun CloudLibrarySkeletonRow(
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SkeletonBlock(
                        modifier = Modifier.fillMaxWidth(0.74f),
                        height = 18.dp,
                        cornerRadius = 6.dp,
                    )
                    SkeletonBlock(
                        modifier = Modifier.fillMaxWidth(0.9f),
                        height = 14.dp,
                        cornerRadius = 6.dp,
                    )
                    SkeletonBlock(
                        modifier = Modifier.fillMaxWidth(0.52f),
                        height = 12.dp,
                        cornerRadius = 6.dp,
                    )
                }
                SkeletonBlock(width = 48.dp, height = 48.dp, cornerRadius = 24.dp)
            }
        }
    }
}

private fun LazyListScope.librarySections(
    displaySections: List<LibraryDisplaySection>,
    watchedKeys: Set<String>,
    fullyWatchedSeriesKeys: Set<String>,
    sortOption: LibrarySortOption,
    posterPattern: String,
    onPosterClick: ((LibraryItem) -> Unit)?,
    onSectionViewAllClick: ((LibrarySection, LibrarySortOption) -> Unit)?,
    onPosterLongClick: ((LibraryItem, LibrarySection) -> Unit)?,
    onDisintegrated: (String) -> Unit,
    activeDownloadItemFor: ((LibraryItem) -> ActiveDownloadCard?)? = null,
    onActiveDownloadTogglePause: ((ActiveDownloadCard) -> Unit)? = null,
) {
    items(
        items = displaySections,
        key = { section -> "library-horizontal:${section.type}" },
    ) { section ->
        NuvioShelfSection(
            title = localizedLibrarySectionTitle(section.type, section.displayTitle),
            entries = section.previewEntries,
            modifier = libraryContentTransitionModifier(),
            headerHorizontalPadding = 16.dp,
            rowContentPadding = PaddingValues(horizontal = 16.dp),
            onViewAllClick = section.source
                ?.takeIf { it.items.size > LIBRARY_SECTION_PREVIEW_LIMIT }
                ?.let { source -> onSectionViewAllClick?.let { { it(source, sortOption) } } },
            viewAllPillSize = NuvioViewAllPillSize.Compact,
            key = { entry -> entry.globalKey },
            animatePlacement = true,
        ) { entry ->
            val item = entry.item
            val posterItem = remember(item, posterPattern) {
                item.toMetaPreview().let {
                    if (posterPattern.isNotBlank()) it.withCustomPosterUrl(posterPattern) else it
                }
            }
            val entrySource = entry.section
            val activeDownload = activeDownloadItemFor?.invoke(item)
            DisintegratingContainer(
                disintegrating = entry.exiting,
                onDisintegrated = { onDisintegrated(entry.globalKey) },
            ) {
              if (activeDownload != null) {
                ActiveDownloadPosterCard(
                    item = activeDownload,
                    posterPattern = posterPattern,
                    onClick = { if (!entry.exiting) onPosterClick?.invoke(item) },
                    onTogglePause = onActiveDownloadTogglePause?.let { callback ->
                        { callback(activeDownload) }
                    },
                )
              } else {
                HomePosterCard(
                    item = posterItem,
                    isWatched = WatchingState.isPosterWatched(
                        watchedKeys = watchedKeys,
                        item = posterItem,
                        fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                    ),
                    isInLibrary = false,
                    onClick = if (entry.exiting) null else onPosterClick?.let { { it(item) } },
                    onLongClick = if (entry.exiting || entrySource == null) {
                        null
                    } else {
                        onPosterLongClick?.let { { it(item, entrySource) } }
                    },
                )
              }
            }
        }
    }
}

private const val LIBRARY_SECTION_PREVIEW_LIMIT = 18

private data class LibraryDisplayEntry(
    val globalKey: String,
    val item: LibraryItem,
    val section: LibrarySection?,
    val exiting: Boolean,
)

private data class LibraryDisplaySection(
    val source: LibrarySection?,
    val type: String,
    val displayTitle: String,
    val previewEntries: List<LibraryDisplayEntry>,
)

private class LibraryExitingEntry(
    val item: LibraryItem,
    val sectionType: String,
    val sectionTitle: String,
    val index: Int,
)

private class LibraryDisintegrationHolder {
    private val tracker = ScopedDisintegrationTracker<LibrarySourceMode, String, LibraryExitingEntry> { entry ->
        librarySectionItemKey(entry.sectionType, entry.item)
    }

    fun onExited(globalKey: String) {
        tracker.onDisintegrated(globalKey)
    }

    fun reset() {
        tracker.reset()
    }

    fun sync(
        sourceMode: LibrarySourceMode,
        sections: List<LibrarySection>,
        previewLimit: Int,
        request: DisintegrationRequest<String>?,
    ): List<LibraryDisplaySection> {
        val current = ArrayList<LibraryExitingEntry>()
        sections.forEach { section ->
            section.items.take(previewLimit).forEachIndexed { index, item ->
                current += LibraryExitingEntry(item, section.type, section.displayTitle, index)
            }
        }
        val exitingBySection = tracker.sync(sourceMode, current, request)
            .asSequence()
            .filter { entry -> entry.exiting }
            .map { entry -> entry.item }
            .groupBy { entry -> entry.sectionType }
        val seenTypes = HashSet<String>(sections.size)
        val result = ArrayList<LibraryDisplaySection>(sections.size + 1)

        for (section in sections) {
            seenTypes += section.type
            val entries = ArrayList<LibraryDisplayEntry>(previewLimit + 1)
            section.items.take(previewLimit).forEach { item ->
                entries += LibraryDisplayEntry(
                    globalKey = librarySectionItemKey(section.type, item),
                    item = item,
                    section = section,
                    exiting = false,
                )
            }
            exitingBySection[section.type]?.sortedBy { it.index }?.forEach { ex ->
                val key = librarySectionItemKey(section.type, ex.item)
                if (entries.none { it.globalKey == key }) {
                    entries.add(
                        ex.index.coerceIn(0, entries.size),
                        LibraryDisplayEntry(key, ex.item, section, exiting = true),
                    )
                }
            }
            result += LibraryDisplaySection(section, section.type, section.displayTitle, entries)
        }

        for ((type, list) in exitingBySection) {
            if (type in seenTypes) continue
            val sorted = list.sortedBy { it.index }
            val entries = sorted.map { ex ->
                LibraryDisplayEntry(librarySectionItemKey(type, ex.item), ex.item, section = null, exiting = true)
            }
            result += LibraryDisplaySection(null, type, sorted.first().sectionTitle, entries)
        }

        return result
    }
}
