package com.nuvio.app.features.trakt

import com.nuvio.app.features.tracking.TrackingExternalIds
import com.nuvio.app.features.tracking.TrackingMediaKind
import com.nuvio.app.features.tracking.TrackingRatingScope
import com.nuvio.app.features.tracking.TrackingRatingTarget
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TraktRatingsProviderTest {
    @Test
    fun `all scopes are supported and need Trakt-addressable ids`() {
        assertEquals(TrackingRatingScope.entries.toSet(), TraktRatingsProvider.supportedRatingScopes)
        assertTrue(TraktRatingsProvider.canRate(target(TrackingRatingScope.MOVIE)))
        assertTrue(TraktRatingsProvider.canRate(target(TrackingRatingScope.EPISODE, season = 2, episode = 3)))
        assertFalse(
            TraktRatingsProvider.canRate(
                target(TrackingRatingScope.MOVIE).copy(ids = TrackingExternalIds(mal = 5114)),
            ),
        )
        assertFalse(TraktRatingsProvider.canRate(target(TrackingRatingScope.SEASON)))
        assertFalse(TraktRatingsProvider.canRate(target(TrackingRatingScope.EPISODE, season = 2)))
    }

    @Test
    fun `rating body nests season and episode ratings under shows`() {
        val movie = buildTraktRatingBody(target(TrackingRatingScope.MOVIE), rating = 8)
        val movieItem = movie.getValue("movies").jsonArray.single().jsonObject
        assertEquals("8", movieItem.getValue("rating").jsonPrimitive.content)
        assertEquals("tt1", movieItem.getValue("ids").jsonObject.getValue("imdb").jsonPrimitive.content)

        val episode = buildTraktRatingBody(target(TrackingRatingScope.EPISODE, season = 2, episode = 3), rating = 9)
        val season = episode.getValue("shows").jsonArray.single().jsonObject
            .getValue("seasons").jsonArray.single().jsonObject
        assertEquals("2", season.getValue("number").jsonPrimitive.content)
        val episodeItem = season.getValue("episodes").jsonArray.single().jsonObject
        assertEquals("3", episodeItem.getValue("number").jsonPrimitive.content)
        assertEquals("9", episodeItem.getValue("rating").jsonPrimitive.content)

        val removal = buildTraktRatingBody(target(TrackingRatingScope.SEASON, season = 1), rating = null)
        val removalSeason = removal.getValue("shows").jsonArray.single().jsonObject
            .getValue("seasons").jsonArray.single().jsonObject
        assertNull(removalSeason["rating"])
    }

    @Test
    fun `rating rows parse into records that match their target`() {
        val row = Json.parseToJsonElement(
            """{"rating":7,"episode":{"season":2,"number":3,"ids":{"trakt":99}},
                "show":{"ids":{"trakt":10,"imdb":"tt1","tmdb":20}}}""",
        ).jsonObject
        val record = traktRatingRecord(TrackingRatingScope.EPISODE, row)
        assertEquals(7, record?.rating)
        assertEquals(2, record?.season)
        assertEquals(3, record?.episode)
        assertTrue(record!!.matches(target(TrackingRatingScope.EPISODE, season = 2, episode = 3)))
        assertFalse(record.matches(target(TrackingRatingScope.EPISODE, season = 2, episode = 4)))

        val unrated = Json.parseToJsonElement("""{"show":{"ids":{"imdb":"tt1"}}}""").jsonObject
        assertNull(traktRatingRecord(TrackingRatingScope.SHOW, unrated))
    }

    private fun target(
        scope: TrackingRatingScope,
        season: Int? = null,
        episode: Int? = null,
    ) = TrackingRatingTarget(
        scope = scope,
        kind = if (scope == TrackingRatingScope.MOVIE) TrackingMediaKind.MOVIE else TrackingMediaKind.SHOW,
        ids = TrackingExternalIds(imdb = "tt1"),
        title = "Title",
        year = 2024,
        season = season,
        episode = episode,
    )
}
