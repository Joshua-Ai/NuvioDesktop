package com.nuvio.app.features.collection

import co.touchlab.kermit.Logger
import com.nuvio.app.features.home.PosterShape
import com.nuvio.app.features.trakt.TraktPublicListSearchResult
import com.nuvio.app.features.trakt.TraktPublicListSourceResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.collections_editor_media_movies_suffix
import nuvio.composeapp.generated.resources.collections_editor_media_series_suffix
import nuvio.composeapp.generated.resources.collections_editor_resolved_trakt_list
import nuvio.composeapp.generated.resources.collections_editor_tmdb_collection_title_format
import nuvio.composeapp.generated.resources.collections_editor_tmdb_director_title_format
import nuvio.composeapp.generated.resources.collections_editor_tmdb_discover
import nuvio.composeapp.generated.resources.collections_editor_tmdb_invalid_id_error
import nuvio.composeapp.generated.resources.collections_editor_tmdb_list_title_format
import nuvio.composeapp.generated.resources.collections_editor_tmdb_load_error
import nuvio.composeapp.generated.resources.collections_editor_tmdb_network_title_format
import nuvio.composeapp.generated.resources.collections_editor_tmdb_person_title_format
import nuvio.composeapp.generated.resources.collections_editor_tmdb_production_title_format
import nuvio.composeapp.generated.resources.collections_editor_trakt_id_url_required
import nuvio.composeapp.generated.resources.collections_editor_trakt_input_required
import nuvio.composeapp.generated.resources.collections_editor_trakt_list_title_format
import nuvio.composeapp.generated.resources.collections_editor_trakt_load_error
import nuvio.composeapp.generated.resources.collections_editor_trakt_no_lists_found
import org.jetbrains.compose.resources.getString
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

data class CollectionEditorUiState(
    val isNew: Boolean = true,
    val collectionId: String = "",
    val title: String = "",
    val backdropImageUrl: String = "",
    val pinToTop: Boolean = false,
    val viewMode: FolderViewMode = FolderViewMode.TABBED_GRID,
    val showAllTab: Boolean = true,
    val folders: List<CollectionFolder> = emptyList(),
    val isLoading: Boolean = true,
    val availableCatalogs: List<AvailableCatalog> = emptyList(),
    val editingFolder: CollectionFolder? = null,
    val showFolderEditor: Boolean = false,
    val showCatalogPicker: Boolean = false,
    val showTmdbSourcePicker: Boolean = false,
    val showTraktSourcePicker: Boolean = false,
    val editingTraktSourceIndex: Int? = null,
    val genrePickerSourceIndex: Int? = null,
    val tmdbBuilderMode: TmdbBuilderMode = TmdbBuilderMode.PRESETS,
    val tmdbInput: String = "",
    val tmdbTitleInput: String = "",
    val tmdbMediaType: TmdbCollectionMediaType = TmdbCollectionMediaType.MOVIE,
    val tmdbMediaBoth: Boolean = false,
    val tmdbSortBy: String = TmdbCollectionSort.POPULAR_DESC.value,
    val tmdbFilters: TmdbCollectionFilters = TmdbCollectionFilters(),
    val tmdbCompanyResults: List<TmdbCompanySearchResult> = emptyList(),
    val tmdbCollectionResults: List<TmdbCollectionSearchResult> = emptyList(),
    val tmdbSearchError: String? = null,
    val traktInput: String = "",
    val traktTitleInput: String = "",
    val traktMediaType: TmdbCollectionMediaType = TmdbCollectionMediaType.MOVIE,
    val traktMediaBoth: Boolean = true,
    val traktSortBy: String = TraktListSort.RANK.value,
    val traktSortHow: String = TraktSortHow.ASC.value,
    val traktSearchResults: List<TraktPublicListSearchResult> = emptyList(),
    val traktTrendingResults: List<TraktPublicListSearchResult> = emptyList(),
    val traktPopularResults: List<TraktPublicListSearchResult> = emptyList(),
    val traktSearchError: String? = null,
    val sourcePickerCompletionGeneration: Long = 0L,
)

enum class TmdbBuilderMode {
    PRESETS,
    LIST,
    PRODUCTION,
    NETWORK,
    COLLECTION,
    PERSON,
    DIRECTOR,
    DISCOVER,
}

object CollectionEditorRepository {
    private val log = Logger.withTag("CollectionEditorRepository")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _uiState = MutableStateFlow(CollectionEditorUiState())
    val uiState: StateFlow<CollectionEditorUiState> = _uiState.asStateFlow()

    // Async discipline: every search/add captures the generation and
    // editing-folder id at launch; initialize/clear/folder switch/
    // picker hide bump it and cancel in-flight jobs, so a slow result
    // can never land in a different folder/collection or dismiss a
    // different picker's page.
    private var generation = 0L
    private var searchJob: Job? = null
    private var addJob: Job? = null
    private var featuredJob: Job? = null

    private fun invalidateAsyncWork() {
        generation++
        searchJob?.cancel()
        addJob?.cancel()
        featuredJob?.cancel()
        searchJob = null
        addJob = null
        featuredJob = null
    }

    private fun isCurrent(capturedGeneration: Long, folderId: String?): Boolean =
        capturedGeneration == generation &&
            _uiState.value.editingFolder?.id == folderId

    @OptIn(ExperimentalUuidApi::class)
    fun initialize(collectionId: String?) {
        invalidateAsyncWork()
        val catalogs = CollectionRepository.getAvailableCatalogs()

        if (collectionId != null) {
            val existing = CollectionRepository.getCollection(collectionId)
            if (existing != null) {
                _uiState.value = CollectionEditorUiState(
                    isNew = false,
                    collectionId = existing.id,
                    title = existing.title,
                    backdropImageUrl = existing.backdropImageUrl.orEmpty(),
                    pinToTop = existing.pinToTop,
                    viewMode = existing.folderViewMode,
                    showAllTab = existing.showAllTab,
                    folders = existing.folders,
                    isLoading = false,
                    availableCatalogs = catalogs,
                )
                return
            }
        }

        _uiState.value = CollectionEditorUiState(
            isNew = true,
            collectionId = Uuid.random().toString(),
            title = "",
            backdropImageUrl = "",
            pinToTop = false,
            viewMode = FolderViewMode.TABBED_GRID,
            showAllTab = true,
            folders = emptyList(),
            isLoading = false,
            availableCatalogs = catalogs,
        )
    }

    fun clear() {
        invalidateAsyncWork()
        _uiState.value = CollectionEditorUiState()
    }

    fun setTitle(title: String) {
        _uiState.value = _uiState.value.copy(title = title)
    }

    fun setBackdropImageUrl(url: String) {
        _uiState.value = _uiState.value.copy(backdropImageUrl = url)
    }

    fun setPinToTop(pinToTop: Boolean) {
        _uiState.value = _uiState.value.copy(pinToTop = pinToTop)
    }

    fun setViewMode(viewMode: FolderViewMode) {
        _uiState.value = _uiState.value.copy(viewMode = viewMode)
    }

    fun setShowAllTab(show: Boolean) {
        _uiState.value = _uiState.value.copy(showAllTab = show)
    }

    @OptIn(ExperimentalUuidApi::class)
    fun addFolder(defaultTitle: String) {
        invalidateAsyncWork()
        val newFolder = CollectionFolder(
            id = Uuid.random().toString(),
            title = defaultTitle,
        )
        _uiState.value = _uiState.value.copy(
            editingFolder = newFolder,
            showFolderEditor = true,
        )
    }

    fun editFolder(folderId: String) {
        val folder = _uiState.value.folders.find { it.id == folderId } ?: return
        invalidateAsyncWork()
        _uiState.value = _uiState.value.copy(
            editingFolder = folder,
            showFolderEditor = true,
        )
    }

    fun removeFolder(folderId: String) {
        _uiState.value = _uiState.value.copy(
            folders = _uiState.value.folders.filter { it.id != folderId },
        )
    }

    fun moveFolderUp(index: Int) {
        moveFolderByIndex(index, index - 1)
    }

    fun moveFolderDown(index: Int) {
        moveFolderByIndex(index, index + 1)
    }

    fun moveFolderByIndex(fromIndex: Int, toIndex: Int) {
        if (fromIndex == toIndex) return
        val list = _uiState.value.folders.toMutableList()
        if (fromIndex !in list.indices || toIndex !in list.indices) return
        val item = list.removeAt(fromIndex)
        list.add(toIndex, item)
        _uiState.value = _uiState.value.copy(folders = list)
    }

    fun updateFolderTitle(title: String) {
        val folder = _uiState.value.editingFolder ?: return
        _uiState.value = _uiState.value.copy(editingFolder = folder.copy(title = title))
    }

    fun updateFolderCoverImage(url: String) {
        val folder = _uiState.value.editingFolder ?: return
        _uiState.value = _uiState.value.copy(
            editingFolder = folder.copy(coverImageUrl = url, coverEmoji = null),
        )
    }

    fun updateFolderFocusGifUrl(url: String) {
        val folder = _uiState.value.editingFolder ?: return
        _uiState.value = _uiState.value.copy(
            editingFolder = folder.copy(focusGifUrl = url.ifBlank { null }),
        )
    }

    fun updateFolderMobileFocusGifEnabled(enabled: Boolean) {
        val folder = _uiState.value.editingFolder ?: return
        _uiState.value = _uiState.value.copy(
            editingFolder = folder.copy(mobileFocusGifEnabled = enabled),
        )
    }

    fun updateFolderCoverEmoji(emoji: String) {
        val folder = _uiState.value.editingFolder ?: return
        _uiState.value = _uiState.value.copy(
            editingFolder = folder.copy(coverEmoji = emoji, coverImageUrl = null),
        )
    }

    fun clearFolderCover() {
        val folder = _uiState.value.editingFolder ?: return
        _uiState.value = _uiState.value.copy(
            editingFolder = folder.copy(coverImageUrl = null, coverEmoji = null),
        )
    }

    fun updateFolderTileShape(shape: PosterShape) {
        val folder = _uiState.value.editingFolder ?: return
        _uiState.value = _uiState.value.copy(
            editingFolder = folder.copy(tileShape = shape.name.lowercase()),
        )
    }

    fun updateFolderHideTitle(hide: Boolean) {
        val folder = _uiState.value.editingFolder ?: return
        _uiState.value = _uiState.value.copy(
            editingFolder = folder.copy(hideTitle = hide),
        )
    }

    fun addCatalogSource(catalog: AvailableCatalog) {
        val folder = _uiState.value.editingFolder ?: return
        val defaultGenre = if (catalog.genreRequired) catalog.genreOptions.firstOrNull() else null
        val source = CollectionCatalogSource(
            addonId = catalog.addonId,
            type = catalog.type,
            catalogId = catalog.catalogId,
            genre = defaultGenre,
        )
        // Genre is part of identity: the same catalog in two genre
        // variants is two sources.
        if (folder.resolvedCatalogSources.any {
                it.addonId == source.addonId && it.type == source.type &&
                    it.catalogId == source.catalogId && it.genre == source.genre
            }) return
        _uiState.value = _uiState.value.copy(
            editingFolder = folder.withSources(folder.resolvedSources + source.toCollectionSource()),
        )
    }

    fun removeCatalogSource(index: Int) {
        val folder = _uiState.value.editingFolder ?: return
        val sources = folder.resolvedSources
        if (index !in sources.indices) return
        _uiState.value = _uiState.value.copy(
            editingFolder = folder.withSources(sources.toMutableList().apply { removeAt(index) }),
            genrePickerSourceIndex = null,
        )
    }

    fun updateCatalogSourceGenre(index: Int, genre: String?) {
        val folder = _uiState.value.editingFolder ?: return
        val sources = folder.resolvedSources
        if (index !in sources.indices || sources[index].addonCatalogSource() == null) return
        val updated = sources.toMutableList()
        updated[index] = updated[index].copy(genre = genre)
        _uiState.value = _uiState.value.copy(
            editingFolder = folder.withSources(updated),
        )
    }

    fun toggleCatalogSource(catalog: AvailableCatalog) {
        val folder = _uiState.value.editingFolder ?: return
        val sources = folder.resolvedSources
        val defaultGenre = if (catalog.genreRequired) catalog.genreOptions.firstOrNull() else null
        val existingIndex = sources.indexOfFirst {
            !it.isTmdb &&
                !it.isTrakt &&
                it.addonId == catalog.addonId &&
                it.type == catalog.type &&
                it.catalogId == catalog.catalogId &&
                it.genre == defaultGenre
        }
        if (existingIndex >= 0) {
            removeCatalogSource(existingIndex)
        } else {
            addCatalogSource(catalog)
        }
    }

    fun showCatalogPicker() {
        _uiState.value = _uiState.value.copy(
            showCatalogPicker = true,
            showTmdbSourcePicker = false,
            showTraktSourcePicker = false,
            editingTraktSourceIndex = null,
            genrePickerSourceIndex = null,
        )
    }

    fun hideCatalogPicker() {
        _uiState.value = _uiState.value.copy(showCatalogPicker = false)
    }

    fun showTmdbSourcePicker() {
        _uiState.value = _uiState.value.copy(
            showTmdbSourcePicker = true,
            showCatalogPicker = false,
            showTraktSourcePicker = false,
            editingTraktSourceIndex = null,
            genrePickerSourceIndex = null,
            tmdbSearchError = null,
        )
    }

    fun hideTmdbSourcePicker() {
        searchJob?.cancel()
        addJob?.cancel()
        _uiState.value = _uiState.value.copy(showTmdbSourcePicker = false, tmdbSearchError = null)
    }

    fun showTraktSourcePicker() {
        _uiState.value = _uiState.value.copy(
            showTraktSourcePicker = true,
            showCatalogPicker = false,
            showTmdbSourcePicker = false,
            editingTraktSourceIndex = null,
            genrePickerSourceIndex = null,
            traktInput = "",
            traktTitleInput = "",
            traktMediaType = TmdbCollectionMediaType.MOVIE,
            traktMediaBoth = true,
            traktSortBy = TraktListSort.RANK.value,
            traktSortHow = TraktSortHow.ASC.value,
            traktSearchResults = emptyList(),
            traktSearchError = null,
        )
        loadTraktFeaturedLists()
    }

    fun hideTraktSourcePicker() {
        searchJob?.cancel()
        addJob?.cancel()
        featuredJob?.cancel()
        _uiState.value = _uiState.value.copy(
            showTraktSourcePicker = false,
            editingTraktSourceIndex = null,
            traktSearchError = null,
        )
    }

    fun editTraktSource(index: Int) {
        val folder = _uiState.value.editingFolder ?: return
        val source = folder.resolvedSources.getOrNull(index) ?: return
        if (!source.isTrakt) return
        _uiState.value = _uiState.value.copy(
            showTraktSourcePicker = true,
            showCatalogPicker = false,
            showTmdbSourcePicker = false,
            editingTraktSourceIndex = index,
            genrePickerSourceIndex = null,
            traktInput = source.traktListId?.toString().orEmpty(),
            traktTitleInput = source.title.orEmpty(),
            traktMediaType = TmdbCollectionMediaType.fromString(source.mediaType),
            traktMediaBoth = false,
            traktSortBy = TraktListSort.normalize(source.sortBy),
            traktSortHow = TraktSortHow.normalize(source.sortHow),
            traktSearchResults = emptyList(),
            traktSearchError = null,
        )
        loadTraktFeaturedLists()
    }

    fun setTraktInput(value: String) {
        // Results for the previous query must not stay clickable.
        _uiState.value = _uiState.value.copy(
            traktInput = value,
            traktSearchError = null,
            traktSearchResults = emptyList(),
        )
    }

    fun setTraktTitleInput(value: String) {
        _uiState.value = _uiState.value.copy(traktTitleInput = value)
    }

    fun setTraktMediaType(value: TmdbCollectionMediaType) {
        _uiState.value = _uiState.value.copy(traktMediaType = value, traktMediaBoth = false)
    }

    fun setTraktMediaBoth(value: Boolean) {
        _uiState.value = _uiState.value.copy(
            traktMediaBoth = value,
            traktMediaType = if (value) TmdbCollectionMediaType.MOVIE else _uiState.value.traktMediaType,
        )
    }

    fun setTraktSortBy(value: String) {
        _uiState.value = _uiState.value.copy(traktSortBy = TraktListSort.normalize(value))
    }

    fun setTraktSortHow(value: String) {
        _uiState.value = _uiState.value.copy(traktSortHow = TraktSortHow.normalize(value))
    }

    fun searchTraktLists() {
        val state = _uiState.value
        val query = state.traktInput.trim()
        if (query.isBlank()) {
            scope.launch {
                _uiState.value = _uiState.value.copy(
                    traktSearchError = getString(Res.string.collections_editor_trakt_input_required),
                )
            }
            return
        }

        val capturedGeneration = generation
        val capturedFolderId = _uiState.value.editingFolder?.id
        searchJob?.cancel()
        searchJob = scope.launch {
            val loadErrorMessage = getString(Res.string.collections_editor_trakt_load_error)
            val results = if (query.isTraktListIdentifierInput()) {
                runCatching {
                    val metadata = TraktPublicListSourceResolver.listImportMetadata(query)
                    val id = metadata.traktListId ?: error(loadErrorMessage)
                    listOf(
                        TraktPublicListSearchResult(
                            traktListId = id,
                            title = metadata.title ?: getString(Res.string.collections_editor_trakt_list_title_format, id),
                            subtitle = getString(Res.string.collections_editor_resolved_trakt_list),
                            coverImageUrl = metadata.coverImageUrl,
                        ),
                    )
                }
            } else {
                runCatching { TraktPublicListSourceResolver.searchPublicLists(query) }
            }
            if (!isCurrent(capturedGeneration, capturedFolderId) ||
                _uiState.value.traktInput.trim() != query
            ) {
                return@launch
            }
            val mapped = results.getOrDefault(emptyList())
            val searchError = results.exceptionOrNull()?.message
                ?: if (mapped.isEmpty()) {
                    getString(Res.string.collections_editor_trakt_no_lists_found)
                } else {
                    null
                }
            _uiState.update {
                it.copy(
                    traktSearchResults = mapped,
                    traktSearchError = searchError,
                )
            }
        }
    }

    private fun loadTraktFeaturedLists() {
        // Session cache: reopening the picker must not refetch both
        // lists every time (and a late failure must not stamp an error
        // into a picker that was closed and reopened).
        if (_uiState.value.traktTrendingResults.isNotEmpty() &&
            _uiState.value.traktPopularResults.isNotEmpty()
        ) {
            return
        }
        val capturedGeneration = generation
        featuredJob?.cancel()
        featuredJob = scope.launch {
            // Background-ish work: defer behind playback in perf mode.
            com.nuvio.app.core.concurrent.PlaybackWorkGate.awaitNonessentialWorkAllowed()
            val trending = runCatching { TraktPublicListSourceResolver.trendingPublicLists() }
            val popular = runCatching { TraktPublicListSourceResolver.popularPublicLists() }
            if (capturedGeneration != generation || !_uiState.value.showTraktSourcePicker) {
                return@launch
            }
            _uiState.update { current ->
                current.copy(
                    traktTrendingResults = trending.getOrDefault(current.traktTrendingResults),
                    traktPopularResults = popular.getOrDefault(current.traktPopularResults),
                    traktSearchError = current.traktSearchError
                        ?: trending.exceptionOrNull()?.message
                        ?: popular.exceptionOrNull()?.message,
                )
            }
        }
    }

    fun showGenrePicker(index: Int) {
        val folder = _uiState.value.editingFolder ?: return
        val sources = folder.resolvedSources
        if (index !in sources.indices || sources[index].addonCatalogSource() == null) return
        _uiState.value = _uiState.value.copy(
            genrePickerSourceIndex = index,
            showCatalogPicker = false,
            showTmdbSourcePicker = false,
            showTraktSourcePicker = false,
        )
    }

    fun hideGenrePicker() {
        _uiState.value = _uiState.value.copy(genrePickerSourceIndex = null)
    }

    fun saveFolderEdit() {
        val folder = _uiState.value.editingFolder ?: return
        if (folder.title.isBlank()) return
        invalidateAsyncWork()
        val normalizedFolder = folder.normalizedForSave()
            .withSources(folder.resolvedSources)
        val existing = _uiState.value.folders
        val updated = if (existing.any { it.id == normalizedFolder.id }) {
            existing.map { if (it.id == normalizedFolder.id) normalizedFolder else it }
        } else {
            existing + normalizedFolder
        }
        _uiState.value = _uiState.value.copy(
            folders = updated,
            editingFolder = null,
            showFolderEditor = false,
            showCatalogPicker = false,
            showTmdbSourcePicker = false,
            showTraktSourcePicker = false,
            editingTraktSourceIndex = null,
            genrePickerSourceIndex = null,
        )
    }

    fun cancelFolderEdit() {
        invalidateAsyncWork()
        _uiState.value = _uiState.value.copy(
            editingFolder = null,
            showFolderEditor = false,
            showCatalogPicker = false,
            showTmdbSourcePicker = false,
            showTraktSourcePicker = false,
            editingTraktSourceIndex = null,
            genrePickerSourceIndex = null,
        )
    }

    fun setTmdbBuilderMode(mode: TmdbBuilderMode) {
        val mediaType = if (mode == TmdbBuilderMode.NETWORK) {
            TmdbCollectionMediaType.TV
        } else {
            _uiState.value.tmdbMediaType
        }
        val sortBy = when (mode) {
            TmdbBuilderMode.LIST,
            TmdbBuilderMode.COLLECTION -> TmdbCollectionSort.ORIGINAL.value
            else -> TmdbCollectionSort.POPULAR_DESC.value
        }
        _uiState.value = _uiState.value.copy(
            tmdbBuilderMode = mode,
            tmdbMediaType = mediaType,
            tmdbSortBy = sortBy,
            tmdbMediaBoth = if (
                mode == TmdbBuilderMode.NETWORK ||
                mode == TmdbBuilderMode.LIST ||
                mode == TmdbBuilderMode.COLLECTION
            ) {
                false
            } else {
                _uiState.value.tmdbMediaBoth
            },
            tmdbCompanyResults = emptyList(),
            tmdbCollectionResults = emptyList(),
            tmdbSearchError = null,
        )
    }

    fun setTmdbInput(value: String) {
        _uiState.value = _uiState.value.copy(
            tmdbInput = value,
            tmdbSearchError = null,
            tmdbCompanyResults = emptyList(),
            tmdbCollectionResults = emptyList(),
        )
    }

    fun setTmdbTitleInput(value: String) {
        _uiState.value = _uiState.value.copy(tmdbTitleInput = value)
    }

    fun setTmdbMediaType(value: TmdbCollectionMediaType) {
        _uiState.value = _uiState.value.copy(tmdbMediaType = value, tmdbMediaBoth = false)
    }

    fun setTmdbMediaBoth(value: Boolean) {
        _uiState.value = _uiState.value.copy(
            tmdbMediaBoth = value,
            tmdbMediaType = if (value) TmdbCollectionMediaType.MOVIE else _uiState.value.tmdbMediaType,
        )
    }

    fun setTmdbSortBy(value: String) {
        _uiState.value = _uiState.value.copy(tmdbSortBy = value)
    }

    fun updateTmdbFilters(transform: (TmdbCollectionFilters) -> TmdbCollectionFilters) {
        _uiState.value = _uiState.value.copy(tmdbFilters = transform(_uiState.value.tmdbFilters))
    }

    fun addTmdbPreset(source: CollectionSource) {
        addTmdbSource(source)
    }

    fun searchTmdbCompanies() {
        val query = _uiState.value.tmdbInput.trim()
        if (query.isBlank()) return
        val capturedGeneration = generation
        val capturedFolderId = _uiState.value.editingFolder?.id
        searchJob?.cancel()
        searchJob = scope.launch {
            val results = runCatching { TmdbCollectionSourceResolver.searchCompanies(query) }
            if (!isCurrent(capturedGeneration, capturedFolderId) ||
                _uiState.value.tmdbInput.trim() != query
            ) {
                return@launch
            }
            _uiState.update {
                it.copy(
                    tmdbCompanyResults = results.getOrDefault(emptyList()),
                    tmdbSearchError = results.exceptionOrNull()?.message,
                )
            }
        }
    }

    fun searchTmdbCollections() {
        val query = _uiState.value.tmdbInput.trim()
        if (query.isBlank()) return
        val capturedGeneration = generation
        val capturedFolderId = _uiState.value.editingFolder?.id
        searchJob?.cancel()
        searchJob = scope.launch {
            val results = runCatching { TmdbCollectionSourceResolver.searchCollections(query) }
            if (!isCurrent(capturedGeneration, capturedFolderId) ||
                _uiState.value.tmdbInput.trim() != query
            ) {
                return@launch
            }
            _uiState.update {
                it.copy(
                    tmdbCollectionResults = results.getOrDefault(emptyList()),
                    tmdbSearchError = results.exceptionOrNull()?.message,
                )
            }
        }
    }

    fun addTmdbSource(source: CollectionSource) {
        val sourceType = source.tmdbType()
        if (source.tmdbId != null && sourceType in coverMetadataSourceTypes) {
            val capturedGeneration = generation
            val capturedFolderId = _uiState.value.editingFolder?.id
            addJob?.cancel()
            addJob = scope.launch {
                val metadata = runCatching { TmdbCollectionSourceResolver.importMetadata(sourceType, source.tmdbId) }
                if (!isCurrent(capturedGeneration, capturedFolderId)) return@launch
                val resolved = metadata.getOrNull()
                addTmdbSources(
                    sources = listOf(
                        if (source.title.isNullOrBlank()) {
                            source.copy(title = resolved?.title)
                        } else {
                            source
                        },
                    ),
                    coverImageUrl = resolved?.coverImageUrl,
                )
            }
            return
        }
        addTmdbSources(listOf(source))
    }

    fun addTmdbSourcesFromPicker(sources: List<CollectionSource>) {
        val metadataSource = sources.firstOrNull {
            it.tmdbId != null && it.tmdbType() in coverMetadataSourceTypes
        }
        if (metadataSource != null) {
            val capturedGeneration = generation
            val capturedFolderId = _uiState.value.editingFolder?.id
            addJob?.cancel()
            addJob = scope.launch {
                val sourceType = metadataSource.tmdbType()
                val metadata = runCatching { TmdbCollectionSourceResolver.importMetadata(sourceType, metadataSource.tmdbId!!) }
                if (!isCurrent(capturedGeneration, capturedFolderId)) return@launch
                addTmdbSources(sources, metadata.getOrNull()?.coverImageUrl)
            }
            return
        }
        addTmdbSources(sources)
    }

    fun addTmdbSourceFromInput() {
        val state = _uiState.value
        val mode = state.tmdbBuilderMode
        val sourceType = when (mode) {
            TmdbBuilderMode.PRESETS -> TmdbCollectionSourceType.DISCOVER
            TmdbBuilderMode.LIST -> TmdbCollectionSourceType.LIST
            TmdbBuilderMode.COLLECTION -> TmdbCollectionSourceType.COLLECTION
            TmdbBuilderMode.PRODUCTION -> TmdbCollectionSourceType.COMPANY
            TmdbBuilderMode.NETWORK -> TmdbCollectionSourceType.NETWORK
            TmdbBuilderMode.PERSON -> TmdbCollectionSourceType.PERSON
            TmdbBuilderMode.DIRECTOR -> TmdbCollectionSourceType.DIRECTOR
            TmdbBuilderMode.DISCOVER -> TmdbCollectionSourceType.DISCOVER
        }
        val id = TmdbCollectionSourceResolver.parseTmdbId(state.tmdbInput)
        if (sourceType != TmdbCollectionSourceType.DISCOVER && id == null) {
            scope.launch {
                _uiState.value = _uiState.value.copy(
                    tmdbSearchError = getString(Res.string.collections_editor_tmdb_invalid_id_error),
                )
            }
            return
        }
        val mediaTypes = selectedMediaTypes(state, sourceType)
        val capturedGeneration = generation
        val capturedFolderId = state.editingFolder?.id
        addJob?.cancel()
        addJob = scope.launch {
            val moviesSuffix = getString(Res.string.collections_editor_media_movies_suffix)
            val seriesSuffix = getString(Res.string.collections_editor_media_series_suffix)
            val baseTitle = state.tmdbTitleInput.ifBlank {
                when (sourceType) {
                    TmdbCollectionSourceType.LIST -> getString(Res.string.collections_editor_tmdb_list_title_format, id ?: "").trim()
                    TmdbCollectionSourceType.COLLECTION -> getString(Res.string.collections_editor_tmdb_collection_title_format, id ?: "").trim()
                    TmdbCollectionSourceType.COMPANY -> getString(Res.string.collections_editor_tmdb_production_title_format, id ?: "").trim()
                    TmdbCollectionSourceType.NETWORK -> getString(Res.string.collections_editor_tmdb_network_title_format, id ?: "").trim()
                    TmdbCollectionSourceType.PERSON -> getString(Res.string.collections_editor_tmdb_person_title_format, id ?: "").trim()
                    TmdbCollectionSourceType.DIRECTOR -> getString(Res.string.collections_editor_tmdb_director_title_format, id ?: "").trim()
                    TmdbCollectionSourceType.DISCOVER -> getString(Res.string.collections_editor_tmdb_discover)
                }
            }
            val sources = mediaTypes.map { mediaType ->
                CollectionSource(
                    provider = "tmdb",
                    tmdbSourceType = sourceType.name,
                    title = titleForMedia(baseTitle, mediaType, mediaTypes.size > 1, moviesSuffix, seriesSuffix),
                    tmdbId = id,
                    mediaType = mediaType.name,
                    sortBy = state.tmdbSortBy,
                    filters = state.tmdbFilters,
                )
            }
            if (sourceType == TmdbCollectionSourceType.LIST || sourceType == TmdbCollectionSourceType.COLLECTION) {
                val metadata = runCatching { TmdbCollectionSourceResolver.importMetadata(sourceType, id!!) }
                val resolved = metadata.getOrNull()
                if (!isCurrent(capturedGeneration, capturedFolderId)) return@launch
                if (metadata.isFailure) {
                    val loadError = metadata.exceptionOrNull()?.message
                        ?: getString(Res.string.collections_editor_tmdb_load_error)
                    _uiState.update { it.copy(tmdbSearchError = loadError) }
                    return@launch
                }
                addTmdbSources(
                    sources.map { source ->
                        source.copy(title = state.tmdbTitleInput.ifBlank { resolved?.title ?: baseTitle })
                    },
                    coverImageUrl = resolved?.coverImageUrl,
                )
            } else if (isCurrent(capturedGeneration, capturedFolderId)) {
                addTmdbSourcesFromPicker(sources)
            }
        }
    }

    private fun addTmdbSources(sources: List<CollectionSource>, coverImageUrl: String? = null) {
        // Atomic update from current state: a stale snapshot here used
        // to clobber title typing / toggles made during the network call.
        _uiState.update { current ->
            val folder = current.editingFolder ?: return@update current
            val existingKeys = folder.resolvedSources.mapTo(mutableSetOf(), ::collectionSourceKey)
            val newSources = sources.filter { existingKeys.add(collectionSourceKey(it)) }
            if (newSources.isEmpty()) {
                return@update current.copy(
                    tmdbSearchError = current.tmdbSearchError,
                )
            }
            val shouldApplyCover = newSources.any { it.tmdbType() in coverMetadataSourceTypes } &&
                !coverImageUrl.isNullOrBlank() &&
                folder.coverImageUrl.isNullOrBlank()
            val updatedFolder = if (shouldApplyCover) {
                folder.withSources(folder.resolvedSources + newSources)
                    .copy(coverImageUrl = coverImageUrl, coverEmoji = null)
            } else {
                folder.withSources(folder.resolvedSources + newSources)
            }
            current.copy(
                editingFolder = updatedFolder,
                showTmdbSourcePicker = false,
                tmdbInput = "",
                tmdbTitleInput = "",
                tmdbCompanyResults = emptyList(),
                tmdbCollectionResults = emptyList(),
                tmdbSearchError = null,
                sourcePickerCompletionGeneration = current.sourcePickerCompletionGeneration + 1L,
            )
        }
    }

    fun addTraktSourceFromInput() {
        val state = _uiState.value
        val input = state.traktInput.trim()
        if (input.isBlank()) {
            scope.launch {
                _uiState.value = _uiState.value.copy(
                    traktSearchError = getString(Res.string.collections_editor_trakt_id_url_required),
                )
            }
            return
        }

        val capturedGeneration = generation
        val capturedFolderId = state.editingFolder?.id
        addJob?.cancel()
        addJob = scope.launch {
            val moviesSuffix = getString(Res.string.collections_editor_media_movies_suffix)
            val seriesSuffix = getString(Res.string.collections_editor_media_series_suffix)
            val metadata = runCatching { TraktPublicListSourceResolver.listImportMetadata(input) }
            if (!isCurrent(capturedGeneration, capturedFolderId)) return@launch
            val resolved = metadata.getOrNull()
            val listId = resolved?.traktListId
            if (metadata.isFailure || listId == null) {
                _uiState.update {
                    it.copy(
                        traktSearchError = metadata.exceptionOrNull()?.message
                            ?: getString(Res.string.collections_editor_trakt_load_error),
                    )
                }
                return@launch
            }

            val title = state.traktTitleInput.ifBlank { resolved.title ?: getString(Res.string.collections_editor_trakt_list_title_format, listId) }
            addTraktSourcesToFolder(
                sources = selectedTraktMediaTypes(state).map { mediaType ->
                    CollectionSource(
                        provider = "trakt",
                        title = titleForMedia(title, mediaType, state.traktMediaBoth, moviesSuffix, seriesSuffix),
                        traktListId = listId,
                        mediaType = mediaType.name,
                        sortBy = TraktListSort.normalize(state.traktSortBy),
                        sortHow = TraktSortHow.normalize(state.traktSortHow),
                    )
                },
                coverImageUrl = resolved.coverImageUrl,
            )
        }
    }

    fun addTraktSourceFromResult(result: TraktPublicListSearchResult) {
        val state = _uiState.value
        val title = state.traktTitleInput.ifBlank { result.title }
        val capturedGeneration = generation
        val capturedFolderId = state.editingFolder?.id
        addJob?.cancel()
        addJob = scope.launch {
            if (!isCurrent(capturedGeneration, capturedFolderId)) return@launch
            val moviesSuffix = getString(Res.string.collections_editor_media_movies_suffix)
            val seriesSuffix = getString(Res.string.collections_editor_media_series_suffix)
            addTraktSourcesToFolder(
                sources = selectedTraktMediaTypes(state).map { mediaType ->
                    CollectionSource(
                        provider = "trakt",
                        title = titleForMedia(title, mediaType, state.traktMediaBoth, moviesSuffix, seriesSuffix),
                        traktListId = result.traktListId,
                        mediaType = mediaType.name,
                        sortBy = TraktListSort.normalize(state.traktSortBy),
                        sortHow = TraktSortHow.normalize(state.traktSortHow),
                    )
                },
                coverImageUrl = result.coverImageUrl,
            )
        }
    }

    private fun addTraktSourcesToFolder(sources: List<CollectionSource>, coverImageUrl: String? = null) {
        // Atomic update from current state (was: whole stale snapshot
        // written back, clobbering interim UI edits).
        _uiState.update { state ->
            val folder = state.editingFolder ?: return@update state
            val editingIndex = state.editingTraktSourceIndex
            val existingKeys = folder.resolvedSources
                .mapIndexedNotNull { index, source ->
                    collectionSourceKey(source).takeUnless { index == editingIndex }
                }
                .toMutableSet()
            val newSources = sources.filter { existingKeys.add(collectionSourceKey(it)) }
            if (newSources.isEmpty()) return@update state

            val updatedSources = if (
                editingIndex != null &&
                editingIndex in folder.resolvedSources.indices &&
                folder.resolvedSources[editingIndex].isTrakt
            ) {
                folder.resolvedSources.toMutableList().also {
                    it.removeAt(editingIndex)
                    it.addAll(editingIndex, newSources)
                }
            } else {
                folder.resolvedSources + newSources
            }
            val shouldApplyCover = !coverImageUrl.isNullOrBlank() && folder.coverImageUrl.isNullOrBlank()
            val updatedFolder = if (shouldApplyCover) {
                folder.withSources(updatedSources)
                    .copy(coverImageUrl = coverImageUrl, coverEmoji = null)
            } else {
                folder.withSources(updatedSources)
            }

            state.copy(
                editingFolder = updatedFolder,
                showTraktSourcePicker = false,
                editingTraktSourceIndex = null,
                traktInput = "",
                traktTitleInput = "",
                traktSearchResults = emptyList(),
                traktSearchError = null,
                sourcePickerCompletionGeneration = state.sourcePickerCompletionGeneration + 1L,
            )
        }
    }

    fun save(): Boolean {
        val state = _uiState.value
        if (state.title.isBlank()) return false
        // Deleted by sync/import mid-edit: report failure instead of
        // writing GIF settings for a ghost and claiming success.
        if (!state.isNew && CollectionRepository.getCollection(state.collectionId) == null) {
            return false
        }

        val collection = Collection(
            id = state.collectionId,
            title = state.title.trim(),
            backdropImageUrl = state.backdropImageUrl.trim().ifBlank { null },
            pinToTop = state.pinToTop,
            viewMode = state.viewMode.name,
            showAllTab = state.showAllTab,
            folders = state.folders
                .filter { it.title.isNotBlank() }
                .map { it.normalizedForSave() },
        )

        if (state.isNew) {
            CollectionRepository.addCollection(collection)
        } else {
            CollectionRepository.updateCollection(collection)
        }
        CollectionMobileSettingsRepository.replaceCollectionFolderGifSettings(collection.id, collection.folders)
        return true
    }
}

private val coverMetadataSourceTypes = setOf(
    TmdbCollectionSourceType.COLLECTION,
    TmdbCollectionSourceType.COMPANY,
    TmdbCollectionSourceType.NETWORK,
    TmdbCollectionSourceType.PERSON,
    TmdbCollectionSourceType.DIRECTOR,
)

private fun CollectionCatalogSource.toCollectionSource(): CollectionSource =
    CollectionSource(
        provider = "addon",
        addonId = addonId,
        type = type,
        catalogId = catalogId,
        genre = genre,
    )

private fun CollectionFolder.withSources(nextSources: List<CollectionSource>): CollectionFolder =
    copy(
        sources = nextSources,
        catalogSources = nextSources.mapNotNull { it.addonCatalogSource() },
    )

private fun collectionSourceKey(source: CollectionSource): String =
    source.catalogRouteKey()

private fun selectedMediaTypes(
    state: CollectionEditorUiState,
    sourceType: TmdbCollectionSourceType,
): List<TmdbCollectionMediaType> =
    when (sourceType) {
        TmdbCollectionSourceType.COMPANY,
        TmdbCollectionSourceType.PERSON,
        TmdbCollectionSourceType.DIRECTOR,
        TmdbCollectionSourceType.DISCOVER -> if (state.tmdbMediaBoth) {
            listOf(TmdbCollectionMediaType.MOVIE, TmdbCollectionMediaType.TV)
        } else {
            listOf(state.tmdbMediaType)
        }
        TmdbCollectionSourceType.NETWORK -> listOf(TmdbCollectionMediaType.TV)
        TmdbCollectionSourceType.COLLECTION,
        TmdbCollectionSourceType.LIST -> listOf(TmdbCollectionMediaType.MOVIE)
    }

private fun titleForMedia(
    title: String,
    mediaType: TmdbCollectionMediaType,
    addSuffix: Boolean,
    moviesSuffix: String,
    seriesSuffix: String,
): String {
    if (!addSuffix) return title
    val suffix = when (mediaType) {
        TmdbCollectionMediaType.MOVIE -> moviesSuffix
        TmdbCollectionMediaType.TV -> seriesSuffix
    }
    return "$title $suffix"
}

private fun selectedTraktMediaTypes(state: CollectionEditorUiState): List<TmdbCollectionMediaType> =
    if (state.traktMediaBoth) {
        listOf(TmdbCollectionMediaType.MOVIE, TmdbCollectionMediaType.TV)
    } else {
        listOf(state.traktMediaType)
    }

private fun CollectionSource.tmdbType(): TmdbCollectionSourceType =
    tmdbSourceType
        ?.let { raw -> runCatching { TmdbCollectionSourceType.valueOf(raw.uppercase()) }.getOrNull() }
        ?: TmdbCollectionSourceType.DISCOVER

private fun String.isTraktListIdentifierInput(): Boolean {
    val trimmed = trim()
    if (trimmed.isBlank()) return false
    if (trimmed.toLongOrNull() != null) return true
    if (trimmed.contains("trakt.tv/", ignoreCase = true)) return true
    return Regex("""[?&]id=([^&#/]+)""").containsMatchIn(trimmed)
}

/**
 * Trim/cap folder fields at save: blank cover/GIF URLs were stored as
 * real (broken) covers, and emoji was arbitrary long text.
 */
private fun CollectionFolder.normalizedForSave(): CollectionFolder = copy(
    title = title.trim(),
    coverImageUrl = coverImageUrl?.trim()?.ifBlank { null },
    focusGifUrl = focusGifUrl?.trim()?.ifBlank { null },
    coverEmoji = coverEmoji?.trim()?.ifBlank { null }?.take(64),
    heroBackdropUrl = heroBackdropUrl?.trim()?.ifBlank { null },
    heroVideoUrl = heroVideoUrl?.trim()?.ifBlank { null },
    titleLogoUrl = titleLogoUrl?.trim()?.ifBlank { null },
)
