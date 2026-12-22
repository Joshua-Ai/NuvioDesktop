package com.nuvio.app.features.downloads

import com.nuvio.app.features.p2p.P2pStreamRequest
import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.p2p.canonicalP2pInfoHash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.IOException

private class TorrentLockEntry {
    val mutex = Mutex()
    var users = 0
}

private val torrentLocksGuard = Mutex()
private val torrentLocks = mutableMapOf<String, TorrentLockEntry>()

/**
 * Reference-counted per-infohash lock: the entry is dropped when the last
 * holder/waiter leaves, so the map cannot grow for the process lifetime
 * (downloads-final2 M2).
 */
private suspend fun acquireTorrentLock(infoHash: String): TorrentLockEntry {
    val key = canonicalP2pInfoHash(infoHash)
    return torrentLocksGuard.withLock {
        torrentLocks.getOrPut(key) { TorrentLockEntry() }.also { it.users++ }
    }
}

private suspend fun releaseTorrentLock(infoHash: String, entry: TorrentLockEntry) {
    torrentLocksGuard.withLock {
        entry.users--
        val key = canonicalP2pInfoHash(infoHash)
        if (entry.users <= 0 && torrentLocks[key] === entry) {
            torrentLocks.remove(key)
        }
    }
}

/** Hard cap on stream reopens per transfer call, progress or not. */
private const val MaxTorrentStreamReopens = 10

/** Progress needed before the no-progress reopen budget resets. */
private const val MinProgressToResetReopensBytes = 1024L * 1024L

private const val MaxReopenDelayMs = 30_000L

/** 2s, 4s, 8s, 16s, then capped at 30s (mirrors the desktop HTTP retry). */
private fun reopenDelayMs(failedAttempts: Int): Long =
    (1_000L shl failedAttempts.coerceIn(1, 5)).coerceAtMost(MaxReopenDelayMs)

/**
 * Terminal failures must not be swallowed by the reopen loop
 * (downloads-final2 N-T1): a full disk does not heal by reopening the
 * stream, and retrying it defeats the platform downloader's disk-full
 * fast-fail. JVM surfaces ENOSPC/EDQUOT/EFBIG as plain IOExceptions with
 * platform wording, so match the same markers as the desktop downloader.
 */
private val DiskFullMarkers = listOf(
    "no space left",
    "not enough space",
    "disk full",
    "insufficient space",
    "insufficient storage",
    "quota exceeded",
    "file too large",
)

private fun Throwable.isDiskFullFailure(): Boolean {
    var error: Throwable? = this
    while (error != null) {
        val message = error.message?.lowercase().orEmpty()
        if (DiskFullMarkers.any { it in message }) return true
        error = error.cause
    }
    return false
}

internal suspend fun <T> transferFromTorrentStream(
    item: DownloadItem,
    source: DownloadTorrentSource,
    partialBytes: () -> Long,
    transfer: suspend (streamUrl: String) -> T,
): T {
    val request = P2pStreamRequest(
        infoHash = source.infoHash,
        fileIdx = source.fileIdx,
        filename = source.filename,
        trackers = source.trackers,
    )
    val lockEntry = acquireTorrentLock(source.infoHash)
    val lock = lockEntry.mutex
    try {
        if (!lock.tryLock()) {
            DownloadTorrentStatsStore.setQueued(item.id, true)
            try {
                lock.lock()
            } finally {
                DownloadTorrentStatsStore.setQueued(item.id, false)
            }
        }
        try {
            var reopens = 0
            var reopensWithoutProgress = 0
            while (true) {
                val startingBytes = partialBytes()
                val stream = P2pStreamingEngine.openDownloadStream(request)
                try {
                    return coroutineScope {
                        val sampler = launch {
                            while (true) {
                                P2pStreamingEngine.downloadStreamStats(stream.id)?.let { stats ->
                                    DownloadTorrentStatsStore.update(item.id, stats)
                                }
                                delay(1_000L)
                            }
                        }
                        try {
                            transfer(stream.url)
                        } finally {
                            sampler.cancel()
                        }
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: IOException) {
                    // Only transient I/O failures reopen the stream.
                    // Disk-full is terminal here so the platform
                    // downloader's fast-fail (and its keep-.part
                    // behaviour) actually runs; non-IOExceptions
                    // (terminal HTTP status, invalid headers, finalize
                    // errors) propagate via the catch below.
                    if (error.isDiskFullFailure()) throw error
                    val progressedBytes = partialBytes() - startingBytes
                    if (progressedBytes <= 0L) throw error
                    if (progressedBytes >= MinProgressToResetReopensBytes) {
                        reopensWithoutProgress = 0
                    }
                    reopens++
                    reopensWithoutProgress++
                    // Bounded even when every attempt makes progress:
                    // an unknown-total stream that throws after a full
                    // download (and deletes the partial on the 416
                    // probe) previously looped forever without ever
                    // reaching the outer retry budget.
                    if (reopens > MaxTorrentStreamReopens ||
                        reopensWithoutProgress > MaxTorrentStreamReopens
                    ) {
                        throw error
                    }
                    delay(reopenDelayMs(reopensWithoutProgress))
                } catch (error: Exception) {
                    throw error
                } finally {
                    P2pStreamingEngine.closeDownloadStream(stream.id)
                }
            }
        } finally {
            DownloadTorrentStatsStore.remove(item.id)
            lock.unlock()
        }
    } finally {
        releaseTorrentLock(source.infoHash, lockEntry)
    }
}
