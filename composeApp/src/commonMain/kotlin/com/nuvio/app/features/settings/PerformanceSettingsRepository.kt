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
 * 4425Y / Core m3-8100Y, 4-8 GB RAM, Intel UHD 615).
 *
 * This is an effective-value layer: gates read [isEnabled] /
 * [effectiveEnabled] and scale themselves down, but the user's own
 * preferences (hero/hover trailers, image sizes, ...) are never overwritten,
 * so turning performance mode off restores the previous behaviour exactly.
 *
 * Policy (Surface Go 2 refinement): fix lag without losing beauty. Prefer
 * invisible optimizations first — image decode sizes and caches, network /
 * decode concurrency caps, no speculative prefetching, hardware-decodable
 * trailer streams at capped height — and only reduce visible effects as a
 * last lever, keeping the look with cheaper rendering where possible
 * (e.g. a capped-resolution trailer instead of no trailer; a static,
 * pre-blurred glass backdrop instead of no glass). Genuinely heavy
 * per-frame GPU work (Anime4K CNN chain, seek-thumbnail second decoder)
 * stays off. Accent colours and ordinary animations are cheap and are
 * never gated.
 *
 * Future gates should follow the same pattern: check
 * [PerformanceSettingsRepository.isEnabled] synchronously from non-Compose
 * code, or collect [effectiveEnabled] from Compose so toggling the setting
 * applies live. Note the desktop image-loader caps (memory/disk cache,
 * request dispatcher and connection pool) are read once when the loader is
 * built, so those only change on next launch; the settings copy says so.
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
     * (e.g. the desktop image loader) without Compose. Triggers the lazy
     * load + detection on first read.
     */
    val isEnabled: Boolean
        get() {
            ensureLoaded()
            return _effectiveEnabled.value
        }

    /** Alias for [isEnabled] for call sites that read better spelled out. */
    val isPerformanceModeEnabled: Boolean
        get() = isEnabled

    /**
     * Ambient trailers stay on in performance mode, just cheaper: the home
     * and details hero trailers are capped at 720p and the (420 dp wide)
     * hover preview at 480p, preferring hardware-decodable streams (see
     * the trailer extractor). Null means no cap. Only deliberately opened
     * trailers (the details trailer popup) are exempt — the details hero
     * trailer is ambient autoplay behind gradients, so it is capped like
     * home.
     */
    val heroTrailerMaxHeight: Int?
        get() = if (isEnabled) 720 else null

    val hoverTrailerMaxHeight: Int?
        get() = if (isEnabled) 480 else null

    /**
     * Speculatively resolving the next hero title's trailer while one plays
     * costs network + extraction CPU for a maybe; performance mode resolves
     * on demand only. Invisible except for a slightly later trailer start.
     */
    val prefetchNextHeroTrailer: Boolean
        get() = !isEnabled

    fun ensureLoaded() {
        if (hasLoaded) return
        // Detection and disk reads must never crash startup or the image
        // loader; any failure falls back to Auto with detection off.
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
