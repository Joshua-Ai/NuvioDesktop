package com.nuvio.app.features.player.desktop

import com.nuvio.app.features.player.NightMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopAudioFilterChainTest {
    @Test
    fun bothOffClearsChain() {
        assertEquals("", desktopAudioFilterChain(0, NightMode.OFF))
    }

    // acompressor/alimiter/volume=<n>dB are FFmpeg filters, not native mpv
    // ones: every non-empty chain must be a single lavfi=[...] graph (as in
    // Enhanced's PlayerNightMode.mpvFilter), with commas/colons unescaped
    // inside the brackets, or mpv rejects the whole af chain.
    @Test
    fun boostOnlyIsLavfiVolumePlusLimiter() {
        assertEquals(
            "lavfi=[volume=5dB,alimiter=limit=0.95:attack=5:release=50:level=0]",
            desktopAudioFilterChain(5, NightMode.OFF),
        )
    }

    @Test
    fun nightModePresetsAreLavfiCompressorChains() {
        assertEquals(
            "lavfi=[acompressor=threshold=0.25119:ratio=2:attack=5:release=300:knee=2.828:detection=rms," +
                "volume=6dB,alimiter=limit=0.95:attack=5:release=50:level=0]",
            desktopAudioFilterChain(0, NightMode.LIGHT),
        )
        assertEquals(
            "lavfi=[acompressor=threshold=0.17783:ratio=3:attack=5:release=300:knee=2.828:detection=rms," +
                "volume=10dB,alimiter=limit=0.95:attack=5:release=50:level=0]",
            desktopAudioFilterChain(0, NightMode.MEDIUM),
        )
        assertEquals(
            "lavfi=[acompressor=threshold=0.1:ratio=4:attack=5:release=300:knee=2.828:detection=rms," +
                "volume=15dB,alimiter=limit=0.95:attack=5:release=50:level=0]",
            desktopAudioFilterChain(0, NightMode.STRONG),
        )
    }

    @Test
    fun nightModeAndBoostShareOneLavfiChain() {
        assertEquals(
            "lavfi=[acompressor=threshold=0.17783:ratio=3:attack=5:release=300:knee=2.828:detection=rms," +
                "volume=10dB,volume=3dB,alimiter=limit=0.95:attack=5:release=50:level=0]",
            desktopAudioFilterChain(3, NightMode.MEDIUM),
        )
    }

    @Test
    fun centerMixScalesOnlyFrontCenter() {
        // +6 dB = 1.99526x on FC, identity elsewhere, limiter still last.
        assertEquals(
            "lavfi=[pan=5.1(side)|FL=FL|FR=FR|FC=1.99526*FC|LFE=LFE|SL=SL|SR=SR," +
                "alimiter=limit=0.95:attack=5:release=50:level=0]",
            desktopAudioFilterChain(0, NightMode.OFF, centerMixLevelDb = 6, centerMixLayout = "5.1(side)"),
        )
        assertEquals(
            "pan=7.1|FL=FL|FR=FR|FC=0.50119*FC|LFE=LFE|BL=BL|BR=BR|SL=SL|SR=SR",
            desktopCenterMixPanFilter("7.1", -6),
        )
    }

    @Test
    fun centerMixOmittedWithoutCenterOrLevel() {
        assertNull(desktopCenterMixPanFilter("stereo", 6))
        assertNull(desktopCenterMixPanFilter("quad", 6))
        assertNull(desktopCenterMixPanFilter(null, 6))
        assertNull(desktopCenterMixPanFilter("", 6))
        assertNull(desktopCenterMixPanFilter("5.1", 0))
        // Unknown layout: no stage rather than a guessed channel remap.
        assertNull(desktopCenterMixPanFilter("9.1", 6))
        assertEquals("", desktopAudioFilterChain(0, NightMode.OFF, centerMixLevelDb = 6, centerMixLayout = "stereo"))
    }

    @Test
    fun centerMixSharesChainWithNightModeAndBoost() {
        val chain = desktopAudioFilterChain(3, NightMode.LIGHT, centerMixLevelDb = 6, centerMixLayout = "5.1")
        assertEquals(
            "lavfi=[pan=5.1|FL=FL|FR=FR|FC=1.99526*FC|LFE=LFE|BL=BL|BR=BR," +
                "acompressor=threshold=0.25119:ratio=2:attack=5:release=300:knee=2.828:detection=rms," +
                "volume=6dB,volume=3dB,alimiter=limit=0.95:attack=5:release=50:level=0]",
            chain,
        )
    }

    @Test
    fun boostIsClamped() {
        assertEquals(
            "lavfi=[volume=10dB,alimiter=limit=0.95:attack=5:release=50:level=0]",
            desktopAudioFilterChain(99, NightMode.OFF),
        )
        assertEquals("", desktopAudioFilterChain(-5, NightMode.OFF))
    }
}
