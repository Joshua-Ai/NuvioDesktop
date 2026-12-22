package com.nuvio.app.features.servers.mediabrowser

import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.core.network.readBoundedResponseBody
import com.nuvio.app.core.sync.SyncClientIdentity
import com.nuvio.app.features.servers.ServerException
import com.nuvio.app.features.servers.ServerFailure
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.getPlatform
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.contentLength
import io.ktor.http.encodeURLPathPart
import io.ktor.http.encodedPath
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

internal class MediaBrowserClient(
    private val authorizationHeader: String,
    private val http: HttpClient,
) {
    val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    val deviceId: String
        get() = ServerRepository.profileDeviceId(SyncClientIdentity.currentClientId())

    suspend fun <T> get(
        baseUrl: String,
        path: String,
        deserializer: DeserializationStrategy<T>,
        token: String? = null,
        query: Map<String, String?> = emptyMap(),
    ): T = try {
        json.decodeFromString(deserializer, execute(HttpMethod.Get, baseUrl, path, token, query).body)
    } catch (error: SerializationException) {
        throw ServerException(ServerFailure.FAILED, "Unreadable server reply")
    } catch (error: IllegalArgumentException) {
        throw ServerException(ServerFailure.FAILED, "Unreadable server reply")
    }

    suspend fun execute(
        method: HttpMethod,
        baseUrl: String,
        path: String,
        token: String?,
        query: Map<String, String?> = emptyMap(),
        body: String? = null,
        allowRedirect: Boolean = false,
    ): ApiResponse {
        val response = try {
            http.prepareRequest(buildUrl(baseUrl, path, query)) {
                this.method = method
                header("Accept", "application/json")
                header(authorizationHeader, authorizationValue(token))
                if (body != null) {
                    header("Content-Type", "application/json")
                    setBody(body)
                }
            }.execute { response ->
                ApiResponse(
                    status = response.status.value,
                    body = readBoundedResponseBody(response.bodyAsChannel(), response.contentLength()),
                    location = response.headers["Location"],
                    retryAfter = response.headers["Retry-After"],
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: ServerException) {
            throw error
        } catch (error: Exception) {
            if (error.message?.contains("size limit", ignoreCase = true) == true) {
                throw ServerException(ServerFailure.FAILED, "Server reply too large")
            }
            throw ServerException(ServerFailure.UNREACHABLE)
        }
        if (allowRedirect && response.status in 300..399) return response
        throwForStatus(response.status, response.retryAfter)
        return response
    }

    fun authorizationHeaders(token: String): Map<String, String> = mapOf(authorizationHeader to authorizationValue(token))

    fun authorizationValue(token: String?): String = buildString {
        append("MediaBrowser Client=\"Nuvio\", Device=\"")
        append(getPlatform().name.headerValue())
        append("\", DeviceId=\"")
        append(deviceId.headerValue())
        append("\", Version=\"")
        append(AppVersionConfig.VERSION_NAME.headerValue())
        append('"')
        if (token != null) {
            append(", Token=\"")
            append(token.headerValue())
            append('"')
        }
    }

    private fun throwForStatus(status: Int, retryAfter: String? = null) {
        val failure = when {
            status in 200..299 -> return
            status == 401 -> ServerFailure.AUTH_REQUIRED
            status == 403 -> ServerFailure.FORBIDDEN
            status == 404 -> ServerFailure.NOT_FOUND
            // 429/413 are not "unreachable": retrying immediately or blaming
            // the network hides a rate limit / oversized reply.
            status == 429 || status == 413 -> ServerFailure.FAILED
            status in 500..599 -> ServerFailure.UNREACHABLE
            else -> ServerFailure.FAILED
        }
        val suffix = retryAfter?.takeIf { it.isNotBlank() }?.let { " retry-after=$it" }.orEmpty()
        throw ServerException(failure, "HTTP $status$suffix")
    }
}

internal class ApiResponse(
    val status: Int,
    val body: String,
    val location: String?,
    val retryAfter: String? = null,
) {
    override fun toString(): String = "ApiResponse(status=$status)"
}

internal fun buildUrl(baseUrl: String, path: String, query: Map<String, String?> = emptyMap()): String {
    require(path.startsWith('/'))
    val base = Url(baseUrl)
    require(base.protocol == URLProtocol.HTTP || base.protocol == URLProtocol.HTTPS)
    return URLBuilder(base).apply {
        encodedPath = base.encodedPath.trimEnd('/') + path
        parameters.clear()
        fragment = ""
        query.forEach { (key, value) -> if (value != null) parameters.append(key, value) }
    }.buildString()
}

internal fun pathSegment(value: String): String = value.encodeURLPathPart()

internal fun normalizeServerAddress(input: String, apiPath: String = ""): String? {
    var value = input.trim().trimEnd('/')
    if (value.isEmpty()) return null
    if (!value.contains("://")) value = "http://$value"
    val url = runCatching { Url(value) }.getOrNull() ?: return null
    if (url.protocol != URLProtocol.HTTP && url.protocol != URLProtocol.HTTPS) return null
    if (url.host.isBlank() || !url.user.isNullOrEmpty() || !url.password.isNullOrEmpty()) return null
    val path = url.encodedPath.trimEnd('/')
        .removeSuffix("/web/index.html")
        .removeSuffix("/web")
        .trimEnd('/')
        .let { if (apiPath.isNotEmpty() && it.endsWith(apiPath, ignoreCase = true)) it.dropLast(apiPath.length) else it }
    return URLBuilder(url).apply {
        encodedPath = path
        parameters.clear()
        fragment = ""
    }.buildString().trimEnd('/')
}

private fun String.headerValue(): String = filter { it != '"' && it != '\r' && it != '\n' }
