package com.nuvio.app.features.player

import com.nuvio.app.features.tracking.TrackingScrobbleAction
import kotlinx.coroutines.delay

private const val DISC_TITLE_PROBE_ATTEMPTS = 4

/**
 * Asks the engine to (re)read the disc title list once the source has loaded.
 * Desktop mpv lists the titles itself (`disc-title-list`, or disc-shaped
 * `edition-list` entries on older builds); the Android disc reader publishes
 * them through the snapshot instead, so this loop just waits for either. A
 * non-disc source costs a few property reads and then stops.
 */
internal suspend fun PlayerScreenRuntime.loadDiscTitlesIfNeeded() {
    val controller = playerController ?: return
    val sourceUrl = playerControllerSourceUrl ?: return
    if (discTitlesLoadedForSourceUrl == sourceUrl) return
    repeat(DISC_TITLE_PROBE_ATTEMPTS) {
        controller.refreshDiscTitles()
        delay(500)
        if (playerControllerSourceUrl != sourceUrl || playerController !== controller) return
        if (playbackSnapshot.discTitles.size > 1) {
            discTitlesLoadedForSourceUrl = sourceUrl
            return
        }
    }
    if (playerControllerSourceUrl == sourceUrl && playerController === controller) {
        discTitlesLoadedForSourceUrl = sourceUrl
    }
}

internal fun PlayerScreenRuntime.openDiscTitlesPanel() {
    if (playbackSnapshot.discTitles.size < 2) return
    showDiscTitlesPanel = true
    showSourcesPanel = false
    showEpisodesPanel = false
    showChaptersPanel = false
    showQualityPanel = false
    showLiveChannelsPanel = false
    controlsVisible = false
    playerController?.loadDiscTitleDetails()
}

/** Native-overlay entry: the overlay owns its modal, so only refresh details. */
internal fun PlayerScreenRuntime.refreshDiscTitleDetails() {
    if (playbackSnapshot.discTitles.size < 2) return
    playerController?.loadDiscTitleDetails()
}

internal fun PlayerScreenRuntime.selectDiscTitle(index: Int) {
    showDiscTitlesPanel = false
    controlsVisible = true
    if (index == playbackSnapshot.activeDiscTitleIndex) return
    if (!playbackSnapshot.discExtraPlaying) {
        flushWatchProgress(TrackingScrobbleAction.PAUSE)
    }
    playerController?.selectDiscTitle(index)
}
