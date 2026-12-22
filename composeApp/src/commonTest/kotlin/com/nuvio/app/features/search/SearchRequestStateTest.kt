package com.nuvio.app.features.search

import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonResource
import com.nuvio.app.features.addons.ManagedAddon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull

class SearchRequestStateTest {
    @Test
    fun `matching request reuses completed state`() {
        assertTrue(
            canReuseRequestState(
                forceRefresh = false,
                requestKey = "query:addons:settings",
                cachedRequestKey = "query:addons:settings",
            ),
        )
    }

    @Test
    fun `changed or forced request reloads state`() {
        assertFalse(
            canReuseRequestState(
                forceRefresh = false,
                requestKey = "new-query",
                cachedRequestKey = "old-query",
            ),
        )
        assertFalse(
            canReuseRequestState(
                forceRefresh = true,
                requestKey = "same-query",
                cachedRequestKey = "same-query",
            ),
        )
    }

    @Test
    fun `preferred discover catalog is restored ahead of current fallback`() {
        val fallback = discoverCatalog(key = "fallback", type = "movie")
        val preferred = discoverCatalog(key = "preferred", type = "series")

        val selected = resolveDiscoverCatalog(
            sources = listOf(fallback, preferred),
            preferredCatalogKey = preferred.key,
            currentCatalogKey = fallback.key,
        )

        assertEquals(preferred, selected)
    }

    @Test
    fun `current discover catalog remains when preference is unavailable`() {
        val current = discoverCatalog(key = "current", type = "movie")

        val selected = resolveDiscoverCatalog(
            sources = listOf(discoverCatalog(key = "first", type = "movie"), current),
            preferredCatalogKey = "unavailable",
            currentCatalogKey = current.key,
        )

        assertEquals(current, selected)
    }

    @Test
    fun `unresolved addon stays loading before surfacing manifest failure`() {
        val pendingAddon = ManagedAddon(
            manifestUrl = "https://pending.example/manifest.json",
            isRefreshing = true,
        )
        val failedAddon = pendingAddon.copy(
            isRefreshing = false,
            errorMessage = "Timed out",
        )

        try {
            SearchRepository.reset()
            SearchRepository.search(query = "movie", addons = listOf(pendingAddon))
            SearchRepository.refreshDiscover(addons = listOf(pendingAddon))

            assertTrue(SearchRepository.uiState.value.isLoading)
            assertEquals(null, SearchRepository.uiState.value.emptyStateReason)
            assertTrue(SearchRepository.discoverUiState.value.isLoading)
            assertEquals(null, SearchRepository.discoverUiState.value.emptyStateReason)

            SearchRepository.search(query = "movie", addons = listOf(failedAddon))
            SearchRepository.refreshDiscover(addons = listOf(failedAddon))

            assertFalse(SearchRepository.uiState.value.isLoading)
            assertEquals(SearchEmptyStateReason.RequestFailed, SearchRepository.uiState.value.emptyStateReason)
            assertEquals("Timed out", SearchRepository.uiState.value.errorMessage)
            assertFalse(SearchRepository.discoverUiState.value.isLoading)
            assertEquals(
                DiscoverEmptyStateReason.RequestFailed,
                SearchRepository.discoverUiState.value.emptyStateReason,
            )
            assertEquals("Timed out", SearchRepository.discoverUiState.value.errorMessage)
        } finally {
            SearchRepository.reset()
        }
    }

    @Test
    fun `pending addon settles to catalog capability empty states`() {
        val loadedAddon = ManagedAddon(
            manifestUrl = "https://loaded.example/manifest.json",
            manifest = AddonManifest(
                id = "loaded",
                name = "Loaded",
                description = "",
                version = "1.0.0",
                resources = listOf(AddonResource(name = "meta", types = listOf("movie"))),
                types = listOf("movie"),
                catalogs = emptyList(),
                transportUrl = "https://loaded.example/manifest.json",
            ),
        )
        val pendingAddon = ManagedAddon(
            manifestUrl = "https://pending.example/manifest.json",
            isRefreshing = true,
        )
        val failedAddon = pendingAddon.copy(
            isRefreshing = false,
            errorMessage = "Timed out",
        )

        try {
            SearchRepository.reset()
            SearchRepository.search(query = "movie", addons = listOf(loadedAddon, pendingAddon))
            SearchRepository.refreshDiscover(addons = listOf(loadedAddon, pendingAddon))

            assertTrue(SearchRepository.uiState.value.isLoading)
            assertTrue(SearchRepository.discoverUiState.value.isLoading)

            SearchRepository.search(query = "movie", addons = listOf(loadedAddon, failedAddon))
            SearchRepository.refreshDiscover(addons = listOf(loadedAddon, failedAddon))

            assertFalse(SearchRepository.uiState.value.isLoading)
            assertEquals(SearchEmptyStateReason.NoSearchCatalogs, SearchRepository.uiState.value.emptyStateReason)
            assertFalse(SearchRepository.discoverUiState.value.isLoading)
            assertEquals(
                DiscoverEmptyStateReason.NoDiscoverCatalogs,
                SearchRepository.discoverUiState.value.emptyStateReason,
            )
        } finally {
            SearchRepository.reset()
        }
    }

    @Test
    fun `search fan-out cap is stricter in performance mode and playback`() {
        assertEquals(4, searchConcurrencyCap(performanceMode = false, playbackActive = false))
        assertEquals(2, searchConcurrencyCap(performanceMode = true, playbackActive = false))
        assertEquals(1, searchConcurrencyCap(performanceMode = false, playbackActive = true))
        assertEquals(1, searchConcurrencyCap(performanceMode = true, playbackActive = true))
        assertTrue(searchSectionItemCap(performanceMode = true) < searchSectionItemCap(performanceMode = false))
        assertTrue(discoverRetainedItemCap(performanceMode = true) < discoverRetainedItemCap(performanceMode = false))
    }

    @Test
    fun `empty catalogs are no-results not request-failed`() {
        assertEquals(
            SearchEmptyStateReason.NoResults,
            resolveSearchEmptyReason(
                sectionCount = 0,
                emptySourceCount = 3,
                failedSourceCount = 0,
                hasPendingAddonManifests = false,
            ),
        )
        // Some sources empty, some failed: still not an all-failed search.
        assertEquals(
            SearchEmptyStateReason.NoResults,
            resolveSearchEmptyReason(
                sectionCount = 0,
                emptySourceCount = 1,
                failedSourceCount = 2,
                hasPendingAddonManifests = false,
            ),
        )
        assertEquals(
            SearchEmptyStateReason.RequestFailed,
            resolveSearchEmptyReason(
                sectionCount = 0,
                emptySourceCount = 0,
                failedSourceCount = 2,
                hasPendingAddonManifests = false,
            ),
        )
        assertNull(
            resolveSearchEmptyReason(
                sectionCount = 1,
                emptySourceCount = 0,
                failedSourceCount = 2,
                hasPendingAddonManifests = false,
            ),
        )
        assertNull(
            resolveSearchEmptyReason(
                sectionCount = 0,
                emptySourceCount = 0,
                failedSourceCount = 2,
                hasPendingAddonManifests = true,
            ),
        )
    }

    @Test
    fun `failed request state is not reused`() {
        assertFalse(
            canReuseRequestState(
                forceRefresh = false,
                requestKey = "same",
                cachedRequestKey = "same",
                previousFailed = true,
            ),
        )
    }

    @Test
    fun `single character query does not search`() {
        try {
            SearchRepository.reset()
            SearchRepository.search(query = "a", addons = emptyList())
            assertFalse(SearchRepository.uiState.value.isLoading)
            assertNull(SearchRepository.uiState.value.emptyStateReason)
        } finally {
            SearchRepository.reset()
        }
    }

    @Test
    fun `failed discover load more keeps nextSkip but stops auto loading`() {
        val failed = DiscoverUiState(nextSkip = 100, loadMoreFailed = true)
        // nextSkip preserved for the manual footer retry, while
        // canLoadMore=false prevents the scroll loader retry-looping.
        assertEquals(100, failed.nextSkip)
        assertFalse(failed.canLoadMore)
        assertTrue(failed.copy(loadMoreFailed = false).canLoadMore)
    }

    @Test
    fun `search fan-out source count is bounded`() {
        assertEquals(32, searchSourceCap(performanceMode = false))
        assertEquals(16, searchSourceCap(performanceMode = true))
        assertTrue(discoverSourceCap(performanceMode = true) < discoverSourceCap(performanceMode = false))
    }

    @Test
    fun `query is trimmed and length bounded`() {
        assertEquals("dune", normalizeSearchQuery("  dune  "))
        assertEquals(SEARCH_MAX_QUERY_LENGTH, normalizeSearchQuery("x".repeat(500)).length)
    }

    @Test
    fun `legacy discover key without manifest hash still resolves`() {
        val current = discoverCatalog(key = "addon:12345:movie:top", type = "movie")
        val other = discoverCatalog(key = "addon:67890:movie:top", type = "movie")
        // Stored pre-hash selection resolves to the first matching catalog;
        // an exact hashed key still wins over the legacy match.
        assertEquals(
            current,
            resolveDiscoverCatalog(listOf(current, other), "addon:movie:top", null),
        )
        assertEquals(
            other,
            resolveDiscoverCatalog(listOf(current, other), other.key, null),
        )
    }

    private fun discoverCatalog(key: String, type: String): DiscoverCatalogOption =
        DiscoverCatalogOption(
            key = key,
            addonName = "Addon",
            manifestUrl = "https://example.com/manifest.json",
            type = type,
            catalogId = key,
            catalogName = key,
        )
}
