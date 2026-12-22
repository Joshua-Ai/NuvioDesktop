package com.nuvio.app.core.diagnostics

import android.app.Application
import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.features.settings.SentrySettingsRepository
import io.sentry.Sentry
import io.sentry.SentryOptions
import io.sentry.android.core.SentryAndroid
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

object SentryInitializer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var started = false

    @Volatile
    private var active = false

    @Volatile
    private var packageName: String? = null

    @Volatile
    private var cacheDir: File? = null

    @Synchronized
    fun start(application: Application) {
        packageName = application.packageName
        cacheDir = application.cacheDir
        if (started || !SentrySettingsRepository.isSupported) return
        started = true
        SentrySettingsRepository.ensureLoaded()
        applyEnabled(application, SentrySettingsRepository.enabled.value)
        scope.launch {
            SentrySettingsRepository.enabled.drop(1).collect { enabled ->
                applyEnabled(application, enabled)
            }
        }
    }

    /**
     * Sign-out (sentry-final C2): scope breadcrumbs (incl. the previous
     * account's http host/method/status trail), extras/tags, queued
     * envelopes must not attach to the next account's crash. App-level
     * tags are re-applied after the clear; the opt-out tombstone and the
     * enabled preference are device settings and survive.
     */
    @Synchronized
    fun clearAccountState() {
        runCatching {
            if (Sentry.isEnabled()) {
                Sentry.configureScope { scope -> scope.clear() }
                applyScopeTags()
            }
        }
        runCatching { cacheDir?.let { File(it, "sentry").deleteRecursively() } }
    }

    /** Entering private viewing (C3): drop already-recorded breadcrumbs. */
    fun clearBreadcrumbs() {
        runCatching {
            if (Sentry.isEnabled()) {
                Sentry.configureScope { scope -> scope.clearBreadcrumbs() }
            }
        }
    }

    private fun applyScopeTags() {
        val pkg = packageName ?: return
        Sentry.configureScope { scope ->
            scope.setTag("app.package_name", pkg)
            scope.setTag("app.version_name", AppVersionConfig.VERSION_NAME)
            scope.setTag("app.version_code", AppVersionConfig.VERSION_CODE.toString())
        }
    }

    @Synchronized
    private fun applyEnabled(application: Application, enabled: Boolean) {
        if (!enabled) {
            if (Sentry.isEnabled()) {
                Sentry.close()
            }
            active = false
            // Opt-out must also drop what is already queued (swarm3/sentry.md
            // C2): cached envelopes otherwise survive sign-out/opt-out and
            // upload on a later re-enable.
            runCatching { File(application.cacheDir, "sentry").deleteRecursively() }
            return
        }

        val dsn = SentryConfig.DSN.trim()
        if (dsn.isBlank()) return
        if (active && Sentry.isEnabled()) return

        // A throwing init must not crash startup from MainActivity (C6),
        // and `active` must reflect the SDK's real state, not the attempt.
        val initialized = runCatching {
            SentryAndroid.init(application) { options ->
                options.dsn = dsn
                options.release = "${application.packageName}@${AppVersionConfig.VERSION_NAME}+${AppVersionConfig.VERSION_CODE}"
                options.environment = SentryConfig.ENVIRONMENT
                options.isSendDefaultPii = false
                // Client reports / module list: undisclosed telemetry, pin off.
                options.isSendClientReports = false
                options.isSendModules = false
                options.isAttachScreenshot = false
                options.isAttachViewHierarchy = false
                options.tracesSampleRate = 0.0
                options.setMaxBreadcrumbs(50)
                options.setIgnoredErrors(SentryEventSanitizer.ignoredIssueText)
                options.setIgnoredTransactions(SentryEventSanitizer.ignoredIssueText)
                // Pin privacy/perf-relevant base options instead of inheriting
                // SDK defaults an upgrade could change (C5/C6): no session
                // tracking (usage telemetry, not crash reporting), no thread
                // dumps, deduplication on, small bounded envelope cache, short
                // flush/shutdown. Android-specific auto-breadcrumb/ANR toggles
                // are not pinned here (their API could not be verified in this
                // environment); beforeBreadcrumb/beforeSend scrubbing below
                // covers whatever they emit.
                options.isEnableAutoSessionTracking = false
                options.isAttachThreads = false
                options.isAttachStacktrace = false
                options.isEnableDeduplication = true
                options.sampleRate = 1.0
                options.maxCacheItems = 10
                options.flushTimeoutMillis = 2_000L
                options.shutdownTimeoutMillis = 2_000L
                options.setTraceOptionsRequests(false)
                options.setEnableAutoActivityLifecycleTracing(false)
                options.setEnableTimeToFullDisplayTracing(false)
                options.setEnableFramesTracking(false)
                options.setEnablePerformanceV2(false)
                options.setEnableNetworkEventBreadcrumbs(false)
                options.setReportHistoricalAnrs(false)
                options.setAttachAnrThreadDump(false)
                options.beforeSend = SentryOptions.BeforeSendCallback { event, _ ->
                    SentryEventSanitizer.sanitize(event)
                }
                options.beforeBreadcrumb = SentryOptions.BeforeBreadcrumbCallback { breadcrumb, _ ->
                    SentryEventSanitizer.sanitizeBreadcrumb(breadcrumb)
                }
            }
        }.isSuccess && Sentry.isEnabled()
        if (!initialized) return

        packageName = application.packageName
        applyScopeTags()
        active = true
    }

}
