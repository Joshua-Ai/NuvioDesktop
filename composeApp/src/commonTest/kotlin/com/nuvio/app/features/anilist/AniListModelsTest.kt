package com.nuvio.app.features.anilist

import com.nuvio.app.features.tracking.TrackingListStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * AniList mapping/status logic (previously zero AniList-specific tests).
 * Covers the pure model helpers and the tracking-status projection that
 * library/details membership is built from.
 */
class AniListModelsTest {

    private fun media(
        id: Long = 1L,
        format: String? = "TV",
        episodes: Int? = null,
        title: AniListTitle? = null,
        coverImage: AniListCoverImage? = null,
        seasonYear: Int? = null,
        startDate: AniListFuzzyDate? = null,
        nextAiringEpisode: AniListAiringEpisode? = null,
    ) = AniListMedia(
        id = id,
        format = format,
        episodes = episodes,
        title = title,
        coverImage = coverImage,
        seasonYear = seasonYear,
        startDate = startDate,
        nextAiringEpisode = nextAiringEpisode,
    )

    @Test
    fun trackingStatusMapsToAniListListStatus() {
        assertEquals(AniListListStatus.CURRENT, aniListStatusFor(TrackingListStatus.WATCHING))
        assertEquals(AniListListStatus.PLANNING, aniListStatusFor(TrackingListStatus.PLAN_TO_WATCH))
        assertEquals(AniListListStatus.PAUSED, aniListStatusFor(TrackingListStatus.ON_HOLD))
        assertEquals(AniListListStatus.COMPLETED, aniListStatusFor(TrackingListStatus.COMPLETED))
        assertEquals(AniListListStatus.DROPPED, aniListStatusFor(TrackingListStatus.DROPPED))
    }

    @Test
    fun statusDefinitionsRoundTripAndRejectUnknown() {
        // Every AniList list status has exactly one definition, keyed stably.
        val statuses = aniListStatusDefinitions.map { it.status }
        assertEquals(statuses.size, statuses.toSet().size)
        assertEquals(
            setOf(
                AniListListStatus.CURRENT,
                AniListListStatus.REPEATING,
                AniListListStatus.PLANNING,
                AniListListStatus.COMPLETED,
                AniListListStatus.PAUSED,
                AniListListStatus.DROPPED,
            ),
            statuses.toSet(),
        )
        aniListStatusDefinitions.forEach { definition ->
            assertEquals(definition, aniListStatusDefinition(definition.key))
            assertEquals(definition, aniListStatusDefinitionFor(definition.status))
            // AniList echoes statuses upper-case; lookup tolerates case drift.
            assertEquals(definition, aniListStatusDefinitionFor(definition.status.lowercase()))
            // A definition's tracking status maps back to the same AniList status,
            // except REPEATING, which has no generic tracking equivalent.
            definition.trackingStatus?.let { tracking ->
                assertEquals(definition.status, aniListStatusFor(tracking))
            }
        }
        assertNull(aniListStatusDefinitionFor(null))
        assertNull(aniListStatusDefinitionFor("NOT_A_STATUS"))
        assertNull(aniListStatusDefinition("anilist:status:nope"))
    }

    @Test
    fun syncErrorClassification() {
        assertEquals(
            AniListSyncError.AUTHORIZATION_REVOKED,
            AniListAuthException(AniListAuthError.AUTHORIZATION_REVOKED).toAniListSyncError(),
        )
        assertEquals(
            AniListSyncError.RATE_LIMIT,
            AniListApiException(status = 429).toAniListSyncError(),
        )
        assertEquals(
            AniListSyncError.UNAVAILABLE,
            AniListApiException(status = 500).toAniListSyncError(),
        )
        assertEquals(
            AniListSyncError.UNAVAILABLE,
            AniListNotFoundException().toAniListSyncError(),
        )
        assertEquals(
            AniListSyncError.UNAVAILABLE,
            RuntimeException("offline").toAniListSyncError(),
        )
    }

    @Test
    fun storedAuthToStringNeverLeaksTheToken() {
        val stored = AniListStoredAuth(
            accessToken = "secret-token-value",
            expiresAtEpochMs = 123L,
            viewer = AniListViewer(id = 7L, name = "someone"),
        )
        assertFalse(stored.toString().contains("secret-token-value"))
        assertFalse(stored.toString().contains("someone"))
    }

    @Test
    fun displayTitleAndPosterFallbacks() {
        assertEquals(
            "Preferred",
            media(title = AniListTitle(userPreferred = " Preferred ", english = "English"))
                .displayTitle(),
        )
        assertEquals(
            "English",
            media(title = AniListTitle(userPreferred = "  ", english = "English", romaji = "Romaji"))
                .displayTitle(),
        )
        assertEquals("Romaji", media(title = AniListTitle(romaji = "Romaji")).displayTitle())
        assertEquals("AniList 42", media(id = 42L).displayTitle())

        assertEquals(
            "xl",
            media(coverImage = AniListCoverImage(extraLarge = "xl", large = "l", medium = "m"))
                .posterUrl(),
        )
        assertEquals(
            "m",
            media(coverImage = AniListCoverImage(extraLarge = " ", large = null, medium = "m"))
                .posterUrl(),
        )
        assertNull(media().posterUrl())
    }

    @Test
    fun episodeCountsAndReleaseYear() {
        assertEquals(-1, media().currentEpisodeCount())
        assertEquals(-1, media().totalEpisodeCount())
        assertEquals(12, media(episodes = 12).currentEpisodeCount())
        assertEquals(12, media(episodes = 12).totalEpisodeCount())
        // Releasing show: aired count is one behind the next airing episode,
        // even when a planned total is known.
        val releasing = media(
            episodes = 24,
            nextAiringEpisode = AniListAiringEpisode(episode = 5, airingAt = 1L),
        )
        assertEquals(4, releasing.currentEpisodeCount())
        assertEquals(24, releasing.totalEpisodeCount())
        // A bogus next-episode number does not move the ceiling.
        assertEquals(
            12,
            media(episodes = 12, nextAiringEpisode = AniListAiringEpisode(episode = 0))
                .currentEpisodeCount(),
        )

        assertEquals(2020, media(seasonYear = 2020, startDate = AniListFuzzyDate(year = 2019)).releaseYear())
        assertEquals(2019, media(startDate = AniListFuzzyDate(year = 2019)).releaseYear())
        assertNull(media().releaseYear())
    }

    @Test
    fun movieFormatDrivesContentType() {
        assertTrue(media(format = "MOVIE").isMovie)
        assertTrue(media(format = "movie").isMovie)
        assertEquals("movie", media(format = "MOVIE").contentType)
        assertEquals("series", media(format = "TV").contentType)
        assertEquals("series", media(format = null).contentType)
    }

    @Test
    fun effectiveProgressAndWatchedCounting() {
        val finished = media(episodes = 12)
        // Completed with no recorded progress counts as fully watched.
        val completedNoProgress = AniListEntry(
            id = 1L, mediaId = 1L, status = AniListListStatus.COMPLETED, progress = 0, media = finished,
        )
        assertEquals(12, completedNoProgress.effectiveProgress())
        assertTrue(completedNoProgress.isCountedAsWatched())

        // Recorded progress wins over the completed-total fallback.
        val completedWithProgress = completedNoProgress.copy(progress = 10)
        assertEquals(10, completedWithProgress.effectiveProgress())

        // Unknown total: no fallback to invent progress from.
        val completedUnknownTotal = completedNoProgress.copy(media = media(episodes = null))
        assertEquals(0, completedUnknownTotal.effectiveProgress())
        assertFalse(completedUnknownTotal.isCountedAsWatched())

        // Planning never counts as watched, even with stray progress.
        val planning = AniListEntry(
            id = 2L, mediaId = 1L, status = AniListListStatus.PLANNING, progress = 3, media = finished,
        )
        assertFalse(planning.isCountedAsWatched())

        val watching = AniListEntry(
            id = 3L, mediaId = 1L, status = AniListListStatus.CURRENT, progress = 1, media = finished,
        )
        assertTrue(watching.isCountedAsWatched())
        assertFalse(watching.copy(progress = 0).isCountedAsWatched())
    }
}
