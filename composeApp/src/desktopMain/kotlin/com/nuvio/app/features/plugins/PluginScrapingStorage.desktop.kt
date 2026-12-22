package com.nuvio.app.features.plugins

import com.nuvio.app.core.storage.DesktopStorage

/**
 * Desktop actual (new; Enhanced has only Android/iOS). Not
 * profile-scoped: scraper concurrency is a device-performance choice,
 * matching Enhanced's global preference.
 */
internal actual object PluginScrapingStorage {
    private const val concurrencyKey = "plugin_scraper_concurrency"
    private val store = DesktopStorage.store("nuvio_plugin_scraping")

    actual fun loadConcurrency(): Int? = store.getInt(concurrencyKey)

    actual fun saveConcurrency(value: Int) {
        store.putInt(concurrencyKey, value)
    }
}
