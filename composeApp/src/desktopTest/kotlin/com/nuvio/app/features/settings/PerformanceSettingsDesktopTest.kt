package com.nuvio.app.features.settings

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PerformanceSettingsDesktopTest {
    private val gibibyte = 1024L * 1024 * 1024

    @Test
    fun `surface go 2 with 4 GB and 4 threads is low-end`() {
        assertTrue(
            isLowEndDesktop(
                totalMemoryBytes = 4 * gibibyte,
                availableProcessors = 4,
                maxHeapBytes = 2 * gibibyte,
            ),
        )
    }

    @Test
    fun `surface go 2 with 8 GB and 4 threads is low-end`() {
        assertTrue(
            isLowEndDesktop(
                // Windows reports a little under the marketed 8 GB.
                totalMemoryBytes = 8 * gibibyte - 256L * 1024 * 1024,
                availableProcessors = 4,
                maxHeapBytes = 2 * gibibyte,
            ),
        )
    }

    @Test
    fun `typical desktop is not low-end`() {
        assertFalse(
            isLowEndDesktop(
                totalMemoryBytes = 16 * gibibyte,
                availableProcessors = 8,
                maxHeapBytes = 2 * gibibyte,
            ),
        )
        assertFalse(
            isLowEndDesktop(
                totalMemoryBytes = 32 * gibibyte,
                availableProcessors = 16,
                maxHeapBytes = 2 * gibibyte,
            ),
        )
    }

    @Test
    fun `weak cpu with upgraded ram is low-end`() {
        assertTrue(
            isLowEndDesktop(
                totalMemoryBytes = 12 * gibibyte,
                availableProcessors = 4,
                maxHeapBytes = 2 * gibibyte,
            ),
        )
        assertFalse(
            isLowEndDesktop(
                totalMemoryBytes = 12 * gibibyte,
                availableProcessors = 8,
                maxHeapBytes = 2 * gibibyte,
            ),
        )
    }

    @Test
    fun `unknown ram falls back to heap and thread count`() {
        assertTrue(
            isLowEndDesktop(
                totalMemoryBytes = null,
                availableProcessors = 4,
                maxHeapBytes = 2 * gibibyte,
            ),
        )
        assertFalse(
            isLowEndDesktop(
                totalMemoryBytes = null,
                availableProcessors = 12,
                maxHeapBytes = 2 * gibibyte,
            ),
        )
    }
}
