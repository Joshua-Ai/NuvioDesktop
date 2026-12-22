package com.nuvio.app.features.player.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopAnimeShadersTest {
    @Test
    fun presetChainsMatchEnhancedLabels() {
        assertEquals(emptyList(), DesktopAnimeShaders.shaderNames(0))
        // Fast
        assertEquals(
            listOf(
                "Anime4K_Restore_CNN_S.glsl",
                "Anime4K_Darken_HQ.glsl",
                "Anime4K_Thin_HQ.glsl",
                "Anime4K_Upscale_CNN_x2_S.glsl",
                "Nuvio_Line_Sharpen.glsl",
            ),
            DesktopAnimeShaders.shaderNames(1),
        )
        // Soft & Clear
        assertEquals(
            listOf(
                "Anime4K_Clamp_Highlights.glsl",
                "Anime4K_Restore_CNN_M.glsl",
                "Anime4K_Upscale_CNN_x2_M.glsl",
                "Anime4K_AutoDownscalePre_x2.glsl",
                "Anime4K_AutoDownscalePre_x4.glsl",
                "Anime4K_Upscale_CNN_x2_S.glsl",
            ),
            DesktopAnimeShaders.shaderNames(2),
        )
        // Sharp & Detailed
        assertEquals(
            listOf(
                "Anime4K_Clamp_Highlights.glsl",
                "Anime4K_Restore_CNN_M.glsl",
                "Anime4K_Upscale_CNN_x2_M.glsl",
                "Anime4K_AutoDownscalePre_x2.glsl",
                "Anime4K_AutoDownscalePre_x4.glsl",
                "Anime4K_Restore_CNN_S.glsl",
                "Anime4K_Upscale_CNN_x2_S.glsl",
                "Nuvio_Line_Sharpen.glsl",
            ),
            DesktopAnimeShaders.shaderNames(3),
        )
    }

    @Test
    fun highResolutionSourcesDowngradeToFast() {
        assertFalse(DesktopAnimeShaders.isHighResolutionSource(1920, 1080))
        assertTrue(DesktopAnimeShaders.isHighResolutionSource(2560, 1440))
        assertTrue(DesktopAnimeShaders.isHighResolutionSource(1920, 1081))
        assertEquals(1, DesktopAnimeShaders.presetForSource(2, highResolutionSource = true))
        assertEquals(1, DesktopAnimeShaders.presetForSource(3, highResolutionSource = true))
        assertEquals(3, DesktopAnimeShaders.presetForSource(3, highResolutionSource = false))
        assertEquals(0, DesktopAnimeShaders.presetForSource(0, highResolutionSource = true))
    }

    // Anime/all-media gating is covered at the common BindAnimeEnhancementEffects
    // layer; DesktopAnimeShaders only receives the already-gated preset.

    @Test
    fun upscalePassesGetMinimumTargetCondition() {
        val source = "//!WHEN OUTPUT.w MAIN.w / 1.200 > OUTPUT.h MAIN.h / 1.200 > *\n"
        val rewritten = DesktopAnimeShaders.withMinimumUpscaleTarget(source)
        assertTrue("2560 MAIN.w" in rewritten)
        assertTrue("1440 MAIN.h" in rewritten)
    }
}
