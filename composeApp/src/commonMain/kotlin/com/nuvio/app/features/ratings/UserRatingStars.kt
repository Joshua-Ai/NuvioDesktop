package com.nuvio.app.features.ratings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvioFocusBorder
import com.nuvio.app.core.ui.nuvioTrackHorizontalRangeFocus
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.tracking.TRACKING_RATING_MAX
import com.nuvio.app.features.tracking.TRACKING_RATING_MIN
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.user_rating_action_rate
import nuvio.composeapp.generated.resources.user_rating_action_rated
import nuvio.composeapp.generated.resources.user_rating_value
import org.jetbrains.compose.resources.stringResource

internal const val USER_RATING_STAR_COUNT = 5
private const val SPARK_COUNT = 7

/** Gap between picker stars; the pointer mapping below depends on it. */
internal val USER_RATING_STAR_GAP = 8.dp

/**
 * Maps a pointer x-position to a 1-10 rating by star pitch, not by row
 * width. The picker row used to be fillMaxWidth with start-aligned
 * stars, so dividing x by the whole row width saved ~6/10 for a tap on
 * the fifth star in the desktop dialog and left an invisible 7-10 zone
 * in the empty area beside the stars. [rowWidthPx] is only needed for
 * RTL, where the stars are laid out from the right edge.
 */
internal fun userRatingAtPointerX(
    xPx: Float,
    rowWidthPx: Float,
    starSizePx: Float,
    gapPx: Float,
    isRtl: Boolean,
): Int {
    if (starSizePx <= 0f) return TRACKING_RATING_MIN
    val pitch = starSizePx + gapPx
    val contentWidth = pitch * USER_RATING_STAR_COUNT - gapPx
    val fromStart = (if (isRtl) rowWidthPx - xPx else xPx)
        .coerceIn(0f, contentWidth.coerceAtLeast(1f) - 0.001f)
    val index = (fromStart / pitch).toInt().coerceIn(0, USER_RATING_STAR_COUNT - 1)
    val withinStar = fromStart - index * pitch
    val half = if (withinStar < starSizePx / 2f) 0 else 1
    return (index * 2 + half + TRACKING_RATING_MIN)
        .coerceIn(TRACKING_RATING_MIN, TRACKING_RATING_MAX)
}

/** Maps a 1–10 rating onto star [index] as 0, 0.5 or 1. */
internal fun userRatingStarFill(rating: Int?, index: Int): Float {
    val halfSteps = rating?.coerceIn(0, USER_RATING_STAR_COUNT * 2) ?: 0
    return when {
        halfSteps >= (index + 1) * 2 -> 1f
        halfSteps == index * 2 + 1 -> 0.5f
        else -> 0f
    }
}

/**
 * The viewer's own 1–10 rating drawn as five stars in half-star steps (10 → 5, 9 → 4.5).
 * Unrated shows five outlined stars. The whole row is one tap target that opens the rating popup.
 *
 * Empty stars idle-wave and give a one-shot “look at me” nudge. After a rating is saved they
 * fill left-to-right with a staggered spring, glow, tilt pop and spark burst.
 */
@Composable
fun UserRatingStars(
    rating: Int?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    starSize: Dp = 30.dp,
) {
    val accent = MaterialTheme.nuvio.colors.accent
    val outline = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    val description = rating?.let { stringResource(Res.string.user_rating_action_rated, it) }
        ?: stringResource(Res.string.user_rating_action_rate)
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 700f),
        label = "user_rating_press_scale",
    )
    // Low-end hardware (e.g. Surface Go 2): drop only the endless idle
    // twinkle. The one-shot hint wave and staggered fill are ordinary,
    // cheap animations and stay (performance-mode policy). Collected live
    // so toggling the setting applies without leaving the screen.
    val performanceMode by remember {
        PerformanceSettingsRepository.ensureLoaded()
        PerformanceSettingsRepository.effectiveEnabled
    }.collectAsStateWithLifecycle()
    var hintGeneration by remember { mutableIntStateOf(0) }
    LaunchedEffect(rating) {
        if (rating != null) return@LaunchedEffect
        delay(480)
        hintGeneration++
    }

    Row(
        modifier = modifier
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .nuvioFocusBorder(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) { contentDescription = description }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (index in 0 until USER_RATING_STAR_COUNT) {
            RatingStar(
                fill = userRatingStarFill(rating, index),
                size = starSize,
                accent = accent,
                outline = outline,
                isRtl = isRtl,
                index = index,
                idleTwinkle = rating == null && !performanceMode,
                animateFillChanges = true,
                staggerFill = true,
                hintGeneration = hintGeneration,
            )
        }
    }
}

/**
 * Interactive 5-star control for the rating sheet. Drag or tap (including half-stars)
 * to pick 1–10. Filled stars pop with a spring and spark burst; [onPreview] reports the
 * in-progress value so the headline can track the finger.
 */
@Composable
fun UserRatingStarPicker(
    selected: Int?,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    starSize: Dp = 44.dp,
    onPreview: (Int?) -> Unit = {},
) {
    val accent = MaterialTheme.nuvio.colors.accent
    val outline = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val haptic = LocalHapticFeedback.current
    val description = selected?.let { stringResource(Res.string.user_rating_value, it) }
        ?: stringResource(Res.string.user_rating_action_rate)
    // As above: live-collected, and only the idle twinkle is gated.
    val performanceMode by remember {
        PerformanceSettingsRepository.ensureLoaded()
        PerformanceSettingsRepository.effectiveEnabled
    }.collectAsStateWithLifecycle()
    var hoverRating by remember { mutableStateOf<Int?>(null) }
    val displayed = hoverRating ?: selected
    val onSelectState = rememberUpdatedState(onSelect)
    val onPreviewState = rememberUpdatedState(onPreview)
    var lastHapticRating by remember { mutableIntStateOf(selected ?: 0) }

    LaunchedEffect(displayed) {
        val step = displayed ?: return@LaunchedEffect
        if (step != lastHapticRating) {
            lastHapticRating = step
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    // Size the picker to its stars and centre it in whatever width the
    // caller gave us (the sheet passes fillMaxWidth): the empty area
    // beside the stars must not be an invisible rating zone.
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Row(
            modifier = Modifier
                .width(starSize * USER_RATING_STAR_COUNT + USER_RATING_STAR_GAP * (USER_RATING_STAR_COUNT - 1))
                .nuvioFocusBorder(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                .nuvioTrackHorizontalRangeFocus()
                .focusable(enabled = enabled)
                .onPreviewKeyEvent { event ->
                    if (!enabled || event.type != KeyEventType.KeyDown) {
                        return@onPreviewKeyEvent false
                    }
                    // Enter/Space commits the previewed value; arrows/digits
                    // below only preview, so keyboard users can step from 0 to 8
                    // without the first Right press saving 1/10 everywhere.
                    if (event.key == Key.Enter || event.key == Key.NumPadEnter ||
                        event.key == Key.Spacebar
                    ) {
                        val value = displayed ?: return@onPreviewKeyEvent false
                        onSelectState.value(value)
                        return@onPreviewKeyEvent true
                    }
                    val current = displayed ?: 0
                    val next = when (event.key) {
                        // In RTL, Left increases (stars fill right-to-left).
                        Key.DirectionRight -> if (isRtl) current - 1 else current + 1
                        Key.DirectionLeft -> if (isRtl) current + 1 else current - 1
                        Key.DirectionUp, Key.Plus, Key.Equals -> current + 1
                        Key.DirectionDown, Key.Minus -> current - 1
                        Key.MoveHome -> TRACKING_RATING_MIN
                        Key.MoveEnd -> TRACKING_RATING_MAX
                        Key.One -> 1
                        Key.Two -> 2
                        Key.Three -> 3
                        Key.Four -> 4
                        Key.Five -> 5
                        Key.Six -> 6
                        Key.Seven -> 7
                        Key.Eight -> 8
                        Key.Nine -> 9
                        Key.Zero -> TRACKING_RATING_MAX
                        else -> return@onPreviewKeyEvent false
                    }.coerceIn(TRACKING_RATING_MIN, TRACKING_RATING_MAX)
                    hoverRating = next
                    onPreviewState.value(next)
                    true
                }
                .semantics(mergeDescendants = true) {
                    contentDescription = description
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        // 0 = unrated, so the range must include it; reporting current
                        // below the range start is invalid for accessibility services.
                        current = (displayed ?: 0).toFloat(),
                        range = 0f..TRACKING_RATING_MAX.toFloat(),
                        steps = TRACKING_RATING_MAX - 1,
                    )
                    if (enabled) {
                        // Accessibility adjust commits directly: there is no
                        // separate confirm step in the setProgress contract.
                        setProgress { target ->
                            val value = kotlin.math.round(target).toInt()
                                .coerceIn(TRACKING_RATING_MIN, TRACKING_RATING_MAX)
                            onPreviewState.value(value)
                            onSelectState.value(value)
                            true
                        }
                    }
                }
                // Mouse/pen hover preview (touch drag below still owns pressed gestures).
                .pointerInput(enabled, isRtl, starSize) {
                    if (!enabled) return@pointerInput
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull() ?: continue
                            when (event.type) {
                                PointerEventType.Move, PointerEventType.Enter -> {
                                    if (!change.pressed) {
                                        val rating = userRatingAtPointerX(
                                            xPx = change.position.x,
                                            rowWidthPx = size.width.toFloat(),
                                            starSizePx = starSize.toPx(),
                                            gapPx = USER_RATING_STAR_GAP.toPx(),
                                            isRtl = isRtl,
                                        )
                                        hoverRating = rating
                                        onPreviewState.value(rating)
                                    }
                                }
                                PointerEventType.Exit -> {
                                    if (!change.pressed) {
                                        hoverRating = null
                                        onPreviewState.value(null)
                                    }
                                }
                                else -> Unit
                            }
                        }
                    }
                }
                .pointerInput(enabled, isRtl, starSize) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        fun ratingAt(x: Float): Int = userRatingAtPointerX(
                            xPx = x,
                            rowWidthPx = size.width.toFloat(),
                            starSizePx = starSize.toPx(),
                            gapPx = USER_RATING_STAR_GAP.toPx(),
                            isRtl = isRtl,
                        )
                        var current = ratingAt(down.position.x)
                        hoverRating = current
                        onPreviewState.value(current)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.previousPosition != change.position) {
                                current = ratingAt(change.position.x)
                                hoverRating = current
                                onPreviewState.value(current)
                                change.consume()
                            }
                            if (change.changedToUpIgnoreConsumed()) {
                                onSelectState.value(current)
                                hoverRating = null
                                break
                            }
                            if (!change.pressed) {
                                hoverRating = null
                                onPreviewState.value(null)
                                break
                            }
                        }
                    }
                },
            horizontalArrangement = Arrangement.spacedBy(USER_RATING_STAR_GAP),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (index in 0 until USER_RATING_STAR_COUNT) {
                RatingStar(
                    fill = userRatingStarFill(displayed, index),
                    size = starSize,
                    accent = accent,
                    outline = outline,
                    isRtl = isRtl,
                    index = index,
                    idleTwinkle = displayed == null && !performanceMode,
                    animateFillChanges = true,
                    staggerFill = false,
                    popOnFill = true,
                    enterStagger = true,
                )
            }
        }
    }
}

@Composable
private fun RatingStar(
    fill: Float,
    size: Dp,
    accent: Color,
    outline: Color,
    isRtl: Boolean,
    index: Int,
    idleTwinkle: Boolean,
    animateFillChanges: Boolean,
    staggerFill: Boolean = false,
    popOnFill: Boolean = true,
    enterStagger: Boolean = false,
    hintGeneration: Int = 0,
) {
    val fillAnim = remember { Animatable(fill) }
    val scale = remember { Animatable(if (enterStagger) 0.52f else 1f) }
    val rotation = remember { Animatable(0f) }
    val enter = remember { Animatable(if (enterStagger) 0f else 1f) }
    val burst = remember { Animatable(0f) }
    val twinkle = remember { Animatable(0f) }
    var initialized by remember { mutableStateOf(false) }

    LaunchedEffect(enterStagger) {
        if (!enterStagger) return@LaunchedEffect
        delay(index * 42L)
        coroutineScope {
            launch {
                enter.animateTo(
                    1f,
                    spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMediumLow),
                )
            }
            launch {
                scale.animateTo(1f, spring(dampingRatio = 0.52f, stiffness = 380f))
            }
        }
    }

    LaunchedEffect(hintGeneration) {
        if (hintGeneration == 0 || fill > 0.04f) return@LaunchedEffect
        delay(index * 70L)
        scale.animateTo(1.18f, spring(dampingRatio = 0.48f, stiffness = 520f))
        scale.animateTo(1f, spring(dampingRatio = 0.62f, stiffness = 380f))
    }

    LaunchedEffect(fill, animateFillChanges, staggerFill) {
        if (!animateFillChanges || !initialized) {
            fillAnim.snapTo(fill)
            initialized = true
            return@LaunchedEffect
        }
        val previous = fillAnim.value
        if (staggerFill) delay(index * 52L)
        coroutineScope {
            launch {
                fillAnim.animateTo(
                    fill,
                    tween(
                        durationMillis = 180,
                        easing = NuvioTokens.Motion.standard,
                    ),
                )
            }
            if (popOnFill && fill > previous + 0.05f) {
                launch {
                    scale.snapTo(0.68f)
                    scale.animateTo(1f, spring(dampingRatio = 0.38f, stiffness = 560f))
                }
                launch {
                    rotation.snapTo(if (index % 2 == 0) -10f else 10f)
                    rotation.animateTo(0f, spring(dampingRatio = 0.48f, stiffness = 420f))
                }
                launch {
                    burst.snapTo(0f)
                    burst.animateTo(1f, tween(durationMillis = 540, easing = NuvioTokens.Motion.standard))
                }
            }
        }
    }

    LaunchedEffect(idleTwinkle) {
        if (!idleTwinkle) {
            twinkle.snapTo(0f)
            return@LaunchedEffect
        }
        while (true) {
            twinkle.animateTo(1f, tween(durationMillis = 2600, easing = LinearEasing))
            twinkle.snapTo(0f)
        }
    }

    val glow = fillAnim.value
    val wave = (sin((twinkle.value * 2.0 * PI) - index * 0.85).toFloat() * 0.5f + 0.5f)
        .coerceIn(0f, 1f)
    val idleScale = if (idleTwinkle && glow <= 0.04f) 1f + 0.08f * wave else 1f
    val outlineAlpha = if (idleTwinkle && glow <= 0.04f) 0.55f + 0.45f * wave else 1f

    Box(
        modifier = Modifier
            .size(size)
            .graphicsLayer {
                val pop = scale.value * idleScale
                scaleX = pop
                scaleY = pop
                rotationZ = rotation.value
                alpha = enter.value
                translationY = (1f - enter.value) * 12f
            }
            .drawBehind {
                val px = size.toPx()
                if (glow > 0.04f) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                accent.copy(alpha = 0.48f * glow),
                                accent.copy(alpha = 0.12f * glow),
                                Color.Transparent,
                            ),
                        ),
                        radius = px * 0.82f,
                    )
                }
                val t = burst.value
                if (t in 0.001f..0.999f) {
                    val center = Offset(this.size.width / 2f, this.size.height / 2f)
                    for (i in 0 until SPARK_COUNT) {
                        val ang = (i / SPARK_COUNT.toFloat()) * (2f * PI.toFloat()) + 0.42f
                        val dist = px * (0.18f + t * 0.62f)
                        drawCircle(
                            color = accent.copy(alpha = (1f - t) * 0.95f),
                            radius = (px * 0.07f * (1f - t)).coerceAtLeast(0.8f),
                            center = Offset(
                                center.x + cos(ang) * dist,
                                center.y + sin(ang) * dist,
                            ),
                        )
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.StarBorder,
            contentDescription = null,
            tint = if (glow > 0.04f) accent else outline.copy(alpha = outline.alpha * outlineAlpha),
            modifier = Modifier.size(size),
        )
        if (glow > 0.01f) {
            Icon(
                imageVector = Icons.Rounded.Star,
                contentDescription = null,
                tint = accent,
                modifier = Modifier
                    .size(size)
                    .drawWithContent {
                        val visibleWidth = this.size.width * glow.coerceIn(0f, 1f)
                        val left = if (isRtl) this.size.width - visibleWidth else 0f
                        clipRect(left = left, right = left + visibleWidth) {
                            this@drawWithContent.drawContent()
                        }
                    },
            )
        }
    }
}
