package com.nuvio.app.features.player

import com.nuvio.app.features.addons.AddonEventDispatcher
import com.nuvio.app.features.addons.AddonPlayerAction
import com.nuvio.app.features.addons.AddonPlayerEventTarget
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.player.skip.contentEndPercentAt
import com.nuvio.app.features.player.skip.contentEndWithTolerance
import com.nuvio.app.features.tracking.TRACKING_COMPLETION_BAR_PERCENT
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.tracking.TrackingScrobbleCoordinator
import com.nuvio.app.features.tracking.TrackingScrobbleEvent
import com.nuvio.app.features.tracking.buildTrackingMediaReference
import com.nuvio.app.features.watching.domain.isShortPlaceholderDuration
import com.nuvio.app.features.watchprogress.WatchProgressPlaybackSession
import com.nuvio.app.features.watchprogress.WatchProgressRepository

internal fun PlayerLaunch.externalPlaybackSession(): WatchProgressPlaybackSession = WatchProgressPlaybackSession(
    profileId = profileId,
    contentType = contentType ?: parentMetaType,
    parentMetaId = parentMetaId,
    parentMetaType = parentMetaType,
    videoId = videoId ?: parentMetaId,
    title = title,
    logo = logo,
    poster = poster,
    background = background,
    seasonNumber = seasonNumber,
    episodeNumber = episodeNumber,
    episodeTitle = episodeTitle,
    episodeThumbnail = episodeThumbnail,
    providerName = providerName,
    providerAddonId = providerAddonId,
    lastStreamTitle = streamTitle,
    lastStreamSubtitle = streamSubtitle,
    pauseDescription = pauseDescription,
    lastSourceUrl = sourceUrl,
)

internal suspend fun recordExternalPlaybackProgress(
    result: ExternalPlaybackResult,
    fallbackSession: WatchProgressPlaybackSession?,
) {
    if (isPrivateViewingEnabled()) return
    val session = result.playbackSession ?: fallbackSession ?: return
    // A completed playback may carry no position at all (MX Player), so only drop position-less
    // results that were not reported as played to the end.
    if (result.positionMs <= 0L && result.endedByUser) return
    val durationMs = result.durationMs
    if (durationMs != null && isShortPlaceholderDuration(durationMs)) return
    WatchProgressRepository.upsertPlaybackProgress(
        session = session,
        snapshot = PlayerPlaybackSnapshot(
            isLoading = false,
            isPlaying = false,
            isEnded = !result.endedByUser,
            durationMs = durationMs ?: 0L,
            positionMs = result.positionMs,
        ),
    )
    if (durationMs != null && durationMs > 0L) {
        // A playback that began above the completion bar belongs to no session: its stop goes
        // only to the trackers that accept sessionless reports, so the viewing counted where the
        // earlier playback stopped is not recorded a second time. Unknown start (0) keeps the
        // session assumption, matching a fresh external launch.
        val startedAboveCompletionBar = result.startPositionMs > 0L &&
            result.startPositionMs.toDouble() / durationMs.toDouble() * 100.0 >=
            TRACKING_COMPLETION_BAR_PERCENT
        val startProgressPercent = if (result.startPositionMs > 0L) {
            result.startPositionMs.toDouble() / durationMs.toDouble() * 100.0
        } else {
            null
        }
        sendExternalPlaybackEvent(
            session = session,
            action = TrackingScrobbleAction.STOP,
            positionMs = if (result.endedByUser) result.positionMs else durationMs,
            durationMs = durationMs,
            sessionless = startedAboveCompletionBar,
            hasPlaybackSession = !startedAboveCompletionBar,
            startProgressPercent = startProgressPercent,
            playbackId = result.scrobblePlaybackId.takeIf { it != 0L } ?: nextScrobblePlaybackId(),
            contentEndPercent = contentEndPercentAt(result.contentEndSeconds, durationMs)
                .contentEndWithTolerance(durationMs),
        )
    }
}

internal suspend fun sendExternalPlaybackEvent(
    session: WatchProgressPlaybackSession,
    action: TrackingScrobbleAction,
    positionMs: Long,
    durationMs: Long,
    seek: Boolean = false,
    sessionless: Boolean = false,
    hasPlaybackSession: Boolean = false,
    startProgressPercent: Double? = null,
    playbackId: Long = 0L,
    contentEndPercent: Double? = null,
    prepareTrackers: Boolean = false,
) {
    if (isPrivateViewingEnabled()) return
    if (session.profileId != ProfileRepository.activeProfileId || durationMs <= 0L) return
    if (!seek) {
        AddonEventDispatcher.player(
            target = AddonPlayerEventTarget(type = session.contentType, videoId = session.videoId),
            action = when (action) {
                TrackingScrobbleAction.START -> AddonPlayerAction.START
                TrackingScrobbleAction.PAUSE -> AddonPlayerAction.PAUSE
                TrackingScrobbleAction.STOP -> AddonPlayerAction.STOP
            },
            currentTimeMs = positionMs,
            durationMs = durationMs,
        )
    }
    val media = buildTrackingMediaReference(
        contentType = session.parentMetaType,
        parentMetaId = session.parentMetaId,
        videoId = session.videoId,
        title = session.title,
        seasonNumber = session.seasonNumber,
        episodeNumber = session.episodeNumber,
        episodeTitle = session.episodeTitle,
    )
    if (!media.hasResolvableIdentity) return
    val progressPercent = (positionMs.toDouble() / durationMs * 100).coerceIn(0.0, 100.0)
    if (prepareTrackers) {
        TrackingScrobbleCoordinator.preparePlayback(media = media, progressPercent = progressPercent)
    }
    val event = TrackingScrobbleEvent(
        media = media,
        progressPercent = progressPercent,
        contentEndPercent = contentEndPercent,
        sessionless = sessionless,
        hasPlaybackSession = hasPlaybackSession,
        startProgressPercent = startProgressPercent,
        playbackId = playbackId,
    )
    if (seek) {
        TrackingScrobbleCoordinator.scrobbleSeek(session.profileId, action, event)
    } else {
        TrackingScrobbleCoordinator.scrobble(session.profileId, action, event)
    }
}

private fun isPrivateViewingEnabled(): Boolean {
    PlayerSettingsRepository.ensureLoaded()
    return PlayerSettingsRepository.uiState.value.privateViewingEnabled
}
