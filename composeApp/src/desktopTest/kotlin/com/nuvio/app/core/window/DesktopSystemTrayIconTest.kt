package com.nuvio.app.core.window

import kotlin.test.Test
import kotlin.test.assertFalse
import java.awt.image.BufferedImage
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DesktopSystemTrayIconTest {
    @Test
    fun `window closes to tray only when enabled and icon is installed`() {
        assertTrue(shouldHideWindowToTray(closeToTrayEnabled = true, trayIconInstalled = true))
        assertFalse(shouldHideWindowToTray(closeToTrayEnabled = false, trayIconInstalled = true))
        assertFalse(shouldHideWindowToTray(closeToTrayEnabled = true, trayIconInstalled = false))
    }

    @Test
    fun `hiding to tray pauses playing playback unless picture in picture is visible`() {
        assertTrue(shouldPausePlaybackOnHideToTray(isPlaying = true, isInPictureInPicture = false))
        assertFalse(shouldPausePlaybackOnHideToTray(isPlaying = false, isInPictureInPicture = false))
        assertFalse(shouldPausePlaybackOnHideToTray(isPlaying = true, isInPictureInPicture = true))
        assertFalse(shouldPausePlaybackOnHideToTray(isPlaying = false, isInPictureInPicture = true))
    }

    @Test
    fun `oversized tray image is scaled down and tray sized image passes through`() {
        val big = BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB)
        val scaled = scaledTrayImage(big)
        assertTrue(scaled.getWidth(null) <= 64 && scaled.getHeight(null) <= 64)
        val small = BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB)
        assertSame(small, scaledTrayImage(small))
    }
}
