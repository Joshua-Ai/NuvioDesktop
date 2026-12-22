package com.nuvio.app.features.library

import com.nuvio.app.features.cloud.CloudLibraryItem
import com.nuvio.app.features.cloud.CloudLibraryItemType
import com.nuvio.app.features.cloud.CloudTitleMeta
import kotlin.test.Test
import kotlin.test.assertEquals

class CloudLibraryFiltersTest {

    @Test
    fun `unmatched items stay visible under unwatched but not other filters`() {
        val unmatched = item("unmatched")
        val matched = item("matched")
        val metas = mapOf(matched.stableKey to listOf(meta(tmdbId = 1, genreIds = listOf(28), year = 2020)))
        val items = listOf(unmatched, matched)
        val isWatched = { _: CloudTitleMeta -> false }

        assertEquals(
            items,
            items.filterByMeta(
                metas,
                CloudLibraryMetaFilter(watched = LibraryWatchedFilter.UNWATCHED),
                isWatched,
            ),
        )
        assertEquals(
            emptyList(),
            items.filterByMeta(
                metas,
                CloudLibraryMetaFilter(watched = LibraryWatchedFilter.WATCHED),
                isWatched,
            ),
        )
        assertEquals(
            listOf(matched),
            items.filterByMeta(metas, CloudLibraryMetaFilter(genreId = 28), isWatched),
        )
    }

    @Test
    fun `facet counts count cloud items not distinct titles`() {
        // Same title in two cloud items: the filtered list shows both,
        // so the genre/year counts must say 2, not 1.
        val first = item("first")
        val second = item("second")
        val shared = meta(tmdbId = 1, genreIds = listOf(28), year = 2020)
        val metas = mapOf(
            first.stableKey to listOf(shared),
            second.stableKey to listOf(shared),
        )

        val facets = cloudLibraryFacets(
            items = listOf(first, second),
            metasByItem = metas,
            filter = CloudLibraryMetaFilter(),
            isWatched = { false },
        )

        assertEquals(listOf(28 to 2), facets.genres)
        assertEquals(listOf(2020 to 2), facets.years)
    }

    private fun item(id: String): CloudLibraryItem =
        CloudLibraryItem(
            providerId = "provider",
            providerName = "Provider",
            id = id,
            type = CloudLibraryItemType.Torrent,
            name = id,
        )

    private fun meta(tmdbId: Int, genreIds: List<Int>, year: Int): CloudTitleMeta =
        CloudTitleMeta(tmdbId = tmdbId, type = "movie", year = year, genreIds = genreIds)
}
