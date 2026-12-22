package com.nuvio.app.features.player

import com.nuvio.app.core.i18n.localizedNoSubtitleLinesFound
import com.nuvio.app.core.i18n.localizedSubtitleLinesLoadError
import com.nuvio.app.features.autosync.AutoSyncPlayerController
import com.nuvio.app.features.autosync.AutomaticSubtitleSync
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.features.streams.StreamLinkCacheRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun PlayerScreenRuntime.fetchAddonSubtitlesForActiveItem() {
    if (activeSourceUrl.startsWith("file:") && externalSubtitles.isNotEmpty()) {
        SubtitleRepository.clear()
        return
    }
    // Without a network the addon lookup can only hang; keep the local state untouched.
    if (isNetworkOffline()) return
    val type = activeAddonSubtitleType.takeIf { it.isNotBlank() } ?: return
    val videoId = activeVideoId?.takeIf { it.isNotBlank() } ?: return
    val extras = activeSubtitleExtras
    // For P2P streams activeSourceUrl is a torrent:// sentinel — the real HTTP URL
    // comes from the local engine once the stream is resolved, mirroring NuvioTV where
    // currentStreamUrl is set to the local engine URL for torrents.
    val hashableUrl = p2pResolvedSourceUrl ?: activeSourceUrl
    // Hashing a P2P source range-reads the file tail, forcing the torrent
    // engine to download its last pieces during playback. In performance
    // mode (e.g. Surface Go 2) that competes with the playhead, so fetch
    // subtitles with filename/size extras only.
    val skipHashForP2pPerformance = p2pResolvedSourceUrl != null &&
        runCatching { PerformanceSettingsRepository.isEnabled }.getOrDefault(false)
    if (!skipHashForP2pPerformance && extras?.videoHash == null && hashableUrl.isNotBlank() &&
        (hashableUrl.startsWith("http://", true) || hashableUrl.startsWith("https://", true))
    ) {
        // Hash runs concurrently with the first addon fetch in the repository;
        // it no longer gates subtitle results.
        SubtitleRepository.fetchAddonSubtitlesWithHashComputation(
            type = type,
            videoId = videoId,
            extras = extras,
            sourceUrl = hashableUrl,
            sourceHeaders = if (p2pResolvedSourceUrl != null) emptyMap() else activeSourceHeaders,
            onExtrasUpdated = { enriched ->
                activeSubtitleExtras = enriched
                persistComputedVideoHash(enriched)
            },
        )
    } else {
        SubtitleRepository.fetchAddonSubtitles(type, videoId, extras)
    }
}

/**
 * After lazy hash computation succeeds, patch the *existing* cached stream link
 * entry with the newly computed hash. Uses a read-modify-write so that we never
 * create a new entry (respecting server-stream exclusions and saveForReuse=false)
 * and never reset cachedAtMs.
 */
private fun PlayerScreenRuntime.persistComputedVideoHash(enriched: SubtitleRequestExtras) {
    if (!playerSettingsUiState.streamReuseLastLinkEnabled) return
    val vid = activeVideoId ?: return
    val cacheKey = StreamLinkCacheRepository.contentKey(
        type = contentType ?: parentMetaType,
        videoId = vid,
        parentMetaId = parentMetaId,
        season = activeSeasonNumber,
        episode = activeEpisodeNumber,
    )
    StreamLinkCacheRepository.updateVideoHash(cacheKey, enriched.videoHash, enriched.videoSize)
}

internal fun PlayerScreenRuntime.setSubtitleDelay(delayMs: Int) {
    (playerController as? AutoSyncPlayerController)?.cancelForManualSubtitleDelay() // AutoSync hook
    val clamped = delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS)
    subtitleDelayMs = clamped
    PlayerTrackPreferenceStorage.saveSubtitleDelayMs(playbackSession.videoId, clamped)
    playerController?.setSubtitleDelayMs(clamped)
}

internal fun PlayerScreenRuntime.loadSubtitleAutoSyncCues(force: Boolean = false) {
    val subtitle = selectedAddonSubtitle ?: return
    if (!force && subtitleAutoSyncState.cues.isNotEmpty()) return
    // Offline: the cue download would only hang, so skip it and leave the state as is.
    if (isNetworkOffline()) return
    subtitleAutoSyncState = subtitleAutoSyncState.copy(isLoading = true, errorMessage = null)
    // The subtitle URL is addon-controlled: never send stream-source headers
    // (Authorization/Cookie/debrid keys) to it. Only headers supplied for
    // this exact subtitle URL (stream-provided external subtitles, as
    // AutoSync resolves them) may accompany the request.
    val subtitleHeaders = externalSubtitles
        .firstOrNull { it.url == subtitle.url }
        ?.headers
    scope.launch {
        val result = try {
            // Route through AutoSync's body path: 4 MiB cap, legacy-charset
            // detection (no mojibake), 429 retry, real cancellation --
            // instead of the generic 16 MiB addon text fetch.
            val body = AutomaticSubtitleSync.downloadSubtitleBody(
                url = subtitle.url,
                headers = sanitizePlaybackHeaders(subtitleHeaders),
                languageHint = subtitle.language,
            )
            Result.success(
                fixSubtitleSyncCuesForDisplay(PlayerSubtitleCueParser.parse(body, subtitle.url)),
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            Result.failure(error)
        }
        // Stale-result guard: a slow fetch for a subtitle the user has
        // since replaced must not write its cues into the new selection.
        if (selectedAddonSubtitle?.url != subtitle.url) return@launch
        result.fold(
            onSuccess = { cues ->
                subtitleAutoSyncState = subtitleAutoSyncState.copy(
                    cues = cues,
                    isLoading = false,
                    errorMessage = if (cues.isEmpty()) localizedNoSubtitleLinesFound() else null,
                )
            },
            onFailure = { error ->
                subtitleAutoSyncState = subtitleAutoSyncState.copy(
                    isLoading = false,
                    errorMessage = error.message ?: localizedSubtitleLinesLoadError(),
                )
            },
        )
    }
}

internal fun PlayerScreenRuntime.captureSubtitleAutoSyncTime() {
    subtitleAutoSyncState = subtitleAutoSyncState.copy(
        capturedPositionMs = playbackSnapshot.positionMs.coerceAtLeast(0L),
        errorMessage = null,
    )
    loadSubtitleAutoSyncCues()
}

internal fun PlayerScreenRuntime.applySubtitleAutoSyncCue(cue: SubtitleSyncCue) {
    val capturedPositionMs = subtitleAutoSyncState.capturedPositionMs ?: return
    val newDelayMs = (capturedPositionMs - cue.startTimeMs - SUBTITLE_AUTO_SYNC_REACTION_COMPENSATION_MS)
        .toInt()
        .coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS)
    setSubtitleDelay(newDelayMs)
}

internal fun PlayerScreenRuntime.openSubtitleSyncByEar() {
    subtitleSyncHeardPositionMs = null
    subtitleSyncSawPositionMs = null
    showSubtitleModal = false
    showSubtitleSyncByEar = true
}

internal fun PlayerScreenRuntime.closeSubtitleSyncByEar() {
    showSubtitleSyncByEar = false
    subtitleSyncHeardPositionMs = null
    subtitleSyncSawPositionMs = null
}

internal fun PlayerScreenRuntime.captureSubtitleSyncHeard() {
    subtitleSyncHeardPositionMs = playbackSnapshot.positionMs.coerceAtLeast(0L)
    applySubtitleSyncByEarIfReady()
}

internal fun PlayerScreenRuntime.captureSubtitleSyncSaw() {
    subtitleSyncSawPositionMs = playbackSnapshot.positionMs.coerceAtLeast(0L)
    applySubtitleSyncByEarIfReady()
}

private fun PlayerScreenRuntime.applySubtitleSyncByEarIfReady() {
    val heardMs = subtitleSyncHeardPositionMs ?: return
    val sawMs = subtitleSyncSawPositionMs ?: return
    val newDelayMs = (subtitleDelayMs.toLong() + heardMs - sawMs)
        .coerceIn(SUBTITLE_DELAY_MIN_MS.toLong(), SUBTITLE_DELAY_MAX_MS.toLong())
        .toInt()
    setSubtitleDelay(newDelayMs)
    subtitleSyncHeardPositionMs = null
    subtitleSyncSawPositionMs = null
}
