package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay

internal class ByteRateSampler {
    private var lastBytes = -1L
    private var lastAtMs = 0L
    private var rate: Long? = null

    fun sample(totalBytes: Long, nowMs: Long): Long? {
        if (lastBytes < 0L || totalBytes < lastBytes) {
            lastBytes = totalBytes
            lastAtMs = nowMs
            return rate
        }
        val elapsedMs = nowMs - lastAtMs
        if (elapsedMs < 500L) return rate
        val instant = (totalBytes - lastBytes) * 1000L / elapsedMs
        rate = rate?.let { previous -> (previous * 0.4 + instant * 0.6).toLong() } ?: instant
        lastBytes = totalBytes
        lastAtMs = nowMs
        return rate
    }
}

internal fun formatNetworkSpeed(bytesPerSecond: Long): String {
    val value = bytesPerSecond.coerceAtLeast(0L)
    return when {
        value >= 1_000_000L -> {
            val tenths = (value + 50_000L) / 100_000L
            "${tenths / 10}.${tenths % 10} MB/s"
        }
        value >= 1_000L -> "${(value + 500L) / 1_000L} KB/s"
        else -> "$value B/s"
    }
}

/**
 * Polls the engine's download rate once a second while the opening overlay is
 * up. Stays null until real traffic has been seen, so a local file (or an
 * engine that cannot report a rate) shows nothing instead of "0 B/s".
 */
@Composable
internal fun rememberOpeningNetworkSpeedText(
    controller: PlayerEngineController?,
    enabled: Boolean,
): String? {
    val text by produceState<String?>(null, controller, enabled) {
        value = null
        if (!enabled) return@produceState
        var seenTraffic = false
        while (true) {
            val bytesPerSecond = controller?.networkSpeedBytesPerSecond()
            if (bytesPerSecond != null && bytesPerSecond > 0L) seenTraffic = true
            value = if (bytesPerSecond != null && seenTraffic) formatNetworkSpeed(bytesPerSecond) else null
            delay(1_000L)
        }
    }
    return text
}
