package com.nuvio.app.features.cloud

import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.features.debrid.DebridProviderCapability
import com.nuvio.app.features.debrid.DebridProviders
import com.nuvio.app.features.debrid.DebridServiceCredential
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.supports
import com.nuvio.app.features.profiles.MAX_PROFILES
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.cloud_library_load_failed_generic
import nuvio.composeapp.generated.resources.cloud_library_playback_disabled
import nuvio.composeapp.generated.resources.cloud_library_provider_unavailable
import nuvio.composeapp.generated.resources.cloud_library_stale_warning
import org.jetbrains.compose.resources.getString

internal class CloudLibraryStore(
    private val credentialsProvider: suspend () -> List<DebridServiceCredential>,
    private val providerApis: List<CloudLibraryProviderApi>,
) {
    suspend fun refresh(
        reusableItems: (providerId: String) -> List<CloudLibraryItem>? = { null },
    ): CloudLibraryUiState {
        // Resolved here: the fold lambdas below are not suspend.
        val loadFailedMessage = getString(Res.string.cloud_library_load_failed_generic)
        val credentials = credentialsProvider()
            .filter { credential -> credential.provider.supports(DebridProviderCapability.CloudLibrary) }

        // Providers refresh in parallel: one slow WebDAV crawl must not
        // block Torbox/Premiumize state updates.
        val providerStates = coroutineScope {
            credentials.map { credential ->
                async {
                    reusableItems(credential.provider.id)?.let { items ->
                        return@async CloudLibraryProviderState(provider = credential.provider, items = items)
                    }
                    val api = providerApis.firstOrNull { it.handles(credential.provider.id) }
                    if (api == null) {
                        return@async CloudLibraryProviderState(
                            provider = credential.provider,
                            errorMessage = getString(
                                Res.string.cloud_library_provider_unavailable,
                                credential.provider.displayName,
                            ),
                        )
                    }

                    api.listItemsResult(credential)
                        .fold(
                            onSuccess = { result ->
                                CloudLibraryProviderState(
                                    provider = credential.provider,
                                    // Partial result: warningMessage is
                                    // rendered alongside the items,
                                    // persisted in the cache, and keeps
                                    // saveCache from marking it fresh.
                                    // Blank warning would be invisible in
                                    // the UI yet still block fresh reuse.
                                    warningMessage = result.warningMessage?.takeIf { it.isNotBlank() },
                                    items = result.items,
                                )
                            },
                            onFailure = { error ->
                                // Log the detail; show/persist only a
                                // generic message. Raw exception text
                                // was user-facing and, via warning
                                // demotion, persisted in the cache.
                                InAppLogger.warn(
                                    "CloudLibrary",
                                    "Provider ${credential.provider.id} refresh failed: " +
                                        InAppLogger.throwableSummary(error),
                                )
                                CloudLibraryProviderState(
                                    provider = credential.provider,
                                    errorMessage = loadFailedMessage,
                                )
                            },
                        )
                }
            }.awaitAll()
        }

        return CloudLibraryUiState(
            isLoaded = true,
            isRefreshing = false,
            providers = providerStates,
        )
    }

    suspend fun resolvePlayback(
        item: CloudLibraryItem,
        file: CloudLibraryFile,
    ): CloudLibraryPlaybackResult {
        if (!file.playable) return CloudLibraryPlaybackResult.NotPlayable
        val credential = credentialsProvider()
            .firstOrNull { credential -> credential.provider.id == item.providerId }
            ?: return CloudLibraryPlaybackResult.MissingCredentials
        val api = providerApis.firstOrNull { it.handles(item.providerId) }
            ?: return CloudLibraryPlaybackResult.Failed()
        // Never shortcut WebDAV: the remembered URL carries no
        // Authorization header, so the second play would 401 (and the
        // URL must be re-checked against the configured origin).
        // Remembered debrid URLs also expire, so only reuse ones we
        // resolved within the TTL. Provider-supplied URLs
        // (resolvedAtMs == 0, e.g. from a listing) have unknown age and
        // may already be expired, so they go through the provider API
        // again instead of failing playback until the next refresh;
        // the fresh result is then remembered with a timestamp.
        if (!isWebDavProviderId(item.providerId)) {
            val resolvedAt = file.playbackUrlResolvedAtMs
            val fresh = resolvedAt > 0L &&
                Clock.System.now().toEpochMilliseconds() - resolvedAt in 0 until RememberedPlaybackUrlTtlMs
            if (fresh) {
                file.playbackUrl?.takeIf { it.isNotBlank() }?.let { url ->
                    return CloudLibraryPlaybackResult.Success(
                        url = url,
                        filename = file.name.takeIf { it.isNotBlank() },
                        videoSizeBytes = file.sizeBytes,
                    )
                }
            }
        }
        return api.resolvePlayback(
            apiKey = credential.apiKey,
            item = item,
            file = file,
        )
    }
}

private const val WebDavCacheMaxAgeMs = 12L * 60L * 60L * 1000L
private const val RememberedPlaybackUrlTtlMs = 60L * 60L * 1000L

object CloudLibraryRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = CloudLibraryStore(
        credentialsProvider = {
            DebridSettingsRepository.ensureLoaded()
            DebridProviders.configuredServices(DebridSettingsRepository.snapshot()) + WebDavRepository.credentials()
        },
        providerApis = CloudLibraryProviderApis.all(),
    )
    private val _uiState = MutableStateFlow(CloudLibraryUiState())
    private var loadedConnectionKeys: List<CloudConnectionKey> = emptyList()
    private var restoredConnectionKeys: List<CloudConnectionKey> = emptyList()
    private var providerSavedAt: Map<String, Long> = emptyMap()
    // Only the newest refresh may publish/save: a slow crawl for old
    // credentials (or the previous profile) must not overwrite newer state
    // or write its items into the now-active profile's cache file.
    private var refreshGeneration = 0
    private var refreshJob: Job? = null
    private var refreshJobKeys: List<CloudConnectionKey>? = null
    val uiState = _uiState.asStateFlow()

    fun ensureLoaded() {
        DebridSettingsRepository.ensureLoaded()
        if (!DebridSettingsRepository.snapshot().cloudLibraryEnabled) {
            refreshGeneration++
            refreshJob?.cancel()
            refreshJob = null
            refreshJobKeys = null
            loadedConnectionKeys = emptyList()
            restoredConnectionKeys = emptyList()
            _uiState.value = CloudLibraryUiState(isLoaded = true, isEnabled = false)
            return
        }
        val connectedKeys = connectedCloudConnectionKeys()
        val current = _uiState.value
        if (current.isRefreshing && refreshJobKeys == connectedKeys) return
        if (!current.isLoaded || connectedKeys != loadedConnectionKeys) {
            // Restore the on-disk cache synchronously (bounded) so a caller
            // that reads uiState immediately after ensureLoaded() — notably
            // CloudStreamSource.group() on a streams request, when the cloud
            // library screen was never opened — sees the last known items
            // instead of an empty library. The network refresh still runs
            // async below and replaces them.
            if (connectedKeys != restoredConnectionKeys) {
                restoreCachedStateSync(connectedKeys)
            }
            refreshInternal(cachedKeys = connectedKeys)
        }
    }

    /**
     * Lazy-load for suspend callers (e.g. a streams request that can wait):
     * triggers [ensureLoaded] and waits, bounded by [timeoutMs], until items
     * are available (cache restore counts) or the load settles. Returns the
     * latest state either way; never blocks longer than the timeout, so a
     * slow WebDAV crawl cannot hold up stream search indefinitely.
     */
    suspend fun ensureLoadedAndAwait(timeoutMs: Long = DefaultAwaitTimeoutMs): CloudLibraryUiState {
        ensureLoaded()
        val settled = { state: CloudLibraryUiState ->
            !state.isEnabled || state.items.isNotEmpty() || (state.isLoaded && !state.isRefreshing)
        }
        if (settled(_uiState.value)) return _uiState.value
        withTimeoutOrNull(timeoutMs.coerceAtLeast(0L)) {
            _uiState.first(settled)
        }
        return _uiState.value
    }

    private const val DefaultAwaitTimeoutMs = 8_000L
    private const val SyncRestoreMaxPayloadChars = 2_000_000
    private const val PerformanceSyncRestoreMaxPayloadChars = 1_000_000

    fun refresh() {
        refreshInternal(cachedKeys = null)
    }

    private fun refreshInternal(cachedKeys: List<CloudConnectionKey>?) {
        DebridSettingsRepository.ensureLoaded()
        if (!DebridSettingsRepository.snapshot().cloudLibraryEnabled) {
            refreshGeneration++
            refreshJob?.cancel()
            refreshJob = null
            refreshJobKeys = null
            loadedConnectionKeys = emptyList()
            restoredConnectionKeys = emptyList()
            _uiState.value = CloudLibraryUiState(isLoaded = true, isEnabled = false)
            return
        }
        val keys = cachedKeys ?: connectedCloudConnectionKeys()
        // Join an in-flight refresh for the same connections instead of
        // racing a second crawl; different keys (new/removed connection,
        // profile switch) supersede it.
        if (refreshJob?.isActive == true && refreshJobKeys == keys && cachedKeys != null) return
        val generation = ++refreshGeneration
        refreshJob?.cancel()
        val profileId = ProfileRepository.activeProfileId
        refreshJobKeys = keys
        // Different connections than the ones on screen (profile switch,
        // removed server) and no cache restored for them: clear rather than
        // show the previous profile's/connection's items while refreshing.
        val clearStaleProviders = keys != loadedConnectionKeys && keys != restoredConnectionKeys
        _uiState.update { current ->
            current.copy(
                isEnabled = true,
                isRefreshing = true,
                providers = if (clearStaleProviders) {
                    emptyList()
                } else {
                    // warningMessage intentionally survives: `previous`
                    // is captured from this state inside the refresh job,
                    // and a partial crawl must stay excluded from
                    // fresh-cache reuse until a complete crawl replaces it.
                    current.providers.map { it.copy(isLoading = true, errorMessage = null) }
                },
            )
        }
        refreshJob = scope.launch {
            try {
                val reuseFresh = cachedKeys != null
                if (cachedKeys != null && cachedKeys != restoredConnectionKeys) {
                    restoreCachedState(cachedKeys, profileId)
                }
                if (generation != refreshGeneration) return@launch
                val previous = _uiState.value
                val now = Clock.System.now().toEpochMilliseconds()
                val reused = mutableSetOf<String>()
                val reusedLock = SynchronizedObject()
                val refreshed = store.refresh { providerId ->
                    if (!reuseFresh || !isWebDavProviderId(providerId)) return@refresh null
                    val savedAt = providerSavedAt[providerId] ?: return@refresh null
                    if (now - savedAt !in 0 until WebDavCacheMaxAgeMs) return@refresh null
                    // Partial (warning) results are reused within the
                    // TTL too, banner included: excluding them forced
                    // over-cap libraries to re-crawl on every cold
                    // start with no user remedy. Manual refresh
                    // (cachedKeys == null) still re-crawls. Hard
                    // errors are never reused as fresh.
                    previous.providers.firstOrNull {
                            it.providerId == providerId && it.errorMessage == null
                        }
                        ?.items
                        ?.also { synchronized(reusedLock) { reused += providerId } }
                }.keepingItemsOnFailure(previous, getString(Res.string.cloud_library_stale_warning))
                // Drop results for superseded credentials/profile: publishing
                // them would leak the previous profile's library and
                // saveCache would write it under the new profile's key.
                if (generation != refreshGeneration || ProfileRepository.activeProfileId != profileId) {
                    return@launch
                }
                loadedConnectionKeys = keys
                _uiState.value = refreshed
                saveCache(refreshed, now, reused)
            } catch (error: CancellationException) {
                throw error
            } finally {
                if (generation == refreshGeneration) {
                    refreshJob = null
                    refreshJobKeys = null
                }
            }
        }
    }

    suspend fun findPlaybackTargetForProgress(
        contentId: String,
        videoId: String,
    ): CloudLibraryPlaybackTarget? =
        when (val result = findPlaybackTargetForProgressResult(contentId = contentId, videoId = videoId)) {
            is CloudLibraryPlaybackTargetLookupResult.Found -> result.target
            CloudLibraryPlaybackTargetLookupResult.Disabled,
            is CloudLibraryPlaybackTargetLookupResult.NotConnected,
            CloudLibraryPlaybackTargetLookupResult.NotFound,
            -> null
        }

    suspend fun findPlaybackTargetForProgressResult(
        contentId: String,
        videoId: String,
    ): CloudLibraryPlaybackTargetLookupResult {
        DebridSettingsRepository.ensureLoaded()
        if (!DebridSettingsRepository.snapshot().cloudLibraryEnabled) {
            // Same teardown as ensureLoaded's disabled branch: bump the
            // generation and cancel the in-flight refresh, or it can
            // republish enabled state after this returns Disabled.
            refreshGeneration++
            refreshJob?.cancel()
            refreshJob = null
            refreshJobKeys = null
            loadedConnectionKeys = emptyList()
            restoredConnectionKeys = emptyList()
            _uiState.value = CloudLibraryUiState(isLoaded = true, isEnabled = false)
            return CloudLibraryPlaybackTargetLookupResult.Disabled
        }

        val providerId = cloudLibraryProviderId(contentId)
            .ifBlank { cloudLibraryProviderId(videoId) }
        val connectedCredentials = connectedCloudCredentials()
        if (connectedCredentials.isEmpty()) {
            return CloudLibraryPlaybackTargetLookupResult.NotConnected(
                providerName = providerId.takeIf { it.isNotBlank() }?.let(DebridProviders::displayName),
            )
        }
        if (
            providerId.isNotBlank() &&
            connectedCredentials.none { credential -> credential.provider.id.equals(providerId, ignoreCase = true) }
        ) {
            return CloudLibraryPlaybackTargetLookupResult.NotConnected(
                providerName = DebridProviders.displayName(providerId),
            )
        }

        val connectedKeys = connectedCloudConnectionKeys()
        if (connectedKeys != loadedConnectionKeys && connectedKeys != restoredConnectionKeys) {
            restoreCachedState(connectedKeys)
        }

        _uiState.value.findPlaybackTargetForProgress(
            contentId = contentId,
            videoId = videoId,
        )?.let { target -> return CloudLibraryPlaybackTargetLookupResult.Found(target) }

        val refreshed = refreshNow()
        val refreshedTarget = refreshed.findPlaybackTargetForProgress(
            contentId = contentId,
            videoId = videoId,
        )
        return if (refreshedTarget != null) {
            CloudLibraryPlaybackTargetLookupResult.Found(refreshedTarget)
        } else {
            CloudLibraryPlaybackTargetLookupResult.NotFound
        }
    }

    suspend fun resolvePlayback(
        item: CloudLibraryItem,
        file: CloudLibraryFile,
    ): CloudLibraryPlaybackResult {
        DebridSettingsRepository.ensureLoaded()
        if (!DebridSettingsRepository.snapshot().cloudLibraryEnabled) {
            return CloudLibraryPlaybackResult.Failed(getString(Res.string.cloud_library_playback_disabled))
        }
        val result = store.resolvePlayback(item, file)
        if (result is CloudLibraryPlaybackResult.Success &&
            result.headers.isEmpty() &&
            !isWebDavProviderId(item.providerId)
        ) {
            // Header-dependent URLs (WebDAV Basic auth) are never
            // remembered: the shortcut path has no headers to send.
            rememberResolvedPlaybackUrl(item = item, file = file, url = result.url)
        }
        return result
    }

    private fun rememberResolvedPlaybackUrl(
        item: CloudLibraryItem,
        file: CloudLibraryFile,
        url: String,
    ) {
        if (url.isBlank()) return
        _uiState.update { current ->
            current.withResolvedPlaybackUrl(
                item = item,
                file = file,
                url = url,
            )
        }
    }

    /**
     * Account-wipe hook: clears in-memory cloud state and every cloud
     * file in AppFileCache (items, title metadata incl. manual
     * fix-match, view mode), which lives in the OS cache directory and
     * is NOT deleted by wiping the app-data directory. The account
     * cleaner must call this (or AppFileCache.clear()).
     */
    /**
     * Profile-switch hook: drop the previous profile's in-memory items and
     * cancel its refresh immediately (not on next ensureLoaded), so they
     * are never visible under the new profile. On-disk cache is
     * profile-scoped and kept for when the user switches back.
     */
    /**
     * Profile-deletion hook: delete that profile's cached cloud items,
     * title metadata (incl. manual fix-match overrides) and view mode,
     * so a recreated profile reusing the index inherits none of them.
     * (Non-active WebDAV/debrid credentials remain a documented residual
     * in ProfileRepository.removeLocalProfileData.)
     */
    fun removeProfile(profileId: Int) {
        CloudLibraryCacheStore.clear(profileId)
        CloudMetadataRepository.removeProfile(profileId)
        CloudLibraryViewSettings.removeProfile(profileId)
        // Erase that profile's WebDAV credentials even when it is not
        // the active profile (ProfileRepository only erases active-
        // profile storages; this hook runs for any deleted index).
        WebDavRepository.removeProfile(profileId)
    }

    fun onProfileChanged() {
        refreshGeneration++
        refreshJob?.cancel()
        refreshJob = null
        refreshJobKeys = null
        loadedConnectionKeys = emptyList()
        restoredConnectionKeys = emptyList()
        providerSavedAt = emptyMap()
        _uiState.value = CloudLibraryUiState()
        CloudStreamSource.clearLocalState()
        // Cancel the old profile's metadata lookups and clear its
        // in-flight keys so they cannot block the new profile's.
        CloudMetadataRepository.onProfileChanged()
    }

    fun clearLocalState() {
        refreshGeneration++
        refreshJob?.cancel()
        refreshJob = null
        refreshJobKeys = null
        loadedConnectionKeys = emptyList()
        restoredConnectionKeys = emptyList()
        providerSavedAt = emptyMap()
        _uiState.value = CloudLibraryUiState(isLoaded = true, isEnabled = false)
        (1..MAX_PROFILES).forEach { CloudLibraryCacheStore.clear(it) }
        CloudMetadataRepository.clearLocalState()
        CloudLibraryViewSettings.clearLocalState()
        CloudStreamSource.clearLocalState()
        // Account wipe: stored WebDAV credentials for every profile go
        // too, not just the in-memory copy.
        WebDavRepository.deleteAllProfiles()
    }

    private fun connectedCloudCredentials(): List<DebridServiceCredential> =
        DebridSettingsRepository.snapshot()
            .takeIf { settings -> settings.cloudLibraryEnabled }
            ?.let { settings -> DebridProviders.configuredServices(settings) + WebDavRepository.credentials() }
            .orEmpty()
            .filter { credential -> credential.provider.supports(DebridProviderCapability.CloudLibrary) }

    private fun connectedCloudConnectionKeys(): List<CloudConnectionKey> =
        connectedCloudCredentials().map { credential ->
            CloudConnectionKey(
                providerId = credential.provider.id,
                apiKeyHash = CloudHash.sha256Hex("cloud-cache-v1\n${credential.apiKey}"),
            )
        }.sortedBy { it.providerId }

    private suspend fun refreshNow(): CloudLibraryUiState {
        // Supersede any in-flight refresh instead of racing it; its
        // generation check already prevents it publishing, but leaving
        // it running wastes a crawl on low-end hardware.
        refreshJob?.cancel()
        refreshJob = null
        refreshJobKeys = null
        _uiState.update { current ->
            current.copy(
                isEnabled = true,
                isRefreshing = true,
                providers = current.providers.map { it.copy(isLoading = true, errorMessage = null) },
            )
        }
        val profileId = ProfileRepository.activeProfileId
        val generation = ++refreshGeneration
        val keys = connectedCloudConnectionKeys()
        val previous = _uiState.value
        val refreshed = store.refresh().keepingItemsOnFailure(previous, getString(Res.string.cloud_library_stale_warning))
        if (generation == refreshGeneration && ProfileRepository.activeProfileId == profileId) {
            loadedConnectionKeys = keys
            _uiState.value = refreshed
            saveCache(refreshed, Clock.System.now().toEpochMilliseconds(), emptySet())
            return refreshed
        }
        // Superseded (newer refresh / profile switch / disable) while
        // loading: callers must not act on the stale result.
        return _uiState.value
    }

    private fun saveCache(state: CloudLibraryUiState, now: Long, reused: Set<String>) {
        providerSavedAt = state.providers.associate { provider ->
            val id = provider.providerId
            // Warning (partial) providers also stamp now: they are
            // reused with their banner for the TTL instead of
            // re-crawling every cold start. Hard errors keep the old
            // stamp so the next launch retries.
            id to if (id in reused) providerSavedAt[id] ?: now else if (provider.errorMessage == null) now else providerSavedAt[id] ?: 0L
        }
        CloudLibraryCacheStore.save(loadedConnectionKeys.cacheSignature(), state.providers, providerSavedAt)
    }

    private suspend fun restoreCachedState(
        keys: List<CloudConnectionKey>,
        profileId: Int = ProfileRepository.activeProfileId,
    ) {
        if (keys.isEmpty()) return
        val webDavProviders = WebDavRepository.credentials().associate { it.provider.id to it.provider }
        val cached = withContext(Dispatchers.Default) {
            CloudLibraryCacheStore.load(keys.cacheSignature(), providerLookup = { providerId -> webDavProviders[providerId] })
        } ?: return
        applyCachedState(keys, profileId, cached)
    }

    /** Bounded synchronous restore; see [ensureLoaded]. */
    private fun restoreCachedStateSync(keys: List<CloudConnectionKey>) {
        if (keys.isEmpty()) return
        val profileId = ProfileRepository.activeProfileId
        val webDavProviders = WebDavRepository.credentials().associate { it.provider.id to it.provider }
        val cached = CloudLibraryCacheStore.load(
            signature = keys.cacheSignature(),
            providerLookup = { providerId -> webDavProviders[providerId] },
            maxPayloadChars = if (PerformanceSettingsRepository.isEnabled) {
                PerformanceSyncRestoreMaxPayloadChars
            } else {
                SyncRestoreMaxPayloadChars
            },
        ) ?: return
        applyCachedState(keys, profileId, cached)
    }

    private fun applyCachedState(
        keys: List<CloudConnectionKey>,
        profileId: Int,
        cached: CachedCloudLibrary,
    ) {
        if (ProfileRepository.activeProfileId != profileId) return
        if (connectedCloudConnectionKeys() != keys) return
        providerSavedAt = cached.savedAtEpochMs
        restoredConnectionKeys = keys
        _uiState.update { current ->
            current.copy(
                isLoaded = true,
                isEnabled = true,
                providers = cached.providers.map { providerState ->
                    providerState.copy(isLoading = current.isRefreshing)
                },
            )
        }
    }

    private fun List<CloudConnectionKey>.cacheSignature(): List<String> =
        map { key -> "${key.providerId}:${key.apiKeyHash}" }

    private data class CloudConnectionKey(
        val providerId: String,
        val apiKeyHash: String,
    )
}

internal fun CloudLibraryUiState.keepingItemsOnFailure(
    previous: CloudLibraryUiState,
    // Localized by the (suspend) caller; this stays a pure function
    // and the warning is persisted, so no raw error text here.
    staleWarning: String,
): CloudLibraryUiState =
    copy(
        providers = providers.map { providerState ->
            if (providerState.errorMessage.isNullOrBlank() || providerState.items.isNotEmpty()) {
                return@map providerState
            }
            val previousItems = previous.providers
                .firstOrNull { it.providerId == providerState.providerId }
                ?.items
                .orEmpty()
            if (previousItems.isEmpty()) {
                providerState
            } else {
                // Kept items + a hard error would be invisible (the UI
                // renders errors only for empty providers): demote to a
                // warning so the stale-library state is surfaced and the
                // provider is excluded from fresh-cache reuse.
                providerState.copy(
                    items = previousItems,
                    errorMessage = null,
                    warningMessage = providerState.warningMessage?.takeIf { it.isNotBlank() }
                        ?: staleWarning,
                )
            }
        },
    )

internal fun CloudLibraryUiState.findPlaybackTargetForProgress(
    contentId: String,
    videoId: String,
): CloudLibraryPlaybackTarget? {
    val normalizedContentId = contentId.trim()
    val normalizedVideoId = videoId.trim()
    if (normalizedContentId.isBlank()) return null

    val matchingItems = items.filter { item -> item.stableKey == normalizedContentId }
    if (matchingItems.isEmpty()) return null

    for (item in matchingItems) {
        val exactFile = item.playableFiles.firstOrNull { file ->
            item.playbackVideoId(file) == normalizedVideoId
        }
        if (exactFile != null) {
            return CloudLibraryPlaybackTarget(item = item, file = exactFile)
        }
    }

    val singleItem = matchingItems.singleOrNull() ?: return null
    val singleFile = singleItem.playableFiles.singleOrNull() ?: return null
    return CloudLibraryPlaybackTarget(item = singleItem, file = singleFile)
}

internal fun CloudLibraryUiState.withResolvedPlaybackUrl(
    item: CloudLibraryItem,
    file: CloudLibraryFile,
    url: String,
    resolvedAtMs: Long = Clock.System.now().toEpochMilliseconds(),
): CloudLibraryUiState {
    val normalizedUrl = url.trim().takeIf { it.isNotBlank() } ?: return this
    val targetItemKey = item.stableKey
    val targetFileKey = file.stableKey
    var didUpdate = false
    val updatedProviders = providers.map { providerState ->
        if (providerState.providerId != item.providerId) return@map providerState
        val updatedItems = providerState.items.map { candidateItem ->
            if (candidateItem.stableKey != targetItemKey) return@map candidateItem
            val updatedFiles = candidateItem.files.map { candidateFile ->
                if (candidateFile.stableKey != targetFileKey) {
                    candidateFile
                } else {
                    didUpdate = true
                    candidateFile.copy(playbackUrl = normalizedUrl, playbackUrlResolvedAtMs = resolvedAtMs)
                }
            }
            candidateItem.copy(files = updatedFiles)
        }
        providerState.copy(items = updatedItems)
    }
    return if (didUpdate) {
        copy(providers = updatedProviders)
    } else {
        this
    }
}
