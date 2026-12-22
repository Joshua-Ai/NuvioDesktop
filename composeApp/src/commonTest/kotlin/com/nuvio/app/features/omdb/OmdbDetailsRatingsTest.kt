package com.nuvio.app.features.omdb

import com.nuvio.app.features.details.EpisodeRatingsVisibility
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OmdbDetailsRatingsTest {

    @Test
    fun `omdb ratings override the fallback per episode and fill gaps`() {
        val merged = mergeEpisodeRatings(
            fallback = mapOf((1 to 1) to 7.0, (1 to 2) to 7.5),
            omdb = mapOf((1 to 2) to 8.9, (1 to 3) to 9.1),
        )
        assertEquals(mapOf((1 to 1) to 7.0, (1 to 2) to 8.9, (1 to 3) to 9.1), merged)
    }

    @Test
    fun `no omdb key leaves the fallback untouched`() {
        val fallback = mapOf((1 to 1) to 7.0)
        assertEquals(fallback, mergeEpisodeRatings(fallback, emptyMap()))
    }

    @Test
    fun `season episode ratings rekey by video id`() {
        val meta = meta(
            episode(season = 1, number = 1),
            episode(season = 1, number = 2),
            episode(season = 0, number = 1),
        )
        assertEquals(
            mapOf("s1e1" to 8.0, "s1e2" to 8.5),
            episodeRatingsByVideoId(meta, mapOf((1 to 1) to 8.0, (1 to 2) to 8.5)),
        )
    }

    @Test
    fun `rating map needs two rated non-special episodes`() {
        val meta = meta(
            episode(season = 0, number = 1),
            episode(season = 1, number = 1),
            episode(season = 1, number = 2),
        )
        assertFalse(meta.hasEpisodeRatingMap(mapOf("s0e1" to 9.0, "s1e1" to 8.0)))
        assertTrue(meta.hasEpisodeRatingMap(mapOf("s1e1" to 8.0, "s1e2" to 8.5)))
    }

    @Test
    fun `rating map hides unwatched ratings and computes averages`() {
        val meta = meta(
            episode(season = 1, number = 1),
            episode(season = 1, number = 2),
        )
        val seasons = meta.episodeRatingMapSeasons(
            imdbRatings = mapOf("s1e1" to 8.0, "s1e2" to 9.0),
            episodeRatingsVisibility = EpisodeRatingsVisibility.HIDE_UNWATCHED_EPISODES,
            isEpisodeWatched = { video -> video.episode == 1 },
        )
        assertEquals(1, seasons.size)
        assertEquals(8.0, seasons.single().average)
        assertEquals(1, seasons.single().visibleRated.size)
        assertTrue(seasons.single().cells.last().isHidden)
    }

    @Test
    fun `tiers and score formatting`() {
        assertEquals("9+", ratingMapTierFor(9.4).label)
        assertEquals("8–9", ratingMapTierFor(8.0).label)
        assertEquals("<6", ratingMapTierFor(5.9).label)
        assertEquals("8.9", formatRatingMapScore(8.94))
        assertEquals("9.0", formatRatingMapScore(8.96))
    }

    private fun meta(vararg videos: MetaVideo) = MetaDetails(
        id = "show",
        type = "series",
        name = "Show",
        videos = videos.toList(),
    )

    private fun episode(season: Int, number: Int) = MetaVideo(
        id = "s${season}e$number",
        title = "Episode $number",
        season = season,
        episode = number,
    )
}
