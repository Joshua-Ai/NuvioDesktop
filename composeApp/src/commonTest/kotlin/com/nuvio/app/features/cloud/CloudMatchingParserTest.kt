package com.nuvio.app.features.cloud

import com.nuvio.app.features.debrid.DebridProvider
import com.nuvio.app.features.debrid.DebridServiceCredential
import com.nuvio.app.features.library.buildCloudPosterEntries
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CloudMatchingParserTest {

    @Test
    fun `series lookup key includes year so remakes do not collide`() {
        val original = assertNotNull(parseCloudTitle("The Show 1999 S01E01.mkv"))
        val remake = assertNotNull(parseCloudTitle("The Show 2024 S01E01.mkv"))
        // Normalized title segment: leading article collapsed.
        assertEquals("tv|show|1999", original.lookupKey)
        assertEquals("tv|show|2024", remake.lookupKey)
        assertEquals("tv|the show|", original.legacyLookupKey)
        assertTrue("tv|the show|1999" in original.legacyLookupKeys)
    }

    @Test
    fun `multi episode files cover their episode range`() {
        val parsed = assertNotNull(parseCloudTitle("Show S01E01E02 1080p.mkv"))
        assertEquals(1, parsed.episode)
        assertEquals(2, parsed.episodeEnd)
        assertTrue(parsed.coversEpisode(1, 1))
        assertTrue(parsed.coversEpisode(1, 2))
        assertTrue(!parsed.coversEpisode(1, 3))
        assertTrue(!parsed.coversEpisode(2, 1))

        val dashed = assertNotNull(parseCloudTitle("Show S02E03-E04.mkv"))
        assertEquals(3, dashed.episode)
        assertEquals(4, dashed.episodeEnd)
    }

    @Test
    fun `year in title does not shadow the release year`() {
        val parsed = assertNotNull(parseCloudTitle("2012 2009 1080p.mkv"))
        assertEquals("2012", parsed.title)
        assertEquals(2009, parsed.year)
    }

    @Test
    fun `parser misclassification shapes from cloud audit`() {
        // Year after a dash is not an anime episode.
        val dune = assertNotNull(parseCloudTitle("Dune - 2021.mkv"))
        assertEquals("Dune", dune.title)
        assertEquals(2021, dune.year)
        assertTrue(!dune.isSeries)
        // Real anime numbering still parses as an episode.
        val anime = assertNotNull(parseCloudTitle("[Group] Show - 12 [1080p].mkv"))
        assertEquals("Show", anime.title)
        assertEquals(12, anime.episode)
        assertTrue(anime.isSeries)
        // Daily shows named by air date are series, season = air year.
        val daily = assertNotNull(parseCloudTitle("The Daily Show 2024.01.15 1080p.mkv"))
        assertEquals("The Daily Show", daily.title)
        assertEquals(2024, daily.season)
        assertTrue(daily.isSeries)
        // Ambiguous stop words inside a title do not truncate it.
        val complete = assertNotNull(parseCloudTitle("A Complete Unknown 2024.mkv"))
        assertEquals("A Complete Unknown", complete.title)
        assertEquals(2024, complete.year)
        // ...but still act as release tags after a season marker.
        val pack = assertNotNull(parseCloudTitle("Some Show S01 Complete 1080p.mkv"))
        assertEquals("Some Show", pack.title)
        assertEquals(1, pack.season)
        // Leading numeric parenthesis is part of the title.
        val days = assertNotNull(parseCloudTitle("(500) Days of Summer 2009.mkv"))
        assertEquals("500 Days of Summer", days.title)
        assertEquals(2009, days.year)
        // Bare generic filenames carry no title (folder parse stands in).
        assertNull(parseCloudTitle("movie.mkv"))
        assertNull(parseCloudTitle("video.mp4"))
        assertEquals("Video", assertNotNull(parseCloudTitle("Video 2024.mkv")).title)
    }

    @Test
    fun `match scoring prefers exact title and year over first result`() {
        val parsed = CloudParsedTitle(
            title = "Dune", year = 2021, season = null, episode = null, isSeries = false,
        )
        val candidates = listOf(
            CloudMatchCandidate(listOf("Dune"), 1984, "old"),
            CloudMatchCandidate(listOf("Dune Part Two"), 2024, "sequel"),
            CloudMatchCandidate(listOf("Dune"), 2021, "new"),
        )
        assertEquals("new", bestCloudMatch(parsed, candidates))
    }

    @Test
    fun `match scoring leaves unrelated results unmatched`() {
        val parsed = CloudParsedTitle(
            title = "Obscure Film", year = 2020, season = null, episode = null, isSeries = false,
        )
        val candidates = listOf(
            CloudMatchCandidate(listOf("Completely Different"), 2020, "wrong"),
        )
        assertNull(bestCloudMatch(parsed, candidates))
    }

    @Test
    fun `lookup keys fold diacritics punctuation and articles`() {
        fun key(name: String) = assertNotNull(parseCloudTitle(name)).lookupKey
        assertEquals(key("Amelie 2001.mkv"), key("Amélie 2001.mkv"))
        assertEquals(key("Leon 1994.mkv"), key("Léon 1994.mkv"))
        assertEquals(key("Spider-Man 2002.mkv"), key("Spider Man 2002.mkv"))
        assertEquals(key("The Matrix 1999.mkv"), key("Matrix 1999.mkv"))
        assertEquals("movie|amelie|2001", key("Amélie 2001.mkv"))
    }

    @Test
    fun `match scoring requires word boundaries for short titles`() {
        fun match(title: String, year: Int?, candidate: String, candidateYear: Int?) =
            bestCloudMatch(
                CloudParsedTitle(title, year, null, null, isSeries = false),
                listOf(CloudMatchCandidate(listOf(candidate), candidateYear, "hit")),
            )
        // Raw substring matches that used to pass the threshold.
        assertNull(match("Us", 2019, "House", 2019))
        assertNull(match("Up", 2009, "Upstairs", 2009))
        assertNull(match("Her", 2013, "Hereditary", 2018))
        assertEquals("hit", match("Us", 2019, "Us", 2019))
        // Sequel containment: only an exact year match lets it pass.
        assertNull(match("Dune", 2021, "Dune Part Two", 2024))
        assertNull(match("Dune", null, "Dune Part Two", 2024))
        // Exact title, far-off year: a remake, not this file.
        assertNull(match("Dune", 2021, "Dune", 1984))
        assertEquals("hit", match("Dune", 2021, "Dune", 2020))
    }

    @Test
    fun `match scoring folds diacritics and tolerates series season year`() {
        val amelie = CloudParsedTitle("Amelie", 2001, null, null, isSeries = false)
        assertEquals(
            "hit",
            bestCloudMatch(amelie, listOf(CloudMatchCandidate(listOf("Amélie"), 2001, "hit"))),
        )
        val show = CloudParsedTitle("The Show", 2024, 2, 1, isSeries = true)
        assertEquals(
            "hit",
            bestCloudMatch(show, listOf(CloudMatchCandidate(listOf("The Show"), 2022, "hit"))),
        )
    }

    @Test
    fun `poster entries split multi title folders per title`() {
        val folder = CloudLibraryItem(
            providerId = "webdav", providerName = "NAS", id = "folder",
            type = CloudLibraryItemType.Torrent, name = "Movies",
            files = listOf(
                CloudLibraryFile(id = "1", name = "Dune 2021.mkv"),
                CloudLibraryFile(id = "2", name = "Arrival 2016.mkv"),
            ),
        )
        val duneKey = assertNotNull(parseCloudTitle("Dune 2021.mkv")).lookupKey
        val metas = mapOf(
            duneKey to CloudTitleMeta(tmdbId = 438631, type = "movie", name = "Dune", year = 2021),
        )
        val entries = buildCloudPosterEntries(listOf(folder), metas)
        assertEquals(2, entries.size)
        val dune = entries.single { it.meta?.tmdbId == 438631 }
        val arrival = entries.single { it.meta == null }
        assertEquals("Arrival", arrival.parsedTitle)
        // Fix-match keys are scoped to each entry's own title.
        assertTrue(dune.lookupKeys.all { "dune" in it })
        assertTrue(arrival.lookupKeys.all { "arrival" in it })
    }

    @Test
    fun `webdav playback always re-resolves so auth headers are sent`() = runBlocking {
        val provider = DebridProvider(id = "webdav-abc", displayName = "NAS", shortName = "NAS")
        var resolveCalls = 0
        val api = object : CloudLibraryProviderApi {
            override val provider: DebridProvider = provider
            override fun handles(providerId: String): Boolean = isWebDavProviderId(providerId)
            override suspend fun listItems(apiKey: String): Result<List<CloudLibraryItem>> =
                Result.success(emptyList())

            override suspend fun resolvePlayback(
                apiKey: String,
                item: CloudLibraryItem,
                file: CloudLibraryFile,
            ): CloudLibraryPlaybackResult {
                resolveCalls += 1
                return CloudLibraryPlaybackResult.Success(
                    url = file.id.orEmpty(),
                    headers = mapOf("Authorization" to "Basic dXNlcjpwYXNz"),
                )
            }
        }
        val store = CloudLibraryStore(
            credentialsProvider = { listOf(DebridServiceCredential(provider, "token")) },
            providerApis = listOf(api),
        )
        val file = CloudLibraryFile(
            id = "https://nas.example/movie.mkv",
            name = "movie.mkv",
            playbackUrl = "https://nas.example/movie.mkv",
            playbackUrlResolvedAtMs = kotlin.time.Clock.System.now().toEpochMilliseconds(),
        )
        val item = CloudLibraryItem(
            providerId = provider.id,
            providerName = provider.displayName,
            id = "item",
            type = CloudLibraryItemType.File,
            name = "movie",
            files = listOf(file),
        )
        val first = store.resolvePlayback(item, file)
        val second = store.resolvePlayback(item, file)
        assertEquals(2, resolveCalls)
        assertTrue(first is CloudLibraryPlaybackResult.Success && first.headers.isNotEmpty())
        assertTrue(second is CloudLibraryPlaybackResult.Success && second.headers.isNotEmpty())
    }
}
