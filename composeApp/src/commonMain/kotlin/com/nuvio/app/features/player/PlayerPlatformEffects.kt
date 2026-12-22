package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.IntSize

interface PlayerGestureController {
    fun currentBrightness(): Float?
    fun setBrightness(level: Float): Float?
    fun currentVolume(): PlayerAudioLevel?
    fun setVolume(level: Float): PlayerAudioLevel?
}

data class PlayerAudioLevel(
    val fraction: Float,
    val isMuted: Boolean,
)

@Composable
expect fun LockPlayerToLandscape()

@Composable
expect fun FullscreenPlayerDialog(
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
)

@Composable
expect fun HidePlayerSystemBars()

@Composable
expect fun EnterImmersivePlayerMode(keepScreenAwake: Boolean)

@Composable
expect fun ManagePlayerPictureInPicture(
    isPlaying: Boolean,
    videoSize: IntSize,
)

/**
 * Whether [togglePlayerPictureInPicture] actually does something on this
 * platform/host, i.e. whether a PiP button, settings row, or shortcut should
 * be offered at all. Desktop Windows/macOS reparent the native surface into
 * an always-on-top window; Linux cannot (mpv renders into the host window
 * via `wid`, there is no container surface to move), and Android/iOS use OS
 * PiP with no manual toggle. Offering the affordance where this is false
 * ships a dead button.
 */
internal expect val manualPictureInPictureSupported: Boolean

expect fun togglePlayerPictureInPicture()

@Composable
expect fun rememberIsInPictureInPicture(): Boolean

/**
 * Key of the output media audio plays on (speaker, wired or Bluetooth headphones…), updated when
 * the output changes. Null while [enabled] is false or when the platform cannot tell.
 */
@Composable
internal expect fun rememberAudioOutputKey(enabled: Boolean): String?

@Composable
fun rememberPlayerGestureController(restoreBrightness: Boolean): PlayerGestureController? {
    val controller = rememberPlatformPlayerGestureController() ?: return null
    DisposableEffect(controller, restoreBrightness) {
        if (restoreBrightness) {
            PlayerSettingsStorage.loadPlaybackBrightness()
                ?.takeIf { it in 0f..1f }
                ?.let(controller::setBrightness)
        }
        onDispose {}
    }
    return remember(controller) {
        object : PlayerGestureController by controller {
            override fun setBrightness(level: Float): Float? {
                if (!level.isFinite()) return null
                return controller.setBrightness(level.coerceIn(0f, 1f))
                    ?.also(PlayerSettingsStorage::savePlaybackBrightness)
            }
        }
    }
}

@Composable
internal expect fun rememberPlatformPlayerGestureController(): PlayerGestureController?
