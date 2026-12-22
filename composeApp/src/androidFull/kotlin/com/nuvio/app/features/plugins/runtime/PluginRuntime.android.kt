package com.nuvio.app.features.plugins.runtime

import android.os.Process
import com.dokar.quickjs.QuickJs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors

internal val pluginDispatcher: CoroutineDispatcher =
    Executors.newFixedThreadPool(MAX_CONCURRENT_PLUGINS) { runnable ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runnable.run()
        }, "plugin-worker").apply {
            isDaemon = true
        }
    }.asCoroutineDispatcher()

internal fun QuickJs.configurePluginRuntime() {
    // Backstop only — PluginRuntime re-arms it to the remaining scrape
    // budget before every evaluate().
    evaluationTimeoutMillis = PLUGIN_SCRAPE_TIMEOUT_NORMAL_MS
    memoryLimit = PLUGIN_MEMORY_LIMIT_BYTES
}

/**
 * Interrupt pending JS jobs when the scrape deadline/cancellation fires.
 * The custom Android AAR has no interruptEvaluation(); requestInterrupt()
 * is its equivalent.
 */
internal fun QuickJs.interruptPluginEvaluation() {
    runCatching { requestInterrupt() }
}
