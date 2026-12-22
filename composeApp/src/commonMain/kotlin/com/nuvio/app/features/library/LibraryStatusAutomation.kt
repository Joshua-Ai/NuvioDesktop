package com.nuvio.app.features.library

import co.touchlab.kermit.Logger
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@OptIn(FlowPreview::class)
internal object LibraryStatusAutomation {
    private const val DEBOUNCE_MS = 1_500L

    private val log = Logger.withTag("LibraryStatusAutomation")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val startLock = SynchronizedObject()
    private var started = false
    // Collect-loop only (single collector): preserves the old
    // distinctUntilChanged on (token, changes) emissions.
    private var lastAppliedEmission: Pair<LibraryProfileToken, List<LibraryStatusChange>>? = null

    fun ensureStarted() {
        // Called from LibraryRepository.ensureLoaded(), which can race across threads.
        val shouldStart = synchronized(startLock) {
            if (started) {
                false
            } else {
                started = true
                true
            }
        }
        if (!shouldStart) return
        scope.launch {
            combine(
                LibraryRepository.localSnapshots.filter { snapshot -> snapshot.hasLoaded },
                WatchProgressRepository.uiState.map { state -> state.entries }.distinctUntilChanged(),
                WatchedRepository.uiState.map { state -> state.items }.distinctUntilChanged(),
                WatchedRepository.fullyWatchedSeriesKeys,
                ::StatusInputs,
            )
                .debounce(DEBOUNCE_MS)
                .collect { inputs ->
                    // Go 2: gate the computation itself, not only the apply.
                    // The rules scan (groupBy over all progress + watched,
                    // scan of all library items) previously re-ran on every
                    // progress emission spaced past the debounce during
                    // perf-mode playback; only persist/publish was deferred.
                    // Token re-validation at apply (in setStatuses) keeps a
                    // profile switch during the wait safe.
                    while (PlaybackWorkGate.shouldDeferNonessentialWork) delay(2_000L)
                    val token = inputs.library.token
                    val changes = LibraryStatusRules.changes(
                        items = inputs.library.items,
                        progress = inputs.progress,
                        watched = inputs.watched,
                        fullyWatchedSeriesKeys = inputs.fullyWatchedSeriesKeys,
                    )
                    if (changes.isEmpty()) return@collect
                    val emission = token to changes
                    if (emission == lastAppliedEmission) return@collect
                    lastAppliedEmission = emission
                    try {
                        LibraryRepository.applyAutomaticStatusChanges(token, changes)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        log.w(error) { "Failed to update library statuses for profile ${token.profileId}" }
                    }
                }
        }
    }

    private data class StatusInputs(
        val library: LibraryLocalSnapshot,
        val progress: List<WatchProgressEntry>,
        val watched: List<WatchedItem>,
        val fullyWatchedSeriesKeys: Set<String>,
    )
}
