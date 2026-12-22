package com.nuvio.app.core.diagnostics

import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.features.settings.SentrySettingsRepository
import io.sentry.Breadcrumb
import io.sentry.Sentry
import io.sentry.SentryLevel
import io.sentry.SentryOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

object SentryInitializer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var started = false

    @Volatile
    private var active = false

    @Volatile
    private var closed = false

    // Uncaught exceptions seen between installEarlyCrashBuffer() (pre-window)
    // and start() (post-window). Bounded; replayed once Sentry is live.
    private val earlyCrashes = ArrayDeque<Throwable>()
    private var previousUncaughtHandler: Thread.UncaughtExceptionHandler? = null
    private var earlyBufferHandler: Thread.UncaughtExceptionHandler? = null

    /**
     * Cheap pre-window step: install a buffering uncaught-exception handler so
     * startup crashes are not lost while the full Sentry SDK init (settings
     * disk read, SDK class loading, cache-dir setup, shutdown hook) is deferred
     * until after the window exists -- see [start], called from Main's window
     * effect on Dispatchers.IO. The handler chains to the previous default, so
     * crash behaviour (stderr, thread death) is unchanged; it only records.
     */
    @Synchronized
    fun installEarlyCrashBuffer() {
        if (started || earlyBufferHandler != null) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        previousUncaughtHandler = previous
        val handler = Thread.UncaughtExceptionHandler { thread, error ->
            // Opted-out / unsupported (blank DSN) installs must not write a
            // crash buffer at all (sentry-final C5): the tombstone check is
            // a single file-exists, cheap even on the crash path.
            if (!earlyCrashCaptureAllowed()) {
                previous?.uncaughtException(thread, error)
                return@UncaughtExceptionHandler
            }
            synchronized(SentryInitializer) {
                if (earlyCrashes.size < MAX_EARLY_CRASHES) earlyCrashes.addLast(error)
            }
            // Persist too (swarm3/sentry.md C4): if this crash is fatal the
            // process dies before start() and the in-memory buffer with it.
            // The file holds only the scrubbed type/message and stack
            // class/method/line -- the same shape the sent event would have.
            persistEarlyCrash(error)
            previous?.uncaughtException(thread, error)
        }
        earlyBufferHandler = handler
        Thread.setDefaultUncaughtExceptionHandler(handler)
    }

    @Synchronized
    fun start() {
        if (started || closed) return
        if (!SentrySettingsRepository.isSupported) {
            // Blank-DSN/self-built installs: a buffer persisted by an
            // earlier build must not sit on disk forever (C5).
            deletePersistedEarlyCrashes()
            earlyCrashes.clear()
            return
        }
        started = true
        // Hand the default handler back before Sentry.init installs its own
        // (isEnableUncaughtExceptionHandler), so buffered crashes are replayed
        // exactly once below instead of being re-buffered by our handler.
        if (Thread.getDefaultUncaughtExceptionHandler() === earlyBufferHandler) {
            Thread.setDefaultUncaughtExceptionHandler(previousUncaughtHandler)
        }
        earlyBufferHandler = null
        SentrySettingsRepository.ensureLoaded()
        applyEnabled(SentrySettingsRepository.enabled.value)
        if (active) {
            // Both buffers: this process's non-fatal early crashes and a
            // previous process's persisted fatal one are independent
            // events; replaying only one silently dropped the other (C5).
            earlyCrashes.forEach { error -> runCatching { Sentry.captureException(error) } }
            replayPersistedEarlyCrashes()
        }
        // Consumed, or opted out at replay time: either way the persisted
        // buffer must not survive to be sent later.
        deletePersistedEarlyCrashes()
        earlyCrashes.clear()
        scope.launch {
            SentrySettingsRepository.enabled.drop(1).collect(::applyEnabled)
        }
    }

    @Synchronized
    fun close() {
        closed = true
        scope.cancel()
        if (Sentry.isEnabled()) {
            Sentry.close()
        }
        active = false
    }

    /**
     * Sign-out (sentry-final C2): scope breadcrumbs/extras/tags, queued
     * envelopes and the persisted early-crash file are the previous
     * account's; none may attach to the next account's crash. App-level
     * tags are re-applied after the clear. The opt-out tombstone and the
     * enabled preference are device settings and survive.
     */
    @Synchronized
    fun clearAccountState() {
        runCatching {
            if (Sentry.isEnabled()) {
                Sentry.configureScope { sentryScope -> sentryScope.clear() }
                applyScopeTags(currentDesktopSentryMetadata())
            }
        }
        synchronized(SentryInitializer) { earlyCrashes.clear() }
        deletePersistedEarlyCrashes()
        purgeEnvelopeCache()
    }

    /** Entering private viewing (C3): drop already-recorded breadcrumbs. */
    fun clearBreadcrumbs() {
        runCatching {
            if (Sentry.isEnabled()) {
                Sentry.configureScope { sentryScope -> sentryScope.clearBreadcrumbs() }
            }
        }
    }

    private fun earlyCrashCaptureAllowed(): Boolean =
        SentrySettingsRepository.isSupported &&
            !runCatching {
                Files.exists(DesktopStorage.cacheDir.resolve("sentry-opted-out"))
            }.getOrDefault(false)

    private fun applyScopeTags(metadata: DesktopSentryMetadata) {
        Sentry.configureScope { sentryScope ->
            sentryScope.setTag("app.package_name", "com.nuvio.media.desktop")
            sentryScope.setTag("app.version_name", AppVersionConfig.DESKTOP_VERSION_NAME)
            sentryScope.setTag("app.version_code", AppVersionConfig.DESKTOP_VERSION_CODE.toString())
            sentryScope.setTag("desktop.platform", metadata.platform)
            sentryScope.setTag("desktop.architecture", metadata.architecture)
        }
    }

    private const val MAX_EARLY_CRASHES = 4

    @Synchronized
    private fun applyEnabled(enabled: Boolean) {
        if (!enabled) {
            if (Sentry.isEnabled()) {
                Sentry.close()
            }
            active = false
            // Opt-out must also drop what is already queued (C2): cached
            // envelopes otherwise survive and upload on a later re-enable.
            purgeEnvelopeCache()
            deletePersistedEarlyCrashes()
            return
        }

        val dsn = SentryConfig.DESKTOP_DSN.trim()
        if (dsn.isBlank() || active && Sentry.isEnabled()) return

        val metadata = currentDesktopSentryMetadata()
        val initialized = runCatching {
            Sentry.init { options ->
                configureOptions(options, dsn, metadata)
            }
        }.isSuccess && Sentry.isEnabled()
        if (!initialized) return

        applyScopeTags(metadata)
        Sentry.addBreadcrumb(
            Breadcrumb.info("Desktop application started").apply {
                category = "app.lifecycle"
            },
        )
        active = true
    }

    private fun configureOptions(
        options: SentryOptions,
        dsn: String,
        metadata: DesktopSentryMetadata,
    ) {
        options.dsn = dsn
        options.release = metadata.release
        options.dist = metadata.distribution
        options.environment = SentryConfig.ENVIRONMENT
        options.isSendDefaultPii = false
        // Client reports (discarded-event counts) and the module list are
        // undisclosed telemetry beyond crash reporting; pin both off.
        options.isSendClientReports = false
        options.isSendModules = false
        options.isAttachServerName = false
        options.isEnableExternalConfiguration = false
        options.isEnableUncaughtExceptionHandler = true
        options.isEnableShutdownHook = true
        options.isEnableEventSizeLimiting = true
        options.tracesSampleRate = 0.0
        options.setMaxBreadcrumbs(50)
        // Pin privacy/perf-relevant options instead of inheriting SDK
        // defaults an upgrade could change (C5/C6): no session tracking
        // (that is usage telemetry, not crash reporting), no thread dumps,
        // no stacktrace attached to message events, deduplication on, and
        // a small bounded envelope cache with short flush/shutdown so quit
        // on a low-end machine cannot hang on the network.
        options.isEnableAutoSessionTracking = false
        options.isAttachThreads = false
        options.isAttachStacktrace = false
        options.isEnableDeduplication = true
        options.sampleRate = 1.0
        options.maxCacheItems = 10
        options.flushTimeoutMillis = 2_000L
        options.shutdownTimeoutMillis = 2_000L
        options.cacheDirPath = DesktopStorage.cacheDir.resolve("sentry").toString()
        options.addInAppInclude("com.nuvio.app")
        options.setIgnoredErrors(SentryEventSanitizer.ignoredIssueText)
        options.beforeSend = SentryOptions.BeforeSendCallback { event, _ ->
            SentryEventSanitizer.sanitize(event)
        }
        options.beforeBreadcrumb = SentryOptions.BeforeBreadcrumbCallback { breadcrumb, _ ->
            SentryEventSanitizer.sanitizeBreadcrumb(breadcrumb)
        }
    }

    private fun envelopeCacheDir(): Path = DesktopStorage.cacheDir.resolve("sentry")

    private fun purgeEnvelopeCache() {
        runCatching {
            val dir = envelopeCacheDir()
            if (Files.exists(dir)) {
                Files.walk(dir).use { stream ->
                    stream.sorted(Comparator.reverseOrder())
                        .forEach { path -> runCatching { Files.deleteIfExists(path) } }
                }
            }
        }
    }

    private fun earlyCrashFile(): Path =
        DesktopStorage.cacheDir.resolve("sentry-early-crashes.txt")

    private fun persistEarlyCrash(error: Throwable) {
        runCatching {
            val file = earlyCrashFile()
            if (Files.exists(file) && Files.size(file) > MAX_EARLY_CRASH_FILE_BYTES) return
            val entry = buildString {
                append(error.javaClass.name)
                SentryEventSanitizer.scrubText(error.message)?.let { append(": ").append(it) }
                error.stackTrace.take(MAX_EARLY_CRASH_FRAMES).forEach { frame ->
                    append('\n').append("  at ")
                        .append(frame.className).append('.').append(frame.methodName)
                        .append(':').append(frame.lineNumber)
                }
                append('\n').append(EARLY_CRASH_SEPARATOR).append('\n')
            }
            Files.createDirectories(file.parent)
            Files.writeString(
                file,
                entry,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND,
            )
        }
    }

    private fun replayPersistedEarlyCrashes() {
        runCatching {
            val file = earlyCrashFile()
            if (!Files.exists(file)) return
            val text = Files.readString(file).take(MAX_EARLY_CRASH_FILE_BYTES)
            text.split(EARLY_CRASH_SEPARATOR)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .take(MAX_EARLY_CRASHES)
                .forEach { entry ->
                    runCatching {
                        Sentry.captureMessage(
                            "Early startup crash (previous launch):\n$entry",
                            SentryLevel.FATAL,
                        )
                    }
                }
        }
    }

    private fun deletePersistedEarlyCrashes() {
        runCatching { Files.deleteIfExists(earlyCrashFile()) }
    }

    private const val MAX_EARLY_CRASH_FRAMES = 40
    private const val MAX_EARLY_CRASH_FILE_BYTES = 64 * 1024
    private const val EARLY_CRASH_SEPARATOR = "---nuvio-early-crash---"
}
