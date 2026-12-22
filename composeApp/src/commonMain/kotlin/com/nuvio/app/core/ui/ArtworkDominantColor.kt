package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import coil3.SingletonImageLoader
import coil3.PlatformContext
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.kmpalette.extensions.painter.rememberPainterDominantColorState
import com.kmpalette.DominantColorState
import com.kmpalette.rememberDominantColorState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.Painter
import com.nuvio.app.features.details.components.loadedBackdropImageBitmap
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val PALETTE_SAMPLE_PX = 96
/** Performance mode keeps the wash but samples smaller (Go 2). */
private const val PerformancePaletteSamplePx = 64
/** Smaller on low-end hardware (performance mode), e.g. Surface Go 2. */
private val cacheCapacity: Int
    get() = if (PerformanceSettingsRepository.isEnabled) 64 else 256

private val NoTint = Color.Transparent

object ArtworkDominantColorCache {
    // Touched from composition (main), effects and prefetch concurrently:
    // every access is lock-guarded, including get's LRU remove+reinsert.
    private val lock = SynchronizedObject()
    private val entries = LinkedHashMap<String, Color>()
    private val inFlight = mutableMapOf<String, Deferred<Color?>>()

    fun get(url: String): Color? = synchronized(lock) {
        val color = entries.remove(url) ?: return@synchronized null
        entries[url] = color
        color
    }

    fun put(url: String, color: Color) {
        synchronized(lock) {
            entries.remove(url)
            entries[url] = color
            while (entries.size > cacheCapacity) {
                entries.remove(entries.keys.first())
            }
        }
    }

    /** Memory-relief hook: drop every sampled tint. */
    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    /**
     * Share one sampling job per URL: hero, wash and prefetch asking for
     * the same artwork await the same [Deferred] instead of each decoding
     * and running the palette. [start] runs under the lock and must only
     * launch the job, not suspend.
     */
    internal fun inFlightOrStart(url: String, start: () -> Deferred<Color?>): Deferred<Color?> =
        synchronized(lock) {
            inFlight[url] ?: start().also { inFlight[url] = it }
        }

    internal fun finishInFlight(url: String) {
        // Only the owning job can reach here while its entry is present:
        // a successor is created only after this entry is removed.
        synchronized(lock) { inFlight.remove(url) }
    }
}

sealed interface ArtworkTint {
    data object Pending : ArtworkTint
    data object None : ArtworkTint
    data class Tinted(val value: Color) : ArtworkTint
}

@Composable
fun rememberArtworkDominantColor(url: String?, enabled: Boolean = true): Color? =
    (rememberArtworkTint(url, enabled) as? ArtworkTint.Tinted)?.value

@Composable
fun rememberArtworkTint(url: String?, enabled: Boolean = true): ArtworkTint {
    val key = url?.takeIf { it.isNotBlank() }
    var color by remember(key) { mutableStateOf(key?.let(ArtworkDominantColorCache::get)) }
    var failed by remember(key) { mutableStateOf(false) }
    val platformContext = LocalPlatformContext.current

    val bitmapState = rememberDominantColorState(
        defaultColor = NoTint,
        defaultOnColor = NoTint,
        isSwatchValid = isBrightDominantSwatch,
    )
    val painterState = rememberPainterDominantColorState(
        defaultColor = NoTint,
        defaultOnColor = NoTint,
        isSwatchValid = isBrightDominantSwatch,
    )

    LaunchedEffect(key, enabled) {
        if (!enabled || key == null || color != null) return@LaunchedEffect
        // Tint sampling is image hydration for a background wash: in
        // performance mode it waits out playback, then samples as before.
        PlaybackWorkGate.awaitNonessentialWorkAllowed()
        if (color != null) return@LaunchedEffect
        val sampled = sampleArtworkDominantColor(key, platformContext, bitmapState, painterState)
        if (sampled != null) color = sampled else failed = true
    }

    val resolved = color
    return when {
        key == null -> ArtworkTint.None
        resolved == null -> if (failed) ArtworkTint.None else ArtworkTint.Pending
        resolved == NoTint -> ArtworkTint.None
        else -> ArtworkTint.Tinted(resolved)
    }
}

@Composable
fun PrefetchArtworkDominantColors(urls: List<String>) {
    val platformContext = LocalPlatformContext.current
    val bitmapState = rememberDominantColorState(
        defaultColor = NoTint,
        defaultOnColor = NoTint,
        isSwatchValid = isBrightDominantSwatch,
    )
    val painterState = rememberPainterDominantColorState(
        defaultColor = NoTint,
        defaultOnColor = NoTint,
        isSwatchValid = isBrightDominantSwatch,
    )
    LaunchedEffect(urls) {
        // Prefetching tints is speculative: deferred in performance mode
        // during playback, capped to a small batch during playback otherwise.
        PlaybackWorkGate.awaitNonessentialWorkAllowed()
        val cap = when {
            PerformanceSettingsRepository.isEnabled -> 4
            PlaybackWorkGate.isPlaybackActive -> 4
            else -> 24
        }
        urls.filter { it.isNotBlank() }.distinct().take(cap).forEach { url ->
            if (ArtworkDominantColorCache.get(url) == null) {
                sampleArtworkDominantColor(url, platformContext, bitmapState, painterState)
            }
        }
    }
}

/**
 * Sampling runs on Default (palette extraction is CPU work that used to
 * run on the effect's main dispatcher) in its own scope, so one caller
 * leaving composition does not cancel a sample other callers await.
 */
private val artworkSampleScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/**
 * Callers pass their remembered palette state objects, and a key change
 * can leave an earlier sample running against the same object as its
 * successor. Serialize the updateFrom+read pair (64/96px, cheap) so
 * concurrent samples on Default cannot interleave on shared state;
 * image fetching still runs in parallel.
 */
private val paletteExtractionMutex = Mutex()

private suspend fun sampleArtworkDominantColor(
    url: String,
    platformContext: PlatformContext,
    bitmapState: DominantColorState<ImageBitmap>,
    painterState: DominantColorState<Painter>,
): Color? {
    ArtworkDominantColorCache.get(url)?.let { return it }
    val job = ArtworkDominantColorCache.inFlightOrStart(url) {
        artworkSampleScope.async {
            try {
                sampleArtworkDominantColorUncached(url, platformContext, bitmapState, painterState)
            } finally {
                ArtworkDominantColorCache.finishInFlight(url)
            }
        }
    }
    return job.await()
}

private suspend fun sampleArtworkDominantColorUncached(
    url: String,
    platformContext: PlatformContext,
    bitmapState: DominantColorState<ImageBitmap>,
    painterState: DominantColorState<Painter>,
): Color? {
    val samplePx = if (PerformanceSettingsRepository.isEnabled) {
        PerformancePaletteSamplePx
    } else {
        PALETTE_SAMPLE_PX
    }
    val request = ImageRequest.Builder(platformContext)
        .data(url)
        .size(samplePx, samplePx)
        .build()
    val result = SingletonImageLoader.get(platformContext).execute(request) as? SuccessResult ?: return null
    val bitmap = loadedBackdropImageBitmap(result)
    val extracted = paletteExtractionMutex.withLock {
        runCatching {
            if (bitmap != null) {
                bitmapState.updateFrom(bitmap)
                bitmapState.color
            } else {
                painterState.updateFrom(result.image.asPainter(platformContext))
                painterState.color
            }
        }.getOrNull()
    } ?: return null
    val resolved = extracted.brightenedDominant(fallback = NoTint)
    ArtworkDominantColorCache.put(url, resolved)
    return resolved
}
