package com.nuvio.app.features.tracking

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Personal-ratings layer ([TrackingRatingTarget] / [TrackingRatingProvider])
 * ported for Desktop; NuvioMobile-Enhanced has no equivalent test (its
 * MdbListRatingOrderTest covers a rating-order API Desktop does not have).
 */
class TrackingRatingsTest {

    @Test
    fun `rating bounds are 1 to 10`() {
        assertEquals(1, TRACKING_RATING_MIN)
        assertEquals(10, TRACKING_RATING_MAX)
        assertEquals(TRACKING_RATING_MAX, TrackingRatings.MAX)
    }

    @Test
    fun `target key prefers simkl then imdb then tmdb ids`() {
        val all = TrackingRatingTarget(
            scope = TrackingRatingScope.MOVIE,
            kind = TrackingMediaKind.MOVIE,
            ids = TrackingExternalIds(simkl = 7, imdb = "tt123", tmdb = 42),
            title = "Movie",
        )
        assertEquals("movie:simkl:7", all.key)
        assertEquals(
            "movie:imdb:tt123",
            all.copy(ids = TrackingExternalIds(imdb = "tt123", tmdb = 42)).key,
        )
        assertEquals(
            "movie:tmdb:42",
            all.copy(ids = TrackingExternalIds(tmdb = 42)).key,
        )
    }

    @Test
    fun `target key falls back to normalized title and year`() {
        val target = TrackingRatingTarget(
            scope = TrackingRatingScope.SHOW,
            kind = TrackingMediaKind.SHOW,
            title = "  Some Show ",
            year = 2024,
        )
        assertEquals("show:title:some show:2024", target.key)
    }

    @Test
    fun `season and episode suffixes distinguish targets of the same show`() {
        val base = TrackingRatingTarget(
            scope = TrackingRatingScope.SEASON,
            kind = TrackingMediaKind.SHOW,
            ids = TrackingExternalIds(imdb = "tt123"),
            season = 2,
        )
        assertEquals("season:imdb:tt123:s2", base.key)
        assertEquals(
            "episode:imdb:tt123:s2:e5",
            base.copy(scope = TrackingRatingScope.EPISODE, episode = 5).key,
        )
    }

    @Test
    fun `target is valid with any id or a non-blank title`() {
        val empty = TrackingRatingTarget(
            scope = TrackingRatingScope.MOVIE,
            kind = TrackingMediaKind.MOVIE,
        )
        assertFalse(empty.isValid)
        assertFalse(empty.copy(title = "  ").isValid)
        assertTrue(empty.copy(title = "Movie").isValid)
        assertTrue(empty.copy(ids = TrackingExternalIds(tmdb = 1)).isValid)
    }

    @Test
    fun `episode target converts to an episode media reference`() {
        val media = TrackingRatingTarget(
            scope = TrackingRatingScope.EPISODE,
            kind = TrackingMediaKind.SHOW,
            ids = TrackingExternalIds(imdb = "tt123"),
            title = "Show",
            season = 2,
            episode = 5,
            episodeTitle = "The One",
        ).toMediaReference()
        assertEquals(TrackingMediaKind.SHOW, media.kind)
        assertEquals(TrackingEpisode(season = 2, number = 5, title = "The One"), media.episode)
    }

    @Test
    fun `season target converts to a title media reference without episode`() {
        // Season ratings need a provider overriding the target-based methods;
        // the media reference alone cannot express them.
        val media = TrackingRatingTarget(
            scope = TrackingRatingScope.SEASON,
            kind = TrackingMediaKind.SHOW,
            ids = TrackingExternalIds(imdb = "tt123"),
            season = 2,
            episode = 5,
        ).toMediaReference()
        assertNull(media.episode)
    }

    @Test
    fun `default provider scopes exclude season and gate target support`() {
        val provider = FakeRatingProvider()
        assertEquals(
            setOf(
                TrackingRatingScope.MOVIE,
                TrackingRatingScope.SHOW,
                TrackingRatingScope.EPISODE,
            ),
            provider.supportedRatingScopes,
        )
        val movie = TrackingRatingTarget(
            scope = TrackingRatingScope.MOVIE,
            kind = TrackingMediaKind.MOVIE,
            ids = TrackingExternalIds(imdb = "tt123"),
        )
        assertTrue(provider.supportsRatingTarget(movie))
        assertFalse(
            provider.supportsRatingTarget(
                movie.copy(scope = TrackingRatingScope.SEASON, kind = TrackingMediaKind.SHOW, season = 1),
            ),
        )
    }

    @Test
    fun `rating state is available only with a provider`() {
        assertFalse(TrackingRatingState().isAvailable)
        assertTrue(TrackingRatingState(provider = TrackingProviderId.SIMKL, rating = 8.0).isAvailable)
        // Connected but unrated is still available (rating == null).
        assertTrue(TrackingRatingState(provider = TrackingProviderId.SIMKL).isAvailable)
    }

    private class FakeRatingProvider : TrackingRatingProvider {
        override val providerId: TrackingProviderId = TrackingProviderId.SIMKL
        override val changes: Flow<Any?> = MutableStateFlow(null)

        override fun supports(media: TrackingMediaReference): Boolean = media.ids.hasAny

        override fun rating(media: TrackingMediaReference): Double? = null

        override suspend fun rate(
            profileId: Int,
            media: TrackingMediaReference,
            rating: Int?,
        ): TrackingMutationResult = TrackingMutationResult(attemptedCount = 1)
    }
}
