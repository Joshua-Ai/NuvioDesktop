package com.nuvio.app.core.startup

import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.core.sync.ProfileSettingsSync
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.collection.CollectionRepository
import com.nuvio.app.features.collection.CollectionSyncService
import com.nuvio.app.features.details.MetaScreenSettingsRepository
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.HomeRepository
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.livetv.LiveTvRepository
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationsRepository
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.features.trakt.TraktAuthRepository
import com.nuvio.app.features.trakt.TraktSettingsRepository
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.ContinueWatchingEnrichmentCache
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.TimeSource

private const val LogTag = "App/StartupPreload"
private const val SlowPreloadWarningMs = 6_000L

// Repository loads are disk read + JSON decode. On the Surface Go 2
// (2 cores, eMMC-class storage) more than two at once just contends for
// the same storage and CPU the first home frame needs, so performance
// mode caps concurrency at 2; capable desktops get 4. The previous
// warm-up ran ~15 loads strictly serially and gated the main UI on the
// sum of all of them.
private const val PerformanceModeConcurrency = 2
private const val DefaultConcurrency = 4

/**
 * Profile-bound startup preload, ported from Enhanced's `StartupPreloader`
 * shape (single shared [Deferred], per-step failure isolation, slow-load
 * warning, timing log) and adapted to desktop:
 *
 * - Loads run in parallel under a performance-mode concurrency cap
 *   instead of serially (Enhanced ran them serially on IO).
 * - Unlike Enhanced's once-per-process preload, desktop repositories are
 *   profile-bound, so a completed preload is never reused: only an
 *   in-flight preload for the same profile is joined. That also dedupes
 *   the overlapping warm calls from the profile gate and first main
 *   composition, which previously walked every repository twice,
 *   concurrently. A preload for a different profile is awaited first so
 *   two profiles' loads never interleave.
 * - The step list is the previous desktop warm-up plus the Enhanced
 *   steps desktop was missing (servers, meta-screen settings, Live TV
 *   config, instant-home snapshot), so first composition no longer does
 *   those disk reads on the main thread. All steps are local loads;
 *   nothing here waits on the network.
 * - A failing step is logged and skipped instead of failing profile
 *   selection / main entry; the owning screen's own `ensureLoaded()`
 *   remains the fallback.
 */
internal object StartupPreloader {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = SynchronizedObject()
    private var inFlight: Pair<Int, Deferred<Unit>>? = null

    val isComplete: Boolean
        get() = synchronized(lock) { inFlight?.second?.isCompleted == true }

    suspend fun awaitReady() {
        while (true) {
            val profileId = ProfileRepository.activeProfileId
            val (ownerProfileId, active) = synchronized(lock) {
                inFlight?.takeIf { !it.second.isCompleted }
                    ?: (profileId to scope.async { preload(profileId) }).also { inFlight = it }
            }
            if (ownerProfileId != profileId) {
                // Another profile's preload is still running; let it finish
                // before starting this profile's so loads never interleave.
                active.await()
                continue
            }
            if (withTimeoutOrNull(SlowPreloadWarningMs) { active.await() } == null) {
                InAppLogger.warn(LogTag, "preload slower than ${SlowPreloadWarningMs}ms, still waiting")
                active.await()
            }
            return
        }
    }

    private suspend fun preload(profileId: Int) {
        val started = TimeSource.Monotonic.markNow()
        val performanceMode = runCatching { PerformanceSettingsRepository.isEnabled }
            .getOrDefault(false)
        val concurrency = if (performanceMode) PerformanceModeConcurrency else DefaultConcurrency
        val gate = Semaphore(concurrency)

        // Ordered home-first: the semaphore admits steps FIFO, so the
        // repositories the first home frame reads start before deferrable
        // ones (downloads, notifications, Live TV config).
        val steps: List<Pair<String, () -> Unit>> = listOf(
            "addons" to { AddonRepository.initialize() },
            // Library registration loads the tracking providers (incl.
            // Trakt) itself; keep the Trakt loads in the same lane so the
            // same repositories are never loaded concurrently.
            "library" to {
                TraktAuthRepository.ensureLoaded()
                TraktSettingsRepository.ensureLoaded()
                LibraryRepository.ensureLoaded()
            },
            "watched" to { WatchedRepository.ensureLoaded() },
            "watchProgress" to { WatchProgressRepository.ensureLoaded() },
            "continueWatching" to { ContinueWatchingPreferencesRepository.ensureLoaded() },
            "playerSettings" to { PlayerSettingsRepository.ensureLoaded() },
            "homeSnapshot" to { HomeRepository.preloadSnapshot() },
            "servers" to { ServerRepository.ensureLoaded() },
            "collections" to { CollectionRepository.initialize() },
            "metaScreen" to { MetaScreenSettingsRepository.ensureLoaded() },
            "downloads" to { DownloadsRepository.ensureLoaded() },
            "p2pSettings" to { P2pSettingsRepository.ensureLoaded() },
            "liveTv" to { LiveTvRepository.ensureLoaded() },
        )
        coroutineScope {
            steps.map { (name, block) ->
                async(Dispatchers.IO) {
                    gate.withPermit { step(name, block) }
                }
            }.awaitAll()
        }

        // Dependent tail, in the previous warm-up's order: catalog sync
        // needs the enabled addons, and the sync observers should only
        // start once the repositories they observe are loaded.
        stepSuspend("homeCatalogSettings") {
            HomeCatalogSettingsRepository.syncCatalogs(
                AddonRepository.uiState.value.addons.enabledAddons(),
            )
        }
        step("continueWatchingEnrichment") {
            ContinueWatchingEnrichmentCache.warm(profileId)
        }

        InAppLogger.info(
            LogTag,
            "preloaded profile=$profileId performanceMode=$performanceMode " +
                "concurrency=$concurrency in ${started.elapsedNow().inWholeMilliseconds}ms",
        )

        // Deferred tail: nothing the first home frame reads, so the gate
        // no longer waits on it (perf-final3 C3). Release notifications
        // load on demand in Settings/config-transfer too, and the sync
        // observers collect StateFlows, so starting them just after entry
        // loses no local change. Guarded on the profile still being
        // active: a switch in the meantime runs its own preload, whose
        // tail starts the observers for the new profile instead.
        // Downloads/LiveTV/P2P/meta-screen stay gated on purpose:
        // MainAppContent ensureLoaded()s them synchronously in first
        // composition, so deferring would move their disk reads onto the
        // main thread rather than off the startup path.
        scope.launch(Dispatchers.IO) {
            if (ProfileRepository.activeProfileId != profileId) return@launch
            step("releaseNotifications") {
                EpisodeReleaseNotificationsRepository.ensureLoaded()
            }
            if (ProfileRepository.activeProfileId != profileId) return@launch
            step("collectionSync") { CollectionSyncService.startObserving() }
            step("profileSettingsSync") { ProfileSettingsSync.startObserving() }
        }
    }

    private inline fun step(name: String, block: () -> Unit) {
        try {
            block()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            InAppLogger.warn(LogTag, "$name failed: ${error::class.simpleName}: ${error.message}")
        }
    }

    private suspend inline fun stepSuspend(name: String, crossinline block: suspend () -> Unit) {
        try {
            block()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            InAppLogger.warn(LogTag, "$name failed: ${error::class.simpleName}: ${error.message}")
        }
    }
}
