package com.nuvio.app.core.logging

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Desktop caps are deliberately smaller than Enhanced's 3,000 x 2,000:
// the Surface Go 2 is a first-class target and this buffer only exists
// for short-lived debugging sessions.
private const val MAX_LOG_ENTRIES = 1_000
private const val MAX_LOG_MESSAGE_CHARS = 1_000
private const val MAX_LOG_TAG_CHARS = 64

internal expect fun currentInAppLogTimestamp(): String

enum class InAppLogLevel(val label: String) {
    Debug("Debug"),
    Info("Info"),
    Warn("Warn"),
    Error("Error"),
}

data class InAppLogEntry(
    val timestamp: String,
    val level: InAppLogLevel,
    val tag: String,
    val category: String,
    val message: String,
    val line: String,
)

/**
 * In-memory debug log ring buffer shown from Settings -> Advanced -> Debugging.
 *
 * Ported from NuvioMobile-Enhanced with desktop hardening:
 * - Capture is OFF by default (session-only toggle, never persisted), so the
 *   hot path is a single boolean check and nothing is retained unasked.
 * - Process-local only: entries are never written to disk.
 * - Every message and tag is redacted before storage (tokens, passwords,
 *   authorization/cookie headers, credentialed URLs, JWTs), so the viewer
 *   and clipboard copy can never surface a secret that a call site logged.
 * - Hard-capped ring: at most [maxRetainedEntries] entries of at most
 *   [MAX_LOG_MESSAGE_CHARS] chars; oldest entries are evicted.
 */
object InAppLogger {
    val maxRetainedEntries: Int = MAX_LOG_ENTRIES

    private val lock = SynchronizedObject()
    private val buffer = ArrayDeque<InAppLogEntry>(MAX_LOG_ENTRIES)
    private val _entries = MutableStateFlow<List<InAppLogEntry>>(emptyList())
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    private val _captureEnabled = MutableStateFlow(false)

    val entries: StateFlow<List<InAppLogEntry>> = _entries.asStateFlow()

    /** Text-only view, kept for parity with the Enhanced API. */
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    /** Whether log capture is on. Defaults to false; not persisted. */
    val captureEnabled: StateFlow<Boolean> = _captureEnabled.asStateFlow()

    fun setCaptureEnabled(enabled: Boolean) {
        val wasEnabled = _captureEnabled.value
        _captureEnabled.value = enabled
        // One switch owns the whole pipeline: capture on lowers the Kermit
        // floor to Debug and forwards Kermit + mpv lines here (see
        // LoggingConfig / NativePlayerController.onPlayerLog); capture off
        // restores the Warn floor so debug/info lambdas are never evaluated
        // and this buffer costs a single boolean check per call.
        LoggingConfig.onCaptureEnabledChanged(enabled)
        if (enabled && !wasEnabled) {
            append(InAppLogLevel.Info, "App", "Debug log capture enabled")
        }
    }

    fun debug(tag: String, message: String) = log(InAppLogLevel.Debug, tag, message)
    fun info(tag: String, message: String) = log(InAppLogLevel.Info, tag, message)
    fun warn(tag: String, message: String) = log(InAppLogLevel.Warn, tag, message)
    fun error(tag: String, message: String) = log(InAppLogLevel.Error, tag, message)

    fun log(level: InAppLogLevel, tag: String, message: String) {
        if (!_captureEnabled.value) return
        append(level, tag, message)
    }

    fun logMpv(platform: String, prefix: String, level: String, message: String) {
        if (!_captureEnabled.value) return
        val normalizedLevel = when (level.trim().lowercase()) {
            "fatal", "error" -> InAppLogLevel.Error
            "warn", "warning" -> InAppLogLevel.Warn
            "info", "status" -> InAppLogLevel.Info
            else -> InAppLogLevel.Debug
        }
        val tag = buildString {
            append("MPV")
            val safePlatform = platform.trim()
            if (safePlatform.isNotEmpty()) {
                append('/')
                append(safePlatform)
            }
            val safePrefix = prefix.trim()
            if (safePrefix.isNotEmpty()) {
                append('/')
                append(safePrefix)
            }
        }
        append(normalizedLevel, tag, message)
    }

    /**
     * Strip credentials and the whole query/fragment from a URL before it is
     * logged. Query strings routinely carry tokens and signed-URL parameters,
     * so none of it is retained.
     */
    fun redactUrl(url: String?, maxLength: Int = 180): String {
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty()) return "<empty>"

        val withoutQuery = raw.substringBefore('?').substringBefore('#')
        val schemeSeparator = withoutQuery.indexOf("://")
        val withoutCredentials = if (schemeSeparator >= 0) {
            val prefix = withoutQuery.take(schemeSeparator + 3)
            val rest = withoutQuery.drop(schemeSeparator + 3)
            val slashIndex = rest.indexOf('/')
            val authority = if (slashIndex >= 0) rest.take(slashIndex) else rest
            val path = if (slashIndex >= 0) rest.drop(slashIndex) else ""
            prefix + authority.substringAfter('@') + path
        } else {
            withoutQuery
        }
        val withoutPathCredentials =
            XTREAM_PATH_REGEX.replace(withoutCredentials) { "${it.groupValues[1]}***/***/" }
        return if (withoutPathCredentials.length <= maxLength) {
            withoutPathCredentials
        } else {
            withoutPathCredentials.take(maxLength) + "…"
        }
    }

    /** Header names only — values (Authorization, Cookie, ...) never logged. */
    fun headerKeys(headers: Map<String, String>?): String {
        val keys = headers.orEmpty().keys
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .sortedBy { it.lowercase() }
        return keys.joinToString(separator = ",").ifBlank { "none" }
    }

    fun throwableSummary(error: Throwable): String {
        val type = error::class.simpleName ?: "Throwable"
        val message = redact(error.message?.trim().orEmpty())
        return if (message.isBlank()) type else "$type: $message"
    }

    fun dump(): String = entries.value.joinToString(separator = "\n") { it.line }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            publishLocked()
        }
    }

    private fun append(level: InAppLogLevel, tag: String, message: String) {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return
        // Redact before truncation so a secret straddling the cap cannot
        // survive as a recognizable prefix.
        val redacted = redact(trimmed)
        val cappedMessage = if (redacted.length <= MAX_LOG_MESSAGE_CHARS) {
            redacted
        } else {
            redacted.take(MAX_LOG_MESSAGE_CHARS) + "… (+${redacted.length - MAX_LOG_MESSAGE_CHARS} chars)"
        }
        val safeTag = redact(tag.trim()).take(MAX_LOG_TAG_CHARS).ifEmpty { "App" }
        val timestamp = currentInAppLogTimestamp()
        val line = "$timestamp [${level.label}] [$safeTag] $cappedMessage"
        synchronized(lock) {
            if (buffer.size >= MAX_LOG_ENTRIES) buffer.removeFirst()
            buffer.addLast(
                InAppLogEntry(
                    timestamp = timestamp,
                    level = level,
                    tag = safeTag,
                    category = deriveCategory(safeTag),
                    message = cappedMessage,
                    line = line,
                ),
            )
            publishLocked()
        }
    }

    private fun publishLocked() {
        val snapshot = buffer.toList()
        _entries.value = snapshot
        _lines.value = snapshot.map { it.line }
    }

    private fun deriveCategory(tag: String): String {
        val root = tag.substringBefore('/').substringBefore(':').trim()
        return when (root.lowercase()) {
            "mpv", "exoplayer", "player", "p2p", "pip" -> "Player"
            "streams", "stream", "debrid" -> "Streams"
            "addons", "addon" -> "Addon"
            "plugins", "plugin", "pluginruntime" -> "Plugin"
            "metadata", "tmdb", "mdblist", "trakt" -> "Metadata"
            "network", "http", "datasource", "supabase" -> "Network"
            "app", "application", "deeplink", "sync", "auth", "profile" -> "App"
            else -> root.replaceFirstChar { it.uppercase() }.ifEmpty { "Other" }
        }
    }

    /**
     * Best-effort secret scrubbing for free-form log text. Applied to every
     * stored entry; call sites should still prefer [redactUrl]/[headerKeys]
     * and avoid logging secrets in the first place.
     */
    internal fun redact(text: String): String {
        if (text.isEmpty()) return text
        var result = text
        result = AUTHORIZATION_REGEX.replace(result) { "${it.groupValues[1]}***" }
        result = COOKIE_REGEX.replace(result) { "${it.groupValues[1]}***" }
        result = CREDENTIALED_URL_REGEX.replace(result) { "${it.groupValues[1]}***@" }
        result = JSON_SECRET_REGEX.replace(result) { "${it.groupValues[1]}***${it.groupValues[2]}" }
        result = KEY_VALUE_SECRET_REGEX.replace(result) { "${it.groupValues[1]}${it.groupValues[2]}***" }
        result = QUERY_SECRET_REGEX.replace(result) { "${it.groupValues[1]}***" }
        result = BEARER_BASIC_REGEX.replace(result) { "${it.groupValues[1]} ***" }
        result = JWT_REGEX.replace(result, "***")
        // Xtream-style credentials live in path segments, not the query:
        // /live/<user>/<pass>/<id>.ts (also movie/series/timeshift).
        result = XTREAM_PATH_REGEX.replace(result) { "${it.groupValues[1]}***/***/" }
        // magnet:?xt=...&dn=<title> identifies the content being fetched.
        result = MAGNET_REGEX.replace(result, "***")
        result = PREFIXED_TOKEN_REGEX.replace(result, "***")
        result = EMAIL_REGEX.replace(result, "***")
        // OS username in home paths (support copies of this log are shared).
        result = HOME_USER_REGEX.replace(result) { "${it.groupValues[1]}***" }
        return result
    }

    // "Authorization: Bearer abc", "authorization=abc"
    private val AUTHORIZATION_REGEX =
        Regex("""(?i)\b(authorization\s*[:=]\s*)(?:bearer|basic|token)?\s*[^\s,;"']+""")

    // Cookie values run to end of line ("a=1; session=...").
    private val COOKIE_REGEX =
        Regex("""(?i)\b((?:set-)?cookie\s*[:=]\s*)[^\n]+""")

    // scheme://user:password@host -> scheme://***@host
    private val CREDENTIALED_URL_REGEX =
        Regex("""(?i)\b([a-z][a-z0-9+.\-]*://)[^/\s@]+@""")

    private val SECRET_KEYS =
        "password|passwd|pwd|passphrase|access[_-]?token|refresh[_-]?token|id[_-]?token|" +
            "auth[_-]?token|token|api[_-]?key|x-api-key|apikey|client[_-]?secret|secret|" +
            "private[_-]?key|credential\\w*|session[_-]?(?:id|token|key)|session|auth"

    // "password":"hunter2"
    private val JSON_SECRET_REGEX =
        Regex("""(?i)("(?:$SECRET_KEYS)"\s*:\s*")[^"]*(")""")

    // password=hunter2, token: abc, api_key="abc" (stops at & so other
    // query parameters stay readable)
    private val KEY_VALUE_SECRET_REGEX =
        Regex("""(?i)\b($SECRET_KEYS)["']?(\s*[:=]\s*)("[^"]*"|'[^']*'|[^\s,;&\]}]+)""")

    // Bare query keys that are only secret in a URL: ?key=..., &sig=...
    // (username included: Xtream get.php?username=..&password=.. pairs).
    private val QUERY_SECRET_REGEX =
        Regex("""(?i)([?&](?:key|sig|signature|expires|policy|username|user)=)[^&\s]+""")

    private val BEARER_BASIC_REGEX =
        Regex("""(?i)\b(bearer|basic)\s+[A-Za-z0-9._~+/=\-]{8,}""")

    private val XTREAM_PATH_REGEX =
        Regex("""(?i)(/(?:live|movie|series|timeshift)/)[^/\s]+/[^/\s]+/""")

    private val MAGNET_REGEX = Regex("""(?i)\bmagnet:\?[^\s"'<>]+""")

    // Well-known API-token prefixes, secret even without a key name.
    private val PREFIXED_TOKEN_REGEX =
        Regex("""\b(?:sk|ghp|gho|ghu|ghs|ghr|glpat|xox[baprs])[-_][A-Za-z0-9_\-]{8,}""")

    private val EMAIL_REGEX =
        Regex("""\b[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}\b""")

    private val HOME_USER_REGEX =
        Regex("""(?i)([\\/]Users[\\/]|/home/)[^\\/\s"']+""")

    private val JWT_REGEX =
        Regex("""\beyJ[A-Za-z0-9_\-]{8,}\.[A-Za-z0-9_\-]{8,}\.[A-Za-z0-9_\-]{4,}\b""")
}

/**
 * Small Swift/Java friendly facade, kept for parity with Enhanced.
 * Swift calls this as InAppLogBridge.shared.* from MPVPlayerBridge.swift.
 */
object InAppLogBridge {
    fun debug(tag: String, message: String) = InAppLogger.debug(tag, message)
    fun info(tag: String, message: String) = InAppLogger.info(tag, message)
    fun warn(tag: String, message: String) = InAppLogger.warn(tag, message)
    fun error(tag: String, message: String) = InAppLogger.error(tag, message)

    fun mpv(platform: String, prefix: String, level: String, message: String) {
        InAppLogger.logMpv(platform = platform, prefix = prefix, level = level, message = message)
    }
}
