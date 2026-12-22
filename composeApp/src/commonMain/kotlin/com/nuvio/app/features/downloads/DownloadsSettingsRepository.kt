package com.nuvio.app.features.downloads

import com.nuvio.app.features.streams.StreamAutoPlaySource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Device-level download preferences. Not synced across profiles/devices: whether the
 * current device is fine using mobile data for downloads, and where downloads are saved,
 * are inherently per-device facts, not per-profile ones.
 */
object DownloadsSettingsRepository {
    private const val PREFERRED_RESOLUTION_KEY = "preferred_download_resolution"
    private const val BACKGROUND_DOWNLOADS_KEY = "ios_background_downloads"
    private const val SMART_ENABLED_KEY = "smart_downloads_enabled"
    private const val SMART_AUTO_DELETE_KEY = "smart_downloads_auto_delete_watched"
    private const val SMART_AUTO_NEXT_KEY = "smart_downloads_auto_download_next"
    private const val SMART_AUTO_NEXT_TRIGGER_PERCENT_KEY = "smart_downloads_auto_download_trigger_percent"
    private const val SMART_SOURCE_SCOPE_KEY = "smart_downloads_source_scope"
    private const val SMART_SELECTED_ADDONS_KEY = "smart_downloads_selected_addons"
    private const val SMART_SELECTED_PLUGINS_KEY = "smart_downloads_selected_plugins"
    private val _allowMobileDataDownloads = MutableStateFlow(false)
    val allowMobileDataDownloads: StateFlow<Boolean> = _allowMobileDataDownloads.asStateFlow()

    private val _showDownloadButton = MutableStateFlow(true)
    val showDownloadButton: StateFlow<Boolean> = _showDownloadButton.asStateFlow()

    private val _downloadLocationUri = MutableStateFlow<String?>(null)
    val downloadLocationUri: StateFlow<String?> = _downloadLocationUri.asStateFlow()

    private val _preferredResolution = MutableStateFlow(DownloadPreferredResolution.DEFAULT)
    val preferredResolution: StateFlow<DownloadPreferredResolution> = _preferredResolution.asStateFlow()

    private val _concurrencyLimits = MutableStateFlow(
        DownloadConcurrencyLimit.entries.associateWith { it.defaultValue },
    )
    val concurrencyLimits: StateFlow<Map<DownloadConcurrencyLimit, Int>> = _concurrencyLimits.asStateFlow()

    private val _backgroundDownloads = MutableStateFlow(false)
    val backgroundDownloads: StateFlow<Boolean> = _backgroundDownloads.asStateFlow()

    private val _smartDownloadsPreferences = MutableStateFlow(SmartDownloadsSettings())
    val smartDownloadsPreferences: StateFlow<SmartDownloadsSettings> = _smartDownloadsPreferences.asStateFlow()

    private val _smartDownloads = MutableStateFlow(SmartDownloadsSettings())
    val smartDownloads: StateFlow<SmartDownloadsSettings> = _smartDownloads.asStateFlow()

    private var hasLoaded = false

    fun ensureLoaded() {
        if (hasLoaded) return
        // Latch only after a successful load: latching first meant a
        // storage failure left defaults (incl. Smart auto-delete off/on
        // state) stuck for the process lifetime with no retry.
        _allowMobileDataDownloads.value = DownloadsSettingsStorage.loadAllowMobileDataDownloads() ?: false
        _showDownloadButton.value = DownloadsSettingsStorage.loadShowDownloadButton() ?: true
        _preferredResolution.value = DownloadPreferredResolution.fromStorage(DownloadsSettingsStorage.loadString(PREFERRED_RESOLUTION_KEY))
        _concurrencyLimits.value = DownloadConcurrencyLimit.entries.associateWith { limit ->
            DownloadsSettingsStorage.loadInt(limit.storageKey)?.let(limit::clamp) ?: limit.defaultValue
        }
        _downloadLocationUri.value = DownloadsStorage.getDownloadLocationUri()
        _backgroundDownloads.value = DownloadsSettingsStorage.loadString(BACKGROUND_DOWNLOADS_KEY) == "true"
        val autoDeleteWatched = DownloadsSettingsStorage.loadString(SMART_AUTO_DELETE_KEY) == "true"
        val autoDownloadNext = DownloadsSettingsStorage.loadString(SMART_AUTO_NEXT_KEY) == "true"
        val preferences = SmartDownloadsSettings(
            enabled = DownloadsSettingsStorage.loadString(SMART_ENABLED_KEY)?.let { it == "true" }
                ?: (autoDeleteWatched || autoDownloadNext),
            autoDeleteWatched = autoDeleteWatched,
            autoDownloadNext = autoDownloadNext,
            autoDownloadTriggerPercent = DownloadsSettingsStorage.loadInt(SMART_AUTO_NEXT_TRIGGER_PERCENT_KEY)
                ?.let(SmartDownloadsSettings::normalizeTriggerPercent)
                ?: SmartDownloadsSettings.DEFAULT_TRIGGER_PERCENT,
            sourceScope = DownloadsSettingsStorage.loadString(SMART_SOURCE_SCOPE_KEY)
                ?.let { stored -> StreamAutoPlaySource.entries.firstOrNull { it.name == stored } }
                ?: StreamAutoPlaySource.ALL_SOURCES,
            selectedAddons = decodeNameSet(DownloadsSettingsStorage.loadString(SMART_SELECTED_ADDONS_KEY)),
            selectedPlugins = decodeNameSet(DownloadsSettingsStorage.loadString(SMART_SELECTED_PLUGINS_KEY)),
        )
        _smartDownloadsPreferences.value = preferences
        _smartDownloads.value = preferences.effective()
        hasLoaded = true
    }

    /**
     * Sign-out reset (downloads-final2 N-S1): without this the previous
     * account's custom location and Smart auto-delete stayed live in
     * memory after the storage wipe until a profile select reloaded.
     * Flows return to defaults; the next ensureLoaded() re-reads storage.
     */
    fun clearLocalState() {
        hasLoaded = false
        _allowMobileDataDownloads.value = false
        _showDownloadButton.value = true
        _downloadLocationUri.value = null
        _preferredResolution.value = DownloadPreferredResolution.DEFAULT
        _concurrencyLimits.value =
            DownloadConcurrencyLimit.entries.associateWith { it.defaultValue }
        _backgroundDownloads.value = false
        _smartDownloadsPreferences.value = SmartDownloadsSettings()
        _smartDownloads.value = SmartDownloadsSettings()
    }

    private fun SmartDownloadsSettings.effective(): SmartDownloadsSettings = copy(
        autoDeleteWatched = enabled && autoDeleteWatched,
        autoDownloadNext = enabled && autoDownloadNext,
    )

    private fun applySmartPreferences(preferences: SmartDownloadsSettings) {
        val previous = _smartDownloads.value
        _smartDownloadsPreferences.value = preferences
        val effective = preferences.effective()
        _smartDownloads.value = effective
        if (previous.autoDeleteWatched && !effective.autoDeleteWatched) {
            SmartDownloadsManager.onAutoDeleteWatchedDisabled()
        }
        if (previous.autoDownloadNext && !effective.autoDownloadNext) {
            SmartDownloadsManager.onAutoDownloadNextDisabled()
        }
    }

    fun setSmartDownloadsEnabled(enabled: Boolean) {
        ensureLoaded()
        if (_smartDownloadsPreferences.value.enabled == enabled) return
        DownloadsSettingsStorage.saveString(SMART_ENABLED_KEY, enabled.toString())
        applySmartPreferences(_smartDownloadsPreferences.value.copy(enabled = enabled))
    }

    fun setSmartAutoDeleteWatched(enabled: Boolean) {
        ensureLoaded()
        if (_smartDownloadsPreferences.value.autoDeleteWatched == enabled) return
        DownloadsSettingsStorage.saveString(SMART_AUTO_DELETE_KEY, enabled.toString())
        applySmartPreferences(_smartDownloadsPreferences.value.copy(autoDeleteWatched = enabled))
    }

    fun setSmartAutoDownloadNext(enabled: Boolean) {
        ensureLoaded()
        if (_smartDownloadsPreferences.value.autoDownloadNext == enabled) return
        DownloadsSettingsStorage.saveString(SMART_AUTO_NEXT_KEY, enabled.toString())
        applySmartPreferences(_smartDownloadsPreferences.value.copy(autoDownloadNext = enabled))
    }

    fun setSmartAutoDownloadTriggerPercent(percent: Int) {
        ensureLoaded()
        val normalized = SmartDownloadsSettings.normalizeTriggerPercent(percent)
        if (_smartDownloadsPreferences.value.autoDownloadTriggerPercent == normalized) return
        DownloadsSettingsStorage.saveInt(SMART_AUTO_NEXT_TRIGGER_PERCENT_KEY, normalized)
        applySmartPreferences(_smartDownloadsPreferences.value.copy(autoDownloadTriggerPercent = normalized))
    }

    fun setSmartSourceScope(scope: StreamAutoPlaySource) {
        ensureLoaded()
        if (_smartDownloadsPreferences.value.sourceScope == scope) return
        DownloadsSettingsStorage.saveString(SMART_SOURCE_SCOPE_KEY, scope.name)
        applySmartPreferences(_smartDownloadsPreferences.value.copy(sourceScope = scope))
    }

    fun setSmartSelectedAddons(names: Set<String>) {
        ensureLoaded()
        if (_smartDownloadsPreferences.value.selectedAddons == names) return
        DownloadsSettingsStorage.saveString(SMART_SELECTED_ADDONS_KEY, encodeNameSet(names))
        applySmartPreferences(_smartDownloadsPreferences.value.copy(selectedAddons = names))
    }

    fun setSmartSelectedPlugins(names: Set<String>) {
        ensureLoaded()
        if (_smartDownloadsPreferences.value.selectedPlugins == names) return
        DownloadsSettingsStorage.saveString(SMART_SELECTED_PLUGINS_KEY, encodeNameSet(names))
        applySmartPreferences(_smartDownloadsPreferences.value.copy(selectedPlugins = names))
    }

    private fun encodeNameSet(names: Set<String>): String = names.joinToString(separator = "\n")

    private fun decodeNameSet(stored: String?): Set<String> =
        stored?.split('\n')?.map(String::trim)?.filter(String::isNotEmpty)?.toSet().orEmpty()

    fun setAllowMobileDataDownloads(enabled: Boolean) {
        ensureLoaded()
        if (_allowMobileDataDownloads.value == enabled) return
        _allowMobileDataDownloads.value = enabled
        DownloadsSettingsStorage.saveAllowMobileDataDownloads(enabled)
    }

    fun setShowDownloadButton(enabled: Boolean) {
        ensureLoaded()
        if (_showDownloadButton.value == enabled) return
        _showDownloadButton.value = enabled
        DownloadsSettingsStorage.saveShowDownloadButton(enabled)
    }

    fun setBackgroundDownloads(enabled: Boolean) {
        ensureLoaded()
        if (_backgroundDownloads.value == enabled) return
        _backgroundDownloads.value = enabled
        DownloadsSettingsStorage.saveString(BACKGROUND_DOWNLOADS_KEY, enabled.toString())
    }

    fun setPreferredResolution(resolution: DownloadPreferredResolution) {
        ensureLoaded()
        if (_preferredResolution.value == resolution) return
        _preferredResolution.value = resolution
        DownloadsSettingsStorage.saveString(PREFERRED_RESOLUTION_KEY, resolution.name)
    }

    fun concurrencyLimit(limit: DownloadConcurrencyLimit): Int {
        ensureLoaded()
        return _concurrencyLimits.value.getValue(limit)
    }

    fun setConcurrencyLimit(limit: DownloadConcurrencyLimit, count: Int) {
        ensureLoaded()
        val clamped = limit.clamp(count)
        if (_concurrencyLimits.value[limit] == clamped) return
        _concurrencyLimits.value = _concurrencyLimits.value + (limit to clamped)
        DownloadsSettingsStorage.saveInt(limit.storageKey, clamped)
    }

    fun setDownloadLocationUri(uri: String?) {
        ensureLoaded()
        // Blank means "default location", never a literal empty path.
        // The value is otherwise stored verbatim: trimming would corrupt
        // a legitimately space-padded directory name.
        val normalized = uri?.takeIf { it.isNotBlank() }
        _downloadLocationUri.value = normalized
        DownloadsStorage.setDownloadLocationUri(normalized)
    }

    // Desktop storage is profile-scoped, so reload on profile switch; on mobile the
    // device-level store simply returns the same values.
    fun onProfileChanged() {
        hasLoaded = false
        ensureLoaded()
    }
}
