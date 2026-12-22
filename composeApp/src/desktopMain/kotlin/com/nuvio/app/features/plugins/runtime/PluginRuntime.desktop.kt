package com.nuvio.app.features.plugins.runtime

import com.dokar.quickjs.QuickJs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

private val pluginThreadIds = AtomicInteger()

/**
 * Bounded parallel plugin execution on a dedicated pool, instead of the old
 * serial queue (`Dispatchers.Default.limitedParallelism(1)`), which made one
 * slow scraper block every other scraper's JS and held a Default thread for
 * the whole search.
 *
 * Scrapers mostly wait on network (fetch suspends), with CPU bursts parsing
 * responses, so half the logical processors capped at 4 is plenty: 2 threads
 * on a Surface Go 2 (4 threads), 4 on a desktop. Threads run below normal
 * priority so scraper parsing never competes with the UI, and the pool is
 * separate from Dispatchers.Default so a search cannot starve image decode /
 * metadata work. Performance mode additionally lowers the admission cap in
 * PluginRuntime (2 concurrent scrapers).
 */
private val pluginThreadCount: Int =
    (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

internal val pluginDispatcher: CoroutineDispatcher =
    Executors.newFixedThreadPool(pluginThreadCount) { runnable ->
        Thread(runnable, "plugin-worker-${pluginThreadIds.incrementAndGet()}").apply {
            isDaemon = true
            priority = (Thread.NORM_PRIORITY - 2).coerceAtLeast(Thread.MIN_PRIORITY)
        }
    }.asCoroutineDispatcher()

internal fun QuickJs.configurePluginRuntime() {
    // Without this a busy-looping scraper pins a plugin thread forever:
    // the coroutine withTimeout cannot interrupt synchronous evaluate().
    // Backstop only — PluginRuntime re-arms it to the remaining scrape
    // budget before every evaluate().
    evaluationTimeoutMillis = PLUGIN_SCRAPE_TIMEOUT_NORMAL_MS
    memoryLimit = PLUGIN_MEMORY_LIMIT_BYTES
}

/** Interrupt pending JS jobs when the scrape deadline/cancellation fires. */
internal fun QuickJs.interruptPluginEvaluation() {
    runCatching { interruptEvaluation() }
}
