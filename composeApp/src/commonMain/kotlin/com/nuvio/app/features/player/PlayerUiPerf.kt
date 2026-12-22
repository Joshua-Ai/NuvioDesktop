package com.nuvio.app.features.player

import com.nuvio.app.features.p2p.P2pStreamingState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlin.math.round
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Identity wrapper for memo keys.
 *
 * `remember(key)` and friends compare keys with `equals`, so keying a memo on
 * a large list (streams, episodes, subtitles) would deep-compare every
 * element on every recomposition — the exact cost the memo exists to avoid.
 * Wrapping the list makes the comparison a single reference check; a new
 * list instance from a repository publish is precisely the signal that the
 * derived items must be rebuilt.
 */
internal class IdentityKey(private val value: Any?) {
    override fun equals(other: Any?): Boolean =
        other is IdentityKey && value === other.value

    // Never used as a hash-map key; identity equality is the whole contract.
    override fun hashCode(): Int = 0
}

/**
 * Single-entry memo for the player-controls list builders.
 *
 * The builders resolve localized labels with `stringResource` per item, so
 * they cannot run inside a `remember { }` calculation; instead the builder
 * asks [cached] first and only builds (and [store]s) on a miss. Keys must
 * cover every input the builder reads: wrap large collections in
 * [IdentityKey], pass scalars and small value objects directly, and include
 * the resource environment so a locale change rebuilds the labels.
 */
internal class PlayerBuilderMemo {
    private var keys: Array<out Any?>? = null
    private var value: Any? = null

    @Suppress("UNCHECKED_CAST")
    fun <T> cached(vararg newKeys: Any?): T? {
        val oldKeys = keys ?: return null
        if (oldKeys.size != newKeys.size) return null
        for (index in oldKeys.indices) {
            if (oldKeys[index] != newKeys[index]) return null
        }
        return value as T?
    }

    fun <T> store(newValue: T, vararg newKeys: Any?): T {
        keys = newKeys
        value = newValue
        return newValue
    }
}

/** How often P2P stats may reach the player UI; see [playerUiStates]. */
internal const val P2pUiStatsIntervalMs = 1_000L

private const val BytesPerTenthMebibyte = 104_857.6

/** Rounds a byte count/speed to the 0.1 MB precision the UI displays. */
private fun Long.quantizedToDisplayMegabytes(): Long =
    round(round(this / BytesPerTenthMebibyte) * BytesPerTenthMebibyte).toLong()

/** Rounds a speed to the precision `formatP2pSpeed` displays. */
private fun Long.quantizedSpeedForDisplay(): Long = when {
    this >= 1_048_576L -> quantizedToDisplayMegabytes()
    this >= 1_024L -> round(this / 1_024.0).toLong() * 1_024L
    else -> this
}

/**
 * Display-precision view of the P2P state: speeds and byte counts rounded to
 * what the loading/rebuffer text actually shows, progress to 0.1%. Two raw
 * publishes that would render identically compare equal after this.
 */
internal fun P2pStreamingState.quantizedForPlayerUi(): P2pStreamingState = when (this) {
    is P2pStreamingState.Idle -> this
    is P2pStreamingState.Error -> this
    is P2pStreamingState.Connecting -> copy(
        downloadSpeed = downloadSpeed.quantizedSpeedForDisplay(),
        uploadSpeed = uploadSpeed.quantizedSpeedForDisplay(),
    )
    is P2pStreamingState.Streaming -> copy(
        downloadSpeed = downloadSpeed.quantizedSpeedForDisplay(),
        uploadSpeed = uploadSpeed.quantizedSpeedForDisplay(),
        bufferProgress = round(bufferProgress * 1_000f) / 1_000f,
        totalProgress = round(totalProgress * 1_000f) / 1_000f,
        downloadedBytes = downloadedBytes.quantizedToDisplayMegabytes(),
        verifiedBytes = verifiedBytes.quantizedToDisplayMegabytes(),
        deliveredBytes = deliveredBytes.quantizedToDisplayMegabytes(),
    )
}

/**
 * The part of the state whose change must reach the UI immediately: entering
 * or leaving a phase, a new local URL, or an error. Everything else is
 * stats text that updates at most once per [P2pUiStatsIntervalMs].
 */
private fun P2pStreamingState.structuralKey(): String = when (this) {
    is P2pStreamingState.Idle -> "idle"
    is P2pStreamingState.Connecting -> "connecting:$phase"
    is P2pStreamingState.Streaming -> "streaming:$localUrl"
    is P2pStreamingState.Error -> "error:$message"
}

/**
 * UI-facing P2P states, decoupled from the engine's publish rate.
 *
 * The engine publishes stats every 250 ms (1 s in performance mode).
 * Collecting that flow at the top of the player recomposed the whole player
 * subtree on every publish — 4x/s with performance mode off — defeating the
 * second-granularity playback-snapshot quantization and rebuilding the
 * ~250-field controls state plus every list builder each time, for stats
 * text that is only visible while loading or rebuffering.
 *
 * Structural transitions (phase, local URL, error) pass through immediately;
 * pure stats updates are quantized to display precision and emitted at most
 * once per [P2pUiStatsIntervalMs], with the latest pending update flushed
 * when the interval elapses so the final value is never dropped. While
 * [statsWanted] is false (steady playback, where no stats text is visible)
 * stats are held entirely, so the only per-second recomposition left is
 * the quantized position tick; the next publish after stats become wanted
 * again (loading/rebuffering) emits the latest values at once. Buffer
 * logic inside the engine keeps its own 250 ms cadence; only the UI copy
 * is throttled.
 */
internal fun Flow<P2pStreamingState>.playerUiStates(
    statsIntervalMs: Long = P2pUiStatsIntervalMs,
    statsWanted: () -> Boolean = { true },
): Flow<P2pStreamingState> = channelFlow {
    var lastEmitted: P2pStreamingState? = null
    var lastEmitMark: TimeMark? = null
    var pending: P2pStreamingState? = null
    var flushJob: Job? = null

    fun recordEmission(state: P2pStreamingState) {
        lastEmitted = state
        lastEmitMark = TimeSource.Monotonic.markNow()
        pending = null
    }

    collect { raw ->
        val next = raw.quantizedForPlayerUi()
        val last = lastEmitted
        if (next == last) {
            // Stats settled back to what is already shown; drop any pending
            // flush so it cannot resurrect a stale intermediate value.
            pending = null
            flushJob?.cancel()
            flushJob = null
            return@collect
        }
        val structural = last == null || next.structuralKey() != last.structuralKey()
        if (!structural && !statsWanted()) {
            pending = next
            return@collect
        }
        val elapsedMs = lastEmitMark?.elapsedNow()?.inWholeMilliseconds ?: statsIntervalMs
        if (structural || elapsedMs >= statsIntervalMs) {
            flushJob?.cancel()
            flushJob = null
            recordEmission(next)
            send(next)
        } else {
            pending = next
            if (flushJob?.isActive != true) {
                val waitMs = (statsIntervalMs - elapsedMs).coerceAtLeast(1L)
                flushJob = launch {
                    delay(waitMs.milliseconds)
                    val flushed = pending
                    if (flushed != null && flushed != lastEmitted && statsWanted()) {
                        recordEmission(flushed)
                        // Stats only: dropping under backpressure is fine, the
                        // next publish (or structural change) supersedes it.
                        trySend(flushed)
                    }
                }
            }
        }
    }
}
