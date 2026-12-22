package com.nuvio.app.features.collection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import com.nuvio.app.features.home.MetaPreview
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CollectionRepositoryTest {
    @Test
    fun `deduplication keeps stable order and latest collection value`() {
        val collections = listOf(
            Collection(id = "duplicate", title = "Old value"),
            Collection(id = "other", title = "Other"),
            Collection(id = "duplicate", title = "Latest value"),
        )

        val result = collections.deduplicatedById()

        assertEquals(listOf("duplicate", "other"), result.map(Collection::id))
        assertEquals("Latest value", result.first().title)
    }

    @Test
    fun `upsert replaces duplicate collection without changing its position`() {
        val collections = listOf(
            Collection(id = "duplicate", title = "Old value"),
            Collection(id = "other", title = "Other"),
            Collection(id = "duplicate", title = "Stale duplicate"),
        )

        val result = collections.upsertCollectionById(
            Collection(id = "duplicate", title = "Replacement"),
        )

        assertEquals(listOf("duplicate", "other"), result.map(Collection::id))
        assertEquals("Replacement", result.first().title)
    }

    @Test
    fun `import validation caps collection count`() {
        val collections = (1..MAX_COLLECTIONS + 1).map {
            Collection(id = "c$it", title = "Collection $it")
        }
        assertIs<CollectionImportModelError.TooLarge>(validateImportModel(collections))
        assertNull(validateImportModel(collections.take(MAX_COLLECTIONS)))
    }

    @Test
    fun `remote sanitize drops blank and duplicate ids`() {
        val remote = listOf(
            Collection(id = "", title = "Blank id"),
            Collection(
                id = "a",
                title = "A",
                folders = listOf(
                    CollectionFolder(id = "f1", title = "One"),
                    CollectionFolder(id = "f1", title = "Duplicate"),
                    CollectionFolder(id = "", title = "Blank"),
                ),
            ),
            Collection(id = "a", title = "A latest"),
        )
        val sanitized = sanitizeRemoteCollections(remote)
        assertEquals(listOf("a"), sanitized.map(Collection::id))
        assertEquals("A latest", sanitized.single().title)
    }

    @Test
    fun `remote sanitize caps sources and drops structurally invalid ones`() {
        val manySources = (1..MAX_SOURCES_PER_FOLDER + 20).map {
            CollectionSource(provider = "addon", addonId = "a", type = "movie", catalogId = "c$it")
        }
        val remote = listOf(
            Collection(
                id = "a",
                title = "A",
                folders = listOf(
                    CollectionFolder(
                        id = "f1",
                        title = "One",
                        coverEmoji = "x".repeat(200),
                        sources = listOf(
                            CollectionSource(provider = "bogus", addonId = "a", type = "movie", catalogId = "c"),
                            CollectionSource(provider = "tmdb", tmdbSourceType = "NOPE", tmdbId = 1),
                            CollectionSource(provider = "tmdb", tmdbSourceType = "LIST", tmdbId = 0),
                            CollectionSource(provider = "tmdb", tmdbSourceType = "DISCOVER"),
                            CollectionSource(provider = "trakt", traktListId = -1),
                        ) + manySources,
                    ),
                ),
            ),
        )
        val folder = sanitizeRemoteCollections(remote).single().folders.single()
        assertEquals(MAX_SOURCES_PER_FOLDER, folder.sources.size)
        assertTrue(folder.sources.none { it.provider == "bogus" })
        assertEquals(64, folder.coverEmoji?.length)
    }

    @Test
    fun `import validation rejects unknown provider and bad tmdb type`() {
        fun withSource(source: CollectionSource) = listOf(
            Collection(
                id = "a",
                title = "A",
                folders = listOf(CollectionFolder(id = "f", title = "F", sources = listOf(source))),
            ),
        )
        assertIs<CollectionImportModelError.BlankSourceFields>(
            validateImportModel(
                withSource(CollectionSource(provider = "bogus", addonId = "a", type = "movie", catalogId = "c")),
            ),
        )
        assertIs<CollectionImportModelError.BlankSourceFields>(
            validateImportModel(
                withSource(CollectionSource(provider = "tmdb", tmdbSourceType = "LIST", tmdbId = null)),
            ),
        )
        assertNull(
            validateImportModel(
                withSource(CollectionSource(provider = "tmdb", tmdbSourceType = "DISCOVER")),
            ),
        )
    }

    @Test
    fun `all tab merge round-robins sources and dedupes`() {
        fun item(id: String) = MetaPreview(id = id, type = "movie", name = id)
        val tabs = listOf(
            FolderTab(label = "A", items = listOf(item("1"), item("2"), item("3"))),
            FolderTab(label = "B", items = listOf(item("2"), item("4"))),
        )
        assertEquals(
            listOf("1", "2", "4", "3"),
            mergeAllTabItems(tabs).map { it.id },
        )
    }

    @Test
    fun `tmdb id parsing rejects zero and negative`() {
        assertNull(TmdbCollectionSourceResolver.parseTmdbId("0"))
        assertNull(TmdbCollectionSourceResolver.parseTmdbId("-5"))
        assertEquals(42, TmdbCollectionSourceResolver.parseTmdbId("42"))
        assertEquals(
            7,
            TmdbCollectionSourceResolver.parseTmdbId("https://www.themoviedb.org/list/7"),
        )
    }
}
