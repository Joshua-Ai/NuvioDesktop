package com.nuvio.app.features.home

import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.home.components.collectionCardBaseImageUrl
import com.nuvio.app.features.home.components.homeHeroTrailerMaxHeight
import com.nuvio.app.features.tracking.RewatchRunPosition
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class HomePerfBoundsTest {
    @Test
    fun `catalog fan-out halves in performance mode and tightens during playback`() {
        assertEquals(4, homeCatalogFetchBatchSize(performanceMode = false, playbackActive = false))
        assertEquals(2, homeCatalogFetchBatchSize(performanceMode = true, playbackActive = false))
        assertEquals(2, homeCatalogFetchBatchSize(performanceMode = false, playbackActive = true))
        assertEquals(1, homeCatalogFetchBatchSize(performanceMode = true, playbackActive = true))
    }

    @Test
    fun `desktop row completion is bounded in performance mode`() {
        assertEquals(64, desktopHomeRowItemLimit(performanceMode = false))
        assertEquals(32, desktopHomeRowItemLimit(performanceMode = true))
        assertEquals(4, desktopHomeRowMaxPages(performanceMode = false))
        assertEquals(2, desktopHomeRowMaxPages(performanceMode = true))
    }

    @Test
    fun `hero trailer is always capped`() {
        assertEquals(1080, homeHeroTrailerMaxHeight(performanceModeEnabled = false))
        assertEquals(720, homeHeroTrailerMaxHeight(performanceModeEnabled = true))
    }

    @Test
    fun `hero selection returns distinct items up to the limit from a large pool`() {
        val candidates = (1..500).map { index ->
            MetaPreview(id = "tt${index % 250}", type = "movie", name = "Movie $index")
        }

        val selected = selectHomeHeroItems(candidates, Random(42), limit = 8)

        assertEquals(8, selected.size)
        assertEquals(8, selected.map(MetaPreview::stableKey).distinct().size)
        assertTrue(selectHomeHeroItems(candidates, Random(42), limit = 0).isEmpty())
        assertEquals(
            3,
            selectHomeHeroItems(candidates.take(3), Random(42), limit = 8).size,
        )
    }

    @Test
    fun `hidden series cannot re-enter continue watching via a rewatch run`() {
        val result = buildHomeNextUpSeedCandidates(
            progressEntries = emptyList(),
            watchedItems = emptyList(),
            providerOwnsCompletedHistory = true,
            preferFurthestEpisode = true,
            nowEpochMs = 10_000L,
            isContentHidden = { contentId -> contentId == "hidden-show" },
            simklRewatchRuns = listOf(
                RewatchRunPosition(
                    contentId = "hidden-show",
                    seasonNumber = 1,
                    episodeNumber = 2,
                    markedAtEpochMs = 9_000L,
                ),
                RewatchRunPosition(
                    contentId = "visible-show",
                    seasonNumber = 1,
                    episodeNumber = 2,
                    markedAtEpochMs = 9_000L,
                ),
                RewatchRunPosition(
                    contentId = "specials-show",
                    seasonNumber = 0,
                    episodeNumber = 2,
                    markedAtEpochMs = 9_000L,
                ),
            ),
        )

        assertEquals(listOf("visible-show"), result.map { it.content.id })
    }

    @Test
    fun `partial failure banner shows only after a load with failures`() {
        assertTrue(shouldShowHomePartialFailureBanner(failedCatalogCount = 2, isLoading = false))
        assertFalse(shouldShowHomePartialFailureBanner(failedCatalogCount = 0, isLoading = false))
        assertFalse(shouldShowHomePartialFailureBanner(failedCatalogCount = 2, isLoading = true))
    }

    @Test
    fun `collection card base layer prefers the static cover over the gif`() {
        assertEquals(
            "https://example.com/cover.jpg",
            collectionCardBaseImageUrl("https://example.com/focus.gif", "https://example.com/cover.jpg"),
        )
        assertEquals(
            "https://example.com/focus.gif",
            collectionCardBaseImageUrl("https://example.com/focus.gif", null),
        )
        assertEquals(
            "https://example.com/focus.gif",
            collectionCardBaseImageUrl("https://example.com/focus.gif", "  "),
        )
    }

    @Test
    fun `snapshot target redacts manifest url and connection id`() {
        val addonSection = HomeCatalogSection(
            key = "com.example.addon:movie:top",
            title = "Top",
            subtitle = "Example",
            addonName = "Example",
            target = CatalogTarget.Addon(
                manifestUrl = "https://example.com/secret-key/manifest.json",
                contentType = "movie",
                catalogId = "top",
            ),
            items = emptyList(),
        )
        val addonSnapshot = addonSection.toSnapshotTarget()
        assertNull(addonSnapshot?.manifestUrl)
        assertEquals("com.example.addon", addonSnapshot?.addonId)

        val serverSection = addonSection.copy(
            target = CatalogTarget.Server(
                connectionId = "private-server-id",
                libraryId = "movies",
                contentType = "movie",
            ),
        )
        assertNull(serverSection.toSnapshotTarget()?.connectionId)
    }

    @Test
    fun `snapshot target resolves from the current definition only when redacted`() {
        val definition = HomeCatalogDefinition(
            key = "com.example.addon:movie:top",
            defaultTitle = "Top",
            catalogName = "Top",
            addonName = "Example",
            manifestUrl = "https://example.com/secret-key/manifest.json",
            type = "movie",
            catalogId = "top",
            supportsPagination = false,
            descriptorSignature = "sig",
        )
        val redacted = HomeCatalogSection(
            key = definition.key,
            title = "Top",
            subtitle = "Example",
            addonName = "Example",
            target = CatalogTarget.Addon(manifestUrl = "", contentType = "movie", catalogId = "top"),
            items = emptyList(),
        )
        val resolved = redacted.resolveSnapshotTarget(definition)
        assertEquals(
            "https://example.com/secret-key/manifest.json",
            (resolved.target as CatalogTarget.Addon).manifestUrl,
        )
        // Already-resolved and unmatched sections keep identity for skipping.
        assertSame(resolved, resolved.resolveSnapshotTarget(definition))
        assertSame(redacted, redacted.resolveSnapshotTarget(null))
    }
}
