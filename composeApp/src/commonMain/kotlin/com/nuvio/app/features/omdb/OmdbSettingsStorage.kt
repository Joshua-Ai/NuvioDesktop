package com.nuvio.app.features.omdb

/**
 * Personal OMDb API key storage.
 *
 * Desktop actuals follow the TMDB settings pattern: profile-scoped key in
 * DesktopStorage (desktop), SharedPreferences (Android) or NSUserDefaults
 * (iOS). The key is a credential: it is deliberately absent from every
 * sync payload and from settings config transfer (which additionally
 * scrubs `api_key`-style keys recursively on export and import), so it
 * never leaves the device except in requests to omdbapi.com itself.
 */
internal expect object OmdbSettingsStorage {
    fun loadApiKey(): String?
    fun saveApiKey(apiKey: String)
}
