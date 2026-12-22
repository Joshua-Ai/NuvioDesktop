package com.nuvio.app.features.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.MetaExternalRating
import com.nuvio.app.features.details.MetaScreenSettingsRepository
import com.nuvio.app.features.mdblist.MdbListMetadataService
import com.nuvio.app.features.mdblist.MdbListSettings
import com.nuvio.app.features.mdblist.MdbListSettingsRepository
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class HomeHeroState(
    val items: List<MetaPreview>,
    val showImdbRating: Boolean,
    val showMdbListRatings: Boolean,
)

internal data class HomeHeroMeta(
    val details: MetaDetails? = null,
    val ratings: List<MetaExternalRating> = emptyList(),
    /** True once a ratings fetch finished (even if it found none). */
    val ratingsResolved: Boolean = false,
)

internal object HomeHeroMetaRepository {
    private val dispatcher = Dispatchers.Default.limitedParallelism(1)
    private val _metas = MutableStateFlow<Map<String, HomeHeroMeta>>(emptyMap())
    val metas: StateFlow<Map<String, HomeHeroMeta>> = _metas.asStateFlow()

    // Fingerprint of the settings the loaded metas were fetched under;
    // unchanged settings + already-loaded details means a reload is a no-op
    // instead of refetching every hero item on any items/settings emission.
    @Volatile
    private var loadedSettingsFingerprint: Int? = null

    suspend fun load(
        items: List<MetaPreview>,
        ratingSettings: MdbListSettings?,
        settingsFingerprint: Int = 0,
    ) {
        val keys = items.mapTo(mutableSetOf(), MetaPreview::stableKey)
        _metas.update { metas -> metas.filterKeys(keys::contains) }
        val settingsChanged = loadedSettingsFingerprint != settingsFingerprint
        loadedSettingsFingerprint = settingsFingerprint
        val pending = if (settingsChanged) {
            items
        } else {
            items.filter { item ->
                val meta = _metas.value[item.stableKey()]
                meta?.details == null || (ratingSettings != null && meta?.ratingsResolved != true)
            }
        }
        if (pending.isEmpty()) return
        val concurrency = if (PerformanceSettingsRepository.isEnabled) {
            PERFORMANCE_DETAILS_FETCH_CONCURRENCY
        } else {
            DETAILS_FETCH_CONCURRENCY
        }
        val permits = Semaphore(concurrency)
        val performanceMode = PerformanceSettingsRepository.isEnabled
        withContext(dispatcher) {
            // Only the settled hero item (and briefly the next) is ever
            // visible, so hydrate those first and defer the rest instead of
            // fetching full details + ratings for all ~8 items against
            // first paint. Each phase publishes in one map update, so the
            // hero recomposes a couple of times during hydration rather
            // than once per item per field.
            loadPhase(
                pending.take(EAGER_HERO_META_COUNT),
                ratingSettings, permits, performanceMode,
                publishEach = true,
            )
            val deferred = pending.drop(EAGER_HERO_META_COUNT)
            if (deferred.isNotEmpty()) {
                delay(
                    if (performanceMode) PERFORMANCE_DEFERRED_META_DELAY_MS
                    else DEFERRED_META_DELAY_MS,
                )
                loadPhase(deferred, ratingSettings, permits, performanceMode)
            }
        }
    }

    private suspend fun loadPhase(
        items: List<MetaPreview>,
        ratingSettings: MdbListSettings?,
        permits: Semaphore,
        performanceMode: Boolean,
        publishEach: Boolean = false,
    ) {
        if (items.isEmpty()) return
        // Eager items publish as each lands: one slow ratings timeout must
        // not hold back the settled hero item's metadata. Deferred items
        // still publish in one batch to limit recompositions.
        val loaded = coroutineScope {
            items.map { item ->
                async {
                    val result = loadItem(item, ratingSettings, permits, performanceMode)
                    if (publishEach) publishLoaded(listOf(result))
                    result
                }
            }.awaitAll()
        }
        if (!publishEach) publishLoaded(loaded)
    }

    private fun publishLoaded(loaded: List<Pair<String, HomeHeroMeta>>) {
        _metas.update { metas ->
            metas + loaded.associate { (key, meta) ->
                val existing = metas[key] ?: HomeHeroMeta()
                key to existing.copy(
                    details = meta.details ?: existing.details,
                    ratings = if (meta.ratingsResolved) meta.ratings else existing.ratings,
                    ratingsResolved = existing.ratingsResolved || meta.ratingsResolved,
                )
            }
        }
    }

    private suspend fun loadItem(
        item: MetaPreview,
        ratingSettings: MdbListSettings?,
        permits: Semaphore,
        performanceMode: Boolean,
    ): Pair<String, HomeHeroMeta> {
        val key = item.stableKey()
        return coroutineScope {
            val details = async { permits.withPermit { fetchDetails(item) } }
            // Performance mode sequences ratings after details (one less
            // concurrent fetch chain against the visible hero); otherwise
            // they race in parallel as before.
            val ratings = if (performanceMode) {
                val resolved = details.await()
                ratingSettings
                    ?.let { settings -> fetchRatings(item, settings, permits) { resolved } }
            } else {
                async {
                    ratingSettings
                        ?.let { settings -> fetchRatings(item, settings, permits) { details.await() } }
                }.await()
            }
            key to HomeHeroMeta(
                details = details.await(),
                ratings = ratings?.first.orEmpty(),
                // Only a completed ratings fetch counts as resolved; a
                // timeout/failure retries on the next load instead of
                // being cached as "no ratings" until settings change.
                ratingsResolved = ratings?.second == true,
            )
        }
    }

    private suspend fun fetchDetails(item: MetaPreview): MetaDetails? =
        try {
            MetaDetailsRepository.fetch(type = item.type, id = item.id)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            null
        }

    /** Ratings plus whether the fetch completed (vs timed out / failed). */
    private suspend fun fetchRatings(
        item: MetaPreview,
        settings: MdbListSettings,
        permits: Semaphore,
        details: suspend () -> MetaDetails?,
    ): Pair<List<MetaExternalRating>, Boolean> {
        val preview = MetaDetails(id = item.id, type = item.type, name = item.name)
        val meta = if (MdbListMetadataService.shouldFetchForMeta(preview, item.id, settings)) {
            preview
        } else {
            details() ?: return emptyList<MetaExternalRating>() to false
        }
        return try {
            // Permit wraps only the ratings call itself, after any details
            // wait: wrapping the wait too could deadlock against the
            // details fetches holding every permit. Without this, ratings
            // fan-out bypassed the concurrency cap entirely.
            val ratings = permits.withPermit {
                withTimeoutOrNull(RATINGS_TIMEOUT_MS) {
                    MdbListMetadataService.enrichMeta(
                        meta = meta,
                        fallbackItemId = item.id,
                        settings = settings,
                    ).externalRatings
                }
            }
            if (ratings == null) {
                emptyList<MetaExternalRating>() to false
            } else {
                ratings to true
            }
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            emptyList<MetaExternalRating>() to false
        }
    }
}

internal fun MetaPreview.withHeroMeta(meta: HomeHeroMeta): MetaPreview {
    val details = meta.details
    return copy(
        genres = details?.genres?.takeIf { it.isNotEmpty() } ?: genres,
        imdbRating = details?.imdbRating?.takeIf { it.isNotBlank() } ?: imdbRating,
        runtime = details?.runtime?.takeIf { it.isNotBlank() } ?: runtime,
        status = details?.status?.takeIf { it.isNotBlank() } ?: status,
        ageRating = details?.ageRating?.takeIf { it.isNotBlank() } ?: ageRating,
        language = details?.language?.takeIf { it.isNotBlank() } ?: language,
        externalRatings = meta.ratings,
    )
}

@Composable
internal fun HomeHeroMetaLoadEffect(items: List<MetaPreview>, enabled: Boolean = true) {
    // Hero disabled: no details/ratings hydration for a hidden hero, and
    // no MDBList/TMDB settings collections recomposing Home either.
    if (!enabled) return
    val mdbListSettings by remember {
        MdbListSettingsRepository.ensureLoaded()
        MdbListSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val tmdbSettings by remember {
        TmdbSettingsRepository.ensureLoaded()
        TmdbSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val showMdbListRatings = mdbListSettings.isActive && mdbListSettings.showOnHero

    LaunchedEffect(items, mdbListSettings, tmdbSettings) {
        delay(LOAD_DEBOUNCE_MS)
        HomeHeroMetaRepository.load(
            items = items,
            ratingSettings = mdbListSettings.takeIf { showMdbListRatings },
            settingsFingerprint = 31 * mdbListSettings.hashCode() + tmdbSettings.hashCode(),
        )
    }
}

@Composable
internal fun rememberHomeHeroState(items: List<MetaPreview>): HomeHeroState {
    val mdbListSettings by remember {
        MdbListSettingsRepository.ensureLoaded()
        MdbListSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val metaScreenSettings by remember {
        MetaScreenSettingsRepository.ensureLoaded()
        MetaScreenSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val metas by HomeHeroMetaRepository.metas.collectAsStateWithLifecycle()
    val showMdbListRatings = mdbListSettings.isActive && mdbListSettings.showOnHero

    val heroItems = remember(items, metas) {
        items.map { item -> metas[item.stableKey()]?.let(item::withHeroMeta) ?: item }
    }
    return HomeHeroState(
        items = heroItems,
        showImdbRating = metaScreenSettings.showOverallRatings,
        showMdbListRatings = showMdbListRatings,
    )
}

private const val DETAILS_FETCH_CONCURRENCY = 4
private const val PERFORMANCE_DETAILS_FETCH_CONCURRENCY = 2
private const val RATINGS_TIMEOUT_MS = 5_000L
private const val LOAD_DEBOUNCE_MS = 400L
private const val EAGER_HERO_META_COUNT = 2
private const val DEFERRED_META_DELAY_MS = 1_500L
private const val PERFORMANCE_DEFERRED_META_DELAY_MS = 4_000L
