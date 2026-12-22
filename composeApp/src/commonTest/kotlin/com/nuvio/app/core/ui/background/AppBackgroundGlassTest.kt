package com.nuvio.app.core.ui.background

import com.nuvio.app.core.ui.ThemeColors
import com.nuvio.app.core.ui.defaultNuvioThemeTokens
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

class AppBackgroundGlassTest {

    private fun assertAlpha(expected: Float, actual: Float, label: String) {
        // Compose sRGB Color stores alpha in 8 bits, so e.g. 0.72 round-trips
        // as 184/255 = 0.72157. One LSB (1/255) is the tightest sound
        // tolerance; preset alphas differ by >= 0.08, so this still catches
        // a wrong preset/surface mapping.
        assertTrue(abs(expected - actual) <= 1f / 255f, "$label alpha $actual != $expected")
    }

    @Test
    fun glassAppliesCardAndOverlayAlphasToSurfaces() {
        // Copy promises cards, sheets and dialogs: card surfaces take the
        // preset card alpha, sheet/dialog/popover the overlay alpha.
        val base = defaultNuvioThemeTokens(ThemeColors.White, amoled = false, colorScheme = null)
        for (preset in GlassUiPreset.entries) {
            val style = preset.style()
            val colors = base.withAppBackground(hasImage = true, glass = style).colors
            assertAlpha(style.cardAlpha, colors.surface.alpha, "$preset surface")
            assertAlpha(style.cardAlpha, colors.surfaceCard.alpha, "$preset surfaceCard")
            assertAlpha(style.cardAlpha, colors.surfaceElevated.alpha, "$preset surfaceElevated")
            assertAlpha(style.overlayAlpha, colors.surfaceSheet.alpha, "$preset surfaceSheet")
            assertAlpha(style.overlayAlpha, colors.surfaceDialog.alpha, "$preset surfaceDialog")
            assertAlpha(style.overlayAlpha, colors.surfacePopover.alpha, "$preset surfacePopover")
        }
    }

    @Test
    fun noGlassKeepsSurfacesOpaque() {
        val base = defaultNuvioThemeTokens(ThemeColors.White, amoled = false, colorScheme = null)
        val colors = base.withAppBackground(hasImage = true, glass = null).colors
        assertAlpha(1f, colors.surfaceCard.alpha, "surfaceCard")
        assertAlpha(1f, colors.surfaceSheet.alpha, "surfaceSheet")
        assertAlpha(1f, colors.surfaceDialog.alpha, "surfaceDialog")
    }
}
