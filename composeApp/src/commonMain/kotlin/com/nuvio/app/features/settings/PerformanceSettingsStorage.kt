package com.nuvio.app.features.settings

/**
 * Platform side of performance mode. This is a per-device setting: it is
 * deliberately NOT profile-scoped and NOT synced, because it describes the
 * hardware Nuvio is running on (e.g. a Surface Go 2), not the user.
 */
internal expect object PerformanceSettingsPlatform {
    /** Whether performance mode is offered on this platform (desktop only for now). */
    val isSupported: Boolean

    /**
     * Whether this device looks low-end. Evaluated lazily by the repository
     * and must never throw; unsupported platforms return false.
     */
    fun detectLowEndDevice(): Boolean
}

internal expect object PerformanceSettingsStorage {
    /** Stored [PerformanceMode.storageValue], or null when never set. */
    fun loadMode(): String?

    fun saveMode(mode: String)
}
