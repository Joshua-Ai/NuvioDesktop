package com.nuvio.app.features.p2p

import com.nuvio.engine.NuvioEngineConfig
import com.nuvio.engine.NuvioStorageMode
import com.nuvio.engine.NuvioTorrentProfile
import com.nuvio.engine.NuvioUploadMode
import java.io.File

// Upload is on by default for swarm health, but never unlimited: an uncapped
// engine saturates the uplink (starving download ACKs on Wi-Fi) and keeps the
// disk/hash path busy serving peers on the same cores that decode. 1 MiB/s
// contributes roughly a 1080p stream's worth without swamping a typical home
// uplink; performance mode halves it. The cap is engine-wide, so it covers
// playback and torrent downloads alike while the engine runs. It is an
// effective value only: the user's stored upload preference is untouched.
internal const val DefaultP2pUploadLimitBytesPerSecond = 1024L * 1024L
internal const val PerfP2pUploadLimitBytesPerSecond = 512L * 1024L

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
    diskCacheCapacityBytes = cacheSize.bytes,
    storageMode = if (cacheSize == P2pCacheSize.MEMORY_ONLY) {
        NuvioStorageMode.Memory
    } else {
        NuvioStorageMode.Disk
    },
    memoryStorageCapacityBytes = memoryStorageCapacityBytes,
    torrentProfile = when (torrentProfile) {
        P2pTorrentProfile.SOFT -> NuvioTorrentProfile.Soft
        P2pTorrentProfile.BALANCED -> NuvioTorrentProfile.Balanced
        P2pTorrentProfile.FAST -> NuvioTorrentProfile.Fast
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
)

internal const val MaxDesktopP2pMemoryStorageBytes = 2L * 1024L * 1024L * 1024L

internal fun desktopP2pMemoryStorageCapacityBytes(totalMemoryBytes: Long): Long =
    (totalMemoryBytes / 8).coerceIn(MinP2pMemoryStorageBytes, MaxDesktopP2pMemoryStorageBytes)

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
