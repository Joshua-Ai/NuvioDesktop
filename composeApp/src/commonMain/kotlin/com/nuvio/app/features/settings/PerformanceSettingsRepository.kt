package com.nuvio.app.features.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** User-facing performance mode choice. [Auto] follows low-end detection. */
internal enum class PerformanceMode(val storageValue: String) {
    Auto("auto"),
    On("on"),
    Off("off"),
    ;

    companion object {
        fun fromStorageValue(value: String?): PerformanceMode =
            entries.firstOrNull { it.storageValue == value } ?: Auto
    }
}

/**
 * Performance mode for low-end devices (e.g. Surface Go 2: Pentium Gold
 * 4425Y / Core m3-8100Y, 4-8 GB RAM, Intel UHD 615). Simple Auto / On / Off,
 * defaulting to Auto; Auto enables it when low-end detection fires (see
 * `isLowEndDesktop`: RAM <= 8 GiB, or <= 4 threads with RAM <= 12 GiB).
 *
 * Per-device and unsynced: it describes the hardware, not the user (see
 * [PerformanceSettingsStorage]). This is an effective-value layer — gates
 * read [isEnabled] / [effectiveEnabled] and scale themselves down, but the
 * user's own preferences are never overwritten, so turning it off restores
 * the previous behaviour exactly.
 */
internal object PerformanceSettingsRepository {
    val isSupported: Boolean
        get() = PerformanceSettingsPlatform.isSupported

    private val _mode = MutableStateFlow(PerformanceMode.Auto)

    /** The user's chosen mode (Auto / On / Off), defaulting to Auto. */
    val mode: StateFlow<PerformanceMode> = _mode.asStateFlow()

    private val _effectiveEnabled = MutableStateFlow(false)

    /** Resolved on/off after applying [mode] and low-end detection. */
    val effectiveEnabled: StateFlow<Boolean> = _effectiveEnabled.asStateFlow()

    @Volatile
    private var hasLoaded = false

    @Volatile
    private var autoDetectedLowEnd = false

    /** Whether Auto mode detected this device as low-end (for settings copy). */
    val isAutoDetectedLowEnd: Boolean
        get() {
            ensureLoaded()
            return autoDetectedLowEnd
        }

    /**
     * Resolved performance mode, readable synchronously from any thread
     * without Compose. Triggers the lazy load + detection on first read.
     */
    val isEnabled: Boolean
        get() {
            ensureLoaded()
            return _effectiveEnabled.value
        }

    fun ensureLoaded() {
        if (hasLoaded) return
        // Detection and disk reads must never crash startup; any failure
        // falls back to Auto with detection off.
        autoDetectedLowEnd = runCatching { PerformanceSettingsPlatform.detectLowEndDevice() }
            .getOrDefault(false)
        _mode.value = PerformanceMode.fromStorageValue(
            runCatching { PerformanceSettingsStorage.loadMode() }.getOrNull(),
        )
        _effectiveEnabled.value = resolve(_mode.value, autoDetectedLowEnd)
        hasLoaded = true
    }

    fun setMode(mode: PerformanceMode) {
        ensureLoaded()
        if (_mode.value == mode) return
        _mode.value = mode
        _effectiveEnabled.value = resolve(mode, autoDetectedLowEnd)
        runCatching { PerformanceSettingsStorage.saveMode(mode.storageValue) }
    }

    private fun resolve(mode: PerformanceMode, detectedLowEnd: Boolean): Boolean =
        when (mode) {
            PerformanceMode.Auto -> detectedLowEnd
            PerformanceMode.On -> true
            PerformanceMode.Off -> false
        }
}
