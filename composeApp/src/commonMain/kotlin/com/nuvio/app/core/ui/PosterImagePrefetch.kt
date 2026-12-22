package com.nuvio.app.core.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import com.nuvio.app.core.concurrent.PlaybackWorkGate

/**
 * Poster prefetch policy, ported from Enhanced's `PosterImagePrefetch.kt`
 * (shelf cache window + 6-poster ahead-prefetch) and adapted to desktop,
 * where the enqueueing itself already lives in
 * `prefetchDesktopPosterItems` (home rows, home screen, catalog grid —
 * with settle delays, a bounded key LRU, and the exact desktop card
 * decode options, so a prefetched poster lands under the memory-cache
 * key the card will request). This file is the single source of truth
 * for how much speculative work those call sites may do, so every site
 * scales down together when performance mode or playback says so.
 *
 * Performance-mode rules (Surface Go 2: 2 cores, UHD 615):
 * - Batch cap [PerformanceModeBatchCount] per trigger instead of the
 *   full requested window (catalog ahead 18+/behind 6+, home 2 rows x 8,
 *   in-row 6), so speculative decodes never compete with the visible
 *   posters on 2 cores. Visible posters are unaffected.
 * - No speculative animated prefetch: display is frozen to the first
 *   frame in performance mode (AsyncImage.desktop.kt), so an animated
 *   variant would decode under a separate cache key the UI never reads
 *   and evict useful stills. Prefetch the still the UI will use.
 * - Shelf cache window shrinks (see [shelfRowCacheWindow]) so fewer
 *   off-screen cards are composed/measured ahead of the viewport.
 *
 * During playback the batch shrinks further and animated prefetch is
 * off on every device; when the playback work gate defers nonessential
 * work entirely, callers skip enqueueing (and leave keys unrecorded, so
 * the posters re-prefetch after playback).
 */
internal object PosterPrefetchPolicy {
    /** Enhanced's shelf ahead-prefetch count; the in-row desktop trigger. */
    const val RowAheadCount = 6

    /** Per-batch cap in performance mode, applied at enqueue time. */
    const val PerformanceModeBatchCount = 3

    /** Per-batch cap while playback is active (non-performance-mode). */
    const val DuringPlaybackBatchCount = 2

    fun batchCount(
        requested: Int,
        performanceMode: Boolean,
        playbackActive: Boolean,
        playbackSessionAgeMs: Long? = PlaybackWorkGate.playbackSessionAgeMs,
    ): Int {
        val staggerMs = if (performanceMode) {
            PlaybackWorkGate.STARTUP_STAGGER_PREFETCH_PERFORMANCE_MS
        } else {
            PlaybackWorkGate.STARTUP_STAGGER_PREFETCH_MS
        }
        return when {
            // C13: no speculative enqueue in the first seconds of playback;
            // keys stay unrecorded, so the posters re-prefetch on the next
            // scroll trigger (and load on demand when visible regardless).
            playbackActive && playbackSessionAgeMs != null &&
                playbackSessionAgeMs < staggerMs -> 0
            playbackActive -> minOf(requested, DuringPlaybackBatchCount)
            performanceMode -> minOf(requested, PerformanceModeBatchCount)
            else -> requested
        }.coerceAtLeast(0)
    }

    fun effectiveAnimated(requested: Boolean, performanceMode: Boolean, playbackActive: Boolean): Boolean =
        requested && !performanceMode && !playbackActive
}

/**
 * Shelf-row cache window: Enhanced's ahead/behind fractions normally,
 * halved in performance mode so a Go 2 composes fewer off-screen poster
 * cards (each composition also starts its image request) while scrolling
 * a row. The image-level ahead-prefetch is capped separately by
 * [PosterPrefetchPolicy].
 */
@OptIn(ExperimentalFoundationApi::class)
internal fun shelfRowCacheWindow(performanceMode: Boolean): LazyLayoutCacheWindow =
    if (performanceMode) {
        LazyLayoutCacheWindow(aheadFraction = 0.25f, behindFraction = 0.125f)
    } else {
        LazyLayoutCacheWindow(aheadFraction = 0.5f, behindFraction = 0.25f)
    }
