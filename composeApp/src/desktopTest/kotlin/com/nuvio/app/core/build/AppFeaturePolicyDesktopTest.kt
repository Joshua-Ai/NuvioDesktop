package com.nuvio.app.core.build

import kotlin.test.Test
import kotlin.test.assertEquals

class AppFeaturePolicyDesktopTest {
    @Test
    fun notificationsEnabledOnWindowsWhereTrayActualExists() {
        // Regression guard: the desktop tray notification actual shipped
        // while the policy still hid the settings page on every desktop OS,
        // so desktop-only users could never enable episode alerts.
        val isWindows = System.getProperty("os.name")
            ?.startsWith("Windows", ignoreCase = true) == true
        assertEquals(isWindows, AppFeaturePolicy.notificationsEnabled)
    }
}
