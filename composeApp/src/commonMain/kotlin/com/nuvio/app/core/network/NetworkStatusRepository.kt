package com.nuvio.app.core.network

import androidx.compose.runtime.Composable
import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.isDesktop
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.details_check_connection
import nuvio.composeapp.generated.resources.details_servers_unreachable
import nuvio.composeapp.generated.resources.network_cannot_reach_servers
import nuvio.composeapp.generated.resources.network_connection_issue
import nuvio.composeapp.generated.resources.network_no_internet_connection
import nuvio.composeapp.generated.resources.network_please_check_connection
import org.jetbrains.compose.resources.stringResource

enum class NetworkCondition {
    Unknown,
    Checking,
    Online,
    NoInternet,
    ServersUnreachable,
}

data class NetworkStatusUiState(
    val condition: NetworkCondition = NetworkCondition.Unknown,
) {
    val isOnline: Boolean
        get() = condition == NetworkCondition.Online

    val isOfflineLike: Boolean
        get() = condition == NetworkCondition.NoInternet || condition == NetworkCondition.ServersUnreachable
}

@Composable
fun NetworkCondition.titleForEmptyState(): String =
    when (this) {
        NetworkCondition.ServersUnreachable -> stringResource(Res.string.network_cannot_reach_servers)
        NetworkCondition.NoInternet -> stringResource(Res.string.network_no_internet_connection)
        else -> stringResource(Res.string.network_connection_issue)
    }

@Composable
fun NetworkCondition.messageForEmptyState(): String =
    when (this) {
        NetworkCondition.ServersUnreachable -> stringResource(Res.string.details_servers_unreachable)
        NetworkCondition.NoInternet -> stringResource(Res.string.details_check_connection)
        else -> stringResource(Res.string.network_please_check_connection)
    }

/** Which endpoint a reachability probe hit; each has one expected status. */
internal enum class NetworkProbeKind {
    /** `generate_204` answers 204 only when the request really got through. */
    PublicNoContent,

    /** Cloudflare trace answers 200 with a plain-text report. */
    PublicTrace,

    /** Supabase/PostgREST root answers 200, or 401 without a valid key. */
    BackendRest,
}

/**
 * A probe only counts as reachable on its expected status. Accepting any
 * status (the old behaviour) reported "online" behind captive portals
 * (200 login page for a 204 probe), proxies (403), and backend 5xx pages.
 */
internal fun isExpectedProbeStatus(kind: NetworkProbeKind, status: Int): Boolean =
    when (kind) {
        NetworkProbeKind.PublicNoContent -> status == 204
        NetworkProbeKind.PublicTrace -> status == 200
        NetworkProbeKind.BackendRest -> status == 200 || status == 401
    }

/**
 * How often the desktop monitor re-probes, or null when no periodic probe
 * should run. Desktop has no OS connectivity callback wired up, so without
 * this the condition only changed on window-focus gain / manual retry and a
 * Wi-Fi drop (or recovery) with the window focused was never noticed.
 * Offline-like states poll faster so reconnect auto-refresh fires promptly;
 * the online probe is a single tiny 204 request, cheap even on a Surface Go.
 * Mobile keeps the existing foreground/retry triggers (battery, and the OS
 * surfaces connectivity changes to the app lifecycle there).
 */
internal fun networkProbeIntervalMillis(condition: NetworkCondition, desktop: Boolean): Long? {
    if (!desktop) return null
    return when (condition) {
        NetworkCondition.Online -> 45_000L
        NetworkCondition.NoInternet,
        NetworkCondition.ServersUnreachable,
        -> 15_000L
        NetworkCondition.Unknown,
        NetworkCondition.Checking,
        -> 15_000L
    }
}

object NetworkStatusRepository {
    private const val REQUEST_TIMEOUT_MS = 3_500L
    private const val FOREGROUND_REFRESH_DELAY_MS = 6_000L
    private const val FAILURE_CONFIRM_DELAY_MS = 2_000L
    private const val PUBLIC_PROBE_PRIMARY = "https://www.gstatic.com/generate_204"
    private const val PUBLIC_PROBE_FALLBACK = "https://cloudflare.com/cdn-cgi/trace"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _uiState = MutableStateFlow(NetworkStatusUiState())
    val uiState: StateFlow<NetworkStatusUiState> = _uiState.asStateFlow()

    // All mutable bookkeeping below is guarded by [lock]: callers arrive on
    // arbitrary dispatchers while probes run on Dispatchers.Default.
    private val lock = SynchronizedObject()
    private var started = false
    private var probeInFlight = false
    private var pendingProbeAfterCurrent = false
    private var pendingProbeConfirmFailures = false
    private var foregroundRefreshJob: Job? = null
    private var monitorJob: Job? = null

    fun ensureStarted() {
        val firstStart = synchronized(lock) {
            if (started) {
                false
            } else {
                started = true
                true
            }
        }
        startMonitorIfNeeded()
        if (firstStart) {
            requestRefresh(force = true)
        }
    }

    fun requestForegroundRefresh() {
        ensureStarted()
        val job = scope.launch {
            delay(FOREGROUND_REFRESH_DELAY_MS)
            requestRefresh(force = true, confirmFailures = true)
        }
        synchronized(lock) {
            foregroundRefreshJob?.cancel()
            foregroundRefreshJob = job
        }
    }

    fun requestRefresh(force: Boolean = false, confirmFailures: Boolean = false) {
        synchronized(lock) { started = true }
        startMonitorIfNeeded()
        val shouldLaunch = synchronized(lock) {
            if (probeInFlight) {
                if (force) {
                    pendingProbeAfterCurrent = true
                    pendingProbeConfirmFailures = pendingProbeConfirmFailures || confirmFailures
                }
                false
            } else {
                // Claim the slot before launching so a racing caller queues
                // as pending instead of starting a second probe loop.
                probeInFlight = true
                true
            }
        }
        if (!shouldLaunch) return

        scope.launch {
            var nextConfirmFailures = confirmFailures
            while (true) {
                val runConfirmFailures = synchronized(lock) {
                    val confirm = nextConfirmFailures || pendingProbeConfirmFailures
                    nextConfirmFailures = false
                    pendingProbeAfterCurrent = false
                    pendingProbeConfirmFailures = false
                    confirm
                }
                try {
                    runProbe(confirmFailures = runConfirmFailures)
                } catch (error: CancellationException) {
                    synchronized(lock) { probeInFlight = false }
                    throw error
                } catch (_: Throwable) {
                    // A probe must never wedge the repository: fall through
                    // to the pending check with the previous condition kept.
                }
                val rerun = synchronized(lock) {
                    if (pendingProbeAfterCurrent) {
                        true
                    } else {
                        probeInFlight = false
                        false
                    }
                }
                if (!rerun) break
            }
        }
    }

    /**
     * Periodic desktop re-probe (see [networkProbeIntervalMillis]). This is
     * what makes offline cards, back-online toasts, and the screens'
     * observed-offline auto-refresh fire when connectivity changes while the
     * window stays focused. Failures from Online are confirmed once before
     * flipping, so a single dropped probe does not flap the UI offline.
     */
    private fun startMonitorIfNeeded() {
        if (!isDesktop) return
        synchronized(lock) {
            if (monitorJob?.isActive == true) return
            monitorJob = scope.launch {
                while (true) {
                    val interval = networkProbeIntervalMillis(_uiState.value.condition, desktop = true)
                        ?: return@launch
                    delay(interval)
                    requestRefresh(force = true, confirmFailures = true)
                }
            }
        }
    }

    private suspend fun runProbe(confirmFailures: Boolean) {
        if (_uiState.value.condition == NetworkCondition.Unknown) {
            _uiState.value = NetworkStatusUiState(condition = NetworkCondition.Checking)
        }

        val previousCondition = _uiState.value.condition
        var nextCondition = probeCondition()
        if (
            confirmFailures &&
            previousCondition == NetworkCondition.Online &&
            nextCondition.isOfflineLike()
        ) {
            delay(FAILURE_CONFIRM_DELAY_MS)
            nextCondition = probeCondition()
        }

        _uiState.value = NetworkStatusUiState(condition = nextCondition)
    }

    private suspend fun probeCondition(): NetworkCondition {
        if (!probePublicInternet()) {
            return NetworkCondition.NoInternet
        }

        val publishableKey = ServerConfigurationRepository.active.value.publishableKey
        val backendUrls = SupabaseEndpointConfig.restEndpointUrls()
        // No backend configured (local-only): public internet being up is
        // "online"; there are no account servers to be unreachable.
        if (backendUrls.isEmpty()) {
            return NetworkCondition.Online
        }
        val backendReachable = probeAnyReachable(
            backendUrls.map { url ->
                suspend {
                    probeReachable(
                        kind = NetworkProbeKind.BackendRest,
                        url = url,
                        headers = mapOf("apikey" to publishableKey),
                    )
                }
            },
        )
        return if (backendReachable) NetworkCondition.Online else NetworkCondition.ServersUnreachable
    }

    private suspend fun probePublicInternet(): Boolean =
        probeAnyReachable(
            listOf(
                suspend { probeReachable(NetworkProbeKind.PublicNoContent, PUBLIC_PROBE_PRIMARY) },
                suspend { probeReachable(NetworkProbeKind.PublicTrace, PUBLIC_PROBE_FALLBACK) },
            ),
        )

    /**
     * Runs probes concurrently and returns on the first success, so the
     * worst case is one [REQUEST_TIMEOUT_MS] instead of the sum of every
     * endpoint's timeout. Losers are cancelled; each probe is additionally
     * bounded by its own timeout if the HTTP layer ignores cancellation.
     */
    private suspend fun probeAnyReachable(probes: List<suspend () -> Boolean>): Boolean {
        if (probes.isEmpty()) return false
        if (probes.size == 1) return probes.single()()
        return coroutineScope {
            val results = Channel<Boolean>(capacity = probes.size)
            val jobs = probes.map { probe ->
                launch {
                    val reachable = try {
                        probe()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Throwable) {
                        false
                    }
                    results.trySend(reachable)
                }
            }
            var remaining = probes.size
            var reachable = false
            while (remaining > 0 && !reachable) {
                reachable = results.receive()
                remaining -= 1
            }
            jobs.forEach { it.cancel() }
            reachable
        }
    }

    private suspend fun probeReachable(
        kind: NetworkProbeKind,
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): Boolean {
        val response = withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
            try {
                httpRequestRaw(
                    method = "GET",
                    url = url,
                    headers = headers,
                    body = "",
                )
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                null
            }
        } ?: return false

        return isExpectedProbeStatus(kind, response.status)
    }

    private fun NetworkCondition.isOfflineLike(): Boolean =
        this == NetworkCondition.NoInternet || this == NetworkCondition.ServersUnreachable
}
