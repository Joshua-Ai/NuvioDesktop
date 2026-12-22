package com.nuvio.app.core.ui

import coil3.ComponentRegistry
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.request.crossfade
import com.nuvio.app.core.memory.AppMemoryRelief
import com.nuvio.app.core.memory.DesktopMemoryPressureMonitor
import com.nuvio.app.core.network.NuvioDns
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import coil3.network.CacheStrategy
import coil3.network.NetworkClient
import coil3.network.NetworkFetcher
import coil3.network.NetworkHeaders
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.NetworkResponseBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.Path

private const val ImageMemoryCacheBytes = 256L * 1024 * 1024
private const val ImageDiskCacheBytes = 512L * 1024 * 1024

// Performance mode (low-end devices, e.g. Surface Go 2): fewer concurrent
// image requests so browsing does not crowd out playback, and a memory
// cache half the normal size. It is deliberately not smaller: at card
// decode sizes (~640 px long edge) 80 MB held under a hundred posters, so
// scrolling back re-decoded constantly — visible pop-in plus the very CPU
// work performance mode exists to avoid. 128 MB keeps several rows
// resident within a 4-8 GB machine's budget. The disk cache stays at the
// normal size: disk is cheap, and evicting it only buys re-downloads and
// re-decodes. These are read once when the loader/client is built, so
// toggling the setting applies the new caps on next launch.
private const val PerformanceImageMemoryCacheBytes = 128L * 1024 * 1024
private const val PerformanceImageDiskCacheBytes = ImageDiskCacheBytes

internal actual val platformProvidesImageLoader: Boolean = false

private val DesktopImageOkHttpClient: OkHttpClient by lazy {
    val performanceMode = PerformanceSettingsRepository.isEnabled
    OkHttpClient.Builder()
        // System DNS by default; DNS-over-HTTPS when enabled in settings.
        .dns(NuvioDns)
        .dispatcher(
            Dispatcher().apply {
                maxRequests = if (performanceMode) 16 else 64
                maxRequestsPerHost = if (performanceMode) 6 else 16
            },
        )
        .connectionPool(
            ConnectionPool(if (performanceMode) 6 else 16, 5, TimeUnit.MINUTES),
        )
        .callTimeout(30, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()
}

private object DesktopOkHttpNetworkClient : NetworkClient {
    override suspend fun <T> executeRequest(
        request: NetworkRequest,
        block: suspend (response: NetworkResponse) -> T,
    ): T {
        val okHttpRequest = request.toOkHttpRequest()
        val call = DesktopImageOkHttpClient.newCall(okHttpRequest)
        val response = awaitCall(call)
        return response.use { res ->
            block(res.toNetworkResponse())
        }
    }
}

private suspend fun awaitCall(call: Call): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation {
        runCatching { call.cancel() }
    }
    call.enqueue(
        object : Callback {
            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) {
                    continuation.resume(response) { _, res, _ ->
                        res.close()
                    }
                } else {
                    response.close()
                }
            }

            override fun onFailure(call: Call, e: IOException) {
                if (!call.isCanceled() && continuation.isActive) {
                    continuation.resumeWithException(e)
                }
            }
        },
    )
}

private suspend fun NetworkRequest.toOkHttpRequest(): Request {
    val builder = Request.Builder().url(url)
    for ((key, values) in headers.asMap()) {
        for (value in values) {
            builder.addHeader(key, value)
        }
    }
    val okHttpBody = body?.let { requestBody ->
        val buffer = Buffer()
        requestBody.writeTo(buffer)
        buffer.readByteArray().toRequestBody(headers["Content-Type"]?.toMediaTypeOrNull())
    }
    builder.method(method, okHttpBody)
    return builder.build()
}

private fun Response.toNetworkResponse(): NetworkResponse {
    val responseHeaders = NetworkHeaders.Builder().apply {
        for (i in 0 until headers.size) {
            add(headers.name(i), headers.value(i))
        }
    }.build()
    val responseBody = body?.source()?.let(::OkHttpSourceResponseBody)
    return NetworkResponse(
        code = code,
        requestMillis = sentRequestAtMillis,
        responseMillis = receivedResponseAtMillis,
        headers = responseHeaders,
        body = responseBody,
        delegate = this,
    )
}

private const val MaxImageResponseBytes = 32L * 1024 * 1024

private class OkHttpSourceResponseBody(
    private val source: BufferedSource,
) : NetworkResponseBody {
    // Stream with a hard cap: a single hostile/slow image response must not
    // fill memory/disk (disk-cache cap only bounds retention afterwards).
    private fun copyCapped(sink: BufferedSink) {
        var total = 0L
        val input = source.inputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > MaxImageResponseBytes) {
                throw IOException("Image response exceeds $MaxImageResponseBytes bytes")
            }
            sink.write(buffer, 0, read)
        }
        sink.flush()
    }

    override suspend fun writeTo(sink: BufferedSink) {
        withContext(Dispatchers.IO) {
            source.use { copyCapped(sink) }
        }
    }

    override suspend fun writeTo(fileSystem: FileSystem, path: Path) {
        withContext(Dispatchers.IO) {
            source.use {
                fileSystem.write(path) {
                    copyCapped(this)
                }
            }
        }
    }

    override fun close() {
        source.close()
    }
}

internal actual fun ImageLoader.Builder.configurePlatformImageLoader(): ImageLoader.Builder {
    // Disable multi-frame alpha crossfades on desktop so scrolling through poster rows does not
    // continuously composite dozens of transitioning image layers on top of scroll frames.
    val performanceMode = PerformanceSettingsRepository.isEnabled
    val memoryCacheMaxBytes =
        if (performanceMode) PerformanceImageMemoryCacheBytes else ImageMemoryCacheBytes
    val memoryCache = MemoryCache.Builder()
        .maxSizeBytes(memoryCacheMaxBytes)
        .build()
    // Memory relief: let AppMemoryRelief trim this cache to a fraction of
    // its cap (before playback / under pressure) instead of only clearing
    // it outright, and start the desktop pressure monitor that triggers
    // relief when physical memory runs low. Both are idempotent across
    // loader rebuilds; the trim hook always points at the newest cache.
    AppMemoryRelief.registerPlatformTrim { fraction ->
        memoryCache.trimToSize((memoryCacheMaxBytes * fraction.coerceIn(0.0, 1.0)).toLong())
    }
    DesktopMemoryPressureMonitor.start()
    return crossfade(false).memoryCache { memoryCache }.diskCache {
        DiskCache.Builder()
            .directory(FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "coil3_desktop_image_cache")
            .maxSizeBytes(
                if (performanceMode) PerformanceImageDiskCacheBytes else ImageDiskCacheBytes,
            )
            .build()
    }
}

internal actual fun ComponentRegistry.Builder.addPlatformDecoders() {
    // Prefer HTTP/2 multiplexed OkHttp with direct disk-cache hits over HTTP/1.1 Ktor CIO on desktop.
    add(
        NetworkFetcher.Factory(
            networkClient = { DesktopOkHttpNetworkClient },
            cacheStrategy = { CacheStrategy.DEFAULT },
        ),
    )
    add(SkiaGifDecoder.Factory())
    add(SvgEmbeddedImageDecoder.Factory())
    add(HighQualitySkiaImageDecoder.Factory())
}
