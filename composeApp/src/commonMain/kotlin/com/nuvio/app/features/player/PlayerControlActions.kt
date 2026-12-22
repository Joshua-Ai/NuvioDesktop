package com.nuvio.app.features.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Toc
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.core.ui.AppIconResource
import com.nuvio.app.core.ui.NuvioBackButton
import com.nuvio.app.core.ui.appIconPainter
import com.nuvio.app.core.ui.nuvioTypeScale
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun PlayerToolbar(
    isLocked: Boolean,
    onLockToggle: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onPartyClick: (() -> Unit)? = null,
    partyActive: Boolean = false,
    onSwitchEngineClick: (() -> Unit)? = null,
    onDiscTitlesClick: (() -> Unit)? = null,
) {
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.weight(1f))
        if (onDiscTitlesClick != null) {
            PlayerAction(
                description = stringResource(Res.string.player_disc_titles),
                icon = Icons.Rounded.Album,
                onClick = onDiscTitlesClick,
            )
        }
        if (onSwitchEngineClick != null) {
            PlayerAction(
                description = stringResource(Res.string.cd_switch_player_engine),
                icon = Icons.Rounded.SwapHoriz,
                onClick = onSwitchEngineClick,
            )
        }
        if (onPartyClick != null) {
            PlayerAction(
                description = stringResource(Res.string.party_title),
                icon = Icons.Rounded.Groups,
                onClick = onPartyClick,
                tint = if (partyActive) MaterialTheme.colorScheme.primary else Color.White,
            )
        }
        PlayerAction(
            description = stringResource(
                if (isLocked) Res.string.compose_player_unlock_controls else Res.string.compose_player_lock_controls,
            ),
            icon = if (isLocked) Icons.Rounded.LockOpen else Icons.Rounded.Lock,
            onClick = onLockToggle,
        )
        NuvioBackButton(
            onClick = onBack,
            containerColor = Color.Transparent,
            contentColor = Color.White,
            buttonSize = 48.dp,
            iconSize = 24.dp,
            contentDescription = stringResource(Res.string.compose_player_close),
        )
    }
}

@Composable
internal fun PlayerControlActions(
    playbackSnapshot: PlayerPlaybackSnapshot,
    displayedPositionMs: Long,
    showRemainingTime: Boolean,
    onRuntimeClick: () -> Unit,
    metrics: PlayerLayoutMetrics,
    resizeMode: PlayerResizeMode,
    onSubtitleClick: () -> Unit,
    onAudioClick: () -> Unit,
    onSourcesClick: (() -> Unit)?,
    onEpisodesClick: (() -> Unit)?,
    onLiveChannelsClick: (() -> Unit)? = null,
    onChaptersClick: (() -> Unit)?,
    onNextEpisodeClick: (() -> Unit)?,
    onSpeedClick: () -> Unit,
    onResizeModeClick: () -> Unit,
    onVideoSettingsClick: (() -> Unit)?,
    onOpenInExternalPlayer: (() -> Unit)?,
    onStreamInfoClick: () -> Unit,
    qualityLabel: String? = null,
    onQualityClick: (() -> Unit)? = null,
    onSubmitIntroClick: (() -> Unit)?,
    onInteraction: () -> Unit,
    toolbarLayout: PlayerToolbarLayout = PlayerToolbarLayout.Default,
    onSwitchEngineClick: (() -> Unit)? = null,
    onCastClick: (() -> Unit)? = null,
    isCasting: Boolean = false,
    onCustomizeButtonsClick: (() -> Unit)? = null,
) {
    val availableActions = playerControlActions(
        playbackSnapshot = playbackSnapshot,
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
        onSwitchEngineClick = onSwitchEngineClick,
        onCastClick = onCastClick,
        isCasting = isCasting,
    ).associateBy { it.button }
    val barActions = toolbarLayout.visibleButtons.mapNotNull(availableActions::get)
    val overflowAvailable = toolbarLayout.overflowButtons.mapNotNull(availableActions::get)
    // Desktop deviation from Enhanced: overflow actions fill bar slots left
    // empty by unavailable bar buttons, so the default layout keeps showing
    // five actions (the pre-customization take(5) behavior) for e.g. movies
    // with no next-episode/chapters button.
    val fillCount = (toolbarLayout.visibleButtons.size - barActions.size)
        .coerceIn(0, overflowAvailable.size)
    val primaryActions = barActions + overflowAvailable.take(fillCount)
    val overflowActions = overflowAvailable.drop(fillCount)
    // The customize entry lives behind the overflow arrow (Enhanced parity);
    // it also forces the arrow when every button already fits on the bar.
    val hasOverflow = overflowActions.isNotEmpty() || onCustomizeButtonsClick != null
    var expanded by remember(hasOverflow) { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    val startOffset = if (toolbarLayout.alignment == PlayerControlBarAlignment.LEFT) {
        if (onNextEpisodeClick != null) (-13).dp else (-12).dp
    } else {
        0.dp
    }
    val boxAlignment = when (toolbarLayout.alignment) {
        PlayerControlBarAlignment.LEFT -> Alignment.CenterStart
        PlayerControlBarAlignment.CENTER -> Alignment.Center
        PlayerControlBarAlignment.RIGHT -> Alignment.CenterEnd
    }
    LaunchedEffect(expanded, scrollState.maxValue) {
        if (expanded) scrollState.animateScrollTo(scrollState.maxValue) else scrollState.scrollTo(0)
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PlayerTimelineContentInset),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = boxAlignment,
            ) {
            Row(
                modifier = Modifier.offset(x = startOffset).horizontalScroll(scrollState),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                (if (expanded && hasOverflow) primaryActions + overflowActions else primaryActions).forEach { action ->
                    PlayerAction(
                        description = action.description,
                        onClick = {
                            onInteraction()
                            action.onClick()
                        },
                        icon = action.icon,
                        painter = action.painter,
                        iconSize = action.iconSize,
                    )
                }
                if (expanded && onCustomizeButtonsClick != null) {
                    PlayerAction(
                        description = stringResource(Res.string.settings_playback_toolbar_layout),
                        onClick = {
                            onInteraction()
                            onCustomizeButtonsClick()
                        },
                        icon = Icons.Rounded.Build,
                    )
                }
                if (hasOverflow) {
                    PlayerAction(
                        description = stringResource(
                            if (expanded) Res.string.compose_player_fewer_actions else Res.string.compose_player_more_actions,
                        ),
                        onClick = {
                            expanded = !expanded
                            onInteraction()
                        },
                        icon = if (expanded) Icons.AutoMirrored.Rounded.KeyboardArrowLeft else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    )
                }
            }
            }
            Box(
                modifier = Modifier.height(48.dp).widthIn(min = 48.dp).clickable(
                    role = Role.Button,
                    onClickLabel = stringResource(
                        if (showRemainingTime) Res.string.compose_player_show_elapsed_time else Res.string.compose_player_show_remaining_time,
                    ),
                    onClick = {
                        onRuntimeClick()
                        onInteraction()
                    },
                ),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Text(
                    text = formatPlaybackRuntime(displayedPositionMs, playbackSnapshot.durationMs, showRemainingTime),
                    style = MaterialTheme.nuvioTypeScale.bodyMd.copy(fontSize = (metrics.timeSize.value + 2).sp),
                    color = Color.White.copy(alpha = 0.9f),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun PlayerAction(
    description: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    painter: Painter? = null,
    iconSize: Dp = 24.dp,
    tint: Color = Color.White,
) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        if (painter != null) {
            Icon(painter, description, tint = tint, modifier = Modifier.size(iconSize))
        } else if (icon != null) {
            Icon(icon, description, tint = tint, modifier = Modifier.size(iconSize))
        }
    }
}

@Composable
internal fun playerControlActions(
    playbackSnapshot: PlayerPlaybackSnapshot,
    resizeMode: PlayerResizeMode,
    onSubtitleClick: () -> Unit,
    onAudioClick: () -> Unit,
    onSourcesClick: (() -> Unit)?,
    onEpisodesClick: (() -> Unit)?,
    onLiveChannelsClick: (() -> Unit)? = null,
    onChaptersClick: (() -> Unit)?,
    onNextEpisodeClick: (() -> Unit)?,
    onSpeedClick: () -> Unit,
    onResizeModeClick: () -> Unit,
    onVideoSettingsClick: (() -> Unit)?,
    onOpenInExternalPlayer: (() -> Unit)?,
    onStreamInfoClick: () -> Unit,
    qualityLabel: String? = null,
    onQualityClick: (() -> Unit)? = null,
    onSubmitIntroClick: (() -> Unit)?,
    onSwitchEngineClick: (() -> Unit)? = null,
    onCastClick: (() -> Unit)? = null,
    isCasting: Boolean = false,
    onDiscTitlesClick: (() -> Unit)? = null,
): List<PlayerControlAction> =
    listOfNotNull(
        onNextEpisodeClick?.let {
            PlayerControlAction(
                stringResource(Res.string.player_next_episode), it,
                icon = Icons.Rounded.SkipNext, iconSize = 40.dp,
                button = PlayerToolbarButton.NEXT_EPISODE,
            )
        },
        PlayerControlAction(
            stringResource(Res.string.compose_player_subtitles), onSubtitleClick,
            painter = appIconPainter(AppIconResource.PlayerSubtitles),
                button = PlayerToolbarButton.SUBTITLES,
        ),
        PlayerControlAction(
            stringResource(Res.string.compose_player_audio), onAudioClick,
            painter = appIconPainter(AppIconResource.PlayerAudioFilled),
                button = PlayerToolbarButton.AUDIO,
        ),
        onChaptersClick?.let {
            PlayerControlAction(
                stringResource(Res.string.compose_player_chapters), it,
                icon = Icons.AutoMirrored.Rounded.Toc,
                button = PlayerToolbarButton.CHAPTERS,
            )
        },
        onDiscTitlesClick?.let {
            // No toolbar button id: the disc entry lives in the header
            // (and the fold action row), like Enhanced, so it is not part
            // of the customizable bottom bar.
            PlayerControlAction(
                stringResource(Res.string.player_disc_titles), it,
                icon = Icons.Rounded.Album,
            )
        },
        onSourcesClick?.let {
            PlayerControlAction(
                stringResource(Res.string.compose_player_sources), it,
                painter = appIconPainter(AppIconResource.PlayerSource),
                button = PlayerToolbarButton.SOURCES,
            )
        },
        onEpisodesClick?.let {
            PlayerControlAction(
                stringResource(Res.string.compose_player_episodes), it,
                painter = appIconPainter(AppIconResource.PlayerEpisodes),
                button = PlayerToolbarButton.EPISODES,
            )
        },
        onLiveChannelsClick?.let {
            PlayerControlAction(
                stringResource(Res.string.compose_player_channels), it,
                icon = Icons.Rounded.Tv,
                button = PlayerToolbarButton.LIVE_CHANNELS,
            )
        },
        PlayerControlAction(
            "${stringResource(Res.string.compose_player_speed)} ${formatPlaybackSpeedLabel(playbackSnapshot.playbackSpeed)}",
            onSpeedClick, icon = Icons.Rounded.Speed,
                button = PlayerToolbarButton.SPEED,
        ),
        PlayerControlAction(
            stringResource(resizeMode.labelRes), onResizeModeClick,
            painter = appIconPainter(AppIconResource.PlayerAspectRatio),
                button = PlayerToolbarButton.RESIZE,
        ),
        onOpenInExternalPlayer?.let {
            PlayerControlAction(
                stringResource(Res.string.streams_open_external_player), it,
                icon = Icons.AutoMirrored.Rounded.OpenInNew,
                button = PlayerToolbarButton.EXTERNAL_PLAYER,
            )
        },
        onQualityClick?.let {
            PlayerControlAction(
                qualityLabel?.takeIf { label -> label.isNotBlank() }
                    ?: stringResource(Res.string.player_toolbar_button_quality),
                it, icon = Icons.Rounded.HighQuality,
                button = PlayerToolbarButton.QUALITY,
            )
        },
        PlayerControlAction(
            stringResource(Res.string.cd_stream_info), onStreamInfoClick,
            icon = Icons.Rounded.Info,
                button = PlayerToolbarButton.PLAYBACK_INFO,
        ),
        onVideoSettingsClick?.let {
            PlayerControlAction(
                stringResource(Res.string.player_action_video_settings), it,
                icon = Icons.Rounded.Build,
                button = PlayerToolbarButton.VIDEO_SETTINGS,
            )
        },
        onSubmitIntroClick?.let {
            PlayerControlAction(
                stringResource(Res.string.submit_intro_action), it,
                icon = Icons.Rounded.Flag,
                button = PlayerToolbarButton.SUBMIT_INTRO,
            )
        },
        onSwitchEngineClick?.let {
            PlayerControlAction(
                stringResource(Res.string.cd_switch_player_engine), it,
                icon = Icons.Rounded.SwapHoriz,
                button = PlayerToolbarButton.SWITCH_ENGINE,
            )
        },
        // Android Chromecast only: callers pass null unless a Cast route is
        // available or a session is connected, so desktop never shows this.
        onCastClick?.let {
            PlayerControlAction(
                stringResource(Res.string.player_cast), it,
                icon = if (isCasting) Icons.Rounded.CastConnected else Icons.Rounded.Cast,
                button = PlayerToolbarButton.CAST,
            )
        },
    )

internal data class PlayerControlAction(
    val description: String,
    val onClick: () -> Unit,
    val icon: ImageVector? = null,
    val painter: Painter? = null,
    val iconSize: Dp = 24.dp,
    val button: PlayerToolbarButton? = null,
)
