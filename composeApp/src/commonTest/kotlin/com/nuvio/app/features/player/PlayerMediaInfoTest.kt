package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerMediaInfoTest {
    private fun info(properties: Map<String, String>) = mpvMediaInfo { properties[it] }

    @Test
    fun softwareDecodeIsBadgedLoudly() {
        val info = info(
            mapOf(
                "current-tracks/video/codec" to "av1",
                "hwdec-current" to "no",
            ),
        )
        assertTrue(info.softwareDecoding)
        assertNull(info.hardwareDecoder)
        assertEquals("Software (CPU) — try an H.264/HEVC stream", info.decoderBadge)
    }

    @Test
    fun hardwareDecodeBadgeFlagsCopyBack() {
        val zeroCopy = info(
            mapOf(
                "current-tracks/video/codec" to "hevc",
                "hwdec-current" to "d3d11va",
            ),
        )
        assertFalse(zeroCopy.softwareDecoding)
        assertEquals("d3d11va", zeroCopy.decoderBadge)

        val copyBack = info(
            mapOf(
                "current-tracks/video/codec" to "hevc",
                "hwdec-current" to "d3d11va-copy",
            ),
        )
        assertEquals("d3d11va-copy (copy-back)", copyBack.decoderBadge)
    }

    @Test
    fun noBadgeBeforeVideoTrackIsKnown() {
        val info = info(emptyMap())
        assertFalse(info.softwareDecoding)
        assertNull(info.decoderBadge)
    }
}
