package com.nuvio.app.core.ui

import coil3.asImage
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo

class BackdropFocusDesktopTest {

    /** Builds a Coil image from an ARGB pixel function, like a decoded backdrop. */
    private fun image(width: Int, height: Int, argb: (x: Int, y: Int) -> Int): Bitmap {
        val bytes = ByteArray(width * height * 4)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val pixel = argb(x, y)
                val offset = (y * width + x) * 4
                bytes[offset] = (pixel shr 16).toByte()
                bytes[offset + 1] = (pixel shr 8).toByte()
                bytes[offset + 2] = pixel.toByte()
                bytes[offset + 3] = (pixel shr 24).toByte()
            }
        }
        return Bitmap().apply {
            check(
                installPixels(
                    ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL),
                    bytes,
                    width * 4,
                ),
            )
        }
    }

    @Test
    fun largeBackdropSamplesDownAndFramesSubjectOnRight() {
        // Same proportions as the common BackdropFocusTest subject, at
        // decoded-backdrop size: sampling must shrink it to 96x54 and
        // the analysis must still pull the framing right.
        val bitmap = image(1280, 720) { x, y ->
            if (x in 933 until 1200 && y in 133 until 533) {
                if ((x / 13 + y / 13) % 2 == 0) 0xFFE0A080.toInt() else 0xFF802010.toInt()
            } else {
                0xFF202830.toInt()
            }
        }
        bitmap.use {
            val sample = assertNotNull(sampleBackdropPixels(bitmap.asImage(), BackdropFocusSampleWidth))
            assertEquals(96, sample.width)
            assertEquals(54, sample.height)
            assertEquals(96 * 54, sample.pixels.size)
            val profile = analyzeBackdropFocus(sample)
            assertTrue(profile.horizontalBias(visibleFraction = 0.5f) > 0.5f)
        }
    }

    @Test
    fun smallImageIsNotUpscaledAndKeepsChannelOrder() {
        val bitmap = image(64, 36) { _, _ -> 0xFF3A8A80.toInt() }
        bitmap.use {
            val sample = assertNotNull(sampleBackdropPixels(bitmap.asImage(), BackdropFocusSampleWidth))
            assertEquals(64, sample.width)
            assertEquals(36, sample.height)
            val pixel = sample.pixels[sample.pixels.size / 2]
            assertTrue(abs(((pixel shr 16) and 0xFF) - 0x3A) <= 2, "red channel")
            assertTrue(abs(((pixel shr 8) and 0xFF) - 0x8A) <= 2, "green channel")
            assertTrue(abs((pixel and 0xFF) - 0x80) <= 2, "blue channel")
        }
    }

    @Test
    fun portraitPosterKeepsAspectRatio() {
        // Poster-as-banner: staged halving must not squash vertically
        // (500x750 previously sampled to ~90x94 instead of ~90x135).
        val bitmap = image(500, 750) { _, _ -> 0xFF202830.toInt() }
        bitmap.use {
            val sample = assertNotNull(sampleBackdropPixels(bitmap.asImage(), BackdropFocusSampleWidth))
            assertTrue(sample.width in 85..96, "width ${sample.width}")
            assertTrue(sample.height in 128..142, "height ${sample.height}")
        }
    }

    @Test
    fun extremeAspectRatioIsPixelCapped() {
        val bitmap = image(400, 4000) { _, _ -> 0xFF202830.toInt() }
        bitmap.use {
            val sample = assertNotNull(sampleBackdropPixels(bitmap.asImage(), BackdropFocusSampleWidth))
            assertTrue(sample.width in 1..BackdropFocusSampleWidth)
            assertTrue(
                sample.width * sample.height <= 12_288,
                "sampled ${sample.width}x${sample.height} exceeds the pixel cap",
            )
        }
    }
}
