package com.nuvio.app.features.p2p

import com.nuvio.engine.NuvioEngineConfig
import com.nuvio.engine.NuvioStorageMode
import com.nuvio.engine.NuvioTorrentProfile
import com.nuvio.engine.NuvioUploadMode
import java.io.File

/**
 * Lean caps applied only while performance mode is on (auto-detected on
 * low-end hardware such as a Surface Go 2: 2 cores / 4 threads, 4-8 GB RAM).
 * They are an effective-value layer like the rest of performance mode: the
 * user's stored torrent profile / upload / cache preferences are never
 * overwritten, so turning performance mode off restores them exactly.
 *
 * The native engine (libtorrent) exposes no finer knobs than these through
 * [NuvioEngineConfig]: piece selection / sequential deadlines, hashing and
 * disk I/O thread counts, and exact connection limits all live inside the
 * native Soft/Balanced/Fast profile definitions, so Soft is the only
 * peer-count lever available here.
 */
// Upload is on by default for swarm health, but never unlimited: an
// uncapped engine saturates the uplink (starving download ACKs on Wi-Fi)
// and keeps the disk/hash path busy serving peers on the same cores that
// decode. 1 MiB/s is roughly a 1080p stream's worth of contribution
// without swamping a typical home uplink; performance mode halves it.
// The cap is engine-wide, so it covers playback and torrent downloads
// alike while the engine runs.
internal const val DefaultP2pUploadLimitBytesPerSecond = 1024L * 1024L
internal const val PerfP2pUploadLimitBytesPerSecond = 512L * 1024L
internal const val PerfP2pMemoryCacheBytes = 32L * 1024L * 1024L
internal const val DefaultP2pMemoryCacheBytes = 64L * 1024L * 1024L
internal const val PerfP2pMaxMemoryStorageBytes = 128L * 1024L * 1024L
internal const val PerfP2pWarmTorrentTimeoutMilliseconds = 15_000
internal const val DefaultP2pWarmTorrentTimeoutMilliseconds = 60_000

// Buffer gate: playback does not start until this much of the file head is
// verified contiguous (or the gate times out on a slow swarm and the
// player's own buffering takes over). 8 MiB is ~16 s at 4 Mbps / ~4 s at
// 16 Mbps; performance mode halves it so a Go 2 starts sooner and holds
// less in flight next to the decoder.
internal const val DefaultP2pPreloadGateBytes = 8L * 1024L * 1024L
internal const val PerfP2pPreloadGateBytes = 4L * 1024L * 1024L
internal const val P2pPreloadGateTimeoutMilliseconds = 20_000L

internal fun p2pPreloadGateBytes(performanceMode: Boolean, fileSizeBytes: Long): Long {
    val gate = if (performanceMode) PerfP2pPreloadGateBytes else DefaultP2pPreloadGateBytes
    return if (fileSizeBytes > 0L) minOf(gate, fileSizeBytes) else gate
}

// Torrents used to stay in the engine forever (warm, then quiesced, but
// never removed), so every title ever played kept peer/hash state and
// could resume downloading. Keep only the most recent inactive torrents
// for a warm resume; performance mode keeps none.
internal const val DefaultP2pRetainedInactiveTorrents = 2
internal const val PerfP2pRetainedInactiveTorrents = 0

internal fun p2pRetainedInactiveTorrents(performanceMode: Boolean): Int =
    if (performanceMode) PerfP2pRetainedInactiveTorrents else DefaultP2pRetainedInactiveTorrents

/** Oldest-first inactive torrent ids to remove so at most [keepInactive] remain. */
internal fun selectP2pTorrentsToRemove(
    lastUsedSequenceByTorrentId: Map<String, Long>,
    protectedTorrentIds: Set<String>,
    keepInactive: Int,
): List<String> {
    val inactiveOldestFirst = lastUsedSequenceByTorrentId.entries
        .filter { it.key !in protectedTorrentIds }
        .sortedBy { it.value }
        .map { it.key }
    return inactiveOldestFirst.dropLast(keepInactive.coerceAtLeast(0))
}

internal fun buildNuvioEngineConfig(
    stateDirectory: File,
    cacheDirectory: File,
    uploadEnabled: Boolean,
    torrentProfile: P2pTorrentProfile,
    cacheSize: P2pCacheSize,
    memoryStorageCapacityBytes: Long,
    performanceMode: Boolean = false,
): NuvioEngineConfig = NuvioEngineConfig(
    dataDirectory = stateDirectory,
    cacheDirectory = cacheDirectory,
    // Pinned explicitly instead of relying on the engine jar default
    // (64 MiB). Halved in performance mode: still several pieces of
    // readahead for the player to pull from, at half the RAM pressure
    // next to the decoder and the JVM heap on a 4-8 GB machine.
    memoryCacheCapacityBytes = if (performanceMode) {
        PerfP2pMemoryCacheBytes
    } else {
        DefaultP2pMemoryCacheBytes
    },
    // User-chosen capacity (default 2 GiB) under the OS cache directory;
    // a cap, not a preallocation, so it is left alone in performance mode.
    diskCacheCapacityBytes = cacheSize.bytes,
    storageMode = if (cacheSize == P2pCacheSize.MEMORY_ONLY) {
        NuvioStorageMode.Memory
    } else {
        NuvioStorageMode.Disk
    },
    // Memory-only storage is sized for low-end machines below (at most
    // 256 MiB); performance mode caps it further.
    memoryStorageCapacityBytes = if (performanceMode) {
        memoryStorageCapacityBytes.coerceAtMost(PerfP2pMaxMemoryStorageBytes)
    } else {
        memoryStorageCapacityBytes
    },
    // Soft = fewest peer connections. Every extra peer costs socket,
    // hashing and piece-picker CPU that a 2-core machine needs for
    // decoding; a lean peer set still saturates typical playback bitrates.
    torrentProfile = if (performanceMode) {
        NuvioTorrentProfile.Soft
    } else {
        when (torrentProfile) {
            P2pTorrentProfile.SOFT -> NuvioTorrentProfile.Soft
            P2pTorrentProfile.BALANCED -> NuvioTorrentProfile.Balanced
            P2pTorrentProfile.FAST -> NuvioTorrentProfile.Fast
        }
    },
    // Capped, not disabled, whenever upload is enabled (see
    // DefaultP2pUploadLimitBytesPerSecond); tighter in performance mode.
    uploadMode = if (uploadEnabled) {
        NuvioUploadMode.Limited
    } else {
        NuvioUploadMode.Disabled
    },
    uploadLimitBytesPerSecond = when {
        !uploadEnabled -> 0L
        performanceMode -> PerfP2pUploadLimitBytesPerSecond
        else -> DefaultP2pUploadLimitBytesPerSecond
    },
    streamInactivityTimeoutMilliseconds = 0,
    // After a stream stops, a warm torrent keeps its peers and keeps
    // downloading/hashing in the background. Quiesce sooner in
    // performance mode; replay within the window still resumes warm.
    warmTorrentTimeoutMilliseconds = if (performanceMode) {
        PerfP2pWarmTorrentTimeoutMilliseconds
    } else {
        DefaultP2pWarmTorrentTimeoutMilliseconds
    },
)

/**
 * What to do when the live engine's configuration no longer matches the
 * current settings (C11: e.g. performance mode toggled on while a torrent
 * download was running, so the perf caps never applied).
 */
internal enum class P2pEngineRefreshAction {
    /** Config current, or a download is running and this is not playback. */
    Reuse,

    /** Recreate the engine with the current config. */
    Recreate,

    /**
     * Playback is starting on a stale config with downloads active: stop
     * the download streams (their transfers reopen and wait behind the
     * playback gate, resuming from the partial afterwards), then recreate
     * so playback gets the current caps instead of the download's.
     */
    DemoteDownloadsAndRecreate,
}

internal fun p2pEngineRefreshAction(
    configMatches: Boolean,
    hasActiveDownloads: Boolean,
    forPlayback: Boolean,
): P2pEngineRefreshAction = when {
    configMatches -> P2pEngineRefreshAction.Reuse
    !hasActiveDownloads -> P2pEngineRefreshAction.Recreate
    forPlayback -> P2pEngineRefreshAction.DemoteDownloadsAndRecreate
    // A settings toggle alone must not kill a running download; the
    // refresh lands at the next playback start or when downloads end
    // (closeDownloadStream closes an idle engine).
    else -> P2pEngineRefreshAction.Reuse
}

// Memory-only torrent storage holds verified pieces in RAM next to the
// JVM heap and the decoder. RAM/8 gave 512 MiB on a 4 GB Go 2 and 1 GiB
// on the 8 GB model -- far more than a playback window needs and enough
// to push a 4-8 GB machine into paging. RAM/32 capped at 256 MiB gives
// 128 MiB (4 GB) / 256 MiB (8 GB+), still many minutes of 1080p pieces.
internal const val MinDesktopP2pMemoryStorageBytes = 64L * 1024L * 1024L
internal const val MaxDesktopP2pMemoryStorageBytes = 256L * 1024L * 1024L

internal fun desktopP2pMemoryStorageCapacityBytes(totalMemoryBytes: Long): Long =
    (totalMemoryBytes / 32).coerceIn(
        MinDesktopP2pMemoryStorageBytes,
        MaxDesktopP2pMemoryStorageBytes,
    )

internal fun migrateNestedPayloadDirectory(cacheDirectory: File) {
    val payloadDirectory = File(cacheDirectory, "payload")
    val nestedDirectory = File(payloadDirectory, "payload")
    val entries = nestedDirectory.listFiles() ?: return
    entries.forEach { entry ->
        val target = File(payloadDirectory, entry.name)
        if (target.exists() || !entry.renameTo(target)) {
            entry.deleteRecursively()
        }
    }
    nestedDirectory.deleteRecursively()
}

internal fun unexpectedStreamStopError(
    requestId: Long,
    eventStreamId: String?,
    currentStreamId: String?,
    message: String?,
    fallbackMessage: String,
): P2pStreamingState.Error? {
    if (requestId != 0L || currentStreamId == null || eventStreamId != currentStreamId) {
        return null
    }
    return P2pStreamingState.Error(message?.trim()?.takeIf(String::isNotEmpty) ?: fallbackMessage)
}

internal fun unexpectedTorrentError(
    requestId: Long,
    eventTorrentId: String?,
    currentTorrentId: String?,
    message: String?,
    fallbackMessage: String,
): P2pStreamingState.Error? {
    if (requestId != 0L ||
        eventTorrentId == null ||
        currentTorrentId == null ||
        eventTorrentId != currentTorrentId
    ) {
        return null
    }
    return P2pStreamingState.Error(message?.trim()?.takeIf(String::isNotEmpty) ?: fallbackMessage)
}
