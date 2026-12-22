package com.nuvio.app.core.network

import android.content.Context
import android.content.SharedPreferences

internal actual object DnsPlatform {
    private const val preferencesName = "nuvio_network"
    private const val providerKey = "dns_provider"
    private const val strictModeKey = "dns_strict_mode"
    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
        NuvioDns.provider = DnsProvider.fromStorage(load())
        NuvioDns.strictMode = loadStrictMode()
    }

    actual val isSupported: Boolean = true

    // Throw before initialize() so DnsSettingsRepository retries instead of
    // latching SYSTEM for the process lifetime (early Coil lookups race this).
    actual fun load(): String? =
        requirePreferences().getString(providerKey, null)

    actual fun save(storageId: String) {
        preferences?.edit()?.putString(providerKey, storageId)?.apply()
    }

    actual fun apply(provider: DnsProvider) {
        NuvioDns.provider = provider
    }

    actual fun loadStrictMode(): Boolean =
        requirePreferences().getBoolean(strictModeKey, false)

    actual fun saveStrictMode(strict: Boolean) {
        preferences?.edit()?.putBoolean(strictModeKey, strict)?.apply()
    }

    actual fun applyStrictMode(strict: Boolean) {
        NuvioDns.strictMode = strict
    }

    private fun requirePreferences(): SharedPreferences =
        preferences ?: throw IllegalStateException("DnsPlatform.initialize() has not run yet")
}
