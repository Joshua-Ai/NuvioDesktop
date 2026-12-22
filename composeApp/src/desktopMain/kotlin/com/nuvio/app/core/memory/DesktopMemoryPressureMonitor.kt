package com.nuvio.app.core.memory

import com.sun.management.OperatingSystemMXBean
import java.lang.management.ManagementFactory
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Desktop memory-pressure trigger for [AppMemoryRelief].
 *
 * Desktop previously had no pressure source at all: relief only ran if the
 * user toggled performance mode mid-session, so on a 4 GB Surface Go 2 the
 * browse caches (Coil + metadata + stream sessions) stayed fully resident
 * while mpv/WebView/the torrent engine started on top, pushing the machine
 * toward paging during plain 1080p playback.
 *
 * A daemon thread polls available physical memory
 * ([OperatingSystemMXBean.getFreeMemorySize], portable across Windows /
 * macOS / Linux without JNA struct layouts) on a slow timer and routes
 * threshold crossings into [AppMemoryRelief.onMemoryWarning] with severity.
 * Hysteresis + crossing-only firing (re-arm only after memory recovers
 * above the warn threshold plus a margin) keeps it from re-firing every
 * poll under sustained pressure; [AppMemoryRelief] additionally throttles
 * with backoff. If the MXBean is unavailable, JVM heap occupancy is the
 * fallback signal.
 */
internal object DesktopMemoryPressureMonitor {
    private const val POLL_INTERVAL_MS = 15_000L

    // Fraction of physical RAM that must remain available, clamped so the
    // thresholds stay meaningful at both ends: on a 4 GB Go 2 warn below
    // ~512 MB available / critical below ~256 MB, while a 32 GB machine
    // does not warn with 4 GB still free.
    private const val WARN_FREE_FRACTION = 0.125
    private const val CRITICAL_FREE_FRACTION = 0.0625
    private const val WARN_FREE_MIN_BYTES = 384L * 1024 * 1024
    private const val WARN_FREE_MAX_BYTES = 1024L * 1024 * 1024
    private const val CRITICAL_FREE_MIN_BYTES = 192L * 1024 * 1024
    private const val CRITICAL_FREE_MAX_BYTES = 512L * 1024 * 1024
    private const val REARM_MARGIN_FRACTION = 0.03

    // Heap fallback (no physical-memory signal): fraction of max heap in use.
    private const val WARN_HEAP_FRACTION = 0.85
    private const val CRITICAL_HEAP_FRACTION = 0.93

    private val started = AtomicBoolean(false)

    /** Idempotent; safe to call from image-loader setup on every launch path. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        val thread = Thread(::pollLoop, "nuvio-memory-pressure")
        thread.isDaemon = true
        // Lowest priority: this must never compete with playback/rendering.
        thread.priority = Thread.MIN_PRIORITY
        thread.start()
    }

    private fun pollLoop() {
        var armedSeverity: MemoryPressureSeverity? = null
        while (true) {
            try {
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (_: InterruptedException) {
                return
            }
            val severity = runCatching { currentSeverity(armed = armedSeverity != null) }.getOrNull()
            when {
                severity == null -> armedSeverity = null
                // Fire on entering pressure and on WARN -> CRITICAL escalation
                // only; staying at the same level does not re-fire.
                armedSeverity == null ||
                    (severity == MemoryPressureSeverity.CRITICAL &&
                        armedSeverity != MemoryPressureSeverity.CRITICAL) -> {
                    armedSeverity = severity
                    runCatching { AppMemoryRelief.onMemoryWarning(severity) }
                }
            }
        }
    }

    /**
     * Current pressure level, or null when memory is comfortable. The
     * re-arm margin is applied by the caller via crossing-only firing:
     * once fired, the same level will not fire again until a poll returns
     * null (recovered) first.
     */
    private fun currentSeverity(armed: Boolean): MemoryPressureSeverity? {
        val bean = ManagementFactory.getOperatingSystemMXBean() as? OperatingSystemMXBean
        val total = bean?.totalMemorySize ?: 0L
        val free = bean?.freeMemorySize ?: -1L
        if (total > 0L && free >= 0L) {
            val criticalThreshold = (total * CRITICAL_FREE_FRACTION).toLong()
                .coerceIn(CRITICAL_FREE_MIN_BYTES, CRITICAL_FREE_MAX_BYTES)
            val warnThreshold = (total * WARN_FREE_FRACTION).toLong()
                .coerceIn(WARN_FREE_MIN_BYTES, WARN_FREE_MAX_BYTES)
            return when {
                free < criticalThreshold -> MemoryPressureSeverity.CRITICAL
                free < warnThreshold -> MemoryPressureSeverity.WARN
                // Once fired, recovered only once comfortably above warn,
                // so hovering at the threshold does not flap fire/re-arm
                // every poll. (Not applied on first entry: the band alone
                // is not pressure.)
                armed && free < warnThreshold + (total * REARM_MARGIN_FRACTION).toLong() ->
                    MemoryPressureSeverity.WARN
                else -> null
            }
        }
        val runtime = Runtime.getRuntime()
        val maxHeap = runtime.maxMemory()
        if (maxHeap <= 0L) return null
        val usedFraction = (runtime.totalMemory() - runtime.freeMemory()).toDouble() / maxHeap
        return when {
            usedFraction >= CRITICAL_HEAP_FRACTION -> MemoryPressureSeverity.CRITICAL
            usedFraction >= WARN_HEAP_FRACTION -> MemoryPressureSeverity.WARN
            else -> null
        }
    }
}
