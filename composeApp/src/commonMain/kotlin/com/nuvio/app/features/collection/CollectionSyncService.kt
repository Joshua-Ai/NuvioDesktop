package com.nuvio.app.features.collection

import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.sync.putSyncOriginClientId
import com.nuvio.app.features.profiles.ProfileRepository
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlin.concurrent.Volatile
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object CollectionSyncService {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("CollectionSyncService")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private const val PUSH_DEBOUNCE_MS = 1500L

    @Volatile
    var isSyncingFromRemote: Boolean = false

    private var pushJob: Job? = null
    private var observeJob: Job? = null

    // (userId, profileId) pairs whose initial pull has completed. A push
    // before that could overwrite the account blob with a near-empty
    // local state that simply had not pulled yet.
    private val initialPullDone = mutableSetOf<Pair<String, Int>>()

    fun startObserving() {
        if (observeJob?.isActive == true) return
        observeLocalChangesAndPush()
    }

    /** Cancel pending pushes/pulls on sign-out/account switch. */
    fun cancelAccountWork() {
        pushJob?.cancel()
        pushJob = null
        synchronized(initialPullDone) { initialPullDone.clear() }
        isSyncingFromRemote = false
    }

    private fun authenticatedUserId(): String? {
        val authState = AuthRepository.state.value
        return if (authState is AuthState.Authenticated && !authState.isAnonymous) {
            authState.userId
        } else {
            null
        }
    }

    private fun identityCurrent(userId: String, stamp: CollectionStateStamp): Boolean =
        authenticatedUserId() == userId &&
            ProfileRepository.activeProfileId == stamp.profileId &&
            CollectionRepository.currentStamp().generation == stamp.generation

    suspend fun pullFromServer(profileId: Int) {
        val userId = authenticatedUserId() ?: return
        if (ProfileRepository.activeProfileId != profileId) return
        val stamp = CollectionRepository.currentStamp()
        if (stamp.profileId != profileId) return
        try {
            val params = buildJsonObject {
                put("p_profile_id", profileId)
            }
            val result = SupabaseProvider.client.postgrest.rpc("sync_pull_collections", params)
            if (!identityCurrent(userId, stamp)) return
            val blob = result.decodeList<SupabaseCollectionBlob>().firstOrNull()

            if (blob == null || blob.collectionsJson == JsonNull) {
                // No remote blob is not an empty remote: seed it from
                // local state instead of wiping local (anonymous ->
                // sign-in) or leaving local edits unuploaded forever.
                log.i { "pullFromServer — no remote collections found" }
                markInitialPullDone(userId, profileId)
                val snapshot = CollectionRepository.snapshot()
                if (snapshot.dirty || CollectionRepository.collections.value.isNotEmpty()) {
                    pushSnapshot(userId, snapshot)
                }
                return
            }
            if (blob.profileId != profileId) {
                log.w { "pullFromServer — blob profile ${blob.profileId} != $profileId, ignoring" }
                return
            }

            val remoteJson = blob.collectionsJson.toString()
            val snapshot = CollectionRepository.snapshot()
            if (!identityCurrent(userId, stamp)) return
            markInitialPullDone(userId, profileId)

            if (remoteJson == snapshot.json) {
                CollectionRepository.markPushed(snapshot.stamp)
                log.d { "pullFromServer — remote matches local, no update needed" }
                return
            }

            if (snapshot.dirty) {
                // Unsynced local edits (offline edit, failed push, close
                // inside the debounce) must not be silently destroyed by
                // a pull. Push them; the next pull reconciles.
                log.i { "pullFromServer — local edits pending, pushing instead of applying remote" }
                pushSnapshot(userId, snapshot)
                return
            }

            val remoteCollections = runCatching {
                json.decodeFromString<List<Collection>>(remoteJson)
            }.getOrNull()
            if (remoteCollections == null) {
                log.w { "pullFromServer — failed to parse remote collections JSON" }
                return
            }
            if (remoteCollections.size > MAX_COLLECTIONS) {
                log.w { "pullFromServer — remote has ${remoteCollections.size} collections, refusing" }
                return
            }
            if (!identityCurrent(userId, stamp)) return
            isSyncingFromRemote = true
            try {
                val applied = CollectionRepository.applyFromRemote(
                    collections = remoteCollections,
                    rawJson = blob.collectionsJson,
                    expectedStamp = stamp,
                )
                if (applied) {
                    log.i { "pullFromServer — applied ${remoteCollections.size} collections from remote" }
                } else {
                    // An edit landed during the pull; push it rather
                    // than letting its debounced push re-push remote.
                    log.i { "pullFromServer — apply refused (dirty/stale), pushing local" }
                    pushSnapshot(userId, CollectionRepository.snapshot())
                }
            } finally {
                isSyncingFromRemote = false
            }
        } catch (e: CancellationException) {
            isSyncingFromRemote = false
            throw e
        } catch (e: Exception) {
            isSyncingFromRemote = false
            log.e(e) { "pullFromServer — FAILED" }
        }
    }

    fun triggerPush() {
        val userId = authenticatedUserId() ?: return
        val stamp = CollectionRepository.currentStamp()
        pushJob?.cancel()
        pushJob = scope.launch {
            delay(500)
            if (isSyncingFromRemote) return@launch
            if (!identityCurrent(userId, stamp)) return@launch
            pushSnapshot(userId, CollectionRepository.snapshot())
        }
    }

    private fun markInitialPullDone(userId: String, profileId: Int) {
        synchronized(initialPullDone) { initialPullDone.add(userId to profileId) }
    }

    private fun initialPullDone(userId: String, profileId: Int): Boolean =
        synchronized(initialPullDone) { (userId to profileId) in initialPullDone }

    private suspend fun pushSnapshot(userId: String, snapshot: CollectionSnapshot) {
        try {
            if (!identityCurrent(userId, snapshot.stamp)) return
            // Parse failure must abort the push: falling back to [] here
            // would wipe the remote blob.
            val jsonElement = json.parseToJsonElement(snapshot.json)
            if (!identityCurrent(userId, snapshot.stamp)) return
            val params = buildJsonObject {
                put("p_profile_id", snapshot.stamp.profileId)
                put("p_collections_json", jsonElement)
                putSyncOriginClientId()
            }
            SupabaseProvider.client.postgrest.rpc("sync_push_collections", params)
            CollectionRepository.markPushed(snapshot.stamp)
            markInitialPullDone(userId, snapshot.stamp.profileId)
            log.d { "pushToRemote — success" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Dirty flag stays set; the next pull/foreground retries by
            // pushing instead of applying remote over the edit.
            log.e(e) { "pushToRemote — FAILED (dirty flag retained)" }
        }
    }

    @OptIn(FlowPreview::class)
    private fun observeLocalChangesAndPush() {
        observeJob = scope.launch {
            CollectionRepository.localChangeEvents
                .debounce(PUSH_DEBOUNCE_MS)
                .collect { stamp ->
                    // The stamp was captured at edit time: an edit in
                    // profile A followed by a switch to B inside the
                    // debounce must not push B's state (or A's under B).
                    val userId = authenticatedUserId() ?: return@collect
                    if (isSyncingFromRemote) return@collect
                    if (!identityCurrent(userId, stamp)) return@collect
                    if (!initialPullDone(userId, stamp.profileId)) {
                        // Reconcile first; pull pushes dirty local state.
                        pullFromServer(stamp.profileId)
                        return@collect
                    }
                    pushSnapshot(userId, CollectionRepository.snapshot())
                }
        }
    }
}
