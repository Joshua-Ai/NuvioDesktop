package com.nuvio.app.core

import co.touchlab.kermit.Logger
import java.lang.management.ManagementFactory
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Post-playback / idle heap reclamation for low-end desktops (Surface Go 2:
 * 2 cores, 4 GB RAM).
 *
 * Playback, poster decoding and EPG/plugin payloads grow the committed heap;
 * without a nudge G1 keeps it committed while the user browses, competing
 * with native mpv/WebView2/Skiko memory. The packaged JVM args map
 * [System.gc] to a concurrent G1 cycle (`-XX:+ExplicitGCInvokesConcurrent`),
 * so a delayed explicit GC after playback ends (or the window is minimized /
 * hidden to tray) returns heap to the OS without a full-GC pause — and never
 * runs during playback: starting a new stream cancels any pending request.
 *
 * This complements `-XX:G1PeriodicGCInterval=60000` in the packaging args;
 * the periodic interval alone would also fire mid-playback, when the JVM is
 * idle but mpv needs every core.
 */
internal object DesktopIdleGc {
    private val log = Logger.withTag("DesktopIdleGc")

    /** Let navigation/poster bursts settle before collecting. */
    private const val DelayMs = 15_000L

    /** At most one explicit cycle per minute, however often this is asked. */
    private const val MinIntervalMs = 60_000L

    /** Below this used heap there is little worth handing back. */
    private const val MinUsedHeapBytes = 192L * 1024 * 1024

    private val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "nuvio-idle-gc").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    private val lock = Any()
    private var pending: ScheduledFuture<*>? = null
    private var lastGcAtMs = 0L

    /**
     * Only collect when the packaged flags guarantee [System.gc] is a
     * concurrent cycle. In a dev/IDE launch without
     * `-XX:+ExplicitGCInvokesConcurrent` it would be a stop-the-world full
     * GC, which is exactly the hitch this exists to avoid.
     */
    private val explicitGcIsConcurrent: Boolean by lazy {
        val args = runCatching {
            ManagementFactory.getRuntimeMXBean().inputArguments
        }.getOrDefault(emptyList())
        args.any { it.contains("ExplicitGCInvokesConcurrent") } &&
            args.none { it.contains("DisableExplicitGC") }
    }

    /** Schedule a concurrent GC once playback/idle has settled. Coalesces. */
    fun scheduleAfterPlaybackOrIdle(reason: String) {
        if (!explicitGcIsConcurrent) return
        synchronized(lock) {
            pending?.cancel(false)
            pending = executor.schedule(
                { runGc(reason) },
                DelayMs,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    /** New playback supersedes a pending post-playback collection. */
    fun cancelPending() {
        synchronized(lock) {
            pending?.cancel(false)
            pending = null
        }
    }

    private fun runGc(reason: String) {
        val now = System.currentTimeMillis()
        val runtime = Runtime.getRuntime()
        val usedBytes = runtime.totalMemory() - runtime.freeMemory()
        synchronized(lock) {
            pending = null
            if (!shouldCollect(usedBytes, now, lastGcAtMs)) return
            lastGcAtMs = now
        }
        log.d { "idle GC ($reason) usedHeapMb=${usedBytes / (1024 * 1024)}" }
        System.gc()
    }

    internal fun shouldCollect(usedHeapBytes: Long, nowMs: Long, lastGcAtMs: Long): Boolean =
        usedHeapBytes >= MinUsedHeapBytes && nowMs - lastGcAtMs >= MinIntervalMs
}
