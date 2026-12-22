package com.nuvio.app.features.library

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Coalesces whole-library persists off the caller thread.
 *
 * Encoding + writing the full payload synchronously on every mutation
 * (toggle/save/status-automation apply) hitched the UI thread in
 * proportion to library size. Callers now only hand over the snapshot;
 * a single writer on [scope] debounces bursts, keeps only the newest
 * snapshot per profile, encodes outside the lock ([prepare]), and
 * commits the actual storage write under the lock so profile deletion /
 * account wipe ([invalidate] / [invalidateAll]) can never be raced by a
 * pending write resurrecting the erased payload.
 */
internal class LibraryPersistCoalescer(
    private val scope: CoroutineScope,
    private val debounceMs: Long = 200L,
    private val prepare: (LibraryLocalSnapshot) -> () -> Unit,
) {
    private val lock = SynchronizedObject()
    private val pendingByProfile = mutableMapOf<Int, LibraryLocalSnapshot>()
    private val generationByProfile = mutableMapOf<Int, Long>()
    private var globalGeneration = 0L
    private var writerScheduled = false

    fun schedule(snapshot: LibraryLocalSnapshot) {
        val shouldLaunch = synchronized(lock) {
            val profileId = snapshot.token.profileId
            val existing = pendingByProfile[profileId]
            if (existing == null || snapshot.revision > existing.revision) {
                pendingByProfile[profileId] = snapshot
            }
            if (writerScheduled) {
                false
            } else {
                writerScheduled = true
                true
            }
        }
        if (shouldLaunch) {
            scope.launch { drain() }
        }
    }

    /** Drops pending writes for [profileId] and runs [removal] atomically vs. commits. */
    fun invalidate(profileId: Int, removal: () -> Unit) {
        synchronized(lock) {
            pendingByProfile.remove(profileId)
            generationByProfile[profileId] = (generationByProfile[profileId] ?: 0L) + 1L
            removal()
        }
    }

    /** Drops every pending write and runs [removal] atomically vs. commits. */
    fun invalidateAll(removal: () -> Unit) {
        synchronized(lock) {
            pendingByProfile.clear()
            globalGeneration += 1L
            removal()
        }
    }

    private suspend fun drain() {
        while (true) {
            delay(debounceMs)
            val batch = synchronized(lock) {
                if (pendingByProfile.isEmpty()) {
                    writerScheduled = false
                    return
                }
                val taken = pendingByProfile.values.map { snapshot ->
                    val profileId = snapshot.token.profileId
                    Taken(snapshot, globalGeneration, generationByProfile[profileId] ?: 0L)
                }
                pendingByProfile.clear()
                taken
            }
            batch.forEach { taken ->
                // A failed encode/write must not wedge the writer flag.
                runCatching {
                    val commit = prepare(taken.snapshot)
                    synchronized(lock) {
                        val profileId = taken.snapshot.token.profileId
                        val stillValid = taken.globalGeneration == globalGeneration &&
                            taken.profileGeneration == (generationByProfile[profileId] ?: 0L)
                        if (stillValid) commit()
                    }
                }
            }
        }
    }

    private data class Taken(
        val snapshot: LibraryLocalSnapshot,
        val globalGeneration: Long,
        val profileGeneration: Long,
    )
}
