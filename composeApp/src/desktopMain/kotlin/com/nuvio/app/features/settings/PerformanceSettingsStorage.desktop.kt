package com.nuvio.app.features.settings

import com.nuvio.app.core.storage.DesktopStorage
import com.sun.management.OperatingSystemMXBean
import java.lang.management.ManagementFactory

internal actual object PerformanceSettingsPlatform {
    actual val isSupported: Boolean = true

    actual fun detectLowEndDevice(): Boolean = runCatching {
        isLowEndDesktop(
            totalMemoryBytes = (ManagementFactory.getOperatingSystemMXBean() as? OperatingSystemMXBean)
                ?.totalMemorySize
                ?.takeIf { it > 0 },
            availableProcessors = Runtime.getRuntime().availableProcessors(),
            maxHeapBytes = Runtime.getRuntime().maxMemory(),
        )
    }.getOrDefault(false)
}

internal actual object PerformanceSettingsStorage {
    private const val modeKey = "mode"

    // Per-device store: intentionally not profile-scoped and not synced.
    private val store by lazy { DesktopStorage.store("nuvio_performance") }

    actual fun loadMode(): String? =
        runCatching { store.getString(modeKey) }.getOrNull()

    actual fun saveMode(mode: String) {
        runCatching { store.putString(modeKey, mode) }
    }
}

private const val Gibibyte = 1024L * 1024 * 1024

/**
 * Conservative low-end heuristic, tuned so a Surface Go 2 (4/8 GB RAM,
 * 2 cores / 4 threads) triggers it and a typical desktop does not:
 *
 * - 8 GiB or less of total RAM (plus 512 MiB slack for how vendors/OSes
 *   report an "8 GB" machine) counts as low-end on its own.
 * - A 4-thread-or-fewer CPU with 12 GiB or less also counts, catching
 *   weak-CPU machines whose RAM was upgraded past 8 GB.
 * - When total RAM is unknown (no com.sun.management MXBean), fall back to
 *   the JVM heap cap combined with the thread count. The packaged app sets
 *   a ~2 GB heap cap on any machine (-XX:MaxRAMPercentage=25 with
 *   -XX:MaxRAM=8g), so the heap alone says nothing; the processor guard is what
 *   keeps a normal desktop out, and the MXBean is present on every
 *   HotSpot/OpenJDK build we ship, so this path should rarely run.
 */
internal fun isLowEndDesktop(
    totalMemoryBytes: Long?,
    availableProcessors: Int,
    maxHeapBytes: Long,
): Boolean {
    if (totalMemoryBytes != null && totalMemoryBytes > 0) {
        if (totalMemoryBytes <= 8 * Gibibyte + Gibibyte / 2) return true
        return availableProcessors in 1..4 && totalMemoryBytes <= 12 * Gibibyte
    }
    return availableProcessors in 1..4 && maxHeapBytes in 1..(2 * Gibibyte)
}
