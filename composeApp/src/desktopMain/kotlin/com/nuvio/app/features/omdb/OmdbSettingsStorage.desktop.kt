package com.nuvio.app.features.omdb

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object OmdbSettingsStorage {
    private const val apiKeyKey = "omdb_api_key"
    private val store = DesktopStorage.secureStore("nuvio_omdb_settings")

    actual fun loadApiKey(): String? = store.getString(ProfileScopedKey.of(apiKeyKey))

    actual fun saveApiKey(apiKey: String) {
        store.putString(ProfileScopedKey.of(apiKeyKey), apiKey)
    }
}
