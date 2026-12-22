package com.nuvio.app.features.addons

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.network.API_RESPONSE_MAX_BYTES
import com.nuvio.app.core.network.DesktopIPv4FirstDns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.network_empty_response_body
import nuvio.composeapp.generated.resources.network_request_failed_http
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import org.jetbrains.compose.resources.getString
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

internal actual object AddonStorage {
    private val store = DesktopStorage.secureStore("nuvio_addons")
    private val json = Json { ignoreUnknownKeys = true }

    actual fun loadInstalledAddonUrls(profileId: Int): List<String> =
        store.getString("installed_addon_urls_$profileId")
            ?.let { payload -> runCatching { json.decodeFromString<List<String>>(payload) }.getOrNull() }
            ?: emptyList()

    actual fun saveInstalledAddonUrls(profileId: Int, urls: List<String>) {
        store.putString("installed_addon_urls_$profileId", json.encodeToString(urls))
    }

    actual fun loadAddonEnabledStates(profileId: Int): Map<String, Boolean> =
        store.getString("addon_enabled_states_$profileId")
            ?.let { payload -> runCatching { json.decodeFromString<Map<String, Boolean>>(payload) }.getOrNull() }
            ?: emptyMap()

    actual fun saveAddonEnabledStates(profileId: Int, states: Map<String, Boolean>) {
        store.putString("addon_enabled_states_$profileId", json.encodeToString(states))
    }

    // Same encrypted store as the URLs: cache keys are manifest URLs, which
    // may embed the user's addon configuration tokens.
    actual fun loadCachedManifests(profileId: Int): Map<String, String> =
        store.getString("cached_manifests_$profileId")
            ?.let { payload -> runCatching { json.decodeFromString<Map<String, String>>(payload) }.getOrNull() }
            ?: emptyMap()

    actual fun saveCachedManifests(profileId: Int, manifests: Map<String, String>) {
        store.putString("cached_manifests_$profileId", json.encodeToString(manifests))
    }
}

/**
 * Manual redirect following (security S5): OkHttp's built-in follower
 * resends Cookie/Referer/custom headers cross-host (it strips only
 * Authorization) and, with followSslRedirects, in cleartext on an
 * https -> http downgrade. Here downgrades are returned unfollowed,
 * http -> https upgrades are followed, and a cross-origin hop keeps only
 * a small non-credential header allowlist. Clients using this must set
 * followRedirects(false)/followSslRedirects(false) so hops are visible
 * here instead of inside OkHttp.
 */
internal object SafeRedirectInterceptor : Interceptor {
    private val redirectCodes = setOf(301, 302, 303, 307, 308)
    private val crossOriginKeepHeaders = setOf(
        "accept", "accept-language", "user-agent", "range", "content-type",
    )
    private const val MAX_REDIRECTS = 10

    override fun intercept(chain: Interceptor.Chain): Response {
        var request = chain.request()
        var response = chain.proceed(request)
        var redirects = 0
        while (response.code in redirectCodes) {
            val location = response.header("Location") ?: break
            val target = request.url.resolve(location) ?: break
            // Never follow a downgrade: credentials/custom headers would
            // be resent in cleartext.
            if (request.url.scheme == "https" && target.scheme == "http") break
            if (++redirects > MAX_REDIRECTS) break
            val toGet = response.code == 303 ||
                ((response.code == 301 || response.code == 302) && request.method == "POST")
            // A one-shot body cannot be resent on 307/308.
            if (!toGet && request.body?.isOneShot() == true) break
            response.close()
            val builder = request.newBuilder().url(target)
            // Same-host http -> https upgrade keeps headers (they were
            // already sent to that host); any host change, or a port
            // change within a scheme, strips to the allowlist.
            val crossOrigin = target.host != request.url.host ||
                (target.scheme == request.url.scheme && target.port != request.url.port)
            if (crossOrigin) {
                request.headers.names().forEach { name ->
                    if (name.lowercase() !in crossOriginKeepHeaders) {
                        builder.removeHeader(name)
                    }
                }
            }
            if (toGet) {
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

internal val desktopHttpClient = OkHttpClient.Builder()
    .dns(DesktopIPv4FirstDns())
    .connectTimeout(60, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .writeTimeout(60, TimeUnit.SECONDS)
    // SafeRedirectInterceptor follows redirects manually (no downgrade,
    // no credential headers cross-origin).
    .followRedirects(false)
    .followSslRedirects(false)
    .addInterceptor(SafeRedirectInterceptor)
    .build()

private const val truncationSuffix = "\n...[truncated]"

actual suspend fun httpGetText(url: String): String =
    executeTextRequest(
        method = "GET",
        url = url,
        headers = mapOf("Accept" to "application/json"),
    )

actual suspend fun httpPostJson(url: String, body: String): String =
    executeTextRequest(
        method = "POST",
        url = url,
        headers = mapOf(
            "Accept" to "application/json",
            "Content-Type" to "application/json",
        ),
        body = body,
    )

actual suspend fun httpGetTextWithHeaders(
    url: String,
    headers: Map<String, String>,
): String =
    executeTextRequest(
        method = "GET",
        url = url,
        headers = mapOf("Accept" to "application/json") + headers,
    )

actual suspend fun httpPostJsonWithHeaders(
    url: String,
    body: String,
    headers: Map<String, String>,
): String =
    executeTextRequest(
        method = "POST",
        url = url,
        headers = mapOf(
            "Accept" to "application/json",
            "Content-Type" to "application/json",
        ) + headers,
        body = body,
    )

actual suspend fun httpRequestRaw(
    method: String,
    url: String,
    headers: Map<String, String>,
    body: String,
    followRedirects: Boolean,
    maxResponseBodyBytes: Int,
    bodyBytes: ByteArray?,
): RawHttpResponse = withContext(Dispatchers.IO) {
    val client = if (followRedirects) {
        desktopHttpClient
    } else {
        desktopHttpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            // Raw callers pin redirects themselves (WebDAV origin checks).
            .apply { interceptors().removeAll { it === SafeRedirectInterceptor } }
            .build()
    }
    val request = buildDesktopRequest(method, url, headers, body, bodyBytes)

    client.newCall(request).executeCancellable { response ->
        val (bodyText, bodyRawBytes) = readResponseBodyLimitedWithBytes(
            response.body,
            maxResponseBodyBytes,
        )
        RawHttpResponse(
            status = response.code,
            statusText = response.message,
            url = response.request.url.toString(),
            body = bodyText,
            bodyBytes = bodyRawBytes,
            headers = response.headers.toMultimap().mapValues { (_, values) ->
                values.joinToString(",")
            }.mapKeys { (name, _) ->
                name.lowercase()
            },
        )
    }
}

/**
 * Blocking OkHttp [Call.execute] on Dispatchers.IO does not observe coroutine
 * cancellation by itself: a superseded playlist/EPG/WebDAV download would hold
 * its semaphore permit (and socket) until the 60s timeout. Mirror the Android
 * actual: cancel the call when the calling job is cancelled, and surface that
 * as [CancellationException] rather than OkHttp's "Canceled" IOException so
 * callers' structured concurrency sees a real cancellation. The handle stays
 * registered while [block] reads the body, so mid-download cancels abort too.
 */
private suspend fun <T> Call.executeCancellable(block: (Response) -> T): T {
    val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
        if (cause is CancellationException) cancel()
    }
    try {
        return execute().use(block)
    } catch (error: IOException) {
        if (isCanceled()) throw CancellationException("Cancelled HTTP request", error)
        throw error
    } finally {
        cancelHandle?.dispose()
    }
}

private suspend fun executeTextRequest(
    method: String,
    url: String,
    headers: Map<String, String> = emptyMap(),
    body: String = "",
): String = withContext(Dispatchers.IO) {
    val request = buildDesktopRequest(method, url, headers, body)
    desktopHttpClient.newCall(request).executeCancellable { response ->
        val payload = readResponseBody(response.body)
        if (!response.isSuccessful) {
            error(runBlocking { getString(Res.string.network_request_failed_http, response.code) })
        }
        if (payload.isBlank()) {
            throw IllegalStateException(runBlocking { getString(Res.string.network_empty_response_body) })
        }
        payload
    }
}

private fun buildDesktopRequest(
    method: String,
    url: String,
    headers: Map<String, String>,
    body: String,
    bodyBytes: ByteArray? = null,
): Request {
    val normalizedMethod = method.trim().uppercase().ifBlank { "GET" }
    val sanitizedHeaders = headers.withoutAcceptEncoding()
    val builder = Request.Builder().url(url.encodeUnsafeHttpUrlCharacters())
    sanitizedHeaders.forEach { (key, value) ->
        if (key.isNotBlank() && value.isNotBlank()) {
            builder.header(key, value)
        }
    }

    return if (requestAllowsBody(normalizedMethod)) {
        val contentType = sanitizedHeaders.getHeaderIgnoreCase("Content-Type")
            ?: if (normalizedMethod == "POST") "application/x-www-form-urlencoded" else "application/json"
        builder.method(
            normalizedMethod,
            (bodyBytes ?: body.toByteArray(Charsets.UTF_8)).toRequestBody(contentType.toMediaType()),
        )
    } else {
        builder.method(normalizedMethod, null)
    }.build()
}

private fun requestAllowsBody(method: String): Boolean =
    when (method.uppercase()) {
        "POST", "PUT", "PATCH", "DELETE", "PROPFIND" -> true
        else -> false
    }

private fun Map<String, String>.withoutAcceptEncoding(): Map<String, String> =
    entries
        .filterNot { (key, _) -> key.equals("Accept-Encoding", ignoreCase = true) }
        .associate { (key, value) -> key to value }

private fun Map<String, String>.getHeaderIgnoreCase(name: String): String? =
    entries.firstOrNull { (key, _) -> key.equals(name, ignoreCase = true) }?.value

private data class LimitedReadResult(
    val bytes: ByteArray,
    val truncated: Boolean,
)

private fun readAtMostBytes(stream: InputStream, maxBytes: Int): LimitedReadResult {
    val out = ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
    val buffer = ByteArray(8 * 1024)
    var remaining = maxBytes
    var truncated = false

    while (remaining > 0) {
        val read = stream.read(buffer, 0, minOf(buffer.size, remaining))
        if (read <= 0) break
        out.write(buffer, 0, read)
        remaining -= read
    }

    if (remaining == 0) {
        truncated = stream.read() != -1
    }

    return LimitedReadResult(out.toByteArray(), truncated)
}

private fun readResponseBodyLimited(body: ResponseBody?, maxBytes: Int): String {
    if (body == null) return ""
    val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
    val readResult = body.byteStream().use { stream ->
        readAtMostBytes(stream, maxBytes.coerceAtLeast(0))
    }
    val decoded = runCatching {
        String(readResult.bytes, charset)
    }.getOrElse {
        String(readResult.bytes, Charsets.UTF_8)
    }
    return if (readResult.truncated) decoded + truncationSuffix else decoded
}

private fun readResponseBody(body: ResponseBody?): String =
    // Capped while reading (gzip expansion included): playlist/EPG/plugin
    // code fetches must not allocate an unbounded body on low-end hardware.
    readResponseBodyLimited(body, API_RESPONSE_MAX_BYTES)

private fun readResponseBodyLimitedWithBytes(
    body: ResponseBody?,
    maxBytes: Int,
): Pair<String, ByteArray> {
    if (body == null) return "" to ByteArray(0)
    val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
    val readResult = body.byteStream().use { stream ->
        readAtMostBytes(stream, maxBytes.coerceAtLeast(0))
    }
    val decoded = runCatching { String(readResult.bytes, charset) }
        .getOrElse { String(readResult.bytes, Charsets.UTF_8) }
    val text = if (readResult.truncated) decoded + truncationSuffix else decoded
    return text to readResult.bytes
}
