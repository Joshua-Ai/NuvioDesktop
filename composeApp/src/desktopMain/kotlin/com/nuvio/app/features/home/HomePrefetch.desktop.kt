package com.nuvio.app.features.home

import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.LocalPlatformPrefetchScheduler
import androidx.compose.ui.platform.PlatformPrefetchRequest
import androidx.compose.ui.platform.PlatformPrefetchRequestScope
import androidx.compose.ui.platform.PlatformPrefetchScheduler
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.core.ui.LocalListCacheWindow
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

private const val PrefetchBudgetNanos = 4_000_000L
private const val PrefetchBudgetNanosPerformanceMode = 2_000_000L
private const val MaxDeferredFrames = 24

// Budget for the forced attempt after MaxDeferredFrames deferrals. A
// request that keeps returning "more work" under the per-frame budget
// (first composition of a row on a loaded low-end machine) must still
// complete eventually; dropping it left the row unprefetched until some
// unrelated layout pass happened to schedule it again.
private const val ForcedPrefetchBudgetNanos = 100_000_000L
private val HomeCacheWindow = LazyLayoutCacheWindow(ahead = 360.dp, behind = 100.dp, isNonScrollCachingEnabled = true)

// Performance mode / playback: composing the next row ahead starts its
// image loads too, so the window (and per-frame budget) halves on Go 2
// and shrinks further behind the player. Visible rows are unaffected.
private val HomeCacheWindowPerformanceMode =
    LazyLayoutCacheWindow(ahead = 180.dp, behind = 50.dp, isNonScrollCachingEnabled = true)
private val HomeCacheWindowPlayback =
    LazyLayoutCacheWindow(ahead = 90.dp, behind = 50.dp, isNonScrollCachingEnabled = true)

internal fun homePrefetchCacheWindow(
    performanceMode: Boolean,
    playbackActive: Boolean,
): LazyLayoutCacheWindow = when {
    playbackActive -> HomeCacheWindowPlayback
    performanceMode -> HomeCacheWindowPerformanceMode
    else -> HomeCacheWindow
}

@OptIn(InternalComposeUiApi::class)
@Composable
internal actual fun ProvideHomePrefetch(content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val scheduler = remember(scope) { RowPrefetchScheduler(scope) }
    // Synchronous reads, deliberately not collected: collecting playback
    // state here would recompose the whole home at player entry, exactly
    // when decode needs the CPU. The window is re-read on Home's natural
    // recompositions (returning from the player included).
    CompositionLocalProvider(
        LocalPlatformPrefetchScheduler provides scheduler,
        LocalListCacheWindow provides homePrefetchCacheWindow(
            performanceMode = PerformanceSettingsRepository.isEnabled,
            playbackActive = PlaybackWorkGate.isPlaybackActive,
        ),
        content = content,
    )
}

@OptIn(InternalComposeUiApi::class)
private class RowPrefetchScheduler(private val scope: CoroutineScope) : PlatformPrefetchScheduler, PlatformPrefetchRequestScope {
    private val pending = ArrayDeque<PlatformPrefetchRequest>()
    private var running = false
    private var deadline = 0L

    override fun availableTimeNanos() = (deadline - System.nanoTime()).coerceAtLeast(0L)

    override fun scheduleHighPriorityPrefetch(request: PlatformPrefetchRequest) {
        pending.addFirst(request)
        schedule()
    }

    override fun scheduleLowPriorityPrefetch(request: PlatformPrefetchRequest) {
        pending.addLast(request)
        schedule()
    }

    private fun schedule() {
        if (running) return
        running = true
        scope.launch {
            var deferred: PlatformPrefetchRequest? = null
            var deferrals = 0
            try {
                while (pending.isNotEmpty()) {
                    withFrameNanos { }
                    yield()
                    deadline = System.nanoTime() + if (PerformanceSettingsRepository.isEnabled) {
                        PrefetchBudgetNanosPerformanceMode
                    } else {
                        PrefetchBudgetNanos
                    }
                    while (pending.isNotEmpty() && availableTimeNanos() > 0) {
                        val request = pending.removeFirst()
                        if (with(request) { this@RowPrefetchScheduler.execute() }) {
                            deferrals = if (request === deferred) deferrals + 1 else 1
                            deferred = request
                            if (deferrals >= MaxDeferredFrames) {
                                // Force one attempt with a generous budget
                                // instead of dropping the request (see
                                // ForcedPrefetchBudgetNanos). If it still
                                // reports more work, it made progress
                                // under that budget, so requeue it with a
                                // fresh deferral count for the next frame.
                                deadline = System.nanoTime() + ForcedPrefetchBudgetNanos
                                if (with(request) { this@RowPrefetchScheduler.execute() }) {
                                    pending.addFirst(request)
                                    deferrals = 0
                                } else {
                                    deferred = null
                                    deferrals = 0
                                }
                            } else {
                                pending.addFirst(request)
                            }
                            break
                        }
                    }
                }
            } finally {
                // Reset even if a request throws: leaving running=true
                // would silently disable prefetching for the rest of this
                // composition's lifetime. Anything queued meanwhile (or
                // left behind by the failure) gets a fresh drain loop.
                running = false
                if (pending.isNotEmpty() && scope.isActive) schedule()
            }
        }
    }
}
