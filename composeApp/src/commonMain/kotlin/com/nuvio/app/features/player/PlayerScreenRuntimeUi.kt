package com.nuvio.app.features.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import co.touchlab.kermit.Logger
import com.nuvio.app.core.format.formatReleaseDateForDisplay
import com.nuvio.app.core.ui.AppPresenceState
import com.nuvio.app.core.ui.PresenceSnapshot
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.themePalette
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.downloads.SmartDownloadsManager
import com.nuvio.app.features.details.numberedEpisodesInViewingOrder
import com.nuvio.app.features.p2p.P2pSettingsRepository
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.LocalFold
import com.nuvio.app.features.p2p.P2pStreamingState
import com.nuvio.app.features.livetv.LiveTvRepository
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.features.player.seekpreview.rememberSeekThumbnailController
import com.nuvio.app.features.party.PartyRepository
import com.nuvio.app.features.p2p.formatP2pMegabytes
import com.nuvio.app.features.p2p.formatP2pSpeed
import com.nuvio.app.features.player.skip.SkipIntroRepository
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamBadgeSettingsRepository
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.isSelectableForPlayback
import com.nuvio.app.features.watchprogress.buildPlaybackVideoId
import com.nuvio.app.features.watching.application.WatchingState
import com.nuvio.app.features.autosync.AutoSyncState
import com.nuvio.app.features.autosync.AutoSyncSyncedSubtitle
import com.nuvio.app.isDesktop
import com.nuvio.app.features.details.MoreLikeThisSource
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import com.nuvio.app.features.player.skip.cappedRecommendationPosterUrl
import com.nuvio.app.features.player.skip.internalSkipAction
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.streams.streamAddonInstanceId
import com.nuvio.app.features.usenet.UsenetPlayback
import com.nuvio.app.isIos
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.rememberResourceEnvironment
import org.jetbrains.compose.resources.stringResource

private val playerControlsLog = Logger.withTag("PlayerControls")

private const val AUDIO_DRM_ERROR_PREFIX = "[audio-drm] "

/**
 * Second-granularity view of the playback snapshot for the runtime UI.
 *
 * The engine publishes a snapshot every 250 ms; reading the raw snapshot in
 * [RenderPlayerRuntimeUi] recomposes the whole runtime UI (labels, list
 * builders, the ~200-field controls state) four times per second. On desktop
 * the visible progress comes from the native controls' own 500 ms tick, so
 * this scope only needs position/buffered at one-second granularity; every
 * other field (playing, loading, duration, speed, video size) passes through
 * exactly, so state changes still apply immediately. Precise position stays
 * available on the raw snapshot for effects (skip prompts, progress, party).
 * Non-desktop keeps the exact snapshot: its Compose timeline is the visible
 * progress surface.
 */
private fun PlayerPlaybackSnapshot.quantizedForRuntimeUi(): PlayerPlaybackSnapshot {
    if (!isDesktop) return this
    val position = positionMs.coerceAtLeast(0L).let { it - it % 1_000L }
    val buffered = bufferedPositionMs.coerceAtLeast(0L).let { it - it % 1_000L }
    return if (position == positionMs && buffered == bufferedPositionMs) {
        this
    } else {
        copy(positionMs = position, bufferedPositionMs = buffered)
    }
}

private fun Long.quantizedForRuntimeUi(): Long =
    if (!isDesktop) this else coerceAtLeast(0L).let { it - it % 1_000L }

@Composable
internal fun PlayerScreenRuntime.RenderPlayerRuntimeUi(
    partyPanelWidth: Dp,
    partyPanelInset: Dp,
    dockPartyPanel: Boolean,
) {
    val audioUnavailableHint = org.jetbrains.compose.resources.stringResource(
        nuvio.composeapp.generated.resources.Res.string.compose_player_audio_unavailable_hint,
    )
    val runtime = this
    val systemBackRegistration = args.onSystemBackHandlerChanged
    DisposableEffect(runtime, systemBackRegistration) {
        systemBackRegistration { runtime.requestBack() }
        onDispose { systemBackRegistration(null) }
    }
    val isInPip = rememberIsInPictureInPicture()
    // Derived, second-granularity snapshot (see quantizedForRuntimeUi): this
    // scope recomposes at most once per second during steady playback instead
    // of on every 250 ms engine tick. Scrub input is folded in the same way,
    // so a desktop scrub drag no longer recomposes the runtime UI per event;
    // the native controls render the precise scrub position themselves.
    val uiSnapshot by remember(runtime) {
        derivedStateOf { runtime.playbackSnapshot.quantizedForRuntimeUi() }
    }
    val displayedPositionMs by remember(runtime) {
        derivedStateOf {
            runtime.scrubbingPositionMs?.quantizedForRuntimeUi()
                ?: runtime.playbackSnapshot.positionMs.quantizedForRuntimeUi()
        }
    }
    val trackListPollGate = remember(runtime) { TrackListPollGate() }
    val seasonNumber = activeSeasonNumber
    val episodeNumber = activeEpisodeNumber
    val episodeTitle = activeEpisodeTitle
    val isEpisode = seasonNumber != null && episodeNumber != null

    LaunchedEffect(runtime.title, runtime.poster, seasonNumber, episodeNumber, episodeTitle, uiSnapshot.isPlaying, playerSettingsUiState.privateViewingEnabled) {
        val episodeLabel = if (isEpisode) {
            val base = "S${seasonNumber}E${episodeNumber}"
            if (!episodeTitle.isNullOrBlank()) "$base - $episodeTitle" else base
        } else {
            null
        }
        // Private viewing: Discord presence must not reveal what is playing.
        if (playerSettingsUiState.privateViewingEnabled) {
            AppPresenceState.publish(null)
            return@LaunchedEffect
        }
        AppPresenceState.publish(
            PresenceSnapshot.Player(
                title = runtime.title,
                episodeLabel = episodeLabel,
                posterUrl = runtime.poster,
                isPlaying = uiSnapshot.isPlaying,
                positionMs = uiSnapshot.positionMs,
                durationMs = uiSnapshot.durationMs,
                imdbId = activeSubmitIntroImdbId()
                    ?: (metaUiState.meta ?: playerMeta)?.imdbId?.takeIf { it.startsWith("tt") },
            ),
        )
    }

    val currentGestureFeedback = liveGestureFeedback ?: gestureFeedback
    val isP2pPlaybackActive = activeTorrentInfoHash != null
    val p2pConnecting = p2pStreamingState as? P2pStreamingState.Connecting
    val p2pStats = p2pStreamingState as? P2pStreamingState.Streaming
    val p2pPeerInfo = p2pStats?.let { stats ->
        org.jetbrains.compose.resources.stringResource(
            nuvio.composeapp.generated.resources.Res.string.player_torrent_peer_info,
            stats.seeds,
            stats.peers,
        )
    }
    val p2pDownloadSpeed = p2pStats?.let { formatP2pSpeed(it.downloadSpeed) }
    val p2pLoadingBytes = p2pStats?.let { maxOf(it.downloadedBytes, it.deliveredBytes) } ?: 0L
    val connectingPeerInfo = p2pConnecting?.let { state ->
        org.jetbrains.compose.resources.stringResource(
            nuvio.composeapp.generated.resources.Res.string.player_torrent_peer_info,
            state.seeds,
            state.peers,
        )
    }
    val p2pInitialLoadingMessage = when {
        !isP2pPlaybackActive || initialLoadCompleted -> null
        p2pConnecting != null -> {
            if (p2pSettingsUiState.hideTorrentStats) {
                p2pConnectingPhaseLabel(p2pConnecting.phase)
            } else {
                org.jetbrains.compose.resources.stringResource(
                    nuvio.composeapp.generated.resources.Res.string.player_torrent_connecting_status,
                    p2pConnectingPhaseLabel(p2pConnecting.phase),
                    connectingPeerInfo.orEmpty(),
                    formatP2pSpeed(p2pConnecting.downloadSpeed),
                )
            }
        }
        p2pStats != null -> {
            if (p2pSettingsUiState.hideTorrentStats) {
                null
            } else {
                org.jetbrains.compose.resources.stringResource(
                    nuvio.composeapp.generated.resources.Res.string.player_torrent_loading_status,
                    formatP2pMegabytes(p2pLoadingBytes),
                    p2pPeerInfo.orEmpty(),
                    p2pDownloadSpeed.orEmpty(),
                )
            }
        }
        else -> org.jetbrains.compose.resources.stringResource(
            nuvio.composeapp.generated.resources.Res.string.player_torrent_starting_engine,
        )
    }
    val bufferedAheadMs = (uiSnapshot.bufferedPositionMs - uiSnapshot.positionMs)
        .coerceAtLeast(0L)
    val p2pInitialLoadingProgress = when {
        !isP2pPlaybackActive || initialLoadCompleted || p2pStats == null -> null
        else -> p2pInitialLoadingProgress(
            bufferedAheadMs = bufferedAheadMs,
            downloadedBytes = p2pStats.downloadedBytes,
            deliveredBytes = p2pStats.deliveredBytes,
        )
    }
    val showP2pRebufferStats = isP2pPlaybackActive &&
        initialLoadCompleted &&
        uiSnapshot.isLoading &&
        p2pStats != null &&
        !p2pSettingsUiState.hideTorrentStats
    val p2pRebufferMessage = when {
        !showP2pRebufferStats -> null
        else -> {
            val bufferedSeconds = ((uiSnapshot.bufferedPositionMs - uiSnapshot.positionMs) / 1000L)
                .coerceAtLeast(0L)
            "${bufferedSeconds}s buffered · ${p2pPeerInfo.orEmpty()} · ${p2pDownloadSpeed.orEmpty()}"
        }
    }
    val p2pRebufferProgress = when {
        !showP2pRebufferStats -> null
        else -> {
            val bufferedSeconds = ((uiSnapshot.bufferedPositionMs - uiSnapshot.positionMs) / 1000f)
                .coerceAtLeast(0f)
            (bufferedSeconds / 10f).coerceIn(0f, 1f)
        }
    }
    // HLS quality: resolve variants in the background; playback starts on the
    // master playlist (mpv adapts) and only switches when a quality is picked,
    // or immediately under the performance-mode 1080p cap. Live TV is inspected
    // too (Enhanced parity): the chooser only appears when the master playlist
    // actually carries more than one variant (hasSelectableQualities), and
    // live playback never waits for the inspection — it starts on the master
    // playlist at the live edge and only reloads if a variant is picked.
    // Channel switches change activeSourceUrl, which resets the selection.
    LaunchedEffect(activeSourceUrl, activeSourceAudioUrl, activeTorrentInfoHash) {
        val resolvingSourceUrl = activeSourceUrl
        val resolvingLiveTv = isLiveTvPlayback
        selectedPlayerQualityId = null
        qualityPlaybackUrl = null
        val shouldInspectHls = activeTorrentInfoHash == null &&
            activeSourceAudioUrl == null &&
            resolvingSourceUrl.contains(".m3u8", ignoreCase = true)
        playerQualityState = PlayerQualitySelectionState(
            isLoading = shouldInspectHls,
            sourceUrl = resolvingSourceUrl,
        )
        if (!shouldInspectHls) return@LaunchedEffect
        val performanceCap = PerformanceSettingsRepository.isEnabled
        val resolved = runCatching {
            PlayerQualityResolver.resolve(
                sourceUrl = resolvingSourceUrl,
                requestHeaders = activeSourceHeaders,
                maxRecommendedHeight = if (performanceCap) 1080 else null,
            )
        }.getOrElse { error ->
            PlayerQualitySelectionState(
                sourceUrl = resolvingSourceUrl,
                errorMessage = error.message ?: "Unable to inspect HLS quality variants.",
            )
        }
        if (activeSourceUrl != resolvingSourceUrl) return@LaunchedEffect
        // Live TV has no "recommended" variant (Enhanced parity): Auto means
        // the adaptive master playlist, so the label must not claim a height,
        // and the performance cap must not force a variant reload at the live
        // edge seconds after the channel starts — locking a live stream to
        // one rendition also loses ABR resilience. The cap still shapes the
        // recommended variant for VOD; live users can pick a capped variant
        // explicitly from the chooser.
        playerQualityState = if (resolvingLiveTv) {
            resolved.copy(recommendedVariantId = null)
        } else {
            resolved
        }
        if (!resolvingLiveTv && performanceCap && resolved.hasSelectableQualities &&
            resolved.variants.any { it.sortHeight > 1080 }
        ) {
            selectPlayerQuality(null, forceVariant = true)
        }
    }
    val playerSurfaceSourceUrl = qualityPlaybackUrl
        ?: if (isP2pPlaybackActive) p2pResolvedSourceUrl else activeSourceUrl
    val initialPositionRequestKey = currentInitialPositionRequestKey()
    val currentPlayerSurfaceSource = playerSurfaceSourceUrl?.let { sourceUrl ->
        PlayerSurfaceSource(
            sourceUrl = sourceUrl,
            sourceAudioUrl = activeSourceAudioUrl,
            sourceHeaders = activeSourceHeaders,
            sourceResponseHeaders = activeSourceResponseHeaders,
            clearKeys = activeStream?.behaviorHints?.clearKeys,
            externalSubtitles = externalSubtitles,
            streamType = activeStreamType,
            initialPositionMs = activeInitialPositionMs.takeIf { it > 0L },
            initialProgressFraction = activeInitialProgressFraction,
            initialPositionRequestKey = initialPositionRequestKey,
        )
    }
    val renderPlayerSurface = shouldRenderPlayerSurface(
        hasCurrentSource = currentPlayerSurfaceSource != null,
        hasLifecycleController = playerLifecycleController != null,
        releaseInFlight = playerReleaseSurfaceRetention.inFlight,
        desktop = isDesktop,
    )
    val openingOverlayWanted = playerSettingsUiState.showLoadingOverlay &&
        !initialLoadCompleted &&
        errorMessage == null
    val openingNetworkSpeedText = rememberOpeningNetworkSpeedText(
        controller = playerController,
        enabled = openingOverlayWanted &&
            playerSettingsUiState.showPlayerLoadingStatus &&
            p2pInitialLoadingMessage == null,
    )
    val episodeText = if (seasonNumber != null && episodeNumber != null && !episodeTitle.isNullOrBlank()) {
        stringResource(
            Res.string.compose_player_episode_title_format,
            seasonNumber,
            episodeNumber,
            episodeTitle.orEmpty(),
        )
    } else {
        ""
    }
    val allFilterLabel = stringResource(Res.string.collections_tab_all)
    val playingLabel = stringResource(Res.string.compose_player_playing)
    // visibleAddonSubtitles is a filtering getter; evaluate it once per
    // recomposition (memoized on its inputs) and share it with every
    // builder instead of re-filtering per builder. Same for the selected
    // addon subtitle lookup.
    val visibleAddonSubs = remember(
        IdentityKey(addonSubtitles),
        IdentityKey(playerSettingsUiState),
        selectedAddonSubtitleId,
    ) { visibleAddonSubtitles }
    val selectedAddonSub = remember(
        IdentityKey(addonSubtitles),
        IdentityKey(visibleAddonSubs),
        selectedAddonSubtitleId,
    ) {
        selectedAddonSubtitleId?.let { selectedId ->
            addonSubtitles.findSelectedAddon(selectedId)
                ?: visibleAddonSubs.findSelectedAddon(selectedId)
        }
    }
    // The builders below are memoized on their real inputs (see
    // PlayerBuilderMemo): steady playback recomposes this scope 1x/s for
    // the quantized position, but the lists are rebuilt only when the
    // streams/episodes/subtitles they derive from actually change.
    val sourceFilters = buildPlayerControlFilters(
        allLabel = allFilterLabel,
        selectedFilter = null,
    )
    val sourceItems = buildPlayerControlSourceItems()
    val episodeItems = buildPlayerControlEpisodeItems()
    val episodeSeasons = buildPlayerControlSeasonItems(episodeItems)
    val episodeStreamFilters = buildPlayerControlEpisodeStreamFilters(
        allLabel = allFilterLabel,
        selectedFilter = null,
    )
    val episodeStreamItems = buildPlayerControlEpisodeStreamItems()
    val playerControlAddonSubtitles = buildPlayerControlAddonSubtitleItems(visibleAddonSubs)
    val playerControlSubtitleSelection = buildPlayerControlSubtitleSelection(
        visibleAddonSubs = visibleAddonSubs,
        selectedAddon = selectedAddonSub,
    )
    val playerControlAutoSyncCues = buildPlayerControlSubtitleCueItems()
    val themeColors = MaterialTheme.nuvio.colors
    val selectedEpisodeLabel = episodeStreamsPanelState.selectedEpisode?.let { selected ->
        val selectedCode = selected.playerControlsEpisodeCode()
        buildString {
            append(selectedCode)
            if (selected.title.isNotBlank()) {
                if (isNotEmpty()) append(" • ")
                append(selected.title)
            }
        }
    }.orEmpty()
    // Do not gate on skipIntervalDismissed here: it is sent separately as
    // skipPromptDismissed and the native overlay reshows a dismissed prompt
    // while controls are visible, matching the Compose prompt. Baking it in
    // would hide the prompt (and blank its label/times) for the whole segment.
    val nativeSkipInterval = activeSkipInterval.takeIf {
        initialLoadCompleted && !pausedOverlayVisible
    }
    val nativeSkipAction = nativeSkipInterval?.internalSkipAction(skipIntervals, uiSnapshot.durationMs)
    val nextEpisodeForControls = nextEpisodeInfo.takeIf { 
        isSeries && (showNextEpisodeCard || nextEpisodeAutoPlaySearching || nextEpisodeAutoPlayCountdown != null ||
            stillWatchingCountdown != null)
    }
    // The native overlay derives card visibility from items + stage +
    // dismissed + controls visibility, so eligibility is enforced here:
    // no items while the setting is off or controls are locked.
    // The candidates getter filters/sorts on every read; memoize it so the
    // per-second recomposition reuses the same list instance.
    val recommendationCandidates = remember(
        IdentityKey(playerMoreLikeThis),
        IdentityKey(playerMeta),
        IdentityKey(watchedUiState),
        parentMetaId,
        movieRecommendationsLoadedForMetaId,
    ) { movieRecommendationCandidates }
    val movieRecommendationsForControls =
        if (isMoviePlayback && args.onOpenMetaDetails != null &&
            playerSettingsUiState.movieRecommendationsEnabled &&
            !playerSettingsUiState.privateViewingEnabled && !playerControlsLocked
        ) {
            recommendationCandidates
        } else {
            emptyList()
        }
    val nextEpisodeStatus = when {
        nextEpisodeForControls == null -> ""
        stillWatchingCountdown != null ->
            stringResource(Res.string.player_still_watching_countdown, stillWatchingCountdown ?: 0)
        !nextEpisodeForControls.hasAired && !nextEpisodeForControls.unairedMessage.isNullOrBlank() ->
            nextEpisodeForControls.unairedMessage.orEmpty()
        nextEpisodeAutoPlaySearching -> stringResource(Res.string.player_next_episode_finding_source)
        !nextEpisodeAutoPlaySourceName.isNullOrBlank() && nextEpisodeAutoPlayCountdown != null ->
            stringResource(
                Res.string.player_next_episode_playing_via_countdown,
                nextEpisodeAutoPlaySourceName.orEmpty(),
                nextEpisodeAutoPlayCountdown ?: 0,
            )
        else -> ""
    }
    val partyControls = if (isDesktop) rememberPartyControlsState() else PlayerControlPartyState()
    val playerBadges = if (isDesktop) rememberPlayerBadges() else emptyList()
    val installedSubtitleFonts = remember(showSubtitleModal, subtitleFontsRevision) { if (isDesktop) SubtitleFonts.installed() else emptyList() }
    if (isDesktop) {
        val importSubtitleFont = rememberSubtitleFontImporter { result ->
            subtitleFontImportFailed = result.isFailure
            result.getOrNull()?.let {
                subtitleFontsRevision++
                updateActiveSubtitleStyle { style -> style.copy(appearance = style.appearance.copy(fontId = it.id)) }
            }
        }
        LaunchedEffect(subtitleFontImportToken) {
            if (subtitleFontImportToken > 0) importSubtitleFont()
        }
    }
    val resourceEnvironment = rememberResourceEnvironment()
    val subtitleFontItemsMemo = remember { PlayerBuilderMemo() }
    val subtitleFontItems = subtitleFontItemsMemo.cached<List<PlayerControlSubtitleFont>>(
        IdentityKey(installedSubtitleFonts),
        resourceEnvironment,
    ) ?: (BuiltInSubtitleFonts.map {
        PlayerControlSubtitleFont(it, subtitleFontLabel(it, installedSubtitleFonts))
    } + installedSubtitleFonts.map { PlayerControlSubtitleFont(it.id, it.name) }).also { items ->
        subtitleFontItemsMemo.store(
            items,
            IdentityKey(installedSubtitleFonts),
            resourceEnvironment,
        )
    }
    val streamInfoSections = if (isDesktop) {
        rememberStreamInfoSections(
            addonName = activeProviderName,
            addonLogo = activeAddonLogo,
            streamName = activeStreamTitle,
            streamDescription = activeStreamSubtitle,
            playbackEngine = playerController?.playbackEngine,
            serverPlayback = serverPlaybackSummary(),
            mediaInfo = streamMediaInfo,
            audioTrack = audioTracks.firstOrNull { it.index == selectedAudioIndex },
            subtitleTrack = subtitleTracks.firstOrNull { it.index == selectedSubtitleIndex }.takeIf { !useCustomSubtitles },
            addonSubtitle = selectedAddonSub.takeIf { useCustomSubtitles },
        )
    } else emptyList()
    val controlChaptersMemo = remember { PlayerBuilderMemo() }
    val controlChapters = controlChaptersMemo.cached<List<PlayerControlChapter>>(
        IdentityKey(chapters),
        resourceEnvironment,
    ) ?: chapters.mapIndexed { index, chapter ->
        PlayerControlChapter(
            startMs = chapter.startMs,
            title = chapter.title ?: stringResource(Res.string.compose_player_chapter_number, index + 1),
        )
    }.also { items ->
        controlChaptersMemo.store(items, IdentityKey(chapters), resourceEnvironment)
    }
    val controlDiscTitlesMemo = remember { PlayerBuilderMemo() }
    val controlDiscTitles = controlDiscTitlesMemo.cached<List<PlayerControlDiscTitleItem>>(
        IdentityKey(playbackSnapshot.discTitles),
        playbackSnapshot.activeDiscTitleIndex,
        resourceEnvironment,
    ) ?: playbackSnapshot.discTitles.mapIndexed { index, title ->
        val kind = stringResource(
            if (title.isFeature) Res.string.player_disc_title_feature else Res.string.player_disc_title_extra,
            formatPlaybackTime(title.durationMs),
        )
        val clips = title.clipCount.takeIf { it > 0 }?.let { count ->
            stringResource(
                if (count == 1) Res.string.player_disc_title_clip else Res.string.player_disc_title_clips,
                count,
            )
        }
        val titleChapters = title.chapterCount.takeIf { it > 0 }?.let { count ->
            stringResource(
                if (count == 1) Res.string.player_disc_title_chapter else Res.string.player_disc_title_chapters,
                count,
            )
        }
        val audio = title.audioLanguages.takeIf { it.isNotEmpty() }?.let {
            stringResource(Res.string.player_disc_title_audio, it.joinToString(", ") { lang -> lang.uppercase() })
        }
        val subtitles = title.subtitleLanguages.takeIf { it.isNotEmpty() }?.let {
            stringResource(Res.string.player_disc_title_subtitles, it.joinToString(", ") { lang -> lang.uppercase() })
        }
        PlayerControlDiscTitleItem(
            name = title.name.substringBeforeLast('.'),
            detail = listOfNotNull(kind, clips, titleChapters, title.playlistName, audio, subtitles)
                .joinToString(" · "),
            isCurrent = index == playbackSnapshot.activeDiscTitleIndex,
        )
    }.also { items ->
        controlDiscTitlesMemo.store(
            items,
            IdentityKey(playbackSnapshot.discTitles),
            playbackSnapshot.activeDiscTitleIndex,
            resourceEnvironment,
        )
    }
    val qualityItems = remember(
        IdentityKey(playerQualityState),
        selectedPlayerQualityId,
    ) {
        if (playerQualityState.hasSelectableQualities) {
            listOf(
                PlayerControlQualityItem(
                    id = PlayerQualityAutoId,
                    label = playerQualityState.labelFor(null)?.let { "Auto ($it)" } ?: "Auto",
                    detail = "Recommended compatible quality",
                    isSelected = selectedPlayerQualityId == null,
                ),
            ) + playerQualityState.variants.map { variant ->
                PlayerControlQualityItem(
                    id = variant.id,
                    label = variant.qualityName,
                    detail = variant.displayLabel.removePrefix(variant.qualityName).trimStart(' ', '·'),
                    isSelected = selectedPlayerQualityId == variant.id,
                )
            }
        } else {
            emptyList()
        }
    }
    val performanceModeEnabled = PerformanceSettingsRepository.isEnabled
    val movieRecommendationItems = remember(
        IdentityKey(movieRecommendationsForControls),
        performanceModeEnabled,
    ) {
        movieRecommendationsForControls.map { preview ->
            PlayerControlRecommendationItem(
                id = preview.id,
                type = preview.type,
                title = preview.name,
                poster = cappedRecommendationPosterUrl(
                    preview.poster ?: preview.banner,
                    performanceEnabled = performanceModeEnabled,
                ).orEmpty(),
            )
        }
    }
    // Seek thumbnails for the native overlay: same opt-in/perf/VOD/private
    // gating as the Compose timeline. Hover arrives from controls.js as
    // seekThumbnailHover; scrubbing reuses scrubbingPositionMs. Only the
    // frame (bucket position + data URL) goes into the controls state, so
    // pointer moves do not push state — the overlay positions the card
    // locally and hides frames further than 20s from the pointer.
    val seekThumbnailPerformanceMode by PerformanceSettingsRepository.effectiveEnabled.collectAsState()
    val seekThumbnailsForOverlay = rememberSeekThumbnailController(
        url = activeSourceUrl.takeUnless { isLiveTvPlayback },
        headers = activeSourceHeaders,
        persistToDisk = !playerSettingsUiState.privateViewingEnabled,
        enabled = isDesktop && playerSettingsUiState.seekThumbnailsEnabled &&
            !seekThumbnailPerformanceMode && !playerControlsLocked,
    )
    val seekThumbnailTargetMs = scrubbingPositionMs ?: seekThumbnailHoverMs
    LaunchedEffect(seekThumbnailsForOverlay, seekThumbnailTargetMs, uiSnapshot.durationMs) {
        val target = seekThumbnailTargetMs
        if (seekThumbnailsForOverlay == null || target == null) {
            seekThumbnailsForOverlay?.endHover()
        } else {
            seekThumbnailsForOverlay.request(target, uiSnapshot.durationMs)
        }
    }
    val playerControlsState = PlayerControlsState(
        header = PlayerControlsHeaderState(
            title = title,
            episodeText = episodeText,
            streamTitle = activeStreamTitle,
            providerName = activeProviderName,
            pauseOverlayEnabled = playerSettingsUiState.pauseOverlayEnabled && stillWatchingCountdown == null,
            pauseOverlayWatchingLabel = stringResource(Res.string.compose_player_youre_watching),
            pauseOverlayLogo = logo,
            pauseOverlayEpisodeInfo = if (seasonNumber != null && episodeNumber != null) {
                stringResource(Res.string.compose_player_episode_code_full, seasonNumber, episodeNumber)
            } else {
                activeProviderName
            },
            pauseOverlayEpisodeTitle = activeEpisodeTitle.orEmpty(),
            pauseOverlayDescription = (activePauseDescription ?: activeStreamSubtitle).orEmpty(),
            resizeModeLabel = stringResource(resizeMode.labelRes),
            playbackSpeedLabel = formatPlaybackSpeedLabel(uiSnapshot.playbackSpeed),
            holdToSpeedEnabled = playerSettingsUiState.holdToSpeedEnabled && !partyControls.synced,
            holdToSpeedValue = playerSettingsUiState.holdToSpeedValue,
            skipBackwardSeconds = playerSettingsUiState.skipBackwardSeconds,
            skipForwardSeconds = playerSettingsUiState.skipForwardSeconds,
        ),
        chrome = PlayerControlsChromeState(
            subtitlesLabel = stringResource(Res.string.compose_player_subs),
            audioLabel = stringResource(Res.string.compose_player_audio),
            sourcesLabel = stringResource(Res.string.compose_player_sources),
            liveChannelsLabel = stringResource(Res.string.compose_player_channels),
            episodesLabel = stringResource(Res.string.compose_player_episodes),
            externalPlayerLabel = stringResource(Res.string.streams_open_external_player),
            playLabel = stringResource(Res.string.detail_btn_play),
            pauseLabel = stringResource(Res.string.compose_action_pause),
            closeLabel = stringResource(Res.string.compose_player_close),
            mutedLabel = stringResource(Res.string.compose_player_muted),
            muteLabel = stringResource(Res.string.compose_player_mute),
            unmuteLabel = stringResource(Res.string.compose_player_unmute),
            showRemainingTimeLabel = stringResource(Res.string.compose_player_show_remaining_time),
            showElapsedTimeLabel = stringResource(Res.string.compose_player_show_elapsed_time),
            volumeLevelLabelFormat = stringResource(Res.string.compose_player_volume_level, "%s"),
            lockLabel = stringResource(Res.string.compose_player_lock_controls),
            unlockLabel = stringResource(Res.string.compose_player_unlock_controls),
            submitIntroLabel = stringResource(Res.string.submit_intro_action),
            videoSettingsLabel = stringResource(Res.string.player_action_video_settings),
            customizeButtonsLabel = stringResource(Res.string.settings_playback_toolbar_layout),
            tapToUnlockLabel = stringResource(Res.string.compose_player_tap_to_unlock),
            // Empty label hides the button in controls.js; never offer PiP on
            // hosts where the toggle is a no-op (Linux desktop).
            pipLabel = if (playerSettingsUiState.miniPlayerEnabled && manualPictureInPictureSupported) {
                stringResource(Res.string.compose_player_picture_in_picture)
            } else {
                ""
            },
            // Android Chromecast only; desktop/iOS snapshots never set these.
            castAvailable = playbackSnapshot.castAvailable || playbackSnapshot.castDeviceName != null,
            castDeviceName = playbackSnapshot.castDeviceName,
            castLabel = stringResource(Res.string.player_cast),
            isLiveTv = isLiveTvPlayback,
            pipPlaceholderTitle = stringResource(Res.string.compose_player_pip_placeholder_title),
            pipRestoreLabel = stringResource(Res.string.compose_player_pip_restore),
            pipWindowTitle = stringResource(Res.string.compose_player_pip_window_title),
            playbackErrorTitle = stringResource(Res.string.compose_player_playback_error),
            playbackErrorMessage = errorMessage.orEmpty(),
            playbackErrorActionLabel = stringResource(Res.string.compose_player_go_back),
        ),
        menus = PlayerControlsMenuLabelState(
            sourcesPanelTitle = stringResource(Res.string.compose_player_panel_sources),
            episodesPanelTitle = stringResource(Res.string.compose_player_panel_episodes),
            streamsPanelTitle = stringResource(Res.string.compose_player_panel_streams),
            allFilterLabel = allFilterLabel,
            reloadLabel = stringResource(Res.string.compose_action_reload),
            backLabel = stringResource(Res.string.action_back),
            panelCloseLabel = stringResource(Res.string.action_close),
            cancelLabel = stringResource(Res.string.action_cancel),
            playingLabel = playingLabel,
            noStreamsLabel = stringResource(Res.string.compose_player_no_streams_found),
            noEpisodesLabel = stringResource(Res.string.compose_player_no_episodes_available),
            submitIntroPanelTitle = stringResource(Res.string.submit_intro_title),
            submitIntroSegmentTypeLabel = stringResource(Res.string.submit_intro_segment_type_label),
            submitIntroSegmentIntroLabel = stringResource(Res.string.submit_intro_segment_intro),
            submitIntroSegmentRecapLabel = stringResource(Res.string.submit_intro_segment_recap),
            submitIntroSegmentOutroLabel = stringResource(Res.string.submit_intro_segment_outro),
            submitIntroStartTimeLabel = stringResource(Res.string.submit_intro_start_time_label),
            submitIntroEndTimeLabel = stringResource(Res.string.submit_intro_end_time_label),
            submitIntroCaptureLabel = stringResource(Res.string.submit_intro_capture_button),
            submitIntroSubmitLabel = stringResource(Res.string.submit_intro_button_submit),
            p2pConsentTitle = stringResource(Res.string.p2p_consent_title),
            p2pConsentBody = stringResource(Res.string.p2p_consent_body),
            p2pConsentEnableLabel = stringResource(Res.string.p2p_consent_enable),
            p2pConsentCancelLabel = stringResource(Res.string.p2p_consent_cancel),
            speedPanelTitle = stringResource(Res.string.compose_player_speed),
            audioTracksPanelTitle = stringResource(Res.string.compose_player_audio_tracks),
            noAudioTracksLabel = stringResource(Res.string.compose_player_no_audio_tracks_available),
            subtitlesPanelTitle = stringResource(Res.string.compose_player_subtitles),
            subtitleLanguagesLabel = stringResource(Res.string.compose_player_languages),
            subtitleBuiltInTabLabel = stringResource(Res.string.compose_player_built_in),
            subtitleAddonsTabLabel = stringResource(Res.string.addon_title),
            subtitleStyleTabLabel = stringResource(Res.string.compose_player_style),
            customSubtitleStyleLabel = stringResource(Res.string.subtitle_customize_ass),
            forcedLabel = stringResource(Res.string.settings_playback_option_forced),
            noneLabel = stringResource(Res.string.compose_player_none),
            noSubtitlesLabel = stringResource(Res.string.compose_player_no_subtitles_found),
            subtitleDelayLabel = stringResource(Res.string.compose_player_subtitle_delay),
        ),
        subtitleAudio = PlayerControlsSubtitleAudioState(
            resetLabel = stringResource(Res.string.compose_player_reset),
            autoSyncLabel = stringResource(Res.string.compose_player_auto_sync),
            reloadSmallLabel = stringResource(Res.string.compose_player_reload),
            captureLineLabel = stringResource(Res.string.compose_player_capture_line),
            selectAddonSubtitleFirstLabel = stringResource(Res.string.compose_player_select_addon_subtitle_first),
            loadingSubtitleLinesLabel = stringResource(Res.string.compose_player_loading_lines),
            fontSizeLabel = stringResource(Res.string.compose_player_font_size),
            outlineLabel = stringResource(Res.string.compose_player_outline),
            boldLabel = stringResource(Res.string.compose_player_bold),
            bottomOffsetLabel = stringResource(Res.string.compose_player_bottom_offset),
            colorLabel = stringResource(Res.string.compose_player_color),
            textOpacityLabel = stringResource(Res.string.compose_player_text_opacity),
            outlineColorLabel = stringResource(Res.string.compose_player_outline_color),
            fontLabel = stringResource(Res.string.subtitle_font),
            backgroundColorLabel = stringResource(Res.string.settings_playback_subtitle_background_color),
            backgroundOpacityLabel = stringResource(Res.string.subtitle_background_opacity),
            fontImportLabel = stringResource(Res.string.subtitle_font_import),
            fontImportHint = stringResource(Res.string.subtitle_font_import_hint),
            fontImportError = stringResource(Res.string.subtitle_font_import_error),
            doneLabel = stringResource(Res.string.action_done),
            fontRemoveLabel = stringResource(Res.string.subtitle_font_remove, "{name}"),
            subtitleFontImportFailed = subtitleFontImportFailed,
            shadowLabel = stringResource(Res.string.subtitle_shadow),
            shadowOpacityLabel = stringResource(Res.string.subtitle_shadow_opacity),
            shadowSizeLabel = stringResource(Res.string.subtitle_shadow_size),
            outlineBlurLabel = stringResource(Res.string.subtitle_outline_blur),
            backgroundPerLineLabel = stringResource(Res.string.subtitle_background_per_line),
            audioAmplificationLabel = stringResource(Res.string.compose_player_audio_amplification),
            showAudioAmplification = playerController?.supportsAudioAmplification == true,
            audioAmplificationDb = audioAmplificationDb,
            nightModeLabel = stringResource(Res.string.settings_playback_night_mode),
            showNightMode = playerController?.supportsNightMode == true,
            audioDelayLabel = stringResource(Res.string.compose_player_audio_delay),
            showAudioDelay = playerController?.supportsAudioDelay == true,
            audioDelayMs = audioDelayMs,
            centerMixLabel = stringResource(Res.string.compose_player_center_mix),
            showCenterMix = playerController?.isCenterMixActive() == true,
            centerMixLevelDb = centerMixLevelDb,
            nightModeValueLabel = when (playerSettingsUiState.nightMode) {
                NightMode.OFF -> stringResource(Res.string.settings_playback_night_mode_off)
                NightMode.LIGHT -> stringResource(Res.string.settings_playback_night_mode_light)
                NightMode.MEDIUM -> stringResource(Res.string.settings_playback_night_mode_medium)
                NightMode.STRONG -> stringResource(Res.string.settings_playback_night_mode_strong)
            },
            subtitleFonts = if (isDesktop) subtitleFontItems else emptyList(),
            noSubtitleLinesFoundLabel = stringResource(Res.string.compose_player_no_subtitle_lines_found),
            resetDefaultsLabel = stringResource(Res.string.subtitle_reset_appearance),
            onLabel = stringResource(Res.string.compose_action_on),
            offLabel = stringResource(Res.string.compose_action_off),
            syncByEarLabel = stringResource(Res.string.compose_player_sync_by_ear),
            syncByEarHint = stringResource(Res.string.compose_player_sync_by_ear_hint),
            syncByEarHeardLabel = stringResource(Res.string.compose_player_sync_by_ear_heard),
            syncByEarSawLabel = stringResource(Res.string.compose_player_sync_by_ear_saw),
            syncByEarHeardCaptured = subtitleSyncHeardPositionMs != null,
            syncByEarSawCaptured = subtitleSyncSawPositionMs != null,
        ),
        theme = PlayerControlsThemeState(
            themeAccentColor = themeColors.accent.toCssColorString(),
            themeAccentGradientColors = MaterialTheme.themePalette.accentGradient
                .takeIf { it.size > 1 }
                .orEmpty()
                .map { it.toCssColorString() },
            themeAccentStrongColor = themeColors.accentStrong.toCssColorString(),
            themeOnAccentColor = themeColors.onAccent.toCssColorString(),
            themeFocusColor = themeColors.focusRing.toCssColorString(),
            themeSelectedSurfaceColor = themeColors.accent.copy(alpha = 0.24f).toCssColorString(),
            themeSelectedSurfaceHoverColor = themeColors.accent.copy(alpha = 0.34f).toCssColorString(),
            themeSelectedRingColor = themeColors.accent.copy(alpha = 0.35f).toCssColorString(),
            themeTimelineFillColor = themeColors.playerTimelineFill.toCssColorString(),
            themeTimelineTrackColor = themeColors.playerTimelineTrack.toCssColorString(),
            themeBufferingColor = themeColors.playerBuffering.toCssColorString(),
            themeBufferingTrackColor = themeColors.playerBuffering.copy(alpha = 0.35f).toCssColorString(),
            themeControlForegroundColor = themeColors.playerControlsForeground.toCssColorString(),
            themeSurfaceElevatedColor = themeColors.surfaceElevated.toCssColorString(),
            themeSurfaceCardColor = themeColors.surfaceCard.toCssColorString(),
            themeSurfacePopoverColor = themeColors.surfacePopover.toCssColorString(),
            themeTextPrimaryColor = themeColors.textPrimary.toCssColorString(),
            themeTextSecondaryColor = themeColors.textSecondary.toCssColorString(),
            themeTextMutedColor = themeColors.textMuted.toCssColorString(),
            themeBorderDefaultColor = themeColors.borderDefault.toCssColorString(),
            themeDangerColor = themeColors.danger.toCssColorString(),
        ),
        playback = PlayerControlsPlaybackState(
            isPlaying = uiSnapshot.isPlaying,
            isLoading = uiSnapshot.isLoading,
            isLocked = playerControlsLocked,
            lockedOverlayVisible = lockedOverlayVisible,
            controlsVisible = controlsVisible && !playerControlsLocked,
            parentalWarnings = parentalWarnings,
            showParentalGuide = showParentalGuide,
            showSubmitIntro = isSeries &&
                playerSettingsUiState.introSubmitEnabled &&
                playerSettingsUiState.introDbApiKey.isNotBlank() &&
                !activeSubmitIntroImdbId().isNullOrBlank(),
            // Desktop: the video-settings button opens the in-player Anime4K
            // panel (its only desktop video enhancement); iOS keeps its modal.
            showVideoSettings = isIos || isDesktop,
            showSources = activeVideoId != null && !isLiveTvPlayback,
            showEpisodes = isSeries,
            showExternalPlayer = if (isDesktop) canOpenExternalPlayer() else args.onOpenInExternalPlayer != null,
            showOpeningOverlay = openingOverlayWanted,
            openingArtwork = background ?: poster,
            openingLogo = logo,
            openingTitle = title,
            openingMessage = if (playerSettingsUiState.showPlayerLoadingStatus) {
                p2pInitialLoadingMessage ?: playerLoadingStatusMessage(
                    showStatus = true,
                    controllerReady = playerController != null,
                    snapshot = uiSnapshot,
                )
            } else null,
            openingProgress = p2pInitialLoadingProgress,
            openingNetworkSpeed = openingNetworkSpeedText,
            titleLogo = if (playerSettingsUiState.showPlayerTitleLogo) logo?.takeIf(String::isNotBlank) else null,
            playerControlGlassEnabled = playerSettingsUiState.playerControlGlassEnabled,
            showSkipButtons = playerSettingsUiState.showSkipButtons,
            toolbarLayout = playerSettingsUiState.toolbarLayout,
            legacyTopButtons = playerSettingsUiState.legacyTopButtons,
            legacyBottomButtons = playerSettingsUiState.legacyBottomButtons,
            showEndTime = playerSettingsUiState.showEndTime,
            endsAtLabelFormat = stringResource(Res.string.compose_player_ends_at, "{time}"),
            bufferingLabel = stringResource(Res.string.player_loading_buffering),
            skipPromptVisible = nativeSkipInterval != null && !playerControlsLocked,
            skipPromptLabel = if (nativeSkipAction?.skipsToPostCredits == true) {
                stringResource(Res.string.player_skip_to_post_credits)
            } else {
                skipPromptLabel(nativeSkipInterval?.type)
            },
            skipPromptStartMs = ((nativeSkipInterval?.startTime ?: 0.0) * 1000).toLong().coerceAtLeast(0L),
            skipPromptEndMs = nativeSkipAction?.targetMs?.coerceAtLeast(0L) ?: 0L,
            skipPromptDismissed = skipIntervalDismissed,
            nextEpisodeVisible = nextEpisodeForControls != null && (!playerControlsLocked || stillWatchingCountdown != null),
            nextEpisodeHeaderLabel = if (stillWatchingCountdown != null) {
                stringResource(Res.string.player_still_watching_title)
            } else {
                stringResource(Res.string.player_next_episode)
            },
            nextEpisodeTitle = nextEpisodeForControls?.let {
                stringResource(
                    Res.string.compose_player_episode_title_format,
                    it.season,
                    it.episode,
                    it.title,
                )
            }.orEmpty(),
            nextEpisodeThumbnail = nextEpisodeForControls?.thumbnail.orEmpty(),
            nextEpisodeThumbnailBlurred = metaScreenSettingsUiState.blurUnwatchedEpisodes && nextEpisodeInfo?.isWatched == false,
            seekThumbnailsEnabled = seekThumbnailsForOverlay != null,
            seekThumbnailImage = seekThumbnailsForOverlay?.frame?.dataUrl.orEmpty(),
            seekThumbnailPositionMs = seekThumbnailsForOverlay?.frame?.positionMs ?: -1L,
            nextEpisodeStatus = nextEpisodeStatus,
            nextEpisodeActionLabel = if (nextEpisodeForControls?.hasAired == true) {
                stringResource(Res.string.detail_btn_play)
            } else {
                stringResource(Res.string.player_next_episode_unaired)
            },
            nextEpisodePlayable = nextEpisodeInfo?.hasAired == true,
            nextEpisodeExitLabel = if (stillWatchingCountdown != null) {
                stringResource(Res.string.player_still_watching_exit)
            } else {
                ""
            },
            // Eligibility, not final visibility: the overlay additionally applies
            // dismissed/controls-visible and the 10s auto-hide (see PlayerEngine).
            movieRecommendationsVisible = movieRecommendationStage > 0 &&
                movieRecommendationsForControls.isNotEmpty(),
            movieRecommendationStage = movieRecommendationStage,
            movieRecommendationsDismissed = movieRecommendationStage > 0 &&
                !showMovieRecommendationCard,
            movieRecommendationsHeaderLabel = stringResource(Res.string.details_more_like_this),
            movieRecommendationItems = movieRecommendationItems,
        ),
        panels = PlayerControlsPanelState(
            chapters = controlChapters,
            chapterTitleEnabled = playerSettingsUiState.chapterTitleEnabled,
            chaptersLabel = stringResource(Res.string.compose_player_chapters),
            chaptersPanelTitle = stringResource(Res.string.compose_player_panel_chapters, chapters.size),
            chapterRemainingTemplate = stringResource(Res.string.compose_player_chapter_remaining, "{time}"),
            discTitles = controlDiscTitles,
            discTitlesLabel = stringResource(Res.string.player_disc_titles),
            discTitlesPanelTitle = stringResource(
                Res.string.player_disc_titles_count,
                playbackSnapshot.discTitles.size,
            ),
            autoSyncedLabel = stringResource(Res.string.autosync_label_synced),
            subtitleSyncState = playerControlSubtitleSelection.syncState,
            subtitleSyncStateLabel = playerControlSubtitleSelection.syncStateLabel,
            subtitleSyncStatusTitle = stringResource(Res.string.autosync_status_title),
            streamInfoLabel = stringResource(Res.string.cd_stream_info),
            streamInfoSections = streamInfoSections,
            qualityLabel = playerQualityState.labelFor(selectedPlayerQualityId, forButton = true)
                ?: stringResource(Res.string.player_toolbar_button_quality),
            qualityPanelTitle = stringResource(Res.string.player_toolbar_button_quality),
            showQuality = playerQualityState.hasSelectableQualities,
            qualityItems = qualityItems,
            durationMs = uiSnapshot.durationMs,
            positionMs = displayedPositionMs,
            bufferedPositionMs = uiSnapshot.bufferedPositionMs.coerceAtLeast(0L),
            sourceIsLoading = sourceStreamsState.isAnyLoading,
            sourceFilters = sourceFilters,
            sourceItems = sourceItems,
            episodeItems = episodeItems,
            episodeSeasons = episodeSeasons,
            episodeStreamsVisible = episodeStreamsPanelState.showStreams,
            episodeStreamsIsLoading = episodeStreamsRepoState.isAnyLoading,
            selectedEpisodeLabel = selectedEpisodeLabel,
            episodeStreamFilters = episodeStreamFilters,
            episodeStreamItems = episodeStreamItems,
            blurUnwatchedEpisodes = metaScreenSettingsUiState.blurUnwatchedEpisodes,
            submitIntroSegmentType = submitIntroSegmentType,
            submitIntroContentKey = activeSubmitIntroContentKey(),
            submitIntroStartTime = submitIntroStartTimeStr,
            submitIntroEndTime = submitIntroEndTimeStr,
            isSubmitIntroSubmitting = isSubmitIntroSubmitting,
            submitIntroStatusMessage = submitIntroStatusMessage.orEmpty(),
            showP2pConsent = playerControlsPendingP2pSwitch != null,
            subtitleActiveTab = activeSubtitleTab.name,
            subtitleLanguageItems = playerControlSubtitleSelection.languages,
            subtitleOptionItems = playerControlSubtitleSelection.options,
            selectedSubtitleLanguageKey = playerControlSubtitleSelection.selectedLanguageKey,
            selectedSubtitleOptionId = playerControlSubtitleSelection.selectedOptionId,
            addonSubtitleItems = playerControlAddonSubtitles,
            isLoadingAddonSubtitles = isLoadingAddonSubtitles,
            selectedAddonSubtitleId = selectedAddonSubtitleId.orEmpty(),
            useCustomSubtitles = useCustomSubtitles,
            showCustomSubtitleStyleToggle = isAssSubtitleStyleActive && playerController?.supportsAssStyleCustomization == true,
            customSubtitleStylingEnabled = activeSubtitleStyle.appearance.customizeAss,
            subtitleStyle = activeSubtitleStyle,
            subtitleDelayMs = subtitleDelayMs,
            hasSelectedAddonSubtitle = selectedAddonSub != null,
            subtitleAutoSyncCapturedPositionMs = subtitleAutoSyncState.capturedPositionMs ?: -1L,
            subtitleAutoSyncCues = playerControlAutoSyncCues,
            subtitleAutoSyncIsLoading = subtitleAutoSyncState.isLoading,
            subtitleAutoSyncErrorMessage = subtitleAutoSyncState.errorMessage.orEmpty(),
            closeModalsToken = playerControlsCloseModalsToken,
            submitIntroSuccessToken = playerControlsSubmitIntroSuccessToken,
            notificationMessage = playerNotificationMessage,
            notificationToken = playerNotificationToken,
            party = partyControls,
            badges = playerBadges,
        ),
    )
    val gestureCallbacks = rememberSurfaceGestureCallbacks()
    val onPinchZoom = rememberUpdatedState<(Float) -> Unit> { factor -> pinchVideoZoom(factor) }
    val releaseZoomKey = videoZoomReleaseKey()
    LaunchedEffect(releaseZoomKey) {
        restoreVideoZoomForRelease()
    }
    LaunchedEffect(playerController) {
        if (videoZoom != 1f) playerController?.setVideoZoom(videoZoom)
    }
    val fold = LocalFold.current?.takeIf { !isInPip }
    val videoModifier = if (fold != null) Modifier.fillMaxWidth().height(fold.top) else Modifier.fillMaxSize()
    val panelModifier = if (fold != null) Modifier.fillMaxSize().padding(top = fold.bottom) else Modifier.fillMaxSize()
    // Desktop keeps tap gestures off (native controls own clicks) but enables the drag/pinch
    // surface gestures for touch pointers only, e.g. a Surface touchscreen.
    val playbackGesturesEnabled = !isInPip && initialLoadCompleted && errorMessage == null
    val enableSurfaceGestures = !isInPip

    BindAutoSyncRuntimeEffects() // AutoSync hook

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(end = partyPanelInset)
            .clipToBounds()
            .onSizeChanged { layoutSize = it }
            .then(
                if (enableSurfaceGestures) {
                    Modifier
                        .then(
                            if (!isDesktop) {
                                Modifier.playerSurfaceTapGestures(
                                    layoutSize = layoutSize,
                                    playbackGesturesEnabled = playbackGesturesEnabled,
                                    playerControlsLockedState = gestureCallbacks.playerControlsLocked,
                                    onSurfaceTap = gestureCallbacks.onSurfaceTap,
                                    onSurfaceDoubleTap = gestureCallbacks.onSurfaceDoubleTap,
                                    activateHoldToSpeedState = gestureCallbacks.activateHoldToSpeed,
                                    deactivateHoldToSpeedState = gestureCallbacks.deactivateHoldToSpeed,
                                    revealLockedOverlayState = gestureCallbacks.revealLockedOverlay,
                                )
                            } else {
                                Modifier
                            },
                        )
                        .playerSurfaceDragGestures(
                            gestureController = gestureController,
                            layoutSize = layoutSize,
                            playbackGesturesEnabled = playbackGesturesEnabled,
                            sideGestureSystemEdgeExclusionPx = sideGestureSystemEdgeExclusionPx,
                            horizontalSeekSystemEdgeExclusionPx = horizontalSeekSystemEdgeExclusionPx,
                            playerControlsLockedState = gestureCallbacks.playerControlsLocked,
                            touchGesturesEnabledState = gestureCallbacks.touchGesturesEnabled,
                            swipeToSeekEnabledState = gestureCallbacks.swipeToSeekEnabled,
                            isHoldToSpeedGestureActiveState = gestureCallbacks.isHoldToSpeedGestureActive,
                            currentPositionMsState = gestureCallbacks.currentPositionMs,
                            currentDurationMsState = gestureCallbacks.currentDurationMs,
                            deactivateHoldToSpeedState = gestureCallbacks.deactivateHoldToSpeed,
                            showHorizontalSeekPreviewState = gestureCallbacks.showHorizontalSeekPreview,
                            showBrightnessFeedbackState = gestureCallbacks.showBrightnessFeedback,
                            showVolumeFeedbackState = gestureCallbacks.showVolumeFeedback,
                            clearLiveGestureFeedbackState = gestureCallbacks.clearLiveGestureFeedback,
                            revealLockedOverlayState = gestureCallbacks.revealLockedOverlay,
                            commitHorizontalSeekState = gestureCallbacks.commitHorizontalSeek,
                            touchOnly = isDesktop,
                        )
                        .playerSurfacePinchGestures(
                            playbackGesturesEnabled = playbackGesturesEnabled,
                            playerControlsLockedState = gestureCallbacks.playerControlsLocked,
                            touchGesturesEnabledState = gestureCallbacks.touchGesturesEnabled,
                            onPinchZoomState = onPinchZoom,
                            touchOnly = isDesktop,
                        )
                } else {
                    Modifier
                }
            ),
    ) {
        val playbackKey = activePlaybackKey
        val sourcePlaybackKey = playbackKey.copy(playbackEngine = null)

        val resolvedAutoEngineState = remember(sourcePlaybackKey) {
            mutableStateOf<AndroidPlaybackEngine?>(null)
        }
        if (!initialLoadCompleted || resolvedAutoEngineState.value == null) {
            resolvedAutoEngineState.value = resolveAutoPlaybackEngine(
                playbackEngineSetting = playerSettingsUiState.androidPlaybackEngine,
                videoId = activeVideoId,
                streamFilename = activeTorrentFilename ?: activeStreamFilename,
                streamName = activeStreamTitle,
                streamDescription = activeStreamSubtitle,
                contentTitle = title,
                genres = playerMeta?.genres.orEmpty(),
                country = playerMeta?.country,
            )
        }
        val resolvedAutoEngine = resolvedAutoEngineState.value

        if (renderPlayerSurface) {
            val surfaceSource = currentPlayerSurfaceSource
            val sourceAvailable = surfaceSource != null
            // Resume and track effects identify a torrent by its logical URL, even after it resolves to HTTP.
            val controllerSourceUrl = activeSourceUrl.takeIf { sourceAvailable }
            PlatformPlayerSurface(
                sourceUrl = surfaceSource?.sourceUrl.orEmpty(),
                sourceAvailable = sourceAvailable,
                sourceAudioUrl = surfaceSource?.sourceAudioUrl,
                sourceHeaders = surfaceSource?.sourceHeaders.orEmpty(),
                sourceResponseHeaders = surfaceSource?.sourceResponseHeaders.orEmpty(),
                clearKeys = surfaceSource?.clearKeys,
                externalSubtitles = surfaceSource?.externalSubtitles.orEmpty(),
                streamType = surfaceSource?.streamType,
                modifier = videoModifier,
                playWhenReady = shouldPlay && sourceAvailable,
                initialPositionMs = surfaceSource?.initialPositionMs,
                initialProgressFraction = surfaceSource?.initialProgressFraction,
                initialPositionRequestKey = surfaceSource?.initialPositionRequestKey,
                resizeMode = if (partyPanelInset > 0.dp) PlayerResizeMode.Fit else resizeMode,
                playbackEngine = playbackEngineOverride ?: resolvedAutoEngine,
                playerControlsState = playerControlsState,
                onPlayerControlsAction = { action -> handlePlayerControlsAction(action) },
                onPlayerControlsEvent = { type, value -> handlePlayerControlsEvent(type, value) },
                onPlayerControlsScrubChange = { positionMs ->
                    handlePlayerControlsScrubChange(positionMs)
                    true
                },
                onPlayerControlsScrubFinished = { positionMs ->
                    handlePlayerControlsScrubFinished(positionMs)
                    true
                },
                onInitialPositionHandled = { key, handled ->
                    if (key == currentInitialPositionRequestKey()) {
                        initialSeekApplied = handled
                    }
                },
                onControllerReady = { controller ->
                    playerController = controller.takeIf { sourceAvailable }
                    playerLifecycleController = controller
                    playerControllerSourceUrl = controllerSourceUrl
                },
                onSnapshot = { snapshot ->
                    if (!updatePlaybackSnapshot(snapshot)) return@PlatformPlayerSurface
                    checkAutoSubtitleRewindWatermark(snapshot.positionMs)
                    // Track lists change on load/selection, not per tick: poll
                    // them through the gate instead of re-fetching both lists
                    // on every 250 ms snapshot (see TrackListPollGate).
                    if (trackListPollGate.shouldPoll(
                            controller = playerController,
                            urgent = !preferredAudioSelectionApplied ||
                                (!hasScannedTextTracksOnce &&
                                    audioTracks.isEmpty() && subtitleTracks.isEmpty()),
                            modalOpen = showAudioModal || showSubtitleModal,
                        )
                    ) {
                        refreshAudioTracksIfChanged()
                    }
                    if (!snapshot.isLoading) initialLoadCompleted = true
                    if (snapshot.isPlaying && !snapshot.isLoading) UsenetPlayback.onFirstFrame(activeSourceUrl)
                    if (snapshot.isEnded) {
                        shouldPlay = false
                        controlsVisible = !playerControlsLocked
                    }
                },
                onError = { message ->
                    if (message != null && tryRefreshExpiredLinkAfterError(message)) {
                        return@PlatformPlayerSurface
                    }
                    if (message != null && tryNextUsenetReleaseAfterError(message)) {
                        return@PlatformPlayerSurface
                    }
                    if (message != null && tryFallbackToNextSourceAfterError(message)) {
                        return@PlatformPlayerSurface
                    }
                    if (message != null && !isDesktop && maybeFailoverPlaybackEngine(resolvedAutoEngine)) {
                        return@PlatformPlayerSurface
                    }
                    val audioDrmError = message?.startsWith(AUDIO_DRM_ERROR_PREFIX) == true
                    val displayMessage = message?.removePrefix(AUDIO_DRM_ERROR_PREFIX)
                    audioOnlyFallbackAvailable = audioDrmError
                    errorMessage = if (audioDrmError && displayMessage != null) {
                        "$displayMessage\n\n$audioUnavailableHint"
                    } else {
                        message
                    }
                    if (message != null) {
                        scrubbingPositionMs = null
                        controlsVisible = !playerControlsLocked
                        removeFailedStreamFromCache()
                    }
                },
            )
        }

        AnimatedVisibility(
            visible = (!isDesktop || playerSurfaceSourceUrl == null) && playerSettingsUiState.pauseOverlayEnabled && pausedOverlayVisible && !controlsVisible && !playerControlsLocked && !isInPip && fold == null,
            enter = fadeIn(animationSpec = tween(durationMillis = 220)),
            exit = fadeOut(animationSpec = tween(durationMillis = 180)),
        ) {
            PauseMetadataOverlay(
                title = title,
                logo = logo,
                isEpisode = isEpisode,
                seasonNumber = activeSeasonNumber,
                episodeNumber = activeEpisodeNumber,
                episodeTitle = activeEpisodeTitle,
                pauseDescription = activePauseDescription ?: activeStreamSubtitle,
                providerName = activeProviderName,
                metrics = metrics,
                horizontalSafePadding = horizontalSafePadding,
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (!isDesktop) {
            RenderPlayerControls(
                displayedPositionMs = displayedPositionMs,
                isEpisode = isEpisode,
                folded = fold != null,
                modifier = panelModifier,
            )
        }
        Box(modifier = videoModifier) {
            SubtitleSyncByEarCard(
                visible = showSubtitleSyncByEar,
                subtitleDelayMs = subtitleDelayMs,
                heardCaptured = subtitleSyncHeardPositionMs != null,
                sawCaptured = subtitleSyncSawPositionMs != null,
                onHeard = { captureSubtitleSyncHeard() },
                onSaw = { captureSubtitleSyncSaw() },
                onClose = { closeSubtitleSyncByEar() },
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 16.dp),
            )
            RenderPlaybackOverlays(
                runtime = runtime,
                snapshot = uiSnapshot,
                displayedPositionMs = displayedPositionMs,
                currentGestureFeedback = currentGestureFeedback,
                p2pInitialLoadingMessage = p2pInitialLoadingMessage,
                p2pInitialLoadingProgress = p2pInitialLoadingProgress,
                showP2pRebufferStats = showP2pRebufferStats,
                p2pRebufferMessage = p2pRebufferMessage,
                p2pRebufferProgress = p2pRebufferProgress,
                suppressOpeningOverlay = isDesktop && playerSurfaceSourceUrl != null,
                folded = fold != null,
            )
        }
    }
    Box(modifier = panelModifier) {
        if (!isDesktop) {
            RenderParty(
                runtime = runtime,
                panelWidth = partyPanelWidth,
                modal = !dockPartyPanel,
                panelVisible = showPartyPanel && !isInPip,
            )
        }
        RenderPlayerModals(
            displayedPositionMs = displayedPositionMs,
            durationMs = uiSnapshot.durationMs,
        )
    }
}

@Composable
private fun p2pConnectingPhaseLabel(phase: String): String = when (phase) {
    "add_magnet" -> org.jetbrains.compose.resources.stringResource(
        nuvio.composeapp.generated.resources.Res.string.player_torrent_fetching_metadata,
    )
    "prepare_stream", "attach_route" -> org.jetbrains.compose.resources.stringResource(
        nuvio.composeapp.generated.resources.Res.string.player_torrent_preparing_stream,
    )
    else -> org.jetbrains.compose.resources.stringResource(
        nuvio.composeapp.generated.resources.Res.string.player_torrent_starting_engine,
    )
}

private val PlayerScreenRuntime.activeAddonLogo: String?
    get() = addonsUiState.addons.firstNotNullOfOrNull { addon ->
        addon.manifest?.takeIf { addon.streamAddonInstanceId(it.id) == activeProviderAddonId }?.logoUrl
    }

private fun PlayerScreenRuntime.currentInitialPositionRequestKey(): String? {
    val positionMs = activeInitialPositionMs.takeIf { it > 0L }
    val start = positionMs?.toString()
        ?: activeInitialProgressFraction?.takeIf { it > 0f }?.let { "f$it" }
        ?: return null
    return "$activePlaybackIdentity:${activeVideoId.orEmpty()}:$start"
}

@Composable
private fun PlayerScreenRuntime.RenderPlayerControls(
    displayedPositionMs: Long,
    isEpisode: Boolean,
    folded: Boolean,
    modifier: Modifier,
) {
    val isInPip = rememberIsInPictureInPicture()
    val partyState by PartyRepository.state.collectAsStateWithLifecycle()
    // Channels load only for live playback (no startup preload); the panel
    // itself also requests them when opened.
    LaunchedEffect(isLiveTvPlayback) {
        if (isLiveTvPlayback) LiveTvRepository.ensureChannelsLoaded()
    }
    val partyActive = partyState.party != null
    val playerBadges = if (isDesktop) emptyList() else rememberPlayerBadges()
    LaunchedEffect(folded) {
        if (folded) {
            controlsVisible = true
            // Hidden before completion: re-arm so the warning re-shows
            // when the controls become visible again instead of burning
            // its one showing unseen.
            if (showParentalGuide) playbackStartedForParentalGuide = false
            showParentalGuide = false
        }
    }
    LaunchedEffect(folded, playerControlsLocked, isInPip, parentalWarnings, playbackSnapshot.isPlaying) {
        if (!folded && !playerControlsLocked && !isInPip && playbackSnapshot.isPlaying) {
            tryShowParentalGuide()
        }
    }
    AnimatedVisibility(
        visible = (controlsVisible || folded || showParentalGuide) && !playerControlsLocked && !isInPip &&
            !(folded && isPanelOpen),
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        PlayerControlsShell(
            title = if (isLiveTvPlayback) activeStreamTitle else title,
            titleLogo = if (isLiveTvPlayback) null else logo,
            streamTitle = activeStreamTitle,
            providerName = activeProviderName,
            seasonNumber = activeSeasonNumber,
            episodeNumber = activeEpisodeNumber,
            episodeTitle = activeEpisodeTitle,
            playbackSnapshot = playbackSnapshot,
            displayedPositionMs = displayedPositionMs,
            metrics = metrics,
            resizeMode = resizeMode,
            isLocked = playerControlsLocked,
            useLegacyLayout = playerSettingsUiState.useLegacyPlayerLayout,
            toolbarLayout = playerSettingsUiState.toolbarLayout,
            legacyTopButtons = playerSettingsUiState.legacyTopButtons,
            legacyBottomButtons = playerSettingsUiState.legacyBottomButtons,
            showRemainingTime = showRemainingTime,
            onRuntimeClick = { showRemainingTime = !showRemainingTime },
            releaseInfo = metaUiState.meta?.takeIf { it.id == parentMetaId }?.releaseInfo,
            badges = playerBadges,
            onNextEpisodeClick = if (nextEpisodeInfo?.hasAired == true && !nextEpisodeAutoPlaySearching && nextEpisodeAutoPlayCountdown == null) {
                {
                    if (!partyBlocksControl()) playNextEpisode()
                }
            } else null,
            onInteraction = { controlsActivityTick += 1 },
            showPlaybackControls = controlsVisible,
            onLockToggle = {
                if (playerControlsLocked) unlockPlayerControls() else lockPlayerControls()
            },
            onBack = { requestBack() },
            onPartyClick = if (PartyRepository.available.collectAsStateWithLifecycle().value) {
                { openPartyPanel() }
            } else {
                null
            },
            partyActive = partyActive,
            onTogglePlayback = { togglePlayback() },
            onSeekBack = { seekBy(-skipStepMs(PlayerSeekDirection.Backward)) },
            onSeekForward = { seekBy(skipStepMs(PlayerSeekDirection.Forward)) },
            skipBackwardSeconds = playerSettingsUiState.skipBackwardSeconds,
            skipForwardSeconds = playerSettingsUiState.skipForwardSeconds,
            onResizeModeClick = { cycleResizeMode() },
            onSpeedClick = { cyclePlaybackSpeed() },
            onSubtitleClick = {
                refreshTracks()
                showSubtitleModal = true
            },
            onAudioClick = {
                refreshTracks()
                showAudioModal = true
            },
            onVideoSettingsClick = when {
                isIos -> {
                    {
                        showVideoSettingsModal = true
                        controlsVisible = true
                    }
                }
                isDesktop -> {
                    {
                        showAnimeEnhancementPanel = true
                        controlsVisible = true
                    }
                }
                else -> null
            },
            onCustomizeButtonsClick = {
                showToolbarEditorPanel = true
                controlsVisible = true
            },
            onSourcesClick = if (activeVideoId != null && !isLiveTvPlayback) {
                { openSourcesPanel() }
            } else {
                null
            },
            onEpisodesClick = if (isSeries) { { openEpisodesPanel() } } else null,
            onLiveChannelsClick = if (isLiveTvPlayback) {
                { showLiveChannelsPanel = true }
            } else {
                null
            },
            chapters = chapters,
            onChaptersClick = if (chapters.isNotEmpty()) { { openChaptersPanel() } } else null,
            onDiscTitlesClick = if (!isLiveTvPlayback && playbackSnapshot.discTitles.size > 1) {
                { openDiscTitlesPanel() }
            } else null,
            // Seek thumbnails: VOD only; private viewing keeps frames in memory.
            seekThumbnailUrl = activeSourceUrl.takeUnless { isLiveTvPlayback },
            seekThumbnailHeaders = activeSourceHeaders,
            seekThumbnailPersist = !playerSettingsUiState.privateViewingEnabled,
            onOpenInExternalPlayer = if (isDesktop) {
                if (canOpenExternalPlayer()) ({ openInExternalPlayer() }) else null
            } else args.onOpenInExternalPlayer
                // External players cannot be handed ClearKey keys.
                ?.takeUnless { ServerStreams.isServerSourceId(activeProviderAddonId) || activeStream?.behaviorHints?.clearKeys != null }
                ?.let { openExternal ->
                {
                    val loadedSubtitles = addonSubtitles
                        .takeIf { it.isNotEmpty() }
                        ?.map { sub ->
                            SubtitleInput(
                                url = sub.url,
                                name = buildString {
                                    if (!sub.addonName.isNullOrBlank()) append("[${sub.addonName}] ")
                                    append(sub.display)
                                },
                                lang = sub.language,
                            )
                        }
                    PlayerStreamsRepository.pauseSearchForPlayback()
                    openExternal(
                        ExternalPlayerPlaybackRequest(
                            sourceUrl = activeSourceUrl,
                            title = title,
                            streamTitle = activeStreamTitle,
                            sourceHeaders = activeSourceHeaders,
                            resumePositionMs = playbackSnapshot.positionMs,
                            durationMs = playbackSnapshot.durationMs.takeIf { it > 0L },
                            playbackSession = playbackSession,
                            subtitles = loadedSubtitles,
                            season = activeSeasonNumber,
                            episode = activeEpisodeNumber,
                            episodeTitle = activeEpisodeTitle,
                        ),
                    )
                }
            },
            onSubmitIntroClick = if (
                isSeries &&
                playerSettingsUiState.introSubmitEnabled &&
                playerSettingsUiState.introDbApiKey.isNotBlank()
            ) {
                { showSubmitIntroModal = true }
            } else {
                null
            },
            onSwitchEngineClick = if (playerController?.playbackEngine != null) {
                { showSwitchEngineConfirm = true }
            } else {
                null
            },
            onStreamInfoClick = { openStreamInfo() },
            onCastClick = if (playbackSnapshot.castAvailable || playbackSnapshot.castDeviceName != null) {
                { playerController?.showCastDialog() }
            } else {
                null
            },
            isCasting = playbackSnapshot.castDeviceName != null,
            qualityLabel = playerQualityState.labelFor(selectedPlayerQualityId, forButton = true),
            onQualityClick = if (playerQualityState.hasSelectableQualities) {
                { showQualityPanel = true }
            } else {
                null
            },
            parentalWarnings = parentalWarnings,
            showParentalGuide = showParentalGuide,
            onParentalGuideAnimationComplete = {
                showParentalGuide = false
                parentalGuideHasShown = true
            },
            onScrubChange = { positionMs ->
                isScrubbingTimeline = true
                scrubbingPositionMs = positionMs
            },
            onScrubFinished = { positionMs -> finishTimelineSeek(positionMs) },
            horizontalSafePadding = horizontalSafePadding,
            modifier = modifier,
            foldLayout = folded,
            gestureController = gestureController,
            onWake = {
                controlsVisible = true
                controlsActivityTick += 1
            },
        )
    }
    AnimatedVisibility(
        visible = folded && playerControlsLocked && !isInPip,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        FoldLockedControls(
            onUnlock = { unlockPlayerControls() },
            modifier = modifier,
        )
    }
}

internal fun releasePlayerBeforeNavigation(
    releasePlayer: (
        onReleased: () -> Unit,
        onReleaseFailed: (String) -> Unit,
    ) -> Unit,
    navigateBack: () -> Unit,
    onReleaseFailed: (String) -> Unit = {},
) {
    releasePlayer(navigateBack, onReleaseFailed)
}

internal fun releaseRetainedPlayerBeforeNavigation(
    controller: PlayerEngineController?,
    navigateBack: () -> Unit,
    onReleaseFailed: (String) -> Unit = {},
) {
    if (controller == null) {
        navigateBack()
    } else {
        controller.releaseBeforeNavigation(navigateBack, onReleaseFailed)
    }
}

internal fun PlayerScreenRuntime.requestBack(afterBack: () -> Unit = {}) {
    flushWatchProgress()
    SmartDownloadsManager.flushPendingWatchedDeletions()
    val exitingController = playerLifecycleController
    args.onBack { afterRelease, releaseFailed ->
        val releaseAttemptId = playerReleaseSurfaceRetention.begin()
        try {
            releaseRetainedPlayerBeforeNavigation(
                controller = exitingController,
                navigateBack = {
                    if (!playerReleaseSurfaceRetention.finish(releaseAttemptId)) {
                        return@releaseRetainedPlayerBeforeNavigation
                    }
                    if (playerLifecycleController === exitingController) {
                        playerLifecycleController = null
                    }
                    if (playerController === exitingController) {
                        playerController = null
                    }
                    afterRelease()
                    // Runs only once the player is released and the back pop has
                    // been issued; a failed release never reaches here.
                    afterBack()
                },
                onReleaseFailed = { message ->
                    if (!playerReleaseSurfaceRetention.finish(releaseAttemptId)) {
                        return@releaseRetainedPlayerBeforeNavigation
                    }
                    errorMessage = message
                    releaseFailed(message)
                },
            )
        } catch (failure: Throwable) {
            playerReleaseSurfaceRetention.finish(releaseAttemptId)
            throw failure
        }
    }
}

private fun PlayerScreenRuntime.handlePlayerControlsAction(action: PlayerControlsAction): Boolean {
    playerControlsLog.d { "action=$action ${playerControlLogContext()}" }
    when (action) {
        PlayerControlsAction.ToggleChrome -> {
            if (playerControlsLocked) {
                revealLockedOverlay()
            } else {
                controlsVisible = !controlsVisible
            }
        }
        PlayerControlsAction.RevealLockedOverlay -> revealLockedOverlay()
        PlayerControlsAction.Back -> requestBack()
        PlayerControlsAction.TogglePlayback -> return toggleFromNativeControls()
        PlayerControlsAction.KeyboardTogglePlayback -> return toggleFromNativeControls(revealControls = false)
        // Route through seekPlayerBy's coalescer: returning false here made
        // the native layer do one exact seek per held-key auto-repeat on
        // the paths controls.js cannot coalesce itself (live / unknown
        // duration). seekPlayerByNow performs the same relative seek, and
        // still returns false (native fallback) when there is no controller.
        PlayerControlsAction.SeekBack -> return seekPlayerBy(-skipStepMs(PlayerSeekDirection.Backward))
        PlayerControlsAction.KeyboardSeekBack ->
            return seekPlayerBy(-skipStepMs(PlayerSeekDirection.Backward), revealControls = false)
        PlayerControlsAction.SeekForward -> return seekPlayerBy(skipStepMs(PlayerSeekDirection.Forward))
        PlayerControlsAction.KeyboardSeekForward ->
            return seekPlayerBy(skipStepMs(PlayerSeekDirection.Forward), revealControls = false)
        PlayerControlsAction.KeyboardVolumeDown,
        PlayerControlsAction.KeyboardVolumeUp -> {
            return false
        }
        PlayerControlsAction.ResizeMode -> cycleResizeMode()
        PlayerControlsAction.Speed -> cyclePlaybackSpeed()
        PlayerControlsAction.Subtitles -> {
            refreshTracks()
            showSubtitleModal = true
        }
        PlayerControlsAction.Audio -> {
            refreshTracks()
            showAudioModal = true
        }
        PlayerControlsAction.Sources -> {
            prepareSourcesForPlayerControls()
        }
        PlayerControlsAction.Episodes -> {
            prepareEpisodesForPlayerControls()
        }
        PlayerControlsAction.OpenExternalPlayer -> openInExternalPlayer()
        PlayerControlsAction.SubmitIntro -> {
            submitIntroStatusMessage = null
        }
        PlayerControlsAction.LockToggle -> {
            if (playerControlsLocked) unlockPlayerControls() else lockPlayerControls()
        }
        PlayerControlsAction.VideoSettings -> {
            if (isIos) {
                showVideoSettingsModal = true
                controlsVisible = true
            } else if (isDesktop) {
                showAnimeEnhancementPanel = true
                controlsVisible = true
            }
        }
        PlayerControlsAction.PictureInPicture -> {
            togglePlayerPictureInPicture()
        }
        PlayerControlsAction.DoubleTapSeekBack -> {
            prepareDoubleTapSeekForNativeFallback(PlayerSeekDirection.Backward)
            return false
        }
        PlayerControlsAction.DoubleTapSeekForward -> {
            prepareDoubleTapSeekForNativeFallback(PlayerSeekDirection.Forward)
            return false
        }
    }
    return true
}

internal fun PlayerScreenRuntime.handlePlayerControlsEvent(type: String, value: Double): Boolean {
    if (type.shouldLogPlayerControlsEvent()) {
        playerControlsLog.d { "event type=$type value=$value ${playerControlLogContext()}" }
    }
    when (type) {
        "cursorActivity" -> {
            if (!playerControlsLocked) {
                controlsVisible = true
                controlsActivityTick += 1
            }
        }
        "hideChrome" -> {
            controlsVisible = false
        }
        // Overlay seek-bar hover for thumbnails; -1 means the pointer left.
        "seekThumbnailHover" -> {
            seekThumbnailHoverMs = value.toLong().takeIf { it >= 0L }
        }
        "keepChromeVisible" -> {
            controlsVisible = true
            controlsActivityTick += 1
        }
        "setPlaybackState",
        "setPlaybackStateQuiet" -> {
            applyNativePlaybackState(play = value >= 0.5)
            if (type == "setPlaybackState") {
                controlsVisible = true
            }
        }
        "setPlaybackSpeed" -> {
            if (!isPartySynced) return false
            selectPlaybackSpeed(value.toFloat())
        }
        // Native-overlay entries for the in-player panels (controls.js sends
        // these from its overflow/header; Compose path uses the buttons above).
        "customizeButtons" -> {
            showToolbarEditorPanel = true
            controlsVisible = true
        }
        "animeEnhancement" -> {
            showAnimeEnhancementPanel = true
            controlsVisible = true
        }
        "streamInfo" -> refreshStreamInfo()
        "selectQuality" -> {
            val index = value.toInt()
            if (index <= 0) {
                selectPlayerQuality(null)
            } else {
                playerQualityState.variants.getOrNull(index - 1)?.let { selectPlayerQuality(it.id) }
            }
        }
        "selectChapter" -> {
            selectChapter(value.toInt())
        }
        "discTitles" -> {
            refreshDiscTitleDetails()
        }
        "selectDiscTitle" -> {
            selectDiscTitle(value.toInt())
        }
        "reloadSources" -> {
            // Live channels have no addon sources; never load for a channel id.
            if (!isLiveTvPlayback) prepareSourcesForPlayerControls(forceRefresh = true)
        }
        "selectSource" -> {
            if (isLiveTvPlayback) return true
            val streams = sourceStreamsState.groups.flatMap { it.streams }
            val stream = streams.getOrNull(value.toInt()) ?: return true
            if (requestP2pConsentForPlayerControls(stream = stream, episode = null)) return true
            switchToSource(stream)
            playerControlsCloseModalsToken += 1
        }
        "selectEpisode" -> {
            val episode = playerMetaVideos.getOrNull(value.toInt()) ?: return true
            if (selectDownloadedEpisodeForPlayback(
                    parentMetaId = parentMetaId,
                    episode = episode,
                    onDownloadedEpisodeSelected = { item, video -> switchToDownloadedEpisode(item, video) },
                )
            ) {
                playerControlsCloseModalsToken += 1
            } else {
                requestEpisodeStreamsForPlayerControls(episode)
            }
        }
        "selectEpisodeStream" -> {
            val episode = episodeStreamsPanelState.selectedEpisode ?: return true
            val stream = episodeStreamsRepoState.groups.flatMap { it.streams }.getOrNull(value.toInt()) ?: return true
            if (requestP2pConsentForPlayerControls(stream = stream, episode = episode)) return true
            switchToEpisodeStream(stream, episode)
            playerControlsCloseModalsToken += 1
        }
        "backToEpisodes" -> {
            episodeStreamsPanelState = EpisodeStreamsPanelState()
            PlayerStreamsRepository.clearEpisodeStreams()
        }
        "reloadEpisodeStreams" -> {
            episodeStreamsPanelState.selectedEpisode?.let { requestEpisodeStreamsForPlayerControls(it, forceRefresh = true) }
        }
        "submitIntroSegment" -> {
            submitIntroSegmentType = when (value.toInt()) {
                1 -> "recap"
                2 -> "outro"
                else -> "intro"
            }
            submitIntroStatusMessage = null
        }
        "submitIntroStart" -> {
            val seconds = value.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            submitIntroStartTimeSec = seconds
            submitIntroStartTimeStr = formatPlayerControlsSeconds(seconds)
            submitIntroStatusMessage = null
        }
        "submitIntroEnd" -> {
            val seconds = value.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            submitIntroEndTimeSec = seconds
            submitIntroEndTimeStr = formatPlayerControlsSeconds(seconds)
            submitIntroStatusMessage = null
        }
        "submitIntroCommit" -> submitIntroFromPlayerControls()
        "skipInterval" -> activeSkipInterval?.let { skipInterval(it) }
        "cast" -> playerController?.showCastDialog()
        // Overlay keys with no overlay-local modal (C/R/PageUp/PageDown):
        // route through the same command handler as the Compose keyboard path.
        "keyboardLiveChannelsOrSources" -> handlePlayerControllerCommand(PlayerCommand.LiveChannels)
        "keyboardQuality" -> handlePlayerControllerCommand(PlayerCommand.Quality)
        "keyboardChannelNext" -> handlePlayerControllerCommand(PlayerCommand.ChannelNext)
        "keyboardChannelPrevious" -> handlePlayerControllerCommand(PlayerCommand.ChannelPrevious)
        "playNextEpisode" -> {
            if (stillWatchingCountdown != null) {
                if (!partyBlocksControl()) onStillWatchingContinue()
            } else if (nextEpisodeInfo?.hasAired == true && !nextEpisodeAutoPlaySearching && nextEpisodeAutoPlayCountdown == null) {
                if (!partyBlocksControl()) playNextEpisode()
            }
        }
        "exitStillWatching" -> exitFromStillWatching()
        "openMovieRecommendation" -> {
            movieRecommendationCandidates.getOrNull(value.toInt())
                ?.let { openMovieRecommendation(it) }
        }
        "dismissMovieRecommendations" -> dismissMovieRecommendations()
        "dismissNextEpisode" -> {
            if (stillWatchingCountdown != null) {
                exitFromStillWatching()
            } else {
                cancelNextEpisodeAutoPlay()
                nextEpisodeCardDismissed = true
                showNextEpisodeCard = false
            }
        }
        "enableP2pForPlayerControls" -> enableP2pForPlayerControls()
        "cancelP2pForPlayerControls" -> {
            playerControlsPendingP2pSwitch = null
        }
        "subtitleTab" -> {
            activeSubtitleTab = when (value.toInt()) {
                1 -> SubtitleTab.Addons
                2 -> SubtitleTab.Style
                else -> SubtitleTab.BuiltIn
            }
        }
        "volumeChange", "volumeChangeTemporary" -> {
            notifyMutedForAutoSubtitle(value <= 0.001)
        }
        "pinchZoom" -> pinchVideoZoom(value.toFloat())
        "swipeSeek" -> commitSwipeSeek(value.toLong())
        "selectBuiltInSubtitleTrack" -> {
            clearAutoSubtitleState()
            val index = value.toInt()
            val wasCustom = useCustomSubtitles
            playerControlsLog.d {
                "selectBuiltInSubtitleTrack index=$index wasCustom=$wasCustom tracks=${subtitleTracks.size} ${playerControlLogContext()}"
            }
            isUserExplicitSubtitleSelection = true
            preferredSubtitleSelectionApplied = true
            if (index >= 0 && subtitleTracks.none { it.index == index }) {
                playerController?.getSubtitleTracks()?.let { refreshed ->
                    if (refreshed.isNotEmpty()) subtitleTracks = refreshed
                }
            }
            selectedSubtitleIndex = index
            selectedAddonSubtitleId = null
            useCustomSubtitles = false
            persistInternalSubtitlePreference(subtitleTracks.firstOrNull { it.index == index })
            if (wasCustom) {
                playerController?.clearExternalSubtitleAndSelect(index)
            } else {
                playerController?.selectSubtitleTrack(index)
            }
        }
        "selectAudioTrack" -> {
            // The controls webview sends the track id (trackIdValue); map it back
            // to the logical index that selectAudioTrack() expects (falling back to
            // treating the value as an index if no id matches).
            val requestedId = value.toInt()
            val index = audioTracks.firstOrNull { it.id == requestedId.toString() }?.index
                ?: audioTracks.firstOrNull { it.index == requestedId }?.index
                ?: requestedId
            playerControlsLog.d {
                "selectAudioTrack id=$requestedId index=$index tracks=${audioTracks.size} ${playerControlLogContext()}"
            }
            selectedAudioIndex = index
            persistAudioPreference(audioTracks.firstOrNull { it.index == index })
            playerController?.selectAudioTrack(index)
        }
        "selectAddonSubtitle" -> {
            clearAutoSubtitleState()
            val addon = visibleAddonSubtitles.getOrNull(value.toInt()) ?: return true
            playerControlsLog.d {
                "selectAddonSubtitle index=${value.toInt()} addonId=${addon.id} language=${addon.language} ${playerControlLogContext()}"
            }
            isUserExplicitSubtitleSelection = true
            selectedAddonSubtitleId = addon.selectionKey
            selectedSubtitleIndex = -1
            useCustomSubtitles = true
            preferredSubtitleSelectionApplied = true
            persistAddonSubtitlePreference(addon)
            attachSelectedAddonSubtitleWithAutoSync(addon.url)
        }
        "subtitleVisibility" -> playerController?.setSubtitleVisible(value != 0.0)
        "subtitleDelayDelta" -> setSubtitleDelay((subtitleDelayMs + value.toInt()).coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS))
        "syncByEarHeard" -> captureSubtitleSyncHeard()
        "syncByEarSaw" -> captureSubtitleSyncSaw()
        "subtitleDelayReset" -> setSubtitleDelay(0)
        "subtitleAutoSyncCapture" -> captureSubtitleAutoSyncTime()
        "subtitleAutoSyncReload" -> loadSubtitleAutoSyncCues(force = true)
        "subtitleAutoSyncCue" -> {
            val cue = playerControlsNearestSubtitleCues().getOrNull(value.toInt()) ?: return true
            applySubtitleAutoSyncCue(cue)
        }
        "subtitleCustomStyleToggle" -> {
            if (isAssSubtitleStyleActive && playerController?.supportsAssStyleCustomization == true) {
                val assStyle = playerSettingsUiState.assSubtitleStyle
                PlayerSettingsRepository.setAssSubtitleStyle(
                    assStyle.copy(appearance = assStyle.appearance.copy(customizeAss = !assStyle.appearance.customizeAss)),
                )
            }
        }
        "subtitleFontSizeDelta" -> {
            updateActiveSubtitleStyle { style ->
                style.copy(fontSizeSp = (style.fontSizeSp + value.toInt()).coerceIn(subtitleFontSizeRangeSp))
            }
        }
        "subtitleOutlineToggle" -> {
            updateActiveSubtitleStyle { style -> style.copy(outlineEnabled = !style.outlineEnabled) }
        }
        "subtitleBoldToggle" -> {
            updateActiveSubtitleStyle { style -> style.copy(bold = !style.bold) }
        }
        "subtitleBottomOffsetDelta" -> {
            updateActiveSubtitleStyle { style ->
                style.copy(bottomOffset = (style.bottomOffset + value.toInt()).coerceIn(0, 200))
            }
        }
        "subtitleTextColor" -> {
            SubtitleColorSwatches.getOrNull(value.toInt())?.let { color ->
                updateActiveSubtitleStyle { style -> style.copy(textColor = color.copy(alpha = style.textColor.alpha)) }
            }
        }
        "subtitleOutlineColor" -> {
            SubtitleColorSwatches.getOrNull(value.toInt())?.let { color ->
                updateActiveSubtitleStyle { style -> style.copy(outlineColor = color) }
            }
        }
        "subtitleBackgroundColor" -> {
            SubtitleColorSwatches.getOrNull(value.toInt())?.let { color ->
                updateActiveSubtitleStyle { style -> style.copy(backgroundColor = color.copy(alpha = style.backgroundColor.alpha)) }
            }
        }
        "subtitleBackgroundOpacity" -> {
            val alpha = (value.toFloat() / 100f).coerceIn(0f, 1f)
            updateActiveSubtitleStyle { style -> style.copy(backgroundColor = style.backgroundColor.copy(alpha = alpha)) }
        }
        "subtitleFontImport" -> {
            subtitleFontImportFailed = false
            subtitleFontImportToken++
        }
        "subtitleFontRemove" -> {
            val fonts = SubtitleFonts.installed()
            fonts.getOrNull(value.toInt() - BuiltInSubtitleFonts.size)?.let { font ->
                SubtitleFonts.remove(font.id)
                subtitleFontsRevision++
                if (subtitleStyle.appearance.fontId == font.id) {
                    PlayerSettingsRepository.setSubtitleStyle(subtitleStyle.copy(appearance = subtitleStyle.appearance.copy(fontId = "default")))
                }
                val assStyle = playerSettingsUiState.assSubtitleStyle
                if (assStyle.appearance.fontId == font.id) {
                    PlayerSettingsRepository.setAssSubtitleStyle(assStyle.copy(appearance = assStyle.appearance.copy(fontId = "default")))
                }
            }
        }
        "subtitleTextOpacity" -> {
            val alpha = (value.toFloat() / 100f).coerceIn(0f, 1f)
            updateActiveSubtitleStyle { style -> style.copy(textColor = style.textColor.copy(alpha = alpha)) }
        }
        "subtitleFont" -> {
            val fonts = BuiltInSubtitleFonts + SubtitleFonts.installed().map { it.id }
            fonts.getOrNull(value.toInt())?.let { id ->
                updateActiveSubtitleStyle { style -> style.copy(appearance = style.appearance.copy(fontId = id)) }
            }
        }
        "subtitleShadowToggle" -> {
            updateActiveSubtitleStyle { style ->
                val appearance = style.appearance
                style.copy(appearance = appearance.copy(shadowEnabled = !appearance.shadowEnabled))
            }
        }
        "subtitleShadowOpacityDelta" -> {
            updateActiveSubtitleStyle { style ->
                val appearance = style.appearance
                style.copy(appearance = appearance.copy(shadowOpacity = (appearance.shadowOpacity + value.toInt()).coerceIn(0, 100)))
            }
        }
        "subtitleShadowSizeDelta" -> {
            updateActiveSubtitleStyle { style ->
                val appearance = style.appearance
                style.copy(appearance = appearance.copy(shadowSize = (appearance.shadowSize + value.toInt()).coerceIn(1, 8)))
            }
        }
        "subtitleOutlineBlurDelta" -> {
            updateActiveSubtitleStyle { style ->
                val appearance = style.appearance
                style.copy(appearance = appearance.copy(
                    outlineBlur = (appearance.outlineBlur + value.toInt())
                        .coerceIn(SUBTITLE_OUTLINE_BLUR_MIN, SUBTITLE_OUTLINE_BLUR_MAX),
                ))
            }
        }
        "subtitleBackgroundPerLineToggle" -> {
            updateActiveSubtitleStyle { style ->
                style.copy(appearance = style.appearance.copy(backgroundPerLine = !style.appearance.backgroundPerLine))
            }
        }
        "audioAmplificationDelta" -> setAudioAmplification(audioAmplificationDb + value.toInt())
        "audioDelayDelta" -> setAudioDelay(audioDelayMs + value.toInt())
        "audioDelayReset" -> setAudioDelay(0)
        "centerMixDelta" -> setCenterMixLevel(centerMixLevelDb + value.toInt())
        "centerMixReset" -> setCenterMixLevel(0)
        "nightModeCycle" -> {
            val entries = NightMode.entries
            setNightMode(entries[(playerSettingsUiState.nightMode.ordinal + 1) % entries.size])
        }
        "subtitleStyleReset" -> updateActiveSubtitleStyle(SubtitleStyleState::resetAppearance)
        "parentalGuideComplete" -> {
            showParentalGuide = false
            parentalGuideHasShown = true
        }
        else -> return handlePartyControlsEvent(type, value)
    }
    return true
}

private fun PlayerScreenRuntime.updateActiveSubtitleStyle(
    transform: (SubtitleStyleState) -> SubtitleStyleState,
) {
    val updated = transform(activeSubtitleStyle)
    if (isAssSubtitleStyleActive) {
        PlayerSettingsRepository.setAssSubtitleStyle(updated)
    } else {
        PlayerSettingsRepository.setSubtitleStyle(updated)
    }
}

private const val PLAYER_VOLUME_STEP = 0.05f

/**
 * Executes keyboard/gamepad player commands. Registered through [PlayerControllerBridge] while the
 * player is on screen so the desktop key dispatcher and the spatial focus engine can drive playback.
 */
internal fun PlayerScreenRuntime.handlePlayerControllerCommand(command: PlayerCommand): Boolean =
    when (command) {
        PlayerCommand.SeekBack -> seekPlayerBy(-skipStepMs(PlayerSeekDirection.Backward))
        PlayerCommand.SeekForward -> seekPlayerBy(skipStepMs(PlayerSeekDirection.Forward))
        PlayerCommand.VolumeUp -> adjustPlayerVolume(PLAYER_VOLUME_STEP)
        PlayerCommand.VolumeDown -> adjustPlayerVolume(-PLAYER_VOLUME_STEP)
        PlayerCommand.TogglePlayback -> {
            // Updates shouldPlay, which drives playWhenReady on every platform.
            toggleFromNativeControls()
            true
        }
        PlayerCommand.ToggleChrome -> {
            controlsVisible = !controlsVisible
            true
        }
        PlayerCommand.Back -> {
            // Gamepad B / Back with a panel open closes the panel, not the player.
            if (isPanelOpen || showPartyChat) closeOpenPlayerPanels() else requestBack()
            true
        }
        // Panel commands toggle, matching the overlay: the same key that
        // opened a panel closes it in the Compose keyboard path too.
        PlayerCommand.Subtitles -> {
            if (showSubtitleModal) {
                showSubtitleModal = false
            } else {
                refreshTracks()
                showSubtitleModal = true
            }
            true
        }
        PlayerCommand.Audio -> {
            if (showAudioModal) {
                showAudioModal = false
            } else {
                refreshTracks()
                showAudioModal = true
            }
            true
        }
        PlayerCommand.Episodes -> {
            if (showEpisodesPanel) showEpisodesPanel = false else prepareEpisodesForPlayerControls()
            true
        }
        PlayerCommand.Sources -> {
            // Q/gamepad Sources in live is the channels panel, mirroring
            // C in both layers; addon sources must not load for a channel id.
            if (isLiveTvPlayback) {
                if (showLiveChannelsPanel) {
                    showLiveChannelsPanel = false
                    true
                } else {
                    openLiveChannelsPanel()
                }
            } else {
                if (showSourcesPanel) showSourcesPanel = false else prepareSourcesForPlayerControls()
                true
            }
        }
        PlayerCommand.Quality -> when {
            showQualityPanel -> {
                showQualityPanel = false
                true
            }
            playerQualityState.hasSelectableQualities -> {
                showQualityPanel = true
                true
            }
            // Gamepad RS / R key on a live stream: channels are the panel that exists there.
            isLiveTvPlayback -> if (showLiveChannelsPanel) {
                showLiveChannelsPanel = false
                true
            } else {
                openLiveChannelsPanel()
            }
            else -> false
        }
        // C is live-channels during live playback and sources otherwise, in
        // both layers (the overlay sends keyboardLiveChannelsOrSources for
        // live, and toggles its sources modal otherwise; Q mirrors C in both layers).
        PlayerCommand.LiveChannels -> if (isLiveTvPlayback) {
            if (showLiveChannelsPanel) {
                showLiveChannelsPanel = false
                true
            } else {
                openLiveChannelsPanel()
            }
        } else if (showSourcesPanel) {
            showSourcesPanel = false
            true
        } else {
            prepareSourcesForPlayerControls()
            true
        }
        PlayerCommand.ChannelNext -> zapLiveChannel(delta = 1)
        PlayerCommand.ChannelPrevious -> zapLiveChannel(delta = -1)
        PlayerCommand.SubtitleDelayEarlier -> {
            setSubtitleDelay(subtitleDelayMs - SUBTITLE_DELAY_STEP_MS)
            true
        }
        PlayerCommand.SubtitleDelayLater -> {
            setSubtitleDelay(subtitleDelayMs + SUBTITLE_DELAY_STEP_MS)
            true
        }
        PlayerCommand.PictureInPicture -> {
            // Desktop actual honours the mini-player setting gate; other platforms use OS PiP.
            // Report unconsumed where the toggle is a no-op (Linux) instead of
            // silently swallowing the shortcut.
            if (manualPictureInPictureSupported) {
                togglePlayerPictureInPicture()
                true
            } else {
                false
            }
        }
        PlayerCommand.ToggleMute -> togglePlayerMute()
        PlayerCommand.NextEpisode -> {
            // Same gate as the overlay's Shift+N / playNextEpisode event.
            if (stillWatchingCountdown != null) {
                if (!partyBlocksControl()) onStillWatchingContinue()
                true
            } else if (nextEpisodeInfo?.hasAired == true && !nextEpisodeAutoPlaySearching &&
                nextEpisodeAutoPlayCountdown == null
            ) {
                if (!partyBlocksControl()) playNextEpisode()
                true
            } else {
                false
            }
        }
        PlayerCommand.FineSeekBack -> seekPlayerBy(-1_000L)
        PlayerCommand.FineSeekForward -> seekPlayerBy(1_000L)
        PlayerCommand.SpeedUp -> stepPlaybackSpeed(delta = 1)
        PlayerCommand.SpeedDown -> stepPlaybackSpeed(delta = -1)
        PlayerCommand.SpeedReset -> {
            selectPlaybackSpeed(1f)
            true
        }
        PlayerCommand.CycleSpeed -> {
            cyclePlaybackSpeed()
            true
        }
        PlayerCommand.ToggleSubtitles -> toggleSubtitlesByShortcut()
        PlayerCommand.CycleAudioTrack -> cycleAudioTrackByShortcut()
        PlayerCommand.SubtitleOpacityToggle -> {
            val current = subtitleTextOpacityPercent()
            if (current > 50) {
                savedSubtitleTextOpacityPercent = current
                setSubtitleTextOpacityPercent(50)
            } else {
                setSubtitleTextOpacityPercent(
                    savedSubtitleTextOpacityPercent?.takeIf { it > 50 } ?: 100,
                )
            }
            true
        }
        PlayerCommand.SubtitleOpacityDown -> {
            setSubtitleTextOpacityPercent((subtitleTextOpacityPercent() - 10).coerceAtLeast(0))
            true
        }
        PlayerCommand.SkipPrompt -> {
            val interval = activeSkipInterval?.takeIf { initialLoadCompleted && !skipIntervalDismissed }
            if (interval != null) {
                skipInterval(interval)
                true
            } else {
                false
            }
        }
    }

private val PLAYER_SPEED_STEPS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

/** Shift+, / Shift+. : step through the overlay's speed options. */
private fun PlayerScreenRuntime.stepPlaybackSpeed(delta: Int): Boolean {
    val current = playbackSnapshot.playbackSpeed
    val index = PLAYER_SPEED_STEPS.indexOfFirst { kotlin.math.abs(it - current) < 0.01f }
        .takeIf { it >= 0 }
        ?: PLAYER_SPEED_STEPS.indexOfFirst { it > current }.takeIf { it >= 0 }
        ?: PLAYER_SPEED_STEPS.lastIndex
    val next = PLAYER_SPEED_STEPS[(index + delta).coerceIn(0, PLAYER_SPEED_STEPS.lastIndex)]
    selectPlaybackSpeed(next)
    return true
}

/** M: mute to 0 remembering the level, or restore it (overlay parity). */
private fun PlayerScreenRuntime.togglePlayerMute(): Boolean {
    val gesture = gestureController
    if (gesture != null) {
        val current = gesture.currentVolume()?.fraction ?: return false
        val target = if (current > 0.001f) {
            preMuteVolumeLevel = current
            0f
        } else {
            preMuteVolumeLevel?.takeIf { it > 0.001f } ?: 1f
        }
        val applied = gesture.setVolume(target) ?: return false
        notifyVolumeLevelForAutoSubtitle(applied)
        return true
    }
    val controller = playerController ?: return false
    val current = controller.currentVolumeLevel() ?: return false
    val target = if (current > 0.001f) {
        preMuteVolumeLevel = current
        0f
    } else {
        preMuteVolumeLevel?.takeIf { it > 0.001f } ?: 1f
    }
    if (!controller.adjustVolumeBy(target - current)) return false
    notifyMutedForAutoSubtitle(target <= 0.001f)
    return true
}

/** V: hide/show subtitles; with nothing selected, select the first track. */
private fun PlayerScreenRuntime.toggleSubtitlesByShortcut(): Boolean {
    val hasSelection = selectedSubtitleIndex >= 0 || selectedAddonSubtitleId != null || useCustomSubtitles
    return when {
        subtitlesHiddenByShortcut && hasSelection -> {
            subtitlesHiddenByShortcut = false
            playerController?.setSubtitleVisible(true)
            true
        }
        !hasSelection -> {
            val first = subtitleTracks.firstOrNull() ?: return false
            subtitlesHiddenByShortcut = false
            handlePlayerControlsEvent("selectBuiltInSubtitleTrack", first.index.toDouble())
        }
        else -> {
            subtitlesHiddenByShortcut = true
            playerController?.setSubtitleVisible(false)
            true
        }
    }
}

/** B: cycle to the next audio track (overlay parity). */
private fun PlayerScreenRuntime.cycleAudioTrackByShortcut(): Boolean {
    if (audioTracks.isEmpty()) refreshTracks()
    if (audioTracks.isEmpty()) return false
    val current = audioTracks.indexOfFirst { it.index == selectedAudioIndex }
    val next = audioTracks[(current + 1).mod(audioTracks.size)]
    return handlePlayerControlsEvent(
        "selectAudioTrack",
        next.id.toDoubleOrNull() ?: next.index.toDouble(),
    )
}

private fun PlayerScreenRuntime.subtitleTextOpacityPercent(): Int =
    (activeSubtitleStyle.textColor.alpha * 100).toInt().coerceIn(0, 100)

private fun PlayerScreenRuntime.setSubtitleTextOpacityPercent(percent: Int) {
    val alpha = percent.coerceIn(0, 100) / 100f
    updateActiveSubtitleStyle { style ->
        style.copy(textColor = style.textColor.copy(alpha = alpha))
    }
}

/** Closes every panel/modal/chat counted by [PlayerScreenRuntime.isPanelOpen]. */
private fun PlayerScreenRuntime.closeOpenPlayerPanels() {
    showAudioModal = false
    showSubtitleModal = false
    showVideoSettingsModal = false
    showStreamInfo = false
    showQualityPanel = false
    showPartyPanel = false
    showPartyChat = false
    showSourcesPanel = false
    showLiveChannelsPanel = false
    showEpisodesPanel = false
    showSubmitIntroModal = false
    // Closing via Back/B must also drop stale Heard/Saw captures (see closeSubtitleSyncByEar).
    closeSubtitleSyncByEar()
    showChaptersPanel = false
    showDiscTitlesPanel = false
    showToolbarEditorPanel = false
    showAnimeEnhancementPanel = false
    showSwitchEngineConfirm = false
    controlsVisible = true
}

private fun PlayerScreenRuntime.openLiveChannelsPanel(): Boolean {
    LiveTvRepository.ensureChannelsLoaded()
    showLiveChannelsPanel = true
    return true
}

/** Channel zap (PageUp/PageDown): switch within the loaded playlist, wrapping at both ends. */
private fun PlayerScreenRuntime.zapLiveChannel(delta: Int): Boolean {
    if (!isLiveTvPlayback) return false
    val channels = LiveTvRepository.uiState.value.channels
    if (channels.isEmpty()) {
        LiveTvRepository.ensureChannelsLoaded()
        return false
    }
    val currentIndex = channels.indexOfFirst { it.id == activeVideoId }
    val next = if (currentIndex < 0) {
        channels.first()
    } else {
        channels[(currentIndex + delta).mod(channels.size)]
    }
    switchToLiveChannel(next)
    return true
}

/** Seeks through the current engine, showing the same skip feedback as the keyboard shortcut. */
private fun PlayerScreenRuntime.seekPlayerBy(offsetMs: Long, revealControls: Boolean = true): Boolean {
    // Held skip keys / gamepad repeats: first seek lands immediately, repeats
    // inside a 250ms window accumulate into one trailing seek instead of one
    // exact mpv seek per auto-repeat (~9.5/s). Mirrors controls.js fineSeek.
    if (plainSeekCoalesceJob?.isActive == true) {
        pendingPlainSeekOffsetMs += offsetMs
        return true
    }
    val handled = seekPlayerByNow(offsetMs, revealControls)
    if (handled) {
        plainSeekCoalesceJob = scope.launch {
            delay(PLAIN_SEEK_COALESCE_MS)
            val pendingMs = pendingPlainSeekOffsetMs
            pendingPlainSeekOffsetMs = 0L
            plainSeekCoalesceJob = null
            if (pendingMs != 0L) seekPlayerBy(pendingMs, revealControls)
        }
    }
    return handled
}

private const val PLAIN_SEEK_COALESCE_MS = 250L

private fun PlayerScreenRuntime.seekPlayerByNow(offsetMs: Long, revealControls: Boolean = true): Boolean {
    if (isPartySynced) {
        seekBy(offsetMs, revealControls)
        return true
    }
    val controller = playerController ?: return false
    seekFromNativeControls(offsetMs, revealControls)
    controller.seekBy(offsetMs)
    return true
}

private fun PlayerScreenRuntime.adjustPlayerVolume(delta: Float): Boolean {
    gestureController?.let { controller ->
        val current = controller.currentVolume()?.fraction ?: 1f
        controller.setVolume((current + delta).coerceIn(0f, 1f))?.let(::notifyVolumeLevelForAutoSubtitle)
        return true
    }
    val controller = playerController ?: return false
    val adjusted = controller.adjustVolumeBy(delta)
    if (adjusted) {
        controller.currentVolumeLevel()?.let { level -> notifyMutedForAutoSubtitle(level <= 0.001f) }
    }
    return adjusted
}

private fun PlayerScreenRuntime.requestP2pConsentForPlayerControls(
    stream: StreamItem,
    episode: MetaVideo?,
): Boolean {    val shouldRequestConsent = shouldRequestP2pConsentForPlayerControls(
        isP2pStream = isP2pStream(stream),
        shouldResolveToPlayableStream = DirectDebridPlaybackResolver.shouldResolveToPlayableStream(stream),
        p2pSettingsVisible = P2pSettingsRepository.isVisible,
        p2pEnabled = P2pSettingsRepository.uiState.value.p2pEnabled,
    )
    if (!shouldRequestConsent) return false
    playerControlsPendingP2pSwitch = PendingPlayerP2pSwitch(
        stream = stream,
        episode = episode,
        isAutoPlay = false,
    )
    return true
}

internal fun shouldRequestP2pConsentForPlayerControls(
    isP2pStream: Boolean,
    shouldResolveToPlayableStream: Boolean,
    p2pSettingsVisible: Boolean,
    p2pEnabled: Boolean,
): Boolean =
    isP2pStream &&
        !shouldResolveToPlayableStream &&
        p2pSettingsVisible &&
        !p2pEnabled

private fun PlayerScreenRuntime.enableP2pForPlayerControls() {
    val pending = playerControlsPendingP2pSwitch ?: return
    playerControlsPendingP2pSwitch = null
    P2pSettingsRepository.setP2pEnabled(true)
    val episode = pending.episode
    if (episode != null) {
        switchToP2pEpisodeStream(pending.stream, episode, pending.isAutoPlay)
    } else {
        switchToP2pSourceStream(pending.stream)
    }
    playerControlsCloseModalsToken += 1
}

private fun PlayerScreenRuntime.prepareSourcesForPlayerControls(forceRefresh: Boolean = false) {
    // Defence in depth for every Sources entry point: in live playback
    // activeVideoId is a channel id, not an addon video id.
    if (isLiveTvPlayback) return
    val vid = activeVideoId
    if (vid == null) {
        return
    }
    val requestType = contentType ?: parentMetaType
    PlayerStreamsRepository.loadSources(
        type = requestType,
        videoId = vid,
        season = activeSeasonNumber,
        episode = activeEpisodeNumber,
        forceRefresh = forceRefresh,
    )
}

private fun Color.toCssColorString(): String {
    val redInt = (red * 255f).roundToInt().coerceIn(0, 255)
    val greenInt = (green * 255f).roundToInt().coerceIn(0, 255)
    val blueInt = (blue * 255f).roundToInt().coerceIn(0, 255)
    val alphaValue = alpha.coerceIn(0f, 1f)
    return "rgba($redInt, $greenInt, $blueInt, ${alphaValue.toCssAlphaString()})"
}

private fun Float.toCssAlphaString(): String {
    val rounded = (this * 1000f).roundToInt() / 1000f
    return rounded.toString().trimEnd('0').trimEnd('.').ifEmpty { "0" }
}

private fun PlayerScreenRuntime.prepareEpisodesForPlayerControls() {
    if (!isSeries) return
    if (playerMetaVideos.isEmpty()) {
        scope.launch {
            playerMetaVideos = MetaDetailsRepository.fetch(parentMetaType, parentMetaId)?.videos ?: emptyList()
        }
    }
}

private fun PlayerScreenRuntime.requestEpisodeStreamsForPlayerControls(
    episode: MetaVideo,
    forceRefresh: Boolean = false,
) {
    PlayerStreamsRepository.loadEpisodeStreams(
        type = contentType ?: parentMetaType,
        videoId = episode.id,
        season = episode.season,
        episode = episode.episode,
        forceRefresh = forceRefresh,
    )
    episodeStreamsPanelState = EpisodeStreamsPanelState(showStreams = true, selectedEpisode = episode)
}

private fun PlayerScreenRuntime.submitIntroFromPlayerControls() {
    if (isSubmitIntroSubmitting) return
    val imdbId = activeSubmitIntroImdbId()
    val season = activeSeasonNumber
    val episode = activeEpisodeNumber
    val start = submitIntroStartTimeSec
    val end = submitIntroEndTimeSec
    if (imdbId.isNullOrBlank() || season == null || episode == null || start == null || end == null || end <= start) {
        submitIntroStatusMessage = "Check the start and end times."
        return
    }
    isSubmitIntroSubmitting = true
    submitIntroStatusMessage = null
    scope.launch {
        val result = SkipIntroRepository.submitIntro(
            imdbId = imdbId,
            season = season,
            episode = episode,
            startSec = start,
            endSec = end,
            segmentType = submitIntroSegmentType,
        )
        isSubmitIntroSubmitting = false
        if (result) {
            submitIntroStartTimeSec = 0.0
            submitIntroEndTimeSec = 0.0
            submitIntroStartTimeStr = "00:00"
            submitIntroEndTimeStr = "00:00"
            submitIntroSegmentType = "intro"
            submitIntroStatusMessage = null
            playerControlsCloseModalsToken += 1
            playerControlsSubmitIntroSuccessToken += 1
        } else {
            submitIntroStatusMessage = "Unable to submit timestamps."
        }
    }
}

private fun PlayerScreenRuntime.activeSubmitIntroContentKey(): String {
    val imdbId = activeSubmitIntroImdbId()?.takeIf { it.isNotBlank() } ?: return ""
    return "$imdbId:$activeSeasonNumber:$activeEpisodeNumber"
}

private fun PlayerScreenRuntime.activeSubmitIntroImdbId(): String? =
    activeVideoId?.split(":")?.firstOrNull()?.takeIf { it.startsWith("tt") }
        ?: parentMetaId.takeIf { it.startsWith("tt") }
        ?: metaUiState.meta?.id?.takeIf { it.startsWith("tt") }

@Composable
private fun skipPromptLabel(type: String?): String =
    when (type?.lowercase()) {
        "intro", "op", "mixed-op" -> stringResource(Res.string.player_skip_intro)
        "movie-credits" -> stringResource(Res.string.player_skip_movie_credits)
        "outro", "ed", "mixed-ed", "credits" -> stringResource(Res.string.player_skip_outro)
        "recap" -> stringResource(Res.string.player_skip_recap)
        else -> stringResource(Res.string.player_skip)
    }

private fun formatPlayerControlsSeconds(seconds: Double): String {
    val totalSeconds = seconds
        .takeIf { it.isFinite() && it >= 0.0 }
        ?.toLong()
        ?: 0L
    val minutes = totalSeconds / 60L
    val remainder = totalSeconds % 60L
    return "${minutes.toString().padStart(2, '0')}:${remainder.toString().padStart(2, '0')}"
}

private fun PlayerScreenRuntime.handlePlayerControlsScrubChange(positionMs: Long) {
    // No per-event log: a drag sends these at pointer rate (JS coalesces
    // to 50ms, still far too chatty to log on low-end hardware).
    isScrubbingTimeline = true
    scrubbingPositionMs = positionMs
}

private fun PlayerScreenRuntime.handlePlayerControlsScrubFinished(positionMs: Long) {
    playerControlsLog.d { "scrubFinished positionMs=$positionMs controller=${playerController != null} ${playerControlLogContext()}" }
    finishTimelineSeek(positionMs)
}

private fun PlayerScreenRuntime.playerControlLogContext(): String =
    "video=${activeVideoId ?: "none"} s=${activeSeasonNumber ?: "-"} e=${activeEpisodeNumber ?: "-"} " +
        "pos=${playbackSnapshot.positionMs} duration=${playbackSnapshot.durationMs} " +
        "speed=${playbackSnapshot.playbackSpeed} controller=${playerController != null}"

private fun String.shouldLogPlayerControlsEvent(): Boolean {
    val normalized = lowercase()
    // Pointer-rate events during a scrub/hover; scrubFinish still logs.
    if (normalized == "scrubchange" || normalized == "seekthumbnailhover") return false
    return normalized.contains("audio") ||
        normalized.contains("subtitle") ||
        normalized.contains("speed") ||
        normalized.contains("scrub") ||
        normalized.contains("seek") ||
        normalized.contains("episode") ||
        normalized == "resize" ||
        normalized == "toggle"
}

private fun PlayerScreenRuntime.canOpenExternalPlayer(): Boolean =
    args.onOpenInExternalPlayer != null &&
        !ServerStreams.isServerSourceId(activeProviderAddonId) &&
        activeStream?.behaviorHints?.clearKeys == null &&
        (!isDesktop || (
            !isPartySynced && activeSourceAudioUrl.isNullOrBlank() &&
                // Torrent: the external player gets the engine's local URL,
                // kept alive by ExternalPlayerTorrentKeepAlive after we leave.
                (activeTorrentInfoHash == null || p2pResolvedSourceUrl != null) &&
                activeStream?.serverTarget == null &&
                playerSettingsUiState.canOpenExternally(
                    if (activeTorrentInfoHash == null) activeSourceHeaders else emptyMap(),
                )
            ))

private fun PlayerScreenRuntime.openInExternalPlayer() {
    val openExternal = args.onOpenInExternalPlayer ?: return
    if (!canOpenExternalPlayer() || externalLaunchJob?.isActive == true) return
    val subtitles = when {
        !isDesktop -> addonSubtitles
        !playerSettingsUiState.externalPlayerForwardSubtitles -> emptyList()
        selectedAddonSubtitle != null -> listOfNotNull(selectedAddonSubtitle)
        else -> addonSubtitles.filter { subtitle ->
            preferredSubtitleTargetsForSettings(playerSettingsUiState).any { language ->
                languageMatchesPreference(subtitle.language, language)
            }
        }
    }.map { sub ->
        SubtitleInput(
            url = sub.url,
            name = buildString {
                if (!sub.addonName.isNullOrBlank()) append("[${sub.addonName}] ")
                append(sub.display)
            },
            lang = sub.language,
        )
    }.ifEmpty { null }
    val isTorrentSource = isDesktop && activeTorrentInfoHash != null
    val request = ExternalPlayerPlaybackRequest(
        // activeSourceUrl is a torrent:// sentinel; hand over the local URL.
        sourceUrl = if (isTorrentSource) p2pResolvedSourceUrl ?: return else activeSourceUrl,
        title = title,
        streamTitle = activeStreamTitle,
        sourceHeaders = if (isTorrentSource) emptyMap() else activeSourceHeaders,
        resumePositionMs = playbackSnapshot.positionMs,
        durationMs = playbackSnapshot.durationMs.takeIf { it > 0L },
        playbackSession = playbackSession,
        subtitles = subtitles,
        season = activeSeasonNumber,
        episode = activeEpisodeNumber,
        episodeTitle = activeEpisodeTitle,
        keepTorrentEngineAlive = isTorrentSource,
    )
    if (!isDesktop) {
        openExternal(request)
        return
    }
    externalLaunchJob = scope.launch {
        val cached = subtitles?.let { SubtitleCacheProvider.cacheForExternalPlayer(it) }
        val currentSourceUrl = if (isTorrentSource) p2pResolvedSourceUrl else activeSourceUrl
        if (currentSourceUrl != request.sourceUrl || !canOpenExternalPlayer()) return@launch
        val current = request.copy(subtitles = cached, resumePositionMs = playbackSnapshot.positionMs)
        if (isTorrentSource) ExternalPlayerTorrentKeepAlive.acquire(current.sourceUrl)
        if (openExternal(current)) {
            requestBack()
        } else if (isTorrentSource) {
            ExternalPlayerTorrentKeepAlive.release(current.sourceUrl)
        }
    }
}

@Composable
private fun PlayerScreenRuntime.buildPlayerControlFilters(
    groups: List<AddonStreamGroup> = sourceStreamsState.groups,
    allLabel: String,
    selectedFilter: String?,
): List<PlayerControlFilterItem> {
    val memo = remember { PlayerBuilderMemo() }
    memo.cached<List<PlayerControlFilterItem>>(
        IdentityKey(groups),
        allLabel,
        selectedFilter,
    )?.let { return it }
    if (groups.size <= 1) {
        return memo.store(
            emptyList(),
            IdentityKey(groups),
            allLabel,
            selectedFilter,
        )
    }
    val items = buildList {
        add(PlayerControlFilterItem(id = "", label = allLabel, isSelected = selectedFilter == null))
        groups.distinctBy { it.addonId }.forEach { group ->
            add(
                PlayerControlFilterItem(
                    id = group.addonId,
                    label = group.addonName,
                    isSelected = selectedFilter == group.addonId,
                    isLoading = group.isLoading,
                    hasError = group.error != null,
                ),
            )
        }
    }
    return memo.store(items, IdentityKey(groups), allLabel, selectedFilter)
}

@Composable
private fun PlayerScreenRuntime.buildPlayerControlEpisodeStreamFilters(
    allLabel: String,
    selectedFilter: String?,
): List<PlayerControlFilterItem> =
    buildPlayerControlFilters(
        groups = episodeStreamsRepoState.groups,
        allLabel = allLabel,
        selectedFilter = selectedFilter,
    )

@Composable
private fun PlayerScreenRuntime.buildPlayerControlSourceItems(): List<PlayerControlSourceItem> {
    val canResolveDebrid = DebridSettingsRepository.uiState.value.canResolvePlayableLinks
    val streamBadgeState = StreamBadgeSettingsRepository.uiState.value
    val showFileSizeBadges = streamBadgeState.showFileSizeBadges
    val showAddonLogo = streamBadgeState.showAddonLogo
    val badgePlacement = streamBadgeState.badgePlacement.name
    val resourceEnvironment = rememberResourceEnvironment()
    val memo = remember { PlayerBuilderMemo() }
    // Every input read below: the groups list, debrid/badge settings, the
    // active-source identity behind isCurrent, and the locale behind the
    // size labels. IdentityKey avoids deep-comparing all streams per tick.
    val memoKeys = arrayOf<Any?>(
        IdentityKey(sourceStreamsState.groups),
        canResolveDebrid,
        showFileSizeBadges,
        showAddonLogo,
        badgePlacement,
        activeSourceIdentityKey,
        activeSourceUrl,
        activeTorrentInfoHash,
        resourceEnvironment,
    )
    memo.cached<List<PlayerControlSourceItem>>(*memoKeys)?.let { return it }
    val items = sourceStreamsState.groups.flatMap { group ->
        group.streams.map { stream -> group.addonId to stream }
    }.mapIndexed { index, (filterId, stream) ->
        PlayerControlSourceItem(
            index = index,
            filterId = filterId,
            label = stream.streamLabel,
            subtitle = stream.streamSubtitle.orEmpty(),
            addonName = stream.addonName,
            addonLogo = stream.addonLogo.orEmpty(),
            showAddonLogo = showAddonLogo,
            isCurrent = isCurrentPlayerControlStream(stream),
            isEnabled = stream.isSelectableForPlayback(canResolveDebrid),
            badges = stream.badges.map {
                PlayerControlSourceBadgeItem(
                    name = it.name,
                    imageURL = it.imageURL,
                    tagColor = it.tagColor,
                    tagStyle = it.tagStyle,
                    borderColor = it.borderColor,
                )
            },
            formattedSize = if (showFileSizeBadges) formatStreamVideoSize(stream.behaviorHints.videoSize) else "",
            badgePlacement = badgePlacement,
        )
    }
    return memo.store(items, *memoKeys)
}

@Composable
private fun PlayerScreenRuntime.buildPlayerControlEpisodeStreamItems(): List<PlayerControlSourceItem> {
    val canResolveDebrid = DebridSettingsRepository.uiState.value.canResolvePlayableLinks
    val streamBadgeState = StreamBadgeSettingsRepository.uiState.value
    val showFileSizeBadges = streamBadgeState.showFileSizeBadges
    val showAddonLogo = streamBadgeState.showAddonLogo
    val badgePlacement = streamBadgeState.badgePlacement.name
    val resourceEnvironment = rememberResourceEnvironment()
    val memo = remember { PlayerBuilderMemo() }
    val memoKeys = arrayOf<Any?>(
        IdentityKey(episodeStreamsRepoState.groups),
        canResolveDebrid,
        showFileSizeBadges,
        showAddonLogo,
        badgePlacement,
        resourceEnvironment,
    )
    memo.cached<List<PlayerControlSourceItem>>(*memoKeys)?.let { return it }
    val items = episodeStreamsRepoState.groups.flatMap { group ->
        group.streams.map { stream -> group.addonId to stream }
    }.mapIndexed { index, (filterId, stream) ->
        PlayerControlSourceItem(
            index = index,
            filterId = filterId,
            label = stream.streamLabel,
            subtitle = stream.streamSubtitle.orEmpty(),
            addonName = stream.addonName,
            addonLogo = stream.addonLogo.orEmpty(),
            showAddonLogo = showAddonLogo,
            isCurrent = false,
            isEnabled = stream.isSelectableForPlayback(canResolveDebrid),
            badges = stream.badges.map {
                PlayerControlSourceBadgeItem(
                    name = it.name,
                    imageURL = it.imageURL,
                    tagColor = it.tagColor,
                    tagStyle = it.tagStyle,
                    borderColor = it.borderColor,
                )
            },
            formattedSize = if (showFileSizeBadges) formatStreamVideoSize(stream.behaviorHints.videoSize) else "",
            badgePlacement = badgePlacement,
        )
    }
    return memo.store(items, *memoKeys)
}

@Composable
private fun formatStreamVideoSize(bytes: Long?): String {
    if (bytes == null || bytes <= 0L) return ""
    val gib = bytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
    val sizeLabel = if (gib >= 1.0) {
        val roundedGiB = kotlin.math.round(gib * 10.0) / 10.0
        "$roundedGiB ${stringResource(Res.string.unit_bytes_gb)}"
    } else {
        val mib = bytes.toDouble() / (1024.0 * 1024.0)
        "${kotlin.math.round(mib).toInt()} ${stringResource(Res.string.unit_bytes_mb)}"
    }
    return stringResource(Res.string.streams_size, sizeLabel)
}

private fun PlayerScreenRuntime.isCurrentPlayerControlStream(stream: StreamItem): Boolean {
    val activeKey = activeSourceIdentityKey
    val streamKey = stream.playerSourceIdentityKey()
    if (activeKey != null) {
        return streamKey == activeKey
    }
    val directUrl = stream.playableDirectUrl
    if (directUrl != null && directUrl == activeSourceUrl) return true
    val infoHash = stream.p2pInfoHash
    if (infoHash != null && infoHash == activeTorrentInfoHash) return true
    return false
}

@Composable
private fun PlayerScreenRuntime.buildPlayerControlAddonSubtitleItems(
    visibleAddonSubs: List<AddonSubtitle>,
): List<PlayerControlAddonSubtitleItem> {
    val resourceEnvironment = rememberResourceEnvironment()
    val memo = remember { PlayerBuilderMemo() }
    val memoKeys = arrayOf<Any?>(
        IdentityKey(visibleAddonSubs),
        selectedAddonSubtitleId,
        resourceEnvironment,
    )
    memo.cached<List<PlayerControlAddonSubtitleItem>>(*memoKeys)?.let { return it }
    val items = visibleAddonSubs.mapIndexed { index, subtitle ->
        PlayerControlAddonSubtitleItem(
            index = index,
            id = subtitle.id,
            display = subtitle.display,
            language = subtitle.language,
            languageLabel = languageLabelForCode(subtitle.language),
            addonName = subtitle.addonName.orEmpty(),
            isSelected = subtitle.id == selectedAddonSubtitleId || subtitle.url == selectedAddonSubtitleId,
        )
    }
    return memo.store(items, *memoKeys)
}

private data class PlayerControlSubtitleSelection(
    val languages: List<PlayerControlSubtitleLanguageItem>,
    val options: List<PlayerControlSubtitleOptionItem>,
    val selectedLanguageKey: String,
    val selectedOptionId: String,
    val syncState: String,
    val syncStateLabel: String,
)

private fun autoSyncStatusLabel(state: AutoSyncState): StringResource = when (state) {
    AutoSyncState.SYNCED -> Res.string.autosync_status_synced
    AutoSyncState.NOT_NEEDED -> Res.string.autosync_status_not_needed
    AutoSyncState.IN_PROGRESS -> Res.string.autosync_status_in_progress
    AutoSyncState.NO_FIT -> Res.string.autosync_status_no_fit
    AutoSyncState.NO_REFERENCE -> Res.string.autosync_status_no_reference
    AutoSyncState.FAILED -> Res.string.autosync_status_failed
}

@Composable
private fun PlayerScreenRuntime.buildPlayerControlSubtitleSelection(
    visibleAddonSubs: List<AddonSubtitle>,
    selectedAddon: AddonSubtitle?,
): PlayerControlSubtitleSelection {
    val autoSync by AutoSyncSyncedSubtitle.status.collectAsState()
    val resourceEnvironment = rememberResourceEnvironment()
    val memo = remember { PlayerBuilderMemo() }
    // Inputs: both track lists, the selections, settings behind the
    // preferred-language filtering, auto-sync status, and locale. Without
    // this, every per-second recomposition rescanned all tracks per
    // language and re-filtered the addon list several times.
    val memoKeys = arrayOf<Any?>(
        IdentityKey(subtitleTracks),
        IdentityKey(visibleAddonSubs),
        IdentityKey(selectedAddon),
        selectedSubtitleIndex,
        IdentityKey(playerSettingsUiState),
        autoSync,
        resourceEnvironment,
    )
    memo.cached<PlayerControlSubtitleSelection>(*memoKeys)?.let { return it }
    val syncState = autoSync?.takeIf { it.url == selectedAddon?.url }?.state
    val syncStateLabel = syncState?.let { stringResource(autoSyncStatusLabel(it)) }.orEmpty()
    var selectedLanguageKey = "__off__"
    var selectedOptionId = ""
    if (selectedAddon != null || selectedSubtitleIndex != -1) {
        selectedLanguageKey = selectedSubtitleLanguageKey(
            subtitleTracks = subtitleTracks,
            selectedSubtitleIndex = selectedSubtitleIndex,
            selectedAddonSubtitle = selectedAddon,
        )
        selectedOptionId = selectedSubtitleOptionId(
            subtitleTracks = subtitleTracks,
            selectedSubtitleIndex = selectedSubtitleIndex,
            selectedAddonSubtitle = selectedAddon,
        ).orEmpty()
    }
    val preferredLanguages = preferredSubtitleTargetsForSettings(playerSettingsUiState)
    val languageItems = buildSubtitleLanguageItems(
        subtitleTracks = subtitleTracks,
        addonSubtitles = visibleAddonSubs,
        preferredLanguages = preferredLanguages,
        showOnlyPreferredLanguages = subtitleStyle.showOnlyPreferredLanguages && preferredLanguages.isNotEmpty(),
        selectedLanguageKey = selectedLanguageKey,
    )
    val noneLabel = stringResource(Res.string.compose_player_none)
    val unknownLabel = stringResource(Res.string.subtitle_language_unknown)
    val builtInLabel = stringResource(Res.string.compose_player_built_in)
    val addonLabel = stringResource(Res.string.addon_title)
    val forcedLabel = stringResource(Res.string.settings_playback_option_forced)
    val languages = languageItems.map { item ->
        PlayerControlSubtitleLanguageItem(
            key = item.key,
            label = when (item.key) {
                SubtitleOffLanguageKey -> noneLabel
                SubtitleUnknownLanguageKey -> unknownLabel
                else -> languageLabelForCode(item.key)
            },
            count = item.count,
            isSelected = item.key == selectedLanguageKey,
        )
    }
    // First index per addon subtitle, precomputed once: indexOf inside the
    // option map made this O(addonSubtitles^2) on every rebuild.
    val addonSubtitleIndexBySubtitle = HashMap<AddonSubtitle, Int>()
    visibleAddonSubs.forEachIndexed { index, subtitle ->
        if (subtitle !in addonSubtitleIndexBySubtitle) {
            addonSubtitleIndexBySubtitle[subtitle] = index
        }
    }
    val options = languageItems.flatMap { language ->
        buildSubtitleSelectionOptions(
            languageKey = language.key,
            subtitleTracks = subtitleTracks,
            addonSubtitles = visibleAddonSubs,
        ).map { option ->
            when (option) {
                is SubtitleSelectionOption.BuiltIn -> PlayerControlSubtitleOptionItem(
                    id = option.id,
                    languageKey = language.key,
                    kind = "builtIn",
                    index = option.track.index,
                    sourceLabel = builtInLabel,
                    title = localizedTrackDisplayName(
                        option.track.label,
                        option.track.language,
                        option.track.index,
                    ),
                    metadata = forcedLabel.takeIf { option.track.isForced }.orEmpty(),
                    formatBadge = option.track.formatBadge?.label.orEmpty(),
                    isSelected = option.id == selectedOptionId,
                )

                is SubtitleSelectionOption.Addon -> {
                    val title = option.subtitle.title ?: languageLabelForCode(option.subtitle.language)
                    PlayerControlSubtitleOptionItem(
                        id = option.id,
                        languageKey = language.key,
                        kind = "addon",
                        index = addonSubtitleIndexBySubtitle[option.subtitle] ?: 0,
                        sourceLabel = option.subtitle.addonName ?: addonLabel,
                        title = title,
                        metadata = (option.subtitle.label ?: option.subtitle.display).takeIf {
                            it.isNotBlank() && it != title
                        }.orEmpty(),
                        formatBadge = option.subtitle.formatBadge?.label.orEmpty(),
                        isSelected = option.id == selectedOptionId,
                        isAutoSynced = option.id == selectedOptionId && syncState == AutoSyncState.SYNCED,
                    )
                }
            }
        }
    }
    return memo.store(
        PlayerControlSubtitleSelection(
            languages = languages,
            options = options,
            selectedLanguageKey = selectedLanguageKey,
            selectedOptionId = selectedOptionId,
            syncState = syncState?.name?.lowercase().orEmpty(),
            syncStateLabel = syncStateLabel,
        ),
        *memoKeys,
    )
}

@Composable
private fun PlayerScreenRuntime.buildPlayerControlSubtitleCueItems(): List<PlayerControlSubtitleCueItem> {
    val memo = remember { PlayerBuilderMemo() }
    val memoKeys = arrayOf<Any?>(IdentityKey(subtitleAutoSyncState))
    memo.cached<List<PlayerControlSubtitleCueItem>>(*memoKeys)?.let { return it }
    // Sorting all cues to find the nearest five only pays when the
    // auto-sync state actually changes, not on every per-second tick.
    val items = playerControlsNearestSubtitleCues().mapIndexed { index, cue ->
        PlayerControlSubtitleCueItem(
            index = index,
            timeMs = cue.startTimeMs,
            timeLabel = formatPlayerControlsCueTimestamp(cue.startTimeMs),
            text = cue.text,
        )
    }
    return memo.store(items, *memoKeys)
}

private fun PlayerScreenRuntime.playerControlsNearestSubtitleCues(): List<SubtitleSyncCue> {
    val capturedPositionMs = subtitleAutoSyncState.capturedPositionMs ?: return emptyList()
    return subtitleAutoSyncState.cues
        .sortedBy { abs(it.startTimeMs - capturedPositionMs) }
        .take(5)
}

private fun formatPlayerControlsCueTimestamp(timeMs: Long): String {
    val totalSeconds = (timeMs / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "${minutes}:${seconds.toString().padStart(2, '0')}"
}

@Composable
private fun PlayerScreenRuntime.buildPlayerControlEpisodeItems(): List<PlayerControlEpisodeItem> {
    val resourceEnvironment = rememberResourceEnvironment()
    val memo = remember { PlayerBuilderMemo() }
    // Inputs: the episode list, watch-progress/watched state behind the
    // watched flags, the active episode behind isCurrent, and locale.
    // Memoizing also means byVideoId's regrouping of every progress entry
    // and the viewing-order sort run only when progress actually publishes,
    // not on every per-second recomposition.
    val memoKeys = arrayOf<Any?>(
        IdentityKey(playerMetaVideos),
        IdentityKey(watchProgressUiState),
        IdentityKey(watchedUiState),
        activeSeasonNumber,
        activeEpisodeNumber,
        parentMetaId,
        parentMetaType,
        resourceEnvironment,
    )
    memo.cached<List<PlayerControlEpisodeItem>>(*memoKeys)?.let { return it }
    if (playerMetaVideos.isEmpty()) {
        return memo.store(emptyList(), *memoKeys)
    }
    val items = mutableListOf<PlayerControlEpisodeItem>()
    // byVideoId is a computed property that regroups every progress entry, so read it once.
    val progressByVideoId = watchProgressUiState.byVideoId
    // Addons can send a season's episodes out of order, so list them in viewing order. Each item
    // keeps its index in playerMetaVideos, which "selectEpisode" uses to find the episode.
    for ((index, video) in playerMetaVideos.numberedEpisodesInViewingOrder()) {
        val episodeVideoId = buildPlaybackVideoId(
            parentMetaId = parentMetaId,
            seasonNumber = video.season,
            episodeNumber = video.episode,
            fallbackVideoId = video.id,
        )
        val isWatched = progressByVideoId[episodeVideoId]?.isEffectivelyCompleted == true ||
            WatchingState.isEpisodeWatched(
                watchedKeys = watchedUiState.watchedKeys,
                metaType = parentMetaType,
                metaId = parentMetaId,
                episode = video,
            )
        items.add(
            PlayerControlEpisodeItem(
                index = index,
                id = video.id,
                title = video.title,
                code = video.playerControlsEpisodeCode(),
                overview = video.overview.orEmpty(),
                thumbnail = video.thumbnail.orEmpty(),
                released = video.released
                    ?.takeIf { it.isNotBlank() }
                    ?.let(::formatReleaseDateForDisplay)
                    .orEmpty(),
                season = video.season?.coerceAtLeast(0) ?: 0,
                episode = video.episode ?: 0,
                isCurrent = video.season == activeSeasonNumber && video.episode == activeEpisodeNumber,
                isWatched = isWatched,
            ),
        )
    }
    return memo.store(items, *memoKeys)
}

@Composable
private fun PlayerScreenRuntime.buildPlayerControlSeasonItems(
    episodes: List<PlayerControlEpisodeItem>,
): List<PlayerControlSeasonItem> {
    val resourceEnvironment = rememberResourceEnvironment()
    val memo = remember { PlayerBuilderMemo() }
    val memoKeys = arrayOf<Any?>(
        IdentityKey(episodes),
        activeSeasonNumber,
        resourceEnvironment,
    )
    memo.cached<List<PlayerControlSeasonItem>>(*memoKeys)?.let { return it }
    val availableSeasons = episodes
        .map { it.season }
        .distinct()
        .let { seasons ->
            seasons.filter { it > 0 }.sorted() + seasons.filter { it == 0 }
        }
    val items = mutableListOf<PlayerControlSeasonItem>()
    for (season in availableSeasons) {
        val label = if (season == 0) {
            stringResource(Res.string.episodes_specials)
        } else {
            stringResource(Res.string.episodes_season, season)
        }
        items.add(
            PlayerControlSeasonItem(
                season = season,
                label = label,
                isSelected = activeSeasonNumber == season,
            ),
        )
    }
    return memo.store(items, *memoKeys)
}

@Composable
private fun MetaVideo.playerControlsEpisodeCode(): String =
    when {
        season != null && episode != null -> stringResource(Res.string.compose_player_episode_code_full, season, episode)
        episode != null -> stringResource(Res.string.compose_player_episode_code_episode_only, episode)
        else -> ""
    }

@Composable
private fun BoxScope.RenderPlaybackOverlays(
    runtime: PlayerScreenRuntime,
    // Second-granularity snapshot from the parent scope: reading the raw
    // 250 ms snapshot here would recompose the overlays on every engine tick.
    snapshot: PlayerPlaybackSnapshot,
    displayedPositionMs: Long,
    currentGestureFeedback: GestureFeedbackState?,
    p2pInitialLoadingMessage: String?,
    p2pInitialLoadingProgress: Float?,
    showP2pRebufferStats: Boolean,
    p2pRebufferMessage: String?,
    p2pRebufferProgress: Float?,
    suppressOpeningOverlay: Boolean,
    folded: Boolean,
) {
    runtime.run {
        val openingNetworkSpeedText = rememberOpeningNetworkSpeedText(
            controller = playerController,
            enabled = playerSettingsUiState.showLoadingOverlay &&
                !initialLoadCompleted &&
                errorMessage == null &&
                !suppressOpeningOverlay &&
                playerSettingsUiState.showPlayerLoadingStatus &&
                p2pInitialLoadingMessage == null,
        )
        PlayerPlaybackOverlays(
            playerControlsLocked = playerControlsLocked,
            useLegacyLayout = isDesktop || playerSettingsUiState.useLegacyPlayerLayout,
            lockedOverlayVisible = lockedOverlayVisible && !folded,
            showRemainingTime = showRemainingTime,
            playbackSnapshot = snapshot,
            displayedPositionMs = displayedPositionMs,
            metrics = metrics,
            horizontalSafePadding = horizontalSafePadding,
            onUnlock = { unlockPlayerControls() },
            showOpeningOverlay = playerSettingsUiState.showLoadingOverlay &&
                !initialLoadCompleted &&
                errorMessage == null &&
                !suppressOpeningOverlay,
            backdropArtwork = background ?: poster,
            logo = logo,
            title = title,
            onBackWithProgress = { requestBack() },
            openingLoadingMessage = if (playerSettingsUiState.showPlayerLoadingStatus) {
                p2pInitialLoadingMessage ?: playerLoadingStatusMessage(
                    showStatus = true,
                    controllerReady = playerController != null,
                    snapshot = snapshot,
                )
            } else null,
            openingNetworkSpeed = openingNetworkSpeedText,
            p2pInitialLoadingProgress = p2pInitialLoadingProgress,
            showP2pRebufferStats = showP2pRebufferStats,
            p2pRebufferMessage = p2pRebufferMessage,
            p2pRebufferProgress = p2pRebufferProgress,
            currentGestureFeedback = currentGestureFeedback,
            renderedGestureFeedback = renderedGestureFeedback,
            initialLoadCompleted = initialLoadCompleted,
            pausedOverlayVisible = pausedOverlayVisible,
            activeSkipInterval = activeSkipInterval.takeUnless { isDesktop },
            skipsToPostCredits = activeSkipInterval?.internalSkipAction(skipIntervals, snapshot.durationMs)?.skipsToPostCredits == true,
            skipIntervalDismissed = skipIntervalDismissed,
            controlsVisible = controlsVisible,
            onSkipInterval = { interval -> skipInterval(interval) },
            onDismissSkipInterval = { skipIntervalDismissed = true },
            sliderEdgePadding = sliderEdgePadding,
            overlayBottomPadding = overlayBottomPadding,
            isSeries = isSeries && !isDesktop,
            nextEpisodeInfo = nextEpisodeInfo,
            showNextEpisodeCard = showNextEpisodeCard && !isDesktop,
            nextEpisodeAutoPlaySearching = nextEpisodeAutoPlaySearching,
            nextEpisodeAutoPlaySourceName = nextEpisodeAutoPlaySourceName,
            nextEpisodeAutoPlayCountdown = nextEpisodeAutoPlayCountdown,
            blurUnwatchedEpisodes = metaScreenSettingsUiState.blurUnwatchedEpisodes,
            onPlayNextEpisode = {
                if (!partyBlocksControl()) playNextEpisode()
            },
            onDismissNextEpisode = {
                cancelNextEpisodeAutoPlay()
                nextEpisodeCardDismissed = true
                showNextEpisodeCard = false
            },
            movieRecommendations = if (!isDesktop && isMoviePlayback && args.onOpenMetaDetails != null) {
                movieRecommendationCandidates
            } else {
                emptyList()
            },
            showMovieRecommendationCard = showMovieRecommendationCard && !isDesktop,
            movieRecommendationStage = movieRecommendationStage,
            movieRecommendationsPerformanceEnabled = PerformanceSettingsRepository.isEnabled,
            onOpenMovieRecommendation = { preview -> openMovieRecommendation(preview) },
            onDismissMovieRecommendations = { dismissMovieRecommendations() },
            stillWatchingCountdown = stillWatchingCountdown,
            onContinueStillWatching = { if (!partyBlocksControl()) onStillWatchingContinue() },
            onExitStillWatching = { exitFromStillWatching() },
            errorMessage = errorMessage,
            onPlayWithoutAudio = if (audioOnlyFallbackAvailable) {
                {
                    playerController?.playWithoutAudio()
                    errorMessage = null
                    audioOnlyFallbackAvailable = false
                }
            } else {
                null
            },
            onDismissError = { requestBack() },
        )
    }
}

@Composable
private fun PlayerScreenRuntime.RenderPlayerModals(
    displayedPositionMs: Long,
    // Passed in instead of reading the raw snapshot, which would recompose
    // every modal host on each 250 ms engine tick for a value that rarely
    // changes.
    durationMs: Long,
) {
    // Collected only while the panel is open: subscribing for every VOD
    // playback would recompose the modal hosts on Live TV/EPG updates.
    val liveTvChannels = if (showLiveChannelsPanel) {
        val liveTvUiState by LiveTvRepository.uiState.collectAsStateWithLifecycle()
        liveTvUiState.channels
    } else {
        emptyList()
    }
    PlayerChaptersPanel(
        visible = showChaptersPanel && chapters.isNotEmpty(),
        chapters = chapters,
        positionMs = displayedPositionMs,
        durationMs = durationMs,
        onChapterSelected = { selectChapter(it) },
        onDismiss = {
            showChaptersPanel = false
            controlsVisible = true
        },
    )
    PlayerDiscTitlesPanel(
        visible = showDiscTitlesPanel && playbackSnapshot.discTitles.size > 1,
        titles = playbackSnapshot.discTitles,
        activeIndex = playbackSnapshot.activeDiscTitleIndex,
        onTitleSelected = { selectDiscTitle(it) },
        onDismiss = {
            showDiscTitlesPanel = false
            controlsVisible = true
        },
    )
    PlayerScreenModalHosts(
        pendingP2pSwitch = pendingP2pSwitch,
        onPendingP2pSwitchChanged = { pendingP2pSwitch = it },
        onP2pEpisodeStreamSelected = { stream, episode, isAutoPlay ->
            switchToP2pEpisodeStream(stream, episode, isAutoPlay)
        },
        onP2pSourceStreamSelected = { stream -> switchToP2pSourceStream(stream) },
        onNextEpisodeAutoPlaySearchingChanged = { nextEpisodeAutoPlaySearching = it },
        onNextEpisodeAutoPlayCountdownChanged = { nextEpisodeAutoPlayCountdown = it },
        onNextEpisodeAutoPlaySourceNameChanged = { nextEpisodeAutoPlaySourceName = it },
        showAudioModal = showAudioModal,
        audioTracks = serverAudioTracks.ifEmpty { audioTracks },
        selectedAudioIndex = serverAudioTracks.firstOrNull { it.isSelected }?.index ?: selectedAudioIndex,
        onAudioTrackSelected = { index ->
            if (serverAudioTracks.isNotEmpty()) {
                selectServerAudioTrack(index)
            } else {
                selectedAudioIndex = index
                persistAudioPreference(audioTracks.firstOrNull { it.index == index })
                playerController?.selectAudioTrack(index)
            }
            scope.launch {
                kotlinx.coroutines.delay(200)
                showAudioModal = false
            }
        },
        onAudioModalDismissed = { showAudioModal = false },
        showAudioDelay = playerController?.supportsAudioDelay == true,
        supportsAssStyleCustomization = isAssSubtitleStyleActive && playerController?.supportsAssStyleCustomization == true,
        audioDelayMs = audioDelayMs,
        onAudioDelayChanged = { delayMs -> setAudioDelay(delayMs) },
        showAudioAmplification = playerController?.supportsAudioAmplification == true,
        audioAmplificationDb = audioAmplificationDb,
        keepAudioAmplification = playerSettingsUiState.persistAudioAmplification,
        onAudioAmplificationChanged = { db -> setAudioAmplification(db) },
        onKeepAudioAmplificationChanged = { keep -> setKeepAudioAmplification(keep) },
        showCenterMix = centerMixAvailable,
        centerMixLevelDb = centerMixLevelDb,
        onCenterMixLevelChanged = { db -> setCenterMixLevel(db) },
        showNightMode = playerController?.supportsNightMode == true,
        nightMode = playerSettingsUiState.nightMode,
        onNightModeChanged = { mode -> setNightMode(mode) },
        showSubtitleModal = showSubtitleModal,
        subtitleTracks = serverSubtitleTracks.ifEmpty { subtitleTracks },
        selectedSubtitleIndex = if (serverSubtitleTracks.isEmpty()) {
            selectedSubtitleIndex
        } else {
            serverSubtitleTracks.firstOrNull { it.isSelected }?.index ?: -1
        },
        addonSubtitles = visibleAddonSubtitles,
        selectedAddonSubtitleId = selectedAddonSubtitleId,
        isLoadingAddonSubtitles = isLoadingAddonSubtitles,
        subtitleStyle = activeSubtitleStyle,
        subtitleDelayMs = subtitleDelayMs,
        selectedAddonSubtitle = selectedAddonSubtitle,
        subtitleAutoSyncState = subtitleAutoSyncState,
        onBuiltInSubtitleTrackSelected = { index ->
            clearAutoSubtitleState()
            if (serverSubtitleTracks.isNotEmpty() && index >= 0) {
                selectServerSubtitleTrack(index)
            } else {
                val wasCustom = useCustomSubtitles
                isUserExplicitSubtitleSelection = true
                preferredSubtitleSelectionApplied = true
                selectedSubtitleIndex = index
                selectedAddonSubtitleId = null
                useCustomSubtitles = false
                persistInternalSubtitlePreference(subtitleTracks.firstOrNull { it.index == index })
                if (wasCustom) {
                    playerController?.clearExternalSubtitleAndSelect(index)
                } else {
                    playerController?.selectSubtitleTrack(index)
                }
                if (hasBurnedInServerSubtitle) clearServerSubtitleTrack()
            }
        },
        onAddonSubtitleSelected = { addon ->
            clearAutoSubtitleState()
            isUserExplicitSubtitleSelection = true
            selectedAddonSubtitleId = addon.selectionKey
            selectedSubtitleIndex = -1
            useCustomSubtitles = true
            preferredSubtitleSelectionApplied = true
            persistAddonSubtitlePreference(addon)
            attachSelectedAddonSubtitleWithAutoSync(addon.url) // AutoSync hook
            if (hasBurnedInServerSubtitle) clearServerSubtitleTrack()
        },
        onSubtitleStyleChanged = { style ->
            if (isAssSubtitleStyleActive) {
                PlayerSettingsRepository.setAssSubtitleStyle(style)
            } else {
                PlayerSettingsRepository.setSubtitleStyle(style)
            }
        },
        onSubtitleDelayChanged = { delayMs -> setSubtitleDelay(delayMs) },
        onSubtitleDelayReset = { setSubtitleDelay(0) },
        onAutoSyncCapture = { captureSubtitleAutoSyncTime() },
        onAutoSyncCueSelected = { cue -> applySubtitleAutoSyncCue(cue) },
        onAutoSyncReload = { loadSubtitleAutoSyncCues(force = true) },
        onSubtitleModalDismissed = { showSubtitleModal = false },
        onSyncByEarClick = { openSubtitleSyncByEar() },
        showVideoSettingsModal = showVideoSettingsModal,
        playerSettings = playerSettingsUiState,
        onVideoSettingsChanged = {
            playerController?.configureIosVideoOutput(PlayerSettingsRepository.uiState.value)
        },
        onVideoSettingsModalDismissed = { showVideoSettingsModal = false },
        showSourcesPanel = showSourcesPanel,
        sourceStreamsState = sourceStreamsState,
        contentTitle = title,
        activeEpisodeTitle = activeEpisodeTitle,
        currentStream = PlayerCurrentStream(
            url = activeSourceUrl,
            name = activeStreamTitle,
            description = activeStreamSubtitle,
            addonId = activeProviderAddonId,
            infoHash = activeStream?.p2pInfoHash ?: activeTorrentInfoHash,
            fileIdx = activeStream?.p2pFileIdx ?: activeTorrentFileIdx,
            filename = activeSourceFilename,
        ),
        onSourceFilterSelected = PlayerStreamsRepository::selectSourceFilter,
        onSourceStreamSelected = { stream -> switchToSource(stream) },
        onReloadSources = {
            val vid = activeVideoId
            if (vid != null) {
                PlayerStreamsRepository.loadSources(
                    type = contentType ?: parentMetaType,
                    parentMetaId = parentMetaId,
                    videoId = vid,
                    season = activeSeasonNumber,
                    episode = activeEpisodeNumber,
                    forceRefresh = true,
                )
            }
        },
        onSourcesPanelDismissed = {
            showSourcesPanel = false
            PlayerStreamsRepository.stopSourcesLoading()
            controlsVisible = true
        },
        showLiveChannelsPanel = showLiveChannelsPanel,
        liveTvChannels = liveTvChannels,
        activeLiveChannelId = activeVideoId,
        onLiveChannelSelected = { channel -> switchToLiveChannel(channel) },
        onLiveChannelsPanelDismissed = {
            showLiveChannelsPanel = false
            controlsVisible = true
        },
        isSeries = isSeries,
        showEpisodesPanel = showEpisodesPanel,
        allEpisodes = playerMetaVideos,
        parentMetaType = parentMetaType,
        parentMetaId = parentMetaId,
        activeSeasonNumber = activeSeasonNumber,
        activeEpisodeNumber = activeEpisodeNumber,
        watchProgressByVideoId = watchProgressUiState.byVideoIdForContent(parentMetaId),
        watchedKeys = watchedUiState.watchedKeys,
        blurUnwatchedEpisodes = metaScreenSettingsUiState.blurUnwatchedEpisodes,
        episodeStreamsPanelState = episodeStreamsPanelState,
        episodeStreamsRepoState = episodeStreamsRepoState,
        onEpisodeSelectedForDownload = { episode ->
            selectDownloadedEpisodeForPlayback(
                parentMetaId = parentMetaId,
                episode = episode,
                onDownloadedEpisodeSelected = { item, video -> switchToDownloadedEpisode(item, video) },
            )
        },
        onEpisodeStreamsRequested = { episode ->
            PlayerStreamsRepository.loadEpisodeStreams(
                type = contentType ?: parentMetaType,
                parentMetaId = parentMetaId,
                videoId = episode.id,
                season = episode.season,
                episode = episode.episode,
            )
            episodeStreamsPanelState = EpisodeStreamsPanelState(showStreams = true, selectedEpisode = episode)
        },
        onEpisodeStreamFilterSelected = PlayerStreamsRepository::selectEpisodeStreamsFilter,
        onEpisodeStreamSelected = { stream, episode -> switchToEpisodeStream(stream, episode) },
        onBackToEpisodes = {
            episodeStreamsPanelState = EpisodeStreamsPanelState()
            PlayerStreamsRepository.clearEpisodeStreams()
        },
        onReloadEpisodeStreams = {
            val episode = episodeStreamsPanelState.selectedEpisode
            if (episode != null) {
                PlayerStreamsRepository.loadEpisodeStreams(
                    type = contentType ?: parentMetaType,
                    parentMetaId = parentMetaId,
                    videoId = episode.id,
                    season = episode.season,
                    episode = episode.episode,
                    forceRefresh = true,
                )
            }
        },
        onEpisodesPanelDismissed = {
            showEpisodesPanel = false
            episodeStreamsPanelState = EpisodeStreamsPanelState()
            PlayerStreamsRepository.clearEpisodeStreams()
            controlsVisible = true
        },
        showSubmitIntroModal = showSubmitIntroModal,
        activeVideoId = activeVideoId,
        metaUiState = metaUiState,
        displayedPositionMs = displayedPositionMs,
        submitIntroSegmentType = submitIntroSegmentType,
        onSubmitIntroSegmentTypeChanged = { submitIntroSegmentType = it },
        submitIntroStartTimeStr = submitIntroStartTimeStr,
        onSubmitIntroStartTimeChanged = { submitIntroStartTimeStr = it },
        submitIntroEndTimeStr = submitIntroEndTimeStr,
        onSubmitIntroEndTimeChanged = { submitIntroEndTimeStr = it },
        onSubmitIntroDismissed = { showSubmitIntroModal = false },
        onSubmitIntroSuccess = {
            submitIntroStartTimeSec = 0.0
            submitIntroEndTimeSec = 0.0
            submitIntroStatusMessage = null
            submitIntroStartTimeStr = "00:00"
            submitIntroEndTimeStr = "00:00"
            submitIntroSegmentType = "intro"
            showSubmitIntroModal = false
        },
    )
    if (playerSettingsUiState.useLegacyPlayerLayout) {
        LegacyPlayerButtonsSidePanel(
            visible = showToolbarEditorPanel,
            topLayout = playerSettingsUiState.legacyTopButtons,
            bottomLayout = playerSettingsUiState.legacyBottomButtons,
            onDismiss = {
                showToolbarEditorPanel = false
                controlsVisible = true
            },
        )
    } else {
        PlayerToolbarSidePanel(
            visible = showToolbarEditorPanel,
            layout = playerSettingsUiState.toolbarLayout,
            onLayoutChange = PlayerSettingsRepository::setToolbarLayout,
            onDismiss = {
                showToolbarEditorPanel = false
                controlsVisible = true
            },
        )
    }
    AnimeEnhancementPanel(
        visible = showAnimeEnhancementPanel,
        settings = playerSettingsUiState,
        animeContent = run {
            val meta = metaUiState.meta?.takeIf { it.id == parentMetaId } ?: playerMeta
            parentMetaType.equals("anime", ignoreCase = true) ||
                isAnimeContent(activeVideoId, meta?.genres.orEmpty(), meta?.country) ||
                isAnimeContent(parentMetaId, meta?.genres.orEmpty(), meta?.country)
        },
        onDismiss = {
            showAnimeEnhancementPanel = false
            controlsVisible = true
        },
    )
    PlayerQualityPanel(
        visible = showQualityPanel,
        state = playerQualityState,
        selectedQualityId = selectedPlayerQualityId,
        onQualitySelected = { qualityId -> selectPlayerQuality(qualityId) },
        onDismiss = { showQualityPanel = false },
    )
    StreamInfoOverlay(
        visible = showStreamInfo,
        addonName = activeProviderName,
        addonLogo = activeAddonLogo,
        streamName = activeStreamTitle,
        streamDescription = activeStreamSubtitle,
        playbackEngine = playerController?.playbackEngine,
        serverPlayback = serverPlaybackSummary(),
        mediaInfo = streamMediaInfo,
        audioTrack = audioTracks.firstOrNull { it.index == selectedAudioIndex },
        subtitleTrack = subtitleTracks.firstOrNull { it.index == selectedSubtitleIndex }.takeIf { !useCustomSubtitles },
        addonSubtitle = selectedAddonSubtitle.takeIf { useCustomSubtitles },
        onDismiss = { showStreamInfo = false },
    )
    val switchEngineTarget = playerController?.playbackEngine?.switchTarget
    if (switchEngineTarget != null) {
        NuvioStatusModal(
            isVisible = showSwitchEngineConfirm,
            title = stringResource(Res.string.player_engine_switch_title, switchEngineTarget.label),
            message = stringResource(Res.string.player_engine_switch_message),
            confirmText = stringResource(Res.string.action_switch),
            dismissText = stringResource(Res.string.action_cancel),
            onConfirm = {
                showSwitchEngineConfirm = false
                switchPlaybackEngine()
            },
            onDismiss = { showSwitchEngineConfirm = false },
        )
    }
}

private const val MOVIE_RECOMMENDATION_LIMIT = 10

internal val PlayerScreenRuntime.movieRecommendationCandidates: List<MetaPreview>
    get() {
        val watchedKeys = watchedUiState.watchedKeys
        // Before the resolver runs (e.g. deferred by performance mode), only trust a
        // More Like This list that already came from the preferred SIMKL/Trakt source;
        // a raw TMDB list may still be replaced or suppressed by the source preference.
        val resolved = playerMoreLikeThis
            .takeIf { movieRecommendationsLoadedForMetaId == parentMetaId }
            ?: playerMeta?.takeIf {
                it.id == parentMetaId &&
                    (it.moreLikeThisSource == MoreLikeThisSource.SIMKL ||
                        it.moreLikeThisSource == MoreLikeThisSource.TRAKT)
            }?.moreLikeThis
        return resolved.orEmpty()
            .asSequence()
            .filterNot { it.id == parentMetaId }
            .filterNot { WatchingState.isPosterWatched(watchedKeys = watchedKeys, item = it) }
            .take(MOVIE_RECOMMENDATION_LIMIT)
            .toList()
    }

internal fun PlayerScreenRuntime.openMovieRecommendation(preview: MetaPreview) {
    val openMetaDetails = args.onOpenMetaDetails ?: return
    // Same release-then-pop path as a normal back press (progress flush,
    // engine release, fullscreen restore, guarded pop); the destination only
    // navigates to details once that completes, so details never stack over
    // a live player. A second tap while release is in flight is dropped by
    // the back guard instead of navigating twice.
    requestBack { openMetaDetails(preview) }
}

internal fun PlayerScreenRuntime.dismissMovieRecommendations() {
    movieRecommendationDismissedStage = PlayerNextEpisodeRules.movieRecommendationStage(
        positionMs = playbackSnapshot.positionMs,
        durationMs = playbackSnapshot.durationMs,
        isEnded = playbackSnapshot.isEnded,
    )
    showMovieRecommendationCard = false
}
