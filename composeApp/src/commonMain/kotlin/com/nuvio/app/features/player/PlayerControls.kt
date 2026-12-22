package com.nuvio.app.features.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeContent
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Forward30
import androidx.compose.material.icons.rounded.Forward5
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Replay30
import androidx.compose.material.icons.rounded.Replay5
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.material.icons.automirrored.rounded.Toc
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.LayoutDirection
import com.nuvio.app.core.ui.AppIconResource
import com.nuvio.app.core.ui.NuvioBackButton
import com.nuvio.app.core.ui.themePalette
import com.nuvio.app.core.ui.accentBrush
import com.nuvio.app.core.ui.appIconPainter
import com.nuvio.app.core.ui.gradientMask
import com.nuvio.app.core.ui.nuvioTypeScale
import com.nuvio.app.features.streams.StreamBadge
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import com.nuvio.app.core.i18n.localizedEpisodeTitle

@Composable
internal fun PlayerControlsShell(
    title: String,
    titleLogo: String? = null,
    streamTitle: String,
    providerName: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
    playbackSnapshot: PlayerPlaybackSnapshot,
    displayedPositionMs: Long,
    metrics: PlayerLayoutMetrics,
    resizeMode: PlayerResizeMode,
    isLocked: Boolean,
    useLegacyLayout: Boolean = false,
    showRemainingTime: Boolean = false,
    onRuntimeClick: () -> Unit = {},
    releaseInfo: String? = null,
    badges: List<StreamBadge> = emptyList(),
    hideDetails: Boolean = false,
    onNextEpisodeClick: (() -> Unit)? = null,
    onInteraction: () -> Unit = {},
    showPlaybackControls: Boolean = true,
    onLockToggle: () -> Unit,
    onBack: () -> Unit,
    onPartyClick: (() -> Unit)? = null,
    partyActive: Boolean = false,
    onTogglePlayback: () -> Unit,
    onSeekBack: () -> Unit,
    onSeekForward: () -> Unit,
    skipBackwardSeconds: Int = PLAYER_SKIP_SECONDS_DEFAULT,
    skipForwardSeconds: Int = PLAYER_SKIP_SECONDS_DEFAULT,
    onResizeModeClick: () -> Unit,
    onSpeedClick: () -> Unit,
    onSubtitleClick: () -> Unit,
    onAudioClick: () -> Unit,
    onVideoSettingsClick: (() -> Unit)? = null,
    onSourcesClick: (() -> Unit)? = null,
    onEpisodesClick: (() -> Unit)? = null,
    onLiveChannelsClick: (() -> Unit)? = null,
    chapters: List<PlayerChapter> = emptyList(),
    onChaptersClick: (() -> Unit)? = null,
    onDiscTitlesClick: (() -> Unit)? = null,
    seekThumbnailUrl: String? = null,
    seekThumbnailHeaders: Map<String, String> = emptyMap(),
    seekThumbnailPersist: Boolean = true,
    onOpenInExternalPlayer: (() -> Unit)? = null,
    onSubmitIntroClick: (() -> Unit)? = null,
    onSwitchEngineClick: (() -> Unit)? = null,
    onStreamInfoClick: () -> Unit = {},
    qualityLabel: String? = null,
    onQualityClick: (() -> Unit)? = null,
    parentalWarnings: List<ParentalWarning> = emptyList(),
    showParentalGuide: Boolean = false,
    onParentalGuideAnimationComplete: () -> Unit = {},
    onScrubChange: (Long) -> Unit,
    onScrubFinished: (Long) -> Unit,
    horizontalSafePadding: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
    foldLayout: Boolean = false,
    gestureController: PlayerGestureController? = null,
    onWake: () -> Unit = {},
    onCastClick: (() -> Unit)? = null,
    isCasting: Boolean = false,
    toolbarLayout: PlayerToolbarLayout = PlayerToolbarLayout.Default,
    legacyTopButtons: LegacyTopButtonLayout = LegacyPlayerButtonLayouts.DefaultTop,
    legacyBottomButtons: LegacyBottomButtonLayout = LegacyPlayerButtonLayouts.DefaultBottom,
    onCustomizeButtonsClick: (() -> Unit)? = null,
) {
    if (foldLayout) {
        FoldControls(
            title = title,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = episodeTitle,
            playbackSnapshot = playbackSnapshot,
            displayedPositionMs = displayedPositionMs,
            badges = badges,
            resizeMode = resizeMode,
            showRemainingTime = showRemainingTime,
            onRuntimeClick = onRuntimeClick,
            onInteraction = onInteraction,
            onBack = onBack,
            onLockToggle = onLockToggle,
            onPartyClick = onPartyClick,
            partyActive = partyActive,
            onNextEpisodeClick = onNextEpisodeClick,
            onTogglePlayback = onTogglePlayback,
            onSeekBack = onSeekBack,
            onSeekForward = onSeekForward,
            skipBackwardSeconds = skipBackwardSeconds,
            skipForwardSeconds = skipForwardSeconds,
            onScrubChange = onScrubChange,
            onScrubFinished = onScrubFinished,
            onSubtitleClick = onSubtitleClick,
            onAudioClick = onAudioClick,
            onSourcesClick = onSourcesClick,
            onEpisodesClick = onEpisodesClick,
            onLiveChannelsClick = onLiveChannelsClick,
            onChaptersClick = onChaptersClick,
            chapters = chapters,
            onDiscTitlesClick = onDiscTitlesClick,
            onSpeedClick = onSpeedClick,
            onResizeModeClick = onResizeModeClick,
            onVideoSettingsClick = onVideoSettingsClick,
            onOpenInExternalPlayer = onOpenInExternalPlayer,
            onStreamInfoClick = onStreamInfoClick,
            onSubmitIntroClick = onSubmitIntroClick,
            onSwitchEngineClick = onSwitchEngineClick,
            onCastClick = onCastClick,
            isCasting = isCasting,
            gestureController = gestureController,
            dimmed = !showPlaybackControls,
            onWake = onWake,
            horizontalSafePadding = horizontalSafePadding,
            modifier = modifier,
        )
        return
    }
    val density = LocalDensity.current
    var timelineHeight by remember { mutableStateOf(0.dp) }
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val centerControlHeight = metrics.playIconSize + maxOf(metrics.playButtonPadding, metrics.sideButtonPadding) * 2
        val centerBottomPadding = if (useLegacyLayout) metrics.centerLift else maxOf(
            metrics.centerLift,
            timelineHeight * 2 + centerControlHeight + 16.dp - maxHeight,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(160.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.7f),
                            Color.Transparent,
                        ),
                    ),
                ),
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (useLegacyLayout) 220.dp else 260.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.Black.copy(alpha = if (useLegacyLayout) 0.7f else 0.8f),
                        ),
                    ),
                ),
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = horizontalSafePadding),
        ) {
            if (useLegacyLayout) {
                PlayerHeader(
                    title = title,
                    streamTitle = streamTitle,
                    providerName = providerName,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                    episodeTitle = episodeTitle,
                    metrics = metrics,
                    isLocked = isLocked,
                    showActions = showPlaybackControls,
                    onSubmitIntroClick = onSubmitIntroClick,
                    parentalWarnings = parentalWarnings,
                    showParentalGuide = showParentalGuide,
                    onParentalGuideAnimationComplete = onParentalGuideAnimationComplete,
                    onLockToggle = onLockToggle,
                    onVideoSettingsClick = onVideoSettingsClick,
                    onOpenInExternalPlayer = onOpenInExternalPlayer,
                    onPartyClick = onPartyClick,
                    partyActive = partyActive,
                    onBack = onBack,
                    legacyTopButtons = legacyTopButtons,
                    onSwitchEngineClick = onSwitchEngineClick,
                    onCastClick = onCastClick,
                    isCasting = isCasting,
                    onDiscTitlesClick = onDiscTitlesClick,
                    onStreamInfoClick = onStreamInfoClick,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeContent.only(WindowInsetsSides.Top))
                        .padding(
                            start = metrics.horizontalPadding,
                            end = metrics.horizontalPadding,
                            top = metrics.verticalPadding / 4,
                        ),
                )
            } else {
                if (showPlaybackControls) {
                    PlayerToolbar(
                        isLocked = isLocked,
                        onLockToggle = onLockToggle,
                        onBack = onBack,
                        // Modern toolbar model can hide party (pill fallback
                        // still opens the panel while a party is active).
                        onPartyClick = onPartyClick?.takeUnless {
                            PlayerToolbarButton.PARTY in toolbarLayout.hiddenButtons
                        },
                        partyActive = partyActive,
                        onSwitchEngineClick = onSwitchEngineClick,
                        onDiscTitlesClick = onDiscTitlesClick,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .windowInsetsPadding(WindowInsets.safeContent.only(WindowInsetsSides.Top))
                            .padding(horizontal = metrics.horizontalPadding, vertical = metrics.verticalPadding / 4),
                    )
                }
                ParentalGuideOverlay(
                    warnings = parentalWarnings,
                    isVisible = showParentalGuide,
                    onAnimationComplete = onParentalGuideAnimationComplete,
                    contentPadding = PaddingValues(horizontal = metrics.horizontalPadding, vertical = metrics.verticalPadding),
                    modifier = Modifier.align(Alignment.TopStart),
                )
            }

            if (showPlaybackControls) {
                CompositionLocalProvider(
                    LocalLayoutDirection provides if (useLegacyLayout) LocalLayoutDirection.current else LayoutDirection.Ltr,
                ) {
                    CenterControls(
                        snapshot = playbackSnapshot,
                        metrics = metrics,
                        onSeekBack = {
                            if (!useLegacyLayout) onInteraction()
                            onSeekBack()
                        },
                        onSeekForward = {
                            if (!useLegacyLayout) onInteraction()
                            onSeekForward()
                        },
                        onTogglePlayback = {
                            if (!useLegacyLayout) onInteraction()
                            onTogglePlayback()
                        },
                        skipBackwardSeconds = skipBackwardSeconds,
                        skipForwardSeconds = skipForwardSeconds,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(bottom = centerBottomPadding),
                    )
                }
            }

            if (showPlaybackControls && useLegacyLayout) {
                ProgressControls(
                    playbackSnapshot = playbackSnapshot,
                    displayedPositionMs = displayedPositionMs,
                    metrics = metrics,
                    resizeMode = resizeMode,
                    onScrubChange = onScrubChange,
                    onScrubFinished = onScrubFinished,
                    onResizeModeClick = onResizeModeClick,
                    onSpeedClick = onSpeedClick,
                    onSubtitleClick = onSubtitleClick,
                    onAudioClick = onAudioClick,
                    onSourcesClick = onSourcesClick,
                    onEpisodesClick = onEpisodesClick,
                    onLiveChannelsClick = onLiveChannelsClick,
                    chapters = chapters,
                    onChaptersClick = onChaptersClick,
                    legacyBottomButtons = legacyBottomButtons,
                    qualityLabel = qualityLabel,
                    onQualityClick = onQualityClick,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = metrics.horizontalPadding)
                        .padding(bottom = metrics.sliderBottomOffset),
                )
            }
            if (showPlaybackControls && !useLegacyLayout) {
                Column(
                    modifier = Modifier
                        .onSizeChanged { size -> timelineHeight = with(density) { size.height.toDp() } }
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .windowInsetsPadding(playerTimelineBottomInsets(metrics))
                        .padding(horizontal = metrics.horizontalPadding),
                ) {
                    if (!hideDetails) {
                        PlayerTimelineDetails(
                            title = title,
                            titleLogo = titleLogo,
                            seasonNumber = seasonNumber,
                            episodeNumber = episodeNumber,
                            episodeTitle = episodeTitle,
                            releaseInfo = releaseInfo,
                            metrics = metrics,
                            badges = badges,
                        )
                    }
                    PlayerChapterTitle(chapters = chapters, positionMs = displayedPositionMs)
                    PlayerEndTimeLabel(
                        positionMs = displayedPositionMs,
                        durationMs = playbackSnapshot.durationMs,
                        playbackSpeed = playbackSnapshot.playbackSpeed,
                        isPlaying = playbackSnapshot.isPlaying,
                        metrics = metrics,
                    )
                    PlayerTimeline(
                        snapshot = playbackSnapshot,
                        displayedPositionMs = displayedPositionMs,
                        onScrubChange = onScrubChange,
                        onScrubFinished = {
                            onInteraction()
                            onScrubFinished(it)
                        },
                        chapters = chapters,
                        seekThumbnailUrl = seekThumbnailUrl,
                        seekThumbnailHeaders = seekThumbnailHeaders,
                        seekThumbnailPersist = seekThumbnailPersist,
                    )
                    PlayerControlActions(
                        playbackSnapshot = playbackSnapshot,
                        displayedPositionMs = displayedPositionMs,
                        showRemainingTime = showRemainingTime,
                        onRuntimeClick = onRuntimeClick,
                        metrics = metrics,
                        resizeMode = resizeMode,
                        onSubtitleClick = onSubtitleClick,
                        onAudioClick = onAudioClick,
                        onSourcesClick = onSourcesClick,
                        onEpisodesClick = onEpisodesClick,
                        onLiveChannelsClick = onLiveChannelsClick,
                        onChaptersClick = onChaptersClick,
                        onNextEpisodeClick = onNextEpisodeClick,
                        onSpeedClick = onSpeedClick,
                        onResizeModeClick = onResizeModeClick,
                        onVideoSettingsClick = onVideoSettingsClick,
                        onOpenInExternalPlayer = onOpenInExternalPlayer,
                        onStreamInfoClick = onStreamInfoClick,
                        qualityLabel = qualityLabel,
                        onQualityClick = onQualityClick,
                        onSubmitIntroClick = onSubmitIntroClick,
                        onInteraction = onInteraction,
                        toolbarLayout = toolbarLayout,
                        onSwitchEngineClick = onSwitchEngineClick,
                        onCastClick = onCastClick,
                        isCasting = isCasting,
                        onCustomizeButtonsClick = onCustomizeButtonsClick,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerHeader(
    title: String,
    streamTitle: String,
    providerName: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
    metrics: PlayerLayoutMetrics,
    isLocked: Boolean,
    showActions: Boolean,
    onSubmitIntroClick: (() -> Unit)?,
    parentalWarnings: List<ParentalWarning>,
    showParentalGuide: Boolean,
    onParentalGuideAnimationComplete: () -> Unit,
    onLockToggle: () -> Unit,
    onVideoSettingsClick: (() -> Unit)?,
    onOpenInExternalPlayer: (() -> Unit)?,
    onPartyClick: (() -> Unit)?,
    partyActive: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    legacyTopButtons: LegacyTopButtonLayout = LegacyPlayerButtonLayouts.DefaultTop,
    onSwitchEngineClick: (() -> Unit)? = null,
    onCastClick: (() -> Unit)? = null,
    isCasting: Boolean = false,
    onDiscTitlesClick: (() -> Unit)? = null,
    onStreamInfoClick: () -> Unit = {},
) {
    val typeScale = MaterialTheme.nuvioTypeScale
    val metadataAlpha by animateFloatAsState(
        targetValue = if (!showParentalGuide && showActions) 1f else 0f,
        animationSpec = tween(durationMillis = if (!showParentalGuide && showActions) 260 else 160),
        label = "playerHeaderMetadataAlpha",
    )
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier.weight(1f),
            ) {
                Column(
                    modifier = Modifier.graphicsLayer { alpha = metadataAlpha },
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = title,
                        style = typeScale.titleLg.copy(
                            fontSize = metrics.titleSize,
                            lineHeight = metrics.titleSize * 1.16f,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (seasonNumber != null && episodeNumber != null && !episodeTitle.isNullOrBlank()) {
                        val displayEpisodeTitle = localizedEpisodeTitle(episodeTitle, episodeNumber) ?: episodeTitle
                        Text(
                            text = stringResource(
                                Res.string.compose_player_episode_title_format,
                                seasonNumber,
                                episodeNumber,
                                displayEpisodeTitle,
                            ),
                            style = typeScale.bodyMd.copy(
                                fontSize = metrics.episodeInfoSize,
                                lineHeight = metrics.episodeInfoSize * 1.3f,
                            ),
                            color = Color.White.copy(alpha = 0.9f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = streamTitle,
                            style = typeScale.labelSm.copy(
                                fontSize = metrics.metadataSize,
                                lineHeight = metrics.metadataSize * 1.25f,
                            ),
                            color = Color.White.copy(alpha = 0.7f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = providerName,
                            style = typeScale.labelSm.copy(
                                fontSize = metrics.metadataSize,
                                lineHeight = metrics.metadataSize * 1.25f,
                                fontStyle = FontStyle.Italic,
                            ),
                            color = Color.White.copy(alpha = 0.7f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                ParentalGuideOverlay(
                    warnings = parentalWarnings,
                    isVisible = showParentalGuide,
                    onAnimationComplete = onParentalGuideAnimationComplete,
                    contentPadding = PaddingValues(0.dp),
                )
            }

            if (showActions) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onDiscTitlesClick != null) {
                        PlayerHeaderIconButton(
                            icon = Icons.Rounded.Album,
                            contentDescription = stringResource(Res.string.player_disc_titles),
                            buttonSize = metrics.headerIconSize + 16.dp,
                            iconSize = metrics.headerIconSize,
                            onClick = onDiscTitlesClick,
                        )
                    }
                    // Customizable legacy top buttons (close always stays, below).
                    legacyTopButtons.visibleButtons.forEach { button ->
                        when (button) {
                            LegacyTopButton.SUBMIT_INTRO -> if (onSubmitIntroClick != null) {
                                PlayerHeaderIconButton(
                                    icon = Icons.Rounded.Flag,
                                    contentDescription = stringResource(Res.string.submit_intro_action),
                                    buttonSize = metrics.headerIconSize + 16.dp,
                                    iconSize = metrics.headerIconSize,
                                    onClick = onSubmitIntroClick,
                                )
                            }
                            LegacyTopButton.EXTERNAL_PLAYER -> if (onOpenInExternalPlayer != null) {
                                PlayerHeaderIconButton(
                                    icon = Icons.Filled.SwapHoriz,
                                    contentDescription = stringResource(Res.string.streams_open_external_player),
                                    buttonSize = metrics.headerIconSize + 16.dp,
                                    iconSize = metrics.headerIconSize,
                                    onClick = onOpenInExternalPlayer,
                                )
                            }
                            LegacyTopButton.PARTY -> if (onPartyClick != null) {
                                PlayerHeaderIconButton(
                                    icon = Icons.Rounded.Groups,
                                    contentDescription = stringResource(Res.string.party_title),
                                    buttonSize = metrics.headerIconSize + 16.dp,
                                    iconSize = metrics.headerIconSize,
                                    onClick = onPartyClick,
                                    tint = if (partyActive) MaterialTheme.colorScheme.primary else Color.White,
                                )
                            }
                            LegacyTopButton.LOCK -> PlayerHeaderIconButton(
                                icon = if (isLocked) Icons.Rounded.LockOpen else Icons.Rounded.Lock,
                                contentDescription = if (isLocked) {
                                    stringResource(Res.string.compose_player_unlock_controls)
                                } else {
                                    stringResource(Res.string.compose_player_lock_controls)
                                },
                                buttonSize = metrics.headerIconSize + 16.dp,
                                iconSize = metrics.headerIconSize,
                                onClick = onLockToggle,
                            )
                            LegacyTopButton.VIDEO_SETTINGS -> if (onVideoSettingsClick != null) {
                                PlayerHeaderIconButton(
                                    icon = Icons.Rounded.Build,
                                    contentDescription = stringResource(Res.string.player_action_video_settings),
                                    buttonSize = metrics.headerIconSize + 16.dp,
                                    iconSize = metrics.headerIconSize,
                                    onClick = onVideoSettingsClick,
                                )
                            }
                            LegacyTopButton.SWITCH_ENGINE -> if (onSwitchEngineClick != null) {
                                PlayerHeaderIconButton(
                                    icon = Icons.Filled.SwapHoriz,
                                    contentDescription = stringResource(Res.string.cd_switch_player_engine),
                                    buttonSize = metrics.headerIconSize + 16.dp,
                                    iconSize = metrics.headerIconSize,
                                    onClick = onSwitchEngineClick,
                                )
                            }
                            LegacyTopButton.CAST -> if (onCastClick != null) {
                                PlayerHeaderIconButton(
                                    icon = if (isCasting) Icons.Rounded.CastConnected else Icons.Rounded.Cast,
                                    contentDescription = stringResource(Res.string.player_cast),
                                    buttonSize = metrics.headerIconSize + 16.dp,
                                    iconSize = metrics.headerIconSize,
                                    onClick = onCastClick,
                                    tint = if (isCasting) MaterialTheme.colorScheme.primary else Color.White,
                                )
                            }
                            LegacyTopButton.PLAYBACK_INFO -> PlayerHeaderIconButton(
                                icon = Icons.Rounded.Info,
                                contentDescription = stringResource(Res.string.compose_player_playback_info),
                                buttonSize = metrics.headerIconSize + 16.dp,
                                iconSize = metrics.headerIconSize,
                                onClick = onStreamInfoClick,
                            )
                        }
                    }
                    NuvioBackButton(
                        onClick = onBack,
                        containerColor = Color.Black.copy(alpha = 0.35f),
                        contentColor = Color.White,
                        buttonSize = metrics.headerIconSize + 16.dp,
                        iconSize = metrics.headerIconSize,
                        contentDescription = stringResource(Res.string.compose_player_close),
                    )
                }
            }
        }
    }
}

@Composable
internal fun PlayerHeaderIconButton(
    icon: ImageVector,
    contentDescription: String,
    buttonSize: androidx.compose.ui.unit.Dp,
    iconSize: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
    tint: Color = Color.White,
) {
    Box(
        modifier = Modifier
            .size(buttonSize)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.35f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
private fun CenterControls(
    snapshot: PlayerPlaybackSnapshot,
    metrics: PlayerLayoutMetrics,
    onSeekBack: () -> Unit,
    onSeekForward: () -> Unit,
    onTogglePlayback: () -> Unit,
    modifier: Modifier = Modifier,
    skipBackwardSeconds: Int = PLAYER_SKIP_SECONDS_DEFAULT,
    skipForwardSeconds: Int = PLAYER_SKIP_SECONDS_DEFAULT,
) {
    val playerSettings by PlayerSettingsRepository.uiState.collectAsState()
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(metrics.centerGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (playerSettings.showSkipButtons) SideControlButton(
            contentDescription = stringResource(Res.string.compose_player_seek_back_seconds, skipBackwardSeconds),
            metrics = metrics,
            onClick = onSeekBack,
        ) { SkipStepIcon(seconds = skipBackwardSeconds, forward = false, size = metrics.playIconSize) }
        PlayPauseControlButton(
            isPlaying = snapshot.isPlaying,
            isBuffering = snapshot.isLoading,
            metrics = metrics,
            onClick = onTogglePlayback,
        )
        if (playerSettings.showSkipButtons) SideControlButton(
            contentDescription = stringResource(Res.string.compose_player_seek_forward_seconds, skipForwardSeconds),
            metrics = metrics,
            onClick = onSeekForward,
        ) { SkipStepIcon(seconds = skipForwardSeconds, forward = true, size = metrics.playIconSize) }
    }
}

@Composable
private fun SideControlButton(
    contentDescription: String,
    metrics: PlayerLayoutMetrics,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .padding(metrics.sideButtonPadding)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        icon()
    }
}

/** Numbered Material icons exist only for 5/10/30; other steps (3/15) draw the number over Replay. */
@Composable
internal fun SkipStepIcon(seconds: Int, forward: Boolean, size: Dp) {
    val numbered = when (seconds) {
        5 -> if (forward) Icons.Rounded.Forward5 else Icons.Rounded.Replay5
        10 -> if (forward) Icons.Rounded.Forward10 else Icons.Rounded.Replay10
        30 -> if (forward) Icons.Rounded.Forward30 else Icons.Rounded.Replay30
        else -> null
    }
    if (numbered != null) {
        Icon(numbered, contentDescription = null, tint = Color.White, modifier = Modifier.size(size))
        return
    }
    Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
        Icon(
            imageVector = Icons.Rounded.Replay,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { if (forward) scaleX = -1f },
        )
        val density = LocalDensity.current
        Text(
            text = seconds.toString(),
            color = Color.White,
            style = MaterialTheme.nuvioTypeScale.labelSm.copy(
                fontSize = with(density) { (size * 0.26f).toSp() },
                lineHeight = with(density) { (size * 0.26f).toSp() },
                fontWeight = FontWeight.Bold,
            ),
            modifier = Modifier.offset(y = size * 0.1f),
        )
    }
}

@Composable
internal fun PlayPauseControlButton(
    isPlaying: Boolean,
    isBuffering: Boolean,
    metrics: PlayerLayoutMetrics,
    onClick: () -> Unit,
) {
    val playPausePainter = appIconPainter(
        if (isPlaying) AppIconResource.PlayerPause else AppIconResource.PlayerPlay,
    )

    Box(
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .padding(metrics.playButtonPadding),
        contentAlignment = Alignment.Center,
    ) {
        if (isBuffering) {
            NuvioLoadingIndicator(
                modifier = Modifier.size(metrics.playIconSize),
            )
        } else {
            Icon(
                painter = playPausePainter,
                contentDescription = if (isPlaying) {
                    stringResource(Res.string.compose_action_pause)
                } else {
                    stringResource(Res.string.detail_btn_play)
                },
                tint = Color.White,
                modifier = Modifier.size(metrics.playIconSize),
            )
        }
    }
}

@Composable
private fun ProgressControls(
    playbackSnapshot: PlayerPlaybackSnapshot,
    displayedPositionMs: Long,
    metrics: PlayerLayoutMetrics,
    resizeMode: PlayerResizeMode,
    onScrubChange: (Long) -> Unit,
    onScrubFinished: (Long) -> Unit,
    onResizeModeClick: () -> Unit,
    onSpeedClick: () -> Unit,
    onSubtitleClick: () -> Unit,
    onAudioClick: () -> Unit,
    onSourcesClick: (() -> Unit)? = null,
    onEpisodesClick: (() -> Unit)? = null,
    onLiveChannelsClick: (() -> Unit)? = null,
    chapters: List<PlayerChapter> = emptyList(),
    onChaptersClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    legacyBottomButtons: LegacyBottomButtonLayout = LegacyPlayerButtonLayouts.DefaultBottom,
    qualityLabel: String? = null,
    onQualityClick: (() -> Unit)? = null,
) {
    val aspectRatioPainter = appIconPainter(AppIconResource.PlayerAspectRatio)
    val subtitlesPainter = appIconPainter(AppIconResource.PlayerSubtitles)
    val audioPainter = appIconPainter(AppIconResource.PlayerAudioFilled)
    val sourcePainter = appIconPainter(AppIconResource.PlayerSource)
    val episodesPainter = appIconPainter(AppIconResource.PlayerEpisodes)

    Column(modifier = modifier) {
        PlayerChapterTitle(
            chapters = chapters,
            positionMs = displayedPositionMs,
            modifier = Modifier.padding(horizontal = 14.dp),
        )
        PlayerSeekBar(
            durationMs = playbackSnapshot.durationMs,
            displayedPositionMs = displayedPositionMs,
            metrics = metrics,
            onScrubChange = onScrubChange,
            onScrubFinished = onScrubFinished,
            chapters = chapters,
            playbackSpeed = playbackSnapshot.playbackSpeed,
            isPlaying = playbackSnapshot.isPlaying,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
        ) {
            val glassEnabled by PlayerSettingsRepository.uiState.collectAsState()
            Surface(
                color = if (glassEnabled.playerControlGlassEnabled) {
                    Color.Black.copy(alpha = 0.5f)
                } else {
                    Color.Transparent
                },
                shape = RoundedCornerShape(24.dp),
                modifier = if (glassEnabled.playerControlGlassEnabled) {
                    Modifier.border(
                        width = 1.dp,
                        color = Color.White.copy(alpha = 0.2f),
                        shape = RoundedCornerShape(24.dp),
                    )
                } else {
                    Modifier
                },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Customizable legacy bottom buttons, in layout order.
                    legacyBottomButtons.visibleButtons.forEach { button ->
                        when (button) {
                            LegacyBottomButton.RESIZE -> PlayerActionPillButton(
                                label = stringResource(resizeMode.labelRes),
                                painter = aspectRatioPainter,
                                onClick = onResizeModeClick,
                            )
                            LegacyBottomButton.SPEED -> PlayerActionPillButton(
                                label = formatPlaybackSpeedLabel(playbackSnapshot.playbackSpeed),
                                icon = Icons.Filled.Speed,
                                onClick = onSpeedClick,
                            )
                            LegacyBottomButton.SUBTITLES -> PlayerActionPillButton(
                                label = stringResource(Res.string.compose_player_subs),
                                painter = subtitlesPainter,
                                onClick = onSubtitleClick,
                            )
                            LegacyBottomButton.AUDIO -> PlayerActionPillButton(
                                label = stringResource(Res.string.compose_player_audio),
                                painter = audioPainter,
                                onClick = onAudioClick,
                            )
                            LegacyBottomButton.CHAPTERS -> if (onChaptersClick != null) {
                                PlayerActionPillButton(
                                    label = stringResource(Res.string.compose_player_chapters),
                                    icon = Icons.AutoMirrored.Rounded.Toc,
                                    onClick = onChaptersClick,
                                )
                            }
                            LegacyBottomButton.SOURCES -> if (onSourcesClick != null) {
                                PlayerActionPillButton(
                                    label = stringResource(Res.string.compose_player_sources),
                                    painter = sourcePainter,
                                    onClick = onSourcesClick,
                                )
                            }
                            LegacyBottomButton.EPISODES -> if (onEpisodesClick != null) {
                                PlayerActionPillButton(
                                    label = stringResource(Res.string.compose_player_episodes),
                                    painter = episodesPainter,
                                    onClick = onEpisodesClick,
                                )
                            }
                            LegacyBottomButton.LIVE_CHANNELS -> if (onLiveChannelsClick != null) {
                                PlayerActionPillButton(
                                    label = stringResource(Res.string.compose_player_channels),
                                    icon = Icons.Rounded.Tv,
                                    onClick = onLiveChannelsClick,
                                )
                            }
                            LegacyBottomButton.QUALITY -> if (onQualityClick != null) {
                                PlayerActionPillButton(
                                    label = qualityLabel?.takeIf { it.isNotBlank() }
                                        ?: stringResource(Res.string.player_toolbar_button_quality),
                                    icon = Icons.Rounded.HighQuality,
                                    onClick = onQualityClick,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlayerSeekBar(
    durationMs: Long,
    displayedPositionMs: Long,
    metrics: PlayerLayoutMetrics,
    onScrubChange: (Long) -> Unit,
    onScrubFinished: (Long) -> Unit,
    modifier: Modifier = Modifier,
    chapters: List<PlayerChapter> = emptyList(),
    playbackSpeed: Float = 1f,
    isPlaying: Boolean = true,
) {
    val seekDurationMs = durationMs.coerceAtLeast(1L)
    val seekDescription = stringResource(Res.string.player_seek_position)
    val seekState = remember(seekDurationMs) { SliderState(trackRange = 0f..seekDurationMs.toFloat()) }
    seekState.value = displayedPositionMs.coerceIn(0L, seekDurationMs).toFloat()
    Column(modifier = modifier) {
        Slider(
            modifier = Modifier
                .fillMaxWidth()
                .height(metrics.sliderTouchHeight)
                .graphicsLayer(scaleY = metrics.sliderScaleY)
                .tapToSeekOnTimeline(
                    durationMs = durationMs,
                    currentPositionMs = { displayedPositionMs },
                    onSeek = { positionMs ->
                        val targetPositionMs = positionMs.coerceIn(0L, seekDurationMs)
                        onScrubChange(targetPositionMs)
                        onScrubFinished(targetPositionMs)
                    },
                )
                .semantics { contentDescription = seekDescription },
            state = seekState,
            onValueChange = { value -> onScrubChange(value.toLong()) },
            onValueChangeFinished = { onScrubFinished(displayedPositionMs.coerceIn(0L, seekDurationMs)) },
            enabled = durationMs > 0L,
            track = { sliderState -> PlayerProgressTrack(sliderState, chapters, durationMs) },
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
                .padding(top = 4.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TimePill(text = formatPlaybackTime(displayedPositionMs), fontSize = metrics.timeSize)
            PlayerEndTimeLabel(
                positionMs = displayedPositionMs,
                durationMs = durationMs,
                playbackSpeed = playbackSpeed,
                isPlaying = isPlaying,
                metrics = metrics,
            )
            TimePill(text = formatPlaybackTime(durationMs), fontSize = metrics.timeSize)
        }
    }
}

@Composable
private fun PlayerProgressTrack(
    sliderState: SliderState,
    chapters: List<PlayerChapter> = emptyList(),
    durationMs: Long = 0L,
) {
    val palette = MaterialTheme.themePalette
    val inactiveTrackColors = SliderDefaults.colors(
        activeTrackColor = Color.Transparent,
        disabledActiveTrackColor = Color.Transparent,
    )
    val activeTrackColors = SliderDefaults.colors(
        activeTrackColor = Color.White,
        inactiveTrackColor = Color.Transparent,
        disabledActiveTrackColor = Color.White,
        disabledInactiveTrackColor = Color.Transparent,
    )

    Box(
        modifier = Modifier.drawWithContent {
            drawContent()
            if (durationMs <= 0L) return@drawWithContent
            val markWidth = 2.dp.toPx()
            chapters.forEach { chapter ->
                val fraction = chapter.startMs.toFloat() / durationMs
                if (fraction <= 0f || fraction >= 1f) return@forEach
                drawRect(
                    color = Color.Black.copy(alpha = 0.6f),
                    topLeft = Offset(size.width * fraction - markWidth / 2f, 0f),
                    size = Size(markWidth, size.height),
                )
            }
        },
    ) {
        SliderDefaults.Track(
            sliderState = sliderState,
            colors = inactiveTrackColors,
        )
        SliderDefaults.Track(
            sliderState = sliderState,
            modifier = Modifier.gradientMask(palette.accentBrush()),
            colors = activeTrackColors,
        )
    }
}

@Composable
internal fun LockedPlayerOverlay(
    playbackSnapshot: PlayerPlaybackSnapshot,
    displayedPositionMs: Long,
    metrics: PlayerLayoutMetrics,
    horizontalSafePadding: androidx.compose.ui.unit.Dp,
    onUnlock: () -> Unit,
    useLegacyLayout: Boolean = false,
    showRemainingTime: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val durationMs = playbackSnapshot.durationMs.coerceAtLeast(1L)
    val sliderColors = SliderDefaults.colors(
        thumbColor = Color.White,
        activeTrackColor = Color.White,
        inactiveTrackColor = Color.White.copy(alpha = 0.28f),
        disabledThumbColor = Color.White,
        disabledActiveTrackColor = Color.White,
        disabledInactiveTrackColor = Color.White.copy(alpha = 0.28f),
    )

    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.Black.copy(alpha = 0.72f),
                        ),
                    ),
                ),
        )

        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(78.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.52f))
                    .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                    .clickable(onClick = onUnlock),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = stringResource(Res.string.compose_player_unlock_controls),
                    tint = Color.White,
                    modifier = Modifier.size(34.dp),
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(Res.string.compose_player_tap_to_unlock),
                style = MaterialTheme.nuvioTypeScale.bodyMd.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White.copy(alpha = 0.92f),
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = horizontalSafePadding + metrics.horizontalPadding)
                .padding(bottom = metrics.sliderBottomOffset),
        ) {
            if (useLegacyLayout) {
                Slider(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(metrics.sliderTouchHeight)
                        .graphicsLayer(scaleY = metrics.sliderScaleY),
                    value = displayedPositionMs.coerceIn(0L, durationMs).toFloat(),
                    onValueChange = {},
                    onValueChangeFinished = {},
                    valueRange = 0f..durationMs.toFloat(),
                    enabled = false,
                    colors = sliderColors,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TimePill(text = formatPlaybackTime(displayedPositionMs), fontSize = metrics.timeSize)
                    TimePill(text = formatPlaybackTime(durationMs), fontSize = metrics.timeSize)
                }
            } else {
                PlayerTimeline(
                    snapshot = playbackSnapshot,
                    displayedPositionMs = displayedPositionMs,
                    onScrubChange = {},
                    onScrubFinished = {},
                    enabled = false,
                )
                Text(
                    text = formatPlaybackRuntime(displayedPositionMs, playbackSnapshot.durationMs, showRemainingTime),
                    style = MaterialTheme.nuvioTypeScale.bodyMd.copy(fontSize = (metrics.timeSize.value + 2).sp),
                    color = Color.White.copy(alpha = 0.9f),
                    modifier = Modifier.align(Alignment.End),
                )
            }
        }
    }
}

@Composable
private fun TimePill(
    text: String,
    fontSize: androidx.compose.ui.unit.TextUnit,
) {
    val playerSettings by PlayerSettingsRepository.uiState.collectAsState()
    val glass = playerSettings.playerControlGlassEnabled
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .then(
                if (glass) {
                    Modifier
                        .background(Color.Black.copy(alpha = 0.5f))
                        .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(12.dp))
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.nuvioTypeScale.labelSm.copy(
                fontSize = fontSize,
                lineHeight = fontSize * 1.25f,
                fontWeight = FontWeight.Medium,
            ),
            color = Color.White,
        )
    }
}

@Composable
private fun PlayerActionPillButton(
    label: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    painter: Painter? = null,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(22.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            painter != null -> Icon(
                painter = painter,
                contentDescription = label,
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )

            icon != null -> Icon(
                imageVector = icon,
                contentDescription = label,
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.nuvioTypeScale.labelSm,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            softWrap = false,
        )
    }
}
