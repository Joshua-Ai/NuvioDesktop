package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import com.nuvio.app.controller.ControllerDirection
import com.nuvio.app.controller.ControllerEvent
import com.nuvio.app.controller.ControllerFocusEngine
import com.nuvio.app.controller.ControllerManager
import com.nuvio.app.controller.ControllerScreenType
import com.nuvio.app.controller.DesktopControllerInput
import com.nuvio.app.controller.XboxButton
import com.nuvio.app.controller.audio.ControllerSoundPlayer
import com.nuvio.app.controller.audio.DesktopControllerSound
import com.nuvio.app.controller.rememberIsControllerNavigationActive
import com.nuvio.app.features.player.PlayerCommand
import com.nuvio.app.features.player.PlayerControllerBridge
import com.nuvio.app.features.player.desktop.DesktopHostOs
import com.nuvio.app.features.player.desktop.DesktopPlayerPictureInPicture
import com.nuvio.app.features.player.desktop.toggleDesktopAppFullscreen
import java.awt.AWTEvent
import java.awt.Component
import java.awt.Cursor
import java.awt.Point
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.AWTEventListener
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import kotlinx.coroutines.delay

/**
 * Route generation whose screen already received a seeded Compose focus. Compose keeps previous
 * NavDisplay entries composed but unplaced, so focus can be parked on a screen the user has already
 * left; a directional move from there fails and the incoming screen never receives focus.
 */
private var seededComposeRouteGeneration = -1

/** Seeds the incoming screen exactly once per route change and moves focus as requested. */
private fun FocusManager.seedRouteFocusIfNeeded(): Boolean {
    val generation = ControllerFocusEngine.routeGeneration.value
    if (seededComposeRouteGeneration == generation) return false
    seededComposeRouteGeneration = generation
    clearFocus(force = true)
    return moveFocus(FocusDirection.Next)
}

/**
 * Resolves the AWT component that actually receives Compose key input.
 *
 * Compose registers its key listener on the Skia content component inside the app window, not on
 * the window itself. When the window is not the OS focus owner (a controller does not require
 * window focus) [KeyboardFocusManager.getFocusOwner] is null or points elsewhere, so the synthetic
 * Enter must be delivered to that content component directly.
 */
private fun resolveComposeInputComponent(): java.awt.Component? {
    val focusManager = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager()
    focusManager.focusOwner?.let { return it }

    val window = java.awt.Window.getWindows().lastOrNull { it.isShowing && it.isActive && it.isFocusableWindow }
        ?: java.awt.Window.getWindows().lastOrNull { it.isShowing && it.isFocusableWindow }
        ?: return null

    fun deepestKeyTarget(component: java.awt.Component): java.awt.Component? {
        if (component is java.awt.Container) {
            component.components.forEach { child ->
                deepestKeyTarget(child)?.let { return it }
            }
        }
        return component.takeIf { it.isVisible && it.isFocusable && it.keyListeners.isNotEmpty() }
    }

    return deepestKeyTarget(window) ?: window
}

/**
 * Replays a gamepad A press as a real Enter key event, which is what Compose's clickable/button
 * keyboard handling listens for. This mirrors the keyboard path exactly, so text fields keep
 * consuming Enter themselves.
 */
private fun replayEnterAsKeyEvent() = replayKeyAsKeyEvent(KeyEvent.VK_ENTER)

private fun replayKeyAsKeyEvent(keyCode: Int) {
    val focusManager = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager()
    val target = resolveComposeInputComponent() ?: return
    target.requestFocusInWindow()
    val timestamp = System.currentTimeMillis()
    javax.swing.SwingUtilities.invokeLater {
        focusManager.redispatchEvent(
            target,
            KeyEvent(target, KeyEvent.KEY_PRESSED, timestamp, 0, keyCode, KeyEvent.CHAR_UNDEFINED),
        )
        focusManager.redispatchEvent(
            target,
            KeyEvent(target, KeyEvent.KEY_RELEASED, timestamp, 0, keyCode, KeyEvent.CHAR_UNDEFINED),
        )
    }
}

/**
 * Activates the Compose-focused control by replaying the gamepad A press as a real Enter key, which
 * is what Compose's clickable/button keyboard handling listens for. Compose's own focus keeps the
 * current item selected, so nothing is re-seeded here (that would move the user's focus).
 */
private fun FocusManager.activateSpatialFocus() {
    replayEnterAsKeyEvent()
}

/** Moves Compose focus for screens that are not instrumented with controllerFocusable. */
private fun FocusManager.moveSpatialFocus(direction: ControllerDirection): Boolean {
    val composeDirection = when (direction) {
        ControllerDirection.Left -> FocusDirection.Left
        ControllerDirection.Right -> FocusDirection.Right
        ControllerDirection.Up -> FocusDirection.Up
        ControllerDirection.Down -> FocusDirection.Down
    }
    if (moveFocus(composeDirection)) return true

    // Nothing holds Compose focus (e.g. the spatial ring was cleared when a Compose-driven route
    // opened): seed a target immediately, even if this route was already seeded once.
    if (!com.nuvio.app.core.ui.FocusPresence.hasAnyFocus) {
        clearFocus(force = true)
        if (moveFocus(FocusDirection.Next)) {
            return moveFocus(composeDirection)
        }
    }

    // Seed the incoming screen once per route change, then apply the requested move so the first
    // arrow press reacts instead of being swallowed (previously users had to press Tab).
    if (seedRouteFocusIfNeeded()) {
        return moveFocus(composeDirection)
    }
    return false
}

private val blankCursor: Cursor by lazy {
    val transparent = java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_ARGB)
    Toolkit.getDefaultToolkit().createCustomCursor(transparent, Point(0, 0), "nuvio-blank")
}

internal fun hideNavigationCursor(components: Collection<Component>, hidden: Cursor): () -> Unit {
    val previous = components.associateWith { component ->
        component.cursor.takeIf { component.isCursorSet && it.type != Cursor.HAND_CURSOR }
    }
    previous.keys.forEach { it.cursor = hidden }
    return {
        previous.forEach { (component, cursor) ->
            if (component.cursor === hidden) component.cursor = cursor
        }
    }
}

internal fun MouseEvent.isPointerInput(initialPosition: Point?): Boolean = when (id) {
    MouseEvent.MOUSE_MOVED -> locationOnScreen != initialPosition
    MouseEvent.MOUSE_DRAGGED, MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_WHEEL -> true
    else -> false
}

private fun releasePointerHover(pointer: Point) {
    val queue = Toolkit.getDefaultToolkit().systemEventQueue
    Window.getWindows().filter { it.isShowing }.forEach { window ->
        val target = deepestMouseTarget(window) ?: return@forEach
        val point = Point(pointer)
        javax.swing.SwingUtilities.convertPointFromScreen(point, target)
        queue.postEvent(
            MouseEvent(target, MouseEvent.MOUSE_EXITED, System.currentTimeMillis(), 0, point.x, point.y, 0, false),
        )
    }
}

private fun deepestMouseTarget(component: java.awt.Component): java.awt.Component? {
    if (component is java.awt.Container) {
        component.components.forEach { child ->
            deepestMouseTarget(child)?.let { return it }
        }
    }
    return component.takeIf { it.isVisible && it.mouseMotionListeners.isNotEmpty() }
}

internal fun KeyEvent.navigationShortcut(mac: Boolean): XboxButton? {
    if (isAltDown || isAltGraphDown) return null
    // Ctrl+B / Ctrl+Tab must not steal keys while typing; Ctrl+K / Ctrl+F
    // focusing search from a text field is the intended behaviour.
    val inTextField = component?.inputMethodRequests != null ||
        ControllerFocusEngine.focusedNodeSnapshot.value?.isTextInput == true
    if (isControlDown && keyCode == KeyEvent.VK_TAB) {
        if (inTextField) return null
        return if (isShiftDown) XboxButton.LB else XboxButton.RB
    }
    if (!isShiftDown && (isControlDown || mac && isMetaDown)) {
        if (keyCode == KeyEvent.VK_K || keyCode == KeyEvent.VK_F) return XboxButton.Y
        if (keyCode == KeyEvent.VK_B) return if (inTextField) null else XboxButton.Menu
    }
    if (keyCode == KeyEvent.VK_CONTEXT_MENU || (isShiftDown && keyCode == KeyEvent.VK_F10)) {
        if (inTextField) return null
        return XboxButton.X
    }
    return null
}

/**
 * Player letter/page keys for when Compose (not the native controls overlay) owns keyboard focus.
 *
 * The overlay (controls.js) handles the same keys while it is focused, so the two paths must
 * agree — see DesktopShortcutHelp for the shared table. Panel keys toggle their panel in both
 * layers. Plain letters require no Shift (Shift+letter is only the explicit Shift+N / Shift+J/L
 * fine-seek / Shift+,/. speed bindings, plus Shift+/ for help), so Caps Lock / Shift accidents
 * do not open panels. F (fullscreen) is handled by the dispatcher, not a PlayerCommand, because
 * it toggles the desktop window / PiP rather than player state.
 */
internal fun KeyEvent.playerShortcut(): PlayerCommand? {
    if (isControlDown || isMetaDown || isAltDown || isAltGraphDown) return null
    // Never steal typing from party chat / subtitle search / any text field in the player.
    if (component?.inputMethodRequests != null) return null
    if (isShiftDown) {
        return when (keyCode) {
            KeyEvent.VK_J -> PlayerCommand.FineSeekBack
            KeyEvent.VK_L -> PlayerCommand.FineSeekForward
            KeyEvent.VK_N -> PlayerCommand.NextEpisode
            KeyEvent.VK_COMMA -> PlayerCommand.SpeedDown
            KeyEvent.VK_PERIOD -> PlayerCommand.SpeedUp
            else -> null
        }
    }
    return when (keyCode) {
        KeyEvent.VK_J -> PlayerCommand.SeekBack
        KeyEvent.VK_L -> PlayerCommand.SeekForward
        KeyEvent.VK_K -> PlayerCommand.TogglePlayback
        KeyEvent.VK_A, KeyEvent.VK_T -> PlayerCommand.Audio
        KeyEvent.VK_S -> PlayerCommand.Subtitles
        KeyEvent.VK_E -> PlayerCommand.Episodes
        KeyEvent.VK_Q -> PlayerCommand.Sources
        KeyEvent.VK_R -> PlayerCommand.Quality
        KeyEvent.VK_C -> PlayerCommand.LiveChannels
        KeyEvent.VK_G -> PlayerCommand.SubtitleDelayEarlier
        KeyEvent.VK_H -> PlayerCommand.SubtitleDelayLater
        KeyEvent.VK_P -> PlayerCommand.PictureInPicture
        KeyEvent.VK_M -> PlayerCommand.ToggleMute
        KeyEvent.VK_B -> PlayerCommand.CycleAudioTrack
        KeyEvent.VK_V -> PlayerCommand.ToggleSubtitles
        KeyEvent.VK_O -> PlayerCommand.SubtitleOpacityToggle
        KeyEvent.VK_I -> PlayerCommand.SubtitleOpacityDown
        KeyEvent.VK_BACK_QUOTE -> PlayerCommand.CycleSpeed
        KeyEvent.VK_SLASH -> PlayerCommand.SpeedReset
        KeyEvent.VK_PAGE_UP -> PlayerCommand.ChannelNext
        KeyEvent.VK_PAGE_DOWN -> PlayerCommand.ChannelPrevious
        else -> null
    }
}

/** Panel commands that may run (to close their panel) while a panel is open. */
internal val PlayerCommand.isPanelToggle: Boolean
    get() = this == PlayerCommand.Audio || this == PlayerCommand.Subtitles ||
        this == PlayerCommand.Episodes || this == PlayerCommand.Sources ||
        this == PlayerCommand.Quality || this == PlayerCommand.LiveChannels

/**
 * Keys whose auto-repeat is meaningful (seek / volume / delay / opacity /
 * speed steps / channel zap). Every other shortcut key is a toggle and its
 * repeat is swallowed, so holding it cannot flicker panels or playback.
 */
internal fun KeyEvent.isRepeatableShortcutKey(): Boolean = when (keyCode) {
    KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_UP, KeyEvent.VK_DOWN,
    KeyEvent.VK_J, KeyEvent.VK_L, KeyEvent.VK_G, KeyEvent.VK_H, KeyEvent.VK_I,
    KeyEvent.VK_COMMA, KeyEvent.VK_PERIOD,
    KeyEvent.VK_PAGE_UP, KeyEvent.VK_PAGE_DOWN,
    -> true
    else -> false
}

/**
 * Coalesces held plain-skip keys (input-final2 C4): each Seek/FineSeek is an
 * exact mpv seek, and OS auto-repeat fires ~9.5/s, so a held ArrowLeft/J was
 * a seek storm on the Go 2's 2 cores. The first press dispatches immediately
 * (single-tap latency unchanged); auto-repeats dispatch at most once per
 * [windowMs] (~4/s, still 40 s/s at a 10 s step). Deliberate re-presses
 * (key released in between, so not a repeat) always dispatch. The command
 * carries no multiplier, so intermediate repeats are dropped rather than
 * summed -- accumulating the delta needs a seek-by-amount command in the
 * player layer.
 */
internal class PlainSkipCoalescer(private val windowMs: Long = 250L) {
    private var lastSeekAtMs = Long.MIN_VALUE

    /** True when [command] should dispatch now; false = swallow this repeat. */
    fun shouldDispatch(command: PlayerCommand, isRepeat: Boolean, nowMs: Long): Boolean {
        if (command != PlayerCommand.SeekBack && command != PlayerCommand.SeekForward &&
            command != PlayerCommand.FineSeekBack && command != PlayerCommand.FineSeekForward
        ) {
            return true
        }
        if (isRepeat && nowMs - lastSeekAtMs < windowMs) return false
        lastSeekAtMs = nowMs
        return true
    }
}

@Composable
actual fun PlatformKeyboardNavigationHost() {
    val focusManager = LocalFocusManager.current
    // Popups and modal sheets own their own focus manager; arrows must move focus inside them.
    val activeFocusManager = { ComposePopupFocus.active ?: focusManager }

    DesktopKeyboardShortcutHost()

    // Controller polling + navigation feedback sounds. DesktopControllerInput normalises XInput
    // (Windows) and SDL2 (Linux/macOS) into the same spatial-engine events.
    DisposableEffect(Unit) {
        DesktopControllerSound.install()
        DesktopControllerInput.start()
        onDispose {
            DesktopControllerInput.stop()
            DesktopControllerSound.uninstall()
        }
    }

    val navigationActive = rememberIsControllerNavigationActive()
    DisposableEffect(navigationActive) {
        if (!navigationActive) return@DisposableEffect onDispose {}
        val pointer = runCatching { java.awt.MouseInfo.getPointerInfo()?.location }.getOrNull()
        val windows = Window.getWindows().filter { it.isShowing && it.isFocusableWindow }
        val restore = hideNavigationCursor(windows + listOfNotNull(resolveComposeInputComponent()), blankCursor)
        pointer?.let(::releasePointerHover)
        val listener = AWTEventListener { event ->
            if (event is MouseEvent && event.isPointerInput(pointer)) {
                restore()
                ControllerManager.forceDeactivateController()
            }
        }
        Toolkit.getDefaultToolkit().addAWTEventListener(
            listener,
            AWTEvent.MOUSE_EVENT_MASK or AWTEvent.MOUSE_MOTION_EVENT_MASK or AWTEvent.MOUSE_WHEEL_EVENT_MASK,
        )
        onDispose {
            Toolkit.getDefaultToolkit().removeAWTEventListener(listener)
            restore()
        }
    }

    // Compose-driven routes (settings leaves, details) start with no focus target, which left
    // Return dead and Esc/Tab jumping to the sidebar. Seed a focus target once the route settles.
    LaunchedEffect(Unit) {
        ControllerFocusEngine.routeGeneration.collect {
            delay(180)
            if (ControllerFocusEngine.hasInteractiveContent) return@collect
            if (FocusPresence.hasAnyFocus) return@collect
            focusManager.clearFocus(force = true)
            if (!ContentEntry.request()) focusManager.moveFocus(FocusDirection.Next)
        }
    }

    // Gamepad events the spatial engine cannot consume (profile picker, details, streams, settings,
    // player) are bridged into Compose focus so the controller behaves like the keyboard there.
    LaunchedEffect(focusManager) {
        ControllerManager.unhandledEvents.collect { event ->
            when (event) {
                is ControllerEvent.Navigate -> {
                    ControllerManager.notifyNavigationInput()
                    // A focused range control (rating stars/slider) consumes Left/Right
                    // itself; replay as a real arrow key instead of moving focus away.
                    if (HorizontalRangeFocus.hasFocus &&
                        (event.direction == ControllerDirection.Left ||
                            event.direction == ControllerDirection.Right)
                    ) {
                        replayKeyAsKeyEvent(
                            if (event.direction == ControllerDirection.Left) {
                                KeyEvent.VK_LEFT
                            } else {
                                KeyEvent.VK_RIGHT
                            },
                        )
                        ControllerSoundPlayer.playNavigate()
                        return@collect
                    }
                    val padMoved = activeFocusManager().moveSpatialFocus(event.direction)
                    if (padMoved) {
                        ControllerSoundPlayer.playNavigate()
                    } else if (event.direction == ControllerDirection.Up || event.direction == ControllerDirection.Down) {
                        ControllerFocusEngine.scrollActivePage(down = event.direction == ControllerDirection.Down)
                    }
                }
                is ControllerEvent.ButtonPressed -> when (event.button) {
                    XboxButton.A -> {
                        ControllerSoundPlayer.playSelect()
                        activeFocusManager().activateSpatialFocus()
                    }
                    // The engine routes B to registered global back handlers; when a screen does not
                    // register one, fall back to the same navigation back used by the Escape key.
                    XboxButton.B -> {
                        ControllerSoundPlayer.playBack()
                        DesktopEscapeShortcut.onBack?.invoke()
                    }
                    else -> Unit
                }
                else -> Unit
            }
        }
    }

    DisposableEffect(Unit) {
        // AWT has no repeat flag: track pressed keys so toggle shortcuts do
        // not flicker at the OS repeat rate while held. The timestamp guard
        // recovers if a release was missed (focus change while held).
        val pressedShortcutKeys = mutableMapOf<Int, Long>()
        val seekCoalescer = PlainSkipCoalescer()
        val dispatcher = java.awt.KeyEventDispatcher { event: KeyEvent ->
            if (event.id == KeyEvent.KEY_RELEASED) {
                pressedShortcutKeys.remove(event.keyCode)
                return@KeyEventDispatcher false
            }
            if (event.id != KeyEvent.KEY_PRESSED) return@KeyEventDispatcher false
            val nowMs = System.currentTimeMillis()
            val previousPressMs = pressedShortcutKeys.put(event.keyCode, nowMs)
            val isRepeat = previousPressMs != null && nowMs - previousPressMs < 1_000L
            if (isRepeat && !event.isRepeatableShortcutKey() &&
                event.component?.inputMethodRequests == null &&
                (event.playerShortcut() != null || event.keyCode == KeyEvent.VK_SPACE ||
                    event.keyCode == KeyEvent.VK_ENTER || event.keyCode == KeyEvent.VK_F ||
                    event.navigationShortcut(DesktopHostOs.current == DesktopHostOs.MACOS) != null)
            ) {
                return@KeyEventDispatcher true
            }

            val isPlayerActive = ControllerManager.screenContext.value.screenType ==
                ControllerScreenType.Player

            // With a player panel/modal/chat open, arrows/Space/Enter/letters belong to panel
            // focus (handled by the generic paths below), not playback — same rule the
            // controls overlay applies while its modal is open.
            val playerPanelOpen = isPlayerActive && PlayerControllerBridge.isPanelOpen()

            // Inside the player the arrows are playback controls, not focus movement.
            // With a panel open only the panel-toggle keys run (to close it);
            // everything else belongs to panel focus below.
            if (isPlayerActive) {
                val modified = event.isControlDown || event.isMetaDown ||
                    event.isAltDown || event.isAltGraphDown
                if (!playerPanelOpen && !modified && !event.isShiftDown &&
                    event.component?.inputMethodRequests == null &&
                    (event.keyCode == KeyEvent.VK_SPACE || event.keyCode == KeyEvent.VK_ENTER)
                ) {
                    // Enter activates a visible skip prompt first (overlay parity).
                    val command = if (event.keyCode == KeyEvent.VK_ENTER &&
                        PlayerControllerBridge.isSkipPromptVisible()
                    ) {
                        PlayerCommand.SkipPrompt
                    } else {
                        PlayerCommand.TogglePlayback
                    }
                    if (PlayerControllerBridge.dispatch(command)) {
                        return@KeyEventDispatcher true
                    }
                }
                if (!playerPanelOpen && !modified && !event.isShiftDown &&
                    event.keyCode == KeyEvent.VK_F &&
                    event.component?.inputMethodRequests == null
                ) {
                    // Same as the overlay's F: exit PiP if in it, else fullscreen.
                    if (DesktopPlayerPictureInPicture.isEnabled) {
                        DesktopPlayerPictureInPicture.toggle()
                    } else {
                        toggleDesktopAppFullscreen()
                    }
                    return@KeyEventDispatcher true
                }
                val playerCommand = event.playerShortcut()
                if (playerCommand != null && (!playerPanelOpen || playerCommand.isPanelToggle)) {
                    // Held J/L: swallow coalesced repeats instead of dispatching
                    // an exact seek per OS auto-repeat (C4).
                    if (!seekCoalescer.shouldDispatch(playerCommand, isRepeat, nowMs)) {
                        return@KeyEventDispatcher true
                    }
                    if (PlayerControllerBridge.dispatch(playerCommand)) {
                        ControllerManager.notifyNavigationInput()
                        return@KeyEventDispatcher true
                    }
                }
            }

            // Keyboard equivalents of the controller hint-bar actions. They mirror the gamepad
            // handlers (Y=Search, LB/RB=Tabs, Menu=Navigation, X=Options) and are ignored inside
            // the player, where those keys belong to playback.
            if (!isPlayerActive) {
                val shortcut = event.navigationShortcut(DesktopHostOs.current == DesktopHostOs.MACOS)
                if (shortcut != null && ControllerManager.dispatchKeyboardShortcut(shortcut)) {
                    return@KeyEventDispatcher true
                }
            }

            // Enter activates the spatially focused item. Fall through to Compose when the engine
            // has nothing registered, so regular buttons keep their native Enter handling.
            if (event.keyCode == KeyEvent.VK_ENTER) {
                if (event.isControlDown || event.isMetaDown || event.isAltDown) {
                    return@KeyEventDispatcher false
                }
                if (event.component?.inputMethodRequests != null) return@KeyEventDispatcher false
                return@KeyEventDispatcher ControllerManager.dispatchKeyboardSelect()
            }

            if (event.keyCode == KeyEvent.VK_TAB) {
                ControllerFocusEngine.clearFocus()
                ControllerManager.notifyNavigationInput()
                return@KeyEventDispatcher false
            }

            val direction = when (event.keyCode) {
                KeyEvent.VK_LEFT -> ControllerDirection.Left
                KeyEvent.VK_RIGHT -> ControllerDirection.Right
                KeyEvent.VK_UP -> ControllerDirection.Up
                KeyEvent.VK_DOWN -> ControllerDirection.Down
                else -> return@KeyEventDispatcher false
            }

            val horizontal = direction == ControllerDirection.Left || direction == ControllerDirection.Right
            // Arrows belong to the text field while typing (caret/selection movement,
            // including Up/Down in multiline fields); Tab/arrows after leaving the
            // field still move focus. Modified arrows keep their text-editing meaning.
            if (event.component?.inputMethodRequests != null) {
                return@KeyEventDispatcher false
            }
            // A focused range control (rating stars/slider) adjusts with Left/Right.
            if (horizontal && event.modifiersEx == 0 && HorizontalRangeFocus.hasFocus) {
                return@KeyEventDispatcher false
            }

            // Modified arrows keep their text/OS meaning (Alt+Left is back,
            // handled by DesktopKeyboardShortcutHost); never seek/volume.
            if (event.isControlDown || event.isMetaDown || event.isAltDown || event.isAltGraphDown) {
                return@KeyEventDispatcher false
            }

            if (isPlayerActive && !playerPanelOpen) {
                val command = when (direction) {
                    ControllerDirection.Left ->
                        if (event.isShiftDown) PlayerCommand.FineSeekBack else PlayerCommand.SeekBack
                    ControllerDirection.Right ->
                        if (event.isShiftDown) PlayerCommand.FineSeekForward else PlayerCommand.SeekForward
                    ControllerDirection.Up -> PlayerCommand.VolumeUp
                    ControllerDirection.Down -> PlayerCommand.VolumeDown
                }
                // Held Left/Right: same coalescing as J/L (C4); volume repeats
                // pass through (cheap, no exact seek).
                if (!seekCoalescer.shouldDispatch(command, isRepeat, nowMs)) {
                    return@KeyEventDispatcher true
                }
                if (PlayerControllerBridge.dispatch(command)) {
                    ControllerManager.notifyNavigationInput()
                    ControllerSoundPlayer.playNavigate()
                    return@KeyEventDispatcher true
                }
            }

            // The spatial engine drives instrumented screens (home shelves, catalog grids, sidebar).
            if (ControllerManager.dispatchKeyboardNavigation(direction)) {
                if (event.component?.inputMethodRequests != null && ControllerFocusEngine.focusedNodeSnapshot.value?.isTextInput == false) {
                    activeFocusManager().clearFocus()
                }
                return@KeyEventDispatcher true
            }

            // Screens without engine nodes (details, streams, settings, player) use Compose's own
            // directional focus search. When focus cannot move further but the page has more
            // content, scroll it a page so navigation keeps going to the end of the list.
            ControllerManager.notifyNavigationInput()
            if (activeFocusManager().moveSpatialFocus(direction)) {
                ControllerSoundPlayer.playNavigate()
            } else if (direction == ControllerDirection.Up || direction == ControllerDirection.Down) {
                ControllerFocusEngine.scrollActivePage(down = direction == ControllerDirection.Down)
            }
            true
        }
        java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager()
            .addKeyEventDispatcher(dispatcher)
        onDispose {
            java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager()
                .removeKeyEventDispatcher(dispatcher)
        }
    }
}
