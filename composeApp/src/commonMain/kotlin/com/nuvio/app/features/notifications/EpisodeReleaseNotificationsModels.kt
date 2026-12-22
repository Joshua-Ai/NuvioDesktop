package com.nuvio.app.features.notifications

import com.nuvio.app.core.time.parseEpisodeReleaseLocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_player_episode_code_episode_only
import nuvio.composeapp.generated.resources.compose_player_episode_code_full
import nuvio.composeapp.generated.resources.notifications_episode_release_body_code
import nuvio.composeapp.generated.resources.notifications_episode_release_body_code_title
import nuvio.composeapp.generated.resources.notifications_episode_release_body_generic
import nuvio.composeapp.generated.resources.notifications_episode_release_body_title
import org.jetbrains.compose.resources.getString
import kotlin.math.abs

data class EpisodeReleaseNotificationsUiState(
    val isEnabled: Boolean = false,
    val isLoading: Boolean = false,
    val permissionGranted: Boolean = false,
    val scheduledCount: Int = 0,
    val testTargetTitle: String? = null,
    val isSendingTest: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

@Serializable
internal data class StoredEpisodeReleaseNotificationsPayload(
    val enabled: Boolean = false,
    // Enhanced: when each library show started being followed, so episodes
    // released before that date never alert; and the last built requests per
    // show, reused when a later metadata/calendar refresh cannot rebuild
    // them instead of silently dropping the schedule.
    val followedShows: List<TrackedFollowedShow> = emptyList(),
    val cachedRequests: Map<String, List<EpisodeReleaseNotificationRequest>> = emptyMap(),
)

@Serializable
internal data class TrackedFollowedShow(
    val contentId: String,
    val contentType: String,
    val followedOnIsoDate: String,
)

@Serializable
internal data class EpisodeReleaseNotificationRequest(
    val requestId: String,
    val notificationTitle: String,
    val notificationBody: String,
    val releaseDateIso: String,
    val deepLinkUrl: String,
    val backdropUrl: String? = null,
)

internal const val EpisodeReleaseNotificationHour = 9
internal const val EpisodeReleaseNotificationMinute = 0

/** Saved-at timestamps before 2000-01-01 are placeholders, not a follow date. */
internal const val MinReasonableSavedAtEpochMs = 946684800000L

/**
 * Enhanced followed-date rule: an episode alerts only when it releases today
 * or later and not before the show was followed. A null [followedOnIsoDate]
 * (calendar target that is not a library follow, e.g. progress/premiere)
 * keeps the desktop calendar scope and only applies the today bound.
 * ISO dates compare correctly as strings.
 */
internal fun isEpisodeReleaseAlertEligible(
    releaseDateIso: String,
    todayIsoDate: String,
    followedOnIsoDate: String?,
): Boolean =
    releaseDateIso >= todayIsoDate &&
        (followedOnIsoDate == null || releaseDateIso >= followedOnIsoDate)

internal fun buildTrackedShowKey(
    type: String,
    id: String,
): String = "${normalizeSeriesType(type)}:${id.trim()}"

internal fun normalizeSeriesType(type: String): String = when (type.trim().lowercase()) {
    "tv", "show", "series", "tvshow" -> "series"
    else -> type.trim().lowercase()
}

internal fun isSeriesLibraryType(type: String): Boolean = normalizeSeriesType(type) == "series"

internal fun releaseDateIso(rawValue: String?): String? {
    return parseEpisodeReleaseLocalDate(rawValue)
}

internal fun buildEpisodeReleaseNotificationId(
    profileId: Int,
    contentType: String,
    contentId: String,
    episodeId: String,
    releaseDateIso: String,
): String {
    val contentHash = abs(buildTrackedShowKey(contentType, contentId).hashCode())
    val episodeHash = abs(episodeId.trim().ifBlank { releaseDateIso }.hashCode())
    return "episode-release-$profileId-$contentHash-$episodeHash-$releaseDateIso"
}

internal fun buildEpisodeReleaseNotificationBody(
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
): String = runBlocking {
    val code = when {
        seasonNumber != null && episodeNumber != null ->
            getString(Res.string.compose_player_episode_code_full, seasonNumber, episodeNumber)
        episodeNumber != null ->
            getString(Res.string.compose_player_episode_code_episode_only, episodeNumber)
        else -> ""
    }
    val title = episodeTitle?.trim().takeUnless { it.isNullOrBlank() }

    when {
        code.isNotBlank() && title != null ->
            getString(Res.string.notifications_episode_release_body_code_title, code, title)
        code.isNotBlank() ->
            getString(Res.string.notifications_episode_release_body_code, code)
        title != null ->
            getString(Res.string.notifications_episode_release_body_title, title)
        else ->
            getString(Res.string.notifications_episode_release_body_generic)
    }
}
