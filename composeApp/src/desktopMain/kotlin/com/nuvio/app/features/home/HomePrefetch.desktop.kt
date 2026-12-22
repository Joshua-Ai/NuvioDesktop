package com.nuvio.app.features.home

import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.LocalPlatformPrefetchScheduler
import androidx.compose.ui.platform.PlatformPrefetchRequest
import androidx.compose.ui.platform.PlatformPrefetchRequestScope
import androidx.compose.ui.platform.PlatformPrefetchScheduler
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.LocalListCacheWindow
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

private const val PrefetchBudgetNanos = 4_000_000L
private const val MaxDeferredFrames = 24
// Forced attempt after MaxDeferredFrames deferrals: dropping the request
// left the row unprefetched on loaded machines (first composition exceeds
// the per-frame budget repeatedly).
private const val ForcedPrefetchBudgetNanos = 100_000_000L
private val HomeCacheWindow = LazyLayoutCacheWindow(ahead = 360.dp, behind = 100.dp, isNonScrollCachingEnabled = true)

// Performance mode keeps a smaller off-screen composition window: fewer
// rows composed/decoded ahead of the viewport on low-end CPUs, while the
// visible rows render identically.
private val PerformanceHomeCacheWindow =
    LazyLayoutCacheWindow(ahead = 180.dp, behind = 60.dp, isNonScrollCachingEnabled = true)

@OptIn(InternalComposeUiApi::class)
@Composable
internal actual fun ProvideHomePrefetch(content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val scheduler = remember(scope) { RowPrefetchScheduler(scope) }
    // effectiveEnabled only resolves after the lazy load; trigger it so
    // Auto detection applies on first composition, not after first toggle.
    remember { PerformanceSettingsRepository.ensureLoaded() }
    val performanceMode by PerformanceSettingsRepository.effectiveEnabled.collectAsState()
    CompositionLocalProvider(
        LocalPlatformPrefetchScheduler provides scheduler,
        LocalListCacheWindow provides if (performanceMode) {
            PerformanceHomeCacheWindow
        } else {
            HomeCacheWindow
        },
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
                    deadline = System.nanoTime() + PrefetchBudgetNanos
                    while (pending.isNotEmpty() && availableTimeNanos() > 0) {
                        val request = pending.removeFirst()
                        if (with(request) { this@RowPrefetchScheduler.execute() }) {
                            deferrals = if (request === deferred) deferrals + 1 else 1
                            deferred = request
                            if (deferrals >= MaxDeferredFrames) {
                                deadline = System.nanoTime() + ForcedPrefetchBudgetNanos
                                if (with(request) { this@RowPrefetchScheduler.execute() }) {
                                    pending.addFirst(request)
                                } else {
                                    deferred = null
                                }
                                deferrals = 0
                            } else {
                                pending.addFirst(request)
                            }
                            break
                        }
                    }
                }
            } finally {
                running = false
                if (pending.isNotEmpty() && scope.isActive) schedule()
            }
        }
    }
}
