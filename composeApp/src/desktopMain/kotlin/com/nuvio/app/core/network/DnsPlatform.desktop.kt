package com.nuvio.app.core.network

import com.nuvio.app.core.storage.DesktopStorage

/**
 * Desktop actual: per-device store (not profile-scoped, not synced), default
 * system DNS. Applying only swaps the provider read live by [NuvioDns], so
 * already-built OkHttp clients pick the change up on their next lookup.
 */
internal actual object DnsPlatform {
    private const val providerKey = "dns_provider"
    private const val strictModeKey = "dns_strict_mode"

    private val store by lazy { DesktopStorage.store("nuvio_network") }

    actual val isSupported: Boolean = true

    actual fun load(): String? = store.getString(providerKey)

    actual fun save(storageId: String) {
        runCatching { store.putString(providerKey, storageId) }
    }

    actual fun apply(provider: DnsProvider) {
        NuvioDns.provider = provider
    }

    actual fun loadStrictMode(): Boolean = store.getBoolean(strictModeKey) ?: false

    actual fun saveStrictMode(strict: Boolean) {
        runCatching { store.putBoolean(strictModeKey, strict) }
    }

    actual fun applyStrictMode(strict: Boolean) {
        NuvioDns.strictMode = strict
    }
}
