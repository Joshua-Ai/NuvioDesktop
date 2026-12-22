package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * HLS quality variant/selection logic (previously zero tests). The
 * recommended-variant picker itself is private to PlayerQualityResolver
 * (network-bound); this covers the variant model and the selection state
 * the UI and playback URL resolution are built from, including the
 * performance-mode cap surface (recommended id) it produces.
 */
class PlayerQualitySelectorTest {

    private fun variant(
        id: String = "q0",
        name: String = "",
        width: Int? = null,
        height: Int? = null,
        bandwidth: Long? = null,
        codecs: String = "avc1.640028,mp4a.40.2",
    ) = PlayerQualityVariant(
        id = id,
        name = name,
        width = width,
        height = height,
        bandwidth = bandwidth,
        codecs = codecs,
        audioGroupId = null,
        absoluteUri = "https://example.test/$id.m3u8",
        playbackUrl = "file:///tmp/$id.m3u8",
    )

    @Test
    fun qualityNameDerivation() {
        assertEquals("720p", variant(name = "720").qualityName)
        assertEquals("720p", variant(name = "720p").qualityName)
        assertEquals("1080p", variant(height = 1080).qualityName)
        assertEquals("1280w", variant(width = 1280).qualityName)
        assertEquals("Unknown", variant().qualityName)
        // Button label renames only 2160p.
        assertEquals("4K UHD", variant(height = 2160).buttonQualityName)
        assertEquals("1080p", variant(height = 1080).buttonQualityName)
    }

    @Test
    fun sortHeightFallsBackToNameDigits() {
        assertEquals(1080, variant(height = 1080, name = "720").sortHeight)
        assertEquals(720, variant(name = "720p").sortHeight)
        assertEquals(0, variant(name = "HD").sortHeight)
        assertEquals(0, variant().sortHeight)
    }

    @Test
    fun av1VariantsAreFlaggedAsSoftwareDecode() {
        val av1 = variant(height = 1080, codecs = "av01.0.08M.08,mp4a.40.2")
        assertTrue(av1.isAv1)
        assertFalse(av1.isLikelyHardwareDecodable)
        assertTrue(av1.displayLabel.contains("AV1"))
        assertTrue(av1.displayLabel.contains("Software decode"))

        val hevc = variant(height = 1080, codecs = "hvc1.1.6.L120,mp4a.40.2")
        assertFalse(hevc.isAv1)
        assertTrue(hevc.isLikelyHardwareDecodable)
        assertTrue(hevc.displayLabel.contains("HEVC"))
        assertFalse(hevc.displayLabel.contains("Software decode"))

        val h264 = variant(height = 720)
        assertTrue(h264.displayLabel.contains("H.264"))
    }

    @Test
    fun displayLabelIncludesBandwidthWhenKnown() {
        assertEquals(
            "1080p · H.264 · 5 Mbps",
            variant(height = 1080, bandwidth = 5_000_000L).displayLabel,
        )
        assertEquals(
            "480p · H.264 · 500 Kbps",
            variant(height = 480, bandwidth = 500_000L).displayLabel,
        )
        // Zero/unknown bandwidth adds no label segment.
        assertEquals("480p · H.264", variant(height = 480, bandwidth = 0L).displayLabel)
        assertEquals("480p · H.264", variant(height = 480).displayLabel)
    }

    @Test
    fun selectionStateResolvesAutoExplicitAndUnknown() {
        val low = variant(id = "q0", height = 480)
        val high = variant(id = "q1", height = 2160)
        val state = PlayerQualitySelectionState(
            sourceUrl = "https://example.test/master.m3u8",
            variants = listOf(low, high),
            recommendedVariantId = "q0", // e.g. performance-mode 1080p cap result
        )
        assertTrue(state.hasSelectableQualities)

        // Auto / unset / blank all resolve to the recommended variant.
        assertEquals(low, state.selectedVariantFor(PlayerQualityAutoId))
        assertEquals(low, state.selectedVariantFor(null))
        assertEquals(low, state.selectedVariantFor("  "))
        assertEquals(low.playbackUrl, state.playbackUrlFor(PlayerQualityAutoId))
        assertEquals("480p", state.labelFor(PlayerQualityAutoId))

        // An explicit pick wins over the recommendation.
        assertEquals(high, state.selectedVariantFor("q1"))
        assertEquals(high.playbackUrl, state.playbackUrlFor("q1"))
        assertEquals("4K UHD", state.labelFor("q1", forButton = true))
        assertEquals("2160p", state.labelFor("q1"))

        // An unknown id (stale persisted pick) falls back to the source URL
        // rather than failing playback.
        assertNull(state.selectedVariantFor("q-gone"))
        assertEquals(state.sourceUrl, state.playbackUrlFor("q-gone"))
        assertNull(state.labelFor("q-gone"))
    }

    @Test
    fun emptySelectionStateHasNoQualitiesOrPlaybackUrl() {
        val state = PlayerQualitySelectionState()
        assertFalse(state.hasSelectableQualities)
        assertNull(state.selectedVariantFor(PlayerQualityAutoId))
        assertNull(state.playbackUrlFor(PlayerQualityAutoId))
        assertNull(state.labelFor(null))

        val single = PlayerQualitySelectionState(
            sourceUrl = "https://example.test/only.m3u8",
            variants = listOf(variant(id = "q0", height = 720)),
            recommendedVariantId = "q0",
        )
        assertFalse(single.hasSelectableQualities)
    }

    @Test
    fun resolutionNameThresholds() {
        assertEquals("2160p", playerQualityNameForResolution(3840, 2160))
        assertEquals("4K UHD", playerQualityNameForResolution(3840, 2160, forButton = true))
        assertEquals("1440p", playerQualityNameForResolution(2560, 1440))
        assertEquals("1080p", playerQualityNameForResolution(1920, 1080))
        // Just under a threshold drops to the next bucket by height...
        assertEquals("720p", playerQualityNameForResolution(1600, 900))
        assertEquals("480p", playerQualityNameForResolution(854, 480))
        assertEquals("360p", playerQualityNameForResolution(640, 360))
        // ...and non-standard heights keep their exact value.
        assertEquals("270p", playerQualityNameForResolution(null, 270))
        assertEquals("500w", playerQualityNameForResolution(500, null))
        assertNull(playerQualityNameForResolution(null, null))
        assertNull(playerQualityNameForResolution(0, 0))
        assertNull(playerQualityNameForResolution(-1920, -1080))

        assertEquals("1080p", playerQualityNameForHeight(1080))
        assertNull(playerQualityNameForHeight(null))
    }
}
