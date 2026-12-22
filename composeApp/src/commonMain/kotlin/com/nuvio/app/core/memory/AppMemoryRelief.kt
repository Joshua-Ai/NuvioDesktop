package com.nuvio.app.core.memory

import com.nuvio.app.core.ui.ArtworkDominantColorCache
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.streams.StreamSearchSessions
import com.nuvio.app.features.tmdb.TmdbMetadataService
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** How hard [AppMemoryRelief.onMemoryWarning] should shed. */
enum class MemoryPressureSeverity {
    /** Trim to size: keep enough resident that returning to browse is not a cold re-decode. */
    WARN,

    /** Full clear of every relief-reachable cache. */
    CRITICAL,
}

/**
 * Memory-relief hooks (ported from Enhanced, extended for desktop).
 *
 * Trims the details metadata cache (keeping only the on-screen title),
 * idle stream-search sessions, sampled artwork tints and the TMDB
 * enrichment cache, plus platform image-cache hooks registered by the app
 * shell / image loader: a full release ([registerPlatformRelease], Coil
 * clear) and, where the platform supports it, a trim-to-fraction
 * ([registerPlatformTrim], desktop Coil) so relief can lend memory to the
 * player without forcing a poster pop-in storm on return.
 *
 * Triggers: [beforePlayback] / [beforeSourceScraping] (Enhanced parity),
 * performance mode turning on, Android `onTrimMemory` (see MainActivity),
 * and the desktop memory-pressure monitor. Warning calls are throttled
 * with backoff so sustained pressure cannot thrash the caches in a
 * clear -> refetch -> clear loop; a CRITICAL escalation is never blocked
 * by an earlier WARN.
 */
object AppMemoryRelief {
    private val lock = SynchronizedObject()

    @Volatile
    private var platformRelease: (() -> Unit)? = null

    @Volatile
    private var platformTrim: ((fraction: Double) -> Unit)? = null

    // Guarded by lock.
    private var lastRelief: TimeSource.Monotonic.ValueTimeMark? = null
    private var lastSeverity: MemoryPressureSeverity? = null
    private var reliefInterval: Duration = BASE_RELIEF_INTERVAL

    fun registerPlatformRelease(release: () -> Unit) {
        platformRelease = release
    }

    /** Unregisters [release] only if it is still the registered hook. */
    fun unregisterPlatformRelease(release: () -> Unit) {
        synchronized(lock) {
            if (platformRelease === release) platformRelease = null
        }
    }

    /**
     * Registers a trim-to-fraction image-cache hook (fraction of the
     * cache's configured cap to retain, 0..1). Preferred over the full
     * release for WARN / before-playback relief.
     */
    fun registerPlatformTrim(trim: (fraction: Double) -> Unit) {
        platformTrim = trim
    }

    fun unregisterPlatformTrim(trim: (fraction: Double) -> Unit) {
        synchronized(lock) {
            if (platformTrim === trim) platformTrim = null
        }
    }

    fun onMemoryWarning(severity: MemoryPressureSeverity = MemoryPressureSeverity.CRITICAL) {
        val accepted = synchronized(lock) {
            val last = lastRelief
            val escalating = severity == MemoryPressureSeverity.CRITICAL &&
                lastSeverity != MemoryPressureSeverity.CRITICAL
            if (last != null && !escalating && last.elapsedNow() < reliefInterval) {
                false
            } else {
                // Repeated accepted warnings under sustained pressure back
                // off (10 s -> 20 s -> ... -> 120 s) instead of clearing
                // on every warning; a quiet minute resets the interval.
                reliefInterval = if (last != null && last.elapsedNow() < BACKOFF_WINDOW) {
                    minOf(reliefInterval * 2, MAX_RELIEF_INTERVAL)
                } else {
                    BASE_RELIEF_INTERVAL
                }
                lastRelief = TimeSource.Monotonic.markNow()
                lastSeverity = severity
                true
            }
        }
        if (!accepted) return
        trimCaches(severity)
    }

    /**
     * Performance mode was just enabled while running (an off -> on
     * transition, not the already-on state at startup): shed optional
     * caches once. WARN is enough: the point is to drop to the smaller
     * performance budget, not to cold-start browsing.
     */
    fun onPerformanceModeEnabled() = onMemoryWarning(MemoryPressureSeverity.WARN)

    /**
     * Playback is about to start (Enhanced parity): shed cached details
     * metadata (all but the on-screen title) and idle stream-search
     * sessions, and trim the image cache to a quarter of its cap
     * (128 MB -> 32 MB in performance mode, 256 MB -> 64 MB otherwise)
     * so browse caches are not resident while the player and WebView
     * fight for RAM on low-end hardware (e.g. 4 GB Surface Go 2).
     * Not throttled. Platforms without a trim hook keep their image
     * cache here rather than clearing it outright.
     * Call once when a player session is entered.
     */
    fun beforePlayback() {
        runCatching { MetaDetailsRepository.trimCachedMetadata() }
        runCatching { StreamSearchSessions.releaseIdleSessions() }
        runCatching { platformTrim?.invoke(PLAYBACK_IMAGE_CACHE_FRACTION) }
    }

    /**
     * Source scraping is about to start (Enhanced parity): scraping spins
     * up addon/plugin/network work on top of the browse caches, so shed
     * details metadata and halve the image cache first. Enhanced also
     * force-stopped the hero trailer and cleared images outright; the
     * desktop hero trailer is settled-page/scroll gated with no global
     * controller to stop, and trimming instead of clearing avoids the
     * re-decode storm when the user backs out of the streams screen.
     * Call when a streams load begins.
     */
    fun beforeSourceScraping() {
        runCatching { MetaDetailsRepository.trimCachedMetadata() }
        runCatching { platformTrim?.invoke(SCRAPING_IMAGE_CACHE_FRACTION) }
            .onFailure { runCatching { platformRelease?.invoke() } }
        if (platformTrim == null) {
            runCatching { platformRelease?.invoke() }
        }
    }

    private fun trimCaches(severity: MemoryPressureSeverity) {
        runCatching { MetaDetailsRepository.trimCachedMetadata() }
        runCatching { StreamSearchSessions.releaseIdleSessions() }
        runCatching { ArtworkDominantColorCache.clear() }
        when (severity) {
            MemoryPressureSeverity.WARN -> {
                val trim = platformTrim
                if (trim != null) {
                    runCatching { trim(WARN_IMAGE_CACHE_FRACTION) }
                } else {
                    runCatching { platformRelease?.invoke() }
                }
            }
            MemoryPressureSeverity.CRITICAL -> {
                runCatching { TmdbMetadataService.trimCaches() }
                runCatching { platformRelease?.invoke() }
                    .onFailure { runCatching { platformTrim?.invoke(0.0) } }
                if (platformRelease == null) {
                    runCatching { platformTrim?.invoke(0.0) }
                }
            }
        }
    }
}

private val BASE_RELIEF_INTERVAL = 10.seconds
private val MAX_RELIEF_INTERVAL = 120.seconds
private val BACKOFF_WINDOW = 60.seconds
private const val PLAYBACK_IMAGE_CACHE_FRACTION = 0.25
private const val SCRAPING_IMAGE_CACHE_FRACTION = 0.5
private const val WARN_IMAGE_CACHE_FRACTION = 0.5
