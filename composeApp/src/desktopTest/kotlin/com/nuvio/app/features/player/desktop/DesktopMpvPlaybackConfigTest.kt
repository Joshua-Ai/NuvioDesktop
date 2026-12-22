package com.nuvio.app.features.player.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopMpvPlaybackConfigTest {
    @Test
    fun performanceTierUsesMitchellAndLeanOptions() {
        val options = desktopMpvPlaybackOptions(performanceEnabled = true, hostOs = DesktopHostOs.WINDOWS)
            .toMap()
        // Mitchell overrides profile=fast's bilinear softness.
        assertEquals("mitchell", options["scale"])
        assertEquals("mitchell", options["cscale"])
        assertEquals("no", options["deband"])
        assertEquals("no", options["correct-downscaling"])
        assertEquals("no", options["linear-downscaling"])
        assertEquals("no", options["sigmoid-upscaling"])
        assertEquals("2", options["vd-lavc-threads"])
        assertEquals("64MiB", options["demuxer-max-bytes"])
        assertEquals("16MiB", options["demuxer-max-back-bytes"])
        assertEquals("30", options["demuxer-readahead-secs"])
        assertEquals("hable", options["tone-mapping"])
        assertEquals("8", options["dither-depth"])
        assertEquals("decoder+vo", options["framedrop"])
        assertEquals("nonkey", options["vd-lavc-skiploopfilter"])
        assertEquals("yes", options["cache-pause"])
        assertEquals("yes", options["cache-pause-initial"])
        assertEquals("3", options["cache-pause-wait"])
    }

    @Test
    fun beautyTierRestoresSpline36Baseline() {
        val windows = desktopMpvPlaybackOptions(performanceEnabled = false, hostOs = DesktopHostOs.WINDOWS)
            .toMap()
        assertEquals("spline36", windows["scale"])
        assertEquals("spline36", windows["cscale"])
        assertEquals("yes", windows["deband"])
        assertEquals("4", windows["vd-lavc-threads"])
        assertEquals("150MiB", windows["demuxer-max-bytes"])
        assertEquals("50MiB", windows["demuxer-max-back-bytes"])
        assertEquals("bt.2390", windows["tone-mapping"])
        assertEquals("auto", windows["dither-depth"])
        assertEquals("vo", windows["framedrop"])
        assertEquals("default", windows["vd-lavc-skiploopfilter"])
        assertEquals("30", windows["demuxer-readahead-secs"])
        assertEquals("no", windows["cache-pause-initial"])
        assertEquals("1", windows["cache-pause-wait"])

        // macOS/Linux bridges leave vd-lavc-threads at mpv auto (0).
        val macos = desktopMpvPlaybackOptions(performanceEnabled = false, hostOs = DesktopHostOs.MACOS)
            .toMap()
        assertEquals("0", macos["vd-lavc-threads"])
        assertEquals("auto", macos["tone-mapping"])
    }

    @Test
    fun tiersCoverTheSameOptionsSoLiveToggleFullyUndoes() {
        val performance = desktopMpvPlaybackOptions(true, DesktopHostOs.WINDOWS).map { it.first }
        val beauty = desktopMpvPlaybackOptions(false, DesktopHostOs.WINDOWS).map { it.first }
        assertEquals(beauty, performance)
    }

    @Test
    fun zeroCopyPinOnlyForD3d11FamilyCopyBack() {
        assertTrue(desktopMpvHwdecNeedsZeroCopyPin("d3d11va-copy"))
        assertTrue(desktopMpvHwdecNeedsZeroCopyPin("dxva2-copy"))
        assertTrue(desktopMpvHwdecNeedsZeroCopyPin("dxva2"))
        assertFalse(desktopMpvHwdecNeedsZeroCopyPin("d3d11va"))
        assertFalse(desktopMpvHwdecNeedsZeroCopyPin("nvdec-copy"))
        assertFalse(desktopMpvHwdecNeedsZeroCopyPin("no"))
        assertFalse(desktopMpvHwdecNeedsZeroCopyPin(""))
    }

    @Test
    fun softwareFallbackTuningOnlyForAv1AndHi10pSoftwareDecode() {
        assertTrue(desktopMpvNeedsSoftwareFallbackTuning("av1", "", "yuv420p", "no"))
        assertTrue(desktopMpvNeedsSoftwareFallbackTuning("h264", "High 10", "yuv420p10", "no"))
        assertTrue(desktopMpvNeedsSoftwareFallbackTuning("h264", "", "yuv420p10le", "no"))
        // Hardware decode, ordinary software decode, and not-yet-up are left alone.
        assertFalse(desktopMpvNeedsSoftwareFallbackTuning("av1", "", "yuv420p", "d3d11va"))
        assertFalse(desktopMpvNeedsSoftwareFallbackTuning("h264", "High", "yuv420p", "no"))
        assertFalse(desktopMpvNeedsSoftwareFallbackTuning("hevc", "Main 10", "yuv420p10", "no"))
        assertFalse(desktopMpvNeedsSoftwareFallbackTuning("av1", "", "yuv420p", ""))
    }

    @Test
    fun applyReportsRejectedOptions() {
        val rejected = applyDesktopMpvPlaybackOptions(
            handle = 7L,
            performanceEnabled = true,
            hostOs = DesktopHostOs.WINDOWS,
        ) { _, name, _ -> name != "deband" }
        assertEquals(listOf("deband"), rejected)
    }
}
