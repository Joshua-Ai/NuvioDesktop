package com.nuvio.app.features.player.seekpreview

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import co.touchlab.kermit.Logger
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.math.abs

/**
 * Seek-bar thumbnails (Enhanced "seek preview"), desktop-adapted subset.
 *
 * Enhanced generates pictures with a second decoder (Android: ExoPlayer /
 * native thumbnailer, iOS: FFmpeg) and, on iOS, pre-generates a whole-movie
 * set in the background. That background set is deliberately NOT ported: on
 * the target Surface Go 2 it would compete with playback for CPU, GPU decode
 * and bandwidth. Desktop instead:
 *  - is opt-in only ([PlayerSettingsRepository] `seekThumbnailsEnabled`,
 *    default off; Enhanced defaults on) and forced off in performance mode;
 *  - generates on demand only, one frame at a time (global concurrency 1),
 *    debounced while the pointer sweeps the timeline;
 *  - buckets positions to [SeekThumbnailBucketMs] and caps both the memory
 *    cache here and the desktop disk cache by count and bytes (LRU).
 *
 * Frame source: desktop reuses the bundled libmpv (already JNA-loaded for
 * audio-sync spot reads) as a short-lived headless instance per frame
 * (`vo=image`, one frame, no audio/subs). No ffmpeg binary is bundled with
 * Desktop, and screenshotting the playing instance would require seeking it,
 * so neither of those routes is used. Android/iOS actuals return no
 * generator (the Enhanced mobile sources are not in this tree), which makes
 * the feature unavailable there rather than faking frames.
 *
 * Both desktop surfaces render thumbnails: the Compose timeline and the
 * native WebView controls (controls.js hover/scrub -> frame data URL in
 * PlayerControlsState). Known gap: DRM/ClearKey streams cannot be decoded
 * by the second instance (no keys) and disable themselves after failures.
 */
internal const val SeekThumbnailBucketMs = 10_000L
internal const val SeekThumbnailMaxCachedFrames = 120
internal const val SeekThumbnailMaxCachedBytes = 24L * 1024 * 1024
internal const val SeekThumbnailMaxFrameBytes = 512 * 1024

private const val HoverDebounceMs = 250L
private const val MaxConsecutiveFailures = 3

/** A cached frame further than this from the pointer is not shown. */
private const val MaxShownDistanceMs = 20_000L

private val log = Logger.withTag("SeekThumbnails")

/**
 * Blocking frame producer for one stream. Implementations run on a
 * single-permit dispatcher; [generateJpeg] must honour [cancel] promptly.
 */
internal interface SeekThumbnailGenerator {
    /** JPEG bytes for the frame near [positionMs], or null on failure. */
    fun generateJpeg(positionMs: Long): ByteArray?

    fun cancel()

    /** True when the last [generateJpeg] returned null because of [cancel], not a failure. */
    fun wasCancelled(): Boolean = false

    fun close()
}

internal expect fun openSeekThumbnailGenerator(
    url: String,
    headers: Map<String, String>,
    persistToDisk: Boolean,
): SeekThumbnailGenerator?

internal fun seekThumbnailBucket(positionMs: Long, durationMs: Long): Long {
    if (durationMs <= 0L) return 0L
    val bucket = (positionMs.coerceIn(0L, durationMs) + SeekThumbnailBucketMs / 2) /
        SeekThumbnailBucketMs * SeekThumbnailBucketMs
    return bucket.coerceAtMost(durationMs)
}

/** LRU cache capped by entry count and total JPEG bytes. Main-thread confined. */
internal class SeekThumbnailCache(
    private val maxFrames: Int = SeekThumbnailMaxCachedFrames,
    private val maxBytes: Long = SeekThumbnailMaxCachedBytes,
) {
    class Entry(val jpeg: ByteArray, val bitmap: ImageBitmap) {
        val jpegBytes: Int get() = jpeg.size
    }

    private val entries = LinkedHashMap<Long, Entry>()
    private var totalBytes = 0L

    val size: Int get() = entries.size

    fun get(bucketMs: Long): Entry? {
        val entry = entries.remove(bucketMs) ?: return null
        entries[bucketMs] = entry
        return entry
    }

    fun nearest(bucketMs: Long, withinMs: Long): Pair<Long, Entry>? {
        var best: Pair<Long, Entry>? = null
        var bestDistance = Long.MAX_VALUE
        for ((key, entry) in entries) {
            val distance = abs(key - bucketMs)
            if (distance < bestDistance) {
                bestDistance = distance
                best = key to entry
            }
        }
        return best?.takeIf { bestDistance <= withinMs }
    }

    fun put(bucketMs: Long, jpeg: ByteArray, bitmap: ImageBitmap) {
        if (jpeg.size > maxBytes) return
        entries.remove(bucketMs)?.let { totalBytes -= it.jpegBytes }
        entries[bucketMs] = Entry(jpeg, bitmap)
        totalBytes += jpeg.size
        while (entries.size > maxFrames || totalBytes > maxBytes) {
            val eldest = entries.keys.firstOrNull() ?: break
            entries.remove(eldest)?.let { totalBytes -= it.jpegBytes }
        }
    }

    fun clear() {
        entries.clear()
        totalBytes = 0L
    }
}

internal class SeekThumbnailFrame(
    val positionMs: Long,
    val bitmap: ImageBitmap,
    private val jpeg: ByteArray,
) {
    /** Data URL for the native WebView controls; computed once per frame. */
    val dataUrl: String by lazy { "data:image/jpeg;base64," + Base64.encode(jpeg) }
}

@Stable
internal class SeekThumbnailController(
    private val url: String,
    private val headers: Map<String, String>,
    private val persistToDisk: Boolean,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val generationDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val cache = SeekThumbnailCache()

    private var generator: SeekThumbnailGenerator? = null
    private var generatorOpened = false
    private var pendingJob: Job? = null
    private var wantedBucket: Long? = null
    private var consecutiveFailures = 0

    @Volatile
    private var disposed = false

    var frame by mutableStateOf<SeekThumbnailFrame?>(null)
        private set

    var isUnavailable by mutableStateOf(false)
        private set

    /** Pointer/scrub is over [positionMs]; show a cached frame, queue the exact bucket. */
    fun request(positionMs: Long, durationMs: Long) {
        if (disposed || isUnavailable || durationMs <= 0L) return
        if (PerformanceSettingsRepository.isEnabled) {
            // Performance mode forces thumbnails off even if opted in.
            cancelPending()
            frame = null
            return
        }
        val bucket = seekThumbnailBucket(positionMs, durationMs)
        cache.get(bucket)?.let { entry ->
            if (frame?.positionMs != bucket) {
                frame = SeekThumbnailFrame(bucket, entry.bitmap, entry.jpeg)
            }
            if (wantedBucket != bucket) cancelPending()
            return
        }
        val near = cache.nearest(bucket, MaxShownDistanceMs)
        if (frame?.positionMs != near?.first) {
            frame = near?.let { SeekThumbnailFrame(it.first, it.second.bitmap, it.second.jpeg) }
        }
        if (wantedBucket == bucket && pendingJob?.isActive == true) return
        wantedBucket = bucket
        // Sweeping to a new bucket must interrupt the in-flight extraction,
        // not just its coroutine: the blocking generateJpeg would otherwise
        // hold the global permit for up to its full timeout.
        generator?.cancel()
        pendingJob?.cancel()
        pendingJob = scope.launch {
            // Debounce sweeps: only generate where the pointer settles.
            delay(HoverDebounceMs)
            generate(bucket)
        }
    }

    fun endHover() {
        cancelPending()
        frame = null
    }

    fun dispose() {
        disposed = true
        cancelPending()
        scope.cancel()
        generator?.cancel()
        val active = generator
        generator = null
        if (active != null) {
            CoroutineScope(generationDispatcher).launch { runCatching { active.close() } }
        }
        cache.clear()
    }

    private fun cancelPending() {
        pendingJob?.cancel()
        pendingJob = null
        wantedBucket = null
        generator?.cancel()
    }

    private suspend fun generate(bucket: Long) {
        // Global permit: never more than one thumbnail decoder app-wide,
        // even across episode/source switches.
        val jpeg = try {
            generationPermit.withPermit {
                withContext(generationDispatcher) {
                    if (disposed) null else openGenerator()?.generateJpeg(bucket)
                }
            }
        } catch (error: Throwable) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            log.w { "thumbnail at ${bucket}ms failed (${error::class.simpleName})" }
            null
        }
        if (disposed) return
        val bitmap = jpeg
            ?.takeIf { it.isNotEmpty() && it.size <= SeekThumbnailMaxFrameBytes }
            ?.let { bytes -> runCatching { bytes.decodeToImageBitmap() }.getOrNull() }
        if (jpeg == null || bitmap == null) {
            // Pointer sweeps cancel in-flight work; that is not a failure.
            if (generator?.wasCancelled() != true) onFailure()
            return
        }
        consecutiveFailures = 0
        cache.put(bucket, jpeg, bitmap)
        if (wantedBucket == bucket) {
            frame = SeekThumbnailFrame(bucket, bitmap, jpeg)
        }
    }

    private fun openGenerator(): SeekThumbnailGenerator? {
        if (!generatorOpened) {
            generatorOpened = true
            generator = runCatching { openSeekThumbnailGenerator(url, headers, persistToDisk) }
                .onFailure { log.w { "no thumbnail generator for this stream (${it::class.simpleName})" } }
                .getOrNull()
            if (generator == null) {
                scope.launch { isUnavailable = true }
            }
        }
        return generator
    }

    private fun onFailure() {
        consecutiveFailures++
        if (consecutiveFailures >= MaxConsecutiveFailures) {
            log.w { "seek thumbnails disabled for this stream after $consecutiveFailures failures" }
            isUnavailable = true
            frame = null
            cancelPending()
        }
    }

    private companion object {
        val generationPermit = Semaphore(1)
    }
}

/**
 * Controller for [url], or null when thumbnails are off (not opted in,
 * performance mode, live/no URL). Re-created when the stream changes.
 * Private viewing passes [persistToDisk] = false so frames stay in memory.
 */
@Composable
internal fun rememberSeekThumbnailController(
    url: String?,
    headers: Map<String, String>,
    persistToDisk: Boolean,
    enabled: Boolean,
): SeekThumbnailController? {
    val controller = remember(url, headers, persistToDisk, enabled) {
        if (enabled && !url.isNullOrBlank()) {
            SeekThumbnailController(url, headers, persistToDisk)
        } else {
            null
        }
    }
    DisposableEffect(controller) {
        onDispose { controller?.dispose() }
    }
    return controller
}
