package com.nuvio.app.features.player

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.zIndex
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.accentBrush
import com.nuvio.app.core.ui.themePalette
import com.nuvio.app.core.ui.nuvioTypeScale
import com.nuvio.app.features.player.seekpreview.rememberSeekThumbnailController
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.features.streams.StreamBadge
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import com.nuvio.app.core.i18n.localizedEpisodeTitle
import kotlin.math.abs
import kotlin.math.roundToLong

internal val PlayerTimelineContentInset = 2.dp

@Composable
internal fun PlayerTimelineDetails(
    title: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
    releaseInfo: String?,
    metrics: PlayerLayoutMetrics,
    badges: List<StreamBadge> = emptyList(),
    titleLogo: String? = null,
) {
    val typeScale = MaterialTheme.nuvioTypeScale
    val playerSettings by PlayerSettingsRepository.uiState.collectAsState()
    Column(Modifier.padding(horizontal = PlayerTimelineContentInset)) {
        PlayerTitleArtwork(
            title = title,
            logoUrl = titleLogo,
            showLogo = playerSettings.showPlayerTitleLogo,
            textStyle = typeScale.titleLg.copy(
                fontSize = metrics.titleSize,
                lineHeight = metrics.titleSize * 1.16f,
                fontWeight = FontWeight.SemiBold,
            ),
            textColor = Color.White,
            maxLines = 1,
            maxLogoHeight = (metrics.titleSize.value * 1.6f).dp,
            maxLogoWidth = 320.dp,
        )
        if (seasonNumber != null && episodeNumber != null) {
            val episodeCode = stringResource(Res.string.compose_player_episode_code_full, seasonNumber, episodeNumber)
            val displayEpisodeTitle = localizedEpisodeTitle(episodeTitle, episodeNumber)
            Text(
                text = if (displayEpisodeTitle.isNullOrBlank()) episodeCode else "$episodeCode • $displayEpisodeTitle",
                style = typeScale.bodyMd.copy(fontSize = metrics.episodeInfoSize),
                color = Color.White.copy(alpha = 0.9f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (badges.isNotEmpty()) {
            PlayerBadges(badges = badges, modifier = Modifier.padding(vertical = 4.dp))
        }
        if (!releaseInfo.isNullOrBlank()) {
            Text(
                text = releaseInfo,
                style = typeScale.labelSm.copy(fontSize = metrics.metadataSize),
                color = Color.White.copy(alpha = 0.68f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerTimeline(
    snapshot: PlayerPlaybackSnapshot,
    displayedPositionMs: Long,
    onScrubChange: (Long) -> Unit,
    onScrubFinished: (Long) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** Each chapter after the first gets a mark where it starts. */
    chapters: List<PlayerChapter> = emptyList(),
    /** Stream for opt-in seek thumbnails; null disables them (e.g. live). */
    seekThumbnailUrl: String? = null,
    seekThumbnailHeaders: Map<String, String> = emptyMap(),
    /** False in private viewing: thumbnails stay in memory only. */
    seekThumbnailPersist: Boolean = true,
) {
    val durationMs = snapshot.durationMs.coerceAtLeast(0L)
    val rangeEnd = durationMs.coerceAtLeast(1L).toFloat()
    val bufferedFraction = (snapshot.bufferedPositionMs.toFloat() / rangeEnd).coerceIn(0f, 1f)
    val accent = MaterialTheme.colorScheme.primary
    val accentBrush = MaterialTheme.themePalette.accentBrush()
    val description = stringResource(Res.string.player_seek_position)
    var scrubPosition by remember { mutableStateOf<Long?>(null) }
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val isDragged by interactionSource.collectIsDraggedAsState()
    val isInteracting = enabled && durationMs > 0L && (isPressed || isDragged)
    val playerSettings by PlayerSettingsRepository.uiState.collectAsState()
    val performanceMode by PerformanceSettingsRepository.effectiveEnabled.collectAsState()
    // Opt-in only, and performance mode forces thumbnails off (Surface Go 2).
    val seekThumbnails = rememberSeekThumbnailController(
        url = seekThumbnailUrl,
        headers = seekThumbnailHeaders,
        persistToDisk = seekThumbnailPersist,
        enabled = enabled && playerSettings.seekThumbnailsEnabled && !performanceMode,
    )
    var hoverPositionMs by remember { mutableStateOf<Long?>(null) }
    var timelineWidthPx by remember { mutableStateOf(0) }
    val thumbnailTargetMs = scrubPosition ?: hoverPositionMs
    LaunchedEffect(seekThumbnails, thumbnailTargetMs, durationMs) {
        val target = thumbnailTargetMs
        if (seekThumbnails == null || target == null) {
            seekThumbnails?.endHover()
        } else {
            seekThumbnails.request(target, durationMs)
        }
    }
    val trackThickness by animateDpAsState(
        targetValue = if (isInteracting) 10.dp else 6.dp,
        animationSpec = tween(durationMillis = if (isInteracting) 140 else 180),
        label = "playerTimelineThickness",
    )

    val sliderState = remember(rangeEnd) { SliderState(trackRange = 0f..rangeEnd) }
    sliderState.value = displayedPositionMs.coerceIn(0L, durationMs).toFloat()

    Box(
        Modifier
            .fillMaxWidth()
            .onSizeChanged { timelineWidthPx = it.width }
            .then(
                if (seekThumbnails == null || durationMs <= 0L) {
                    Modifier
                } else {
                    Modifier.pointerInput(durationMs) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull() ?: continue
                                when (event.type) {
                                    PointerEventType.Enter, PointerEventType.Move -> {
                                        if (size.width > 0) {
                                            val fraction = (change.position.x / size.width).coerceIn(0f, 1f)
                                            hoverPositionMs = (durationMs * fraction).roundToLong()
                                        }
                                    }
                                    PointerEventType.Exit -> hoverPositionMs = null
                                    else -> Unit
                                }
                            }
                        }
                    }
                },
            ),
    ) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Slider(
            state = sliderState,
            onValueChange = { value ->
                val position = value.toLong().coerceIn(0L, durationMs)
                scrubPosition = position
                onScrubChange(position)
            },
            onValueChangeFinished = {
                onScrubFinished((scrubPosition ?: displayedPositionMs).coerceIn(0L, durationMs))
                scrubPosition = null
            },
            enabled = enabled && durationMs > 0L,
            interactionSource = interactionSource,
            thumb = {},
            track = { state ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .drawBehind {
                            val trackHeight = trackThickness.toPx()
                            val trackOrigin = Offset(0f, 35.dp.toPx() - trackHeight / 2)
                            val radius = CornerRadius(trackHeight / 2)
                            drawRoundRect(
                                color = Color.White.copy(alpha = 0.3f),
                                topLeft = trackOrigin,
                                size = Size(size.width, trackHeight),
                                cornerRadius = radius,
                            )
                            drawRoundRect(
                                color = accent.copy(alpha = 0.35f),
                                topLeft = trackOrigin,
                                size = Size(size.width * bufferedFraction, trackHeight),
                                cornerRadius = radius,
                            )
                            drawRoundRect(
                                brush = accentBrush,
                                topLeft = trackOrigin,
                                size = Size(size.width * (state.value / rangeEnd).coerceIn(0f, 1f), trackHeight),
                                cornerRadius = radius,
                            )
                            if (durationMs > 0L) {
                                val markWidth = 2.dp.toPx()
                                chapters.forEach { chapter ->
                                    val fraction = chapter.startMs / rangeEnd
                                    if (fraction <= 0f || fraction >= 1f) return@forEach
                                    drawRect(
                                        color = Color.Black.copy(alpha = 0.6f),
                                        topLeft = Offset(size.width * fraction - markWidth / 2f, trackOrigin.y),
                                        size = Size(markWidth, trackHeight),
                                    )
                                }
                            }
                        },
                )
            },
            modifier = modifier
                .fillMaxWidth()
                .tapToSeekOnTimeline(
                    durationMs = if (enabled) durationMs else 0L,
                    currentPositionMs = { displayedPositionMs },
                    onSeek = { positionMs ->
                        val targetPositionMs = positionMs.coerceIn(0L, durationMs)
                        scrubPosition = targetPositionMs
                        onScrubChange(targetPositionMs)
                        onScrubFinished(targetPositionMs)
                        scrubPosition = null
                    },
                )
                .height(24.dp)
                .wrapContentHeight(Alignment.Bottom, unbounded = true)
                .requiredHeight(48.dp)
                .semantics { contentDescription = description },
        )
    }
    val thumbnailFrame = seekThumbnails?.frame
    if (thumbnailFrame != null && thumbnailTargetMs != null && durationMs > 0L && timelineWidthPx > 0) {
        val cardWidth = 176.dp
        val density = androidx.compose.ui.platform.LocalDensity.current
        val cardWidthPx = with(density) { cardWidth.roundToPx() }
        val fraction = (thumbnailTargetMs.toFloat() / durationMs).coerceIn(0f, 1f)
        val xPx = (fraction * timelineWidthPx - cardWidthPx / 2f).toInt()
            .coerceIn(0, (timelineWidthPx - cardWidthPx).coerceAtLeast(0))
        Column(
            modifier = Modifier
                .offset { IntOffset(xPx, -with(density) { 124.dp.roundToPx() }) }
                .width(cardWidth)
                .zIndex(1f)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black.copy(alpha = 0.82f))
                .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(10.dp))
                .padding(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(
                bitmap = thumbnailFrame.bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(94.dp)
                    .clip(RoundedCornerShape(7.dp)),
            )
            Text(
                text = formatPlaybackTime(thumbnailTargetMs),
                style = MaterialTheme.nuvioTypeScale.labelSm,
                color = Color.White.copy(alpha = 0.92f),
                modifier = Modifier.padding(top = 3.dp, bottom = 1.dp),
            )
        }
    }
    }
}

/**
 * The name of the chapter at [positionMs], or "Chapter N" when the file gives it none. Hidden when
 * "Show Chapter Title" is off.
 */
@Composable
internal fun PlayerChapterTitle(
    chapters: List<PlayerChapter>,
    positionMs: Long,
    modifier: Modifier = Modifier,
) {
    val settings by PlayerSettingsRepository.uiState.collectAsState()
    if (!settings.chapterTitleEnabled) return
    val index = PlayerChapters.indexAt(chapters, positionMs)
    if (index < 0) return
    Text(
        text = chapters[index].title ?: stringResource(Res.string.compose_player_chapter_number, index + 1),
        style = MaterialTheme.nuvioTypeScale.bodyMd,
        color = Color.White.copy(alpha = 0.9f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(horizontal = PlayerTimelineContentInset),
    )
}

private val PlayerTimelineThumbInset = 2.dp

private const val PlayerTimelineTapDedupePx = 12f

/**
 * A plain tap (press + release without dragging past touch slop) on the
 * timeline seeks straight to the tapped position. Observes in the Initial/
 * Final passes without consuming, so the slider's own drag handling is
 * untouched; taps landing on (near) the current position are ignored so the
 * slider's own tap handling does not double-seek.
 */
internal fun Modifier.tapToSeekOnTimeline(
    durationMs: Long,
    currentPositionMs: () -> Long,
    onSeek: (Long) -> Unit,
): Modifier {
    if (durationMs <= 0L) return this

    return pointerInput(durationMs) {
        val thumbInsetPx = PlayerTimelineThumbInset.toPx()
        awaitEachGesture {
            val trackWidth = (size.width.toFloat() - thumbInsetPx * 2f)
                .takeIf { it > 0f } ?: return@awaitEachGesture
            val down = awaitFirstDown(
                requireUnconsumed = false,
                pass = PointerEventPass.Initial,
            )
            val downPosition = down.position
            var lastPosition = downPosition
            var maxDistance = 0f

            while (true) {
                val event = awaitPointerEvent(pass = PointerEventPass.Final)
                val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                lastPosition = change.position
                maxDistance = maxOf(maxDistance, (lastPosition - downPosition).getDistance())
                if (!change.pressed) break
            }

            if (maxDistance > viewConfiguration.touchSlop) return@awaitEachGesture

            val targetFraction = ((lastPosition.x - thumbInsetPx) / trackWidth).coerceIn(0f, 1f)
            val targetPositionMs = (durationMs * targetFraction).roundToLong().coerceIn(0L, durationMs)

            val toleranceMs = (durationMs * (PlayerTimelineTapDedupePx / trackWidth)).roundToLong()
            if (abs(targetPositionMs - currentPositionMs()) <= toleranceMs) return@awaitEachGesture

            onSeek(targetPositionMs)
        }
    }
}
