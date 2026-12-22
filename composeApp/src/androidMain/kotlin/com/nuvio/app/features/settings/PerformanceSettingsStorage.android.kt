package com.nuvio.app.features.settings

// Performance mode is desktop-only for now; Android keeps the defaults
// (Auto, never auto-detected) and the settings section stays hidden.
internal actual object PerformanceSettingsPlatform {
    actual val isSupported: Boolean = false

    actual fun detectLowEndDevice(): Boolean = false
}

internal actual object PerformanceSettingsStorage {
    actual fun loadMode(): String? = null

    actual fun saveMode(mode: String) = Unit
}
