package com.nuvio.app.features.player

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SubtitleAppearanceTest {
    @Test
    fun oldAndInvalidSettingsKeepExistingAppearance() {
        listOf(null, "", "{", "null").forEach { assertEquals(SubtitleAppearance(), decodeSubtitleAppearance(it)) }
        assertFalse(SubtitleStyleState.DEFAULT.usesStyledOverlay)
        assertEquals(SubtitleAppearance(shadowEnabled = true), decodeSubtitleAppearance("""{"shadowEnabled":true,"future":1}"""))
    }

    @Test
    fun customOutlineWidthUsesStyledOverlay() {
        assertTrue(SubtitleStyleState(outlineWidth = 4).usesStyledOverlay)
        assertFalse(SubtitleStyleState(outlineWidth = 4, outlineEnabled = false).usesStyledOverlay)
        assertFalse(SubtitleStyleState(outlineWidth = SUBTITLE_OUTLINE_WIDTH_DEFAULT).usesStyledOverlay)
    }

    @Test
    fun syncedValuesAreBoundedAndCannotReferenceFiles() {
        val style = decodeSubtitleAppearance("""{"fontId":"../../font.ttf","backgroundRadius":999,"shadowOpacity":-1,"shadowSize":999}""")
        assertEquals("default", style.fontId)
        assertEquals(24, style.backgroundRadius)
        assertEquals(0, style.shadowOpacity)
        assertEquals(8, style.shadowSize)
    }

    @Test
    fun resetKeepsSubtitleSelectionPreferences() {
        val reset = SubtitleStyleState(
            stripSdh = true, useForcedSubtitles = true, showOnlyPreferredLanguages = true,
            backgroundColor = Color.Red, appearance = SubtitleAppearance(fontId = "serif", shadowEnabled = true),
        ).resetAppearance()
        assertTrue(reset.stripSdh && reset.useForcedSubtitles && reset.showOnlyPreferredLanguages)
        assertEquals(SubtitleStyleState.DEFAULT.backgroundColor, reset.backgroundColor)
        assertEquals(SubtitleAppearance(), reset.appearance)
    }

    @Test
    fun styledAndImageTracksStayWithTheirNativeRenderer() {
        listOf("ass", "ssa", "hdmv_pgs_subtitle", "dvd_subtitle", "dvb_subtitle", "", "unknown").forEach {
            assertFalse(SubtitleRendering.supportsTextOverlay(it), it)
        }
        listOf("subrip", "webvtt", "mov_text", "SRT").forEach {
            assertTrue(SubtitleRendering.supportsTextOverlay(it), it)
        }
    }

    @Test
    fun perLineBackgroundMapsToOpaqueBoxBorderStyle() {
        val bg = Color(0xCC000000)
        assertEquals(
            "opaque-box",
            SubtitleStyleState(backgroundColor = bg).mpvSubtitleBorderStyle,
        )
        assertEquals(
            "background-box",
            SubtitleStyleState(
                backgroundColor = bg,
                appearance = SubtitleAppearance(backgroundPerLine = false),
            ).mpvSubtitleBorderStyle,
        )
        // No background: per-line is irrelevant, outline/shadow geometry applies.
        assertEquals(
            "outline-and-shadow",
            SubtitleStyleState(backgroundColor = Color.Transparent).mpvSubtitleBorderStyle,
        )
        assertEquals(
            "outline-and-shadow",
            SubtitleStyleState(
                backgroundColor = Color.Transparent,
                appearance = SubtitleAppearance(backgroundPerLine = false),
            ).mpvSubtitleBorderStyle,
        )
    }

    @Test
    fun effectiveBlurExcludesOutlineForPerLineBox() {
        val bg = Color(0xCC000000)
        val perLine = SubtitleStyleState(
            backgroundColor = bg,
            appearance = SubtitleAppearance(outlineBlur = 10, backgroundPerLine = true),
        )
        // Opaque box consumes the outline slot: only shadow blur applies,
        // so toggling per-line changes the single value bridges cache.
        assertEquals(4f, perLine.mpvEffectiveSubtitleBlur(shadowBlur = 4f, performanceMode = false))
        // Performance mode caps even the shadow-only effective value.
        assertEquals(3f, perLine.mpvEffectiveSubtitleBlur(shadowBlur = 4f, performanceMode = true))
        val wholeBlock = perLine.copy(
            appearance = perLine.appearance.copy(backgroundPerLine = false),
        )
        // Whole-block includes the outline: level 10 * 1.5 softness = 15,
        // regardless of the host's global performance mode (Auto low-end
        // detection must not leak in past the injected performanceMode).
        assertEquals(15f, wholeBlock.mpvEffectiveSubtitleBlur(shadowBlur = 4f, performanceMode = false))
        // ...and the injected cap applies to the outline too, not just shadow.
        assertEquals(3f, wholeBlock.mpvEffectiveSubtitleBlur(shadowBlur = 4f, performanceMode = true))
        assertEquals(3f, cappedMpvSubtitleBlur(4f, performanceMode = true))
    }

    @Test
    fun fontImportRejectsTruncatedTablesAndUnsupportedContainers() {
        val truncated = byteArrayOf(0, 1, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0)
        assertFalse(isSupportedSubtitleFont("font.ttf", truncated))
        assertFalse(isSupportedSubtitleFont("font.otf", "this is not a font".encodeToByteArray()))
        assertFalse(isSupportedSubtitleFont("font.woff", truncated))
        val overflowing = truncated + ByteArray(16) { -1 }
        assertFalse(isSupportedSubtitleFont("font.ttf", overflowing))
    }
}
