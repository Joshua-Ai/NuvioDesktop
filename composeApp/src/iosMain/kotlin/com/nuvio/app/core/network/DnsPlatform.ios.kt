package com.nuvio.app.core.network

// iOS uses the Darwin HTTP engine, which has no OkHttp Dns hook to install a
// DoH resolver into, so the setting is not offered there (as in Enhanced).
internal actual object DnsPlatform {
    actual val isSupported: Boolean = false
    actual fun load(): String? = null
    actual fun save(storageId: String) = Unit
    actual fun apply(provider: DnsProvider) = Unit
    actual fun loadStrictMode(): Boolean = false
    actual fun saveStrictMode(strict: Boolean) = Unit
    actual fun applyStrictMode(strict: Boolean) = Unit
}
