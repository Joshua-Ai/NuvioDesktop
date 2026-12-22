package com.nuvio.app.features.plugins.runtime

import com.dokar.quickjs.QuickJs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO

@OptIn(ExperimentalCoroutinesApi::class)
internal val pluginDispatcher: CoroutineDispatcher =
    Dispatchers.IO.limitedParallelism(MAX_CONCURRENT_PLUGINS)

internal fun QuickJs.configurePluginRuntime() {
    // Backstop only — PluginRuntime re-arms it to the remaining scrape
    // budget before every evaluate().
    evaluationTimeoutMillis = PLUGIN_SCRAPE_TIMEOUT_NORMAL_MS
    memoryLimit = PLUGIN_MEMORY_LIMIT_BYTES
}

/** Interrupt pending JS jobs when the scrape deadline/cancellation fires. */
internal fun QuickJs.interruptPluginEvaluation() {
    runCatching { interruptEvaluation() }
}
