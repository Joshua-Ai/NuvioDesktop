package com.nuvio.app.features.usenet

import co.touchlab.kermit.Logger
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class UsenetUiState(
    val profileId: Int = 0,
    val sources: UsenetSourceConfiguration = UsenetSourceConfiguration(),
    val engine: UsenetConfiguration = UsenetConfiguration(),
    val loaded: Boolean = false,
    /** The stored sources could not be read, for example after the device keystore was reset. */
    val error: Boolean = false,
)

/**
 * The active profile's Usenet sources and the device's engine settings. Sources hold provider
 * passwords and indexer keys: they stay on the device, encrypted, and are never synced.
 */
object UsenetRepository {
    private val log = Logger.withTag("UsenetRepository")
    private val _uiState = MutableStateFlow(UsenetUiState())
    val uiState: StateFlow<UsenetUiState> = _uiState.asStateFlow()

    /** Whether this build and platform can play Usenet at all. */
    val isSupported: Boolean
        get() = AppFeaturePolicy.usenetEnabled && UsenetPlatform.isSupported

    private var hasLoaded = false

    fun ensureLoaded() {
        if (hasLoaded || !isSupported) return
        load()
    }

    fun onProfileChanged() {
        if (!isSupported) return
        // The previous profile's prepared session holds its provider
        // credentials in the engine; reuse is keyed by profile, but the
        // credentials themselves must not stay live until expiry (U3).
        runCatching { UsenetPlatform.onSourcesChanged() }
        load()
    }

    /** After an account reset: every profile's sources and the search state are gone. */
    fun clearLocalState() {
        hasLoaded = false
        // Not gated on isSupported: stored sources must go even on a build
        // where the engine is unavailable (debrid-final2 D1 residual).
        runCatching { UsenetPlatform.clearAll() }
        _uiState.value = UsenetUiState()
    }

    /** A deleted profile's sources and credentials are removed from this device. */
    fun removeProfile(profileId: Int) {
        runCatching { UsenetPlatform.removeProfile(profileId) }
        if (_uiState.value.profileId == profileId) load()
    }

    fun onAppForegrounded() {
        if (isSupported) UsenetPlatform.onAppForegrounded()
    }

    fun onAppBackgrounded() {
        if (isSupported) UsenetPlatform.onAppBackgrounded()
    }

    /** The active profile's sources, loaded if needed; empty where Usenet is unsupported. */
    fun sources(): UsenetSourceConfiguration {
        ensureLoaded()
        val state = _uiState.value
        return if (state.profileId == ProfileRepository.activeProfileId) state.sources else UsenetSourceConfiguration()
    }

    fun engineSettings(): UsenetConfiguration {
        ensureLoaded()
        return _uiState.value.engine
    }

    /**
     * Applies [change] to the active profile's sources and stores the result. Failure carries the
     * validation message, which names no credential.
     */
    fun updateSources(change: (UsenetSourceConfiguration) -> UsenetSourceConfiguration): Result<UsenetSourceConfiguration> {
        ensureLoaded()
        val current = _uiState.value
        if (!current.loaded || current.profileId != ProfileRepository.activeProfileId) {
            return Result.failure(IllegalStateException("Usenet sources are not loaded"))
        }
        val updated = change(current.sources).normalized()
        return runCatching {
            UsenetPlatform.saveSources(current.profileId, updated)
            _uiState.value = current.copy(sources = updated, error = false)
            // Removing/rotating/disabling a provider or indexer, or
            // switching Usenet off, invalidates live state built on the old
            // credentials: prefetched/prepared session and season cache
            // (U3). Pure presentation edits (sort, filters, templates)
            // keep the prepared session.
            if (updated.enabled != current.sources.enabled ||
                updated.providers != current.sources.providers ||
                updated.indexers != current.sources.indexers
            ) {
                UsenetPlatform.onSourcesChanged()
                // Edited/removed/disabled indexers lose their caps/cooldown
                // entry now, not at retention expiry (U3).
                val stale = staleIndexers(current.sources.indexers, updated.indexers)
                if (stale.isNotEmpty()) UsenetPlatform.invalidateIndexers(stale)
            }
            updated
        }
    }

    fun updateEngineSettings(change: (UsenetConfiguration) -> UsenetConfiguration) {
        ensureLoaded()
        val updated = change(_uiState.value.engine).sanitized()
        runCatching { UsenetPlatform.saveEngineSettings(updated) }
            .onSuccess { _uiState.value = _uiState.value.copy(engine = updated) }
            .onFailure { log.w { "Could not save Usenet engine settings: ${it::class.simpleName}" } }
    }

    private fun load() {
        hasLoaded = true
        val profileId = ProfileRepository.activeProfileId
        val engine = runCatching { UsenetPlatform.loadEngineSettings() }.getOrDefault(UsenetConfiguration())
        _uiState.value = runCatching { UsenetPlatform.loadSources(profileId) }.fold(
            onSuccess = { UsenetUiState(profileId, it, engine, loaded = true) },
            onFailure = {
                // Never overwrite stored credentials that could not be read.
                log.w { "Could not read Usenet sources: ${it::class.simpleName}" }
                UsenetUiState(profileId, engine = engine, error = true)
            },
        )
    }
}

/**
 * Indexers whose credential-bearing identity (endpoint or key) is gone from
 * [updated], or that were disabled: their stored caps/cooldown state must
 * be invalidated. A rename/reprioritise keeps the entry.
 */
internal fun staleIndexers(
    previous: List<UsenetIndexer>,
    updated: List<UsenetIndexer>,
): List<UsenetIndexer> = previous.filter { old ->
    updated.none { new ->
        new.enabled && new.apiUrl == old.apiUrl && new.apiPath == old.apiPath && new.apiKey == old.apiKey
    }
}
