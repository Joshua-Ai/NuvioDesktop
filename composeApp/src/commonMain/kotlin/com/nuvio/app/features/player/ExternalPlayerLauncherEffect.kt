package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import com.nuvio.app.features.watchprogress.WatchProgressPlaybackSession

/**
 * Common playback result from an external player.
 * Mirrors ExternalPlayerResultParser.PlaybackResult but lives in commonMain.
 */
data class ExternalPlaybackResult(
    val positionMs: Long,
    val durationMs: Long?,
    val endedByUser: Boolean,
    val playbackSession: WatchProgressPlaybackSession? = null,
    val callbackId: String? = null,
    /** Where this external playback began, when the platform tracked it live (0 = unknown). */
    val startPositionMs: Long = 0L,
    /** Credits start in seconds, when the launch resolved one. */
    val contentEndSeconds: Double? = null,
    /** Run id shared with any live scrobbles the tracker already sent (0 = none sent). */
    val scrobblePlaybackId: Long = 0L,
)

@Composable
expect fun rememberExternalPlayerLauncher(
    onResult: (ExternalPlaybackResult?) -> Unit,
): (ExternalPlayerIntentResult.Success) -> Boolean
