package com.nuvio.app.features.addons

import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.network.untrustedUrlHost
import com.nuvio.app.core.sync.putSyncOriginClientId
import com.nuvio.app.features.profiles.ProfileRepository
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.rpc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

@Serializable
private data class AddonRow(
    val url: String,
    val name: String? = null,
    val enabled: Boolean = true,
    @SerialName("sort_order") val sortOrder: Int = 0,
)

@Serializable
private data class AddonPushItem(
    val url: String,
    val name: String = "",
    val enabled: Boolean = true,
    @SerialName("sort_order") val sortOrder: Int = 0,
)

private const val ADDON_PUSH_DEBOUNCE_MS = 500L

/** Manifests are small; anything bigger (e.g. a huge data: logo) is not cached. */
internal const val MAX_CACHED_MANIFEST_CHARS = 1024 * 1024

/**
 * Whole-cache bounds (Go 2): the per-entry cap alone let N installed addons
 * pin N MiB of payloads in memory and in the encrypted store. Entries beyond
 * the bounds are evicted eldest-first; the addon itself stays installed and
 * simply re-fetches its manifest.
 */
internal const val MAX_CACHED_MANIFESTS = 64
internal const val MAX_CACHED_MANIFEST_TOTAL_CHARS = 8 * 1024 * 1024

/** Cached manifests older than this are dropped instead of served offline. */
internal const val CACHED_MANIFEST_TTL_MS = 14L * 24 * 60 * 60 * 1000

private const val CACHED_MANIFEST_PREFIX = "\u0000nuvio-manifest-cache-v1:"

/** Stored cache value: save timestamp + payload, so TTL survives restarts. */
internal fun encodeCachedManifest(payload: String, savedAtMs: Long): String =
    "$CACHED_MANIFEST_PREFIX$savedAtMs\n$payload"

/**
 * Payload of a stored cache value, or null when expired/unparseable.
 * Legacy values (bare payload, written before timestamps existed) are kept
 * once and re-stamped on the next save, so an upgrade does not wipe the
 * offline cache. A future timestamp (clock skew) counts as fresh.
 */
internal fun decodeCachedManifest(stored: String, nowMs: Long): String? {
    if (!stored.startsWith(CACHED_MANIFEST_PREFIX)) return stored
    val rest = stored.removePrefix(CACHED_MANIFEST_PREFIX)
    val savedAtMs = rest.substringBefore('\n').toLongOrNull() ?: return null
    val payload = rest.substringAfter('\n', "")
    if (payload.isEmpty()) return null
    return payload.takeIf { nowMs - savedAtMs <= CACHED_MANIFEST_TTL_MS }
}

/** Evict eldest entries (insertion order) until count/total bounds hold. */
internal fun boundCachedManifestPayloads(payloads: MutableMap<String, String>) {
    var totalChars = payloads.values.sumOf { it.length }
    val iterator = payloads.entries.iterator()
    while (iterator.hasNext() &&
        (payloads.size > MAX_CACHED_MANIFESTS || totalChars > MAX_CACHED_MANIFEST_TOTAL_CHARS)
    ) {
        totalChars -= iterator.next().value.length
        iterator.remove()
    }
}

/** An empty server list must never wipe local addons (see pullFromServer). */
internal fun shouldPreserveLocalAddons(serverUrls: List<String>, localUrls: List<String>): Boolean =
    serverUrls.isEmpty() && localUrls.isNotEmpty()

/** Cap parallel manifest fetches so launch refresh doesn't saturate low-end hardware. */
private const val MAX_CONCURRENT_MANIFEST_REFRESHES = 3

internal fun shouldPushAddonsToServer(authState: AuthState): Boolean =
    authState is AuthState.Authenticated && !authState.isAnonymous

object AddonRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("AddonRepository")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _uiState = MutableStateFlow(AddonsUiState())
    val uiState: StateFlow<AddonsUiState> = _uiState.asStateFlow()

    private var initialized = false
    private var pulledFromServer = false
    private var currentProfileId: Int = 1

    /**
     * Identity an async addon operation was scheduled for. Profile index
     * alone is not identity: a same-index account switch, or a
     * clear/re-login cycle, must invalidate in-flight install/pull/push
     * work instead of persisting under the new identity (addons C1).
     * [stateLock] makes profile transitions atomic with install/pull
     * apply+persist; [pushJobsLock] only guards the job map.
     */
    private data class AddonIdentity(
        val profileId: Int,
        val generation: Long,
        val userId: String?,
    )

    private val stateLock = SynchronizedObject()
    private val pushJobsLock = SynchronizedObject()
    private var profileGeneration = 0L

    private fun currentIdentity(): AddonIdentity = AddonIdentity(
        profileId = currentProfileId,
        generation = profileGeneration,
        userId = (AuthRepository.state.value as? AuthState.Authenticated)?.userId,
    )

    private fun isCurrentIdentity(identity: AddonIdentity): Boolean =
        currentIdentity() == identity
    private val refreshSemaphore = Semaphore(MAX_CONCURRENT_MANIFEST_REFRESHES)
    // Guarded by manifestCacheLock: refresh jobs (Default) and caller
    // threads mutate these maps concurrently (addons-final2 S4).
    private val manifestCacheLock = SynchronizedObject()
    private val cachedManifestPayloads = mutableMapOf<String, String>()
    private val cachedManifestSavedAtMs = mutableMapOf<String, Long>()
    private var cachedManifestsProfileId: Int? = null
    private val pendingTrackingManifestPayloads = mutableMapOf<String, String>()
    private val activeRefreshJobs = AddonRefreshJobs()
    private val pushJobsByProfile = mutableMapOf<Int, Job>()

    fun initialize() {
        val effectiveProfileId = resolveEffectiveProfileId(ProfileRepository.activeProfileId)
        if (initialized) return
        initialized = true
        currentProfileId = effectiveProfileId
        log.d { "initialize() — loading local addons for profile $currentProfileId" }

        val storedUrls = dedupeManifestUrls(AddonStorage.loadInstalledAddonUrls(effectiveProfileId))
        val enabledByUrl = loadLocalEnabledStates()
        log.d { "initialize() — local addon count: ${storedUrls.size}" }
        if (storedUrls.isEmpty()) return

        val existingByUrl = _uiState.value.addons.associateBy(ManagedAddon::manifestUrl)
        _uiState.value = AddonsUiState(
            addons = storedUrls.map { manifestUrl ->
                existingByUrl[manifestUrl].toPendingAddon(
                    manifestUrl = manifestUrl,
                    enabled = enabledByUrl[manifestUrl],
                    cachedManifest = cachedManifest(manifestUrl),
                )
            },
        )

        storedUrls.forEach { manifestUrl ->
            val existing = existingByUrl[manifestUrl]
            val addon = _uiState.value.addons.firstOrNull { it.manifestUrl == manifestUrl }
            if (addon?.enabled == true && (existing == null || (addon.manifest == null && !addon.isRefreshing))) {
                refreshAddon(manifestUrl)
            }
        }
    }

    fun onProfileChanged(profileId: Int) {
        val effectiveProfileId = resolveEffectiveProfileId(profileId)
        synchronized(stateLock) {
            if (effectiveProfileId == currentProfileId && initialized) return
            activeRefreshJobs.cancelAll()
            currentProfileId = effectiveProfileId
            profileGeneration += 1L
            initialized = false
            pulledFromServer = false
            clearManifestCacheState()
            _uiState.value = AddonsUiState()
        }
    }

    fun clearLocalState() {
        synchronized(stateLock) {
            activeRefreshJobs.cancelAll()
            synchronized(pushJobsLock) {
                pushJobsByProfile.values.forEach(Job::cancel)
                pushJobsByProfile.clear()
            }
            currentProfileId = 1
            profileGeneration += 1L
            initialized = false
            pulledFromServer = false
            clearManifestCacheState()
            _uiState.value = AddonsUiState()
        }
    }

    /**
     * Erase one profile's stored addons (profile deletion), so a
     * recreated profile reusing the index does not inherit the deleted
     * profile's addon list (manifest URLs can embed config tokens).
     * Erases [profileId]'s own storage directly, bypassing the
     * usesPrimaryAddons effective-id resolution: deleting a secondary
     * profile must not touch the primary profile's addons. Call from
     * ProfileRepository.removeLocalProfileData.
     */
    fun removeProfile(profileId: Int) {
        synchronized(pushJobsLock) { pushJobsByProfile.remove(profileId) }?.cancel()
        runCatching { AddonStorage.saveInstalledAddonUrls(profileId, emptyList()) }
        runCatching { AddonStorage.saveAddonEnabledStates(profileId, emptyMap()) }
        runCatching { AddonStorage.saveCachedManifests(profileId, emptyMap()) }
        synchronized(stateLock) {
            if (currentProfileId == profileId) {
                activeRefreshJobs.cancelAll()
                profileGeneration += 1L
                initialized = false
                pulledFromServer = false
                clearManifestCacheState()
                _uiState.value = AddonsUiState()
            }
        }
    }

    suspend fun pullFromServer(
        profileId: Int,
        // SyncManager passes true so a failed pull is not recorded as
        // sync success/freshness (sync C4); other callers fire-and-forget.
        propagateFailure: Boolean = false,
    ) {
        val effectiveProfileId = resolveEffectiveProfileId(profileId)
        // A pull for an inactive profile must not hijack current state.
        if (effectiveProfileId != resolveEffectiveProfileId(ProfileRepository.activeProfileId)) {
            log.d { "pullFromServer() — skipping inactive profile $profileId" }
            return
        }
        val identity = synchronized(stateLock) {
            if (currentProfileId != effectiveProfileId) {
                activeRefreshJobs.cancelAll()
                currentProfileId = effectiveProfileId
                profileGeneration += 1L
                initialized = false
                pulledFromServer = false
                clearManifestCacheState()
                _uiState.value = AddonsUiState()
            }
            currentIdentity()
        }
        log.i { "pullFromServer() — profileId=$profileId, initialized=$initialized" }
        runCatching {
            val rows = SupabaseProvider.client.postgrest
                .from("addons")
                .select {
                    filter { eq("profile_id", effectiveProfileId) }
                    order("sort_order", Order.ASCENDING)
                }
                .decodeList<AddonRow>()

            // Profile switched while the request was in flight: applying
            // (and persisting/pushing) now would write this profile's
            // addons under the new profile (addons-final2 C1; mirrors
            // PluginRepository.pullFromServer).
            if (!isCurrentIdentity(identity)) return@runCatching

            val rowsByUrl = linkedMapOf<String, AddonRow>()
            rows.forEach { row ->
                val manifestUrl = ensureManifestSuffix(row.url)
                if (!rowsByUrl.containsKey(manifestUrl)) {
                    rowsByUrl[manifestUrl] = row.copy(url = manifestUrl)
                }
            }

            val urls = rowsByUrl.keys.toList()
            log.i { "pullFromServer() — server returned ${rows.size} addons" }
            urls.forEachIndexed { i, u -> log.d { "  server[$i]: host=${u.urlHostForLog()}" } }

            if (urls.isEmpty() && shouldPreserveLocalAddons(urls, dedupeManifestUrls(AddonStorage.loadInstalledAddonUrls(effectiveProfileId)))) {
                // An empty server list must never wipe local addons: a new
                // account, a never-synced profile, or a server-side reset all
                // look identical to "deleted everywhere", and local manifest
                // URLs may embed unrecoverable config tokens. Preserve local
                // addons and, on the first pull, migrate them to the server.
                val localUrls = dedupeManifestUrls(AddonStorage.loadInstalledAddonUrls(effectiveProfileId))
                if (localUrls.isNotEmpty()) {
                    log.w {
                        "pullFromServer() — server empty while local has ${localUrls.size} addons; " +
                            "preserving local addons"
                    }
                    val enabledByUrl = loadLocalEnabledStates()
                    val existingByUrl = _uiState.value.addons.associateBy(ManagedAddon::manifestUrl)
                    // Apply+persist atomically w.r.t. profile transitions.
                    val applied = synchronized(stateLock) {
                        if (!isCurrentIdentity(identity)) {
                            false
                        } else {
                            _uiState.value = AddonsUiState(
                                addons = localUrls.map { url ->
                                    existingByUrl[url].toPendingAddon(
                                        manifestUrl = url,
                                        enabled = enabledByUrl[url],
                                        cachedManifest = cachedManifest(url),
                                    )
                                },
                            )
                            persistLocked(identity)
                            true
                        }
                    }
                    if (!applied) return@runCatching
                    localUrls.forEach { url ->
                        val existing = existingByUrl[url]
                        val addon = _uiState.value.addons.firstOrNull { it.manifestUrl == url }
                        if (addon?.enabled == true && (existing == null || (addon.manifest == null && !addon.isRefreshing))) {
                            refreshAddon(url)
                        }
                    }
                    if (!pulledFromServer && isCurrentIdentity(identity) &&
                        shouldPushAddonsToServer(AuthRepository.state.value)) {
                        val addons = localUrls.mapIndexed { index, manifestUrl ->
                            AddonPushItem(
                                url = manifestUrl,
                                name = _uiState.value.addons
                                    .find { it.manifestUrl == manifestUrl }?.manifest?.name ?: "",
                                enabled = enabledByUrl[manifestUrl]
                                    ?: _uiState.value.addons.find { it.manifestUrl == manifestUrl }?.enabled
                                    ?: true,
                                sortOrder = index,
                            )
                        }
                        val params = buildJsonObject {
                            put("p_profile_id", effectiveProfileId)
                            put("p_addons", json.encodeToJsonElement(addons))
                            putSyncOriginClientId()
                        }
                        SupabaseProvider.client.postgrest.rpc("sync_push_addons", params)
                        log.i { "pullFromServer() — migrated ${addons.size} local addons to server" }
                    }
                    synchronized(stateLock) {
                        if (isCurrentIdentity(identity)) {
                            pulledFromServer = true
                            initialized = true
                        }
                    }
                    return@runCatching
                }
            }

            val existingByUrl = _uiState.value.addons.associateBy(ManagedAddon::manifestUrl)
            val applied = synchronized(stateLock) {
                if (!isCurrentIdentity(identity)) {
                    false
                } else {
                    _uiState.value = AddonsUiState(
                        addons = urls.map { url ->
                            val row = rowsByUrl[url]
                            existingByUrl[url].toPendingAddon(
                                manifestUrl = url,
                                userSetName = row?.name?.takeIf { it.isNotBlank() },
                                enabled = row?.enabled,
                                cachedManifest = cachedManifest(url),
                            )
                        },
                    )
                    persistLocked(identity)
                    pulledFromServer = true
                    initialized = true
                    true
                }
            }
            if (!applied) return@runCatching
            urls.forEach { url ->
                val existing = existingByUrl[url]
                val addon = _uiState.value.addons.firstOrNull { it.manifestUrl == url }
                if (addon?.enabled == true && (existing == null || (addon.manifest == null && !addon.isRefreshing))) {
                    refreshAddon(url)
                }
            }
            log.i { "pullFromServer() — applied ${urls.size} addons to state" }
        }.onFailure { e ->
            if (e is CancellationException) throw e
            log.e(e) { "pullFromServer() — FAILED" }
            if (propagateFailure) throw e
        }
    }

    suspend fun awaitManifestsLoaded() {
        if (_uiState.value.addons.isEmpty()) return
        uiState.first { state ->
            state.addons.isEmpty() ||
                state.addons.any { it.manifest != null } ||
                state.addons.none { it.isRefreshing }
        }
    }

    private val _pendingTrackingConsent = MutableStateFlow<AddonManifest?>(null)
    val pendingTrackingConsent: StateFlow<AddonManifest?> = _pendingTrackingConsent.asStateFlow()

    fun requestTrackingConsent(manifest: AddonManifest) {
        _pendingTrackingConsent.value = manifest
    }

    fun dismissTrackingConsent() {
        _pendingTrackingConsent.value = null
        pendingTrackingManifestPayloads.clear()
    }

    suspend fun installWithTrackingConsent(manifest: AddonManifest): AddAddonResult {
        _pendingTrackingConsent.value = null
        if (isUsingPrimaryAddonsFromSecondaryProfile()) {
            return AddAddonResult.Error(getString(Res.string.profile_primary_addons_required))
        }
        if (_uiState.value.addons.any { it.manifestUrl == manifest.transportUrl }) {
            return AddAddonResult.Error(getString(Res.string.addon_already_installed))
        }
        return installManifest(
            manifestUrl = manifest.transportUrl,
            manifest = manifest,
            manifestPayload = pendingTrackingManifestPayloads.remove(manifest.transportUrl),
            identityAtEntry = currentIdentity(),
        )
    }

    suspend fun addAddon(rawUrl: String): AddAddonResult {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) {
            return AddAddonResult.Error(getString(Res.string.profile_primary_addons_required))
        }
        val identityAtEntry = currentIdentity()
        log.i { "addAddon() — host=${rawUrl.urlHostForLog()}" }
        val manifestUrl = try {
            normalizeManifestUrl(rawUrl)
        } catch (error: IllegalArgumentException) {
            return AddAddonResult.Error(error.message ?: getString(Res.string.addon_invalid_url))
        }

        if (_uiState.value.addons.any { it.manifestUrl == manifestUrl }) {
            return AddAddonResult.Error(getString(Res.string.addon_already_installed))
        }

        val (manifest, payload) = try {
            withContext(Dispatchers.Default) {
                val payload = fetchAddonResponseText(manifestUrl)
                AddonManifestParser.parse(
                    manifestUrl = manifestUrl,
                    payload = payload,
                ) to payload
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            return AddAddonResult.Error(error.message ?: getString(Res.string.addon_load_manifest_failed))
        }

        // Profile switched mid-fetch: installing now would persist/push
        // under the new profile (addons-final2 C1).
        if (!isCurrentIdentity(identityAtEntry)) {
            return AddAddonResult.Error(getString(Res.string.addon_load_manifest_failed))
        }
        if (manifest.isTrackingAddon) {
            pendingTrackingManifestPayloads[manifest.transportUrl] = payload
            return AddAddonResult.TrackingConsentRequired(manifest)
        }
        return installManifest(manifestUrl, manifest, payload, identityAtEntry)
    }

    private suspend fun installManifest(
        manifestUrl: String,
        manifest: AddonManifest,
        manifestPayload: String? = null,
        identityAtEntry: AddonIdentity,
    ): AddAddonResult {
        // Identity check + duplicate re-check + append + persist are one
        // atomic unit w.r.t. profile transitions: checking identity and
        // then persisting via live currentProfileId let a switch in
        // between write under the new profile (addons C1).
        val outcome = synchronized(stateLock) {
            when {
                !isCurrentIdentity(identityAtEntry) -> 0
                _uiState.value.addons.any { it.manifestUrl == manifestUrl } -> 1
                else -> {
                    _uiState.update { current ->
                        current.copy(
                            addons = current.addons + ManagedAddon(
                                manifestUrl = manifestUrl,
                                manifest = manifest,
                                isRefreshing = false,
                                errorMessage = null,
                            ),
                        )
                    }
                    persistLocked(identityAtEntry)
                    2
                }
            }
        }
        when (outcome) {
            0 -> return AddAddonResult.Error(getString(Res.string.addon_load_manifest_failed))
            1 -> return AddAddonResult.Error(getString(Res.string.addon_already_installed))
        }
        manifestPayload?.let { updateManifestCache(manifestUrl, it) }
        pushToServer()
        return AddAddonResult.Success(manifest)
    }

    fun removeAddon(manifestUrl: String) {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) return
        log.i { "removeAddon() — host=${manifestUrl.urlHostForLog()}" }
        var changed = false
        _uiState.update { current ->
            val updatedAddons = current.addons.filterNot { it.manifestUrl == manifestUrl }
            changed = updatedAddons.size != current.addons.size
            if (changed) current.copy(addons = updatedAddons) else current
        }
        if (!changed) return
        persist()
        pushToServer()
    }

    fun moveAddon(fromIndex: Int, toIndex: Int): Boolean {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) return false
        var changed = false
        _uiState.update { current ->
            val addons = current.addons
            if (
                fromIndex !in addons.indices ||
                toIndex !in addons.indices ||
                fromIndex == toIndex
            ) {
                return@update current
            }

            val reordered = addons.toMutableList()
            val movingAddon = reordered.removeAt(fromIndex)
            reordered.add(toIndex, movingAddon)
            changed = true
            current.copy(addons = reordered)
        }
        if (!changed) return false
        persist()
        pushToServer()
        return true
    }

    fun setAddonEnabled(manifestUrl: String, enabled: Boolean) {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) return
        var shouldRefresh = false
        var changed = false
        _uiState.update { current ->
            current.copy(
                addons = current.addons.map { addon ->
                    if (addon.manifestUrl != manifestUrl || addon.enabled == enabled) {
                        addon
                    } else {
                        changed = true
                        // Refresh on enable even with a cached manifest: it may be stale.
                        shouldRefresh = enabled && !addon.isRefreshing
                        addon.copy(enabled = enabled)
                    }
                },
            )
        }
        if (!changed) return
        persist()
        pushToServer()
        if (shouldRefresh) {
            refreshAddon(manifestUrl)
        }
    }

    fun refreshAll() {
        _uiState.value.addons.filter { it.enabled }.distinctBy { it.manifestUrl }.forEach { addon ->
            refreshAddon(
                manifestUrl = addon.manifestUrl,
                forceRefresh = true,
            )
        }
    }

    fun refreshAddon(
        manifestUrl: String,
        forceRefresh: Boolean = false,
    ) {
        val identity = currentIdentity()
        val refreshJob = scope.launch(start = CoroutineStart.LAZY) {
            val context = currentCoroutineContext()
            val job = context.job
            markRefreshing(manifestUrl, job)
            val result = runCatching {
                refreshSemaphore.withPermit {
                    val payload = fetchAddonResponseText(
                        url = manifestUrl,
                        forceRefresh = forceRefresh,
                    )
                    AddonManifestParser.parse(
                        manifestUrl = manifestUrl,
                        payload = payload,
                    ) to payload
                }
            }

            context.ensureActive()
            result.getOrNull()?.let { (_, payload) ->
                if (isCurrentIdentity(identity)) updateManifestCache(manifestUrl, payload)
            }
            _uiState.update { current ->
                if (!isCurrentIdentity(identity)) return@update current
                if (!activeRefreshJobs.isCurrent(manifestUrl, job)) return@update current
                current.copy(
                    addons = current.addons.map { addon ->
                        if (addon.manifestUrl != manifestUrl) {
                            addon
                        } else {
                            result.fold(
                                onSuccess = { (manifest, _) ->
                                    addon.copy(
                                        manifest = manifest,
                                        isRefreshing = false,
                                        errorMessage = null,
                                    )
                                },
                                onFailure = { error ->
                                    // Keep the last-good (possibly cached) manifest
                                    // usable offline instead of flagging an error.
                                    addon.copy(
                                        isRefreshing = false,
                                        errorMessage = if (addon.manifest == null) {
                                            error.message ?: getString(Res.string.addon_load_manifest_failed)
                                        } else {
                                            null
                                        },
                                    )
                                },
                            )
                        }
                    },
                )
            }
        }
        activeRefreshJobs.start(manifestUrl, refreshJob)
    }

    private fun pushToServer() {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) return
        if (!shouldPushAddonsToServer(AuthRepository.state.value)) {
            log.d { "pushToServer() — skipped: registered authenticated session required" }
            return
        }
        // Initial-pull gate: pushing the whole local list before the first
        // pull for this identity would overwrite the server list with a
        // possibly stale/empty local one (addons C1). The pull's
        // empty-server migration covers the never-synced case.
        if (!pulledFromServer) {
            log.d { "pushToServer() — skipped: initial pull not completed" }
            return
        }
        val identity = currentIdentity()
        val profileId = identity.profileId
        val addons = _uiState.value.addons
            .distinctBy { it.manifestUrl }
            .mapIndexed { index, addon ->
                AddonPushItem(
                    url = addon.manifestUrl,
                    name = addon.userSetName?.takeIf { it.isNotBlank() } ?: addon.manifest?.name ?: "",
                    enabled = addon.enabled,
                    sortOrder = index,
                )
            }
        synchronized(pushJobsLock) { pushJobsByProfile[profileId] }?.cancel()
        var pushJob: Job? = null
        pushJob = scope.launch {
            try {
                delay(ADDON_PUSH_DEBOUNCE_MS)
                // Same identity, not just any registered session: an
                // account switch inside the debounce must not receive
                // this snapshot.
                if (!shouldPushAddonsToServer(AuthRepository.state.value) ||
                    !isCurrentIdentity(identity)
                ) {
                    log.d { "pushToServer() — cancelled: identity changed" }
                    return@launch
                }
                log.d { "pushToServer() — profileId=$profileId, pushing ${addons.size} addons" }
                val params = buildJsonObject {
                    put("p_profile_id", profileId)
                    put("p_addons", json.encodeToJsonElement(addons))
                    putSyncOriginClientId()
                }
                SupabaseProvider.client.postgrest.rpc("sync_push_addons", params)
                log.d { "pushToServer() — success" }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                log.e(error) { "pushToServer() — FAILED" }
            } finally {
                synchronized(pushJobsLock) {
                    if (pushJobsByProfile[profileId] === pushJob) {
                        pushJobsByProfile.remove(profileId)
                    }
                }
            }
        }
        synchronized(pushJobsLock) { pushJobsByProfile[profileId] = pushJob }
    }

    private fun markRefreshing(manifestUrl: String, job: Job) {
        _uiState.update { current ->
            if (!activeRefreshJobs.isCurrent(manifestUrl, job)) return@update current
            current.copy(
                addons = current.addons.map { addon ->
                    if (addon.manifestUrl == manifestUrl) {
                        addon.copy(
                            // A cached/last-good manifest is already usable;
                            // background refresh shouldn't look like loading.
                            isRefreshing = addon.manifest == null,
                            errorMessage = null,
                        )
                    } else {
                        addon
                    }
                },
            )
        }
    }

    private fun persist() {
        synchronized(stateLock) { persistLocked(currentIdentity()) }
    }

    /**
     * Caller must hold [stateLock]. Writes under [identity]'s profile —
     * never live currentProfileId paired with a snapshot taken under a
     * different identity.
     */
    private fun persistLocked(identity: AddonIdentity) {
        if (!isCurrentIdentity(identity)) return
        val addons = _uiState.value.addons
        AddonStorage.saveInstalledAddonUrls(
            identity.profileId,
            dedupeManifestUrls(addons.map { it.manifestUrl }),
        )
        AddonStorage.saveAddonEnabledStates(
            identity.profileId,
            addons.associate { it.manifestUrl to it.enabled },
        )
        pruneManifestCache(addons.mapTo(mutableSetOf()) { it.manifestUrl })
    }

    private fun clearManifestCacheState() {
        synchronized(manifestCacheLock) {
            cachedManifestPayloads.clear()
            cachedManifestSavedAtMs.clear()
            cachedManifestsProfileId = null
            pendingTrackingManifestPayloads.clear()
        }
    }

    /** Caller must hold [manifestCacheLock]. */
    private fun ensureManifestCacheLoadedLocked() {
        if (cachedManifestsProfileId == currentProfileId) return
        cachedManifestPayloads.clear()
        cachedManifestSavedAtMs.clear()
        val nowMs = kotlin.time.Clock.System.now().toEpochMilliseconds()
        AddonStorage.loadCachedManifests(currentProfileId).forEach { (url, stored) ->
            val payload = decodeCachedManifest(stored, nowMs) ?: return@forEach
            if (payload.length <= MAX_CACHED_MANIFEST_CHARS) {
                val manifestUrl = ensureManifestSuffix(url)
                cachedManifestPayloads[manifestUrl] = payload
                // Legacy entries get stamped now; timestamped ones keep
                // their age so TTL is measured from the original save.
                cachedManifestSavedAtMs[manifestUrl] =
                    stored.removePrefix(CACHED_MANIFEST_PREFIX)
                        .substringBefore('\n').toLongOrNull()
                        ?.takeIf { stored.startsWith(CACHED_MANIFEST_PREFIX) }
                        ?: nowMs
            }
        }
        boundCachedManifestPayloads(cachedManifestPayloads)
        cachedManifestSavedAtMs.keys.retainAll(cachedManifestPayloads.keys)
        cachedManifestsProfileId = currentProfileId
    }

    /** Caller must hold [manifestCacheLock]. */
    private fun saveManifestCacheLocked() {
        boundCachedManifestPayloads(cachedManifestPayloads)
        cachedManifestSavedAtMs.keys.retainAll(cachedManifestPayloads.keys)
        val nowMs = kotlin.time.Clock.System.now().toEpochMilliseconds()
        AddonStorage.saveCachedManifests(
            currentProfileId,
            cachedManifestPayloads.mapValues { (url, payload) ->
                encodeCachedManifest(payload, cachedManifestSavedAtMs[url] ?: nowMs)
            },
        )
    }

    private fun cachedManifest(manifestUrl: String): AddonManifest? {
        val payload = synchronized(manifestCacheLock) {
            ensureManifestCacheLoadedLocked()
            cachedManifestPayloads[manifestUrl]
        } ?: return null
        return runCatching { AddonManifestParser.parse(manifestUrl, payload) }.getOrNull()
    }

    private fun updateManifestCache(manifestUrl: String, payload: String) {
        if (payload.length > MAX_CACHED_MANIFEST_CHARS) return
        synchronized(manifestCacheLock) {
            ensureManifestCacheLoadedLocked()
            if (cachedManifestPayloads[manifestUrl] == payload) return
            // Re-insert so eviction order is least-recently-updated first.
            cachedManifestPayloads.remove(manifestUrl)
            cachedManifestPayloads[manifestUrl] = payload
            cachedManifestSavedAtMs[manifestUrl] =
                kotlin.time.Clock.System.now().toEpochMilliseconds()
            val installed = _uiState.value.addons.mapTo(mutableSetOf()) { it.manifestUrl }
            installed += manifestUrl
            cachedManifestPayloads.keys.retainAll(installed)
            saveManifestCacheLocked()
        }
    }

    private fun pruneManifestCache(installedUrls: Set<String>) {
        synchronized(manifestCacheLock) {
            ensureManifestCacheLoadedLocked()
            if (cachedManifestPayloads.keys.none { it !in installedUrls }) return
            cachedManifestPayloads.keys.retainAll(installedUrls)
            saveManifestCacheLocked()
        }
    }

    private fun loadLocalEnabledStates(): Map<String, Boolean> =
        AddonStorage.loadAddonEnabledStates(currentProfileId)
            .mapKeys { (url, _) -> ensureManifestSuffix(url) }

    private fun resolveEffectiveProfileId(profileId: Int): Int {
        val active = ProfileRepository.state.value.activeProfile
        return if (active != null && active.profileIndex != 1 && active.usesPrimaryAddons) 1 else profileId
    }

    private fun isUsingPrimaryAddonsFromSecondaryProfile(): Boolean {
        val active = ProfileRepository.state.value.activeProfile
        return active != null && active.profileIndex != 1 && active.usesPrimaryAddons
    }
}

internal class AddonRefreshJobs {
    private val active = MutableStateFlow<Map<String, Job>>(emptyMap())

    fun start(manifestUrl: String, job: Job) {
        val previous = active.getAndUpdate { jobs ->
            if (manifestUrl in jobs) jobs else jobs + (manifestUrl to job)
        }
        if (manifestUrl in previous) {
            job.cancel()
            return
        }

        job.invokeOnCompletion {
            active.update { jobs -> if (jobs[manifestUrl] === job) jobs - manifestUrl else jobs }
        }
        job.start()
    }

    fun isCurrent(manifestUrl: String, job: Job): Boolean = active.value[manifestUrl] === job

    fun cancelAll() {
        val previous = active.getAndUpdate { emptyMap() }
        previous.values.forEach(Job::cancel)
    }
}

private fun ManagedAddon?.toPendingAddon(
    manifestUrl: String,
    userSetName: String? = null,
    enabled: Boolean? = null,
    cachedManifest: AddonManifest? = null,
): ManagedAddon =
    when {
        this == null -> ManagedAddon(
            manifestUrl = manifestUrl,
            manifest = cachedManifest,
            isRefreshing = (enabled ?: true) && cachedManifest == null,
            userSetName = userSetName,
            enabled = enabled ?: true,
        )
        manifest != null -> copy(
            manifestUrl = manifestUrl,
            isRefreshing = false,
            userSetName = userSetName ?: this.userSetName,
            enabled = enabled ?: this.enabled,
        )
        isRefreshing -> copy(
            manifestUrl = manifestUrl,
            manifest = manifest ?: cachedManifest,
            isRefreshing = manifest == null && cachedManifest == null,
            userSetName = userSetName ?: this.userSetName,
            enabled = enabled ?: this.enabled,
        )
        else -> copy(
            manifestUrl = manifestUrl,
            manifest = cachedManifest,
            isRefreshing = (enabled ?: this.enabled) && cachedManifest == null,
            errorMessage = null,
            userSetName = userSetName ?: this.userSetName,
            enabled = enabled ?: this.enabled,
        )
    }

private fun dedupeManifestUrls(urls: List<String>): List<String> =
    urls.map(::ensureManifestSuffix).distinct()

private fun ensureManifestSuffix(url: String): String {
    val path = url.substringBefore("?").trimEnd('/')
    val query = url.substringAfter("?", "")
    val withSuffix = if (path.endsWith("/manifest.json")) path else "$path/manifest.json"
    val manifestUrl = if (query.isEmpty()) withSuffix else "$withSuffix?$query"
    return manifestUrl.encodeUnsafeHttpUrlCharacters()
}

internal fun normalizeManifestUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    require(trimmed.isNotEmpty()) { runBlocking { getString(Res.string.addons_error_enter_url) } }

    // Scheme match is case-insensitive (addons-final2 C3): "HTTPS://…" or
    // "Stremio://…" previously became "https://HTTPS://…/manifest.json".
    val normalizedScheme = when {
        trimmed.startsWith("https://", ignoreCase = true) ->
            "https://" + trimmed.substring("https://".length)
        trimmed.startsWith("http://", ignoreCase = true) ->
            "http://" + trimmed.substring("http://".length)
        trimmed.startsWith("stremio://", ignoreCase = true) ->
            "https://" + trimmed.substring("stremio://".length)
        else -> "https://$trimmed"
    }

    // Host plausibility, mirroring the plugin-repository check: a bare word
    // ("foo") otherwise becomes https://foo/manifest.json and hangs on DNS.
    // A single-label LAN host stays allowed when an explicit port is given
    // (http://myserver:7000), as does localhost / an IP literal.
    val host = untrustedUrlHost(normalizedScheme)
    val authority = normalizedScheme.substringAfter("://")
        .substringBefore('/').substringBefore('?').substringBefore('#')
    val hasExplicitPort = authority.substringAfterLast('@')
        .removePrefix("[").substringAfter(']', authority.substringAfterLast('@'))
        .contains(':')
    require(
        host != null && (host.contains('.') || host.contains(':') ||
            host == "localhost" || hasExplicitPort),
    ) { runBlocking { getString(Res.string.addon_invalid_url) } }

    val withoutFragment = normalizedScheme.substringBefore("#")
    val query = withoutFragment.substringAfter("?", "")
    val path = withoutFragment.substringBefore("?").trimEnd('/')
    val manifestPath = if (path.endsWith("/manifest.json", ignoreCase = true)) {
        path
    } else {
        "$path/manifest.json"
    }

    val manifestUrl = if (query.isEmpty()) manifestPath else "$manifestPath?$query"
    return manifestUrl.encodeUnsafeHttpUrlCharacters()
}

/**
 * Host only, for logs: addon manifest/resource URLs routinely embed the
 * user's addon configuration (including debrid API keys) in the path, so
 * neither the path nor the query may be logged.
 */
private fun String.urlHostForLog(): String =
    substringAfter("://", this).substringBefore('/').substringBefore('?')
        .substringBefore('#').substringAfterLast('@').ifBlank { "<unknown>" }
