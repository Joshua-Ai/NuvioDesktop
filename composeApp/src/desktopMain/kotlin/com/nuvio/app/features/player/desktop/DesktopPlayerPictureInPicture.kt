package com.nuvio.app.features.player.desktop

import androidx.compose.ui.unit.IntSize
import co.touchlab.kermit.Logger
import com.nuvio.app.features.settings.AppIconRepository
import com.nuvio.app.features.settings.windowIcons
import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.awt.Rectangle
import java.awt.Window
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Coordinates the independent PiP window without moving the Compose/AWT Canvas. */
internal object DesktopPlayerPictureInPicture {
    private val log = Logger.withTag("DesktopPlayerPiP")
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes.asStateFlow()

    @Volatile
    var isEnabled: Boolean = false
        private set

    private var host: NativePlayerHost? = null
    private var controller: NativePlayerController? = null
    @Volatile
    internal var pipWindow: DesktopPlayerPipWindow? = null
    @Volatile
    private var windowTitle = ""
    @Volatile
    private var lastVideoSize = IntSize.Zero
    private var transition = false
    private var lastToggleAtMs = 0L

    fun setHost(value: NativePlayerHost) = onEdt {
        host = value
    }

    fun setController(value: NativePlayerController) = onEdt {
        controller = value
    }

    fun onSurfaceCreated(player: NativePlayerController) {
        if (!isEnabled || controller !== player) return
        val pipHost = pipWindow?.videoHolderPanel ?: return
        if (!player.reparentSurface(pipHost)) {
            log.w { "failed to attach the new player surface to PiP" }
            clear()
        }
    }

    fun setWindowTitle(title: String) {
        // Called from a LaunchedEffect keyed on the whole controls state;
        // don't queue an EDT runnable when nothing changed -- including in
        // PiP, where this previously posted (and no-opped) every time.
        // windowTitle is updated synchronously so repeats are filtered
        // before the EDT runs; enterOnEdt reads it for the new window.
        if (title == windowTitle) return
        windowTitle = title
        onEdt { pipWindow?.updateWindowTitle(title) }
    }

    fun update(isPlaying: Boolean, videoSize: IntSize) {
        // SideEffect on every player recomposition (250ms snapshot cadence):
        // skip the EDT hop entirely when the size is unchanged, in PiP too
        // (enterOnEdt already applied the current size's aspect ratio).
        if (videoSize == lastVideoSize) return
        lastVideoSize = videoSize
        onEdt { updateOnEdt(videoSize) }
    }

    private fun updateOnEdt(videoSize: IntSize) {
        pipWindow?.let { window ->
            if (videoSize.width > 0 && videoSize.height > 0) {
                val ratio = videoSize.width.toFloat() / videoSize.height.toFloat()
                // Epsilon, not float equality: mpv dw/dh jitter (crop
                // changes) must not re-resize/re-clamp the window repeatedly.
                if (abs(window.aspectRatio - ratio) < 0.001f) return@let
                window.aspectRatio = ratio
                runCatching {
                    val windowPointer = AwtNativeViewResolver.resolveNativeViewPointer(window)
                    NativePlayerBridge.setWindowAspectRatio(windowPointer, ratio)
                }.onFailure { error -> log.w(error) { "failed to update PiP aspect ratio" } }
                window.bounds = desktopPipBoundsClampedToWorkArea(
                    desktopPipBoundsForAspectRatio(window.bounds, ratio),
                    ratio,
                    workAreaFor(window),
                )
                window.revalidate()
            }
        }
    }

    fun toggle() = onEdt {
        if (!isSupportedHost) {
            // Linux: mpv embeds via `wid` into the host window, there is no
            // container surface to reparent. The button/settings row are
            // hidden there; this is the shortcut/gamepad path.
            log.w { "PiP is not supported on this host (${DesktopHostOs.current})" }
            return@onEdt
        }
        // Mini-player setting gate: entering PiP is blocked when disabled;
        // restoring an already-open PiP window always works.
        if (!isEnabled &&
            !com.nuvio.app.features.player.PlayerSettingsRepository.uiState.value.miniPlayerEnabled
        ) {
            return@onEdt
        }
        if (transition) return@onEdt
        val now = System.currentTimeMillis()
        if (now - lastToggleAtMs < 300L) return@onEdt
        lastToggleAtMs = now
        log.d { "toggle enabled=$isEnabled host=${host != null} controller=${controller != null}" }
        if (isEnabled) restoreOnEdt() else enterOnEdt()
    }

    fun clear() = onEdt {
        if (transition || !isEnabled) return@onEdt
        restoreOnEdt()
    }

    fun release() = onEdt {
        transition = true
        val window = pipWindow
        window?.let { DesktopWindowModeStorage.savePipBounds(it.bounds) }
        // Hand the surface back before disposing the PiP window if we can:
        // disposing first destroys a still-parented surface with the window.
        val mainHost = host
        val player = controller
        if (window != null && mainHost != null && mainHost.isDisplayable && player != null) {
            val restored = player.reparentSurface(mainHost)
            if (!restored) {
                // Player is going away, so dispose proceeds regardless --
                // but say so loudly instead of burying it at debug.
                log.w { "release: PiP surface reparent-back failed; disposing PiP window anyway" }
            }
        } else if (window != null) {
            log.w { "release: no displayable host/player to hand the PiP surface back to" }
        }
        if (window != null) {
            runCatching {
                val windowPointer = AwtNativeViewResolver.resolveNativeViewPointer(window)
                NativePlayerBridge.setWindowResizable(windowPointer, false)
            }
        }
        pipWindow = null
        isEnabled = false
        controller?.setPictureInPictureActive(false)
        window?.dispose()
        host = null
        controller = null
        lastVideoSize = IntSize.Zero
        transition = false
        notifyChanged()
    }

    private fun enterOnEdt() {
        val mainHost = host ?: return
        val player = controller ?: return
        if (!mainHost.isDisplayable) return

        transition = true
        val owner = currentWindow() ?: SwingUtilities.getWindowAncestor(mainHost)
        val window = DesktopPlayerPipWindow(
            // Deliberately ownerless: PiP stays visible/raised independently
            // of the main window (incl. hide-to-tray); placement is persisted
            // instead (see computeDefaultBounds / savePipBounds).
            ownerWindow = null,
            onCloseRequested = ::clear,
            onResized = { controller?.layoutNativeSubviews() },
            onFocusGained = { controller?.requestKeyboardFocus() },
        ).apply {
            aspectRatio = videoAspectRatio()
            updateWindowTitle(windowTitle)
            bounds = computeDefaultBounds(owner, aspectRatio)
            isAlwaysOnTop = true
            AppIconRepository.ensureLoaded()
            val icon = AppIconRepository.state.value.selected
            runCatching {
                val images = icon.windowIcons()
                if (images.isNotEmpty()) iconImages = images
            }.onFailure { error -> log.w(error) { "failed to set PiP window icon key=${icon.key}" } }
            isVisible = true
        }
        pipWindow = window

        runCatching {
            val windowPointer = AwtNativeViewResolver.resolveNativeViewPointer(window)
            NativePlayerBridge.setWindowAspectRatio(windowPointer, window.aspectRatio)
            NativePlayerBridge.setWindowResizable(windowPointer, true)
            window.validate()
        }.onFailure { error -> log.w(error) { "failed to enable PiP native resize" } }

        val pipHost = window.videoHolderPanel
        log.d { "created window displayable=${window.isDisplayable} visible=${window.isVisible} pipHostDisplayable=${pipHost.isDisplayable}" }
        if (!pipHost.isDisplayable) {
            window.dispose()
            pipWindow = null
            transition = false
            return
        }
        if (!player.reparentSurface(pipHost)) {
            log.w { "native surface reparent failed; closing PiP window" }
            window.dispose()
            pipWindow = null
            transition = false
            return
        }
        player.setPictureInPictureActive(true)
        isEnabled = true
        log.d { "PiP entered" }
        transition = false
        notifyChanged()
        window.toFront()
        window.requestFocus()
    }

    private fun restoreOnEdt() {
        val window = pipWindow ?: return
        // Remember where the user left PiP for the next toggle/session.
        DesktopWindowModeStorage.savePipBounds(window.bounds)
        val mainHost = host
        val player = controller

        transition = true
        if (mainHost != null && mainHost.isDisplayable && player != null) {
            val restored = player.reparentSurface(mainHost)
            log.d { "restoring PiP native surface success=$restored" }
            if (!restored) {
                // The surface is still parented to the PiP window. Disposing
                // it now would destroy the video; stay in PiP so the user
                // can retry restore (or close the player, which releases).
                log.w { "PiP restore failed; keeping PiP window open" }
                transition = false
                notifyChanged()
                return
            }
            mainHost.requestFocusInWindow()
        } else {
            log.w { "PiP restore has no displayable host/player; closing PiP window" }
        }
        player?.setPictureInPictureActive(false)
        runCatching {
            val windowPointer = AwtNativeViewResolver.resolveNativeViewPointer(window)
            NativePlayerBridge.setWindowResizable(windowPointer, false)
        }
        window.isVisible = false
        window.dispose()
        pipWindow = null
        isEnabled = false
        transition = false
        notifyChanged()
    }

    /** Windows/macOS only; see the Linux note in [toggle]. */
    val isSupportedHost: Boolean
        get() = DesktopHostOs.current == DesktopHostOs.WINDOWS ||
            DesktopHostOs.current == DesktopHostOs.MACOS

    private fun videoAspectRatio(): Float =
        if (lastVideoSize.width > 0 && lastVideoSize.height > 0) {
            lastVideoSize.width.toFloat() / lastVideoSize.height.toFloat()
        } else {
            16f / 9f
        }

    private fun workAreaFor(window: Window?): Rectangle {
        val configuration = window?.graphicsConfiguration
            ?: GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
        val screen = configuration.bounds
        val insets = ToolkitInsets.get(configuration)
        return Rectangle(
            screen.x + insets.left,
            screen.y + insets.top,
            (screen.width - insets.left - insets.right).coerceAtLeast(1),
            (screen.height - insets.top - insets.bottom).coerceAtLeast(1),
        )
    }

    private fun computeDefaultBounds(window: Window?, aspectRatio: Float): Rectangle {
        // Restore the user's last PiP placement, clamped into the work area
        // of the screen it was on (or the owner's, if that screen is gone).
        DesktopWindowModeStorage.loadPipBounds()?.let { saved ->
            val centerX = saved.x + saved.width / 2
            val centerY = saved.y + saved.height / 2
            val savedWorkArea = runCatching {
                GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
                    .map { it.defaultConfiguration }
                    .firstOrNull { config ->
                        val bounds = config.bounds
                        centerX >= bounds.x && centerX < bounds.x + bounds.width &&
                            centerY >= bounds.y && centerY < bounds.y + bounds.height
                    }?.let(::desktopWorkArea)
            }.getOrNull()
            return desktopPipBoundsClampedToWorkArea(
                saved,
                aspectRatio,
                savedWorkArea ?: workAreaFor(window),
            )
        }
        val workArea = workAreaFor(window)
        // First-run width scales with the display instead of a fixed 480px
        // (huge on 1366x768, tiny on 4K); saved bounds take over after that.
        val defaultWidth = (workArea.width * 0.35f).roundToInt().coerceIn(320, 640)
        val size = desktopPipBoundsForAspectRatio(Rectangle(0, 0, defaultWidth, 180), aspectRatio)
        // Clamp into the work area: a portrait video at 480 wide is 853 tall
        // and would otherwise open partly off-screen on a 1366x768 laptop.
        return desktopPipBoundsClampedToWorkArea(
            Rectangle(
                workArea.x + workArea.width - size.width - 24,
                workArea.y + workArea.height - size.height - 24,
                size.width,
                size.height,
            ),
            aspectRatio,
            workArea,
        )
    }

    private fun currentWindow(): Window? =
        KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
            ?: Window.getWindows().firstOrNull { it.isDisplayable && it.isVisible }

    private fun onEdt(action: () -> Unit) {
        if (SwingUtilities.isEventDispatchThread()) action() else SwingUtilities.invokeLater(action)
    }

    private fun notifyChanged() {
        _changes.value += 1
    }
}

private object ToolkitInsets {
    fun get(configuration: java.awt.GraphicsConfiguration): java.awt.Insets =
        runCatching { java.awt.Toolkit.getDefaultToolkit().getScreenInsets(configuration) }
            .getOrElse { java.awt.Insets(0, 0, 0, 0) }
}
