package com.nuvio.app.features.plugins.runtime.network

import co.touchlab.kermit.Logger
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.asyncFunction
import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.core.network.isBlockedUntrustedHost
import com.nuvio.app.core.network.untrustedUrlHost
import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.plugins.runtime.PLUGIN_TIMEOUT_MS
import com.nuvio.app.features.plugins.runtime.host.HostModule
import com.nuvio.app.features.plugins.runtime.host.TMDB_KEY_PLACEHOLDER
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import kotlin.time.TimeMark
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

private const val MAX_FETCH_HEADER_VALUE_CHARS = 8 * 1024
private const val MAX_FETCH_BODY_CHARS = 2 * 1024 * 1024
private const val MAX_FETCH_HEADERS = 64
private const val MAX_FETCH_REDIRECTS = 5
private val AllowedMethods = setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
private val RedirectStatuses = setOf(301, 302, 303, 307, 308)
private val ForbiddenHeaders = setOf(
    "host", "content-length", "connection", "transfer-encoding", "te", "trailer", "upgrade",
)
private val AbsoluteUrlScheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")
private val SchemeLikePrefix = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

/** Host of an http(s) URL; see [untrustedUrlHost] for parser-disagreement rules. */
internal fun pluginFetchHost(url: String): String? = untrustedUrlHost(url)

/**
 * Plugin JS is untrusted remote code: it may only fetch public http(s)
 * destinations. Loopback/private/link-local/reserved literals, local
 * names and non-canonical numeric IP forms are refused (checked again
 * on every redirect hop) via the shared [isBlockedUntrustedHost].
 *
 * The guard parses by hand while the fetch goes through OkHttp, so any
 * input the two parsers could disagree on is refused outright instead
 * of being classified: backslash anywhere (OkHttp treats it as `/` in
 * http(s) URLs, so `https://127.0.0.1\@public.example/` would be
 * classified by the wrong host), whitespace/control characters (OkHttp
 * strips tab/newline), and userinfo (no plugin fetch needs embedded
 * credentials, and `https://public.example@api.themoviedb.org/`-style
 * authorities are exactly where host confusion bites).
 */
internal fun requirePluginFetchUrlAllowed(url: String) {
    require(url.none { it == '\\' || it <= ' ' || it == '\u007F' }) {
        "Plugin fetch URL contains forbidden characters"
    }
    val scheme = url.substringBefore("://", "").lowercase()
    require(scheme == "http" || scheme == "https") { "Plugin fetch scheme not allowed" }
    require('@' !in pluginFetchAuthority(url)) { "Plugin fetch URL must not contain userinfo" }
    val host = pluginFetchHost(url) ?: throw IllegalArgumentException("Plugin fetch URL has no host")
    require(!isBlockedPluginFetchHost(host)) { "Plugin fetch to local/private addresses is blocked" }
}

internal fun isBlockedPluginFetchHost(host: String): Boolean =
    // *.localhost resolves to loopback (RFC 6761 / browser + resolver
    // special-casing) but is neither `localhost` nor a local suffix the
    // shared guard lists, so block it here.
    host == "localhost" || host.endsWith(".localhost") || isBlockedUntrustedHost(host)

/** Authority component of an absolute URL, or "" when there is none. */
private fun pluginFetchAuthority(url: String): String {
    val schemeEnd = url.indexOf("://")
    if (schemeEnd <= 0) return ""
    return url.substring(schemeEnd + 3)
        .substringBefore('/').substringBefore('?').substringBefore('#')
}

/**
 * True only when the real TMDB key may be substituted into [url] (and
 * into its headers/body): https to exactly `api.themoviedb.org` on the
 * default port, with no userinfo. Scheme-blind substitution sent the
 * (possibly user-custom) key in plaintext over
 * `http://api.themoviedb.org/…`; a non-default port or embedded
 * userinfo is not the TMDB API endpoint the key belongs to, so the
 * placeholder is stripped there instead. Checked per redirect hop.
 */
internal fun isTmdbKeySubstitutionAllowed(url: String): Boolean {
    if (url.substringBefore("://", "").lowercase() != "https") return false
    if (pluginFetchHost(url) != "api.themoviedb.org") return false
    val authority = pluginFetchAuthority(url)
    if ('@' in authority || '\\' in authority) return false
    val port = authority.substringAfterLast(':', "")
    return ':' !in authority || port == "443"
}

private const val FETCH_TRUNCATION_SUFFIX = "\n...[truncated]"

/**
 * [deadline] is the scrape/settings budget end: every request (each
 * redirect hop) gets only the time remaining, so sequential fetches cannot
 * stretch a scrape past its budget. Note the desktop httpRequestRaw still
 * uses blocking OkHttp execute() — this timeout stops waiting and cancels
 * the coroutine, but the socket itself is bounded by OkHttp's own timeouts
 * until that call becomes cancellable in AddonPlatform.
 */
internal class FetchBridge(
    private val deadline: TimeMark? = null,
) : HostModule {
    private val log = Logger.withTag("PluginRuntime")
    private val json = Json { ignoreUnknownKeys = true }

    override fun register(runtime: QuickJs) {
        runtime.asyncFunction("__native_fetch") { args ->
            val url = args.getOrNull(0)?.toString() ?: ""
            val method = args.getOrNull(1)?.toString() ?: "GET"
            val headersJson = args.getOrNull(2)?.toString() ?: "{}"
            val bodyKind = args.getOrNull(3)?.toString() ?: "none"
            val body = args.getOrNull(4)?.toString() ?: ""
            val followRedirects = args.getOrNull(5) as? Boolean ?: true
            try {
                performNativeFetch(url, method, headersJson, bodyKind, body, followRedirects)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                // Host only: plugin fetch URLs can carry API keys in path/query.
                log.e { "Fetch bridge error for $method host=${url.substringAfter("://", url).substringBefore('/').substringBefore('?').substringAfterLast('@')} (${t::class.simpleName})" }
                JsonObject(
                    mapOf(
                        "ok" to JsonPrimitive(false),
                        "status" to JsonPrimitive(0),
                        "statusText" to JsonPrimitive(t.message ?: "Fetch failed"),
                        "url" to JsonPrimitive(url),
                        "body" to JsonPrimitive(""),
                        "bodyBase64" to JsonPrimitive(""),
                        "headers" to JsonObject(emptyMap()),
                    ),
                ).toString()
            }
        }
    }

    private suspend fun performNativeFetch(
        url: String,
        method: String,
        headersJson: String,
        bodyKind: String,
        body: String,
        followRedirects: Boolean,
    ): String {
        require(body.length <= MAX_FETCH_BODY_CHARS) { "Plugin fetch body too large" }
        val normalizedMethod = method.trim().uppercase()
        require(normalizedMethod in AllowedMethods) { "Plugin fetch method not allowed" }
        val headers = parseHeaders(headersJson)
            .filterKeys { it.isNotBlank() && it.lowercase() !in ForbiddenHeaders }
            .filterValues { value -> value.none { it == '\r' || it == '\n' || it == '\u0000' } }
            .entries.take(MAX_FETCH_HEADERS)
            .associate { it.key to it.value }
            .toMutableMap()
        if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            headers["User-Agent"] = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36" +
                " Nuvio/${AppVersionConfig.VERSION_NAME.ifBlank { "dev" }}"
        }

        // Redirects are followed manually so every hop is re-validated:
        // automatic following would let a public URL bounce the request
        // (with plugin-chosen headers/body) into the LAN/loopback.
        var currentUrl = url
        var currentMethod = normalizedMethod
        var currentBody = if (bodyKind == "text") body else ""
        var currentBodyBytes = decodeBinaryBody(bodyKind, body)
        var redirects = 0
        while (true) {
            requirePluginFetchUrlAllowed(currentUrl)
            val isTmdb = isTmdbKeySubstitutionAllowed(currentUrl)
            val requestUrl = substituteTmdbKey(currentUrl, isTmdb)
            val requestHeaders = headers.mapValues { (_, value) -> substituteTmdbKey(value, isTmdb) }
            val requestBody = substituteTmdbKey(currentBody, isTmdb)
            val remainingMs = deadline?.let { -it.elapsedNow().inWholeMilliseconds }
            if (remainingMs != null && remainingMs <= 0L) {
                error("Scraper time limit reached")
            }
            val response = withTimeout(remainingMs ?: PLUGIN_TIMEOUT_MS) {
                httpRequestRaw(
                    method = currentMethod,
                    url = requestUrl,
                    headers = requestHeaders,
                    body = requestBody,
                    followRedirects = false,
                    bodyBytes = currentBodyBytes,
                )
            }
            val location = response.headers.entries
                .firstOrNull { it.key.equals("location", ignoreCase = true) }?.value
            if (!followRedirects || response.status !in RedirectStatuses || location.isNullOrBlank()) {
                val responseHeaders = response.headers.mapKeys { (key, _) -> key.lowercase() }
                    .mapValues { (_, value) -> truncateString(value, MAX_FETCH_HEADER_VALUE_CHARS) }
                return JsonObject(
                    mapOf(
                        "ok" to JsonPrimitive(response.status in 200..299),
                        "status" to JsonPrimitive(response.status),
                        "url" to JsonPrimitive(currentUrl),
                        "statusText" to JsonPrimitive(response.statusText),
                        "body" to JsonPrimitive(response.body),
                        "bodyBase64" to JsonPrimitive(encodeBase64(response.bodyBytes)),
                        "headers" to JsonObject(responseHeaders.mapValues { JsonPrimitive(it.value) }),
                    ),
                ).toString()
            }
            require(++redirects <= MAX_FETCH_REDIRECTS) { "Plugin fetch redirected too many times" }
            currentUrl = resolveRedirectUrl(currentUrl, location.trim())
            if (response.status == 303 ||
                ((response.status == 301 || response.status == 302) && currentMethod == "POST")
            ) {
                currentMethod = "GET"
                currentBody = ""
                currentBodyBytes = null
            }
        }
    }

    private fun substituteTmdbKey(value: String, isTmdbHost: Boolean): String =
        if (!value.contains(TMDB_KEY_PLACEHOLDER)) {
            value
        } else if (isTmdbHost) {
            value.replace(TMDB_KEY_PLACEHOLDER, TmdbSettingsRepository.effectiveApiKey())
        } else {
            value.replace(TMDB_KEY_PLACEHOLDER, "")
        }

    @OptIn(ExperimentalEncodingApi::class)
    private fun decodeBinaryBody(bodyKind: String, body: String): ByteArray? = when (bodyKind) {
        "base64" -> Base64.decode(body)
        "none", "text" -> null
        else -> error("Unsupported fetch body kind: $bodyKind")
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun encodeBase64(bytes: ByteArray): String = Base64.encode(bytes)


    /**
     * Resolves a redirect Location against [base]. The result is always
     * re-validated by [requirePluginFetchUrlAllowed] on the next hop, so
     * anything this cannot resolve unambiguously (non-http(s) scheme,
     * backslash/control characters) is passed through to be refused
     * there rather than reinterpreted. Only a leading `scheme://` makes
     * the Location absolute — a relative Location whose query merely
     * contains `://` stays relative — and a relative Location resolves
     * against the base path's directory, never against the authority
     * (the previous `substringBeforeLast('/')` turned a path-less base
     * `https://example.com` + `next` into `https://next`).
     */
    internal fun resolveRedirectUrl(base: String, location: String): String {
        val schemeEnd = base.indexOf("://")
        if (schemeEnd <= 0) return location
        val originEnd = base.indexOf('/', schemeEnd + 3)
            .let { if (it < 0) base.length else it }
        val origin = base.substring(0, originEnd)
        return when {
            AbsoluteUrlScheme.containsMatchIn(location) -> location
            // Scheme-like but not scheme:// (data:, https:host, …): let
            // the next hop's validation refuse it.
            SchemeLikePrefix.containsMatchIn(location) -> location
            location.startsWith("//") -> base.substring(0, schemeEnd) + ":" + location
            location.startsWith("/") -> origin + location
            location.startsWith("?") -> base.substringBefore('?').substringBefore('#') + location
            location.startsWith("#") -> base.substringBefore('#') + location
            else -> {
                val basePath = base.substring(originEnd)
                    .substringBefore('?').substringBefore('#')
                val directory = basePath.substringBeforeLast('/', "")
                origin + directory + "/" + location
            }
        }
    }

    private fun parseHeaders(headersJson: String): Map<String, String> {
        return runCatching {
            val obj = json.parseToJsonElement(headersJson) as? JsonObject ?: JsonObject(emptyMap())
            obj.entries
                .mapNotNull { (key, value) ->
                    value.jsonPrimitive.contentOrNull?.let { key to it }
                }
                .toMap()
        }.getOrDefault(emptyMap())
    }

    private fun truncateString(value: String, maxChars: Int): String {
        if (value.length <= maxChars) return value
        val end = maxChars - FETCH_TRUNCATION_SUFFIX.length
        if (end <= 0) return FETCH_TRUNCATION_SUFFIX.take(maxChars)
        return value.substring(0, end) + FETCH_TRUNCATION_SUFFIX
    }
}
