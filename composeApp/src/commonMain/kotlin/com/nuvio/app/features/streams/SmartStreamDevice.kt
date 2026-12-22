package com.nuvio.app.features.streams

import com.nuvio.app.features.settings.PerformanceSettingsRepository

internal data class SmartScreenInfo(
    val longSidePx: Int,
    val shortSidePx: Int,
    val hdrFormats: Set<SmartHdr>,
    val hevcHardware: Boolean,
    val av1Hardware: Boolean,
    val decodes4k: Boolean,
    val externalDisplay: Boolean,
    val isTablet: Boolean,
) {
    val hdr: Boolean
        get() = hdrFormats.isNotEmpty()
}

internal expect fun readSmartScreenInfo(): SmartScreenInfo

/**
 * Total device RAM in MB. This is the one value Smart Streams needed from
 * Enhanced's PlaybackMemoryInfo; it lives here as a small expect instead of
 * porting that whole player object (desktop has no PlaybackMemoryInfo).
 */
internal expect fun smartDeviceMemoryMb(): Int

internal data class SmartDeviceProfile(
    val screen: SmartScreenInfo,
    val memoryMb: Int,
    /** Performance mode (e.g. Surface Go 2): cap the recommendation at 1080p. */
    val performanceMode: Boolean = false,
) {
    val memoryTier: SmartMemoryTier
        get() = when {
            memoryMb < LOW_MEMORY_MB -> SmartMemoryTier.LOW
            memoryMb < AMPLE_MEMORY_MB -> SmartMemoryTier.LIMITED
            else -> SmartMemoryTier.AMPLE
        }

    val maxComfortableLines: Int
        get() = when {
            // Low-end hardware (Surface Go 2 class): 4K/DV/AV1 software decode
            // is exactly what performance mode exists to avoid.
            performanceMode -> 1080
            !screen.decodes4k -> 1080
            memoryTier == SmartMemoryTier.LOW -> 1080
            else -> 2160
        }

    val videoLines: Int
        get() = minOf(screen.shortSidePx, screen.longSidePx * 9 / 16).coerceAtLeast(480)

    val memoryLabel: String
        get() {
            val tenths = (memoryMb * 10 + 512) / 1024
            return "${tenths / 10}.${tenths % 10} GB"
        }

    companion object {
        const val LOW_MEMORY_MB = 3000
        const val AMPLE_MEMORY_MB = 5500
    }
}

internal enum class SmartMemoryTier { LOW, LIMITED, AMPLE }

internal fun currentSmartDeviceProfile(): SmartDeviceProfile = SmartDeviceProfile(
    screen = runCatching { readSmartScreenInfo() }.getOrElse {
        SmartScreenInfo(
            longSidePx = 1920,
            shortSidePx = 1080,
            hdrFormats = emptySet(),
            hevcHardware = true,
            av1Hardware = false,
            decodes4k = false,
            externalDisplay = false,
            isTablet = false,
        )
    },
    // No mobile-data concept on desktop: the connection is treated as
    // unmetered (Enhanced's DownloadNetworkGuard.isOnWifi() == true path),
    // so there is no save-data ranking branch to feed.
    memoryMb = runCatching { smartDeviceMemoryMb() }.getOrDefault(4096),
    performanceMode = runCatching { PerformanceSettingsRepository.isEnabled }.getOrDefault(false),
)
