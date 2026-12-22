package com.nuvio.app.features.livetv

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.nuvio.app.controller.ControllerFocusZone
import com.nuvio.app.controller.controllerFocusable
import com.nuvio.app.core.ui.nuvio
import kotlin.math.ceil
import kotlin.math.floor

internal const val LIVE_TV_GUIDE_SLOT_MILLIS = 30L * 60L * 1000L
internal const val LIVE_TV_GUIDE_WINDOW_MILLIS = 12L * 60L * 60L * 1000L
internal val LiveTvGuideDpPerMinute = 4.dp
internal val LiveTvGuideChannelColumnWidth = 96.dp
private val LiveTvGuideRowHeight = 64.dp
private val LiveTvGuideBlockGap = 3.dp

internal fun liveTvGuideWindowStart(nowMillis: Long): Long =
    (nowMillis / LIVE_TV_GUIDE_SLOT_MILLIS) * LIVE_TV_GUIDE_SLOT_MILLIS - LIVE_TV_GUIDE_SLOT_MILLIS

private fun minutesToDp(millis: Long): Dp = LiveTvGuideDpPerMinute * (millis / 60_000f)

private val LiveTvGuideTimelineWidth: Dp get() = minutesToDp(LIVE_TV_GUIDE_WINDOW_MILLIS)

// Horizontal virtualization bucket: the composed slice of the 12 h timeline
// only changes when scrolling crosses a 15 min boundary, with one bucket of
// buffer composed on each side of the viewport so blocks are ready before
// they scroll in. Without this every visible row composes (and text-layouts)
// its full 2880 dp of program blocks, most of them off-screen.
private const val LIVE_TV_GUIDE_VISIBLE_BUCKET_MILLIS = 15L * 60L * 1000L

/**
 * Millis offsets from the guide window start that rows/ruler should compose:
 * the timeline viewport intersected with the window, quantized to
 * [LIVE_TV_GUIDE_VISIBLE_BUCKET_MILLIS] buckets plus one buffer bucket per side.
 *
 * Returned as a [State] so only the ruler/rows reading it recompose when the
 * bucket changes during horizontal scroll, not the whole screen. The
 * [viewportWidth] is the timeline viewport width (row width minus the
 * channel column); the timeline content itself stays full-width, so the
 * shared scroll range is unchanged.
 */
@Composable
internal fun rememberLiveTvGuideVisibleRange(
    scrollState: ScrollState,
    viewportWidth: Dp,
): State<LongRange> {
    val density = LocalDensity.current
    return remember(scrollState, viewportWidth, density) {
        derivedStateOf {
            val pxPerMillis = with(density) { LiveTvGuideDpPerMinute.toPx() } / 60_000f
            val bucketPx = pxPerMillis * LIVE_TV_GUIDE_VISIBLE_BUCKET_MILLIS
            val scrollPx = scrollState.value.toFloat()
            val viewportPx = with(density) { viewportWidth.toPx() }
            val startBucket = floor(scrollPx / bucketPx).toLong() - 1L
            val endBucket = ceil((scrollPx + viewportPx) / bucketPx).toLong() + 1L
            val start = (startBucket * LIVE_TV_GUIDE_VISIBLE_BUCKET_MILLIS)
                .coerceIn(0L, LIVE_TV_GUIDE_WINDOW_MILLIS)
            val end = (endBucket * LIVE_TV_GUIDE_VISIBLE_BUCKET_MILLIS)
                .coerceIn(start, LIVE_TV_GUIDE_WINDOW_MILLIS)
            start..end
        }
    }
}

internal fun liveTvGuideHasPrograms(programs: List<LiveTvEpgProgram>?, windowStart: Long): Boolean {
    if (programs.isNullOrEmpty()) return false
    val windowEnd = windowStart + LIVE_TV_GUIDE_WINDOW_MILLIS
    // Programs are time-sorted: binary-search the window instead of
    // scanning from the oldest program for every channel.
    var index = programs.binarySearch { it.startMillis.compareTo(windowEnd) }
    index = if (index >= 0) index else -index - 1
    var steps = 0
    while (--index >= 0 && steps++ < 64) {
        val program = programs[index]
        if (program.endMillis > windowStart) return true
        if (program.startMillis < windowStart && steps > 16) break
    }
    return false
}

/** First index that can overlap [windowStart] in a time-sorted program list. */
private fun guideWindowStartIndex(programs: List<LiveTvEpgProgram>, windowStart: Long): Int {
    var index = programs.binarySearch { it.startMillis.compareTo(windowStart) }
    index = if (index >= 0) index else -index - 1
    // Step back over programs that started before the window but overlap it.
    var steps = 0
    while (index > 0 && steps++ < 16 && programs[index - 1].endMillis > windowStart) index--
    return index
}

@Composable
internal fun LiveTvGuideTimeRuler(
    scrollState: ScrollState,
    visibleRange: State<LongRange>,
    windowStart: Long,
    nowMillis: Long,
) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(28.dp),
    ) {
        Box(modifier = Modifier.width(LiveTvGuideChannelColumnWidth))
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .horizontalScroll(scrollState),
        ) {
            Box(
                modifier = Modifier
                    .width(LiveTvGuideTimelineWidth)
                    .fillMaxHeight(),
            ) {
                // Only compose slot labels intersecting the visible slice.
                val visible = visibleRange.value
                val slots = (LIVE_TV_GUIDE_WINDOW_MILLIS / LIVE_TV_GUIDE_SLOT_MILLIS).toInt()
                val firstSlot = (visible.first / LIVE_TV_GUIDE_SLOT_MILLIS).toInt().coerceIn(0, slots)
                val lastSlot = ceil(visible.last.toDouble() / LIVE_TV_GUIDE_SLOT_MILLIS).toInt()
                    .coerceIn(firstSlot, slots)
                for (index in firstSlot until lastSlot) {
                    val slotStart = windowStart + index * LIVE_TV_GUIDE_SLOT_MILLIS
                    Text(
                        text = formatLiveTvEpgTime(slotStart),
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.colors.textMuted,
                        modifier = Modifier
                            .offset(x = minutesToDp(slotStart - windowStart))
                            .align(Alignment.CenterStart)
                            .padding(start = 4.dp),
                    )
                }
                if (nowMillis - windowStart in visible) {
                    LiveTvGuideNowLine(windowStart = windowStart, nowMillis = nowMillis)
                }
            }
        }
    }
}

@Composable
private fun LiveTvGuideNowLine(windowStart: Long, nowMillis: Long) {
    if (nowMillis < windowStart || nowMillis > windowStart + LIVE_TV_GUIDE_WINDOW_MILLIS) return
    Box(
        modifier = Modifier
            .offset(x = minutesToDp(nowMillis - windowStart))
            .width(2.dp)
            .fillMaxHeight()
            .background(MaterialTheme.nuvio.colors.accent),
    )
}

internal fun LazyListScope.liveTvGuideRows(
    channels: List<LiveTvChannel>,
    epgPrograms: Map<String, List<LiveTvEpgProgram>>,
    scrollState: ScrollState,
    visibleRange: State<LongRange>,
    windowStart: Long,
    nowMillis: Long,
    onChannelClick: (LiveTvChannel) -> Unit,
    onProgramClick: (LiveTvChannel, LiveTvEpgProgram) -> Unit,
) {
    items(channels, key = { "guide:${it.id}" }) { channel ->
        LiveTvGuideRow(
            channel = channel,
            programs = epgPrograms[channel.id].orEmpty(),
            scrollState = scrollState,
            visibleRange = visibleRange,
            windowStart = windowStart,
            nowMillis = nowMillis,
            onChannelClick = { onChannelClick(channel) },
            onProgramClick = { program -> onProgramClick(channel, program) },
        )
    }
}

@Composable
private fun LiveTvGuideRow(
    channel: LiveTvChannel,
    programs: List<LiveTvEpgProgram>,
    scrollState: ScrollState,
    visibleRange: State<LongRange>,
    windowStart: Long,
    nowMillis: Long,
    onChannelClick: () -> Unit,
    onProgramClick: (LiveTvEpgProgram) -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val windowEnd = windowStart + LIVE_TV_GUIDE_WINDOW_MILLIS
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(LiveTvGuideRowHeight)
            .padding(vertical = 3.dp),
    ) {
        Column(
            modifier = Modifier
                .width(LiveTvGuideChannelColumnWidth)
                .fillMaxHeight()
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onChannelClick)
                .controllerFocusable(
                    id = "livetv_guide_channel_${channel.id}",
                    zone = ControllerFocusZone.Content,
                    groupKey = "livetv_guide_${channel.id}",
                    selectLabel = channel.name,
                    onSelect = onChannelClick,
                )
                .padding(end = 6.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(width = 52.dp, height = 32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(tokens.colors.surfaceCard),
                contentAlignment = Alignment.Center,
            ) {
                if (!channel.logoUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = channel.logoUrl,
                        contentDescription = channel.name,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(3.dp),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Tv,
                        contentDescription = null,
                        tint = tokens.colors.textMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Text(
                text = channel.name,
                style = MaterialTheme.typography.labelSmall,
                color = tokens.colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .horizontalScroll(scrollState),
        ) {
            Box(
                modifier = Modifier
                    .width(LiveTvGuideTimelineWidth)
                    .fillMaxHeight(),
            ) {
                // Only compose blocks intersecting the visible slice of the
                // 12h window (see rememberLiveTvGuideVisibleRange), not the
                // full 2880 dp timeline: binary-search to the slice start
                // and stop at its end. Block offsets stay window-relative,
                // so the look and scroll range are unchanged.
                val visible = visibleRange.value
                val visibleStart = windowStart + visible.first
                val visibleEnd = windowStart + visible.last
                var programIndex = guideWindowStartIndex(programs, visibleStart)
                while (programIndex < programs.size) {
                    val program = programs[programIndex++]
                    if (program.startMillis >= visibleEnd) break
                    if (program.endMillis <= visibleStart) continue
                    val start = maxOf(program.startMillis, windowStart)
                    val end = minOf(program.endMillis, windowEnd)
                    if (end <= start) continue
                    val width = minutesToDp(end - start) - LiveTvGuideBlockGap
                    if (width <= 0.dp) continue
                    val airing = program.isAiringAt(nowMillis)
                    val past = program.endMillis <= nowMillis
                    Column(
                        modifier = Modifier
                            .offset(x = minutesToDp(start - windowStart))
                            .width(width)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (airing) tokens.colors.overlaySelected else tokens.colors.surface)
                            .semantics { selected = airing }
                            .clickable { onProgramClick(program) }
                            .controllerFocusable(
                                id = "livetv_guide_program_${channel.id}_${program.startMillis}",
                                zone = ControllerFocusZone.Content,
                                groupKey = "livetv_guide_${channel.id}",
                                selectLabel = program.title,
                                onSelect = { onProgramClick(program) },
                            )
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = program.title,
                            style = MaterialTheme.typography.labelLarge,
                            color = when {
                                airing -> tokens.colors.accent
                                past -> tokens.colors.textMuted
                                else -> tokens.colors.textPrimary
                            },
                            fontWeight = if (airing) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = liveTvEpgTimeRange(program),
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.colors.textMuted.copy(alpha = if (past) 0.6f else 1f),
                            maxLines = 1,
                            overflow = TextOverflow.Clip,
                        )
                    }
                }
                if (nowMillis - windowStart in visible) {
                    LiveTvGuideNowLine(windowStart = windowStart, nowMillis = nowMillis)
                }
            }
        }
    }
}
