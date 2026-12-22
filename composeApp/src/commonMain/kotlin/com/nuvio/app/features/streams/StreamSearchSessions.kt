package com.nuvio.app.features.streams

import co.touchlab.kermit.Logger
import com.nuvio.app.core.concurrent.PlaybackConcurrencyLimiter
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.fetchAddonResponseText
import com.nuvio.app.features.debrid.LocalDebridAvailabilityService
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.plugins.PluginScraperSlots
import com.nuvio.app.features.plugins.PluginScrapingSettings
import com.nuvio.app.features.plugins.pluginContentId
import com.nuvio.app.features.servers.ServerStreamSource
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.features.usenet.UsenetStreamSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.streams_failed_to_load_scraper
import org.jetbrains.compose.resources.getString

/** One source search: the same title, episode and source setup for the same profile. */
internal data class StreamSearchKey(
    val profileId: Int,
    val type: String,
    val videoId: String,
    val season: Int?,
    val episode: Int?,
    val sourceConfiguration: String,
)

/** The addons, servers and plugin scrapers one search queries. */
internal class StreamSearchTargets(
    val type: String,
    val videoId: String,
    val season: Int?,
    val episode: Int?,
    val streamAddons: List<InstalledStreamAddonTarget>,
    val serverSources: List<ServerStreamSource>,
    val pluginProviderGroups: List<PluginProviderGroup>,
    /** The built-in Usenet search, when it is set up and can search this title. */
    val usenetSource: UsenetStreamSource? = null,
    /** The debrid account streams are checked with, as the checked streams are kept with the search. */
    val debridConfiguration: String = LocalDebridAvailabilityService.cacheCheckConfiguration(),
) {
    val totalTasks: Int
        get() = streamAddons.size + serverSources.size + pluginProviderGroups.sumOf { it.scrapers.size } +
            (if (usenetSource != null) 1 else 0)

    /** Changes whenever the queried sources or the debrid account change, so a search for an older setup is not reused. */
    val sourceConfiguration: String
        get() = buildList {
            streamAddons.forEach { add("addon:${it.addonId}") }
            serverSources.forEach { add("server:${it.addonId}") }
            usenetSource?.let { add("usenet:${it.configurationKey}") }
            pluginProviderGroups.forEach { group ->
                add("plugin:${group.addonId}:${group.scrapers.joinToString(",") { it.id }}")
            }
            add("debrid:$debridConfiguration")
        }.joinToString("|")
}

/**
 * Keeps source searches alive independently of the screens that show them, so the stream screen,
 * the player's sources panel and the next-episode search share one search per title and episode.
 * A search in progress is joined, and a finished one is reused for a short time. Results are
 * memory-only because addon links may expire.
 */
internal object StreamSearchSessions {
    private const val COMPLETED_TTL_MS = 15 * 60 * 1_000L
    private const val MAX_SESSIONS = 12
    private const val MAX_SESSIONS_PERFORMANCE = 4

    private val log = Logger.withTag("StreamSearchSessions")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val sessions = LinkedHashMap<StreamSearchKey, Session>()

    // Creation sequence of the newest session, assigned under [mutex] and
    // read lock-free by the leftover-work canceller (see
    // cancelInFlightSessions).
    @Volatile
    private var lastCreatedSessionSeq = 0L

    init {
        // Leftover-work cancellation (playback-lag background audit #2): a
        // search still fanning out when the user presses play otherwise runs
        // to completion behind the player — addon/server/Usenet/debrid tasks
        // on Dispatchers.Default competing with buffering on a 2-core
        // machine. PlaybackWorkGate runs this only on outermost player entry
        // in performance mode, so sources-panel / next-episode searches
        // started during playback are untouched, and completed sessions stay
        // cached for the return to the stream list.
        PlaybackWorkGate.registerLeftoverWorkCanceller("stream-search") {
            cancelInFlightSessions()
        }
    }

    private data class Progress(
        val completions: List<StreamLoadCompletion> = emptyList(),
        val isComplete: Boolean = false,
    )

    private class Session(val totalTasks: Int, val seq: Long) {
        val progress = MutableStateFlow(Progress())
        var job: Job? = null
        var completedAtMs: Long? = null
        var invalidated = false
    }

    /**
     * Emits every result of the search for [targets], first the ones that already arrived and
     * then new ones, and completes when the search ends. A new search starts only when none is
     * held for the same request or [forceRefresh] is set.
     */
    fun search(
        profileId: Int,
        targets: StreamSearchTargets,
        forceRefresh: Boolean,
    ): Flow<StreamLoadCompletion> = flow {
        val key = StreamSearchKey(
            profileId = profileId,
            type = targets.type,
            videoId = targets.videoId,
            season = targets.season,
            episode = targets.episode,
            sourceConfiguration = targets.sourceConfiguration,
        )
        val session = acquire(key, targets, forceRefresh)
        var emitted = 0
        emitAll(
            session.progress.transformWhile { progress ->
                while (emitted < progress.completions.size) {
                    emit(progress.completions[emitted])
                    emitted++
                }
                !progress.isComplete
            },
        )
    }

    /**
     * Memory relief (Enhanced parity): drops every completed search except
     * the most recent one, whose results the user is most likely to return
     * to. In-flight searches are left alone. Fire-and-forget so relief
     * callers (playback entry, pressure monitor) never block on the mutex.
     */
    fun releaseIdleSessions() {
        scope.launch {
            mutex.withLock {
                val latest = sessions.keys.lastOrNull()
                val iterator = sessions.entries.iterator()
                while (iterator.hasNext()) {
                    val (key, session) = iterator.next()
                    if (key != latest && session.completedAtMs != null) {
                        iterator.remove()
                        session.cancel()
                    }
                }
            }
        }
    }

    /**
     * Cancels every search still in flight, keeping completed ones cached.
     * Fire-and-forget like [releaseIdleSessions] so the gate's canceller
     * never blocks player entry on the mutex. Cancelled sessions are removed
     * from the map (not just invalidated) so a later search for the same
     * title starts fresh instead of joining a dead session; a session whose
     * tasks already finished is left for [complete] to cache.
     */
    internal fun cancelInFlightSessions() {
        // Capture the cutoff synchronously, at player entry: the async
        // sweep below may run after the sources panel / next-episode
        // search has already started inside playback, and those sessions
        // (created after entry, higher seq) must not be cancelled. Only
        // searches that already existed when playback started are leftover.
        val cutoffSeq = lastCreatedSessionSeq
        scope.launch {
            mutex.withLock {
                val iterator = sessions.entries.iterator()
                while (iterator.hasNext()) {
                    val session = iterator.next().value
                    if (session.seq <= cutoffSeq &&
                        session.completedAtMs == null && !session.progress.value.isComplete
                    ) {
                        iterator.remove()
                        session.cancel()
                    }
                }
            }
        }
    }

    /** Drops every held search, for example after the source setup or the profile changed. */
    suspend fun clear() = mutex.withLock {
        sessions.values.forEach { it.cancel() }
        sessions.clear()
    }

    private suspend fun acquire(key: StreamSearchKey, targets: StreamSearchTargets, forceRefresh: Boolean): Session {
        var created: Session? = null
        val selected = mutex.withLock {
            removeExpiredLocked()
            removeObsoleteLocked(key)
            if (forceRefresh) {
                sessions.remove(key)?.cancel()
            } else {
                sessions[key]?.let { existing ->
                    log.d { "Joining source search for ${key.type} ${key.videoId}" }
                    return@withLock existing
                }
            }
            Session(targets.totalTasks, seq = ++lastCreatedSessionSeq).also { session ->
                session.job = scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        coroutineScope {
                            launchStreamSearchTasks(targets, forceRefresh) { completion ->
                                session.progress.update { it.copy(completions = it.completions + completion) }
                            }
                        }
                    } finally {
                        complete(key, session)
                    }
                }
                sessions[key] = session
                trimLocked()
                created = session
            }
        }
        withContext(NonCancellable) { created?.job?.start() }
        return selected
    }

    private suspend fun complete(key: StreamSearchKey, session: Session) {
        session.progress.update { it.copy(isComplete = true) }
        if (session.invalidated) return
        mutex.withLock {
            if (sessions[key] !== session) return@withLock
            val hasResults = session.progress.value.completions.any { completion ->
                when (completion) {
                    is StreamLoadCompletion.Addon -> completion.group.streams.isNotEmpty()
                    is StreamLoadCompletion.PluginScraper -> completion.streams.isNotEmpty()
                }
            }
            if (hasResults) session.completedAtMs = epochMs() else sessions.remove(key)
        }
    }

    private fun removeExpiredLocked() {
        val now = epochMs()
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext()) {
            val session = iterator.next().value
            val completedAt = session.completedAtMs ?: continue
            if (now - completedAt >= COMPLETED_TTL_MS) {
                iterator.remove()
                session.cancel()
            }
        }
    }

    /** Another profile's searches, and searches for the same episode with an older source setup, are dropped. */
    private fun removeObsoleteLocked(requested: StreamSearchKey) {
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext()) {
            val (existing, session) = iterator.next()
            val otherProfile = existing.profileId != requested.profileId
            val sameEpisode = existing.type == requested.type &&
                existing.videoId == requested.videoId &&
                existing.season == requested.season &&
                existing.episode == requested.episode
            if (otherProfile || (sameEpisode && existing.sourceConfiguration != requested.sourceConfiguration)) {
                iterator.remove()
                session.cancel()
            }
        }
    }

    private fun trimLocked() {
        // Retained sessions hold full stream lists; keep fewer on low-end
        // hardware (streams-perf C10).
        val maxSessions = if (PerformanceSettingsRepository.isEnabled) {
            MAX_SESSIONS_PERFORMANCE
        } else {
            MAX_SESSIONS
        }
        while (sessions.size > maxSessions) {
            val oldest = sessions.entries.iterator()
            if (!oldest.hasNext()) return
            val session = oldest.next().value
            oldest.remove()
            session.cancel()
        }
    }

    private fun Session.cancel() {
        invalidated = true
        progress.update { it.copy(isComplete = true) }
        job?.cancel()
    }
}

/** Addon/server/Usenet sources queried at once; the rest queue in launch order. */
internal const val MAX_CONCURRENT_STREAM_SOURCES = 6
internal const val MAX_CONCURRENT_STREAM_SOURCES_PERFORMANCE = 4

/**
 * Ceiling on plugin scrapers admitted at once, however high the user's
 * scraper-concurrency setting (10/Unlimited) is: the desktop runtime
 * pool is only 2-4 threads, so admitting more just queues scrapers
 * inside PluginRuntime while their TMDB-id resolution fans out.
 * Performance mode caps admission at
 * [PluginScrapingSettings.PERFORMANCE_CONCURRENCY_CAP] instead.
 */
internal const val MAX_CONCURRENT_STREAM_PLUGINS = 6
internal const val MAX_CONCURRENT_STREAM_SOURCES_PLAYBACK = 3
internal const val MAX_CONCURRENT_STREAM_SOURCES_PLAYBACK_PERFORMANCE = 2
internal const val MAX_CONCURRENT_STREAM_PLUGINS_PLAYBACK = 2
internal const val MAX_CONCURRENT_STREAM_PLUGINS_PLAYBACK_PERFORMANCE = 1

/** Semaphore admission (launch order) plus the dynamic playback cap inside it. */
private suspend fun <T> Semaphore.withPlaybackPermit(
    limiter: PlaybackConcurrencyLimiter,
    block: suspend () -> T,
): T = withPermit { limiter.withPermit(block) }

/** Scraper-slot admission (launch order) plus the dynamic playback cap inside it. */
private suspend fun <T> PluginScraperSlots.withPlaybackPermit(
    limiter: PlaybackConcurrencyLimiter,
    block: suspend () -> T,
): T = withSlot { limiter.withPermit(block) }

/**
 * Queries every addon, server and plugin scraper of [targets] and reports each
 * result as it lands. Fan-out is bounded: previously one coroutine per source
 * fired unbounded HTTP + parsing on Dispatchers.Default, so a large addon /
 * scraper set saturated low-end hardware before the first result could render.
 * Semaphore caps (including the user's plugin scraper-concurrency
 * setting, performance-capped) are read once per search; queued sources keep their launch
 * order (semaphore waiters are FIFO), preserving the installed-addon priority
 * the UI presents. Layered inside the semaphores, playback limiters re-read
 * their cap while work queues: a search started before playback (or the
 * next-episode/sources-panel search during it) narrows to
 * [MAX_CONCURRENT_STREAM_SOURCES_PLAYBACK] sources /
 * [MAX_CONCURRENT_STREAM_PLUGINS_PLAYBACK] scrapers on every device, and to
 * the performance values in performance mode, then widens again when playback
 * ends. Scraping is capped rather than deferred even in performance mode:
 * next-episode autoplay and the user-opened sources panel are time-bound.
 */
private fun CoroutineScope.launchStreamSearchTasks(
    targets: StreamSearchTargets,
    forceRefresh: Boolean,
    onCompletion: (StreamLoadCompletion) -> Unit,
) {
    val log = Logger.withTag("StreamSearch")
    val performanceMode = PerformanceSettingsRepository.isEnabled
    val sourceSlots = Semaphore(
        if (performanceMode) MAX_CONCURRENT_STREAM_SOURCES_PERFORMANCE else MAX_CONCURRENT_STREAM_SOURCES,
    )
    // User scraper-concurrency setting, bounded by the session ceiling
    // and (in performance mode) capped at 2; the playback limiter below
    // narrows it to 2 during playback, 1 in performance mode.
    val pluginCap = PluginScrapingSettings.effectiveConcurrency(
        ceiling = MAX_CONCURRENT_STREAM_PLUGINS,
    )
    val pluginSlots = PluginScraperSlots(pluginCap)
    // C13 first-seconds stagger: a search launched before pressing play is
    // leftover work, so its queued tasks wait out the buffering window
    // before resuming at the playback cap (in performance mode the gate
    // cancels it outright instead). A search launched during playback —
    // sources panel / next episode — is time-bound and never staggered.
    val startedDuringPlayback = PlaybackWorkGate.isPlaybackActive
    val sourcePlaybackLimiter = PlaybackConcurrencyLimiter {
        PlaybackWorkGate.startupWindowAdmissionCap(
            startedDuringPlayback = startedDuringPlayback,
            sessionAgeMs = PlaybackWorkGate.playbackSessionAgeMs,
            staggerMs = PlaybackWorkGate.STARTUP_STAGGER_SCRAPING_MS,
            cappedCap = PlaybackWorkGate.cappedConcurrency(
                normal = MAX_CONCURRENT_STREAM_SOURCES,
                duringPlayback = MAX_CONCURRENT_STREAM_SOURCES_PLAYBACK,
                duringPlaybackPerformance = MAX_CONCURRENT_STREAM_SOURCES_PLAYBACK_PERFORMANCE,
            ),
        )
    }
    val pluginPlaybackLimiter = PlaybackConcurrencyLimiter {
        PlaybackWorkGate.startupWindowAdmissionCap(
            startedDuringPlayback = startedDuringPlayback,
            sessionAgeMs = PlaybackWorkGate.playbackSessionAgeMs,
            staggerMs = PlaybackWorkGate.STARTUP_STAGGER_SCRAPING_MS,
            cappedCap = PlaybackWorkGate.cappedConcurrency(
                normal = pluginCap,
                duringPlayback = minOf(MAX_CONCURRENT_STREAM_PLUGINS_PLAYBACK, pluginCap),
                duringPlaybackPerformance = minOf(
                    MAX_CONCURRENT_STREAM_PLUGINS_PLAYBACK_PERFORMANCE,
                    pluginCap,
                ),
            ),
        )
    }
    targets.streamAddons.forEach { addon ->
        launch {
            val fetchedGroup = sourceSlots.withPlaybackPermit(sourcePlaybackLimiter) {
                val url = buildAddonResourceUrl(
                    manifestUrl = addon.manifest.transportUrl,
                    resource = "stream",
                    type = targets.type,
                    id = targets.videoId,
                )
                log.d { "Fetching streams from ${addon.addonName} host=${url.urlHostForLog()}" }
                runCatchingUnlessCancelled {
                    val payload = fetchAddonResponseText(url = url, forceRefresh = forceRefresh)
                    StreamParser.parse(
                        payload = payload,
                        addonName = addon.addonName,
                        addonId = addon.addonId,
                        addonLogo = addon.manifest.logoUrl,
                    )
                }.fold(
                    onSuccess = { streams ->
                        log.d { "Got ${streams.size} streams from ${addon.addonName}" }
                        AddonStreamGroup(addon.addonName, addon.addonId, streams, isLoading = false)
                    },
                    onFailure = { error ->
                        // Throwable not passed to the logger: its message can embed the
                    // config-bearing addon resource URL.
                    log.w { "Failed to fetch streams from ${addon.addonName} (${error::class.simpleName})" }
                        AddonStreamGroup(addon.addonName, addon.addonId, emptyList(), isLoading = false, error = InAppLogger.redact(error.message.orEmpty()).ifBlank {
                            getString(Res.string.streams_failed_to_load_scraper, addon.addonName)
                        })
                    },
                )
            }
            // Publish the fetched group as soon as it lands, marked CHECKING
            // while its debrid cache check runs, then publish the annotated
            // group in its place (consumers replace by addonId, as Usenet's
            // multi-publish already relies on). A slow debrid API must not
            // keep streams the addon already answered invisible, or delay
            // autoplay/preparer behind the check (debrid-final2 D6). The
            // CHECKING group stays isLoading, so autoplay does not settle on
            // unannotated streams.
            // Debrid cache checks run after releasing the source slot so a slow
            // check never delays querying the next addon, and count against
            // the playback cap too: they are per-addon network fan-out behind
            // the player.
            val checkingGroup = fetchedGroup.checkingDebridGroup()
            if (checkingGroup == null) {
                onCompletion(StreamLoadCompletion.Addon(fetchedGroup))
            } else {
                onCompletion(StreamLoadCompletion.Addon(checkingGroup))
                onCompletion(
                    StreamLoadCompletion.Addon(
                        sourcePlaybackLimiter.withPermit { checkingGroup.withDebridAvailability() },
                    ),
                )
            }
        }
    }

    targets.serverSources.forEach { source ->
        launch {
            val group = sourceSlots.withPlaybackPermit(sourcePlaybackLimiter) { source.load() }
            onCompletion(StreamLoadCompletion.Addon(group))
        }
    }

    targets.usenetSource?.let { source ->
        // Each update replaces the group; it stays loading until every indexer answered.
        launch {
            sourceSlots.withPlaybackPermit(sourcePlaybackLimiter) {
                source.search().collect { group -> onCompletion(StreamLoadCompletion.Addon(group)) }
            }
        }
    }

    targets.pluginProviderGroups.forEach { providerGroup ->
        providerGroup.scrapers.forEach { scraper ->
            launch {
                // Capping admission here (not just JS execution in PluginRuntime)
                // also bounds the per-scraper TMDB id resolution that precedes it.
                val completion = pluginSlots.withPlaybackPermit(pluginPlaybackLimiter) {
                    PluginRepository.executeScraper(
                        scraper = scraper,
                        tmdbId = pluginContentId(
                            videoId = targets.videoId,
                            season = targets.season,
                            episode = targets.episode,
                        ),
                        mediaType = targets.type,
                        season = targets.season,
                        episode = targets.episode,
                    ).fold(
                        onSuccess = { results ->
                            StreamLoadCompletion.PluginScraper(
                                addonId = providerGroup.addonId,
                                streams = results.map { result ->
                                    result.toStreamItem(
                                        scraper = scraper,
                                        addonName = providerGroup.addonName,
                                        addonId = providerGroup.addonId,
                                        includeScraperNameInSubtitle = false,
                                    )
                                },
                                error = null,
                            )
                        },
                        onFailure = { error ->
                            log.w { "Plugin scraper failed: ${scraper.name} (${error::class.simpleName})" }
                            StreamLoadCompletion.PluginScraper(
                                addonId = providerGroup.addonId,
                                streams = emptyList(),
                                error = InAppLogger.redact(error.message.orEmpty()).ifBlank { null }
                                ?: getString(Res.string.streams_failed_to_load_scraper, scraper.name),
                            )
                        },
                    )
                }
                onCompletion(completion)
            }
        }
    }
}

/**
 * Checks which torrents of an installed addon are cached with the debrid service, once per search
 * as on TV, so every screen joining the search gets the checked streams instead of asking again.
 * A failed check leaves the streams unchecked rather than ending the whole search.
 */
/**
 * This group marked CHECKING (still loading) when a debrid cache check is
 * pending for it, or null when there is nothing to check and the group can
 * publish as final right away.
 */
private fun AddonStreamGroup.checkingDebridGroup(): AddonStreamGroup? {
    if (streams.isEmpty() || error != null) return null
    val eligibleGroupIds = setOf(addonId)
    if (!LocalDebridAvailabilityService.hasPendingCacheCheck(listOf(this), eligibleGroupIds)) return null
    val checking = LocalDebridAvailabilityService.markChecking(listOf(this), eligibleGroupIds).firstOrNull() ?: this
    return checking.copy(isLoading = true)
}

/** Annotates a CHECKING group; the result is final (not loading) even when the check fails. */
private suspend fun AddonStreamGroup.withDebridAvailability(): AddonStreamGroup {
    val eligibleGroupIds = setOf(addonId)
    val annotated = runCatchingUnlessCancelled {
        LocalDebridAvailabilityService.annotateCachedAvailability(listOf(this), eligibleGroupIds).firstOrNull()
    }.getOrNull() ?: this
    return annotated.copy(isLoading = false)
}

/** Ends the loading state of sources a dropped search never reported. */
internal fun StreamsUiState.withoutPendingGroups(): StreamsUiState {
    if (groups.none { it.isLoading } && !isAnyLoading) return this
    val settled = groups.map { group -> if (group.isLoading) group.copy(isLoading = false) else group }
    return copy(
        groups = settled,
        isAnyLoading = false,
        emptyStateReason = settled.toEmptyStateReason(anyLoading = false),
    )
}

/**
 * Host only, for logs: addon manifest/resource URLs routinely embed the
 * user's addon configuration (including debrid API keys) in the path, so
 * neither the path nor the query may be logged.
 */
private fun String.urlHostForLog(): String =
    substringAfter("://", this).substringBefore('/').substringBefore('?')
        .substringBefore('#').substringAfterLast('@').ifBlank { "<unknown>" }
