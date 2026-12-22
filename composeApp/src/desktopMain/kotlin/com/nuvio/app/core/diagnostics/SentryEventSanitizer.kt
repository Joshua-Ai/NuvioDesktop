package com.nuvio.app.core.diagnostics

import io.sentry.Breadcrumb
import io.sentry.SentryEvent
import io.sentry.protocol.SentryStackTrace

/**
 * Last line of defence before an event leaves the device (swarm3/sentry.md C1).
 *
 * The settings dialog promises passwords, access tokens and stream-URL values
 * are not sent. Nulling request/user/serverName alone did not keep that
 * promise: exception messages routinely embed absolute paths (with the OS
 * username), full URLs (addon/debrid/stream URLs carry config tokens in path
 * segments, not just the query), emails and token-like strings, and
 * breadcrumbs/extras/tags/contexts were uploaded raw.
 *
 * Everything textual that can carry user data is scrubbed here, in
 * beforeSend *and* beforeBreadcrumb (breadcrumbs are scrubbed again as part
 * of the event). URLs are reduced to scheme + host; home directories,
 * emails, `key=value` credentials, bearer/JWT tokens and long token-like
 * runs are redacted. Stack frames keep module/function/line but lose
 * absolute paths, local vars and source context.
 *
 * An identical copy lives in the other platform source set (Sentry SDK types
 * are not available to commonMain); keep the two in sync.
 */
internal object SentryEventSanitizer {
    val ignoredIssueText = listOf(
        "Large HTTP payload",
        "File IO on Main Thread",
    )

    fun sanitize(event: SentryEvent): SentryEvent? {
        if (shouldDrop(event)) return null
        event.request = null
        event.user = null
        event.serverName = null
        event.unknown?.clear()
        event.message?.let { message ->
            message.formatted = scrubText(message.formatted)
            message.message = scrubText(message.message)
            message.params = message.params?.map { scrubText(it).orEmpty() }
        }
        event.transaction = scrubText(event.transaction)
        event.logger = scrubText(event.logger)
        event.fingerprints = event.fingerprints?.map { scrubText(it).orEmpty() }
        event.exceptions?.forEach { exception ->
            exception.value = scrubText(exception.value)
            exception.mechanism?.let { mechanism ->
                mechanism.description = scrubText(mechanism.description)
                mechanism.helpLink = scrubText(mechanism.helpLink)
                mechanism.data = scrubMap(mechanism.data)
                mechanism.meta = scrubMap(mechanism.meta)
            }
            scrubStackTrace(exception.stacktrace)
        }
        event.threads?.forEach { thread ->
            thread.name = scrubText(thread.name)
            thread.heldLocks = null
            scrubStackTrace(thread.stacktrace)
        }
        event.breadcrumbs?.forEach(::sanitizeBreadcrumb)
        event.extras = scrubMap(event.extras)
        event.tags = event.tags?.entries?.associate { (key, value) ->
            // Keys are scrubbed too: a token/URL used as a key otherwise
            // leaves verbatim (sentry-final C4).
            (scrubText(key) ?: key) to scrubText(value).orEmpty()
        }
        event.contexts?.device?.let { device ->
            // Device name is user-chosen ("Joshua's PC"); id is a stable identifier.
            device.name = null
            device.id = null
        }
        return event
    }

    fun sanitizeBreadcrumb(breadcrumb: Breadcrumb): Breadcrumb {
        breadcrumb.message = scrubText(breadcrumb.message)
        breadcrumb.type = scrubText(breadcrumb.type)
        breadcrumb.category = scrubText(breadcrumb.category)
        // Breadcrumb.data is read-only in the Sentry SDK (getData only,
        // plus setData/removeData per key), so scrub it in place rather
        // than assigning a scrubbed copy.
        breadcrumb.data?.let { data ->
            val scrubbedData = scrubMap(data)
            data.keys.toList().forEach(breadcrumb::removeData)
            scrubbedData?.forEach { (key, value) -> breadcrumb.setData(key, value) }
        }
        breadcrumb.unknown?.clear()
        return breadcrumb
    }

    private fun scrubStackTrace(stackTrace: SentryStackTrace?) {
        stackTrace?.frames?.forEach { frame ->
            frame.absPath = null
            frame.filename = frame.filename?.let {
                scrubText(it.substringAfterLast('/').substringAfterLast('\\'))
            }
            frame.vars = null
            frame.preContext = null
            frame.postContext = null
            frame.contextLine = null
        }
        stackTrace?.unknown?.clear()
    }

    private fun scrubMap(map: Map<String, Any>?): MutableMap<String, Any>? =
        map?.entries?.associateTo(mutableMapOf()) { (key, value) ->
            (scrubText(key) ?: key) to scrubValue(key, value)
        }

    private fun scrubValue(key: String, value: Any): Any = when {
        // Keys that are sensitive by name never leave, whatever the value.
        SensitiveKey.containsMatchIn(key) -> REDACTED
        // URL paths carry tokens in segments; a bare path is never safe.
        key.equals("path", ignoreCase = true) -> REDACTED
        value is String -> scrubText(value).orEmpty()
        value is Map<*, *> -> value.entries.associate { (k, v) ->
            (scrubText(k.toString()) ?: k.toString()) to
                (v?.let { scrubValue(k.toString(), it) } ?: REDACTED)
        }
        // Recurse fully: nested maps/iterables inside a list were passed
        // through raw before (C4).
        value is Iterable<*> -> value.map { item ->
            item?.let { scrubValue("", it) } ?: REDACTED
        }
        value is Array<*> -> value.map { item ->
            item?.let { scrubValue("", it) } ?: REDACTED
        }
        else -> value
    }

    internal fun scrubText(text: String?): String? {
        // takeIf gives a definitely-non-null String to mutate; a plain
        // `var result = text` infers String? and every replace below
        // becomes an unsafe call.
        var result = text?.takeIf { it.isNotEmpty() } ?: return text
        // Literal home directory / username first, before generic rules
        // mangle the path into something they no longer match.
        homeDir?.let { result = result.replace(it, "~") }
        userName?.let { name ->
            result = result.replace(
                Regex("""(?i)([\\/]Users[\\/]|/home/)${Regex.escape(name)}(?=[\\/]|$)"""),
                "$1$userPlaceholder",
            )
        }
        // Auth schemes first: "Authorization: Basic <cred>" otherwise has
        // only "Basic" consumed as the key-value value, leaving the
        // credential behind (C4).
        result = BearerToken.replace(result, "Bearer $REDACTED")
        result = BasicToken.replace(result, "Basic $REDACTED")
        result = KeyValueSecret.replace(result) { "${it.groupValues[1]}=$REDACTED" }
        result = Jwt.replace(result, REDACTED)
        result = MagnetUri.replace(result, REDACTED)
        result = DataUri.replace(result, REDACTED)
        result = FileUri.replace(result, REDACTED_PATH)
        result = Url.replace(result) { match ->
            val scheme = match.groupValues[1]
            // Host only: drop userinfo, port, path, query and fragment --
            // tokens live in path segments on addon/debrid/stream URLs.
            val authority = match.groupValues[2].substringAfterLast('@')
            val host = if (authority.startsWith("[")) {
                authority.substringBefore(']') + "]"
            } else {
                authority.substringBefore(':')
            }
            "$scheme://$host/$REDACTED"
        }
        result = Email.replace(result, REDACTED)
        result = WindowsPath.replace(result, REDACTED_PATH)
        result = UncPath.replace(result, REDACTED_PATH)
        // Whole tail, not just the username: "/home/<user>/Movies/Title.mkv"
        // leaked the filename/title before (C4).
        result = UnixAbsolutePath.replace(result, REDACTED_PATH)
        result = LongTokenRun.replace(result, REDACTED)
        return result
    }

    private fun shouldDrop(event: SentryEvent): Boolean =
        eventText(event).any { text ->
            ignoredIssueText.any { ignored ->
                text.contains(ignored, ignoreCase = true)
            }
        }

    private fun eventText(event: SentryEvent): List<String> {
        val values = mutableListOf<String>()
        event.message?.formatted?.let(values::add)
        event.message?.message?.let(values::add)
        event.logger?.let(values::add)
        event.transaction?.let(values::add)
        event.exceptions?.forEach { exception ->
            exception.type?.let(values::add)
            exception.value?.let(values::add)
        }
        return values
    }

    private const val REDACTED = "[redacted]"
    private const val REDACTED_PATH = "[path]"
    private const val userPlaceholder = "[user]"

    private val homeDir: String? =
        System.getProperty("user.home")?.takeIf { it.length > 1 }
    private val userName: String? =
        System.getProperty("user.name")?.takeIf { it.isNotBlank() }

    private val SensitiveKey = Regex(
        "(?i)password|passwd|pwd|secret|token|api[_-]?key|authorization|cookie|credential|session|bearer|jwt|private[_-]?key",
    )
    // Quote-tolerant so JSON shapes ('"access_token": "x"') match too.
    private val KeyValueSecret = Regex(
        """(?i)["']?\b(password|passwd|pwd|secret|client[_-]?secret|access[_-]?token|refresh[_-]?token|token|api[_-]?key|authorization|cookie|session|sig|signature)["']?\s*[:=]\s*(?:"[^"]*"|'[^']*'|[^\s,;]+)""",
    )
    private val BearerToken = Regex("""(?i)\bBearer\s+[A-Za-z0-9._\-+/=]+""")
    private val BasicToken = Regex("""(?i)\bBasic\s+(?=[A-Za-z0-9+/=]*[0-9+/=])[A-Za-z0-9+/=]{4,}""")
    private val Jwt = Regex("""\beyJ[A-Za-z0-9_\-]+\.[A-Za-z0-9_\-]+\.[A-Za-z0-9_\-]+""")
    // Non-http schemes included: stremio://, content://, ws:// etc. carry
    // the same path/query tokens as https addon URLs.
    private val Url = Regex(
        """(?i)\b(https?|ftp|wss?|rtsp|rtmp|stremio|nuvio|content|android\.resource)://([^\s"'<>()\[\]/\\?#]+)(?:[^\s"'<>()\[\]]*)""",
    )
    // magnet:?xt=...&dn=<title> has no authority; the whole URI goes.
    private val MagnetUri = Regex("""(?i)\bmagnet:\?[^\s"'<>]+""")
    // data: URIs can embed whole documents/tokens after the comma.
    private val DataUri = Regex("""(?i)\bdata:[^,\s"']*,[^\s"']+""")
    private val FileUri = Regex("""(?i)\bfile://[^\s"'<>]+""")
    private val Email = Regex("""\b[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}\b""")
    // Backslash and forward-slash Windows paths ("C:/Users/...").
    private val WindowsPath = Regex("""\b[A-Za-z]:[\\/][^\s"']*""")
    private val UncPath = Regex("""\\\\[^\s"']+""")
    private val UnixAbsolutePath = Regex(
        """/(?:home|Users|mnt|media|Volumes|private|var|tmp|opt|srv|data)(?:/[^\s"']*)?""",
    )
    // 32+ chars of token alphabet (incl. base64 +/=) with no spaces:
    // API keys, hashes, ids.
    private val LongTokenRun = Regex(
        """(?<![A-Za-z0-9_\-+/=])[A-Za-z0-9_\-+/=]{32,}(?![A-Za-z0-9_\-+/=])""",
    )
}
