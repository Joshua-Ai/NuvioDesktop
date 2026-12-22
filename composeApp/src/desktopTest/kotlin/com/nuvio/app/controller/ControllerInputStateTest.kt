package com.nuvio.app.controller

import com.nuvio.app.controller.DesktopControllerInput.AnalogScrollState
import com.nuvio.app.controller.DesktopControllerInput.PadState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ControllerInputStateTest {
    @Test
    fun directionRepeatsAfterFirstDelayThenAtRepeatInterval() {
        val events = mutableListOf<ControllerEvent>()
        val pad = PadState(dispatch = events::add)
        pad.update(setOf(ControllerDirection.Right), emptySet(), now = 1_000L)
        pad.update(setOf(ControllerDirection.Right), emptySet(), now = 1_319L)
        assertEquals(1, events.size)
        pad.update(setOf(ControllerDirection.Right), emptySet(), now = 1_320L)
        pad.update(setOf(ControllerDirection.Right), emptySet(), now = 1_424L)
        assertEquals(2, events.size)
        pad.update(setOf(ControllerDirection.Right), emptySet(), now = 1_425L)
        assertEquals<List<ControllerEvent>>(
            listOf(
                ControllerEvent.Navigate(ControllerDirection.Right, isRepeat = false),
                ControllerEvent.Navigate(ControllerDirection.Right, isRepeat = true),
                ControllerEvent.Navigate(ControllerDirection.Right, isRepeat = true),
            ),
            events,
        )
        // Release and re-press is a fresh non-repeat.
        pad.update(emptySet(), emptySet(), now = 1_500L)
        pad.update(setOf(ControllerDirection.Right), emptySet(), now = 1_510L)
        assertEquals(
            ControllerEvent.Navigate(ControllerDirection.Right, isRepeat = false),
            events.last(),
        )
    }

    @Test
    fun suppressedHeldInputStaysSilentUntilReleased() {
        val events = mutableListOf<ControllerEvent>()
        val pad = PadState(dispatch = events::add)
        pad.suppressHeld(setOf(ControllerDirection.Down), setOf(XboxButton.A))
        pad.update(setOf(ControllerDirection.Down), setOf(XboxButton.A), now = 5_000L)
        assertTrue(events.isEmpty())
        pad.update(emptySet(), emptySet(), now = 5_100L)
        pad.update(setOf(ControllerDirection.Down), setOf(XboxButton.A), now = 5_200L)
        assertEquals(
            listOf(
                ControllerEvent.Navigate(ControllerDirection.Down, isRepeat = false),
                ControllerEvent.ButtonPressed(XboxButton.A),
            ),
            events,
        )
    }

    @Test
    fun secondPadIsNotMaskedByFirstPadHoldingSameInput() {
        val events = mutableListOf<ControllerEvent>()
        val first = PadState(dispatch = events::add)
        val second = PadState(dispatch = events::add)
        first.update(setOf(ControllerDirection.Left), setOf(XboxButton.A), now = 1_000L)
        second.update(setOf(ControllerDirection.Left), setOf(XboxButton.A), now = 1_010L)
        assertEquals(4, events.size)
        first.releaseAll()
        // Releasing pad one must not release pad two's button.
        assertEquals(ControllerEvent.ButtonReleased(XboxButton.A), events.last())
        second.update(emptySet(), emptySet(), now = 1_100L)
        assertEquals(ControllerEvent.ButtonReleased(XboxButton.A), events.last())
        assertEquals(6, events.size)
    }

    @Test
    fun analogScrollCoalescesAndCentersOnce() {
        val events = mutableListOf<ControllerEvent>()
        val analog = AnalogScrollState(dispatch = events::add)
        analog.update(0.5f, 0f, now = 1_000L)
        analog.update(0.51f, 0f, now = 1_010L) // unchanged within refresh window
        assertEquals(1, events.size)
        analog.update(0.51f, 0f, now = 1_060L) // refresh while held
        assertEquals(2, events.size)
        analog.update(0.9f, 0f, now = 1_070L) // meaningful change sends immediately
        assertEquals(3, events.size)
        analog.update(0f, 0f, now = 1_080L)
        analog.update(0f, 0f, now = 1_200L) // centering zero sent exactly once
        assertEquals(4, events.size)
        assertEquals(ControllerEvent.AnalogScroll(0f, 0f), events.last())
    }

    @Test
    fun analogScrollSuppressUntilCentered() {
        val events = mutableListOf<ControllerEvent>()
        val analog = AnalogScrollState(dispatch = events::add)
        analog.suppressUntilCentered()
        analog.update(0.8f, 0f, now = 1_000L)
        assertTrue(events.isEmpty())
        analog.update(0f, 0f, now = 1_100L)
        analog.update(0.8f, 0f, now = 1_200L)
        assertEquals(listOf<ControllerEvent>(ControllerEvent.AnalogScroll(0.8f, 0f)), events)
    }

    @Test
    fun pollIntervalTiers() {
        val now = 100_000L
        assertEquals(8L, DesktopControllerInput.pollIntervalMs(now, now - 999L, appInForeground = true))
        assertEquals(33L, DesktopControllerInput.pollIntervalMs(now, now - 1_000L, appInForeground = true))
        assertEquals(33L, DesktopControllerInput.pollIntervalMs(now, now - 4_999L, appInForeground = true))
        assertEquals(66L, DesktopControllerInput.pollIntervalMs(now, now - 5_000L, appInForeground = true))
        assertEquals(100L, DesktopControllerInput.pollIntervalMs(now, now, appInForeground = false))
    }
}
