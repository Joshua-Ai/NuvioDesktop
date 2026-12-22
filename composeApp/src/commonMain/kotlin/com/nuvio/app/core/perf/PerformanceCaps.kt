package com.nuvio.app.core.perf

/**
 * Invisible-work caps for performance mode. Deliberately conservative so
 * the look is unchanged: the image memory cache halves (still several
 * poster rows resident at card decode sizes, avoiding scroll-back
 * re-decode pop-in), the disk cache keeps its normal size (disk is cheap;
 * evicting only buys re-downloads), and concurrency caps still allow
 * parallel loading, just not enough to crowd out playback/UI on 2 cores.
 */
internal object PerformanceCaps {
    const val ImageMemoryCacheBytes: Long = 256L * 1024 * 1024
    const val PerformanceImageMemoryCacheBytes: Long = 128L * 1024 * 1024
    const val ImageDiskCacheBytes: Long = 512L * 1024 * 1024

    const val ImageMaxRequests: Int = 64
    const val PerformanceImageMaxRequests: Int = 16
    const val ImageMaxRequestsPerHost: Int = 16
    const val PerformanceImageMaxRequestsPerHost: Int = 6
    const val ImageConnectionPoolSize: Int = 16
    const val PerformanceImageConnectionPoolSize: Int = 6

    /** Concurrent Skia raster decodes + mipmap builds in performance mode. */
    const val PerformanceImageDecodeParallelism: Int = 2

    /** Off-screen posters prefetched ahead of the visible row end. */
    const val PosterPrefetchAheadCount: Int = 6
    const val PerformancePosterPrefetchAheadCount: Int = 3

    fun imageMemoryCacheBytes(performanceMode: Boolean): Long =
        if (performanceMode) PerformanceImageMemoryCacheBytes else ImageMemoryCacheBytes

    fun posterPrefetchAheadCount(performanceMode: Boolean): Int =
        if (performanceMode) PerformancePosterPrefetchAheadCount else PosterPrefetchAheadCount
}
