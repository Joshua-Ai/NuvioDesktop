package com.nuvio.app.features.addons

import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.core.network.API_RESPONSE_MAX_BYTES
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.accept
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.isSuccess
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.runBlocking
import kotlinx.io.readByteArray
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.network_empty_response_body
import nuvio.composeapp.generated.resources.network_request_failed_http
import org.jetbrains.compose.resources.getString
import platform.Foundation.NSUserDefaults

actual object AddonStorage {
    private const val addonUrlsKey = "installed_manifest_urls"
    private const val addonEnabledStatesKey = "installed_manifest_enabled_states"
    private const val cachedManifestsKey = "cached_manifests"
    private val json = Json { ignoreUnknownKeys = true }

    actual fun loadInstalledAddonUrls(profileId: Int): List<String> =
        NSUserDefaults.standardUserDefaults
            .stringForKey("${addonUrlsKey}_$profileId")
            .orEmpty()
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

    actual fun saveInstalledAddonUrls(profileId: Int, urls: List<String>) {
        NSUserDefaults.standardUserDefaults.setObject(
            urls.joinToString(separator = "\n"),
            forKey = "${addonUrlsKey}_$profileId",
        )
    }

    actual fun loadAddonEnabledStates(profileId: Int): Map<String, Boolean> =
        NSUserDefaults.standardUserDefaults
            .stringForKey("${addonEnabledStatesKey}_$profileId")
            .orEmpty()
            .lineSequence()
            .mapNotNull(::parseEnabledStateLine)
            .toMap()

    actual fun saveAddonEnabledStates(profileId: Int, states: Map<String, Boolean>) {
        val payload = states.entries.joinToString(separator = "\n") { (url, enabled) ->
            "$url\t$enabled"
        }
        NSUserDefaults.standardUserDefaults.setObject(
            payload,
            forKey = "${addonEnabledStatesKey}_$profileId",
        )
    }

    actual fun loadCachedManifests(profileId: Int): Map<String, String> =
        NSUserDefaults.standardUserDefaults
            .stringForKey("${cachedManifestsKey}_$profileId")
            ?.let { payload -> runCatching { json.decodeFromString<Map<String, String>>(payload) }.getOrNull() }
            ?: emptyMap()

    actual fun saveCachedManifests(profileId: Int, manifests: Map<String, String>) {
        NSUserDefaults.standardUserDefaults.setObject(
            json.encodeToString(manifests),
            forKey = "${cachedManifestsKey}_$profileId",
        )
    }
}

private fun parseEnabledStateLine(line: String): Pair<String, Boolean>? {
    val url = line.substringBefore("\t").trim().takeIf { it.isNotEmpty() } ?: return null
    val rawEnabled = line.substringAfter("\t", "true").trim().lowercase()
    val enabled = when (rawEnabled) {
        "false" -> false
        else -> true
    }
    return url to enabled
}

private fun createAddonHttpClient(followRedirects: Boolean) = HttpClient(Darwin) {
    // WebDAV (cloud-final2 C3) follows redirects manually so Basic
    // credentials are never resent cross-origin or on an https->http
    // downgrade; that requires a client that surfaces 3xx instead of
    // following it (same pattern as ApiHttpClient.ios).
    this.followRedirects = followRedirects
    install(HttpTimeout) {
        requestTimeoutMillis = 60_000
        connectTimeoutMillis = 60_000
        socketTimeoutMillis = 60_000
    }
    expectSuccess = false
    defaultRequest {
        // Ktor otherwise sends its own `ktor-client` User-Agent; add-ons use
        // the Nuvio identity to decide which stream variants a client can play.
        header(HttpHeaders.UserAgent, "Nuvio/${AppVersionConfig.VERSION_NAME.ifBlank { "dev" }}")
    }
}

private val addonHttpClient = createAddonHttpClient(followRedirects = true)
private val addonHttpClientNoRedirects = createAddonHttpClient(followRedirects = false)

actual suspend fun httpGetText(url: String): String =
    addonHttpClient
        .get(url) {
            accept(ContentType.Application.Json)
        }
        .let { response ->
            val payload = response.readBoundedText()
            if (!response.status.isSuccess()) {
                error(runBlocking { getString(Res.string.network_request_failed_http, response.status.value) })
            }
            if (payload.isBlank()) {
                throw IllegalStateException(runBlocking { getString(Res.string.network_empty_response_body) })
            }
            payload
        }

actual suspend fun httpPostJson(url: String, body: String): String =
    addonHttpClient
        .post(url) {
            accept(ContentType.Application.Json)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(body)
        }
        .let { response ->
            val payload = response.readBoundedText()
            if (!response.status.isSuccess()) {
                error(runBlocking { getString(Res.string.network_request_failed_http, response.status.value) })
            }
            if (payload.isBlank()) {
                throw IllegalStateException(runBlocking { getString(Res.string.network_empty_response_body) })
            }
            payload
        }

actual suspend fun httpGetTextWithHeaders(
    url: String,
    headers: Map<String, String>,
): String =
    addonHttpClient
        .get(url) {
            accept(ContentType.Application.Json)
            headers.forEach { (key, value) ->
                header(key, value)
            }
        }
        .let { response ->
            val payload = response.readBoundedText()
            if (!response.status.isSuccess()) {
                error(runBlocking { getString(Res.string.network_request_failed_http, response.status.value) })
            }
            if (payload.isBlank()) {
                throw IllegalStateException(runBlocking { getString(Res.string.network_empty_response_body) })
            }
            payload
        }

actual suspend fun httpPostJsonWithHeaders(
    url: String,
    body: String,
    headers: Map<String, String>,
): String =
    addonHttpClient
        .post(url) {
            accept(ContentType.Application.Json)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            headers.forEach { (key, value) ->
                header(key, value)
            }
            setBody(body)
        }
        .let { response ->
            val payload = response.readBoundedText()
            if (!response.status.isSuccess()) {
                error(runBlocking { getString(Res.string.network_request_failed_http, response.status.value) })
            }
            if (payload.isBlank()) {
                throw IllegalStateException(runBlocking { getString(Res.string.network_empty_response_body) })
            }
            payload
        }

actual suspend fun httpRequestRaw(
    method: String,
    url: String,
    headers: Map<String, String>,
    body: String,
    followRedirects: Boolean,
    maxResponseBodyBytes: Int,
    bodyBytes: ByteArray?,
): RawHttpResponse =
    (if (followRedirects) addonHttpClient else addonHttpClientNoRedirects)
        .request {
            url(url)
            this.method = HttpMethod.parse(method.uppercase())
            headers.forEach { (key, value) ->
                header(key, value)
            }
            // PROPFIND/DELETE carry bodies too (WebDAV's XML query was
            // silently dropped, C3); GET/HEAD never do.
            val hasBody = bodyBytes?.isNotEmpty() == true || body.isNotEmpty()
            if (this.method == HttpMethod.Post || this.method == HttpMethod.Put ||
                this.method == HttpMethod.Patch ||
                (hasBody && this.method != HttpMethod.Get && this.method != HttpMethod.Head)
            ) {
                setBody(bodyBytes ?: body)
            }
        }
        .let { response ->
            // Read at most cap+1 bytes: truncating after an unbounded
            // body<ByteArray>() (the old code) allocated the whole
            // attacker-controlled response first.
            val cap = maxResponseBodyBytes.coerceAtLeast(0)
            val receivedBytes = response.bodyAsChannel()
                .readRemaining(cap.toLong() + 1L).readByteArray()
            val limitedBytes = receivedBytes.copyOf(minOf(receivedBytes.size, cap))
            val decoded = limitedBytes.decodeToString()
            RawHttpResponse(
                status = response.status.value,
                statusText = response.status.description,
                url = response.call.request.url.toString(),
                body = if (receivedBytes.size > limitedBytes.size) "$decoded\n...[truncated]" else decoded,
                bodyBytes = limitedBytes,
                headers = response.headers.entries().associate { (name, values) ->
                    name.lowercase() to values.joinToString(",")
                },
            )
        }

/**
 * Bounded text body matching the desktop/Android cap: at most
 * [API_RESPONSE_MAX_BYTES] are retained (gzip expansion included, since
 * the channel is post-decompression) with a truncation suffix, instead
 * of `bodyAsText()` allocating an unbounded playlist/EPG/plugin body.
 */
private suspend fun HttpResponse.readBoundedText(): String {
    val received = bodyAsChannel()
        .readRemaining(API_RESPONSE_MAX_BYTES.toLong() + 1L).readByteArray()
    val limited = received.copyOf(minOf(received.size, API_RESPONSE_MAX_BYTES))
    val decoded = limited.decodeToString()
    return if (received.size > limited.size) "$decoded\n...[truncated]" else decoded
}
