package com.nuvio.app.features.downloads

import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.features.settings.PerformanceSettingsRepository

/** Decides which downloads may run, given the user's concurrency limits and network policy. */
internal data class DownloadQueuePolicy(
    val maxDownloads: Int,
    val maxEpisodesPerShow: Int,
    val maxShows: Int,
    val isNetworkAllowed: Boolean,
) {
    /** Whether a download for [showKey] can start next to [downloading] without exceeding the limits. */
    fun canStart(showKey: String?, downloading: List<DownloadItem>): Boolean {
        if (!isNetworkAllowed) return false
        if (downloading.size >= maxDownloads) return false
        if (showKey == null) return true
        val activeShows = downloading.mapNotNullTo(mutableSetOf()) { it.showKey }
        if (showKey !in activeShows && activeShows.size >= maxShows) return false
        return downloading.count { it.showKey == showKey } < maxEpisodesPerShow
    }

    /**
     * Running downloads that no longer fit the limits, youngest first to give
     * up their slot. The oldest downloads keep running, matching [nextToStart]
     * order, so shrinking a limit (or enabling performance mode, which caps
     * the total at 1) demotes the most recently started transfers instead of
     * grandfathering every running one until it finishes.
     */
    fun excessDownloading(items: List<DownloadItem>): List<DownloadItem> {
        val kept = mutableListOf<DownloadItem>()
        val excess = mutableListOf<DownloadItem>()
        items.filter { it.status == DownloadStatus.Downloading }
            .sortedWith(queueOrder)
            .forEach { item ->
                if (canStart(item.showKey, kept)) kept += item else excess += item
            }
        return excess
    }

    /** The oldest queued download that may start now, or null when none can. */
    fun nextToStart(items: List<DownloadItem>): DownloadItem? {
        val downloading = items.filter { it.status == DownloadStatus.Downloading }
        return items
            .filter { it.status == DownloadStatus.Queued }
            .sortedWith(queueOrder)
            .firstOrNull { canStart(it.showKey, downloading) }
    }

    companion object {
        private val queueOrder = compareBy<DownloadItem> { it.createdAtEpochMs }
            .thenBy { it.seasonNumber ?: 0 }
            .thenBy { it.episodeNumber ?: 0 }
            .thenBy { it.id }

        fun current(): DownloadQueuePolicy {
            DownloadsSettingsRepository.ensureLoaded()
            val limits = DownloadsSettingsRepository.concurrencyLimits.value
            val userMax = limits.getValue(DownloadConcurrencyLimit.TotalDownloads)
            return DownloadQueuePolicy(
                // Performance mode (low-end hardware) runs one download at a time,
                // regardless of the user's concurrency preference. During
                // playback every device caps at one transfer so downloads do
                // not compete with the stream; in performance mode playback
                // defers transfers entirely (0: running ones demote to
                // Queued and resume when the player closes).
                maxDownloads = when {
                    PlaybackWorkGate.shouldDeferNonessentialWork -> 0
                    PerformanceSettingsRepository.isEnabled -> 1
                    PlaybackWorkGate.isPlaybackActive -> minOf(userMax, 1)
                    else -> userMax
                },
                maxEpisodesPerShow = limits.getValue(DownloadConcurrencyLimit.EpisodesPerShow),
                maxShows = limits.getValue(DownloadConcurrencyLimit.ConcurrentShows),
                isNetworkAllowed = isDownloadNetworkAllowed(),
            )
        }
    }
}

/**
 * Polite transfer rate beside playback (C10). The queue already caps
 * playback to one transfer (zero in performance mode), but that one
 * transfer was uncapped: on a Go 2 with performance mode manually off it
 * could saturate Wi-Fi/eMMC next to a plain-1080p stream. 1 MiB/s keeps
 * the download visibly progressing while leaving the stream its
 * bandwidth; the cap lifts the moment playback ends, so nothing needs
 * resuming by hand. Performance mode + playback should have no running
 * transfer at all — the small cap only covers a straggler that has not
 * been demoted yet. Null means uncapped.
 */
internal const val PlaybackDownloadRateCapBytesPerSecond = 1024L * 1024L
internal const val PerformancePlaybackDownloadRateCapBytesPerSecond = 256L * 1024L

internal fun downloadRateCapBytesPerSecond(
    playbackActive: Boolean,
    performanceMode: Boolean,
): Long? = when {
    !playbackActive -> null
    performanceMode -> PerformancePlaybackDownloadRateCapBytesPerSecond
    else -> PlaybackDownloadRateCapBytesPerSecond
}

/** Current [downloadRateCapBytesPerSecond] from the live gate state. */
internal fun currentDownloadRateCapBytesPerSecond(): Long? = downloadRateCapBytesPerSecond(
    playbackActive = PlaybackWorkGate.isPlaybackActive,
    performanceMode = PlaybackWorkGate.isPerformanceMode,
)

/**
 * Milliseconds to wait after writing [bytesInWindow] bytes over
 * [elapsedMs] so the average stays at [capBytesPerSecond]. Zero when
 * already under the cap. Pure, so the transfer loop stays a thin shell.
 */
internal fun downloadThrottleDelayMs(
    bytesInWindow: Long,
    capBytesPerSecond: Long,
    elapsedMs: Long,
): Long {
    if (capBytesPerSecond <= 0L || bytesInWindow <= 0L) return 0L
    val earliestMs = bytesInWindow * 1_000L / capBytesPerSecond
    return (earliestMs - elapsedMs).coerceAtLeast(0L)
}

/**
 * Progress-persist cadence (C10): beside playback the whole-list
 * re-encode happens a third as often (and off the main thread, coalesced
 * — see DownloadsRepository), so a 5 s tick never competes with decode.
 */
internal fun downloadProgressPersistIntervalMs(
    playbackActive: Boolean,
    performanceMode: Boolean,
): Long = when {
    playbackActive && performanceMode -> 20_000L
    playbackActive -> 15_000L
    else -> 5_000L
}

/** False when the user only allows downloads on Wi-Fi and the device is on mobile data. */
internal fun isDownloadNetworkAllowed(): Boolean {
    DownloadsSettingsRepository.ensureLoaded()
    return DownloadsSettingsRepository.allowMobileDataDownloads.value || DownloadNetworkGuard.transportState.value
}

/** The show an episode download counts against for per-show limits; null for movies. */
internal val DownloadItem.showKey: String?
    get() = parentMetaId.takeIf { isEpisode && it.isNotBlank() }
