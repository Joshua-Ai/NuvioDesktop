package com.nuvio.app.features.debrid

import com.nuvio.app.features.addons.RawHttpResponse
import com.nuvio.app.features.addons.DefaultRawHttpResponseMaxBytes
import com.nuvio.app.features.addons.httpRequestRaw
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal data class DebridApiResponse<T>(
    val status: Int,
    val body: T?,
    val rawBody: String,
    /** The HTTP layer cut the body at the response cap; [body] is null, never a partial decode. */
    val truncated: Boolean = false,
) {
    val isSuccessful: Boolean
        get() = status in 200..299
}

internal object DebridApiJson {
    @OptIn(ExperimentalSerializationApi::class)
    val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }
}

internal object TorboxApiClient {
    private const val BASE_URL = "https://api.torbox.app"
    // Keep each page bounded; season packs can contain large file arrays.
    private const val cloudListResponseMaxBytes = 16 * 1024 * 1024
    // A single torrent's file array (season pack) and a 100-hash cache-check
    // answer both outgrow the 1 MiB default cap (debrid-final2 D5); raised
    // but still bounded, so a hostile/buggy provider cannot buffer unbounded.
    private const val torrentResponseMaxBytes = 8 * 1024 * 1024
    private const val cacheCheckResponseMaxBytes = 4 * 1024 * 1024

    suspend fun startDeviceAuthorization(
        appName: String,
    ): DebridApiResponse<TorboxEnvelopeDto<TorboxDeviceAuthorizationDto>> =
        requestWithoutAuth(
            method = "GET",
            url = "$BASE_URL/v1/api/user/auth/device/start?${
                queryString("app" to appName)
            }",
        )

    suspend fun redeemDeviceAuthorization(
        deviceCode: String,
    ): DebridApiResponse<TorboxEnvelopeDto<TorboxDeviceTokenDto>> =
        requestWithoutAuth(
            method = "POST",
            url = "$BASE_URL/v1/api/user/auth/device/token",
            body = DebridApiJson.json.encodeToString(TorboxDeviceTokenRequestDto(deviceCode = deviceCode)),
            contentType = "application/json",
        )

    suspend fun validateApiKey(apiKey: String): Boolean =
        getUser(apiKey.trim()).status in 200..299

    private suspend fun getUser(apiKey: String): RawHttpResponse =
        httpRequestRaw(
            method = "GET",
            url = "$BASE_URL/v1/api/user/me",
            headers = authHeaders(apiKey),
            body = "",
        )

    suspend fun checkCached(
        apiKey: String,
        hashes: List<String>,
    ): DebridApiResponse<TorboxEnvelopeDto<Map<String, TorboxCachedItemDto>>> {
        val normalizedHashes = hashes
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() }
            .distinct()
        if (normalizedHashes.isEmpty()) {
            return DebridApiResponse(
                status = 200,
                body = TorboxEnvelopeDto(success = true, data = emptyMap()),
                rawBody = "",
            )
        }
        val body = DebridApiJson.json.encodeToString(
            TorboxCheckCachedRequestDto(hashes = normalizedHashes),
        )
        return request(
            method = "POST",
            url = "$BASE_URL/v1/api/torrents/checkcached?format=object",
            apiKey = apiKey,
            body = body,
            contentType = "application/json",
            maxResponseBodyBytes = cacheCheckResponseMaxBytes,
        )
    }

    suspend fun createTorrent(apiKey: String, magnet: String): DebridApiResponse<TorboxEnvelopeDto<TorboxCreateTorrentDataDto>> {
        // Unpredictable and absent from the magnet: a crafted magnet must not
        // be able to forge a part boundary and inject form fields.
        var boundary = "NuvioDebrid${kotlin.random.Random.nextLong().toULong().toString(16)}"
        while (boundary in magnet) {
            boundary = "NuvioDebrid${kotlin.random.Random.nextLong().toULong().toString(16)}"
        }
        val body = multipartFormBody(
            boundary = boundary,
            "magnet" to magnet,
            "add_only_if_cached" to "true",
            "allow_zip" to "false",
        )
        return request(
            method = "POST",
            url = "$BASE_URL/v1/api/torrents/createtorrent",
            apiKey = apiKey,
            body = body,
            contentType = "multipart/form-data; boundary=$boundary",
        )
    }

    suspend fun getTorrent(apiKey: String, id: Int): DebridApiResponse<TorboxEnvelopeDto<TorboxTorrentDataDto>> =
        request(
            method = "GET",
            url = "$BASE_URL/v1/api/torrents/mylist?${
                queryString(
                    "id" to id.toString(),
                    "bypass_cache" to "true",
                )
            }",
            apiKey = apiKey,
            maxResponseBodyBytes = torrentResponseMaxBytes,
        )

    suspend fun listCloudTorrents(apiKey: String): DebridApiResponse<TorboxEnvelopeDto<List<TorboxCloudItemDto>>> =
        listCloudItems(apiKey, "torrents")

    suspend fun listCloudUsenet(apiKey: String): DebridApiResponse<TorboxEnvelopeDto<List<TorboxCloudItemDto>>> =
        listCloudItems(apiKey, "usenet")

    suspend fun listCloudWebDownloads(apiKey: String): DebridApiResponse<TorboxEnvelopeDto<List<TorboxCloudItemDto>>> =
        listCloudItems(apiKey, "webdl")

    private suspend fun listCloudItems(
        apiKey: String,
        kind: String,
    ): DebridApiResponse<TorboxEnvelopeDto<List<TorboxCloudItemDto>>> =
        fetchTorboxCloudPages { offset, limit ->
            request(
                method = "GET",
                url = "$BASE_URL/v1/api/$kind/mylist?offset=$offset&limit=$limit",
                apiKey = apiKey,
                maxResponseBodyBytes = cloudListResponseMaxBytes,
            )
        }

    // The token= query parameter is required by TorBox's requestdl endpoints
    // (their generated SDKs fill it in alongside the Bearer header), so it
    // cannot simply be dropped for the header (debrid-final2 D9). The key
    // therefore also rides in the URL: never log these URLs unredacted
    // (in-app log redaction covers token=), and DebridApiResponse carries
    // no URL back to callers.
    suspend fun requestDownloadLink(
        apiKey: String,
        torrentId: Int,
        fileId: Int?,
    ): DebridApiResponse<TorboxEnvelopeDto<String>> =
        request(
            method = "GET",
            url = "$BASE_URL/v1/api/torrents/requestdl?${
                queryString(
                    "token" to apiKey,
                    "torrent_id" to torrentId.toString(),
                    "file_id" to fileId?.toString(),
                    "zip_link" to "false",
                    "redirect" to "false",
                    "append_name" to "false",
                )
            }",
            apiKey = apiKey,
        )

    suspend fun requestCloudTorrentDownloadLink(
        apiKey: String,
        torrentId: String,
        fileId: String?,
    ): DebridApiResponse<TorboxEnvelopeDto<String>> =
        request(
            method = "GET",
            url = "$BASE_URL/v1/api/torrents/requestdl?${
                queryString(
                    "token" to apiKey,
                    "torrent_id" to torrentId,
                    "file_id" to fileId,
                    "zip_link" to "false",
                    "redirect" to "false",
                    "append_name" to "false",
                )
            }",
            apiKey = apiKey,
        )

    suspend fun requestCloudUsenetDownloadLink(
        apiKey: String,
        usenetId: String,
        fileId: String?,
    ): DebridApiResponse<TorboxEnvelopeDto<String>> =
        request(
            method = "GET",
            url = "$BASE_URL/v1/api/usenet/requestdl?${
                queryString(
                    "token" to apiKey,
                    "usenet_id" to usenetId,
                    "file_id" to fileId,
                    "zip_link" to "false",
                    "redirect" to "false",
                    "append_name" to "false",
                )
            }",
            apiKey = apiKey,
        )

    suspend fun requestCloudWebDownloadLink(
        apiKey: String,
        webId: String,
        fileId: String?,
    ): DebridApiResponse<TorboxEnvelopeDto<String>> =
        request(
            method = "GET",
            url = "$BASE_URL/v1/api/webdl/requestdl?${
                queryString(
                    "token" to apiKey,
                    "web_id" to webId,
                    "file_id" to fileId,
                    "zip_link" to "false",
                    "redirect" to "false",
                    "append_name" to "false",
                )
            }",
            apiKey = apiKey,
        )

    private suspend inline fun <reified T> request(
        method: String,
        url: String,
        apiKey: String,
        body: String = "",
        contentType: String? = null,
        maxResponseBodyBytes: Int = DefaultRawHttpResponseMaxBytes,
    ): DebridApiResponse<T> {
        val headers = authHeaders(apiKey) + listOfNotNull(
            contentType?.let { "Content-Type" to it },
            "Accept" to "application/json",
        )
        return debridRequest(DebridProviders.TORBOX_ID, apiKey) {
            httpRequestRaw(
                method = method,
                url = url,
                headers = headers,
                body = body,
                maxResponseBodyBytes = maxResponseBodyBytes,
            )
        }
    }

    private suspend inline fun <reified T> requestWithoutAuth(
        method: String,
        url: String,
        body: String = "",
        contentType: String? = null,
    ): DebridApiResponse<T> {
        val headers = listOfNotNull(
            contentType?.let { "Content-Type" to it },
            "Accept" to "application/json",
        ).toMap()
        val response = httpRequestRaw(
            method = method,
            url = url,
            headers = headers,
            body = body,
        )
        return response.toDebridApiResponse()
    }

    private fun authHeaders(apiKey: String): Map<String, String> =
        mapOf("Authorization" to "Bearer $apiKey")
}

internal object RealDebridApiClient {
    private const val BASE_URL = "https://api.real-debrid.com/rest/1.0"

    suspend fun validateApiKey(apiKey: String): Boolean =
        httpRequestRaw(
            method = "GET",
            url = "$BASE_URL/user",
            headers = authHeaders(apiKey.trim()),
            body = "",
        ).status in 200..299

    suspend fun addMagnet(apiKey: String, magnet: String): DebridApiResponse<RealDebridAddTorrentDto> =
        formRequest(
            method = "POST",
            url = "$BASE_URL/torrents/addMagnet",
            apiKey = apiKey,
            fields = listOf("magnet" to magnet),
        )

    suspend fun getTorrentInfo(apiKey: String, id: String): DebridApiResponse<RealDebridTorrentInfoDto> =
        request(
            method = "GET",
            url = "$BASE_URL/torrents/info/${encodePathSegment(id)}",
            apiKey = apiKey,
            // Season-pack file arrays outgrow the 1 MiB default (D5).
            maxResponseBodyBytes = 8 * 1024 * 1024,
        )

    suspend fun selectFiles(apiKey: String, id: String, files: String): DebridApiResponse<Unit> =
        formRequest(
            method = "POST",
            url = "$BASE_URL/torrents/selectFiles/${encodePathSegment(id)}",
            apiKey = apiKey,
            fields = listOf("files" to files),
        )

    suspend fun unrestrictLink(apiKey: String, link: String): DebridApiResponse<RealDebridUnrestrictLinkDto> =
        formRequest(
            method = "POST",
            url = "$BASE_URL/unrestrict/link",
            apiKey = apiKey,
            fields = listOf("link" to link),
        )

    suspend fun deleteTorrent(apiKey: String, id: String): DebridApiResponse<Unit> =
        request(
            method = "DELETE",
            url = "$BASE_URL/torrents/delete/${encodePathSegment(id)}",
            apiKey = apiKey,
        )

    private suspend inline fun <reified T> formRequest(
        method: String,
        url: String,
        apiKey: String,
        fields: List<Pair<String, String>>,
    ): DebridApiResponse<T> {
        val body = fields.joinToString("&") { (key, value) ->
            "${encodeFormValue(key)}=${encodeFormValue(value)}"
        }
        return request(
            method = method,
            url = url,
            apiKey = apiKey,
            body = body,
            contentType = "application/x-www-form-urlencoded",
        )
    }

    private suspend inline fun <reified T> request(
        method: String,
        url: String,
        apiKey: String,
        body: String = "",
        contentType: String? = null,
        maxResponseBodyBytes: Int = DefaultRawHttpResponseMaxBytes,
    ): DebridApiResponse<T> {
        val headers = authHeaders(apiKey) + listOfNotNull(
            contentType?.let { "Content-Type" to it },
            "Accept" to "application/json",
        )
        return debridRequest(DebridProviders.REAL_DEBRID_ID, apiKey) {
            httpRequestRaw(
                method = method,
                url = url,
                headers = headers,
                body = body,
                maxResponseBodyBytes = maxResponseBodyBytes,
            )
        }
    }

    private fun authHeaders(apiKey: String): Map<String, String> =
        mapOf("Authorization" to "Bearer $apiKey")
}

internal object PremiumizeApiClient {
    private const val BASE_URL = "https://www.premiumize.me"

    suspend fun validateApiKey(apiKey: String): Boolean {
        val response = accountInfo(apiKey.trim())
        return response.isSuccessful && response.body?.isSuccess == true
    }

    suspend fun startDeviceAuthorization(
        clientId: String,
    ): DebridApiResponse<PremiumizeDeviceAuthorizationDto> =
        formRequestWithoutAuth(
            method = "POST",
            url = "$BASE_URL/token",
            fields = listOf(
                "response_type" to "device_code",
                "client_id" to clientId,
            ),
        )

    suspend fun redeemDeviceAuthorization(
        clientId: String,
        deviceCode: String,
    ): DebridApiResponse<PremiumizeDeviceTokenDto> =
        formRequestWithoutAuth(
            method = "POST",
            url = "$BASE_URL/token",
            fields = listOf(
                "grant_type" to "device_code",
                "code" to deviceCode,
                "client_id" to clientId,
            ),
        )

    suspend fun accountInfo(apiKey: String): DebridApiResponse<PremiumizeAccountInfoDto> =
        request(
            method = "GET",
            url = "$BASE_URL/api/account/info",
            apiKey = apiKey,
        )

    suspend fun listAllItems(apiKey: String): DebridApiResponse<PremiumizeItemListAllDto> =
        request(
            method = "GET",
            url = "$BASE_URL/api/item/listall",
            apiKey = apiKey,
            // The whole account's items in one answer; the 1 MiB default
            // truncated real libraries (debrid-final2 D5).
            maxResponseBodyBytes = 16 * 1024 * 1024,
        )

    suspend fun itemDetails(
        apiKey: String,
        itemId: String,
    ): DebridApiResponse<PremiumizeItemDetailsDto> =
        request(
            method = "GET",
            url = "$BASE_URL/api/item/details?${queryString("id" to itemId)}",
            apiKey = apiKey,
            maxResponseBodyBytes = 4 * 1024 * 1024,
        )

    suspend fun directDownload(
        apiKey: String,
        source: String,
    ): DebridApiResponse<PremiumizeDirectDownloadDto> =
        formRequest(
            method = "POST",
            url = "$BASE_URL/api/transfer/directdl",
            apiKey = apiKey,
            fields = listOf("src" to source),
            // A pack's file list outgrows the 1 MiB default (D5).
            maxResponseBodyBytes = 8 * 1024 * 1024,
        )

    suspend fun checkCache(
        apiKey: String,
        items: List<String>,
    ): DebridApiResponse<PremiumizeCacheCheckDto> {
        val normalizedItems = items.map { it.trim() }.filter { it.isNotBlank() }
        if (normalizedItems.isEmpty()) {
            return DebridApiResponse(
                status = 200,
                body = PremiumizeCacheCheckDto(status = "success", response = emptyList()),
                rawBody = "",
            )
        }
        return formRequest(
            method = "POST",
            url = "$BASE_URL/api/cache/check",
            apiKey = apiKey,
            fields = normalizedItems.map { "items[]" to it },
            maxResponseBodyBytes = 4 * 1024 * 1024,
        )
    }

    private suspend inline fun <reified T> formRequestWithoutAuth(
        method: String,
        url: String,
        fields: List<Pair<String, String>>,
    ): DebridApiResponse<T> =
        requestWithoutAuth(
            method = method,
            url = url,
            body = formBody(fields),
            contentType = "application/x-www-form-urlencoded",
        )

    private suspend inline fun <reified T> formRequest(
        method: String,
        url: String,
        apiKey: String,
        fields: List<Pair<String, String>>,
        maxResponseBodyBytes: Int = DefaultRawHttpResponseMaxBytes,
    ): DebridApiResponse<T> =
        request(
            method = method,
            url = url,
            apiKey = apiKey,
            body = formBody(fields),
            contentType = "application/x-www-form-urlencoded",
            maxResponseBodyBytes = maxResponseBodyBytes,
        )

    private suspend inline fun <reified T> requestWithoutAuth(
        method: String,
        url: String,
        body: String = "",
        contentType: String? = null,
    ): DebridApiResponse<T> {
        val headers = listOfNotNull(
            contentType?.let { "Content-Type" to it },
            "Accept" to "application/json",
        ).toMap()
        val response = httpRequestRaw(
            method = method,
            url = url,
            headers = headers,
            body = body,
        )
        return response.toDebridApiResponse()
    }

    private suspend inline fun <reified T> request(
        method: String,
        url: String,
        apiKey: String,
        body: String = "",
        contentType: String? = null,
        maxResponseBodyBytes: Int = DefaultRawHttpResponseMaxBytes,
    ): DebridApiResponse<T> {
        val headers = authHeaders(apiKey) + listOfNotNull(
            contentType?.let { "Content-Type" to it },
            "Accept" to "application/json",
        )
        return debridRequest(DebridProviders.PREMIUMIZE_ID, apiKey) {
            httpRequestRaw(
                method = method,
                url = url,
                headers = headers,
                body = body,
                maxResponseBodyBytes = maxResponseBodyBytes,
            )
        }
    }

    private fun formBody(fields: List<Pair<String, String>>): String =
        fields.joinToString("&") { (key, value) ->
            "${encodeFormValue(key)}=${encodeFormValue(value)}"
        }

    private fun authHeaders(apiKey: String): Map<String, String> =
        mapOf("Authorization" to "Bearer $apiKey")

    private val PremiumizeAccountInfoDto.isSuccess: Boolean
        get() = status.equals("success", ignoreCase = true)
}

object DebridCredentialValidator {
    suspend fun validateProvider(providerId: String, apiKey: String): Boolean {
        val normalized = apiKey.trim()
        if (normalized.isBlank()) return false
        return DebridProviderApis.apiFor(providerId)?.validateApiKey(normalized) == true
    }
}

internal suspend fun fetchTorboxCloudPages(
    fetchPage: suspend (offset: Int, limit: Int) -> DebridApiResponse<TorboxEnvelopeDto<List<TorboxCloudItemDto>>>,
): DebridApiResponse<TorboxEnvelopeDto<List<TorboxCloudItemDto>>> {
    val items = mutableListOf<TorboxCloudItemDto>()
    val seenPageKeys = mutableSetOf<String>()
    var offset = 0
    var limit = 100
    var pages = 0
    while (true) {
        // A server ignoring offset must not loop forever accumulating pages.
        check(pages < MAX_TORBOX_CLOUD_PAGES && items.size < MAX_TORBOX_CLOUD_ITEMS) {
            "Torbox cloud list exceeds the paging limit."
        }
        pages += 1
        val response = fetchPage(offset, limit)
        // Retry only a locally truncated response, never an API or decoding error.
        if (response.isSuccessful && (response.truncated || isTruncatedRawBody(response.rawBody))) {
            check(limit > 1) { "Torbox cloud item exceeds the response size limit." }
            limit = (limit / 2).coerceAtLeast(1)
            continue
        }
        val envelope = response.body
        if (!response.isSuccessful || envelope == null || envelope.success == false) return response
        val page = envelope.data.orEmpty()
        if (page.isNotEmpty()) {
            val pageKey = page.joinToString(",") { item ->
                listOf(item.id?.toString().orEmpty(), item.hash.orEmpty(), item.name.orEmpty()).joinToString(":")
            }
            if (!seenPageKeys.add(pageKey)) {
                return response.copy(body = envelope.copy(data = items), rawBody = "")
            }
        }
        items.addAll(page)
        if (page.size < limit) {
            return response.copy(body = envelope.copy(data = items), rawBody = "")
        }
        offset += page.size
    }
}

private const val MAX_TORBOX_CLOUD_PAGES = 200
private const val MAX_TORBOX_CLOUD_ITEMS = 20_000

/**
 * Authenticated debrid request under the provider's 429 cooldown (N2):
 * while cooling down this returns a synthetic 429 without touching the
 * network, and a real 429 starts the cooldown from its Retry-After.
 * Unauthenticated device-auth polling is exempt; it already backs off.
 */
private suspend inline fun <reified T> debridRequest(
    providerId: String,
    apiKey: String,
    block: suspend () -> RawHttpResponse,
): DebridApiResponse<T> {
    if (DebridRateLimit.isCoolingDown(providerId, apiKey)) {
        return DebridApiResponse(status = DEBRID_RATE_LIMITED_STATUS, body = null, rawBody = "")
    }
    val response = block()
    if (response.status == DEBRID_RATE_LIMITED_STATUS) {
        DebridRateLimit.recordRateLimited(
            providerId = providerId,
            apiKey = apiKey,
            retryAfterHeader = response.headers.entries
                .firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }?.value,
        )
    }
    return response.toDebridApiResponse()
}

/** The HTTP layer's truncation marker; a body carrying it was cut at the cap. */
internal fun isTruncatedRawBody(rawBody: String): Boolean = rawBody.endsWith("\n...[truncated]")

/**
 * A truncated 200 must never decode as a partial answer: cache checks read
 * a null body as UNKNOWN, whereas a partial decode could read as
 * NOT_CACHED for hashes whose entries were cut off (debrid-final2 D5).
 */
private inline fun <reified T> RawHttpResponse.toDebridApiResponse(): DebridApiResponse<T> {
    val truncated = isTruncatedRawBody(body)
    return DebridApiResponse(
        status = status,
        body = if (truncated) null else decodeBody<T>(),
        rawBody = body,
        truncated = truncated,
    )
}

private inline fun <reified T> RawHttpResponse.decodeBody(): T? {
    if (body.isBlank() || T::class == Unit::class) return null
    return try {
        DebridApiJson.json.decodeFromString<T>(body)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun multipartFormBody(boundary: String, vararg fields: Pair<String, String>): String =
    buildString {
        fields.forEach { (name, value) ->
            append("--").append(boundary).append("\r\n")
            append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n")
            append(value).append("\r\n")
        }
        append("--").append(boundary).append("--\r\n")
    }
