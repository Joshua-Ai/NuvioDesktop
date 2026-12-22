package com.nuvio.app.features.player.desktop

import androidx.compose.ui.unit.IntSize
import com.nuvio.app.features.player.PlayerResizeMode
import java.awt.Rectangle
import kotlin.math.ceil
import kotlin.math.roundToInt

// Float ratios overshoot exact products slightly (180 * (16f/9f) is
// 320.000015), and a bare ceil turned the 320x180 minimum into 321x181.
private const val PIP_RATIO_EPSILON = 1e-4

internal fun desktopMpvVideoSize(property: (String) -> String): IntSize {
    fun dimensions(prefix: String): IntSize? {
        val width = property("$prefix/dw").toIntOrNull() ?: return null
        val height = property("$prefix/dh").toIntOrNull() ?: return null
        return if (width > 0 && height > 0) IntSize(width, height) else null
    }
    return dimensions("video-out-params") ?: dimensions("video-params") ?: IntSize.Zero
}

internal fun desktopEffectiveResizeMode(mode: PlayerResizeMode, inPictureInPicture: Boolean): PlayerResizeMode =
    if (inPictureInPicture) PlayerResizeMode.Fit else mode

internal fun desktopPipBoundsForAspectRatio(bounds: Rectangle, ratio: Float): Rectangle {
    require(ratio.isFinite() && ratio > 0f)
    val width = maxOf(bounds.width, 320, ceil(180.0 * ratio - PIP_RATIO_EPSILON).toInt())
    val height = (width / ratio).roundToInt().coerceAtLeast(180)
    return Rectangle(bounds.x + bounds.width - width, bounds.y, width, height)
}

/**
 * Shrinks [bounds] (preserving [ratio]) and moves it so it lies fully inside
 * [workArea]. Portrait video is height-capped first (480 wide at 9:16 is
 * 853 tall, off-screen on a 1366x768 laptop); the work area wins over the
 * 320x180 minimum on very small displays.
 */
internal fun desktopPipBoundsClampedToWorkArea(
    bounds: Rectangle,
    ratio: Float,
    workArea: Rectangle,
): Rectangle {
    require(ratio.isFinite() && ratio > 0f)
    var width = bounds.width.coerceAtLeast(1)
    var height = (width / ratio).roundToInt().coerceAtLeast(1)
    if (height > workArea.height) {
        height = workArea.height.coerceAtLeast(1)
        width = (height * ratio).roundToInt().coerceAtLeast(1)
    }
    if (width > workArea.width) {
        width = workArea.width.coerceAtLeast(1)
        height = (width / ratio).roundToInt().coerceAtLeast(1)
    }
    val x = bounds.x.coerceIn(workArea.x, (workArea.x + workArea.width - width).coerceAtLeast(workArea.x))
    val y = bounds.y.coerceIn(workArea.y, (workArea.y + workArea.height - height).coerceAtLeast(workArea.y))
    return Rectangle(x, y, width, height)
}

/** Ratio-aware minimum PiP size: 320 wide or 180 tall, whichever the ratio needs. */
internal fun desktopPipMinimumSize(ratio: Float): java.awt.Dimension {
    val safeRatio = if (ratio.isFinite() && ratio > 0f) ratio else 16f / 9f
    val width = maxOf(320, ceil(180.0 * safeRatio - PIP_RATIO_EPSILON).toInt())
    val height = maxOf(180, (width / safeRatio).roundToInt())
    return java.awt.Dimension(width, height)
}
