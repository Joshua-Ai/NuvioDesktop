package com.nuvio.app.core.sync

import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.servers.RefusedServerTypes
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.servers.ServerSyncSnapshot
import com.nuvio.app.features.servers.SyncedServer
import com.nuvio.app.features.servers.mergeSyncedServers
import com.nuvio.app.features.servers.toSyncPayload
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.TimeSource

private const val MEDIA_SERVER_PUSH_DEBOUNCE_MS = 500L
private const val MAX_MEDIA_SERVER_PUSH_ATTEMPTS = 3

/**
 * Credentials never sync: server tokens and user names stay on this
 * device, and address userinfo (`user:pass@host`) is stripped. The server
 * list itself (name/address/libraries) still syncs; a device receiving a
 * server without a local token must re-authenticate it locally.
 */
internal fun scrubSyncedServerForSync(server: SyncedServer): SyncedServer = server.copy(
    token = "",
    userName = "",
    address = stripSyncUrlUserinfo(server.address),
)

/** Restores this device's token/user name onto a pulled server by key. */
internal fun restoreLocalServerCredentials(
    remote: List<SyncedServer>,
    local: List<SyncedServer>,
): List<SyncedServer> {
    val localByKey = local.associateBy { it.key }
    return remote.map { server ->
        val localServer = localByKey[server.key]
        server.copy(
            token = localServer?.token.orEmpty(),
            userName = localServer?.userName.orEmpty(),
            address = stripSyncUrlUserinfo(server.address),
        )
    }
}

@Serializable
private data class SupabaseMediaServers(
    @SerialName("servers_json") val servers: List<SyncedServer> = emptyList(),
)

object MediaServerSync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("MediaServerSync")
    private val syncMutex = Mutex()
    private var observeJob: Job? = null
    private val clockStart = TimeSource.Monotonic.markNow()
    private val refusedTypes = RefusedServerTypes { clockStart.elapsedNow().inWholeMilliseconds }

    @OptIn(FlowPreview::class)
    fun startObserving() {
        if (observeJob?.isActive == true) return
        observeJob = scope.launch {
            ServerRepository.localChanges
                .debounce(MEDIA_SERVER_PUSH_DEBOUNCE_MS)
                .collect { profileId ->
                    // Nonessential behind the player (performance mode);
                    // bounded retry so an offline edit is not stranded
                    // until the next unrelated server change.
                    PlaybackWorkGate.awaitNonessentialWorkAllowed()
                    var attempt = 0
                    while (true) {
                        try {
                            syncMutex.withLock { sync(profileId, pushOnly = true) }
                            break
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Throwable) {
                            AuthRepository.signOutIfSessionInvalid(error, "Media server push")
                            log.e(error) { "Failed to push media servers for profile $profileId" }
                            attempt += 1
                            if (attempt >= MAX_MEDIA_SERVER_PUSH_ATTEMPTS ||
                                currentScope(profileId) == null
                            ) {
                                break
                            }
                            delay(15_000L * attempt)
                            PlaybackWorkGate.awaitNonessentialWorkAllowed()
                        }
                    }
                }
        }
    }

    fun clearAccountState() {
        observeJob?.cancel()
        observeJob = null
    }

    suspend fun syncFromRemote(profileId: Int): Boolean = syncMutex.withLock {
        try {
            sync(profileId, pushOnly = false)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            AuthRepository.signOutIfSessionInvalid(error, "Media server sync")
            log.e(error) { "Media server sync failed for profile $profileId" }
            throw error
        }
    }

    private suspend fun sync(profileId: Int, pushOnly: Boolean): Boolean {
        val scopeAtStart = currentScope(profileId) ?: return false
        val local = ServerRepository.syncSnapshot(profileId) ?: return false
        if (currentScope(profileId) != scopeAtStart) return false
        if (local.syncedKeys != null && (pushOnly || local.pendingPush)) {
            if (local.pendingPush) push(local, scopeAtStart)
            return false
        }
        val remote = pull(profileId)
        if (currentScope(profileId) != scopeAtStart) return false
        if (remote == null) {
            if (local.servers.isNotEmpty() || local.pendingPush) push(local, scopeAtStart)
            return false
        }
        if (remote.isEmpty() && local.servers.isNotEmpty()) {
            // Empty remote is indistinguishable from an RLS fault; never
            // let it delete every local server (and its credentials).
            // Keep local and re-seed upward, like addons/collections.
            push(local, scopeAtStart)
            return false
        }
        val restored = restoreLocalServerCredentials(remote, local.servers)
        val merged = mergeSyncedServers(local.servers, restored, local.syncedKeys)
        val remoteKeys = remote.mapTo(mutableSetOf()) { it.key }
        if (currentScope(profileId) != scopeAtStart) return false
        if (!ServerRepository.applySync(local, merged, remoteKeys)) return false
        if (merged.any { it.key !in remoteKeys && !refusedTypes.isRefused(it.providerId) }) {
            ServerRepository.syncSnapshot(profileId)?.let { push(it, scopeAtStart) }
        }
        log.d { "Synchronized ${merged.size} media servers for profile $profileId" }
        return merged != local.servers
    }

    private suspend fun pull(profileId: Int): List<SyncedServer>? {
        val params = buildJsonObject { put("p_profile_id", profileId) }
        return SupabaseProvider.client.postgrest
            .rpc("sync_pull_media_servers", params)
            .decodeList<SupabaseMediaServers>()
            .firstOrNull()
            ?.servers
    }

    private suspend fun push(snapshot: ServerSyncSnapshot, scopeAtStart: ProfileSyncScope) {
        check(currentScope(snapshot.profileId) == scopeAtStart) {
            "Media server sync identity changed before push"
        }
        val uploaded = refusedTypes.upload(snapshot) { allowed ->
            check(currentScope(allowed.profileId) == scopeAtStart) {
                "Media server sync identity changed before push"
            }
            SupabaseProvider.client.postgrest.rpc(
                function = "sync_push_media_servers",
                parameters = buildJsonObject {
                    put("p_profile_id", allowed.profileId)
                    put(
                        "p_servers",
                        allowed.servers.map(::scrubSyncedServerForSync).toSyncPayload(),
                    )
                    putSyncOriginClientId()
                },
            )
        }
        if (currentScope(snapshot.profileId) != scopeAtStart) return
        ServerRepository.markPushed(uploaded)
        if (uploaded.servers.size < snapshot.servers.size) {
            log.i { "Backend refused ${snapshot.servers.size - uploaded.servers.size} media servers; keeping them on this device" }
        }
        log.d { "Pushed ${uploaded.servers.size} media servers for profile ${uploaded.profileId}" }
    }

    private fun currentScope(profileId: Int): ProfileSyncScope? {
        val state = AuthRepository.state.value as? AuthState.Authenticated ?: return null
        if (state.isAnonymous || ProfileRepository.activeProfileId != profileId) return null
        return ProfileSyncScope(state.userId, profileId)
    }
}
