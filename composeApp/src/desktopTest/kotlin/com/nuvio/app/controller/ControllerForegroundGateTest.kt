package com.nuvio.app.controller

import com.nuvio.app.controller.DesktopControllerInput.AnalogScrollState
import com.nuvio.app.controller.DesktopControllerInput.ForegroundGate
import com.nuvio.app.controller.DesktopControllerInput.PadState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ControllerForegroundGateTest {
    @Test
    fun triggerHysteresisDoesNotChatterNearThreshold() {
        // Press needs >= 0.55; once held, release only at <= 0.40.
        assertFalse(DesktopControllerInput.triggerPressed(0.54f, wasHeld = false))
        assertTrue(DesktopControllerInput.triggerPressed(0.55f, wasHeld = false))
        assertTrue(DesktopControllerInput.triggerPressed(0.45f, wasHeld = true))
        assertFalse(DesktopControllerInput.triggerPressed(0.40f, wasHeld = true))
        assertFalse(DesktopControllerInput.triggerPressed(0.45f, wasHeld = false))
    }

    private val events = mutableListOf<ControllerEvent>()
    private val pad = PadState(dispatch = events::add)
    private val analog = AnalogScrollState(dispatch = events::add)
    private val gate = ForegroundGate()

    private fun poll(
        foreground: Boolean,
        directions: Set<ControllerDirection> = emptySet(),
        buttons: Set<XboxButton> = emptySet(),
        stickY: Float = 0f,
        // A wall-clock time, as the poller passes; right after 0 the stick reports a stop.
        now: Long = 1_000_000L,
    ) {
        if (gate.allow(foreground, pad, analog, directions, buttons)) {
            pad.update(directions, buttons, now)
            analog.update(0f, stickY, now)
        }
    }

    @Test
    fun disablingInputReleasesButtonsAndWaitsForNeutralOnResume() {
        val original = controllerInputEnabled
        val pads = listOf(pad)
        try {
            controllerInputEnabled = true
            poll(true, buttons = setOf(XboxButton.A), stickY = 0.9f)
            events.clear()
            ControllerManager.notifyControllerInput()
            controllerInputEnabled = false
            assertTrue(gate.pauseIfDisabled(pads, analog))
            assertFalse(ControllerManager.isControllerActive.value)
            assertTrue(ControllerEvent.ButtonReleased(XboxButton.A) in events)
            assertTrue(ControllerEvent.AnalogScroll(0f, 0f) in events)
            events.clear()
            assertTrue(gate.pauseIfDisabled(pads, analog))
            controllerInputEnabled = true
            assertFalse(gate.pauseIfDisabled(pads, analog))
            poll(true, buttons = setOf(XboxButton.A), stickY = 0.9f)
            assertTrue(events.isEmpty())
            poll(true)
            poll(true, buttons = setOf(XboxButton.A))
            assertEquals(listOf<ControllerEvent>(ControllerEvent.ButtonPressed(XboxButton.A)), events)
        } finally {
            controllerInputEnabled = original
            ControllerManager.forceDeactivateController()
        }
    }

    @Test
    fun inputReachesTheAppWhileItIsInFront() {
        poll(foreground = true, buttons = setOf(XboxButton.A))
        poll(foreground = true, directions = setOf(ControllerDirection.Up))

        assertEquals(
            listOf(
                ControllerEvent.ButtonPressed(XboxButton.A),
                ControllerEvent.Navigate(ControllerDirection.Up, isRepeat = false),
                ControllerEvent.ButtonReleased(XboxButton.A),
            ),
            events,
        )
    }

    @Test
    fun inputIsDroppedWhileAnotherAppIsInFront() {
        poll(foreground = false, buttons = setOf(XboxButton.A))
        poll(foreground = false, buttons = setOf(XboxButton.B), directions = setOf(ControllerDirection.Up))
        poll(foreground = false, stickY = 0.8f)

        assertTrue(events.isEmpty(), "unexpected events: $events")
    }

    @Test
    fun heldButtonsAreReleasedWhenTheAppLosesFocus() {
        poll(foreground = true, buttons = setOf(XboxButton.RT))
        events.clear()

        poll(foreground = false, buttons = setOf(XboxButton.RT))

        assertEquals(listOf<ControllerEvent>(ControllerEvent.ButtonReleased(XboxButton.RT)), events)
    }

    @Test
    fun aScrollInProgressStopsWhenTheAppLosesFocus() {
        poll(foreground = true, stickY = 0.8f, now = 1_000L)
        events.clear()

        poll(foreground = false, stickY = 0.8f, now = 1_010L)

        assertEquals(listOf<ControllerEvent>(ControllerEvent.AnalogScroll(0f, 0f)), events)
    }

    @Test
    fun inputHeldWhenComingBackIsIgnoredUntilReleased() {
        poll(foreground = false, buttons = setOf(XboxButton.A), directions = setOf(ControllerDirection.Down))

        poll(foreground = true, buttons = setOf(XboxButton.A), directions = setOf(ControllerDirection.Down), now = 0L)
        poll(foreground = true, buttons = setOf(XboxButton.A), directions = setOf(ControllerDirection.Down), now = 2_000L)
        assertTrue(events.isEmpty(), "held input fired after coming back: $events")

        // Letting go does not report a release for a press the app never saw.
        poll(foreground = true, now = 2_100L)
        assertTrue(events.isEmpty(), "release reported for an unseen press: $events")

        // A fresh press works normally.
        poll(foreground = true, buttons = setOf(XboxButton.A), directions = setOf(ControllerDirection.Down), now = 2_200L)
        assertEquals(
            listOf(
                ControllerEvent.Navigate(ControllerDirection.Down, isRepeat = false),
                ControllerEvent.ButtonPressed(XboxButton.A),
            ),
            events,
        )
    }

    @Test
    fun theStickIsIgnoredAfterComingBackUntilItReturnsToRest() {
        poll(foreground = false, stickY = 0.8f)

        poll(foreground = true, stickY = 0.8f, now = 0L)
        assertTrue(events.isEmpty(), "stick held from the other app scrolled: $events")

        poll(foreground = true, stickY = 0f, now = 10L)
        poll(foreground = true, stickY = 0.6f, now = 20L)
        assertEquals(listOf<ControllerEvent>(ControllerEvent.AnalogScroll(0f, 0.6f)), events)
    }

    @Test
    fun onlyTheFocusChangeIsHandledOnce() {
        poll(foreground = true, buttons = setOf(XboxButton.A))
        events.clear()

        repeat(3) { poll(foreground = false, buttons = setOf(XboxButton.A)) }

        assertEquals(listOf<ControllerEvent>(ControllerEvent.ButtonReleased(XboxButton.A)), events)
        assertFalse(gate.allow(false, pad, analog, emptySet(), emptySet()))
    }

    @Test
    fun multiPadBackgroundReleasesAllPadsAndStopsScrollOnce() {
        val pad1 = PadState(dispatch = events::add)
        val pad2 = PadState(dispatch = events::add)
        val sharedAnalog = AnalogScrollState(dispatch = events::add)
        val multiGate = ForegroundGate()

        assertFalse(multiGate.onForeground(sharedAnalog))
        pad1.update(emptySet(), setOf(XboxButton.A), 1_000L)
        pad2.update(emptySet(), setOf(XboxButton.B), 1_000L)
        sharedAnalog.update(0f, 0.8f, 1_000L)
        events.clear()

        multiGate.onBackground(listOf(pad1, pad2), sharedAnalog)
        multiGate.onBackground(listOf(pad1, pad2), sharedAnalog)

        assertEquals(
            listOf(
                ControllerEvent.ButtonReleased(XboxButton.A),
                ControllerEvent.ButtonReleased(XboxButton.B),
                ControllerEvent.AnalogScroll(0f, 0f),
            ),
            events,
        )
    }

    @Test
    fun multiPadReturnToForegroundSuppressesHeldInputsUntilReleased() {
        val pad1 = PadState(dispatch = events::add)
        val pad2 = PadState(dispatch = events::add)
        val sharedAnalog = AnalogScrollState(dispatch = events::add)
        val multiGate = ForegroundGate()

        multiGate.onBackground(listOf(pad1, pad2), sharedAnalog)

        // First foreground tick: returning == true, held inputs on both pads and stick are suppressed.
        assertTrue(multiGate.onForeground(sharedAnalog))
        pad1.suppressHeld(setOf(ControllerDirection.Down), setOf(XboxButton.A))
        pad1.update(setOf(ControllerDirection.Down), setOf(XboxButton.A), 100L)
        pad2.suppressHeld(emptySet(), setOf(XboxButton.X))
        pad2.update(emptySet(), setOf(XboxButton.X), 100L)
        sharedAnalog.update(0f, 0.7f, 100L)
        assertTrue(events.isEmpty(), "held inputs fired on return: $events")

        // Second foreground tick: returning == false, still-held inputs stay suppressed.
        assertFalse(multiGate.onForeground(sharedAnalog))
        pad1.update(setOf(ControllerDirection.Down), setOf(XboxButton.A), 2_000L)
        pad2.update(emptySet(), setOf(XboxButton.X), 2_000L)
        sharedAnalog.update(0f, 0.7f, 2_000L)
        assertTrue(events.isEmpty(), "held inputs fired while still held: $events")

        // Release and center, then fresh presses fire normally.
        pad1.update(emptySet(), emptySet(), 2_100L)
        pad2.update(emptySet(), emptySet(), 2_100L)
        sharedAnalog.update(0f, 0f, 2_100L)
        assertTrue(events.isEmpty(), "unseen release fired: $events")

        pad1.update(emptySet(), setOf(XboxButton.A), 2_200L)
        pad2.update(emptySet(), setOf(XboxButton.X), 2_200L)
        sharedAnalog.update(0f, 0.6f, 2_200L)
        assertEquals(
            listOf(
                ControllerEvent.ButtonPressed(XboxButton.A),
                ControllerEvent.ButtonPressed(XboxButton.X),
                ControllerEvent.AnalogScroll(0f, 0.6f),
            ),
            events,
        )
    }

    @Test
    fun linuxForegroundIsFalseWhenNoVisibleWindowExists() {
        assertFalse(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = false,
                awtActive = true,
                nuvioWindowXids = setOf(0x1234L),
                x11Available = true,
                inputFocusXid = 0x1234L,
                activeWindowXid = 0x1234L,
            ),
        )
    }

    @Test
    fun linuxForegroundIsFalseWhenInputFocusIsNone() {
        // Under XWayland, focusing a Wayland-native game can leave _NET_ACTIVE_WINDOW stale
        // while XGetInputFocus drops to None (0).
        assertFalse(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                awtActive = false,
                nuvioWindowXids = setOf(0x1234L),
                x11Available = true,
                inputFocusXid = 0L,
                activeWindowXid = 0x1234L,
            ),
        )
    }

    @Test
    fun linuxForegroundHandlesPointerRootForFocusFollowsMouseAndGamescope() {
        // Focus-follows-mouse WM or gamescope with Nuvio active: allowed.
        assertTrue(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                awtActive = true,
                nuvioWindowXids = setOf(0x1234L),
                x11Available = true,
                inputFocusXid = 1L,
                activeWindowXid = 0x1234L,
            ),
        )
        // Focus-follows-mouse WM without _NET_ACTIVE_WINDOW: allowed when AWT reports active.
        assertTrue(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                awtActive = true,
                nuvioWindowXids = setOf(0x1234L),
                x11Available = true,
                inputFocusXid = 1L,
                activeWindowXid = null,
            ),
        )
        // PointerRoot with AWT inactive (e.g. stale _NET_ACTIVE_WINDOW under another app): blocked.
        assertFalse(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                awtActive = false,
                nuvioWindowXids = setOf(0x1234L),
                x11Available = true,
                inputFocusXid = 1L,
                activeWindowXid = 0x1234L,
            ),
        )
        // PointerRoot with another X11 window active: blocked.
        assertFalse(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                awtActive = true,
                nuvioWindowXids = setOf(0x1234L),
                x11Available = true,
                inputFocusXid = 1L,
                activeWindowXid = 0x5678L,
            ),
        )
    }

    @Test
    fun linuxForegroundIsTrueWhenActiveWindowMatchesNuvioEvenWithEmbeddedOverlayFocus() {
        // During Linux video playback, WebKitGTK overlay holds X input focus (0x9999),
        // while _NET_ACTIVE_WINDOW still points to Nuvio's top-level AWT window (0x1234).
        assertTrue(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                awtActive = false,
                nuvioWindowXids = setOf(0x1234L),
                x11Available = true,
                inputFocusXid = 0x9999L,
                activeWindowXid = 0x1234L,
            ),
        )
    }

    @Test
    fun linuxForegroundIsFalseWhenAnotherX11WindowIsActive() {
        assertFalse(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                awtActive = false,
                nuvioWindowXids = setOf(0x1234L),
                x11Available = true,
                inputFocusXid = 0x5678L,
                activeWindowXid = 0x5678L,
            ),
        )
        assertFalse(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                awtActive = true,
                nuvioWindowXids = setOf(0x1234L),
                x11Available = true,
                inputFocusXid = 0x5678L,
                activeWindowXid = 0L,
            ),
        )
    }

    @Test
    fun linuxForegroundFallsBackWhenActiveWindowPropertyOrX11IsUnavailable() {
        // WM without _NET_ACTIVE_WINDOW: direct input focus match succeeds.
        assertTrue(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                awtActive = false,
                nuvioWindowXids = setOf(0x1234L),
                x11Available = true,
                inputFocusXid = 0x1234L,
                activeWindowXid = null,
            ),
        )
        // WM without _NET_ACTIVE_WINDOW and foreign focus: falls back to AWT active state.
        assertFalse(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                awtActive = false,
                nuvioWindowXids = setOf(0x1234L),
                x11Available = true,
                inputFocusXid = 0x5678L,
                activeWindowXid = null,
            ),
        )
        // X11 unavailable: falls back to AWT active state.
        assertTrue(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                awtActive = true,
                nuvioWindowXids = emptySet(),
                x11Available = false,
                inputFocusXid = null,
                activeWindowXid = null,
            ),
        )
        assertFalse(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                awtActive = false,
                nuvioWindowXids = emptySet(),
                x11Available = false,
                inputFocusXid = null,
                activeWindowXid = null,
            ),
        )
    }

    @Test
    fun heldDirectionRepeatsAfterFirstDelayThenAtRepeatInterval() {
        pad.update(setOf(ControllerDirection.Left), emptySet(), 1_000L)
        pad.update(setOf(ControllerDirection.Left), emptySet(), 1_319L)
        assertEquals(
            listOf<ControllerEvent>(ControllerEvent.Navigate(ControllerDirection.Left, isRepeat = false)),
            events,
        )
        pad.update(setOf(ControllerDirection.Left), emptySet(), 1_320L)
        pad.update(setOf(ControllerDirection.Left), emptySet(), 1_424L)
        pad.update(setOf(ControllerDirection.Left), emptySet(), 1_425L)
        assertEquals(
            listOf<ControllerEvent>(
                ControllerEvent.Navigate(ControllerDirection.Left, isRepeat = false),
                ControllerEvent.Navigate(ControllerDirection.Left, isRepeat = true),
                ControllerEvent.Navigate(ControllerDirection.Left, isRepeat = true),
            ),
            events,
        )
        // Release and re-press is a fresh press, not a repeat.
        pad.update(emptySet(), emptySet(), 1_500L)
        pad.update(setOf(ControllerDirection.Left), emptySet(), 1_510L)
        assertEquals(
            ControllerEvent.Navigate(ControllerDirection.Left, isRepeat = false),
            events.last(),
        )
    }

    @Test
    fun analogScrollSendsOnChangeRefreshesAndCentersOnce() {
        analog.update(0f, 0.8f, 1_000L)
        // Unchanged deflection inside the refresh window is not re-sent.
        analog.update(0f, 0.8f, 1_010L)
        analog.update(0f, 0.81f, 1_020L)
        // Refresh after 50 ms, meaningful change immediately, zero once.
        analog.update(0f, 0.81f, 1_050L)
        analog.update(0f, 0.5f, 1_060L)
        analog.update(0f, 0f, 1_070L)
        analog.update(0f, 0f, 1_080L)
        assertEquals(
            listOf<ControllerEvent>(
                ControllerEvent.AnalogScroll(0f, 0.8f),
                ControllerEvent.AnalogScroll(0f, 0.81f),
                ControllerEvent.AnalogScroll(0f, 0.5f),
                ControllerEvent.AnalogScroll(0f, 0f),
            ),
            events,
        )
    }

    @Test
    fun pollIntervalTiersBackOffWhileIdleAndBackgrounded() {
        assertEquals(8L, DesktopControllerInput.pollIntervalMs(now = 1_999L, lastActiveAt = 1_000L, appInForeground = true))
        assertEquals(33L, DesktopControllerInput.pollIntervalMs(now = 2_000L, lastActiveAt = 1_000L, appInForeground = true))
        assertEquals(33L, DesktopControllerInput.pollIntervalMs(now = 5_999L, lastActiveAt = 1_000L, appInForeground = true))
        assertEquals(66L, DesktopControllerInput.pollIntervalMs(now = 6_000L, lastActiveAt = 1_000L, appInForeground = true))
        assertEquals(100L, DesktopControllerInput.pollIntervalMs(now = 1_000L, lastActiveAt = 1_000L, appInForeground = false))
    }

    @Test
    fun stickDirectionUsesEnterAndExitDeadzoneHysteresis() {
        // Below the 0.50 enter threshold nothing fires from rest...
        assertTrue(DesktopControllerInput.directionsFromAxes(0.49f, 0f).isEmpty())
        assertEquals(
            setOf(ControllerDirection.Right),
            DesktopControllerInput.directionsFromAxes(0.50f, 0f),
        )
        // ...but once held, the direction survives down to the 0.32 exit.
        assertEquals(
            setOf(ControllerDirection.Right),
            DesktopControllerInput.directionsFromAxes(0.40f, 0f, active = setOf(ControllerDirection.Right)),
        )
        assertTrue(
            DesktopControllerInput.directionsFromAxes(0.31f, 0f, active = setOf(ControllerDirection.Right)).isEmpty(),
        )
        assertEquals(
            setOf(ControllerDirection.Up),
            DesktopControllerInput.directionsFromAxes(0f, -0.9f),
        )
    }
}
