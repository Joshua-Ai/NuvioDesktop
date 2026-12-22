package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SubtitleRtlFixTest {

    private fun srt(lines: List<String>): String = lines.mapIndexed { index, line ->
        "${index + 1}\n00:00:0$index,000 --> 00:00:0$index,900\n$line"
    }.joinToString("\n\n")

    @Test
    fun legacyHebrewFileIsRewrittenToLogicalOrder() {
        val legacy = srt(
            listOf(
                ".זה היה מאוד מריר",
                "!אני לא מאמין לך",
                "?מה אתה עושה כאן",
                ".הוא הלך הביתה מוקדם",
                ",אמרתי לך כבר אתמול",
                ".הסרט נגמר מזמן",
                "!עצור את המכונית עכשיו",
                ".מחר יהיה יום חדש",
            ),
        )
        val fixed = SubtitleRtlFix.fix(legacy)
        assertTrue(fixed != null && fixed.changedLines == 8)
        assertTrue(fixed.text.contains("זה היה מאוד מריר."))
        assertTrue(fixed.text.contains("אני לא מאמין לך!"))
        assertTrue(fixed.text.contains("מה אתה עושה כאן?"))
    }

    @Test
    fun correctlyOrderedHebrewFileIsUntouched() {
        val correct = srt(
            listOf(
                "זה היה מאוד מריר.",
                "אני לא מאמין לך!",
                "מה אתה עושה כאן?",
                "הוא הלך הביתה מוקדם.",
                "אמרתי לך כבר אתמול,",
                "הסרט נגמר מזמן.",
                "עצור את המכונית עכשיו!",
                "מחר יהיה יום חדש.",
            ),
        )
        assertNull(SubtitleRtlFix.fix(correct))
    }

    @Test
    fun shortOrNonHebrewFilesAreUntouched() {
        assertNull(SubtitleRtlFix.fix(srt(listOf(".שלום עולם", ".מה שלומך"))))
        val english = srt(List(10) { ".Hello world this is a line" })
        assertNull(SubtitleRtlFix.fix(english))
        assertNull(SubtitleRtlFix.fix("[Script Info]\nTitle: x\n[Events]\nDialogue: .שלום"))
        assertNull(SubtitleRtlFix.fix(""))
    }

    @Test
    fun swapKeepsTagsAndMirrorsBrackets() {
        assertEquals(
            "<i>שלום עולם.</i>",
            SubtitleRtlFix.swapPunctuationRuns("<i>.שלום עולם</i>"),
        )
        // Balanced brackets swap + mirror back to themselves.
        assertEquals(
            "(שלום עולם)",
            SubtitleRtlFix.swapPunctuationRuns("(שלום עולם)"),
        )
        assertEquals(
            "שלום עולם...",
            SubtitleRtlFix.swapPunctuationRuns("...שלום עולם"),
        )
        assertEquals("שלום עולם", SubtitleRtlFix.swapPunctuationRuns("שלום עולם"))
    }

    @Test
    fun bomVttAndMixedNewlinesStillDetect() {
        val legacy = "\uFEFFWEBVTT\r\n\r\n" + (0 until 8).joinToString("\n\n") { index ->
            "00:00:0$index.000 --> 00:00:0$index.900\n.זה היה מאוד מריר"
        }
        val fixed = SubtitleRtlFix.fix(legacy)
        assertTrue(fixed != null && fixed.changedLines == 8)
        assertTrue(fixed.text.contains("זה היה מאוד מריר."))
    }

    @Test
    fun dialogueDashAndVttNoteBlockDoNotFalseTrigger() {
        val modern = srt(List(10) { "- שלום עולם, מה שלומך" })
        assertNull(SubtitleRtlFix.fix(modern))
        val vtt = "WEBVTT\n\nNOTE\n.זה היה מאוד מריר\n.אני לא מאמין לך\n" +
            ".מה אתה עושה כאן\n.הוא הלך הביתה מוקדם\n.אמרתי לך כבר אתמול\n" +
            ".הסרט נגמר מזמן\n.עצור את המכונית עכשיו\n.מחר יהיה יום חדש\n\n" +
            "00:00:01.000 --> 00:00:02.000\nשלום עולם."
        assertNull(SubtitleRtlFix.fix(vtt))
    }

    @Test
    fun detectionThresholds() {
        assertTrue(SubtitleRtlFix.isLegacyOrdered(leading = 3, trailing = 1, hebrewLines = 8))
        assertTrue(!SubtitleRtlFix.isLegacyOrdered(leading = 2, trailing = 0, hebrewLines = 8))
        assertTrue(!SubtitleRtlFix.isLegacyOrdered(leading = 8, trailing = 3, hebrewLines = 20))
        assertTrue(!SubtitleRtlFix.isLegacyOrdered(leading = 8, trailing = 0, hebrewLines = 7))
    }
}
