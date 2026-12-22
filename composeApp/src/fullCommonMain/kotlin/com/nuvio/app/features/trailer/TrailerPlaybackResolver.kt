package com.nuvio.app.features.trailer

import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

actual object TrailerPlaybackResolver {
    private val extractor by lazy { InAppYouTubeExtractor() }
    private val cacheMutex = Mutex()
    private var playbackCache = emptyMap<String, CachedPlaybackSource>()

    /**
     * Extraction is expensive (watch page + client requests + probes), so
     * concurrent resolves are capped (1 in performance mode, 2 otherwise)
     * and identical concurrent resolves join one extraction instead of
     * each running their own. Failures are negative-cached briefly so a
     * title with no usable trailer doesn't re-extract on every hover.
     */
    private val extractionSlots = Semaphore(MAX_CONCURRENT_EXTRACTIONS)
    private val performanceExtractionSlots = Semaphore(1)
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val inFlightMutex = Mutex()
    private val inFlight = mutableMapOf<String, Deferred<TrailerPlaybackSource?>>()

    actual suspend fun resolveFromYouTubeUrl(
        youtubeUrl: String,
        maxHeight: Int?,
    ): TrailerPlaybackSource? {
        if (youtubeUrl.isBlank()) return null
        // A capped (performance-mode ambient) source must never satisfy an
        // uncapped request or vice versa, so the cap is part of the key.
        val cacheKey = "$youtubeUrl|maxHeight=${maxHeight ?: 0}"
        cacheMutex.withLock {
            playbackCache = playbackCache.filterValues { entry -> !entry.isExpired() }
            playbackCache[cacheKey]?.let { cached ->
                TrailerExtractionPlatform.diagnostic(
                    "cache hit ageMs=${cached.cachedAt.elapsedNow().inWholeMilliseconds}",
                )
                return cached.source
            }
        }
        return dedupeInFlight(cacheKey) {
            val slots = if (PerformanceSettingsRepository.isEnabled) {
                performanceExtractionSlots
            } else {
                extractionSlots
            }
            val source = slots.withPermit {
                extractor.extractPlaybackSource(youtubeUrl, maxHeight = maxHeight)
            }
            cacheMutex.withLock {
                val entry = CachedPlaybackSource(
                    source = source,
                    cachedAt = TimeSource.Monotonic.markNow(),
                )
                // Bounded: drop eldest entries past the cap.
                playbackCache = (playbackCache + (cacheKey to entry))
                    .entries
                    .toList()
                    .takeLast(MAX_CACHE_ENTRIES)
                    .associate { it.key to it.value }
            }
            source
        }
    }

    actual suspend fun resolveSingleUrlFromYouTubeUrl(youtubeUrl: String): String? {
        if (youtubeUrl.isBlank()) return null
        return extractor.extractSingleUrl(youtubeUrl)
    }

    private suspend fun dedupeInFlight(
        key: String,
        block: suspend () -> TrailerPlaybackSource?,
    ): TrailerPlaybackSource? {
        val deferred = inFlightMutex.withLock {
            inFlight[key] ?: serviceScope.async { block() }.also { created ->
                inFlight[key] = created
                created.invokeOnCompletion {
                    serviceScope.launch {
                        inFlightMutex.withLock {
                            if (inFlight[key] === created) inFlight.remove(key)
                        }
                    }
                }
            }
        }
        return deferred.await()
    }

    private data class CachedPlaybackSource(
        val source: TrailerPlaybackSource?,
        val cachedAt: TimeMark,
    ) {
        fun isExpired(): Boolean =
            cachedAt.elapsedNow() >= if (source == null) NegativeCacheTtl else PlaybackCacheTtl
    }
}

private const val MAX_CONCURRENT_EXTRACTIONS = 2
private const val MAX_CACHE_ENTRIES = 32
private val PlaybackCacheTtl = 10.minutes
private val NegativeCacheTtl = 5.minutes
