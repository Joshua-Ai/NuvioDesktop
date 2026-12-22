package com.nuvio.app.features.plugins.runtime

import com.nuvio.app.features.plugins.PluginRuntimeResult
import com.nuvio.app.features.plugins.PluginScrapingSettings
import com.nuvio.app.features.plugins.PluginStorage
import com.nuvio.app.features.plugins.runtime.crypto.CryptoBridge
import com.nuvio.app.features.plugins.runtime.dom.DomBridge
import com.nuvio.app.features.plugins.runtime.host.HostApiRegistry
import com.nuvio.app.features.plugins.runtime.host.HostFunctions
import com.nuvio.app.features.plugins.runtime.js.JsBindings
import com.nuvio.app.features.plugins.runtime.js.JsRuntime
import com.nuvio.app.features.plugins.runtime.network.FetchBridge
import com.nuvio.app.features.plugins.runtime.network.UrlBridge
import com.nuvio.app.features.plugins.runtime.wasm.WasmBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.features.streams.toStreamClearKeys
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.generic_unknown
import org.jetbrains.compose.resources.getString

/**
 * Hard runtime ceiling for concurrent scrapers, whatever the user setting
 * (10/Unlimited) or caller: the desktop JS pool is 2-4 threads and each
 * instance may hold up to [PLUGIN_MEMORY_LIMIT_BYTES] of QuickJS heap, so
 * admitting 10 on a Surface Go 2 only queued work inside the runtime
 * (addons-final2 C4). Matches the stream-session admission ceiling.
 */
internal const val MAX_CONCURRENT_PLUGINS = 6

/** Pause/resume flapping must not re-scrape from zero without bound. */
internal const val MAX_PLUGIN_PAUSE_RESTARTS = 2
/** Total budget for a settings-layout evaluation, queue wait included. */
internal const val PLUGIN_TIMEOUT_MS = 60_000L

/**
 * Scraper budget (Enhanced parity): 15 s in performance mode, 20 s otherwise.
 * Covers semaphore queue wait, JS evaluation and every fetch — previously
 * 60 s starting only after admission, so a queued search could run for
 * many minutes and a synchronous JS loop was never interrupted on desktop.
 */
internal const val PLUGIN_SCRAPE_TIMEOUT_MS = 15_000L
internal const val PLUGIN_SCRAPE_TIMEOUT_NORMAL_MS = 20_000L

/** QuickJS heap cap per scraper instance; scrapers are untrusted remote code. */
internal const val PLUGIN_MEMORY_LIMIT_BYTES = 64L * 1024 * 1024
private const val MAX_PLUGIN_RESULTS = 200
private const val MAX_PLUGIN_RESULT_CHARS = 4 * 1024 * 1024
private const val MAX_PLUGIN_FIELD_CHARS = 4096
private const val MAX_PLUGIN_HEADERS = 32
private const val MAX_PLUGIN_SUBTITLES = 32

internal object PluginRuntime {
    private val json = Json { ignoreUnknownKeys = true }
    /**
     * Single dynamic admission gate for every scraper/settings evaluation,
     * including non-session callers (downloads, provider test) that used to
     * bypass the user's concurrency setting at the old fixed cap of 10.
     * The limit is re-read on each admission/release, so the user setting
     * and performance mode (cap 2, via effectiveConcurrency) apply to the
     * next admission without the old two-semaphore additive overshoot
     * across a performance-mode toggle.
     */
    private val scraperGate = DynamicConcurrencyGate {
        PluginScrapingSettings.effectiveConcurrency(ceiling = MAX_CONCURRENT_PLUGINS)
    }
    private val searchPaused = MutableStateFlow(false)

    /** Test-only override so a hung-scraper test need not wait out the budget. */
    @Volatile
    internal var scrapeTimeoutOverrideMs: Long? = null

    private fun scrapeBudgetMs(): Long = scrapeTimeoutOverrideMs
        ?: if (PerformanceSettingsRepository.isEnabled) {
            PLUGIN_SCRAPE_TIMEOUT_MS
        } else {
            PLUGIN_SCRAPE_TIMEOUT_NORMAL_MS
        }

    fun setSearchPaused(paused: Boolean) {
        searchPaused.value = paused
    }

    suspend fun executePlugin(
        code: String,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
        scraperId: String,
        respectSearchPause: Boolean = true,
    ): List<PluginRuntimeResult> {
        suspend fun run(): List<PluginRuntimeResult> {
            // One monotonic deadline for the whole attempt: settings load,
            // semaphore queue wait, JS evaluation and fetches (FetchBridge
            // re-reads the remaining budget per request). A pause-restart
            // (runWhenSearchActive) starts a fresh attempt and budget.
            val budgetMs = scrapeBudgetMs()
            val deadline = TimeSource.Monotonic.markNow() + budgetMs.milliseconds
            return withTimeout(budgetMs) {
                val scraperSettingsJson = PluginStorage.loadScraperSettings(scraperId) ?: "{}"
                val scraperSettingsMap = runCatching {
                    json.decodeFromString<Map<String, JsonElement>>(scraperSettingsJson)
                }.getOrElse { emptyMap() }

                scraperGate.withPermit {
                    withContext(pluginDispatcher) {
                        executePluginInternal(
                            code = code,
                            tmdbId = tmdbId,
                            mediaType = mediaType,
                            season = season,
                            episode = episode,
                            scraperId = scraperId,
                            scraperSettings = scraperSettingsMap,
                            deadline = deadline,
                        )
                    }
                }
            }
        }

        return if (respectSearchPause) {
            runWhenSearchActive { run() }
        } else {
            run()
        }
    }

    suspend fun getPluginSettingsLayout(
        code: String,
        scraperId: String,
    ): String? {
        // Queue wait counts against the budget, as for scrapes.
        val deadline = TimeSource.Monotonic.markNow() + PLUGIN_TIMEOUT_MS.milliseconds
        return try {
            withTimeout(PLUGIN_TIMEOUT_MS) {
                scraperGate.withPermit {
                    withContext(pluginDispatcher) {
                        val jsRuntime = JsRuntime()
                        val deferred = CompletableDeferred<String?>()
                        jsRuntime.use {
                            try {
                                HostFunctions(
                                    scraperId = scraperId,
                                    scraperSettingsJson = "{}",
                                    onResult = { deferred.complete(it) },
                                ).register(this)
                                FetchBridge(deadline).register(this)
                                UrlBridge().register(this)
                                CryptoBridge().register(this)

                                armEvaluationDeadline(deadline)
                                evaluateCached({ JsRuntime.polyfillBytecode(this) }, JsBindings.staticPolyfillCode)
                                armEvaluationDeadline(deadline)
                                evaluate<Any?>(wrapPluginModule(code))
                                armEvaluationDeadline(deadline)
                                evaluateCached({ JsRuntime.settingsCallBytecode(this) }, JsBindings.staticSettingsCallCode)
                                deferred.await()
                            } catch (cancelled: CancellationException) {
                                interruptPluginEvaluation()
                                throw cancelled
                            }
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            // Our own timeout is a plain "no layout"; caller cancellation
            // (ensureActive throws) still propagates.
            currentCoroutineContext().ensureActive()
            null
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun executePluginInternal(
        code: String,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
        scraperId: String,
        scraperSettings: Map<String, JsonElement>,
        deadline: TimeMark,
    ): List<PluginRuntimeResult> {
        val jsRuntime = JsRuntime()
        val deferred = CompletableDeferred<String>()
        val settingsJson = JsonObject(scraperSettings).toString()
        val callArgsJson = JsonObject(
            mapOf(
                "tmdbId" to JsonPrimitive(tmdbId),
                "mediaType" to JsonPrimitive(mediaType),
                "season" to (season?.let(::JsonPrimitive) ?: JsonNull),
                "episode" to (episode?.let(::JsonPrimitive) ?: JsonNull),
            ),
        ).toString()

        val domBridge = DomBridge()
        val hostRegistry = HostApiRegistry().apply {
            addModule(
                HostFunctions(
                    scraperId = scraperId,
                    scraperSettingsJson = settingsJson,
                    callArgsJson = callArgsJson,
                    onResult = { deferred.complete(it) },
                ),
            )
            addModule(FetchBridge(deadline))
            addModule(UrlBridge())
            addModule(CryptoBridge())
            addModule(WasmBridge())
            addModule(domBridge)
        }

        try {
            jsRuntime.use {
                try {
                    hostRegistry.registerAll(this)
                    armEvaluationDeadline(deadline)
                    evaluateCached({ JsRuntime.polyfillBytecode(this) }, JsBindings.staticPolyfillCode)
                    armEvaluationDeadline(deadline)
                    evaluate<Any?>(wrapPluginModule(code))
                    armEvaluationDeadline(deadline)
                    evaluateCached({ JsRuntime.callBytecode(this) }, JsBindings.staticCallCode)
                    deferred.await()
                } catch (cancelled: CancellationException) {
                    // Deadline/pause/caller cancel while JS jobs are pending:
                    // interrupt native evaluation instead of abandoning it on
                    // a pool thread. A synchronous busy loop never reaches
                    // here — evaluationTimeoutMillis (armed above) stops it.
                    interruptPluginEvaluation()
                    throw cancelled
                }
            }
            return parseJsonResults(deferred.await())
        } finally {
            domBridge.clear()
        }
    }

    private fun wrapPluginModule(code: String): String = """
        var module = { exports: {} };
        var exports = module.exports;
        (function() {
            $code
        })();
    """.trimIndent()

    /**
     * Native interrupt for the next synchronous evaluate(): the remaining
     * budget, capped per-evaluate so a settings evaluation (60 s total)
     * still cannot busy-loop a pool thread for the whole minute. This is
     * what actually stops a hung scraper — coroutine timeouts cannot
     * preempt synchronous JS.
     */
    private fun com.dokar.quickjs.QuickJs.armEvaluationDeadline(deadline: TimeMark) {
        val remainingMs = -deadline.elapsedNow().inWholeMilliseconds
        evaluationTimeoutMillis = remainingMs.coerceIn(1L, PLUGIN_SCRAPE_TIMEOUT_NORMAL_MS)
    }

    private suspend fun com.dokar.quickjs.QuickJs.evaluateCached(
        bytecode: com.dokar.quickjs.QuickJs.() -> ByteArray,
        source: String,
    ) {
        val compiled = runCatching { bytecode() }.getOrNull()
        if (compiled != null) {
            evaluate<Any?>(compiled)
        } else {
            evaluate<Any?>(source)
        }
    }

    private fun parseJsonResults(rawJson: String): List<PluginRuntimeResult> {
        // Plugin-controlled output: cap payload/count/field sizes so a huge
        // JSON array cannot OOM the app on low-end hardware.
        if (rawJson.length > MAX_PLUGIN_RESULT_CHARS) return emptyList()
        return runCatching {
            val array = json.parseToJsonElement(rawJson) as? JsonArray ?: return emptyList()
            array.take(MAX_PLUGIN_RESULTS).mapNotNull { element ->
                val item = element as? JsonObject ?: return@mapNotNull null
                val url = when (val urlValue = item["url"]) {
                    is JsonPrimitive -> urlValue.contentOrNull?.takeIf { it.isNotBlank() }
                    is JsonObject -> urlValue["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    else -> null
                } ?: return@mapNotNull null

                val headers = (item["headers"] as? JsonObject)
                    ?.mapNotNull { (key, value) ->
                        value.jsonPrimitive.contentOrNull?.let { key to it }
                    }
                    ?.take(MAX_PLUGIN_HEADERS)?.toMap()
                    ?.takeIf { it.isNotEmpty() }

                val subtitles = (item["subtitles"] as? JsonArray)?.take(MAX_PLUGIN_SUBTITLES)?.mapNotNull { subElement ->
                    val subObj = subElement as? JsonObject ?: return@mapNotNull null
                    val subUrl = subObj["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val subLang = subObj["language"]?.jsonPrimitive?.contentOrNull ?: "Unknown"
                    val subName = subObj["name"]?.jsonPrimitive?.contentOrNull
                    val subHeaders = (subObj["headers"] as? JsonObject)
                        ?.mapNotNull { (key, value) ->
                            value.jsonPrimitive.contentOrNull?.let { key to it }
                        }
                        ?.toMap()
                        ?.takeIf { it.isNotEmpty() }
                    com.nuvio.app.features.plugins.PluginSubtitleResult(
                        url = subUrl,
                        language = subLang,
                        name = subName,
                        headers = subHeaders
                    )
                }?.takeIf { it.isNotEmpty() }

                PluginRuntimeResult(
                    title = item.stringOrNull("title") ?: item.stringOrNull("name") ?: runBlocking { getString(Res.string.generic_unknown) },
                    name = item.stringOrNull("name"),
                    url = url,
                    quality = item.stringOrNull("quality"),
                    size = item.stringOrNull("size"),
                    language = item.stringOrNull("language"),
                    provider = item.stringOrNull("provider"),
                    type = item.stringOrNull("type"),
                    seeders = item["seeders"]?.jsonPrimitive?.intOrNull,
                    peers = item["peers"]?.jsonPrimitive?.intOrNull,
                    infoHash = item.stringOrNull("infoHash"),
                    headers = headers,
                    subtitles = subtitles,
                    clearKeys = (item["behaviorHints"] as? JsonObject)?.get("clearKeys").toStreamClearKeys(),
                )
            }.filter { it.url.isNotBlank() }
        }.getOrElse { emptyList() }
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() && !it.contains("[object") }
            ?.take(MAX_PLUGIN_FIELD_CHARS)

    private suspend fun <T> runWhenSearchActive(block: suspend () -> T): T {
        var pauseRestarts = 0
        while (true) {
            searchPaused.first { !it }
            try {
                return coroutineScope {
                    val watcher = launch {
                        searchPaused.first { it }
                        throw CancellationException(PAUSED_MESSAGE)
                    }
                    try {
                        block()
                    } finally {
                        watcher.cancel()
                    }
                }
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (searchPaused.value || cancelled.message == PAUSED_MESSAGE) {
                    // Bounded restarts: repeated pause flapping (e.g.
                    // playback starting/stopping) otherwise re-runs the
                    // whole scrape, fetches included, every toggle.
                    if (++pauseRestarts > MAX_PLUGIN_PAUSE_RESTARTS) throw cancelled
                    continue
                }
                throw cancelled
            }
        }
    }

    private const val PAUSED_MESSAGE = "plugin-search-paused"
}

/**
 * Admission gate whose limit is read dynamically ([limit] on each
 * acquire/release), unlike a fixed-permit semaphore: lowering the limit
 * (performance mode, user setting) stops new admissions until the active
 * count drains below it, and never admits additively across a toggle.
 * Waiters are admitted FIFO. Cancellation of a waiter that was already
 * granted a slot hands the slot on instead of leaking it.
 */
internal class DynamicConcurrencyGate(private val limit: () -> Int) {
    private val mutex = Mutex()
    private var active = 0
    private val waiters = ArrayDeque<CompletableDeferred<Unit>>()

    suspend fun <T> withPermit(block: suspend () -> T): T {
        acquire()
        try {
            return block()
        } finally {
            release()
        }
    }

    private suspend fun acquire() {
        val waiter = mutex.withLock {
            if (waiters.isEmpty() && active < limit().coerceAtLeast(1)) {
                active++
                null
            } else {
                CompletableDeferred<Unit>().also { waiters.addLast(it) }
            }
        } ?: return
        try {
            waiter.await()
        } catch (cancelled: CancellationException) {
            val granted = withContext(NonCancellable) {
                mutex.withLock { !waiters.remove(waiter) }
            }
            if (granted) release()
            throw cancelled
        }
    }

    private suspend fun release() {
        withContext(NonCancellable) {
            mutex.withLock {
                active--
                while (waiters.isNotEmpty() && active < limit().coerceAtLeast(1)) {
                    active++
                    waiters.removeFirst().complete(Unit)
                }
            }
        }
    }
}
