package com.nuvio.app.features.details.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.app.controller.rememberIsControllerNavigationActive
import com.nuvio.app.core.ui.AppIconResource
import com.nuvio.app.core.ui.appIconPainter
import com.nuvio.app.core.ui.nuvioFocusBorder
import com.nuvio.app.core.ui.secondaryClick
import com.nuvio.app.core.ui.backdropControlColor
import com.nuvio.app.features.ratings.UserRatingStars
import com.nuvio.app.isDesktop
import kotlinx.coroutines.delay
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_play
import nuvio.composeapp.generated.resources.details_action_start_from_beginning
import nuvio.composeapp.generated.resources.details_actions_menu_label
import nuvio.composeapp.generated.resources.details_download_action
import nuvio.composeapp.generated.resources.hero_add_to_library
import nuvio.composeapp.generated.resources.hero_mark_unwatched
import nuvio.composeapp.generated.resources.hero_mark_watched
import nuvio.composeapp.generated.resources.hero_remove_from_library
import nuvio.composeapp.generated.resources.playback_unavailable
import nuvio.composeapp.generated.resources.random_episode_title
import nuvio.composeapp.generated.resources.shuffle_stop
import nuvio.composeapp.generated.resources.streams_open_external_player
import nuvio.composeapp.generated.resources.sidebar_library
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

data class DetailSecondaryAction(
    val label: String,
    val icon: ImageVector,
    val drawable: DrawableResource? = null,
    val isActive: Boolean = false,
    val onClick: () -> Unit = {},
    val onLongClick: (() -> Unit)? = null,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DetailActionButtons(
    modifier: Modifier = Modifier,
    playLabel: String = stringResource(Res.string.action_play),
    playEnabled: Boolean = true,
    pinnedAction: DetailSecondaryAction? = null,
    secondaryActions: List<DetailSecondaryAction> = emptyList(),
    actionsMenuLabel: String = stringResource(Res.string.details_actions_menu_label),
    isTablet: Boolean = false,
    onPlayClick: () -> Unit = {},
    onPlayLongClick: (() -> Unit)? = null,
    onDownloadClick: (() -> Unit)? = null,
    iconActionRow: Boolean = false,
    iconActions: List<DetailSecondaryAction> = emptyList(),
    userRating: Int? = null,
    onRateClick: (() -> Unit)? = null,
) {
    val playPainter = appIconPainter(AppIconResource.PlayerPlay)
    val buttonHeight = if (isTablet) 56.dp else 52.dp
    val iconButtonSize = buttonHeight
    val playShape = RoundedCornerShape(40.dp)
    val hapticFeedback = LocalHapticFeedback.current
    var actionsExpanded by remember { mutableStateOf(false) }
    val menuProgress by animateFloatAsState(
        targetValue = if (actionsExpanded) 1f else 0f,
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        label = "detail_action_menu_progress",
    )
    val hasSecondaryActions = secondaryActions.isNotEmpty()

    Column(
        modifier = modifier
            .widthIn(max = if (isTablet) 520.dp else 420.dp)
            .fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (iconActionRow) {
            PlayButton(
                playLabel = playLabel,
                playEnabled = playEnabled,
                playPainter = playPainter,
                playShape = playShape,
                buttonHeight = buttonHeight,
                isTablet = isTablet,
                onPlayClick = onPlayClick,
                onPlayLongClick = onPlayLongClick,
                modifier = Modifier.fillMaxWidth(),
            )
            if (iconActions.isNotEmpty()) {
                DetailIconActionRow(
                    actions = iconActions,
                    preferredSize = iconButtonSize,
                    preferredSpacing = if (isTablet) 20.dp else 16.dp,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            onRateClick?.let { rate ->
                UserRatingStars(
                    rating = userRating,
                    onClick = rate,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }
            return@Column
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(buttonHeight),
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(buttonHeight)
                    .nuvioFocusBorder(playShape),
                shape = playShape,
                color = if (playEnabled) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (playEnabled) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            enabled = playEnabled,
                            onClick = {
                                onPlayClick()
                            },
                            onLongClick = onPlayLongClick,
                            role = Role.Button,
                        )
                        .secondaryClick(onPlayLongClick)
                        .height(buttonHeight),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = playPainter,
                        contentDescription = null,
                        modifier = Modifier.size(if (isTablet) 20.dp else 18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = playLabel,
                        style = if (isTablet) {
                            MaterialTheme.typography.titleMedium
                        } else {
                            MaterialTheme.typography.titleSmall
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (pinnedAction != null) {
                Spacer(modifier = Modifier.width(12.dp))
                DetailIconAction(
                    label = pinnedAction.label,
                    icon = pinnedAction.icon,
                    drawable = pinnedAction.drawable,
                    active = pinnedAction.isActive,
                    progress = 1f,
                    size = iconButtonSize,
                    onClick = {
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                        pinnedAction.onClick()
                    },
                )
            }

            if (hasSecondaryActions) {
                Spacer(modifier = Modifier.width(12.dp))
                secondaryActions.forEachIndexed { index, action ->
                    Box(
                        modifier = Modifier
                            .width(iconButtonSize * menuProgress)
                            .height(iconButtonSize)
                            .graphicsLayer {
                                clip = true
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (actionsExpanded || menuProgress > 0.01f) {
                            DetailIconAction(
                                label = action.label,
                                icon = action.icon,
                                drawable = action.drawable,
                                active = action.isActive,
                                progress = menuProgress,
                                size = iconButtonSize,
                                onClick = {
                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                    action.onClick()
                                },
                                onLongClick = action.onLongClick?.let { longClick ->
                                    {
                                        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                        longClick()
                                    }
                                },
                            )
                        }
                    }

                    if (index != secondaryActions.lastIndex) {
                        Spacer(modifier = Modifier.width(12.dp * menuProgress))
                    }
                }
                Spacer(modifier = Modifier.width(12.dp * menuProgress))
            }

            if (hasSecondaryActions) {
                ActionTooltip(actionsMenuLabel) {
                    Surface(
                        modifier = Modifier
                            .size(iconButtonSize),
                        shape = CircleShape,
                        color = if (actionsExpanded) {
                            MaterialTheme.colorScheme.onBackground
                        } else {
                            backdropControlColor(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.82f))
                        },
                        contentColor = if (actionsExpanded) {
                            MaterialTheme.colorScheme.background
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    ) {
                        Box(
                            modifier = Modifier
                                .size(iconButtonSize)
                                .nuvioFocusBorder(CircleShape)
                                .clickable(role = Role.Button) {
                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    actionsExpanded = !actionsExpanded
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.MoreHoriz,
                                contentDescription = actionsMenuLabel,
                                modifier = Modifier
                                    .size(24.dp)
                                    .graphicsLayer {
                                        rotationZ = 90f * menuProgress
                                    },
                            )
                        }
                    }
                }
            }
        }

        if (onDownloadClick != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(buttonHeight)
                    .nuvioFocusBorder(playShape),
                shape = playShape,
                color = backdropControlColor(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.82f)),
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClick = onDownloadClick)
                        .height(buttonHeight),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        modifier = Modifier.size(if (isTablet) 20.dp else 18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(Res.string.details_download_action),
                        style = if (isTablet) {
                            MaterialTheme.typography.titleMedium
                        } else {
                            MaterialTheme.typography.titleSmall
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        onRateClick?.let { rate ->
            UserRatingStars(
                rating = userRating,
                onClick = rate,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlayButton(
    playLabel: String,
    playEnabled: Boolean,
    playPainter: Painter,
    playShape: RoundedCornerShape,
    buttonHeight: Dp,
    isTablet: Boolean,
    onPlayClick: () -> Unit,
    onPlayLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .height(buttonHeight)
            .nuvioFocusBorder(playShape),
        shape = playShape,
        color = if (playEnabled) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (playEnabled) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    enabled = playEnabled,
                    onClick = onPlayClick,
                    onLongClick = onPlayLongClick,
                    role = Role.Button,
                )
                .secondaryClick(onPlayLongClick)
                .height(buttonHeight),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = playPainter,
                contentDescription = null,
                modifier = Modifier.size(if (isTablet) 20.dp else 18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = playLabel,
                style = if (isTablet) {
                    MaterialTheme.typography.titleMedium
                } else {
                    MaterialTheme.typography.titleSmall
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DetailIconActionRow(
    actions: List<DetailSecondaryAction>,
    preferredSize: Dp,
    preferredSpacing: Dp,
    modifier: Modifier = Modifier,
    horizontalAlignment: Alignment.Horizontal = Alignment.CenterHorizontally,
) {
    if (actions.isEmpty()) {
        Spacer(modifier = modifier)
        return
    }
    BoxWithConstraints(modifier = modifier) {
        val layout = fitIconActionRow(
            count = actions.size,
            availableWidth = maxWidth,
            preferredSize = preferredSize,
            preferredSpacing = preferredSpacing,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (layout.fits) Modifier else Modifier.horizontalScroll(rememberScrollState())),
            horizontalArrangement = Arrangement.spacedBy(
                space = layout.spacing,
                alignment = horizontalAlignment,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            actions.forEach { action ->
                DetailIconAction(
                    label = action.label,
                    icon = action.icon,
                    drawable = action.drawable,
                    active = action.isActive,
                    progress = 1f,
                    size = layout.size,
                    onClick = action.onClick,
                    onLongClick = action.onLongClick,
                )
            }
        }
    }
}

private data class IconActionRowLayout(val size: Dp, val spacing: Dp, val fits: Boolean)

private fun fitIconActionRow(
    count: Int,
    availableWidth: Dp,
    preferredSize: Dp,
    preferredSpacing: Dp,
): IconActionRowLayout {
    if (count <= 1) return IconActionRowLayout(preferredSize, preferredSpacing, true)
    val gaps = count - 1
    val minSpacing = 8.dp
    val minSize = 44.dp
    if (preferredSize * count + preferredSpacing * gaps <= availableWidth) {
        return IconActionRowLayout(preferredSize, preferredSpacing, true)
    }
    val spacingAtPreferredSize = (availableWidth - preferredSize * count) / gaps
    if (spacingAtPreferredSize >= minSpacing) {
        return IconActionRowLayout(preferredSize, spacingAtPreferredSize, true)
    }
    val shrunkSize = (availableWidth - minSpacing * gaps) / count
    return if (shrunkSize >= minSize) {
        IconActionRowLayout(shrunkSize, minSpacing, true)
    } else {
        IconActionRowLayout(minSize, minSpacing, false)
    }
}

@Composable
fun DetailActions(
    playLabel: String,
    playEnabled: Boolean,
    isSaved: Boolean,
    isWatched: Boolean,
    isTablet: Boolean,
    shuffleEnabled: Boolean,
    onPlayClick: () -> Unit,
    onPlayLongClick: (() -> Unit)?,
    onShuffleClick: (() -> Unit)?,
    onWatchedClick: () -> Unit,
    onSaveClick: () -> Unit,
    onSaveLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onDownloadClick: (() -> Unit)? = null,
    onPlayFromStartClick: (() -> Unit)? = null,
    onPlayExternallyClick: (() -> Unit)? = null,
    iconActionRow: Boolean = false,
    userRating: Int? = null,
    onRateClick: (() -> Unit)? = null,
) {
    val actionSet = detailActionSet(
        isSaved = isSaved,
        isWatched = isWatched,
        shuffleEnabled = shuffleEnabled,
        onShuffleClick = onShuffleClick,
        onWatchedClick = onWatchedClick,
        onSaveClick = onSaveClick,
        onSaveLongClick = onSaveLongClick,
        onDownloadClick = onDownloadClick,
        onPlayFromStartClick = onPlayFromStartClick,
        onPlayExternallyClick = onPlayExternallyClick,
    )
    DetailActionButtons(
        modifier = modifier,
        playLabel = if (playEnabled) playLabel else stringResource(Res.string.playback_unavailable),
        playEnabled = playEnabled,
        pinnedAction = actionSet.shuffle?.takeIf { shuffleEnabled },
        iconActionRow = iconActionRow,
        iconActions = actionSet.icons,
        secondaryActions = buildList {
            if (!shuffleEnabled) actionSet.shuffle?.let(::add)
            // External-player and start-from-beginning otherwise only
            // exist in the icon row: with the icon row off they were
            // unreachable (dead actions). Surface them in the overflow
            // menu instead; download already has its own full button.
            if (!iconActionRow) {
                actionSet.playFromStart?.let(::add)
                actionSet.external?.let(::add)
            }
            add(actionSet.watched)
            add(actionSet.save)
        },
        isTablet = isTablet,
        onPlayClick = onPlayClick,
        onDownloadClick = onDownloadClick.takeIf { !iconActionRow },
        onPlayLongClick = onPlayLongClick,
        userRating = userRating,
        onRateClick = onRateClick,
    )
}

private class DetailActionSet(
    val shuffle: DetailSecondaryAction?,
    val watched: DetailSecondaryAction,
    val save: DetailSecondaryAction,
    val playFromStart: DetailSecondaryAction?,
    val external: DetailSecondaryAction?,
    val icons: List<DetailSecondaryAction>,
)

@Composable
private fun detailActionSet(
    isSaved: Boolean,
    isWatched: Boolean,
    shuffleEnabled: Boolean,
    onShuffleClick: (() -> Unit)?,
    onWatchedClick: () -> Unit,
    onSaveClick: () -> Unit,
    onSaveLongClick: (() -> Unit)?,
    onDownloadClick: (() -> Unit)?,
    onPlayFromStartClick: (() -> Unit)?,
    onPlayExternallyClick: (() -> Unit)?,
): DetailActionSet {
    val shuffleAction = onShuffleClick?.let { onClick ->
        DetailSecondaryAction(
            label = stringResource(if (shuffleEnabled) Res.string.shuffle_stop else Res.string.random_episode_title),
            icon = Icons.Default.Shuffle,
            isActive = shuffleEnabled,
            onClick = onClick,
        )
    }
    val watchedAction = DetailSecondaryAction(
        label = stringResource(if (isWatched) Res.string.hero_mark_unwatched else Res.string.hero_mark_watched),
        icon = if (isWatched) Icons.Default.CheckCircle else Icons.Default.CheckCircleOutline,
        isActive = isWatched,
        onClick = onWatchedClick,
    )
    val saveAction = DetailSecondaryAction(
        label = stringResource(if (isSaved) Res.string.hero_remove_from_library else Res.string.hero_add_to_library),
        icon = Icons.Default.Add,
        drawable = Res.drawable.sidebar_library.takeIf { isSaved },
        isActive = isSaved,
        onClick = onSaveClick,
        onLongClick = onSaveLongClick,
    )
    val downloadLabel = stringResource(Res.string.details_download_action)
    val playFromStartLabel = stringResource(Res.string.details_action_start_from_beginning)
    val externalLabel = stringResource(Res.string.streams_open_external_player)
    val playFromStartAction = onPlayFromStartClick?.let { playFromStart ->
        DetailSecondaryAction(label = playFromStartLabel, icon = Icons.Rounded.Replay, onClick = playFromStart)
    }
    val externalAction = onPlayExternallyClick?.let { playExternally ->
        DetailSecondaryAction(
            label = externalLabel,
            icon = Icons.AutoMirrored.Rounded.OpenInNew,
            onClick = playExternally,
        )
    }
    val iconActions = buildList {
        onDownloadClick?.let { download ->
            add(DetailSecondaryAction(label = downloadLabel, icon = Icons.Rounded.Download, onClick = download))
        }
        playFromStartAction?.let(::add)
        shuffleAction?.let(::add)
        externalAction?.let(::add)
        add(watchedAction)
        add(saveAction)
    }
    return DetailActionSet(
        shuffleAction,
        watchedAction,
        saveAction,
        playFromStartAction,
        externalAction,
        iconActions,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DetailIconAction(
    label: String,
    icon: ImageVector,
    drawable: DrawableResource? = null,
    active: Boolean,
    progress: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp,
    onLongClick: (() -> Unit)? = null,
) {
    ActionTooltip(label) {
        Surface(
            modifier = modifier.graphicsLayer {
                alpha = progress
                scaleX = 0.86f + (0.14f * progress)
                scaleY = 0.86f + (0.14f * progress)
            },
            shape = CircleShape,
            color = if (active) {
                MaterialTheme.colorScheme.onBackground
            } else {
                backdropControlColor(MaterialTheme.colorScheme.surfaceVariant)
            },
            contentColor = if (active) {
                MaterialTheme.colorScheme.background
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            tonalElevation = 6.dp,
        ) {
            Box(
                modifier = Modifier
                    .size(size)
                    .nuvioFocusBorder(CircleShape)
                    .combinedClickable(
                        onClick = onClick,
                        onLongClick = onLongClick,
                        role = Role.Button,
                    )
                    .secondaryClick(onLongClick),
                contentAlignment = Alignment.Center,
            ) {
                if (drawable != null) {
                    Icon(
                        painter = painterResource(drawable),
                        contentDescription = label,
                        modifier = Modifier.size(21.dp),
                    )
                } else {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActionTooltip(label: String, content: @Composable () -> Unit) {
    if (!isDesktop) {
        content()
        return
    }
    val interaction = remember { MutableInteractionSource() }
    val pointerOver by interaction.collectIsHoveredAsState()
    val hovered = pointerOver && !rememberIsControllerNavigationActive()
    val state = rememberTooltipState(isPersistent = true)
    LaunchedEffect(hovered) {
        if (hovered) {
            delay(400)
            state.show()
        } else {
            state.dismiss()
        }
    }
    TooltipBox(
        modifier = Modifier.hoverable(interaction),
        enableUserInput = false,
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = state,
        focusable = false,
        content = content,
    )
}
