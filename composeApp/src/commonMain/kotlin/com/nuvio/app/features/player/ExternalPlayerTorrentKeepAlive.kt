package com.nuvio.app.features.player

import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.p2p.P2pStreamingState
import kotlinx.atomicfu.locks.synchronized

/**
 * Lease that keeps the torrent engine (and its local HTTP stream) alive while
 * an external player plays it. Without this, leaving the internal player
 * shuts the engine down and the external player's URL dies with it, which is
 * why torrent streams used to be excluded from "open in external player".
 *
 * Acquire before handing the local URL to the external player; the desktop
 * launcher releases on process exit. A failed launch releases immediately.
 * The engine is only shut down when the last lease for the URL it is still
 * serving goes away, so a newer internal torrent session is never killed by
 * an older external player exiting.
 */
internal object ExternalPlayerTorrentKeepAlive {
    private val lock = Any()
    private val leases = mutableMapOf<String, Int>()

    val isHeld: Boolean
        get() = synchronized(lock) { leases.isNotEmpty() }

    fun acquire(sourceUrl: String) {
        synchronized(lock) {
            leases[sourceUrl] = (leases[sourceUrl] ?: 0) + 1
        }
    }

    fun release(sourceUrl: String) {
        val lastLease = synchronized(lock) {
            val remaining = (leases[sourceUrl] ?: 0) - 1
            when {
                remaining > 0 -> {
                    leases[sourceUrl] = remaining
                    false
                }
                remaining == 0 -> {
                    leases.remove(sourceUrl)
                    true
                }
                else -> false
            }
        }
        if (!lastLease) return
        // Shut down unless a different stream has taken the engine over.
        // Connecting carries no URL, so it is left alone: it may be a newer
        // internal session, and the next start/dispose cleans up either way.
        when (val state = P2pStreamingEngine.state.value) {
            is P2pStreamingState.Streaming -> {
                if (state.localUrl == sourceUrl) P2pStreamingEngine.shutdown()
            }
            P2pStreamingState.Idle, is P2pStreamingState.Error -> P2pStreamingEngine.shutdown()
            is P2pStreamingState.Connecting -> Unit
        }
    }
}
