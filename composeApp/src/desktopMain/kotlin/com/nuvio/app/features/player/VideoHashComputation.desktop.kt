package com.nuvio.app.features.player

import com.nuvio.app.features.addons.desktopHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

private const val ChunkSize = 65536L

/** Total budget across HEAD + head + tail, matching the repository timeout. */
private const val HashBudgetMs = 3_000L

/**
 * Stream-source headers accompany hash requests; OkHttp only strips
 * `Authorization` on a cross-host redirect, so custom credential headers
 * (Cookie/API keys) would leak to the redirect target. Keep only Range /
 * Accept / User-Agent once the origin changes (tag = intended origin).
 */
private class StripHashCredentialsOnRedirect : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val origin = request.tag(String::class.java)
        val url = request.url
        if (origin == null || origin == "${url.scheme}://${url.host}") {
            return chain.proceed(request)
        }
        val stripped = request.newBuilder()
        request.headers.names().forEach { name ->
            if (name.lowercase() !in setOf("accept", "range", "user-agent")) {
                stripped.removeHeader(name)
            }
        }
        return chain.proceed(stripped.build())
    }
}

private val hashClient = desktopHttpClient.newBuilder()
    .addNetworkInterceptor(StripHashCredentialsOnRedirect())
    .connectTimeout(3, TimeUnit.SECONDS)
    .readTimeout(3, TimeUnit.SECONDS)
    .build()

internal actual suspend fun computeVideoHash(
    url: String,
    headers: Map<String, String>,
): Pair<String, Long>? = withContext(Dispatchers.IO) {
    runCatching {
        // Blocking execute() ignores coroutine cancellation, so enforce the
        // budget here: each call gets only the time left as its callTimeout.
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(HashBudgetMs)
        val fileSize = contentLength(url, headers, deadlineNanos) ?: return@runCatching null
        if (fileSize < ChunkSize * 2) return@runCatching null
        val head = chunkSum(url, headers, 0, fileSize, deadlineNanos) ?: return@runCatching null
        val tail = chunkSum(url, headers, fileSize - ChunkSize, fileSize, deadlineNanos) ?: return@runCatching null
        "%016x".format(fileSize + head + tail) to fileSize
    }.getOrNull()
}

/** Client whose whole call (connect + read) fits before [deadlineNanos]. */
private fun hashClientBefore(deadlineNanos: Long) =
    hashClient.newBuilder()
        .callTimeout(
            (deadlineNanos - System.nanoTime()).coerceAtLeast(1L),
            TimeUnit.NANOSECONDS,
        )
        .build()

private fun Request.Builder.withHeaders(
    url: String,
    headers: Map<String, String>,
): Request.Builder {
    headers.forEach { (name, value) -> header(name, value) }
    url.toHttpUrlOrNull()?.let { parsed ->
        tag(String::class.java, "${parsed.scheme}://${parsed.host}")
    }
    return this
}

private fun contentLength(url: String, headers: Map<String, String>, deadlineNanos: Long): Long? {
    if (System.nanoTime() >= deadlineNanos) return null
    val request = Request.Builder().url(url).head().withHeaders(url, headers).build()
    hashClientBefore(deadlineNanos).newCall(request).execute().use { response ->
        if (!response.isSuccessful) return null
        if (response.header("Accept-Ranges").equals("none", ignoreCase = true)) return null
        return response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 }
    }
}

private fun chunkSum(
    url: String,
    headers: Map<String, String>,
    offset: Long,
    fileSize: Long,
    deadlineNanos: Long,
): Long? {
    if (System.nanoTime() >= deadlineNanos) return null
    val request = Request.Builder()
        .url(url)
        .withHeaders(url, headers)
        .header("Range", "bytes=$offset-${offset + ChunkSize - 1}")
        .build()
    hashClientBefore(deadlineNanos).newCall(request).execute().use { response ->
        if (response.code != 206) return null
        // A 206 for the wrong range would silently produce a wrong hash
        // (and persist it): require the exact range/total we asked for.
        val contentRange = response.header("Content-Range")?.trim()
        if (contentRange != null &&
            contentRange != "bytes $offset-${offset + ChunkSize - 1}/$fileSize"
        ) {
            return null
        }
        val bytes = response.body?.byteStream()?.readNBytes(ChunkSize.toInt()) ?: return null
        if (bytes.size < ChunkSize) return null
        val longs = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asLongBuffer()
        var sum = 0L
        while (longs.hasRemaining()) sum += longs.get()
        return sum
    }
}
