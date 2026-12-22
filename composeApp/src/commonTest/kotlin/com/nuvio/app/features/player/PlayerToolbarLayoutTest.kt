package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Adapted from NuvioMobile-Enhanced's PlayerToolbarLayoutTest (the encoded
 * format is shared via profile sync), plus Desktop-default and
 * unknown-button cases.
 */
class PlayerToolbarLayoutTest {
    @Test
    fun toolbarLayoutRoundTripsThreeStatePlacementAlignmentAndOrder() {
        assertTrue(PlayerToolbarLayout.Default.showOverflowArrow)
        assertTrue(PlayerToolbarButton.EPISODES in PlayerToolbarLayout.Default.overflowButtons)

        val custom = PlayerToolbarLayout.Default
            .withPlacement(PlayerToolbarButton.EPISODES, PlayerToolbarPlacement.BAR)
            .withPlacement(PlayerToolbarButton.CHAPTERS, PlayerToolbarPlacement.HIDDEN)
            .withAlignment(PlayerControlBarAlignment.CENTER)
            .moved(0, 2)

        val encoded = custom.encode()
        val decoded = PlayerToolbarLayout.decode(encoded)

        assertEquals(PlayerControlBarAlignment.CENTER, decoded.alignment)
        assertTrue(decoded.showOverflowArrow)
        assertTrue(PlayerToolbarButton.EPISODES in decoded.visibleButtons)
        assertTrue(PlayerToolbarButton.CHAPTERS in decoded.hiddenButtons)
        assertFalse(PlayerToolbarButton.CHAPTERS in decoded.visibleButtons)
        assertFalse(PlayerToolbarButton.CHAPTERS in decoded.overflowButtons)
        assertEquals(custom.entries, decoded.entries)

        val allOff = decoded.entries.fold(decoded) { acc, entry ->
            if (entry.placement == PlayerToolbarPlacement.OVERFLOW) {
                acc.withPlacement(entry.button, PlayerToolbarPlacement.HIDDEN)
            } else {
                acc
            }
        }
        val decodedAllOff = PlayerToolbarLayout.decode(allOff.encode())
        assertFalse(decodedAllOff.showOverflowArrow)

        val legacyOverflowDecoded = PlayerToolbarLayout.decode("speed:v,subtitles:v,resize:h")
        assertEquals(PlayerControlBarAlignment.LEFT, legacyOverflowDecoded.alignment)
        assertTrue(legacyOverflowDecoded.showOverflowArrow)
        assertTrue(PlayerToolbarButton.RESIZE in legacyOverflowDecoded.overflowButtons)
        assertEquals(PlayerToolbarButton.SPEED, legacyOverflowDecoded.visibleButtons.first())

        val legacyHiddenDecoded = PlayerToolbarLayout.decode("speed:v,subtitles:v,resize:h;align=right;overflow=0")
        assertEquals(PlayerControlBarAlignment.RIGHT, legacyHiddenDecoded.alignment)
        assertTrue(PlayerToolbarButton.RESIZE in legacyHiddenDecoded.hiddenButtons)
    }

    @Test
    fun desktopDefaultMatchesPreExistingBottomBar() {
        val default = PlayerToolbarLayout.Default
        assertEquals(
            listOf(
                PlayerToolbarButton.NEXT_EPISODE,
                PlayerToolbarButton.SUBTITLES,
                PlayerToolbarButton.AUDIO,
                PlayerToolbarButton.CHAPTERS,
                PlayerToolbarButton.SOURCES,
            ),
            default.visibleButtons,
        )
        // Switch-engine lives in the top toolbar on Desktop: opt-in only.
        assertEquals(listOf(PlayerToolbarButton.SWITCH_ENGINE), default.hiddenButtons)
        assertTrue(PlayerToolbarButton.LIVE_CHANNELS in default.overflowButtons)
        // Every button appears exactly once.
        assertEquals(
            PlayerToolbarButton.entries.size,
            default.entries.map { it.button }.toSet().size,
        )
        assertEquals(PlayerControlBarAlignment.LEFT, default.alignment)
    }

    @Test
    fun decodeDropsUnknownAndDuplicateButtonsAndBackfillsMissing() {
        // Unknown/mobile-only ids (rate/pip) synced from Enhanced are dropped
        // (cast is a real button now: Android-only rendering, kept for sync),
        // duplicates collapse to the first occurrence, and buttons absent
        // from the stored value are backfilled from the Desktop default.
        val decoded = PlayerToolbarLayout.decode(
            "rate:v,speed:o,speed:v,pip:h,subtitles:h;v2;align=center",
        )
        assertEquals(PlayerControlBarAlignment.CENTER, decoded.alignment)
        assertTrue(PlayerToolbarButton.SPEED in decoded.overflowButtons)
        assertTrue(PlayerToolbarButton.SUBTITLES in decoded.hiddenButtons)
        assertEquals(
            PlayerToolbarButton.entries.size,
            decoded.entries.map { it.button }.toSet().size,
        )
        assertEquals(PlayerToolbarButton.SPEED, decoded.entries.first().button)
    }

    @Test
    fun decodeBlankAndGarbageFallBackSafely() {
        assertEquals(PlayerToolbarLayout.Default, PlayerToolbarLayout.decode(null))
        assertEquals(PlayerToolbarLayout.Default, PlayerToolbarLayout.decode(""))
        assertEquals(PlayerToolbarLayout.Default, PlayerToolbarLayout.decode("   "))
        // Garbage tokens decode to the full default button set, never empty.
        val garbage = PlayerToolbarLayout.decode("nonsense,also:nonsense;align=sideways")
        assertEquals(PlayerToolbarButton.entries.size, garbage.entries.size)
        assertEquals(PlayerControlBarAlignment.LEFT, garbage.alignment)
    }

    @Test
    fun movedOutOfRangeIsANoOp() {
        val default = PlayerToolbarLayout.Default
        assertEquals(default, default.moved(-1, 0))
        assertEquals(default, default.moved(0, default.entries.size))
        assertEquals(default, default.moved(1, 1))
        val moved = default.moved(0, 1)
        assertEquals(PlayerToolbarButton.SUBTITLES, moved.entries[0].button)
        assertEquals(PlayerToolbarButton.NEXT_EPISODE, moved.entries[1].button)
    }
}
