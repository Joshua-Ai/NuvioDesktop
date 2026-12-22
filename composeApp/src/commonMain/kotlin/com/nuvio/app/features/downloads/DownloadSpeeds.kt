package com.nuvio.app.features.downloads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember

@Composable
internal fun rememberDownloadSpeeds(items: List<DownloadItem>): Map<String, Long> {
    val tracker = remember { DownloadSpeedTracker() }
    LaunchedEffect(items) {
        tracker.update(items)
    }
    return tracker.speeds
}

private const val MIN_SAMPLE_INTERVAL_MS = 500L

private class DownloadSpeedTracker {
    private val samples = mutableMapOf<String, Sample>()
    val speeds = mutableStateMapOf<String, Long>()

    fun update(items: List<DownloadItem>) {
        val downloading = items.filter { it.status == DownloadStatus.Downloading }
        downloading.forEach { item ->
            val previous = samples[item.id]
            if (previous == null) {
                samples[item.id] = Sample(item.downloadedBytes, item.updatedAtEpochMs)
                return@forEach
            }
            val elapsedMs = item.updatedAtEpochMs - previous.atEpochMs
            val receivedBytes = item.downloadedBytes - previous.bytes
            // Clock step backwards (or a regressed partial): re-baseline
            // instead of wedging on a negative elapsed forever.
            if (receivedBytes < 0L || elapsedMs < 0L) {
                samples[item.id] = Sample(item.downloadedBytes, item.updatedAtEpochMs)
                return@forEach
            }
            if (elapsedMs < MIN_SAMPLE_INTERVAL_MS) return@forEach
            samples[item.id] = Sample(item.downloadedBytes, item.updatedAtEpochMs)
            // Stalled connection: timestamps keep advancing with no new
            // bytes, so decay to zero instead of freezing the last
            // speed/ETA on screen indefinitely.
            if (receivedBytes == 0L) {
                speeds[item.id] = 0L
                return@forEach
            }
            val bytesPerSecond = receivedBytes * 1_000L / elapsedMs
            val current = speeds[item.id]
            speeds[item.id] = if (current == null) bytesPerSecond else (current * 7L + bytesPerSecond * 3L) / 10L
        }
        val downloadingIds = downloading.mapTo(mutableSetOf()) { it.id }
        samples.keys.retainAll(downloadingIds)
        speeds.keys.filterNot { it in downloadingIds }.forEach(speeds::remove)
    }

    private data class Sample(val bytes: Long, val atEpochMs: Long)
}
