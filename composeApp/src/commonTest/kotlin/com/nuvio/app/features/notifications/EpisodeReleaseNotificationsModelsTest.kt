package com.nuvio.app.features.notifications

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EpisodeReleaseNotificationsModelsTest {

    private val today = "2026-12-21"

    @Test
    fun episodesBeforeFollowDateDoNotAlert() {
        assertFalse(
            isEpisodeReleaseAlertEligible(
                releaseDateIso = "2026-12-25",
                todayIsoDate = today,
                followedOnIsoDate = "2026-12-26",
            ),
        )
    }

    @Test
    fun episodesOnOrAfterFollowDateAlert() {
        assertTrue(
            isEpisodeReleaseAlertEligible(
                releaseDateIso = "2026-12-25",
                todayIsoDate = today,
                followedOnIsoDate = "2026-12-25",
            ),
        )
        assertTrue(
            isEpisodeReleaseAlertEligible(
                releaseDateIso = today,
                todayIsoDate = today,
                followedOnIsoDate = "2026-01-01",
            ),
        )
    }

    @Test
    fun pastEpisodesNeverAlert() {
        assertFalse(
            isEpisodeReleaseAlertEligible(
                releaseDateIso = "2026-12-20",
                todayIsoDate = today,
                followedOnIsoDate = "2026-01-01",
            ),
        )
    }

    @Test
    fun untrackedCalendarTargetsOnlyApplyTodayBound() {
        assertTrue(
            isEpisodeReleaseAlertEligible(
                releaseDateIso = today,
                todayIsoDate = today,
                followedOnIsoDate = null,
            ),
        )
        assertFalse(
            isEpisodeReleaseAlertEligible(
                releaseDateIso = "2026-12-20",
                todayIsoDate = today,
                followedOnIsoDate = null,
            ),
        )
    }
}
