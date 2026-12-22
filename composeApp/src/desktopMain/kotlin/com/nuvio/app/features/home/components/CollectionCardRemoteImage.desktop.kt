package com.nuvio.app.features.home.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.ui.NuvioAsyncImage as AsyncImage
import com.nuvio.app.core.ui.NuvioDesktopImageScaling
import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode

private const val MAX_FRAME_DIMENSION = 512

// Imported/synced cover URLs are arbitrary: cap the download and the source
// frame size so a huge GIF cannot OOM a 4 GB Surface Go 2 before the 512px
// frame cap applies. Oversized GIFs fall back to the static cover/first frame.
private const val MAX_GIF_BYTES = 16 * 1024 * 1024
private const val MAX_SOURCE_DIMENSION = 2048

// 2048x2048 still allocates a 16 MiB source bitmap per animator before
// downscaling; cap total pixels as well as each dimension, and cap
// frame count so the delay table / decode loop stay bounded.
private const val MAX_SOURCE_PIXELS = 2048 * 1024
private const val MAX_GIF_FRAMES = 1_000

// Codec cache budget in retained compressed bytes (count alone allowed
// 15 x 16 MiB). Prefetch admission is bounded too: the download
// semaphore caps concurrency, not queue length.
private const val MAX_CODEC_CACHE_BYTES = 48L * 1024 * 1024
private const val MAX_PREFETCH_IN_FLIGHT = 8

// Cap simultaneous GIF decode loops; extra cards show their static cover
// until a slot frees up instead of every visible card decoding at once.
private const val MAX_CONCURRENT_ANIMATORS = 3

// How many decoded gif bytes we're willing to keep on disk between app runs.
// Count alone allowed 200 x 16MiB = 3.2GiB; bound total bytes too.
private const val MAX_DISK_CACHE_FILES = 200
private const val MAX_DISK_CACHE_BYTES = 256L * 1024 * 1024

private val desktopGifHttpClient by lazy {
    HttpClient(CIO) {
        followRedirects = true
        engine {
            requestTimeout = 15_000
        }
    }
}

private val downloadSemaphore = Semaphore(4)
private val animatorSemaphore = Semaphore(MAX_CONCURRENT_ANIMATORS)

// Hover-started animators get their own small pool instead of queueing
// behind the background cap: cards without a static cover animate
// continuously and can hold every background permit for as long as they
// are visible, which starved the one card the user is actually pointing
// at (it stayed on its static cover until a background card left the
// screen). A single pointer can hover one card at a time; the second
// permit only covers enter/exit overlap while the previous animator is
// being cancelled.
private val hoverAnimatorSemaphore = Semaphore(2)

// Disk-persisted cache of raw gif bytes, so a gif that was ever hovered doesn't need to hit
// the network again on the next app launch - only the very first hover ever pays network cost.
private val gifDiskCacheDir: Path by lazy {
    DesktopStorage.cacheDir.resolve("gif-cache").also {
        runCatching { Files.createDirectories(it) }
    }
}

private fun gifDiskCacheFile(url: String): Path {
    val hash = MessageDigest.getInstance("SHA-256")
        .digest(url.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    return gifDiskCacheDir.resolve("$hash.gif")
}

private fun readGifDiskCache(url: String): ByteArray? = runCatching {
    val file = gifDiskCacheFile(url)
    when {
        !Files.exists(file) -> null
        Files.size(file) > MAX_GIF_BYTES -> {
            Files.deleteIfExists(file)
            null
        }
        else -> Files.readAllBytes(file)
    }
}.getOrNull()

private fun writeGifDiskCache(url: String, bytes: ByteArray) {
    runCatching {
        val target = gifDiskCacheFile(url)
        Files.createDirectories(target.parent)
        val pending = Files.createTempFile(target.parent, target.fileName.toString(), ".part")
        try {
            Files.write(pending, bytes)
            runCatching {
                Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }.getOrElse {
                Files.move(pending, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(pending)
        }
        trimGifDiskCache()
    }
}

// Best-effort LRU trim so the cache folder doesn't grow unbounded over many app sessions.
private fun trimGifDiskCache() {
    runCatching {
        // Exclude other writers' in-flight .part files: trimming must
        // never delete a download mid-write.
        val files = Files.list(gifDiskCacheDir).use { stream ->
            stream.filter { Files.isRegularFile(it) && !it.fileName.toString().endsWith(".part") }
                .toList()
        }
        var totalBytes = files.sumOf { runCatching { Files.size(it) }.getOrDefault(0L) }
        if (files.size <= MAX_DISK_CACHE_FILES && totalBytes <= MAX_DISK_CACHE_BYTES) return
        val oldestFirst = files
            .sortedBy { runCatching { Files.getLastModifiedTime(it) }.getOrNull() }
        var remaining = files.size
        for (file in oldestFirst) {
            if (remaining <= MAX_DISK_CACHE_FILES && totalBytes <= MAX_DISK_CACHE_BYTES) break
            val size = runCatching { Files.size(file) }.getOrDefault(0L)
            if (runCatching { Files.deleteIfExists(file) }.getOrDefault(false)) {
                remaining--
                totalBytes -= size
            }
        }
    }
}

internal class GifCodecHolder(
    val codec: Codec,
    val frameDelaysMs: List<Long>,
    val width: Int,
    val height: Int,
    val targetWidth: Int,
    val targetHeight: Int,
    val needsScale: Boolean,
    val byteSize: Int = 0,
    // Skia repetitionCount: 0 = loop forever, >0 = play count.
    val repetitionCount: Int = 0,
)

private fun GifCodecHolder.decodeFrame(index: Int, target: Bitmap, fullBitmap: Bitmap?) {
    if (fullBitmap == null) {
        synchronized(codec) { codec.readPixels(target, index) }
        return
    }
    synchronized(codec) { codec.readPixels(fullBitmap, index) }
    val image = Image.makeFromBitmap(fullBitmap)
    try {
        Canvas(target).use { canvas ->
            canvas.drawImageRect(
                image,
                Rect.makeWH(width.toFloat(), height.toFloat()),
                Rect.makeWH(targetWidth.toFloat(), targetHeight.toFloat()),
                SamplingMode.LINEAR,
                null,
                true,
            )
        }
    } finally {
        image.close()
    }
}

// LRU cache of GIF codecs, bounded by count AND retained bytes.
// Eviction never closes the codec: a visible/hovered card can retain
// the holder, and Codec is a Skia Managed object whose cleaner
// releases native memory after the last user drops it. Explicit close
// here would invalidate a live card's codec and crash readPixels.
private val gifCodecCache = LinkedHashMap<String, GifCodecHolder?>(16, 0.75f, true)

private fun trimGifCodecCacheLocked() {
    var totalBytes = gifCodecCache.values.sumOf { (it?.byteSize ?: 0).toLong() }
    val iterator = gifCodecCache.entries.iterator()
    while ((gifCodecCache.size > 15 || totalBytes > MAX_CODEC_CACHE_BYTES) &&
        iterator.hasNext()
    ) {
        val eldest = iterator.next()
        totalBytes -= (eldest.value?.byteSize ?: 0).toLong()
        iterator.remove()
    }
}

// URLs confirmed to decode as a single still frame. Tracked separately from gifCodecCache
// (capped at 15 heavy native codecs) so scrolling past 15 static hover cards does not evict
// them and repeatedly re-fetch/re-decode the same still images.
private const val MAX_STATIC_IMAGE_URLS = 2_048
private val staticImageUrls = object : LinkedHashMap<String, Unit>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean =
        size > MAX_STATIC_IMAGE_URLS
}

// Long-lived scope for background prefetch/decode work that should survive a single card's
// composition (e.g. the card scrolls off-screen right after a prefetch was kicked off).
private val gifLoaderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

// Tracks in-flight loads so two composables hovering/prefetching the same url concurrently
// share one download+decode instead of racing two network requests.
private val inFlightGifLoads = mutableMapOf<String, Deferred<GifCodecHolder?>>()

// A decoded still image can be remembered without an animation. A failed load is retryable.
private class DecodedGif(val holder: GifCodecHolder?)

private fun isGifLoadResolved(url: String): Boolean = synchronized(gifCodecCache) {
    gifCodecCache.containsKey(url) || staticImageUrls.containsKey(url)
}

internal suspend fun loadDesktopGifCodec(
    url: String,
    prefetch: Boolean = false,
): GifCodecHolder? {
    val deferred = synchronized(gifCodecCache) {
        if (staticImageUrls.containsKey(url)) return null
        if (gifCodecCache.containsKey(url)) return gifCodecCache[url]
        // Speculative prefetch must not queue unboundedly behind the
        // download semaphore (scrolling a long shelf queued every GIF,
        // and hover loads waited behind them). Hover loads always run.
        if (prefetch && inFlightGifLoads.size >= MAX_PREFETCH_IN_FLIGHT) return null

        inFlightGifLoads[url] ?: gifLoaderScope.async(start = CoroutineStart.LAZY) {
            val decoded = downloadSemaphore.withPermit { loadGifContent(url) }
            if (decoded != null) {
                synchronized(gifCodecCache) {
                    if (decoded.holder != null) {
                        staticImageUrls.remove(url)
                        gifCodecCache[url] = decoded.holder
                        trimGifCodecCacheLocked()
                    } else {
                        gifCodecCache.remove(url)
                        staticImageUrls[url] = Unit
                    }
                }
            }
            decoded?.holder
        }.also { load ->
            inFlightGifLoads[url] = load
            load.invokeOnCompletion {
                synchronized(gifCodecCache) {
                    if (inFlightGifLoads[url] === load) inFlightGifLoads.remove(url)
                }
            }
        }
    }
    return deferred.await()
}

private suspend fun loadGifContent(url: String): DecodedGif? {
    val cachedBytes = readGifDiskCache(url)
    if (cachedBytes != null) {
        decodeGifBytes(cachedBytes)?.let { decoded ->
            if (decoded.holder == null) {
                runCatching { Files.deleteIfExists(gifDiskCacheFile(url)) }
            }
            return decoded
        }
        runCatching { Files.deleteIfExists(gifDiskCacheFile(url)) }
    }

    return try {
        val response = desktopGifHttpClient.get(url) {
            header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36",
            )
        }
        if (!response.status.isSuccess()) return null
        // Oversized is permanent for this URL: negative-cache it (as a
        // still) instead of re-downloading on every recomposition.
        // HTTP errors above stay retryable.
        if ((response.contentLength() ?: 0L) > MAX_GIF_BYTES) return DecodedGif(null)

        // Stream with a hard cap: absent/chunked/understated
        // Content-Length previously buffered the whole body (x4
        // concurrent) before the size check ran.
        val bytes = response.bodyAsChannel()
            .readRemaining(MAX_GIF_BYTES + 1L)
            .readByteArray()
        if (bytes.size > MAX_GIF_BYTES) return DecodedGif(null)
        val decoded = decodeGifBytes(bytes) ?: return null
        if (decoded.holder != null) {
            writeGifDiskCache(url, bytes)
        }
        decoded
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }
}

private fun decodeGifBytes(bytes: ByteArray): DecodedGif? {
    val codec = try {
        Codec.makeFromData(Data.makeFromBytes(bytes))
    } catch (_: Exception) {
        return null
    }

    var retained = false
    try {
        val count = codec.frameCount
        val w = codec.width
        val h = codec.height
        if (count < 1 || w <= 0 || h <= 0) return null
        if (count == 1) return DecodedGif(null)
        // The full-size source bitmap is allocated before downscaling.
        if (w > MAX_SOURCE_DIMENSION || h > MAX_SOURCE_DIMENSION ||
            w.toLong() * h.toLong() > MAX_SOURCE_PIXELS ||
            count > MAX_GIF_FRAMES
        ) {
            return DecodedGif(null)
        }

        val scale = if (w > MAX_FRAME_DIMENSION || h > MAX_FRAME_DIMENSION) {
            minOf(MAX_FRAME_DIMENSION.toFloat() / w, MAX_FRAME_DIMENSION.toFloat() / h)
        } else 1f

        val tw = (w * scale).toInt().coerceAtLeast(1)
        val th = (h * scale).toInt().coerceAtLeast(1)
        val needsScale = tw != w || th != h

        val delays = List(count) { i ->
            val duration = codec.getFrameInfo(i).duration
            if (duration > 0) duration.toLong() else 100L
        }
        val decoded = DecodedGif(
            GifCodecHolder(
                codec = codec,
                frameDelaysMs = delays,
                width = w,
                height = h,
                targetWidth = tw,
                targetHeight = th,
                needsScale = needsScale,
                byteSize = bytes.size,
                repetitionCount = runCatching { codec.repetitionCount }.getOrDefault(0),
            ),
        )
        retained = true
        return decoded
    } catch (_: Exception) {
        return null
    } finally {
        if (!retained) codec.close()
    }
}

@Composable
internal actual fun CollectionCardRemoteImage(
    imageUrl: String,
    staticImageUrl: String?,
    contentDescription: String,
    modifier: Modifier,
    contentScale: ContentScale,
    animateIfPossible: Boolean,
    animateOnHoverOnly: Boolean,
) {
    val hoverInteractionSource = remember { MutableInteractionSource() }
    val isHovered by hoverInteractionSource.collectIsHoveredAsState()

    val shouldAnimate = animateIfPossible &&
        (isHovered || (!animateOnHoverOnly && staticImageUrl.isNullOrBlank()))

    var composeBitmap by remember(imageUrl) { mutableStateOf<ImageBitmap?>(null) }

    // Prefetch as soon as the card becomes visible (not on hover) so the codec is already
    // downloaded/decoded and cached by the time the user actually hovers - hover then reads
    // straight from gifCodecCache with zero network/decode delay.
    // OnHover cards mostly never get hovered: prefetching every composed
    // one queues downloads/decodes that compete with posters. The hover
    // path below loads on demand instead.
    if (animateIfPossible && !animateOnHoverOnly) {
        LaunchedEffect(imageUrl) {
            // Prefetch is background work: never compete with playback
            // (hover loads below are user-initiated and still run).
            if (!PlaybackWorkGate.isPlaybackActive && !isGifLoadResolved(imageUrl)) {
                loadDesktopGifCodec(imageUrl, prefetch = true)
            }
        }
    }

    if (shouldAnimate) {
        var codecHolder by remember(imageUrl) {
            mutableStateOf(synchronized(gifCodecCache) { gifCodecCache[imageUrl] })
        }

        LaunchedEffect(imageUrl) {
            if (codecHolder == null && !isGifLoadResolved(imageUrl)) {
                codecHolder = loadDesktopGifCodec(imageUrl)
            }
        }

        val currentHolder = codecHolder
        if (currentHolder != null && currentHolder.frameDelaysMs.isNotEmpty()) {
            LaunchedEffect(imageUrl, currentHolder) {
                // Read once at launch, deliberately not a LaunchedEffect
                // key: a card that is already animating in the background
                // keeps its background permit (and frame position) when
                // hovered, while an animator started by hover uses the
                // hover pool and never waits behind background cards.
                val animatorPermit = if (isHovered) hoverAnimatorSemaphore else animatorSemaphore
                animatorPermit.withPermit {
                    val buffers = listOf(Bitmap(), Bitmap())
                    val fullBitmap = if (currentHolder.needsScale) Bitmap() else null
                    try {
                        val target = ImageInfo.makeN32Premul(currentHolder.targetWidth, currentHolder.targetHeight)
                        if (!buffers.all { it.allocPixels(target) }) return@LaunchedEffect
                        val source = ImageInfo.makeN32Premul(currentHolder.width, currentHolder.height)
                        if (fullBitmap?.allocPixels(source) == false) return@LaunchedEffect

                        var frameIndex = 0
                        var back = 0
                        var consecutiveFailures = 0
                        var playsRemaining = currentHolder.repetitionCount
                        while (true) {
                            val decodedFrame = withContext(Dispatchers.Default) {
                                runCatching {
                                    currentHolder.decodeFrame(frameIndex, buffers[back], fullBitmap)
                                    buffers[back].asComposeImageBitmap()
                                }.getOrNull()
                            }
                            if (decodedFrame != null) {
                                composeBitmap = decodedFrame
                                back = 1 - back
                                consecutiveFailures = 0
                            } else if (++consecutiveFailures >= 3) {
                                // A permanently failing codec must not
                                // burn an animator permit + wakeups
                                // every >=33ms forever.
                                break
                            }

                            // Clamp pathological 1-10ms frame delays: ~100fps
                            // decode+recomposition per card buys nothing.
                            delay(
                                currentHolder.frameDelaysMs.getOrElse(frameIndex) { 100L }
                                    .coerceAtLeast(33L),
                            )
                            frameIndex++
                            if (frameIndex >= currentHolder.frameDelaysMs.size) {
                                frameIndex = 0
                                // One-shot / finite GIFs stop on their
                                // last frame instead of looping forever.
                                if (playsRemaining > 0 && --playsRemaining == 0) break
                            }
                        }
                    } finally {
                        // Only clear our own frame: a newer animator for
                        // a changed URL may already have published.
                        if (composeBitmap != null && shouldAnimate) {
                            composeBitmap = null
                        }
                        buffers.forEach(Bitmap::close)
                        fullBitmap?.close()
                    }
                }
            }
        }
    } else {
        composeBitmap = null
    }

    val context = LocalPlatformContext.current
    // Always prefer the static cover for the base layer. In perf mode /
    // artwork-Off / inactive-tab (animateIfPossible=false) picking the GIF
    // here made Coil download+decode it anyway, defeating the gate.
    val displayImageUrl = collectionCardBaseImageUrl(imageUrl, staticImageUrl)
    val request = remember(context, displayImageUrl) {
        ImageRequest.Builder(context)
            .data(displayImageUrl)
            .memoryCacheKey("home-collection:$displayImageUrl")
            .diskCacheKey(displayImageUrl)
            .build()
    }

    val animatedFrame = composeBitmap
    Box(modifier = modifier.hoverable(hoverInteractionSource)) {
        // Base layer only until an animated frame exists; drawing the
        // static image under every opaque frame is wasted raster work.
        if (animatedFrame == null) {
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                modifier = Modifier.matchParentSize(),
                contentScale = contentScale,
                filterQuality = FilterQuality.Medium,
                desktopImageScaling = NuvioDesktopImageScaling.Card,
            )
        }

        if (animatedFrame != null) {
            Image(
                bitmap = animatedFrame,
                contentDescription = contentDescription,
                modifier = Modifier.matchParentSize(),
                contentScale = contentScale,
                filterQuality = FilterQuality.Medium,
            )
        }
    }
}
