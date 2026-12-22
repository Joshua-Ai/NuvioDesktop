package com.nuvio.app.features.details.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.features.trailer.desktop.NativeMpvSurfacePlayer
import kotlin.math.roundToInt

// Ambient-trailer render-buffer caps. Frames are software-rendered into a
// CPU bitmap and re-uploaded every frame, so buffer pixels are the cost:
// performance mode caps at 1280x720 (the surface is gradient-covered and
// Skia upscales on the GPU); otherwise the player's 1920x1080 cap applies.
private const val PerformanceMaxFrameWidth = 1280
private const val PerformanceMaxFrameHeight = 720
private const val DefaultMaxFrameWidth = 1920
private const val DefaultMaxFrameHeight = 1080

@Composable
actual fun HeroTrailerPlayerSurface(
    sourceUrl: String,
    sourceAudioUrl: String?,
    playWhenReady: Boolean,
    muted: Boolean,
    startPositionMillis: Long,
    fillFrame: Boolean,
    modifier: Modifier,
    onReady: () -> Unit,
    onEnded: () -> Unit,
    onError: () -> Unit,
) {
    key(sourceUrl, sourceAudioUrl, startPositionMillis) {
        WindowsMpvTrailerPlayerSession(
            sourceUrl = sourceUrl,
            sourceAudioUrl = sourceAudioUrl,
            playWhenReady = playWhenReady,
            muted = muted,
            startPositionMillis = startPositionMillis,
            fillFrame = fillFrame,
            modifier = modifier,
            onReady = onReady,
            onEnded = onEnded,
            onError = onError,
        )
    }
}

@Composable
private fun WindowsMpvTrailerPlayerSession(
    sourceUrl: String,
    sourceAudioUrl: String?,
    playWhenReady: Boolean,
    muted: Boolean,
    startPositionMillis: Long,
    fillFrame: Boolean,
    modifier: Modifier,
    onReady: () -> Unit,
    onEnded: () -> Unit,
    onError: () -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    val latestOnReady = rememberUpdatedState(onReady)
    val latestOnEnded = rememberUpdatedState(onEnded)
    val latestOnError = rememberUpdatedState(onError)

    val player = remember(sourceUrl, sourceAudioUrl, startPositionMillis, fillFrame) {
        NativeMpvSurfacePlayer(
            videoUrl = sourceUrl,
            audioUrl = sourceAudioUrl,
            startPositionMillis = startPositionMillis,
            playWhenReady = playWhenReady,
            initialMuted = muted,
            fillFrame = fillFrame,
            scope = coroutineScope,
            onReady = { latestOnReady.value() },
            onEnded = { latestOnEnded.value() },
            onError = { latestOnError.value() },
        )
    }

    DisposableEffect(player) {
        onDispose {
            player.dispose()
        }
    }

    LaunchedEffect(player, playWhenReady) {
        player.setPaused(!playWhenReady)
    }

    LaunchedEffect(player, muted) {
        player.setMuted(muted)
    }

    val surfaceAlpha by animateFloatAsState(
        targetValue = if (playWhenReady) 1f else 0f,
        animationSpec = tween(durationMillis = 300),
        label = "hero_surface_alpha",
    )

    val performanceModeEnabled by remember {
        PerformanceSettingsRepository.ensureLoaded()
        PerformanceSettingsRepository.effectiveEnabled
    }.collectAsStateWithLifecycle()

    BoxWithConstraints(modifier = modifier.clipToBounds()) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx().roundToInt() }
        val heightPx = with(density) { maxHeight.toPx().roundToInt() }

        // Keyed on performance mode too, so toggling it live re-caps (and
        // reallocates) the render buffer without restarting the trailer.
        LaunchedEffect(player, widthPx, heightPx, performanceModeEnabled) {
            if (widthPx > 0 && heightPx > 0) {
                player.setSize(
                    width = widthPx,
                    height = heightPx,
                    maxWidth = if (performanceModeEnabled) PerformanceMaxFrameWidth else DefaultMaxFrameWidth,
                    maxHeight = if (performanceModeEnabled) PerformanceMaxFrameHeight else DefaultMaxFrameHeight,
                )
            }
        }

        Canvas(
            modifier = Modifier.fillMaxSize(),
        ) {
            // Reading the tick redraws this canvas whenever the player publishes a new frame.
            player.frameTick.intValue
            val frame = player.currentFrame
            if (frame != null && surfaceAlpha > 0.001f) {
                drawImage(
                    image = frame,
                    dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    alpha = surfaceAlpha,
                )
            }
        }
    }
}
