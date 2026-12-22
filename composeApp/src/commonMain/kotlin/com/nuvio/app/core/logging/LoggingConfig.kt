package com.nuvio.app.core.logging

import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import co.touchlab.kermit.platformLogWriter
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Single owner of Kermit configuration (audit: swarm3/logging-perf.md C1+C6).
 *
 * Before this existed nothing configured Kermit anywhere, so every
 * `log.d`/`log.i` lambda in the app was evaluated and written synchronously
 * to the platform sink (stdout on desktop — on the caller's thread, EDT
 * included during scrubbing) even in packaged builds with no console.
 *
 * Policy:
 * - Normal run: minimum severity [Severity.Warn]. Kermit's lambda API is
 *   lazy, so debug/info call sites below the floor cost one comparison and
 *   their message strings are never built.
 * - Debug capture on (Settings -> Advanced -> Debugging): floor drops to
 *   [Severity.Debug] and lines are forwarded into [InAppLogger]'s ring
 *   buffer. The platform writer stays Warn-gated during capture so turning
 *   capture on does not also flood stdout/Logcat/OSLog.
 * - Capture off again: floor returns to Warn and the in-app writer reports
 *   not-loggable, so capture costs nothing while off.
 * - [verboseOverride] (desktop `NUVIO_DEBUG=1` / `-Dnuvio.debug=true`) keeps
 *   the floor at Debug and lets the platform writer see everything, for
 *   terminal debugging without the in-app viewer.
 */
object LoggingConfig {
    private val lock = SynchronizedObject()
    private var installed = false
    private var verboseOverride = false

    /** Idempotent; safe to call from every entry point. */
    fun install(verboseOverride: Boolean = false) {
        synchronized(lock) {
            if (verboseOverride) this.verboseOverride = true
            if (!installed) {
                installed = true
                Logger.setLogWriters(PlatformLogWriter, InAppLogWriter)
            }
            applyMinSeverityLocked()
        }
    }

    /**
     * Called by [InAppLogger.setCaptureEnabled] so the Settings toggle is
     * the one switch that lowers/restores the floor. Installs on first use
     * so the toggle works even if an entry point forgot [install].
     */
    internal fun onCaptureEnabledChanged(enabled: Boolean) {
        synchronized(lock) {
            if (!installed) {
                installed = true
                Logger.setLogWriters(PlatformLogWriter, InAppLogWriter)
            }
            applyMinSeverityLocked(captureEnabled = enabled)
        }
    }

    private fun applyMinSeverityLocked(
        captureEnabled: Boolean = InAppLogger.captureEnabled.value,
    ) {
        Logger.setMinSeverity(
            if (verboseOverride || captureEnabled) Severity.Debug else Severity.Warn,
        )
    }

    /**
     * Platform sink (stdout/Logcat/OSLog), Warn-gated unless the verbose
     * override is on. Without this gate, lowering the floor for in-app
     * capture would re-enable the synchronous stdout writes capture is
     * meant to replace.
     */
    private object PlatformLogWriter : LogWriter() {
        private val delegate: LogWriter by lazy { platformLogWriter() }

        override fun isLoggable(tag: String, severity: Severity): Boolean =
            verboseOverride || severity >= Severity.Warn

        override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
            if (!isLoggable(tag, severity)) return
            // Warn+ lines reach stdout/Logcat/OSLog, which users paste into
            // bug reports: redact exactly like the in-app viewer. The raw
            // throwable is never forwarded -- its message (and causes')
            // routinely embeds credentialed URLs, and the platform writer
            // would print it verbatim with the stack trace. A redacted
            // one-line summary per cause level replaces it.
            val text = buildString {
                append(InAppLogger.redact(message))
                var cause = throwable
                var depth = 0
                while (cause != null && depth < 4) {
                    append(" (").append(InAppLogger.throwableSummary(cause)).append(')')
                    cause = cause.cause
                    depth++
                }
            }
            delegate.log(severity, text, tag, null)
        }
    }

    /**
     * Forwards Kermit lines into the in-app debug viewer. Reports
     * not-loggable while capture is off, so it adds no per-call work then
     * (and the Warn floor already drops debug/info before writers run).
     * Redaction/capping happen inside [InAppLogger]; throwables are reduced
     * to a one-line summary so a retry loop cannot fill the ring with
     * stack traces.
     */
    private object InAppLogWriter : LogWriter() {
        override fun isLoggable(tag: String, severity: Severity): Boolean =
            InAppLogger.captureEnabled.value

        override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
            if (!InAppLogger.captureEnabled.value) return
            val level = when (severity) {
                Severity.Verbose, Severity.Debug -> InAppLogLevel.Debug
                Severity.Info -> InAppLogLevel.Info
                Severity.Warn -> InAppLogLevel.Warn
                Severity.Error, Severity.Assert -> InAppLogLevel.Error
            }
            val text = if (throwable == null) {
                message
            } else {
                "$message (${InAppLogger.throwableSummary(throwable)})"
            }
            InAppLogger.log(level, tag, text)
        }
    }
}
