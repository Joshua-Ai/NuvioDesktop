package com.nuvio.app.features.cloud

import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.settings.PerformanceSettingsRepository

internal data class WebDavEntry(
    val url: String,
    val name: String,
    val isCollection: Boolean,
    val sizeBytes: Long?,
    val contentType: String?,
)

internal class WebDavException(val status: Int, message: String) : Exception(message)

/**
 * One PROPFIND listing. [droppedCrossOrigin] counts entries refused
 * because they pointed outside the configured origin: credential safety
 * requires dropping them, but silently doing so made a partial library
 * indistinguishable from missing media, so the crawl flags it partial.
 */
internal data class WebDavListing(
    val entries: List<WebDavEntry>,
    val droppedCrossOrigin: Int = 0,
)

/**
 * Minimal WebDAV PROPFIND client.
 *
 * Credential safety: the configured connection origin is the only origin
 * that ever receives the Authorization header (plus a same-host
 * http -> https upgrade). Folder URLs, PROPFIND hrefs and redirect
 * targets are all checked against it; cross-origin entries are dropped
 * and cross-origin redirects are refused, so a malicious/compromised
 * server (or a poisoned on-disk cache) cannot harvest the reusable
 * Basic credentials by pointing the crawler at another host. Redirects
 * are followed manually for exactly this reason — the shared HTTP
 * client's automatic following would resend credentials on a same-host
 * https -> http downgrade.
 *
 * The PROPFIND XML body below requires the platform HTTP layer to allow
 * a body on PROPFIND requests and to honour followRedirects=false;
 * desktop/Android/iOS actuals all do (cloud-final2 C3).
 */
internal object WebDavClient {
    private const val MaxResponseBytes = 16 * 1024 * 1024
    private const val PerformanceMaxResponseBytes = 4 * 1024 * 1024
    private const val MaxRedirects = 5

    // Suffix the platform HTTP layers append when a response exceeds
    // maxResponseBodyBytes. A truncated PROPFIND body must never be
    // parsed as a complete (smaller) library.
    private const val TruncationSuffix = "\n...[truncated]"

    private const val PropfindBody =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<d:propfind xmlns:d=\"DAV:\"><d:prop>" +
            "<d:resourcetype/><d:getcontentlength/><d:getcontenttype/><d:displayname/>" +
            "</d:prop></d:propfind>"

    private val responseRegex = Regex("<(?:[A-Za-z0-9_-]+:)?response\\b[^>]*>(.*?)</(?:[A-Za-z0-9_-]+:)?response>", RegexOption.DOT_MATCHES_ALL)
    private val hrefRegex = Regex("<(?:[A-Za-z0-9_-]+:)?href\\b[^>]*>(.*?)</(?:[A-Za-z0-9_-]+:)?href>", RegexOption.DOT_MATCHES_ALL)
    private val collectionRegex = Regex("<(?:[A-Za-z0-9_-]+:)?collection\\b")
    private val lengthRegex = Regex("<(?:[A-Za-z0-9_-]+:)?getcontentlength\\b[^>]*>\\s*(\\d+)\\s*<")
    private val typeRegex = Regex("<(?:[A-Za-z0-9_-]+:)?getcontenttype\\b[^>]*>(.*?)<", RegexOption.DOT_MATCHES_ALL)
    private val displayNameRegex = Regex("<(?:[A-Za-z0-9_-]+:)?displayname\\b[^>]*>(.*?)<", RegexOption.DOT_MATCHES_ALL)
    private val cdataRegex = Regex("<!\\[CDATA\\[(.*?)]]>", RegexOption.DOT_MATCHES_ALL)
    private val numericEntityRegex = Regex("&#(x[0-9a-fA-F]+|\\d+);")

    suspend fun list(connection: WebDavConnection, folderUrl: String): WebDavListing {
        var requestUrl = folderUrl.substringBefore('#').substringBefore('?').trimEnd('/') + "/"
        if (!connection.isTrustedUrl(requestUrl)) {
            throw WebDavException(0, "Refusing to request a WebDAV URL outside the configured server origin")
        }
        var redirects = 0
        while (true) {
            val response = httpRequestRaw(
                method = "PROPFIND",
                url = requestUrl,
                headers = connection.authorizationHeaderFor(requestUrl) + mapOf(
                    "Depth" to "1",
                    "Content-Type" to "application/xml; charset=utf-8",
                ),
                body = PropfindBody,
                followRedirects = false,
                maxResponseBodyBytes = if (PerformanceSettingsRepository.isEnabled) {
                    PerformanceMaxResponseBytes
                } else {
                    MaxResponseBytes
                },
            )
            if (response.status in RedirectStatuses) {
                val location = response.headers.entries
                    .firstOrNull { it.key.equals("location", ignoreCase = true) }?.value
                    ?.trim()?.takeIf { it.isNotEmpty() }
                    ?: throw WebDavException(response.status, "WebDAV redirect without a Location header")
                if (++redirects > MaxRedirects) {
                    throw WebDavException(response.status, "WebDAV server redirected too many times")
                }
                val target = resolveWebDavHref(requestUrl, location)
                    ?: throw WebDavException(response.status, "WebDAV redirect to an invalid URL")
                if (!connection.isTrustedUrl(target)) {
                    throw WebDavException(
                        response.status,
                        "Refusing to follow a WebDAV redirect outside the configured server origin",
                    )
                }
                requestUrl = target.substringBefore('#').substringBefore('?').trimEnd('/') + "/"
                continue
            }
            if (response.status !in 200..299) {
                val authenticate = response.headers.entries
                    .firstOrNull { it.key.equals("www-authenticate", ignoreCase = true) }?.value.orEmpty()
                val digestOnly = response.status == 401 &&
                    authenticate.contains("digest", ignoreCase = true) &&
                    !authenticate.contains("basic", ignoreCase = true)
                throw WebDavException(
                    response.status,
                    if (digestOnly) {
                        "WebDAV server requires Digest authentication, which is not supported yet"
                    } else {
                        "WebDAV ${response.status} ${response.statusText}".trim()
                    },
                )
            }
            if (response.body.endsWith(TruncationSuffix)) {
                throw WebDavException(0, "WebDAV folder listing is too large and was truncated")
            }
            return parseEntries(connection, requestUrl, response.body)
        }
    }

    private val RedirectStatuses = setOf(301, 302, 303, 307, 308)

    private fun parseEntries(
        connection: WebDavConnection,
        requestUrl: String,
        body: String,
    ): WebDavListing {
        val selfPath = normalizedPathKey(requestUrl)
        val seen = mutableSetOf<String>()
        var droppedCrossOrigin = 0
        val entries = responseRegex.findAll(body).mapNotNull { match ->
            val block = match.groupValues[1]
            val href = hrefRegex.find(block)?.groupValues?.get(1)?.trim()?.let(::unescapeXml)
                ?: return@mapNotNull null
            val url = resolveWebDavHref(requestUrl, href) ?: return@mapNotNull null
            // Never crawl or play (and therefore never send credentials
            // to) an entry outside the configured origin.
            if (!connection.isTrustedUrl(url)) {
                droppedCrossOrigin++
                return@mapNotNull null
            }
            if (normalizedPathKey(url) == selfPath) return@mapNotNull null
            if (!seen.add(url.trimEnd('/'))) return@mapNotNull null
            val name = displayNameRegex.find(block)?.groupValues?.get(1)?.trim()?.let(::unescapeXml)
                ?.takeIf { it.isNotBlank() }
                ?: percentDecode(pathOf(url).trimEnd('/').substringAfterLast('/'))
            WebDavEntry(
                url = url,
                name = name,
                isCollection = collectionRegex.containsMatchIn(block),
                sizeBytes = lengthRegex.find(block)?.groupValues?.get(1)?.toLongOrNull(),
                contentType = typeRegex.find(block)?.groupValues?.get(1)?.trim()
                    ?.let(::unescapeXml)?.takeIf { it.isNotBlank() },
            )
        }.toList()
        return WebDavListing(entries = entries, droppedCrossOrigin = droppedCrossOrigin)
    }

    internal fun pathOf(url: String): String {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return url.substringBefore('?').substringBefore('#')
        val hostEnd = url.indexOf('/', schemeEnd + 3)
        return if (hostEnd < 0) "/" else url.substring(hostEnd).substringBefore('?').substringBefore('#')
    }

    /** Percent-decoded, dot-segment-free path used for identity checks. */
    internal fun normalizedPathKey(url: String): String =
        normalizePathSegments(percentDecode(pathOf(url))).trimEnd('/').ifEmpty { "/" }

    internal fun unescapeXml(value: String): String {
        val withoutCdata = cdataRegex.replace(value) { it.groupValues[1] }
        val numericDecoded = numericEntityRegex.replace(withoutCdata) { match ->
            val raw = match.groupValues[1]
            val code = if (raw.startsWith("x", ignoreCase = true)) {
                raw.substring(1).toIntOrNull(16)
            } else {
                raw.toIntOrNull()
            }
            // Only decode plausible scalar values; leave the rest literal
            // instead of failing the whole listing.
            code?.takeIf { it in 0x20..0x10FFFF && it !in 0xD800..0xDFFF }
                ?.let { codePointToString(it) }
                ?: match.value
        }
        return numericDecoded
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
    }

    internal fun percentDecode(value: String): String {
        if ('%' !in value) return value
        val bytes = ArrayList<Byte>(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%' && i + 2 < value.length) {
                val hex = value.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) {
                    bytes.add(hex.toByte())
                    i += 3
                    continue
                }
            }
            c.toString().encodeToByteArray().forEach(bytes::add)
            i++
        }
        // Malformed UTF-8 from %XX escapes must not fail the listing.
        return runCatching { bytes.toByteArray().decodeToString() }
            .getOrElse { bytes.joinToString("") { (it.toInt() and 0xff).toChar().toString() } }
    }
}

/**
 * Resolves an href / redirect Location against [baseUrl]. Returns null
 * for non-http(s) targets, userinfo URLs, and control characters.
 * Query and fragment are stripped: WebDAV hrefs are paths, and a query
 * would corrupt folder crawling (`.../dav?x=1/`).
 */
internal fun resolveWebDavHref(baseUrl: String, href: String): String? {
    val target = href.trim()
    if (target.isEmpty() || target.any { it <= ' ' || it == '\u007f' || it == '\\' }) return null
    // A scheme-like prefix without "//" (javascript:, data:, ...) is not a
    // relative path: resolving it against the base would smuggle a
    // non-http target into a same-origin-looking URL. A colon after the
    // first '/', '?' or '#' is ordinary path/query text.
    val colonIndex = target.indexOf(':')
    if (colonIndex > 0) {
        val firstDelimiter = target.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val scheme = target.substring(0, colonIndex)
        if ((firstDelimiter < 0 || colonIndex < firstDelimiter) &&
            scheme.first().isLetter() &&
            scheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' } &&
            !target.startsWith("://", colonIndex)
        ) {
            return null
        }
    }
    val baseOrigin = parseWebDavOrigin(baseUrl) ?: return null
    val resolved = when {
        "://" in target -> target
        target.startsWith("//") -> "${baseOrigin.scheme}:$target"
        target.startsWith("/") -> "${originPrefix(baseUrl)}$target"
        else -> {
            val basePath = WebDavClient.pathOf(baseUrl)
            val directory = if (basePath.endsWith("/")) basePath else basePath.substringBeforeLast('/') + "/"
            "${originPrefix(baseUrl)}$directory$target"
        }
    }
    val noQuery = resolved.substringBefore('#').substringBefore('?')
    // Validate (rejects userinfo / bad ports / non-http schemes) and
    // remove dot segments so `../` hrefs cannot alias folders endlessly.
    parseWebDavOrigin(noQuery) ?: return null
    val prefix = originPrefix(noQuery)
    val path = normalizePathSegments(WebDavClient.pathOf(noQuery))
    return prefix + path
}

private fun codePointToString(code: Int): String =
    if (code < 0x10000) {
        code.toChar().toString()
    } else {
        val offset = code - 0x10000
        charArrayOf(
            (0xD800 + (offset shr 10)).toChar(),
            (0xDC00 + (offset and 0x3FF)).toChar(),
        ).concatToString()
    }

private fun originPrefix(url: String): String {
    val schemeEnd = url.indexOf("://")
    if (schemeEnd < 0) return url
    val hostEnd = url.indexOf('/', schemeEnd + 3).let { if (it < 0) url.length else it }
    return url.substring(0, hostEnd)
}

internal fun normalizePathSegments(path: String): String {
    val trailingSlash = path.endsWith("/") || path.endsWith("/.") || path.endsWith("/..")
    val segments = mutableListOf<String>()
    for (segment in path.split('/')) {
        // Percent-encoded dots ("%2e%2e") are dot segments too.
        val decoded = WebDavClient.percentDecode(segment)
        when (decoded) {
            "", "." -> Unit
            ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
            else -> segments += segment
        }
    }
    val joined = "/" + segments.joinToString("/")
    return if (trailingSlash && !joined.endsWith("/")) "$joined/" else joined
}
