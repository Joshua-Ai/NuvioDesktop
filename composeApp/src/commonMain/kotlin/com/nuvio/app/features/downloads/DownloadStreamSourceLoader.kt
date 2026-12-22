package com.nuvio.app.features.downloads

/**
 * Desktop port of Enhanced's streams/StreamSourceLoader.loadStreams, kept in the downloads
 * package so batch/smart downloads can fetch sources without the streams UI state.
 * Built-in Usenet is opt-in per call: Enhanced only searches it for Smart Downloads'
 * "searches all sources" path (via PlayerStreamsRepository.awaitEpisodeStreams, which
 * Desktop lacks), not for batch or source-scoped smart downloads.
 */

import co.touchlab.kermit.Logger
import com.nuvio.app.core.concurrent.PlaybackConcurrencyLimiter
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.InstalledStreamAddonTarget
import com.nuvio.app.features.streams.PluginProviderGroup
import com.nuvio.app.features.streams.StreamAutoPlaySelector
import com.nuvio.app.features.streams.StreamBadgePresentation
import com.nuvio.app.features.streams.StreamBadgeRules
import com.nuvio.app.features.streams.StreamBadgeSettingsRepository
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamLoadCompletion
import com.nuvio.app.features.streams.StreamParser
import com.nuvio.app.features.streams.runCatchingUnlessCancelled
import com.nuvio.app.features.streams.sortedForGroupedDisplay
import com.nuvio.app.features.streams.streamAddonInstanceId
import com.nuvio.app.features.streams.supportsStream
import com.nuvio.app.features.streams.toPluginProviderGroups
import com.nuvio.app.features.streams.toStreamItem
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.addons.fetchAddonResponseText
import com.nuvio.app.features.debrid.DebridSettings
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DebridStreamPresentation
import com.nuvio.app.features.debrid.LocalDebridAvailabilityService
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.plugins.PluginScraper
import com.nuvio.app.features.plugins.PluginsUiState
import com.nuvio.app.features.plugins.pluginContentId
import com.nuvio.app.features.servers.ServerStreamSource
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.usenet.BuiltInUsenetOrder
import com.nuvio.app.features.usenet.UsenetPlayback
import com.nuvio.app.features.usenet.UsenetRepository
import com.nuvio.app.features.usenet.UsenetStreamSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.streams_failed_to_load_scraper
import org.jetbrains.compose.resources.getString

internal data class DownloadStreamSourceTargets(
    val serverSources: List<ServerStreamSource>,
    val streamAddons: List<InstalledStreamAddonTarget>,
    val pluginProviderGroups: List<PluginProviderGroup>,
    val preferredGroupIds: Set<String>,
    val installedAddonOrder: List<String>,
    val streamAddonIds: Set<String>,
    /** Enabled addons before filtering by stream support; zero means none are installed. */
    val enabledAddonCount: Int,
    val pluginScraperCount: Int,
)

/** One place streams can come from, and how to load its group. */
private class DownloadStreamSource(
    val addonName: String,
    val addonId: String,
    /** Plugin scrapers get the tighter cap; addons/servers/Usenet the source cap. */
    val isPlugin: Boolean = false,
    val load: suspend () -> AddonStreamGroup,
)

internal object DownloadStreamSourceLoader {
    const val EMBEDDED_ADDON_ID = "embedded"

    /** Wraps a title's embedded streams as one group; [streams] must not be empty. */
    fun embeddedStreamGroup(streams: List<StreamItem>): AddonStreamGroup =
        AddonStreamGroup(addonName = streams.first().addonName, addonId = EMBEDDED_ADDON_ID, streams = streams, isLoading = false)

    private val log = Logger.withTag("DownloadStreamSourceLoader")

    /**
     * Shared across every loadStreams call (batch runs two lookups at once,
     * Smart Downloads triggers during playback): previously each call fired
     * every addon + scraper + server source unbounded on Dispatchers.Default,
     * competing with 1080p decode/render. Caps mirror the stream-search
     * session (StreamSearchSessions): sources 6 (perf 4), plugins 6 (perf 2),
     * narrowing during playback to 3/2, and 2/1 in performance mode. The cap
     * is re-read while queued, so a lookup started before playback tightens
     * when playback begins. Queued sources that never start within the
     * caller's timeout are simply left out, as before.
     */
    private val sourceLimiter = PlaybackConcurrencyLimiter {
        PlaybackWorkGate.cappedConcurrency(
            normal = if (PerformanceSettingsRepository.isEnabled) 4 else 6,
            duringPlayback = 3,
            duringPlaybackPerformance = 2,
        )
    }
    private val pluginLimiter = PlaybackConcurrencyLimiter {
        PlaybackWorkGate.cappedConcurrency(
            normal = if (PerformanceSettingsRepository.isEnabled) 2 else 6,
            duringPlayback = 2,
            duringPlaybackPerformance = 1,
        )
    }

    fun resolveTargets(
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        forceRefresh: Boolean = false,
        pluginUiState: PluginsUiState = if (AppFeaturePolicy.pluginsEnabled) {
            PluginRepository.initialize()
            PluginRepository.uiState.value
        } else {
            PluginsUiState(pluginsEnabled = false)
        },
    ): DownloadStreamSourceTargets {
        val isNativeServerRequest = ServerStreams.isNativeRequest(videoId)
        val serverSources = ServerStreams.sources(type, videoId, season, episode, forceRefresh)
        val preferredGroupIds = serverSources.filter { it.preferred }.mapTo(mutableSetOf()) { it.addonId }
        val installedAddons = if (isNativeServerRequest) emptyList() else AddonRepository.uiState.value.addons.enabledAddons()
        val pluginScrapers = if (AppFeaturePolicy.pluginsEnabled && !isNativeServerRequest) {
            PluginRepository.getEnabledScrapersForType(type)
        } else {
            emptyList()
        }
        val pluginProviderGroups = pluginScrapers.toPluginProviderGroups(
            repositories = pluginUiState.repositories,
            groupByRepository = pluginUiState.groupStreamsByRepository,
        )

        val streamAddons = installedAddons.mapNotNull { addon ->
            val manifest = addon.manifest ?: return@mapNotNull null
            if (!manifest.supportsStream(type, videoId)) return@mapNotNull null

            InstalledStreamAddonTarget(
                addonName = addon.displayTitle.ifBlank { manifest.name },
                addonId = addon.streamAddonInstanceId(manifest.id),
                manifest = manifest,
                manifestUrl = addon.manifestUrl,
            )
        }

        val installedAddonOrder = streamAddons.map { it.addonName }
        val installedAddonIds = streamAddons.map { it.addonId }.toSet()

        return DownloadStreamSourceTargets(
            serverSources = serverSources,
            streamAddons = streamAddons,
            pluginProviderGroups = pluginProviderGroups,
            preferredGroupIds = preferredGroupIds,
            installedAddonOrder = installedAddonOrder,
            streamAddonIds = installedAddonIds,
            enabledAddonCount = installedAddons.size,
            pluginScraperCount = pluginScrapers.size,
        )
    }

    suspend fun fetchAddonGroup(
        addon: InstalledStreamAddonTarget,
        type: String,
        videoId: String,
        forceRefresh: Boolean,
    ): AddonStreamGroup {
        val url = buildAddonResourceUrl(
            manifestUrl = addon.manifest.transportUrl,
            resource = "stream",
            type = type,
            id = videoId,
        )
        val displayName = addon.addonName
        return runCatchingUnlessCancelled {
            val payload = fetchAddonResponseText(
                url = url,
                forceRefresh = forceRefresh,
            )
            StreamParser.parse(
                payload = payload,
                addonName = displayName,
                addonId = addon.addonId,
                addonLogo = addon.manifest.logoUrl,
            )
        }.fold(
            onSuccess = { streams ->
                log.d { "Loaded streams addon=$displayName count=${streams.size}" }
                AddonStreamGroup(
                    addonName = displayName,
                    addonId = addon.addonId,
                    streams = streams,
                    isLoading = false,
                )
            },
            onFailure = { err ->
                log.w { "Failed addon=$displayName (${err::class.simpleName})" }
                AddonStreamGroup(
                    addonName = displayName,
                    addonId = addon.addonId,
                    streams = emptyList(),
                    isLoading = false,
                    error = InAppLogger.redact(err.message.orEmpty()).ifBlank { null },
                )
            },
        )
    }

    suspend fun executePluginScraper(
        scraper: PluginScraper,
        providerGroup: PluginProviderGroup,
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        includeScraperNameInSubtitle: Boolean = false,
    ): StreamLoadCompletion.PluginScraper {
        return PluginRepository.executeScraper(
            scraper = scraper,
            tmdbId = pluginContentId(
                videoId = videoId,
                season = season,
                episode = episode,
            ),
            mediaType = type,
            season = season,
            episode = episode,
        ).fold(
            onSuccess = { results ->
                log.d { "Scraper loaded scraper=${scraper.name} provider=${providerGroup.addonName} count=${results.size}" }
                StreamLoadCompletion.PluginScraper(
                    addonId = providerGroup.addonId,
                    streams = results.map { result ->
                        result.toStreamItem(
                            scraper = scraper,
                            addonName = providerGroup.addonName,
                            addonId = providerGroup.addonId,
                            includeScraperNameInSubtitle = includeScraperNameInSubtitle,
                        )
                    },
                    error = null,
                )
            },
            onFailure = { error ->
                log.w { "Scraper failed scraper=${scraper.name} provider=${providerGroup.addonName} (${error::class.simpleName})" }
                StreamLoadCompletion.PluginScraper(
                    addonId = providerGroup.addonId,
                    streams = emptyList(),
                    error = InAppLogger.redact(error.message.orEmpty()).ifBlank { null }
                        ?: getString(Res.string.streams_failed_to_load_scraper, scraper.name),
                )
            },
        )
    }

    fun presentStreamGroup(
        group: AddonStreamGroup,
        streamBadgeRules: StreamBadgeRules,
        debridSettings: DebridSettings,
    ): AddonStreamGroup {
        val badgeGroup = StreamBadgePresentation.apply(
            groups = listOf(group),
            rules = streamBadgeRules,
        ).firstOrNull() ?: group
        return DebridStreamPresentation.apply(
            groups = listOf(badgeGroup),
            settings = debridSettings,
        ).firstOrNull() ?: badgeGroup
    }

    suspend fun checkDebridCache(
        group: AddonStreamGroup,
        eligibleGroupIds: Set<String>,
    ): AddonStreamGroup {
        if (group.addonId !in eligibleGroupIds || group.streams.isEmpty()) {
            return group
        }

        return LocalDebridAvailabilityService.annotateCachedAvailability(listOf(group), eligibleGroupIds).firstOrNull() ?: group
    }

    private fun failedGroup(addonName: String, addonId: String, error: Throwable) = AddonStreamGroup(
        addonName = addonName,
        addonId = addonId,
        streams = emptyList(),
        isLoading = false,
        error = InAppLogger.redact(error.message.orEmpty()).ifBlank { null },
    )

    /**
     * Loads every source's streams for one title and returns them in display order. Sources that
     * haven't answered within [timeoutMs] are left out.
     */
    suspend fun loadStreams(
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        embeddedStreams: List<StreamItem>,
        timeoutMs: Long,
        includeAddon: (addonName: String) -> Boolean = { true },
        includePlugin: (scraperName: String) -> Boolean = { true },
        includeUsenet: Boolean = false,
        parentMetaId: String? = null,
    ): List<StreamItem> {
        val streamBadgeRules = StreamBadgeSettingsRepository.snapshot()
        val debridSettings = DebridSettingsRepository.snapshot()
        fun present(group: AddonStreamGroup) = presentStreamGroup(group, streamBadgeRules, debridSettings)

        if (embeddedStreams.isNotEmpty()) {
            val group = embeddedStreamGroup(embeddedStreams)
            return present(group).streams
        }

        val targets = resolveTargets(type = type, videoId = videoId, season = season, episode = episode)
        // Same gate as the stream screens: no Usenet for native server requests, and
        // UsenetStreamSource.create returns null when it is off/incomplete/cannot search.
        val usenetSource = if (includeUsenet && !ServerStreams.isNativeRequest(videoId)) {
            UsenetStreamSource.create(type, videoId, season, episode, parentMetaId)
        } else {
            null
        }
        val sources =
            targets.streamAddons.filter { includeAddon(it.addonName) }.map { addon ->
                DownloadStreamSource(addon.addonName, addon.addonId) {
                    val group = fetchAddonGroup(addon, type, videoId, forceRefresh = false)
                    checkDebridCache(group, targets.streamAddonIds)
                }
            } + targets.pluginProviderGroups.flatMap { providerGroup ->
                providerGroup.scrapers.filter { includePlugin(it.name) }.map { scraper ->
                    DownloadStreamSource(providerGroup.addonName, providerGroup.addonId, isPlugin = true) {
                        val completion = executePluginScraper(scraper, providerGroup, type, videoId, season, episode)
                        AddonStreamGroup(
                            addonName = providerGroup.addonName,
                            addonId = providerGroup.addonId,
                            streams = completion.streams.sortedForGroupedDisplay(),
                            isLoading = false,
                        )
                    }
                }
            } + targets.serverSources.filter { includeAddon(it.addonName) }.map { source ->
                DownloadStreamSource(source.addonName, source.addonId) { source.load() }
            } + listOfNotNull(usenetSource).map { source ->
                DownloadStreamSource(source.addonName, source.addonId) {
                    // Each update replaces the group; the last one is the finished search.
                    // arrangeOutcomes labels/orders releases by how they last went, as on
                    // the stream screens. Note the batch/smart selector still filters
                    // Usenet releases out (no direct URL until the engine prepares one,
                    // and engine URLs are session-bound), exactly as in Enhanced.
                    source.search().lastOrNull()?.let { UsenetPlayback.arrangeOutcomes(it) }
                        ?: AddonStreamGroup(
                            addonName = source.addonName,
                            addonId = source.addonId,
                            streams = emptyList(),
                            isLoading = false,
                        )
                }
            }
        if (sources.isEmpty()) return emptyList()

        val results = Channel<Pair<Int, AddonStreamGroup>>(Channel.UNLIMITED)
        val arrivedByIndex = mutableMapOf<Int, AddonStreamGroup>()
        val loadScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            sources.forEachIndexed { index, source ->
                loadScope.launch {
                    val group = try {
                        // Admission here also bounds the per-scraper TMDB id
                        // resolution inside executePluginScraper.
                        val limiter = if (source.isPlugin) pluginLimiter else sourceLimiter
                        present(limiter.withPermit { source.load() })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        failedGroup(source.addonName, source.addonId, e)
                    }
                    results.send(index to group)
                }
            }
            withTimeoutOrNull(timeoutMs) {
                repeat(sources.size) {
                    val (index, group) = results.receive()
                    arrivedByIndex[index] = group
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.w { "Stream loading error (${e::class.simpleName})" }
        } finally {
            loadScope.cancel()
        }

        val arrivedGroups = sources.indices
            .mapNotNull { arrivedByIndex[it] }
            .groupBy { it.addonId }
            .values
            .map { groups ->
                if (groups.size == 1) {
                    groups.first()
                } else {
                    groups.first().copy(streams = groups.flatMap { it.streams }.sortedForGroupedDisplay())
                }
            }
        val installedOrder = if (usenetSource == null) {
            targets.installedAddonOrder
        } else {
            BuiltInUsenetOrder.sourceOrder(
                addonNames = targets.streamAddons.map { it.addonName },
                addonUrls = targets.streamAddons.map { it.manifestUrl },
                usenetName = usenetSource.addonName,
                addonsAbove = UsenetRepository.sources().addonsAbove,
            )
        }
        return StreamAutoPlaySelector.orderAddonStreams(
            groups = arrivedGroups,
            installedOrder = installedOrder,
            preferredGroupIds = targets.preferredGroupIds,
        ).flatMap { it.streams }
    }
}
