package com.nuvio.app.features.publicmetadb

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PublicMetaDB had zero tests (swarm3/test-gaps.md #5). Pure mapping
 * layer only: media-type/ID normalization, timestamp and TMDB-id
 * coercion of the API's loose payload shapes, and error mapping. The
 * API-key auth flow still needs a mock-engine test.
 */
class PublicMetaDbMappingTest {

    private fun jsonObject(raw: String): JsonObject =
        Json.parseToJsonElement(raw) as JsonObject

    @Test
    fun mediaTypeNormalization() {
        assertEquals(PublicMetaDbMediaType.MOVIE, normalizePublicMetaDbMediaType("movie"))
        assertEquals(PublicMetaDbMediaType.MOVIE, normalizePublicMetaDbMediaType(" Movies "))
        assertEquals(PublicMetaDbMediaType.MOVIE, normalizePublicMetaDbMediaType("film"))
        assertEquals(PublicMetaDbMediaType.TV, normalizePublicMetaDbMediaType("tv"))
        assertEquals(PublicMetaDbMediaType.TV, normalizePublicMetaDbMediaType("series"))
        assertEquals(PublicMetaDbMediaType.TV, normalizePublicMetaDbMediaType(null))
        assertEquals("movie", publicMetaDbContentType("movie"))
        assertEquals("series", publicMetaDbContentType("tv"))
        assertEquals("movie:42", publicMetaDbMediaKey("film", 42L))
        assertTrue(publicMetaDbTypeMatches("movie", "movie"))
        assertFalse(publicMetaDbTypeMatches("movie", "series"))
        assertTrue(publicMetaDbTypeMatches("tv", null))
    }

    @Test
    fun contentIdAndAliasesPreferImdb() {
        val media = PublicMetaDbMedia(
            tmdbId = 42L, mediaType = "tv", title = "A Show",
            imdb = "tt1234567", tvdb = 7L,
        )
        assertEquals("tt1234567", media.contentId())
        assertEquals(listOf("tt1234567", "tmdb:42", "tvdb:7"), media.aliases())
        assertEquals("tv:42", media.key)
        assertFalse(media.isMovie)
        assertEquals("publicmetadb:tv:42", media.providerItemId())

        val noImdb = media.copy(imdb = "not-an-imdb-id", tvdb = null)
        assertEquals("tmdb:42", noImdb.contentId())
        assertEquals(listOf("tmdb:42"), noImdb.aliases())
    }

    @Test
    fun contentIdNormalizationHandlesTypedPrefixes() {
        assertEquals("tt1234567", normalizePublicMetaDbContentId(" TT1234567:1:2 "))
        assertEquals("tmdb:42", normalizePublicMetaDbContentId("tmdb:movie:42"))
        assertEquals("tmdb:42", normalizePublicMetaDbContentId("tmdb:tv:42"))
        assertEquals("tmdb:42", normalizePublicMetaDbContentId("TMDB:42"))
        assertEquals("tt1234567", normalizePublicMetaDbContentId("imdb:tt1234567"))
    }

    @Test
    fun mergeMissingFillsOnlyBlankFields() {
        val sparse = PublicMetaDbMedia(tmdbId = 42L, mediaType = "movie", title = " ", genres = emptyList())
        val rich = PublicMetaDbMedia(
            tmdbId = 42L, mediaType = "movie", title = "Film", year = 2020,
            imdb = "tt1234567", posterPath = "/p.jpg", genres = listOf("Drama"),
            runtimeMinutes = 90,
        )
        val merged = sparse.mergeMissing(rich)
        assertEquals("Film", merged.title)
        assertEquals(2020, merged.year)
        assertEquals("tt1234567", merged.imdb)
        assertEquals(listOf("Drama"), merged.genres)
        // Existing values win over the merge source.
        assertEquals("Film", rich.mergeMissing(sparse).title)
        assertEquals("https://image.tmdb.org/t/p/w500/p.jpg", rich.posterUrl())
        assertNull(sparse.posterUrl())
    }

    @Test
    fun tmdbIdCoercionAcrossPayloadShapes() {
        assertEquals(42L, jsonObject("""{"tmdb_id": 42}""").publicMetaDbTmdbId())
        assertEquals(42L, jsonObject("""{"tmdbId": "42"}""").publicMetaDbTmdbId())
        assertEquals(42L, jsonObject("""{"ids": {"tmdb": 42}}""").publicMetaDbTmdbId())
        assertEquals(42L, jsonObject("""{"media": {"tmdb_id": 42}}""").publicMetaDbTmdbId())
        // Typed id objects resolve against the requested media type.
        val typed = jsonObject("""{"tmdb": {"movie": 1, "tv": 2}}""")
        assertEquals(1L, typed.publicMetaDbTmdbId("movie"))
        assertEquals(2L, typed.publicMetaDbTmdbId("tv"))
        assertEquals(42L, jsonObject("""{"tmdb_id": [null, 42]}""").publicMetaDbTmdbId())
        assertNull(jsonObject("""{"tmdb_id": 0}""").publicMetaDbTmdbId())
        assertNull(jsonObject("""{"tmdb_id": -5}""").publicMetaDbTmdbId())
        assertNull(jsonObject("""{}""").publicMetaDbTmdbId())
    }

    @Test
    fun timestampParsing() {
        assertEquals(1_767_268_800_000L, parsePublicMetaDbTimestamp("1767268800"))
        assertEquals(1_767_268_800_000L, parsePublicMetaDbTimestamp("1767268800000"))
        assertEquals(1_767_268_800_000L, parsePublicMetaDbTimestamp("2026-01-01T12:00:00Z"))
        assertEquals(1_767_268_800_000L, parsePublicMetaDbTimestamp("2026-01-01 12:00:00"))
        assertEquals(1_767_225_600_000L, parsePublicMetaDbTimestamp("2026-01-01"))
        assertNull(parsePublicMetaDbTimestamp(null))
        assertNull(parsePublicMetaDbTimestamp(""))
        assertNull(parsePublicMetaDbTimestamp("0"))
        assertNull(parsePublicMetaDbTimestamp("not-a-date"))
    }

    @Test
    fun looseScalarCoercion() {
        val obj = jsonObject(
            """{"a": "true", "b": "0", "c": "null", "d": "  padded  ", "e": "1.5"}""",
        )
        assertEquals(true, obj.publicMetaDbBoolean("a"))
        assertEquals(false, obj.publicMetaDbBoolean("b"))
        assertNull(obj.publicMetaDbBoolean("c"))
        assertNull(obj.publicMetaDbString("c"))
        assertEquals("padded", obj.publicMetaDbString("d"))
        assertEquals(1.5, obj.publicMetaDbDouble("e"))
        assertEquals("padded", obj.publicMetaDbFirstString("missing", "d"))
    }

    @Test
    fun syncErrorMappingAndKeyHint() {
        assertEquals(
            PublicMetaDbSyncError.AUTHORIZATION_REVOKED,
            PublicMetaDbAuthException(PublicMetaDbAuthError.INVALID_KEY).toPublicMetaDbSyncError(),
        )
        assertEquals(PublicMetaDbSyncError.RATE_LIMIT, PublicMetaDbApiException(429).toPublicMetaDbSyncError())
        assertEquals(PublicMetaDbSyncError.BLOCKED, PublicMetaDbApiException(403).toPublicMetaDbSyncError())
        assertEquals(PublicMetaDbSyncError.UNAVAILABLE, PublicMetaDbApiException(500).toPublicMetaDbSyncError())
        // Only the last four characters of the key are ever shown as a hint.
        assertEquals("wxyz", publicMetaDbKeyHint("  secret-key-wxyz "))
        assertEquals("abc", publicMetaDbKeyHint("abc"))
    }
}
