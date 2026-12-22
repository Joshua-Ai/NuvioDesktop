package com.nuvio.app.features.player.desktop

import com.nuvio.app.core.storage.DesktopStorage
import java.awt.GraphicsConfiguration
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Toolkit
import kotlin.math.roundToInt

/**
 * Persists desktop window mode/geometry across launches:
 * - whether the app was last closed in fullscreen mode
 * - the last windowed (non-fullscreen) position and size
 *
 * This is intentionally a global (non profile-scoped) preference: it reflects
 * the state of the OS window itself rather than per-user app data.
 */
internal data class DesktopWindowGeometry(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
) {
    // A window caught mid-transition (fullscreen toggle, monitor change) can report
    // a sliver such as 1x38. Restoring that leaves an invisible window (#1116).
    val hasUsableSize: Boolean
        get() = width >= MinUsableSize && height >= MinUsableSize

    companion object {
        const val MinUsableSize = 200f
    }
}

internal object DesktopWindowModeStorage {
    private const val WasFullscreenKey = "was_fullscreen"
    private const val WasMaximizedKey = "was_maximized"
    private const val WindowXKey = "window_x"
    private const val WindowYKey = "window_y"
    private const val WindowWidthKey = "window_width"
    private const val WindowHeightKey = "window_height"
    private const val PipXKey = "pip_x"
    private const val PipYKey = "pip_y"
    private const val PipWidthKey = "pip_width"
    private const val PipHeightKey = "pip_height"
    private val store = DesktopStorage.store("nuvio_window_state")

    fun loadWasFullscreen(): Boolean =
        store.getBoolean(WasFullscreenKey) ?: false

    fun saveWasFullscreen(fullscreen: Boolean) {
        store.putBoolean(WasFullscreenKey, fullscreen)
    }

    fun loadWasMaximized(): Boolean? =
        store.getBoolean(WasMaximizedKey)

    fun saveWasMaximized(maximized: Boolean) {
        store.putBoolean(WasMaximizedKey, maximized)
    }

    fun loadWindowedGeometry(): DesktopWindowGeometry? {
        val x = store.getFloat(WindowXKey) ?: return null
        val y = store.getFloat(WindowYKey) ?: return null
        val width = store.getFloat(WindowWidthKey) ?: return null
        val height = store.getFloat(WindowHeightKey) ?: return null
        val geometry = DesktopWindowGeometry(x = x, y = y, width = width, height = height)
        if (!geometry.hasUsableSize) return null
        // Clamp into the work area of the screen containing the window
        // center (prefer clamping over discarding so the monitor choice
        // survives): geometry saved on a 4K/ultrawide display must not
        // restore larger than a small panel with its title bar off-screen.
        return runCatching {
            val centerX = x + width / 2
            val centerY = y + height / 2
            val configuration = GraphicsEnvironment.getLocalGraphicsEnvironment()
                .screenDevices
                .map { it.defaultConfiguration }
                .firstOrNull { config ->
                    val bounds = config.bounds
                    centerX >= bounds.x && centerX < bounds.x + bounds.width &&
                        centerY >= bounds.y && centerY < bounds.y + bounds.height
                } ?: return null
            clampDesktopWindowGeometry(geometry, desktopWorkArea(configuration))
        }.getOrDefault(geometry)
    }

    fun saveWindowedGeometry(geometry: DesktopWindowGeometry) {
        if (!geometry.hasUsableSize) return
        // One batched write = one file persist (and no torn geometry set).
        store.putAll(
            mapOf(
                WindowXKey to geometry.x.toString(),
                WindowYKey to geometry.y.toString(),
                WindowWidthKey to geometry.width.toString(),
                WindowHeightKey to geometry.height.toString(),
            ),
        )
    }

    /** Last PiP placement, or null if never moved/saved. Caller clamps. */
    fun loadPipBounds(): Rectangle? {
        val x = store.getFloat(PipXKey) ?: return null
        val y = store.getFloat(PipYKey) ?: return null
        val width = store.getFloat(PipWidthKey) ?: return null
        val height = store.getFloat(PipHeightKey) ?: return null
        if (width < 1f || height < 1f) return null
        return Rectangle(x.roundToInt(), y.roundToInt(), width.roundToInt(), height.roundToInt())
    }

    fun savePipBounds(bounds: Rectangle) {
        if (bounds.width < 1 || bounds.height < 1) return
        store.putAll(
            mapOf(
                PipXKey to bounds.x.toFloat().toString(),
                PipYKey to bounds.y.toFloat().toString(),
                PipWidthKey to bounds.width.toFloat().toString(),
                PipHeightKey to bounds.height.toFloat().toString(),
            ),
        )
    }
}

/** Screen bounds minus taskbar/dock insets for [configuration]. */
internal fun desktopWorkArea(configuration: GraphicsConfiguration): Rectangle {
    val bounds = configuration.bounds
    val insets = runCatching {
        Toolkit.getDefaultToolkit().getScreenInsets(configuration)
    }.getOrElse { java.awt.Insets(0, 0, 0, 0) }
    return Rectangle(
        bounds.x + insets.left,
        bounds.y + insets.top,
        (bounds.width - insets.left - insets.right).coerceAtLeast(1),
        (bounds.height - insets.top - insets.bottom).coerceAtLeast(1),
    )
}

/** Primary screen work area, for clamping the default window size. */
internal fun desktopPrimaryWorkArea(): Rectangle? = runCatching {
    desktopWorkArea(
        GraphicsEnvironment.getLocalGraphicsEnvironment()
            .defaultScreenDevice.defaultConfiguration,
    )
}.getOrNull()

/**
 * Clamps [geometry] to [workArea]: size no larger than the work area, title
 * bar (top strip) inside it, and at least [DesktopWindowGeometry.MinUsableSize]
 * of width reachable. Pure, for tests.
 */
internal fun clampDesktopWindowGeometry(
    geometry: DesktopWindowGeometry,
    workArea: Rectangle,
): DesktopWindowGeometry {
    val width = geometry.width.coerceAtMost(workArea.width.toFloat())
    val height = geometry.height.coerceAtMost(workArea.height.toFloat())
    val minX = workArea.x + DesktopWindowGeometry.MinUsableSize - width
    val maxX = workArea.x + workArea.width - DesktopWindowGeometry.MinUsableSize
    val x = if (minX <= maxX) geometry.x.coerceIn(minX, maxX) else workArea.x.toFloat()
    // Title bar must stay grabbable: top edge inside the work area, with at
    // least a 40-unit strip above the bottom edge.
    val maxY = workArea.y + workArea.height - TitleBarStrip
    val y = if (workArea.y <= maxY) {
        geometry.y.coerceIn(workArea.y.toFloat(), maxY)
    } else {
        workArea.y.toFloat()
    }
    return DesktopWindowGeometry(x = x, y = y, width = width, height = height)
}

private const val TitleBarStrip = 40f
