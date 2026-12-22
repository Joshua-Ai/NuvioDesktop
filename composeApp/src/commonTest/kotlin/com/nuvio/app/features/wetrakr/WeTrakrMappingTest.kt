package com.nuvio.app.features.wetrakr

import com.nuvio.app.features.tracking.TrackingExternalIds
import com.nuvio.app.features.tracking.TrackingListStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * WeTrakr had zero tests (swarm3/test-gaps.md #5). These cover the pure
 * mapping layer — status/ID/type conversion and payload parsing — that
 * every sync read/write depends on; the device-code auth flow itself
 * still needs a mock-engine test.
 */
class WeTrakrMappingTest {

    private fun jsonObject(raw: String): JsonObject =
        Json.parseToJsonElement(raw) as JsonObject

    @Test
    fun statusMappingRoundTripsAndDegradesForMovies() {
        assertEquals(WeTrakrStatus.PLANNING, weTrakrStatusFor(TrackingListStatus.PLAN_TO_WATCH, isMovie = true))
        assertEquals(WeTrakrStatus.WATCHED, weTrakrStatusFor(TrackingListStatus.COMPLETED, isMovie = false))
        assertEquals(WeTrakrStatus.DROPPED, weTrakrStatusFor(TrackingListStatus.DROPPED, isMovie = true))
        assertEquals(WeTrakrStatus.WATCHING, weTrakrStatusFor(TrackingListStatus.WATCHING, isMovie = false))
        assertEquals(WeTrakrStatus.PAUSED, weTrakrStatusFor(TrackingListStatus.ON_HOLD, isMovie = false))
        // Movies have no watching/paused state on WeTrakr.
        assertEquals(WeTrakrStatus.PLANNING, weTrakrStatusFor(TrackingListStatus.WATCHING, isMovie = true))
        assertEquals(WeTrakrStatus.PLANNING, weTrakrStatusFor(TrackingListStatus.ON_HOLD, isMovie = true))

        assertEquals(
            TrackingListStatus.COMPLETED,
            weTrakrStatusDefinitionFor("WATCHED")?.trackingStatus,
        )
        // "waiting" is read-only: known, but not a membership destination
        // and not writable.
        val waiting = weTrakrStatusDefinitionFor(WeTrakrStatus.WAITING)
        assertEquals(null, waiting?.trackingStatus)
        assertFalse(waiting?.isMembershipDestination ?: true)
        assertTrue(WeTrakrStatus.WAITING in WeTrakrStatus.showStatuses)
        assertFalse(WeTrakrStatus.WAITING in WeTrakrStatus.writableShowStatuses)
        assertNull(weTrakrStatusDefinitionFor("bogus"))
        assertNull(weTrakrStatusDefinitionFor(null))
        assertEquals(
            WeTrakrStatus.PLANNING,
            weTrakrStatusDefinition("wetrakr:status:planning")?.status,
        )
    }

    @Test
    fun contentIdPrefersImdbThenTmdbThenTvdb() {
        val all = WeTrakrIds(imdb = "tt1234567", tmdb = 42L, tvdb = 7L)
        assertEquals("tt1234567", all.contentId())
        assertEquals(listOf("tt1234567", "tmdb:42", "tvdb:7"), all.aliases())
        assertEquals("tmdb:42", WeTrakrIds(tmdb = 42L, tvdb = 7L).contentId())
        assertEquals("tvdb:7", WeTrakrIds(imdb = "  ", tvdb = 7L).contentId())
        assertNull(WeTrakrIds().contentId())
        assertFalse(WeTrakrIds().hasAny)
        assertTrue(all.hasAny)
    }

    @Test
    fun externalIdsConversionRejectsNonImdbAndNonNumericTvdb() {
        val ids = TrackingExternalIds(imdb = "tt1234567", tmdb = 42L, tvdb = "7")
            .toWeTrakrIds()
        assertEquals(WeTrakrIds(imdb = "tt1234567", tmdb = 42L, tvdb = 7L), ids)
        assertEquals(
            TrackingExternalIds(imdb = "tt1234567", tmdb = 42L, tvdb = "7"),
            ids.toTrackingExternalIds(),
        )
        val rejected = TrackingExternalIds(imdb = "nm123", tvdb = "not-a-number").toWeTrakrIds()
        assertNull(rejected.imdb)
        assertNull(rejected.tvdb)
    }

    @Test
    fun contentIdNormalization() {
        assertEquals("tt1234567", normalizeWeTrakrContentId(" TT1234567:1:2 "))
        assertEquals("tmdb:42", normalizeWeTrakrContentId("TMDB:42"))
        assertEquals("tvdb:7", normalizeWeTrakrContentId("tvdb:7:extra"))
        assertEquals("tt1234567", normalizeWeTrakrContentId("imdb:tt1234567"))
        assertEquals("show:tmdb:42", weTrakrShowKey("TMDB:42"))
    }

    @Test
    fun typeMatching() {
        assertTrue(weTrakrTypeMatches(isMovie = true, contentType = "movie"))
        assertTrue(weTrakrTypeMatches(isMovie = true, contentType = "film"))
        assertFalse(weTrakrTypeMatches(isMovie = false, contentType = "movie"))
        assertTrue(weTrakrTypeMatches(isMovie = false, contentType = "series"))
        assertTrue(weTrakrTypeMatches(isMovie = true, contentType = null))
        assertTrue(weTrakrTypeMatches(isMovie = false, contentType = " "))
    }

    @Test
    fun parseMediaFromPayloadShapes() {
        val media = parseWeTrakrMedia(
            jsonObject(
                """
                {"id": 99, "type": "SHOW", "name": "A Show", "first_air_date": "2020-05-01",
                 "ids": {"imdb": "tt7654321", "tmdb": "123", "tvdb": 0},
                 "poster_path": "/poster.jpg", "runtime": 45,
                 "genres": ["Drama", {"name": "Comedy"}, {}]}
                """.trimIndent(),
            ),
        )
        assertEquals(99L, media?.id)
        assertEquals("show", media?.type)
        assertEquals("A Show", media?.displayTitle())
        assertEquals(2020, media?.year)
        // Non-positive provider ids are dropped, string ids are coerced.
        assertEquals(WeTrakrIds(imdb = "tt7654321", tmdb = 123L, tvdb = null), media?.ids)
        assertEquals("https://image.tmdb.org/t/p/w500/poster.jpg", media?.posterUrl())
        assertEquals(listOf("Drama", "Comedy"), media?.genres)
        assertEquals(45, media?.runtimeMinutes)
        assertEquals("wetrakr:show:99", media?.providerItemId())
        assertEquals("series", media?.contentType)

        // Fallback type is used when the payload omits it; no id, no media.
        assertEquals(
            "movie",
            parseWeTrakrMedia(jsonObject("""{"id": 1, "title": "Film"}"""), fallbackType = "movie")?.type,
        )
        assertNull(parseWeTrakrMedia(jsonObject("""{"title": "No id"}"""), fallbackType = "movie"))
        assertNull(parseWeTrakrMedia(jsonObject("""{"id": 1}""")))
        assertNull(parseWeTrakrMedia(null))
    }

    @Test
    fun epochParsingHandlesSecondsMillisAndIso() {
        val obj = jsonObject(
            """{"seconds": 1767268800, "millis": 1767268800000,
                "iso": "2026-01-01T12:00:00Z", "date": "2026-01-01", "zero": 0}""",
        )
        assertEquals(1_767_268_800_000L, obj.weTrakrEpochMs("seconds"))
        assertEquals(1_767_268_800_000L, obj.weTrakrEpochMs("millis"))
        assertEquals(1_767_268_800_000L, obj.weTrakrEpochMs("iso"))
        assertEquals(1_767_225_600_000L, obj.weTrakrEpochMs("date"))
        assertNull(obj.weTrakrEpochMs("zero"))
        assertNull(obj.weTrakrEpochMs("missing"))
        // First usable key wins.
        assertEquals(1_767_268_800_000L, obj.weTrakrEpochMs("missing", "seconds"))
    }

    @Test
    fun syncErrorMapping() {
        assertEquals(
            WeTrakrSyncError.AUTHORIZATION_REVOKED,
            WeTrakrAuthException(WeTrakrAuthError.AUTHORIZATION_REVOKED).toWeTrakrSyncError(),
        )
        assertEquals(WeTrakrSyncError.RATE_LIMIT, WeTrakrApiException(429).toWeTrakrSyncError())
        assertEquals(WeTrakrSyncError.PLAN_LIMIT, WeTrakrApiException(420).toWeTrakrSyncError())
        assertEquals(WeTrakrSyncError.PLAN_LIMIT, WeTrakrApiException(426).toWeTrakrSyncError())
        assertEquals(WeTrakrSyncError.UNAVAILABLE, WeTrakrApiException(500).toWeTrakrSyncError())
        assertEquals(WeTrakrSyncError.UNAVAILABLE, RuntimeException("boom").toWeTrakrSyncError())
    }

    @Test
    fun storedAuthAndDeviceCodeNeverLeakThroughToString() {
        // These objects hold reusable tokens; log lines interpolate them.
        val stored = WeTrakrStoredAuth(accessToken = "access-secret", refreshToken = "refresh-secret")
        assertFalse(stored.toString().contains("secret"))
        val pending = WeTrakrDeviceAuthorization(
            deviceCode = "device-secret", userCode = "ABCD",
            verificationUrl = "https://example.invalid", expiresAtEpochMs = 1L,
        )
        assertFalse(pending.toString().contains("device-secret"))
    }
}
