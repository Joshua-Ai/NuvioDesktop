package com.nuvio.app.features.omdb

import com.nuvio.app.features.details.MetaDetailsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Personal OMDb API key (ported from NuvioMobile-Enhanced).
 *
 * Unlike Enhanced there is no bundled fallback key on Desktop
 * (`ImdbEpisodeRatingsConfig` carries no OMDb key), so episode ratings
 * are strictly opt-in: no key entered, no fetch. The key is stored
 * profile-scoped (see [OmdbSettingsStorage]) and is never included in
 * profile sync or settings config transfer.
 */
object OmdbSettingsRepository {
    private val _apiKey = MutableStateFlow("")
    val apiKey: StateFlow<String> = _apiKey.asStateFlow()

    private var hasLoaded = false

    fun ensureLoaded() {
        if (hasLoaded) return
        hasLoaded = true
        _apiKey.value = OmdbSettingsStorage.loadApiKey().orEmpty()
    }

    /** Reload after a profile switch (the stored key is profile-scoped). */
    fun onProfileChanged() {
        hasLoaded = false
        _apiKey.value = ""
        ensureLoaded()
    }

    /** Drop the in-memory key on local account-data wipe. */
    fun clearLocalState() {
        hasLoaded = false
        _apiKey.value = ""
    }

    fun setApiKey(value: String) {
        ensureLoaded()
        val trimmed = value.trim()
        if (_apiKey.value == trimmed) return
        _apiKey.value = trimmed
        OmdbSettingsStorage.saveApiKey(trimmed)
        // Cached meta was enriched with/without OMDb ratings; refetch.
        MetaDetailsRepository.clear()
    }

    internal fun effectiveApiKey(): String {
        ensureLoaded()
        return _apiKey.value.trim()
    }
}
