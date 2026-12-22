package com.nuvio.app.features.streams

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.hoverable
import com.nuvio.app.core.ui.nuvioDesktopDragScroll
import com.nuvio.app.core.ui.nuvioFocusBorder
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.ui.ArtworkBackdrop
import com.nuvio.app.core.ui.LocalOnBackdrop
import com.nuvio.app.core.network.NetworkCondition
import com.nuvio.app.core.network.NetworkStatusRepository
import com.nuvio.app.core.network.messageForEmptyState
import com.nuvio.app.core.network.titleForEmptyState
import com.nuvio.app.core.ui.NuvioBackButton
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.NuvioInputField
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.secondaryClick
import com.nuvio.app.core.ui.desktopPageHorizontalPaddingForWidth
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioDesktopVerticalScrollbar
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.backdropControlColor
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.withDuplicateSafeLazyKeys
import com.nuvio.app.core.ui.featherArtwork
import com.nuvio.app.core.ui.rememberArtworkBackdrop
import com.nuvio.app.core.ui.platformTouchScroll
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.details.MetaScreenSettingsRepository
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import com.nuvio.app.core.ui.NuvioAsyncImage as AsyncImage
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.core.ui.shimmer
import com.nuvio.app.core.ui.LocalVerticalBarPadding
import com.nuvio.app.core.ui.centeredVerticalBarPadding
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.debrid.toastMessage
import com.nuvio.app.features.details.MetaScreenBackgroundMode
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.servers.serverDownloadMessage
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watched.watchedItemKeys
import com.nuvio.app.isDesktop
import com.nuvio.app.navigation.LocalUseNativeNavigation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import com.nuvio.app.core.i18n.localizedEpisodeTitle

// ---------------------------------------------------------------------------
// Streams Screen
// ---------------------------------------------------------------------------

@Composable
fun StreamsScreen(
    type: String,
    videoId: String,
    parentMetaId: String,
    parentMetaType: String,
    title: String,
    logo: String? = null,
    poster: String? = null,
    background: String? = null,
    seasonNumber: Int? = null,
    episodeNumber: Int? = null,
    episodeTitle: String? = null,
    episodeThumbnail: String? = null,
    resumePositionMs: Long? = null,
    resumeProgressFraction: Float? = null,
    manualSelection: Boolean = false,
    startFromBeginning: Boolean = false,
    showLoadingScreen: Boolean = false,
    onStreamSelected: (stream: StreamItem, resumePositionMs: Long?, resumeProgressFraction: Float?) -> Unit = { _, _, _ -> },
    onStreamActionOpen: (
        stream: StreamItem,
        openExternally: Boolean,
        resumePositionMs: Long?,
        resumeProgressFraction: Float?,
    ) -> Unit = { _, _, _, _ -> },
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Once per streams screen, at the root: resetting non-remembered smart
    // sort/filters on dispose of a per-layout composable would also fire on
    // window resize across the 768dp breakpoint or a smart-sorting toggle.
    DisposableEffect(Unit) {
        onDispose { SmartStreamSettingsRepository.onStreamsScreenClosed() }
    }
    val uiState by StreamsRepository.uiState.collectAsStateWithLifecycle()
    val streamDisplaySettings by remember {
        StreamBadgeSettingsRepository.ensureLoaded()
        StreamBadgeSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val playerSettings by remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val debridSettings by remember {
        DebridSettingsRepository.ensureLoaded()
        DebridSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val watchProgressUiState by remember {
        WatchProgressRepository.ensureLoaded()
        WatchProgressRepository.uiState
    }.collectAsStateWithLifecycle()
    val metaScreenSettings by remember {
        MetaScreenSettingsRepository.ensureLoaded()
        MetaScreenSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val watchedUiState by remember {
        WatchedRepository.ensureLoaded()
        WatchedRepository.uiState
    }.collectAsStateWithLifecycle()
    val dominantColorEnabled = isDesktop &&
        metaScreenSettings.backgroundMode == MetaScreenBackgroundMode.DominantColor
    remember {
        if (AppFeaturePolicy.downloadsEnabled) {
            DownloadsRepository.ensureLoaded()
        }
    }
    val isEpisode = seasonNumber != null && episodeNumber != null
    val clipboardManager = LocalClipboardManager.current
    val streamLinkCopiedText = stringResource(Res.string.streams_link_copied)
    val noDirectStreamLinkText = stringResource(Res.string.streams_no_direct_link)
    var streamActionsTarget by remember(videoId) { mutableStateOf<StreamActionsTarget?>(null) }
    // Plain remember: a saveable query resurfaced as a mysteriously
    // filtered list on re-entry / after process death.
    var streamSearchQuery by remember(videoId) { mutableStateOf("") }
    val downloadScope = rememberCoroutineScope()
    var preferredFilterApplied by remember(videoId) { mutableStateOf(false) }
    val episodeProgress = watchProgressUiState.progressForVideo(
        videoId = videoId,
        parentMetaId = parentMetaId,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
    )
    val storedProgress = if (startFromBeginning) {
        null
    } else {
        episodeProgress
    }
    val resumeState = resolveStreamResumeState(
        progress = episodeProgress,
        initialPositionMs = resumePositionMs,
        initialProgressFraction = resumeProgressFraction,
        startFromBeginning = startFromBeginning,
    )
    val effectiveResumePositionMs = resumeState.positionMs
    val effectiveResumeProgressFraction = resumeState.progressFraction

    LaunchedEffect(type, videoId, seasonNumber, episodeNumber, manualSelection) {
        StreamsRepository.load(
            type = type,
            videoId = videoId,
            parentMetaId = parentMetaId,
            season = seasonNumber,
            episode = episodeNumber,
            manualSelection = manualSelection,
        )
    }

    LaunchedEffect(uiState.groups, storedProgress?.providerAddonId, preferredFilterApplied) {
        val preferredAddonId = storedProgress?.providerAddonId ?: return@LaunchedEffect
        if (preferredFilterApplied) {
            // Preferred group vanished wholesale and the filter row reset
            // the selection: allow re-applying if it comes back. A manual
            // filter change (selection != preferred) keeps the latch.
            if (uiState.selectedFilter == preferredAddonId &&
                uiState.groups.none { it.addonId == preferredAddonId }
            ) {
                preferredFilterApplied = false
            }
            return@LaunchedEffect
        }
        if (uiState.groups.any { it.addonId == preferredAddonId }) {
            StreamsRepository.selectFilter(preferredAddonId)
            preferredFilterApplied = true
        }
    }

    val heroArtwork = episodeThumbnail?.takeIf { isEpisode && it.isNotBlank() }
        ?: background?.takeIf { it.isNotBlank() }
        ?: poster?.takeIf { it.isNotBlank() }
    val isEpisodeWatched = episodeProgress?.isEffectivelyCompleted == true || watchedItemKeys(
        type = parentMetaType,
        id = parentMetaId,
        season = seasonNumber,
        episode = episodeNumber,
    ).any(watchedUiState.watchedKeys::contains)
    val blurEpisodeThumbnail = metaScreenSettings.blurUnwatchedEpisodes &&
        isEpisode &&
        !isEpisodeWatched &&
        !episodeThumbnail.isNullOrBlank()
    val reloadStreams: () -> Unit = {
        StreamsRepository.reload(
            type = type,
            videoId = videoId,
            parentMetaId = parentMetaId,
            season = seasonNumber,
            episode = episodeNumber,
            manualSelection = manualSelection,
        )
    }

    if (showLoadingScreen) return

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        val isTabletLayout = maxWidth >= 768.dp

        if (isTabletLayout) {
            TabletStreamsLayout(
                isEpisode = isEpisode,
                showSearchField = streamDisplaySettings.showStreamSearch,
                searchQuery = streamSearchQuery,
                onSearchQueryChange = { streamSearchQuery = it },
                title = title,
                logo = logo,
                poster = poster,
                background = background,
                episodeThumbnail = episodeThumbnail,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                episodeTitle = episodeTitle,
                uiState = uiState,
                debridEnabled = debridSettings.canResolvePlayableLinks,
                appendInstantServiceToDefaultName = debridSettings.canResolvePlayableLinks && !debridSettings.hasCustomStreamFormatting,
                resumePositionMs = effectiveResumePositionMs,
                resumeProgressFraction = effectiveResumeProgressFraction,
                dominantColorEnabled = dominantColorEnabled,
                onStreamSelected = { stream, positionMs, progressFraction ->
                    onStreamSelected(stream, positionMs, progressFraction)
                },
                onStreamLongPress = { stream ->
                    streamActionsTarget = StreamActionsTarget(stream = stream)
                },
                onStreamSecondaryClick = { stream, position ->
                    streamActionsTarget = StreamActionsTarget(stream = stream, anchorInRoot = position)
                },
                onRefresh = reloadStreams,
            )
        } else {
            MobileStreamsLayout(
                isEpisode = isEpisode,
                showSearchField = streamDisplaySettings.showStreamSearch,
                searchQuery = streamSearchQuery,
                onSearchQueryChange = { streamSearchQuery = it },
                backgroundMode = streamDisplaySettings.backgroundMode,
                title = title,
                logo = logo,
                heroArtwork = heroArtwork,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                episodeTitle = episodeTitle,
                blurEpisodeThumbnail = blurEpisodeThumbnail,
                uiState = uiState,
                debridEnabled = debridSettings.canResolvePlayableLinks,
                appendInstantServiceToDefaultName = debridSettings.canResolvePlayableLinks && !debridSettings.hasCustomStreamFormatting,
                resumePositionMs = effectiveResumePositionMs,
                resumeProgressFraction = effectiveResumeProgressFraction,
                onStreamSelected = { stream, positionMs, progressFraction ->
                    onStreamSelected(stream, positionMs, progressFraction)
                },
                onStreamLongPress = { stream ->
                    streamActionsTarget = StreamActionsTarget(stream = stream)
                },
                onStreamSecondaryClick = { stream, position ->
                    streamActionsTarget = StreamActionsTarget(stream = stream, anchorInRoot = position)
                },
                onRefresh = reloadStreams,
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(LocalVerticalBarPadding.current)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .padding(
                    start = if (isDesktop) desktopPageHorizontalPaddingForWidth(maxWidth.value) else 12.dp,
                    top = if (isDesktop) 32.dp else 8.dp,
                ),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NuvioBackButton(
                onClick = onBack,
                modifier = if (isDesktop) Modifier else Modifier.size(40.dp),
                containerColor = if (isDesktop) {
                    Color.Black.copy(alpha = 0.34f)
                } else {
                    MaterialTheme.colorScheme.background.copy(alpha = 0.45f)
                },
                showContainerOnDesktop = true,
                contentColor = MaterialTheme.colorScheme.onBackground,
                buttonSize = if (isDesktop) 48.dp else 40.dp,
                iconSize = if (isDesktop) 24.dp else 20.dp,
            )

        }


        StreamActionsHost(
            target = streamActionsTarget,
            useDesktopContextMenu = isDesktop,
            externalPlayerSupported = AppFeaturePolicy.externalPlayerSupported &&
                playerSettings.canOpenExternally(streamActionsTarget?.stream?.behaviorHints?.proxyHeaders?.request),
            externalPlayerEnabled = AppFeaturePolicy.externalPlayerSupported && playerSettings.externalPlayerEnabled,
            showDownloadAction = AppFeaturePolicy.downloadsEnabled,
            onDismiss = { streamActionsTarget = null },
            onCopyLink = { stream ->
                val directUrl = stream.playableDirectUrl ?: stream.externalOpenUrl
                if (!directUrl.isNullOrBlank()) {
                    clipboardManager.setText(AnnotatedString(directUrl))
                    NuvioToastController.show(streamLinkCopiedText)
                } else if (DirectDebridPlaybackResolver.shouldResolveToPlayableStream(stream)) {
                    downloadScope.launch {
                        val resolved = DirectDebridPlaybackResolver.resolveToPlayableStream(
                            stream = stream,
                            season = seasonNumber,
                            episode = episodeNumber,
                        )
                        when (resolved) {
                            is DirectDebridPlayableResult.Success -> {
                                val resolvedUrl = resolved.stream.playableDirectUrl
                                if (!resolvedUrl.isNullOrBlank()) {
                                    clipboardManager.setText(AnnotatedString(resolvedUrl))
                                    NuvioToastController.show(streamLinkCopiedText)
                                } else {
                                    NuvioToastController.show(noDirectStreamLinkText)
                                }
                            }
                            else -> {
                                val message = resolved.toastMessage()
                                if (message != null) {
                                    NuvioToastController.show(message)
                                }
                            }
                        }
                    }
                } else {
                    NuvioToastController.show(noDirectStreamLinkText)
                }
            },
            onDownload = { stream ->
                fun enqueueDownload(downloadStream: StreamItem) {
                    val result = DownloadsRepository.enqueueFromStream(
                        contentType = type,
                        videoId = videoId,
                        parentMetaId = parentMetaId,
                        parentMetaType = parentMetaType,
                        title = title,
                        logo = logo,
                        poster = poster,
                        background = background,
                        seasonNumber = seasonNumber,
                        episodeNumber = episodeNumber,
                        episodeTitle = episodeTitle,
                        episodeThumbnail = episodeThumbnail,
                        stream = downloadStream,
                    )
                    NuvioToastController.show(result.toastMessage())
                }
                if (stream.needsServerPreparation) {
                    downloadScope.launch {
                        val prepared = try {
                            ServerStreams.prepareDownload(stream)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Throwable) {
                            NuvioToastController.show(error.serverDownloadMessage())
                            return@launch
                        }
                        enqueueDownload(prepared)
                    }
                } else if (DirectDebridPlaybackResolver.shouldResolveToPlayableStream(stream)) {
                    downloadScope.launch {
                        val resolved = DirectDebridPlaybackResolver.resolveToPlayableStream(
                            stream = stream,
                            season = seasonNumber,
                            episode = episodeNumber,
                        )
                        when (resolved) {
                            is DirectDebridPlayableResult.Success -> enqueueDownload(resolved.stream)
                            else -> {
                                val message = resolved.toastMessage()
                                if (message != null) {
                                    NuvioToastController.show(message)
                                }
                            }
                        }
                    }
                } else {
                    enqueueDownload(stream)
                }
            },
            onOpen = { stream, openExternally ->
                onStreamActionOpen(
                    stream,
                    openExternally,
                    effectiveResumePositionMs,
                    effectiveResumeProgressFraction,
                )
            },
        )
    }
}

@Composable
private fun MobileStreamsLayout(
    isEpisode: Boolean,
    showSearchField: Boolean,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    backgroundMode: StreamBackgroundMode,
    title: String,
    logo: String?,
    heroArtwork: String?,
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
    blurEpisodeThumbnail: Boolean,
    uiState: StreamsUiState,
    debridEnabled: Boolean,
    appendInstantServiceToDefaultName: Boolean,
    resumePositionMs: Long?,
    resumeProgressFraction: Float?,
    onStreamSelected: (stream: StreamItem, resumePositionMs: Long?, resumeProgressFraction: Float?) -> Unit,
    onStreamLongPress: (StreamItem) -> Unit,
    onStreamSecondaryClick: (StreamItem, Offset) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cinematic = backgroundMode == StreamBackgroundMode.Cinematic && heroArtwork != null
    Box(modifier = modifier.fillMaxSize()) {
        if (cinematic) {
            ArtworkBackdrop(image = rememberArtworkBackdrop(heroArtwork))
        }

        CompositionLocalProvider(LocalOnBackdrop provides cinematic) {
            Column(modifier = Modifier.fillMaxSize()) {
                if (isEpisode && seasonNumber != null && episodeNumber != null) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        EpisodeHeaderArtwork(
                            imageUrl = heroArtwork,
                            cinematic = cinematic,
                            blurred = blurEpisodeThumbnail,
                            modifier = Modifier.matchParentSize(),
                        )
                        EpisodeHeroBlock(
                            seasonNumber = seasonNumber,
                            episodeNumber = episodeNumber,
                            episodeTitle = episodeTitle ?: title,
                            showTitle = title,
                        )
                    }
                } else {
                    MovieHeroBlock(
                        title = title,
                        logo = logo,
                    )
                }
                if ((resumePositionMs != null && resumePositionMs > 0L) || (resumeProgressFraction != null && resumeProgressFraction > 0f)) {
                    ResumeBanner(
                        positionMs = resumePositionMs,
                        progressFraction = resumeProgressFraction,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
                ProviderFilterRow(
                    groups = uiState.groups,
                    selectedFilter = uiState.selectedFilter,
                    onFilterSelected = { addonId -> StreamsRepository.selectFilter(addonId) },
                    onRefresh = onRefresh,
                )
                val smartSettings by remember {
                    SmartStreamSettingsRepository.ensureLoaded()
                    SmartStreamSettingsRepository.state
                }.collectAsStateWithLifecycle()
                // Search filtering composes with smart sorting: the smart
                // ranking and the "Play best" pick only ever see the
                // search/provider-filtered list.
                val searchResult = rememberStreamSearchResult(uiState, searchQuery, showSearchField)
                val smartStreams = if (smartSettings.smartSorting) {
                    rememberSmartStreams(
                        listState = searchResult.uiState,
                        allState = uiState,
                        debridEnabled = debridEnabled,
                        isEpisode = isEpisode,
                        intentKey = searchQuery,
                    ).also { state ->
                        SmartStreamControls(
                            state = state,
                            onPlay = { stream -> onStreamSelected(stream, resumePositionMs, resumeProgressFraction) },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                } else {
                    null
                }
                if (showSearchField) {
                    StreamSearchField(
                        query = searchQuery,
                        onQueryChange = onSearchQueryChange,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
                val listUiState = searchResult
                if (listUiState.isEmptyBecauseOfSearch) {
                    StreamSearchEmptyBlock(modifier = Modifier.weight(1f))
                    return@Column
                }
                if (smartStreams?.result?.emptyBecauseOfFilters == true) {
                    SmartFiltersEmptyBlock(modifier = Modifier.weight(1f))
                    return@Column
                }
                StreamList(
                    uiState = smartStreams?.result?.listState ?: listUiState.uiState,
                    smartStreams = smartStreams?.result?.sortedStreams,
                    bestStream = smartStreams?.result?.best?.stream,
                    debridEnabled = debridEnabled,
                    appendInstantServiceToDefaultName = appendInstantServiceToDefaultName,
                    onStreamSelected = onStreamSelected,
                    onStreamLongPress = onStreamLongPress,
                    onStreamSecondaryClick = onStreamSecondaryClick,
                    resumePositionMs = resumePositionMs,
                    resumeProgressFraction = resumeProgressFraction,
                    onRefresh = onRefresh,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

internal data class StreamResumeState(
    val positionMs: Long? = null,
    val progressFraction: Float? = null,
)

internal fun resolveStreamResumeState(
    progress: WatchProgressEntry?,
    initialPositionMs: Long?,
    initialProgressFraction: Float?,
    startFromBeginning: Boolean,
): StreamResumeState {
    if (startFromBeginning || progress?.isResumable == false) return StreamResumeState()
    val fraction = (if (progress != null) progress.progressPercent?.div(100f) else initialProgressFraction)
        ?.takeIf { it > 0f }?.coerceIn(0f, 1f)
    val position = if (fraction != null) null
        else (progress?.lastPositionMs ?: initialPositionMs)?.takeIf { it > 0L }
    return StreamResumeState(positionMs = position, progressFraction = fraction)
}

@Composable
internal fun ResumeBanner(
    positionMs: Long?,
    progressFraction: Float? = null,
    modifier: Modifier = Modifier,
) {
    val resumeText = when {
        progressFraction != null && progressFraction > 0f -> stringResource(
            Res.string.streams_resume_from_percent,
            (progressFraction * 100f).roundToInt(),
        )
        positionMs != null && positionMs > 0L -> stringResource(
            Res.string.streams_resume_from_time,
            positionMs.toPlaybackClock(),
        )
        else -> null
    } ?: return

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(backdropControlColor(MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(
            text = resumeText,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

// ---------------------------------------------------------------------------
// Movie Hero
// ---------------------------------------------------------------------------

@Composable
private fun MovieHeroBlock(
    title: String,
    logo: String?,
    modifier: Modifier = Modifier,
) {
    var logoLoadError by remember(logo) { mutableStateOf(false) }
    val logoUrl = logo?.takeIf { it.isNotBlank() }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(centeredVerticalBarPadding())
            .height(140.dp)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
        contentAlignment = Alignment.Center,
    ) {
        if (logoUrl != null && !logoLoadError) {
            AsyncImage(
                model = logoUrl,
                contentDescription = title,
                modifier = Modifier
                    .height(80.dp)
                    .fillMaxWidth(0.85f),
                contentScale = ContentScale.Fit,
                onError = { logoLoadError = true },
            )
        } else {
            Text(
                text = title,
                style = MaterialTheme.typography.displayLarge.copy(
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-0.5).sp,
                ),
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
    }
}

@Composable
private fun EpisodeHeaderArtwork(
    imageUrl: String?,
    cinematic: Boolean,
    blurred: Boolean,
    modifier: Modifier,
) {
    if (cinematic && blurred) return
    Box(modifier = if (cinematic) modifier.featherArtwork() else modifier) {
        if (imageUrl != null) {
            AsyncImage(
                model = imageUrl,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (blurred) Modifier.blur(18.dp) else Modifier),
                contentScale = ContentScale.Crop,
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = if (cinematic) 0.34f else 0.1f)),
        )

        if (!cinematic) {
            val background = MaterialTheme.colorScheme.background
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.58f to Color.Transparent,
                            0.8f to Color.Black.copy(alpha = 0.42f),
                            0.93f to background.copy(alpha = 0.84f),
                            1.0f to background,
                        ),
                    ),
            )
        }
    }
}

@Composable
private fun EpisodeHeroBlock(
    seasonNumber: Int,
    episodeNumber: Int,
    episodeTitle: String,
    showTitle: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(220.dp)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
            .padding(LocalVerticalBarPadding.current)
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
        verticalArrangement = Arrangement.Bottom,
    ) {
        Text(
            text = stringResource(Res.string.streams_episode_badge, seasonNumber, episodeNumber),
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = localizedEpisodeTitle(episodeTitle, episodeNumber) ?: episodeTitle,
            style = MaterialTheme.typography.titleLarge.copy(
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = showTitle,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// ---------------------------------------------------------------------------
// Stream List
// ---------------------------------------------------------------------------

private const val STREAM_CONTENT_TYPE_LOADING = "streams_loading"
private const val STREAM_CONTENT_TYPE_EMPTY = "streams_empty"
private const val STREAM_CONTENT_TYPE_SECTION_HEADER = "streams_section_header"
private const val STREAM_CONTENT_TYPE_SOURCE_HEADER = "streams_source_header"
private const val STREAM_CONTENT_TYPE_STREAM = "streams_stream"
private const val STREAM_CONTENT_TYPE_FOOTER_LOADING = "streams_footer_loading"
private const val STREAM_CONTENT_TYPE_BOTTOM_SPACER = "streams_bottom_spacer"

private data class StreamSectionRenderModel(
    val sectionKey: String,
    val group: AddonStreamGroup,
    val sources: List<StreamSourceRenderModel>,
    val showSourceHeaders: Boolean,
)

private data class StreamSourceRenderModel(
    val sourceKey: String,
    val sourceName: String,
    val pinTarget: PinTarget?,
    val streams: List<StreamCardRenderModel>,
)

private data class StreamCardRenderModel(
    val lazyKey: String,
    val stream: StreamItem,
)

@Composable
internal fun StreamList(
    uiState: StreamsUiState,
    debridEnabled: Boolean,
    appendInstantServiceToDefaultName: Boolean,
    onStreamSelected: (stream: StreamItem, resumePositionMs: Long?, resumeProgressFraction: Float?) -> Unit,
    onStreamLongPress: (StreamItem) -> Unit,
    onStreamSecondaryClick: (StreamItem, Offset) -> Unit,
    resumePositionMs: Long?,
    resumeProgressFraction: Float?,
    modifier: Modifier = Modifier,
    smartStreams: List<StreamItem>? = null,
    bestStream: StreamItem? = null,
    onRefresh: (() -> Unit)? = null,
) {
    // filteredGroups allocates a new list when a filter is selected;
    // unremembered it invalidated every downstream remember per recomposition.
    val filteredGroups = remember(uiState.groups, uiState.selectedFilter) { uiState.filteredGroups }
    val hasGroups = filteredGroups.isNotEmpty()
    val hasAnyStreams = filteredGroups.any { it.streams.isNotEmpty() }
    val anyLoading = filteredGroups.any { it.isLoading }
    val pinnedSourceIds by rememberPinnedStreamSourceIds()
    // Smart sorting replaces the grouped presentation with one ranked list;
    // pins are honoured inside that ranking (pinned sources lead, after
    // downloaded copies). Addon-order mode leaves smartStreams null, so
    // grouped pin-splitting applies there instead.
    val pinnedFirst = remember(filteredGroups, pinnedSourceIds, smartStreams) {
        if (smartStreams != null) {
            PinnedFirstStreamGroups(emptyList(), emptyList())
        } else {
            splitPinnedSources(filteredGroups, pinnedSourceIds)
        }
    }
    // Reuse render models for groups whose identity did not change, so a
    // badge batch in one group does not rebuild keys/models for every
    // stream on the main thread (streams-perf C5).
    val sectionModelCache = remember {
        mutableMapOf<String, Pair<AddonStreamGroup, StreamSectionRenderModel>>()
    }
    val pinnedSections = remember(pinnedFirst.pinnedGroups) {
        buildStreamSectionRenderModels(pinnedFirst.pinnedGroups, keyPrefix = "pinned:", cache = sectionModelCache)
    }
    val streamSections = remember(pinnedFirst.remainingGroups) {
        buildStreamSectionRenderModels(pinnedFirst.remainingGroups, cache = sectionModelCache)
    }
    val smartKeyedStreams = remember(smartStreams) {
        smartStreams?.withDuplicateSafeLazyKeys { stream ->
            streamCardRenderKey(sectionKey = "smart", sourceName = stream.addonName, stream = stream)
        }
    }
    val torrentNotSupportedText = stringResource(Res.string.streams_torrent_not_supported)
    val listState = rememberLazyListState()
    val fetchingText = stringResource(Res.string.streams_fetching)
    val findingStreamsText = stringResource(Res.string.streams_finding_streams)
    val checkingMoreAddonsText = stringResource(Res.string.streams_checking_more_addons)
    val formatStreamSize = rememberStreamSizeLabelFormat()
    val sharedStream = LocalSharedStream.current
    val streamBadgeSettings by remember {
        StreamBadgeSettingsRepository.ensureLoaded()
        StreamBadgeSettingsRepository.uiState
    }.collectAsStateWithLifecycle()

    // As on TV, picking another addon filter starts at the top of its results. Only a change of
    // filter does it, so the position kept when coming back from the player stays.
    var shownFilter by remember { mutableStateOf(uiState.selectedFilter) }
    LaunchedEffect(uiState.selectedFilter) {
        if (uiState.selectedFilter == shownFilter) return@LaunchedEffect
        shownFilter = uiState.selectedFilter
        listState.scrollToItem(0)
    }

    CompositionLocalProvider(LocalStreamSizeLabelFormat provides formatStreamSize) {
    Box(modifier = modifier.fillMaxWidth()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .nuvioDesktopDragScroll(listState, Orientation.Vertical),
            contentPadding = PaddingValues(
                horizontal = 12.dp,
                vertical = 12.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            sharedStream?.let { shared ->
                item(key = "shared_stream") {
                    Column {
                        StreamSectionHeader(
                            addonName = shared.label,
                            isLoading = false,
                            fetchingText = fetchingText,
                        )
                        StreamCard(
                            stream = shared.stream,
                            enabled = true,
                            appendInstantServiceToDefaultName = false,
                            showFileSizeBadges = streamBadgeSettings.showFileSizeBadges,
                            showAddonLogo = streamBadgeSettings.showAddonLogo,
                            badgePlacement = streamBadgeSettings.badgePlacement,
                            onClick = { onStreamSelected(shared.stream, resumePositionMs, resumeProgressFraction) },
                            outlined = true,
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                    }
                }
            }
            when {
                hasGroups && anyLoading && !hasAnyStreams -> {
                    item(
                        key = "streams_loading",
                        contentType = STREAM_CONTENT_TYPE_LOADING,
                    ) {
                        LoadingStateBlock(findingStreamsText = findingStreamsText)
                    }
                }

                !hasAnyStreams && !uiState.isAnyLoading -> {
                    item(
                        key = "streams_empty",
                        contentType = STREAM_CONTENT_TYPE_EMPTY,
                    ) {
                        EmptyStateBlock(
                            reason = if (
                                filteredGroups.any { !it.error.isNullOrBlank() } &&
                                uiState.selectedFilter != null
                            ) {
                                StreamsEmptyStateReason.StreamFetchFailed
                            } else {
                                uiState.emptyStateReason
                            },
                            onRetry = onRefresh,
                        )
                    }
                }

                else -> {
                    pinnedSections.forEach { section ->
                        streamSection(
                            section = section,
                            showHeader = true,
                            debridEnabled = debridEnabled,
                            appendInstantServiceToDefaultName = appendInstantServiceToDefaultName,
                            showFileSizeBadges = streamBadgeSettings.showFileSizeBadges,
                            showAddonLogo = streamBadgeSettings.showAddonLogo,
                            badgePlacement = streamBadgeSettings.badgePlacement,
                            torrentNotSupportedText = torrentNotSupportedText,
                            fetchingText = fetchingText,
                            onStreamSelected = onStreamSelected,
                            onStreamLongPress = onStreamLongPress,
                            onStreamSecondaryClick = onStreamSecondaryClick,
                            resumePositionMs = resumePositionMs,
                            resumeProgressFraction = resumeProgressFraction,
                        )
                    }
                    streamSections.forEach { section ->
                        streamSection(
                            section = section,
                            showHeader = uiState.selectedFilter == null,
                            debridEnabled = debridEnabled,
                            appendInstantServiceToDefaultName = appendInstantServiceToDefaultName,
                            showFileSizeBadges = streamBadgeSettings.showFileSizeBadges,
                            showAddonLogo = streamBadgeSettings.showAddonLogo,
                            badgePlacement = streamBadgeSettings.badgePlacement,
                            torrentNotSupportedText = torrentNotSupportedText,
                            fetchingText = fetchingText,
                            onStreamSelected = onStreamSelected,
                            onStreamLongPress = onStreamLongPress,
                            onStreamSecondaryClick = onStreamSecondaryClick,
                            resumePositionMs = resumePositionMs,
                            resumeProgressFraction = resumeProgressFraction,
                        )
                    }
                    if (smartKeyedStreams != null) {
                        smartSortedStreamSection(
                            keyedStreams = smartKeyedStreams,
                            bestStream = bestStream,
                            debridEnabled = debridEnabled,
                            appendInstantServiceToDefaultName = appendInstantServiceToDefaultName,
                            showFileSizeBadges = streamBadgeSettings.showFileSizeBadges,
                            showAddonLogo = streamBadgeSettings.showAddonLogo,
                            badgePlacement = streamBadgeSettings.badgePlacement,
                            torrentNotSupportedText = torrentNotSupportedText,
                            onStreamSelected = onStreamSelected,
                            onStreamLongPress = onStreamLongPress,
                            onStreamSecondaryClick = onStreamSecondaryClick,
                            resumePositionMs = resumePositionMs,
                            resumeProgressFraction = resumeProgressFraction,
                        )
                    }
                    if (anyLoading) {
                        item(
                            key = "streams_footer_loading",
                            contentType = STREAM_CONTENT_TYPE_FOOTER_LOADING,
                        ) {
                            FooterLoadingBlock(checkingMoreAddonsText = checkingMoreAddonsText)
                        }
                    }
                    item(
                        key = "streams_bottom_spacer",
                        contentType = STREAM_CONTENT_TYPE_BOTTOM_SPACER,
                    ) {
                        Spacer(modifier = Modifier.height(nuvioSafeBottomPadding(80.dp)))
                    }
                }
            }
        }
        NuvioDesktopVerticalScrollbar(
            state = listState,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .padding(vertical = 8.dp, horizontal = 4.dp),
        )
    }
    }
}

private fun buildStreamSectionRenderModels(
    groups: List<AddonStreamGroup>,
    keyPrefix: String = "",
    cache: MutableMap<String, Pair<AddonStreamGroup, StreamSectionRenderModel>>? = null,
): List<StreamSectionRenderModel> =
    groups
        .withDuplicateSafeLazyKeys { group -> keyPrefix + streamSectionRenderKey(group) }
        .map { keyedGroup ->
            val group = keyedGroup.value
            val sectionKey = keyedGroup.lazyKey.toString()
            cache?.get(sectionKey)?.takeIf { it.first === group }?.let { return@map it.second }
            val streamsBySource = group.streams.groupBy(::streamSourceName)
            val sortedSources = streamsBySource.keys.sortedBy { it.lowercase() }

            StreamSectionRenderModel(
                sectionKey = sectionKey,
                group = group,
                sources = sortedSources.map { sourceName ->
                    val sourceStreams = streamsBySource[sourceName].orEmpty()
                    StreamSourceRenderModel(
                        sourceKey = streamSourceRenderKey(sectionKey = sectionKey, sourceName = sourceName),
                        sourceName = sourceName,
                        pinTarget = PinTarget(
                            key = PinnedStreamSourcesRepository.sourceKeyFor(
                                addonId = group.addonId,
                                sourceName = sourceStreams.firstOrNull()?.sourceName,
                            ),
                            label = sourceName,
                        ).takeIf {
                            !group.addonId.startsWith("debrid:") &&
                                group.addonId != DOWNLOADED_ADDON_ID &&
                                sourceStreams.none { stream ->
                                    stream.isAddonDebridCandidate && stream.isDirectDebridStream
                                }
                        },
                        streams = streamsBySource[sourceName]
                            .orEmpty()
                            .withDuplicateSafeLazyKeys { stream ->
                                streamCardRenderKey(
                                    sectionKey = sectionKey,
                                    sourceName = sourceName,
                                    stream = stream,
                                )
                            }
                            .map { keyedStream ->
                                StreamCardRenderModel(
                                    lazyKey = keyedStream.lazyKey.toString(),
                                    stream = keyedStream.value,
                                )
                            },
                    )
                },
                showSourceHeaders = sortedSources.size > 1,
            ).also { model -> cache?.put(sectionKey, group to model) }
        }

private fun LazyListScope.streamSection(
    section: StreamSectionRenderModel,
    showHeader: Boolean,
    debridEnabled: Boolean,
    appendInstantServiceToDefaultName: Boolean,
    showFileSizeBadges: Boolean,
    showAddonLogo: Boolean,
    badgePlacement: StreamBadgePlacement,
    torrentNotSupportedText: String,
    fetchingText: String,
    onStreamSelected: (stream: StreamItem, resumePositionMs: Long?, resumeProgressFraction: Float?) -> Unit,
    onStreamLongPress: (StreamItem) -> Unit,
    onStreamSecondaryClick: (StreamItem, Offset) -> Unit,
    resumePositionMs: Long?,
    resumeProgressFraction: Float?,
) {
    val group = section.group
    if (group.streams.isEmpty() && !group.isLoading) return

    if (showHeader) {
        item(
            key = "stream_section_header_${section.sectionKey}",
            contentType = STREAM_CONTENT_TYPE_SECTION_HEADER,
        ) {
            StreamSectionHeader(
                addonName = group.addonName,
                isLoading = group.isLoading,
                fetchingText = fetchingText,
                pinTarget = group.soleSourcePin(),
            )
        }
    }

    section.sources.forEach { source ->
        if (section.showSourceHeaders) {
            item(
                key = source.sourceKey,
                contentType = STREAM_CONTENT_TYPE_SOURCE_HEADER,
            ) {
                StreamSourceHeader(sourceName = source.sourceName, pinTarget = source.pinTarget)
            }
        }

        items(
            items = source.streams,
            key = { renderItem -> renderItem.lazyKey },
            contentType = { STREAM_CONTENT_TYPE_STREAM },
        ) { renderItem ->
            val stream = renderItem.stream
            val isSelectable = stream.isSelectableForPlayback(debridEnabled)
            val isUnsupportedTorrentStream =
                stream.needsLocalDebridResolve &&
                    !AppFeaturePolicy.p2pEnabled &&
                    !(debridEnabled && stream.isAddonDebridCandidate)
            StreamCard(
                stream = stream,
                enabled = isSelectable || isUnsupportedTorrentStream,
                actionsEnabled = true,
                appendInstantServiceToDefaultName = appendInstantServiceToDefaultName,
                showFileSizeBadges = showFileSizeBadges,
                showAddonLogo = showAddonLogo,
                badgePlacement = badgePlacement,
                onClick = {
                    if (isSelectable) {
                        onStreamSelected(stream, resumePositionMs, resumeProgressFraction)
                    } else if (isUnsupportedTorrentStream) {
                        NuvioToastController.show(torrentNotSupportedText)
                    }
                },
                // Always offer the actions menu; rows inside are gated by
                // capability (pin/download/external must stay reachable for
                // plugin torrents, Usenet, server, cloud and YouTube
                // streams, which have no direct URL until prepared).
                onLongClick = { onStreamLongPress(stream) },
                onSecondaryClick = { position -> onStreamSecondaryClick(stream, position) },
            )
            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

internal data class PinnedFirstStreamGroups(
    val pinnedGroups: List<AddonStreamGroup>,
    val remainingGroups: List<AddonStreamGroup>,
)

/**
 * Lifts pinned sources (a whole addon, or one sub-source of a plugin group) above the
 * rest, in the order they were pinned. Downloaded copies always stay on top. Runs on
 * the already search-filtered groups, so pinning and searching compose; ordering inside
 * each list is otherwise untouched.
 */
internal fun splitPinnedSources(
    groups: List<AddonStreamGroup>,
    pinnedSourceIds: List<String>,
): PinnedFirstStreamGroups {
    val (downloaded, nonDownloaded) = groups.partition { it.isLocalDownload }
    if (pinnedSourceIds.isEmpty()) return PinnedFirstStreamGroups(downloaded, nonDownloaded)

    val pinnedRank = HashMap<String, Int>(pinnedSourceIds.size)
    pinnedSourceIds.forEachIndexed { index, key ->
        if (key !in pinnedRank) pinnedRank[key] = index
    }

    val pinned = mutableListOf<Pair<Int, AddonStreamGroup>>()
    val remaining = mutableListOf<AddonStreamGroup>()

    nonDownloaded.forEach { group ->
        val isDebridGroup = group.addonId.startsWith("debrid:")
        val pinnedStreams = if (isDebridGroup) {
            emptyMap()
        } else {
            group.streams
                .filterNot { stream -> stream.isAddonDebridCandidate && stream.isDirectDebridStream }
                .groupBy { stream ->
                    PinnedStreamSourcesRepository.sourceKeyFor(
                        addonId = group.addonId,
                        sourceName = stream.sourceName,
                    )
                }
                .filterKeys { key -> key in pinnedRank }
        }

        if (pinnedStreams.isEmpty()) {
            remaining += group
            return@forEach
        }

        val pinnedUrls = pinnedStreams.values.flatten().toSet()
        pinnedStreams.forEach { (key, streams) ->
            pinned += pinnedRank.getValue(key) to group.copy(
                addonName = streams.firstOrNull()?.sourceName?.takeIf { it.isNotBlank() }
                    ?: group.addonName,
                streams = streams,
                isLoading = false,
                error = null,
            )
        }

        val leftovers = group.streams.filterNot { it in pinnedUrls }
        if (leftovers.isNotEmpty() || group.isLoading) {
            remaining += group.copy(streams = leftovers)
        }
    }

    return PinnedFirstStreamGroups(
        pinnedGroups = downloaded + pinned.sortedBy { it.first }.map { it.second },
        remainingGroups = remaining,
    )
}

internal fun streamSectionRenderKey(group: AddonStreamGroup): String = buildString {
    append("stream_section")
    appendLazyKeyPart(group.addonId.takeIf { it.isNotBlank() } ?: group.addonName)
}

private fun streamSourceName(stream: StreamItem): String =
    stream.sourceName?.takeIf { it.isNotBlank() } ?: stream.addonName

private fun streamSourceRenderKey(
    sectionKey: String,
    sourceName: String,
): String = buildString {
    append("stream_source")
    appendLazyKeyPart(sectionKey)
    appendLazyKeyPart(sourceName)
}

internal fun streamCardRenderKey(
    sectionKey: String,
    sourceName: String,
    stream: StreamItem,
): String = buildString {
    append("stream_card")
    appendLazyKeyPart(sectionKey)
    appendLazyKeyPart(sourceName)
    appendLazyKeyPart(stream.url ?: stream.infoHash ?: stream.clientResolve?.infoHash ?: stream.streamLabel)
    appendLazyKeyPart(stream.fileIdx)
    appendLazyKeyPart(stream.externalUrl)
}

private fun StringBuilder.appendLazyKeyPart(value: Any?) {
    val text = value?.toString()?.trim().orEmpty()
    append(':')
    append(text.length)
    append(':')
    append(text)
}

// ---------------------------------------------------------------------------
// Stream Section Header
// ---------------------------------------------------------------------------

@Composable
private fun StreamSectionHeader(
    addonName: String,
    isLoading: Boolean,
    fetchingText: String,
    modifier: Modifier = Modifier,
    pinTarget: PinTarget? = null,
) {
    var pinSheetVisible by remember(pinTarget?.key) { mutableStateOf(false) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(
                // Enter/controller-A/click opens the pin sheet; previously the header
                // was a dead focus stop (only long-press/right-click did anything).
                onClick = { if (pinTarget != null) pinSheetVisible = true },
                onLongClick = { if (pinTarget != null) pinSheetVisible = true },
            )
            .secondaryClick(if (pinTarget != null) ({ pinSheetVisible = true }) else null)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = addonName,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.9f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AnimatedVisibility(visible = isLoading, enter = fadeIn(), exit = fadeOut()) {
                Text(
                    text = fetchingText,
                    modifier = Modifier.shimmer(),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (pinTarget != null) {
                PinSourceButton(pinTarget = pinTarget)
            }
        }
    }

    StreamSourcePinSheet(
        target = pinTarget?.takeIf { pinSheetVisible },
        onDismiss = { pinSheetVisible = false },
    )
}

@Composable
private fun StreamSourceHeader(
    sourceName: String,
    modifier: Modifier = Modifier,
    pinTarget: PinTarget? = null,
) {
    var pinSheetVisible by remember(pinTarget?.key) { mutableStateOf(false) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(
                // Enter/controller-A/click opens the pin sheet; previously the header
                // was a dead focus stop (only long-press/right-click did anything).
                onClick = { if (pinTarget != null) pinSheetVisible = true },
                onLongClick = { if (pinTarget != null) pinSheetVisible = true },
            )
            .secondaryClick(if (pinTarget != null) ({ pinSheetVisible = true }) else null)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = sourceName,
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.2.sp,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (pinTarget != null) {
            PinSourceButton(pinTarget = pinTarget)
        }
    }

    StreamSourcePinSheet(
        target = pinTarget?.takeIf { pinSheetVisible },
        onDismiss = { pinSheetVisible = false },
    )
}

/** Desktop pin affordance on a source header: click toggles pinning directly. */
@Composable
private fun PinSourceButton(pinTarget: PinTarget) {
    val pinnedSourceIds by rememberPinnedStreamSourceIds()
    val isPinned = pinTarget.key in pinnedSourceIds
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    Box(
        modifier = Modifier
            // 40dp finger target (was 28dp hover-only) with a visible focus ring.
            .size(40.dp)
            .nuvioFocusBorder(RoundedCornerShape(8.dp))
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (isHovered || isFocused) {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f)
                } else {
                    Color.Transparent
                },
            )
            .hoverable(interactionSource)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
            ) {
                PinnedStreamSourcesRepository.setPinned(pinTarget.key, !isPinned)
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.PushPin,
            contentDescription = stringResource(
                if (isPinned) Res.string.streams_unpin_source else Res.string.streams_pin_source,
            ),
            tint = if (isPinned) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (isHovered || isFocused) 0.9f else 0.45f)
            },
            modifier = Modifier.size(18.dp),
        )
    }
}

private data class StreamActionsTarget(
    val stream: StreamItem,
    val anchorInRoot: Offset? = null,
)

// Copy needs a URL now or a debrid resolve that produces one; download
// needs a direct URL, a torrent hash, a preparable server stream, or a
// debrid resolve. Other classes (cloud/Usenet/YouTube/external) still get
// the menu for pin/open, just without rows that could only toast an error.
private val StreamItem.canCopyLink: Boolean
    get() = playableDirectUrl != null || externalOpenUrl != null ||
        DirectDebridPlaybackResolver.shouldResolveToPlayableStream(this)

private val StreamItem.canDownload: Boolean
    get() = playableDirectUrl != null || p2pInfoHash != null || needsServerPreparation ||
        DirectDebridPlaybackResolver.shouldResolveToPlayableStream(this)

@Composable
private fun StreamActionsHost(
    target: StreamActionsTarget?,
    useDesktopContextMenu: Boolean,
    externalPlayerSupported: Boolean,
    externalPlayerEnabled: Boolean,
    showDownloadAction: Boolean,
    onDismiss: () -> Unit,
    onCopyLink: (StreamItem) -> Unit,
    onDownload: (StreamItem) -> Unit,
    onOpen: (StreamItem, openExternally: Boolean) -> Unit,
) {
    if (target == null) return

    val anchor = target.anchorInRoot
    if (useDesktopContextMenu && anchor != null) {
        DesktopStreamActionsMenu(
            stream = target.stream,
            anchorInRoot = anchor,
            externalPlayerSupported = externalPlayerSupported,
            externalPlayerEnabled = externalPlayerEnabled,
            showDownloadAction = showDownloadAction,
            onDismiss = onDismiss,
            onCopyLink = onCopyLink,
            onDownload = onDownload,
            onOpen = onOpen,
        )
    } else {
        StreamActionsSheet(
            stream = target.stream,
            externalPlayerSupported = externalPlayerSupported,
            externalPlayerEnabled = externalPlayerEnabled,
            showDownloadAction = showDownloadAction,
            onDismiss = onDismiss,
            onCopyLink = onCopyLink,
            onDownload = onDownload,
            onOpen = onOpen,
        )
    }
}

private data class DesktopStreamAction(
    val icon: ImageVector,
    val title: String,
    val onClick: () -> Unit,
)

@Composable
private fun DesktopStreamActionsMenu(
    stream: StreamItem,
    anchorInRoot: Offset,
    externalPlayerSupported: Boolean,
    externalPlayerEnabled: Boolean,
    showDownloadAction: Boolean,
    onDismiss: () -> Unit,
    onCopyLink: (StreamItem) -> Unit,
    onDownload: (StreamItem) -> Unit,
    onOpen: (StreamItem, openExternally: Boolean) -> Unit,
) {
    val density = LocalDensity.current
    val edgeMarginPx = with(density) { 8.dp.roundToPx() }
    val menuShape = RoundedCornerShape(8.dp)
    val pinnedSourceIds by rememberPinnedStreamSourceIds()
    val pinSourceKey = PinnedStreamSourcesRepository.sourceKeyFor(stream)
    val isSourcePinned = pinSourceKey in pinnedSourceIds
    val actions = buildList {
        if (stream.addonId.isNotBlank() && !stream.isDirectDebridStream && !stream.isLocalDownload) {
            add(
                DesktopStreamAction(
                    icon = Icons.Rounded.PushPin,
                    title = stringResource(
                        if (isSourcePinned) Res.string.streams_unpin_source else Res.string.streams_pin_source,
                    ),
                    onClick = { PinnedStreamSourcesRepository.setPinned(pinSourceKey, !isSourcePinned) },
                ),
            )
        }
        if (stream.canCopyLink) add(
            DesktopStreamAction(
                icon = Icons.Rounded.ContentCopy,
                title = stringResource(Res.string.streams_copy_link),
                onClick = { onCopyLink(stream) },
            ),
        )
        // Torrent streams included: the engine's local URL is handed over
        // under a keep-alive lease until the external player exits.
        if (externalPlayerSupported && stream.behaviorHints.clearKeys == null && stream.serverTarget == null &&
            !stream.shouldOpenExternally
        ) {
            add(
                DesktopStreamAction(
                    icon = Icons.AutoMirrored.Rounded.OpenInNew,
                    title = stringResource(
                        if (externalPlayerEnabled) {
                            Res.string.streams_open_internal_player
                        } else {
                            Res.string.streams_open_external_player
                        },
                    ),
                    onClick = { onOpen(stream, !externalPlayerEnabled) },
                ),
            )
        }
        if (showDownloadAction && stream.canDownload) {
            add(
                DesktopStreamAction(
                    icon = Icons.Rounded.Download,
                    title = stringResource(Res.string.streams_download_file),
                    onClick = { onDownload(stream) },
                ),
            )
        }
    }

    Popup(
        popupPositionProvider = remember(anchorInRoot, edgeMarginPx) {
            StreamActionsPopupPositionProvider(
                pointerPosition = IntOffset(
                    x = anchorInRoot.x.roundToInt(),
                    y = anchorInRoot.y.roundToInt(),
                ),
                edgeMarginPx = edgeMarginPx,
            )
        },
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Column(
            modifier = Modifier
                .platformTouchScroll()
                .width(244.dp)
                .shadow(elevation = 14.dp, shape = menuShape)
                .clip(menuShape)
                .background(MaterialTheme.colorScheme.surface)
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    shape = menuShape,
                )
                .padding(4.dp),
        ) {
            actions.forEach { action ->
                DesktopStreamActionRow(
                    action = action,
                    onSelected = {
                        onDismiss()
                        action.onClick()
                    },
                )
            }
        }
    }
}

@Composable
private fun DesktopStreamActionRow(
    action: DesktopStreamAction,
    onSelected: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val rowShape = RoundedCornerShape(5.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(rowShape)
            .background(
                if (isHovered) {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f)
                } else {
                    Color.Transparent
                },
            )
            .hoverable(interactionSource)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onSelected,
            )
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = action.icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(17.dp),
        )
        Text(
            text = action.title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal class StreamActionsPopupPositionProvider(
    private val pointerPosition: IntOffset,
    private val edgeMarginPx: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = IntOffset(
        x = positionContextMenuAxis(
            pointer = pointerPosition.x,
            popupExtent = popupContentSize.width,
            windowExtent = windowSize.width,
            edgeMargin = edgeMarginPx,
        ),
        y = positionContextMenuAxis(
            pointer = pointerPosition.y,
            popupExtent = popupContentSize.height,
            windowExtent = windowSize.height,
            edgeMargin = edgeMarginPx,
        ),
    )
}

internal fun positionContextMenuAxis(
    pointer: Int,
    popupExtent: Int,
    windowExtent: Int,
    edgeMargin: Int,
): Int {
    val minimum = edgeMargin
    val maximum = (windowExtent - popupExtent - edgeMargin).coerceAtLeast(minimum)
    val preferred = if (pointer + popupExtent <= windowExtent - edgeMargin) {
        pointer
    } else {
        pointer - popupExtent
    }
    return preferred.coerceIn(minimum, maximum)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StreamActionsSheet(
    stream: StreamItem?,
    externalPlayerSupported: Boolean,
    externalPlayerEnabled: Boolean,
    showDownloadAction: Boolean,
    onDismiss: () -> Unit,
    onCopyLink: (StreamItem) -> Unit,
    onDownload: (StreamItem) -> Unit,
    onOpen: (StreamItem, openExternally: Boolean) -> Unit,
) {
    if (stream == null) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()

    NuvioModalBottomSheet(
        onDismissRequest = {
            coroutineScope.launch {
                dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
            }
        },
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = nuvioSafeBottomPadding(16.dp)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stream.streamLabel,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                stream.streamSubtitle
                    ?.takeIf { it.isNotBlank() }
                    ?.let { subtitle ->
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
            }

            if (stream.addonId.isNotBlank() && !stream.isDirectDebridStream && !stream.isLocalDownload) {
                val pinnedSourceIds by rememberPinnedStreamSourceIds()
                val sourceKey = PinnedStreamSourcesRepository.sourceKeyFor(stream)
                val isPinned = sourceKey in pinnedSourceIds
                NuvioBottomSheetDivider()
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.PushPin,
                    title = stringResource(
                        if (isPinned) Res.string.streams_unpin_source else Res.string.streams_pin_source,
                    ),
                    onClick = {
                        PinnedStreamSourcesRepository.setPinned(sourceKey, !isPinned)
                        coroutineScope.launch {
                            dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
                        }
                    },
                )
            }

            if (stream.canCopyLink) {
                NuvioBottomSheetDivider()
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.ContentCopy,
                    title = stringResource(Res.string.streams_copy_link),
                    onClick = {
                        onCopyLink(stream)
                        coroutineScope.launch {
                            dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
                        }
                    },
                )
            }
            if (externalPlayerSupported && stream.behaviorHints.clearKeys == null &&
                stream.serverTarget == null && !stream.shouldOpenExternally
            ) {
                NuvioBottomSheetActionRow(
                    icon = Icons.AutoMirrored.Rounded.OpenInNew,
                    title = stringResource(
                        if (externalPlayerEnabled) {
                            Res.string.streams_open_internal_player
                        } else {
                            Res.string.streams_open_external_player
                        },
                    ),
                    onClick = {
                        onOpen(stream, !externalPlayerEnabled)
                        coroutineScope.launch {
                            dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
                        }
                    },
                )
            }
            if (showDownloadAction && stream.canDownload) {
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.Download,
                    title = stringResource(Res.string.streams_download_file),
                    onClick = {
                        onDownload(stream)
                        coroutineScope.launch {
                            dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
                        }
                    },
                )
            }
        }
    }
}

private fun Long.toPlaybackClock(): String {
    val totalSeconds = (this / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        buildString {
            append(hours)
            append(':')
            append(minutes.toString().padStart(2, '0'))
            append(':')
            append(seconds.toString().padStart(2, '0'))
        }
    } else {
        buildString {
            append(minutes)
            append(':')
            append(seconds.toString().padStart(2, '0'))
        }
    }
}

// ---------------------------------------------------------------------------
// State blocks
// ---------------------------------------------------------------------------

@Composable
private fun LoadingStateBlock(
    findingStreamsText: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = findingStreamsText,
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .shimmer(),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            color = MaterialTheme.colorScheme.primary,
        )
        repeat(4) {
            StreamCardSkeleton()
        }
    }
}

@Composable
private fun EmptyStateBlock(
    reason: StreamsEmptyStateReason?,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
) {
    // Only composed when the list is empty, so collecting network state
    // here costs nothing on the populated path. ServersUnreachable is
    // deliberately not treated as offline: stream addons do not need
    // the account servers.
    val networkCondition by NetworkStatusRepository.uiState.collectAsStateWithLifecycle()
    val isOffline = networkCondition.condition == NetworkCondition.NoInternet &&
        reason != StreamsEmptyStateReason.NoAddonsInstalled &&
        reason != StreamsEmptyStateReason.NoCompatibleAddons
    val title: String
    val message: String

    when {
        isOffline -> {
            title = networkCondition.condition.titleForEmptyState()
            message = networkCondition.condition.messageForEmptyState()
        }

        reason == StreamsEmptyStateReason.NoAddonsInstalled ||
            reason == StreamsEmptyStateReason.NoCompatibleAddons -> {
            title = stringResource(Res.string.playback_unavailable)
            message = stringResource(Res.string.playback_unavailable_message)
        }

        reason == StreamsEmptyStateReason.StreamFetchFailed -> {
            title = stringResource(Res.string.streams_empty_load_failed_title)
            message = stringResource(Res.string.streams_empty_load_failed_message)
        }

        reason == StreamsEmptyStateReason.SomeSourcesFailed -> {
            title = stringResource(Res.string.streams_empty_some_failed_title)
            message = stringResource(Res.string.streams_empty_some_failed_message)
        }

        else -> {
            title = stringResource(Res.string.compose_player_no_streams_found)
            message = stringResource(Res.string.streams_empty_no_streams_message)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.SearchOff,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            textAlign = TextAlign.Center,
        )
        if (onRetry != null &&
            reason != StreamsEmptyStateReason.NoAddonsInstalled &&
            reason != StreamsEmptyStateReason.NoCompatibleAddons
        ) {
            Spacer(modifier = Modifier.height(8.dp))
            NuvioPrimaryButton(
                text = stringResource(Res.string.action_retry),
                onClick = {
                    if (isOffline) NetworkStatusRepository.requestRefresh(force = true)
                    onRetry()
                },
            )
        }
    }
}

@Composable
private fun FooterLoadingBlock(
    checkingMoreAddonsText: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = checkingMoreAddonsText,
            modifier = Modifier.shimmer(),
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

internal data class StreamSearchResult(
    val uiState: StreamsUiState,
    val isEmptyBecauseOfSearch: Boolean,
)

/**
 * Applies the stream search query (when the search bar is enabled) on top of the
 * loaded groups. Every whitespace-separated term must match somewhere in the
 * stream's name, title, description, source, addon, filename or badge names.
 * Group order and stream order are preserved, so pinned-source splitting and any
 * future sorting compose with the filtered result.
 */
@Composable
internal fun rememberStreamSearchResult(
    uiState: StreamsUiState,
    query: String,
    enabled: Boolean,
): StreamSearchResult {
    val terms = remember(query, enabled) {
        if (enabled) query.trim().lowercase().split(' ').filter { it.isNotEmpty() } else emptyList()
    }
    if (terms.isEmpty()) return StreamSearchResult(uiState, isEmptyBecauseOfSearch = false)
    // Small lists filter synchronously: the async path's retained result
    // showed the unfiltered list (and a tappable Play best from it) for the
    // debounce window after the first keystroke.
    val totalStreams = remember(uiState.groups) { uiState.groups.sumOf { it.streams.size } }
    val syncResult = remember(uiState, terms) {
        if (totalStreams <= STREAM_SEARCH_SYNC_LIMIT) filterStreamSearch(uiState, terms) else null
    }
    // Large lists filter off the main thread with a short debounce: per
    // keystroke and per source/badge emission this used to rebuild +
    // lowercase a haystack for every stream in composition (streams-perf
    // C4). The retained result is keyed on the terms, so a query change
    // never surfaces the previous query's matches.
    val asyncResult by produceState<Pair<List<String>, StreamSearchResult>?>(
        initialValue = null,
        uiState, terms,
    ) {
        if (totalStreams <= STREAM_SEARCH_SYNC_LIMIT) return@produceState
        kotlinx.coroutines.delay(80L)
        value = terms to kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            filterStreamSearch(uiState, terms)
        }
    }
    return syncResult
        ?: asyncResult?.takeIf { it.first == terms }?.second
        // Query changed, filter still running: show nothing rather than
        // the previous query's (or the unfiltered) streams.
        ?: StreamSearchResult(
            uiState = uiState.copy(groups = uiState.groups.map { it.copy(streams = emptyList()) }),
            isEmptyBecauseOfSearch = false,
        )
}

private const val STREAM_SEARCH_SYNC_LIMIT = 200

private fun filterStreamSearch(uiState: StreamsUiState, terms: List<String>): StreamSearchResult {
    val groups = uiState.groups.map { group ->
        val kept = group.streams.filter { it.matchesSearchTerms(terms) }
        if (kept.size == group.streams.size) group else group.copy(streams = kept)
    }
    val filtered = uiState.copy(groups = groups)
    return StreamSearchResult(
        uiState = filtered,
        isEmptyBecauseOfSearch = uiState.hasAnyStreams && !filtered.hasAnyStreams,
    )
}

private fun StreamItem.matchesSearchTerms(terms: List<String>): Boolean {
    val haystack = buildString {
        name?.let { append(it).append(' ') }
        title?.let { append(it).append(' ') }
        description?.let { append(it).append(' ') }
        sourceName?.let { append(it).append(' ') }
        append(addonName).append(' ')
        behaviorHints.filename?.let { append(it).append(' ') }
        badges.forEach { badge -> append(badge.name).append(' ') }
    }.lowercase()
    return terms.all { haystack.contains(it) }
}

@Composable
internal fun StreamSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val trailingContent: (@Composable () -> Unit)? = if (query.isEmpty()) null else {
        {
            IconButton(onClick = { onQueryChange("") }) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(Res.string.streams_search_clear),
                    tint = MaterialTheme.nuvio.colors.textMuted,
                )
            }
        }
    }
    NuvioInputField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = stringResource(Res.string.streams_search_placeholder),
        modifier = modifier,
        trailingContent = trailingContent,
    )
}

@Composable
internal fun StreamSearchEmptyBlock(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(Res.string.streams_search_no_results),
            color = MaterialTheme.nuvio.colors.textMuted,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(24.dp),
        )
    }
}
