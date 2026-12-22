package com.nuvio.app.features.player

import android.content.Context
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.nuvio.app.core.diagnostics.SentryNetworkBreadcrumbInterceptor
import com.nuvio.app.core.network.IPv4FirstDns
import com.nuvio.app.core.network.NetworkErrorInterceptor
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal object PlayerPlaybackNetworking {
    internal const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private val DEFAULT_STREAM_HEADERS = mapOf(
        "User-Agent" to DEFAULT_USER_AGENT,
    )

    internal const val FALLBACK_USER_AGENT = "NuvioPlayer/1.0"
    internal val UA_REJECTION_CODES = setOf(428, 403)
    private const val FALLBACK_UA_HOSTS_MAX = 64
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    private const val MAX_HTTPS_UPGRADES = 5

    /**
     * Hosts that rejected a browser (Mozilla) User-Agent with 428/403 and accepted
     * [FALLBACK_USER_AGENT]. Kept in memory only (never persisted) so later range/segment
     * requests and libmpv loads skip the failing browser-UA attempt. Bounded in size.
     */
    private val fallbackUaHosts: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    private object FallbackUserAgentTag

    internal val userAgentFallbackInterceptor: Interceptor = UserAgentFallbackInterceptor()

    internal val httpsUpgradeInterceptor: Interceptor = HttpsUpgradeInterceptor()

    /**
     * Platform-default TLS: no trust-all manager and no hostname-verifier
     * bypass, so a MITM with any certificate cannot impersonate a stream
     * host (self-signed LAN servers now fail like they do in a browser;
     * supporting them needs an explicit per-host opt-in with pinning).
     *
     * `followSslRedirects(false)` stops OkHttp following https -> http
     * downgrade redirects (which would resend Cookie/custom stream headers
     * in cleartext; OkHttp only strips Authorization). It also stops
     * http -> https upgrades, which stream CDNs commonly use, so
     * [HttpsUpgradeInterceptor] follows that one direction manually.
     */
    internal val playbackHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(IPv4FirstDns())
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .addInterceptor(httpsUpgradeInterceptor)
            .addInterceptor(userAgentFallbackInterceptor)
            .addInterceptor(NetworkErrorInterceptor())
            .addInterceptor(SentryNetworkBreadcrumbInterceptor())
            .build()
    }

    /**
     * Follows http -> https redirects that `followSslRedirects(false)`
     * leaves unfollowed. Same-scheme redirects are already handled by
     * OkHttp below this application interceptor, and https -> http is
     * deliberately returned to the caller unfollowed. On a cross-host
     * upgrade, Authorization/Cookie are dropped (mirroring OkHttp's own
     * cross-host stripping); a same-host upgrade keeps them.
     */
    internal class HttpsUpgradeInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            var request = chain.request()
            var response = chain.proceed(request)
            var upgrades = 0
            while (request.url.scheme == "http" && response.code in REDIRECT_CODES) {
                val location = response.header("Location") ?: break
                val target = request.url.resolve(location) ?: break
                if (target.scheme != "https" || ++upgrades > MAX_HTTPS_UPGRADES) break
                response.close()
                val builder = request.newBuilder().url(target)
                if (target.host != request.url.host) {
                    builder.removeHeader("Authorization")
                    builder.removeHeader("Cookie")
                }
                if (response.code == 303 ||
                    ((response.code == 301 || response.code == 302) && request.method == "POST")
                ) {
                    builder.method("GET", null)
                    builder.removeHeader("Content-Length")
                    builder.removeHeader("Content-Type")
                }
                request = builder.build()
                response = chain.proceed(request)
            }
            return response
        }
    }

    private val loopbackPlaybackHttpClient: OkHttpClient by lazy {
        playbackHttpClient.newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                val requestChain = if (isLoopbackHost(request.url.host)) {
                    chain.withReadTimeout(65, TimeUnit.SECONDS)
                } else {
                    chain
                }
                requestChain.proceed(request)
            }
            .build()
    }

    fun createHttpDataSourceFactory(
        defaultHeaders: Map<String, String> = emptyMap(),
        useLongReadTimeout: Boolean = false,
    ): DataSource.Factory {
        val requestHeaders = sanitizeHeaders(defaultHeaders)
        val client = if (useLongReadTimeout) loopbackPlaybackHttpClient else playbackHttpClient
        // No Authorization re-adding network interceptor: default request
        // properties already put the header on every request ExoPlayer
        // opens (manifest and segments alike), so a request reaching the
        // network without it is a redirect hop where OkHttp deliberately
        // stripped it (cross-host or scheme change). Re-adding it there
        // resent stream credentials to redirect targets, including
        // https -> http downgrades.
        return OkHttpDataSource.Factory(client).apply {
            setDefaultRequestProperties(requestHeaders)
            if (requestHeaders.headerValue("User-Agent") == null) {
                setUserAgent(DEFAULT_USER_AGENT)
            }
        }
    }

    fun createDataSourceFactory(
        context: Context,
        defaultHeaders: Map<String, String> = emptyMap(),
        useLongReadTimeout: Boolean = false,
    ): DataSource.Factory {
        return DefaultDataSource.Factory(
            context,
            createHttpDataSourceFactory(defaultHeaders, useLongReadTimeout),
        )
    }

    fun openConnection(
        url: String,
        headers: Map<String, String>,
        method: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        range: String? = null,
    ): HttpURLConnection {
        val mergedHeaders = withDefaultUserAgent(headers)
        val initialHost = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT)
        val startedFromCache = initialHost != null &&
            initialHost in fallbackUaHosts &&
            isBrowserUserAgent(mergedHeaders.headerValue("User-Agent"))
        val firstHeaders = if (startedFromCache) withFallbackUserAgent(mergedHeaders) else mergedHeaders
        val connection = newConnection(url, firstHeaders, method, connectTimeoutMs, readTimeoutMs, range)
        val responseCode = runCatching { connection.responseCode }.getOrNull()
        if (startedFromCache) {
            if (responseCode !in UA_REJECTION_CODES) return connection
            fallbackUaHosts.remove(initialHost)
            connection.disconnect()
            return newConnection(url, mergedHeaders, method, connectTimeoutMs, readTimeoutMs, range)
        }
        val rejected = responseCode in UA_REJECTION_CODES &&
            isBrowserUserAgent(mergedHeaders.headerValue("User-Agent"))
        if (!rejected) return connection
        val rejectedHost = runCatching { connection.url?.host?.lowercase(Locale.ROOT) }.getOrNull() ?: initialHost
        connection.disconnect()
        val retryConnection = newConnection(
            url = url,
            mergedHeaders = withFallbackUserAgent(mergedHeaders),
            method = method,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
            range = range,
        )
        val retryCode = runCatching { retryConnection.responseCode }.getOrNull()
        if (retryCode != null && retryCode in 200..299 && rejectedHost != null) {
            rememberFallbackUserAgentHostName(rejectedHost)
        }
        return retryConnection
    }

    private fun newConnection(
        url: String,
        mergedHeaders: Map<String, String>,
        method: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        range: String?,
    ): HttpURLConnection {
        return (URL(url).openConnection() as HttpURLConnection).apply {
            // Platform-default TLS verification (no trust-all socket
            // factory / hostname verifier). HttpURLConnection only follows
            // same-protocol redirects, so https -> http cannot downgrade.
            instanceFollowRedirects = true
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            requestMethod = method
            setRequestProperty("User-Agent", mergedHeaders.headerValue("User-Agent") ?: DEFAULT_USER_AGENT)
            mergedHeaders.forEach { (key, value) ->
                if (key.equals("Range", ignoreCase = true)) return@forEach
                if (key.equals("User-Agent", ignoreCase = true)) return@forEach
                setRequestProperty(key, value)
            }
            range?.let { setRequestProperty("Range", it) }
        }
    }

    internal fun isBrowserUserAgent(userAgent: String?): Boolean =
        userAgent?.trim()?.startsWith("Mozilla/", ignoreCase = true) == true

    internal fun effectiveUserAgent(headers: Map<String, String>): String =
        headers.headerValue("User-Agent")?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_USER_AGENT

    internal fun withFallbackUserAgent(headers: Map<String, String>): Map<String, String> {
        val updated = LinkedHashMap<String, String>(headers.size + 1)
        headers.forEach { (key, value) ->
            if (!key.equals("User-Agent", ignoreCase = true)) {
                updated[key] = value
            }
        }
        updated["User-Agent"] = FALLBACK_USER_AGENT
        return updated
    }

    internal fun shouldRetryWithFallbackUserAgent(
        httpStatus: Int?,
        headers: Map<String, String>,
        alreadyRetried: Boolean,
    ): Boolean = !alreadyRetried &&
        httpStatus in UA_REJECTION_CODES &&
        isBrowserUserAgent(effectiveUserAgent(headers))

    internal fun resolvePlaybackHeadersForUrl(
        url: String,
        headers: Map<String, String>,
    ): Map<String, String> {
        if (!isFallbackUserAgentHost(url)) return headers
        if (!isBrowserUserAgent(effectiveUserAgent(headers))) return headers
        return withFallbackUserAgent(headers)
    }

    internal fun isFallbackUserAgentHost(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return false
        return host in fallbackUaHosts
    }

    internal fun rememberFallbackUserAgentHost(url: String) {
        val host = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return
        rememberFallbackUserAgentHostName(host)
    }

    internal fun forgetFallbackUserAgentHost(url: String) {
        val host = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return
        fallbackUaHosts.remove(host)
    }

    private fun rememberFallbackUserAgentHostName(host: String) {
        if (isLoopbackHost(host)) return
        if (fallbackUaHosts.size >= FALLBACK_UA_HOSTS_MAX) fallbackUaHosts.clear()
        fallbackUaHosts.add(host)
    }

    internal fun clearFallbackUserAgentHostsForTest() {
        fallbackUaHosts.clear()
    }

    private fun withFallbackUserAgent(request: Request): Request =
        request.newBuilder()
            .header("User-Agent", FALLBACK_USER_AGENT)
            .tag(FallbackUserAgentTag::class.java, FallbackUserAgentTag)
            .build()

    internal class UserAgentFallbackInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val initialUa = request.header("User-Agent")
            val initialHost = request.url.host.lowercase(Locale.ROOT)
            if (isBrowserUserAgent(initialUa) && initialHost in fallbackUaHosts) {
                val cachedResponse = chain.proceed(withFallbackUserAgent(request))
                if (cachedResponse.code !in UA_REJECTION_CODES) {
                    return cachedResponse
                }
                fallbackUaHosts.remove(initialHost)
                cachedResponse.close()
                return chain.proceed(request)
            }

            val response = chain.proceed(request)
            val sentUa = initialUa ?: response.networkResponse?.request?.header("User-Agent")
            if (response.code !in UA_REJECTION_CODES || !isBrowserUserAgent(sentUa)) {
                return response
            }

            val rejectedHost = response.request.url.host.lowercase(Locale.ROOT)
            response.close()
            val retry = chain.proceed(withFallbackUserAgent(request))
            if (retry.isSuccessful) {
                rememberFallbackUserAgentHostName(rejectedHost)
            }
            return retry
        }
    }

    private fun sanitizeHeaders(headers: Map<String, String>): Map<String, String> =
        headers.mapNotNull { (rawKey, rawValue) ->
            val key = rawKey.trim()
            val value = rawValue.trim()
            if (key.isBlank() || value.isBlank() || key.equals("Range", ignoreCase = true)) {
                null
            } else {
                key to value
            }
        }.toMap()

    private fun isLoopbackHost(host: String): Boolean = when (host.lowercase(Locale.ROOT)) {
        "127.0.0.1", "localhost", "::1", "[::1]" -> true
        else -> false
    }

    private fun withDefaultUserAgent(headers: Map<String, String>): Map<String, String> {
        val sanitized = sanitizeHeaders(headers)
        if (sanitized.headerValue("User-Agent") != null) return sanitized
        return DEFAULT_STREAM_HEADERS + sanitized
    }

    private fun Map<String, String>.headerValue(name: String): String? =
        entries.firstOrNull { (key, _) -> key.equals(name, ignoreCase = true) }?.value
}
