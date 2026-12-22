package com.nuvio.app.features.tracking

import com.nuvio.app.core.concurrent.PlaybackWorkGate
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class TrackingRefreshGateOutcome {
    COALESCED,
    EXECUTED,
    FRESHNESS_SKIPPED,
}

internal class TrackingRefreshGate {
    private val mutex = Mutex()
    private val completionSequence = atomic(0L)
    private var lastCompletedProfileGeneration: Long? = null

    suspend fun runIfNeeded(
        profileGeneration: Long,
        shouldRun: () -> Boolean,
        intent: TrackingRefreshIntent = TrackingRefreshIntent.AUTOMATIC,
        block: suspend () -> Unit,
    ): TrackingRefreshGateOutcome {
        val observedSequence = completionSequence.value
        // Automatic and invalidated refreshes are nonessential during playback (performance
        // mode): a changed activity poll — or a scrobble-stop/ratings write invalidating its
        // snapshot on episode auto-advance — can re-pull a full snapshot and rebuild
        // projections in the next episode's buffering window, which is exactly the contention
        // low-end hardware cannot afford. Optimistic receipts already made local state
        // correct; the re-pull is reconciliation. Wait before taking the mutex so a
        // user-initiated refresh never queues behind a deferred one; freshness is re-checked
        // under the mutex after the wait, and a refresh that completed meanwhile coalesces
        // this one via the sequence check.
        if (intent != TrackingRefreshIntent.USER_INITIATED) {
            PlaybackWorkGate.awaitNonessentialWorkAllowed()
        }
        return mutex.withLock {
            if (
                completionSequence.value != observedSequence &&
                lastCompletedProfileGeneration == profileGeneration
            ) {
                return@withLock TrackingRefreshGateOutcome.COALESCED
            }
            if (!shouldRun()) return@withLock TrackingRefreshGateOutcome.FRESHNESS_SKIPPED

            try {
                block()
                TrackingRefreshGateOutcome.EXECUTED
            } finally {
                lastCompletedProfileGeneration = profileGeneration
                completionSequence.incrementAndGet()
            }
        }
    }
}
