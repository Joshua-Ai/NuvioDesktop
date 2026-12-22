package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import com.nuvio.app.core.concurrent.PlaybackWorkGate

internal val LocalPosterCardStyleUiState = compositionLocalOf<PosterCardStyleUiState?> { null }

/**
 * The desktop playback mode for animated posters and episode thumbnails, from
 * the user's setting. Frozen to the first frame while the player is open —
 * animated artwork behind (or beside) playback only burns decode/GPU — and
 * restored exactly as set when playback ends.
 */
@Composable
internal fun rememberAnimatedArtworkAnimation(): NuvioDesktopAnimation {
    val playbackActive by PlaybackWorkGate.playbackActive.collectAsState()
    if (playbackActive) return NuvioDesktopAnimation.Off
    return rememberPosterCardStyleUiState().animatedArtworkMode.toDesktopAnimation()
}

@Composable
internal fun rememberPosterCardStyleUiState(): PosterCardStyleUiState {
    LocalPosterCardStyleUiState.current?.let { return it }
    PosterCardStyleRepository.ensureLoaded()
    val uiState by PosterCardStyleRepository.uiState.collectAsState()
    return uiState
}