package com.nuvio.app.features.streams

import java.awt.GraphicsEnvironment
import java.lang.management.ManagementFactory

/**
 * Desktop screen probe. Resolution comes from the largest attached monitor
 * (so AUTO can aim at an external 4K display); decode claims stay
 * conservative: SDR only, no AV1/Dolby Vision hardware claim. HEVC is
 * reported as hardware-decoded (mpv hwdec on any modern iGPU/dGPU) and 4K
 * as decodable — the performance-mode / memory caps in
 * [SmartDeviceProfile.maxComfortableLines] are what keep a Surface Go 2
 * class machine at 1080p, since AWT cannot probe the GPU.
 */
internal actual fun readSmartScreenInfo(): SmartScreenInfo {
    val environment = GraphicsEnvironment.getLocalGraphicsEnvironment()
    check(!environment.isHeadlessInstance) { "headless" }
    val devices = environment.screenDevices
    val mode = devices
        .map { it.displayMode }
        .maxByOrNull { it.width.toLong() * it.height.toLong() }
    val width = mode?.width?.takeIf { it > 0 } ?: 1920
    val height = mode?.height?.takeIf { it > 0 } ?: 1080
    return SmartScreenInfo(
        longSidePx = maxOf(width, height),
        shortSidePx = minOf(width, height),
        hdrFormats = emptySet(),
        hevcHardware = true,
        av1Hardware = false,
        decodes4k = true,
        externalDisplay = devices.size > 1,
        isTablet = false,
    )
}

internal actual fun smartDeviceMemoryMb(): Int = runCatching {
    val bean = ManagementFactory.getOperatingSystemMXBean()
        as? com.sun.management.OperatingSystemMXBean
    val totalBytes = bean?.totalMemorySize ?: 0L
    if (totalBytes > 0L) {
        (totalBytes / (1024L * 1024L)).toInt()
    } else {
        // Fallback: the JVM heap cap is a floor, not the machine's RAM.
        (Runtime.getRuntime().maxMemory() / (1024L * 1024L)).toInt().coerceAtLeast(4096)
    }
}.getOrDefault(4096)
