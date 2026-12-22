package com.nuvio.app.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopIdleGcTest {
    private val mib = 1024L * 1024

    @Test
    fun collectsWhenHeapGrownAndThrottleElapsed() {
        assertTrue(DesktopIdleGc.shouldCollect(usedHeapBytes = 256 * mib, nowMs = 120_000, lastGcAtMs = 0))
    }

    @Test
    fun skipsWhenHeapAlreadySmall() {
        assertFalse(DesktopIdleGc.shouldCollect(usedHeapBytes = 128 * mib, nowMs = 120_000, lastGcAtMs = 0))
    }

    @Test
    fun skipsWithinThrottleWindow() {
        assertFalse(DesktopIdleGc.shouldCollect(usedHeapBytes = 256 * mib, nowMs = 90_000, lastGcAtMs = 60_000))
    }
}
