package com.nuvio.app.core.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.features.settings.ThemeSettingsRepository

val LocalDynamicArtworkBackgroundActive = staticCompositionLocalOf { false }

val LocalDynamicArtworkBackgroundColor = staticCompositionLocalOf<State<Color>?> { null }

private const val DOMINANT_BLEND_FRACTION = 0.42f

private const val COLOR_TRANSITION_MS = 600

@Composable
fun rememberDynamicArtworkBackgroundEnabled(): Boolean {
    val enabled by ThemeSettingsRepository.dynamicArtworkBackgroundEnabled.collectAsState()
    // Keep-the-beauty policy: performance mode cheapens the wash (64px
    // sample, snap instead of the 600ms transition, capped prefetch/cache,
    // playback deferral — see ArtworkDominantColor) instead of removing
    // the colour. The wash itself is a single drawRect over a cached tint.
    return enabled
}

@Composable
fun DynamicArtworkBackground(
    artworkUrl: String?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val active = rememberDynamicArtworkBackgroundEnabled()
    if (!active) {
        CompositionLocalProvider(LocalDynamicArtworkBackgroundActive provides false) {
            content()
        }
        return
    }

    val colorScheme = MaterialTheme.colorScheme
    val baseColor = colorScheme.background
    val tint = rememberArtworkTint(artworkUrl)
    var lastTint by remember { mutableStateOf<Color?>(null) }
    val currentTint: Color? = when (tint) {
        ArtworkTint.Pending -> lastTint
        ArtworkTint.None -> null
        is ArtworkTint.Tinted -> tint.value
    }
    // Write after composition, not during it: mutating snapshot state
    // mid-composition can invalidate readers that already ran.
    if (tint != ArtworkTint.Pending) {
        SideEffect { lastTint = currentTint }
    }
    val targetColor = currentTint
        ?.let { baseColor.blendTowards(it, DOMINANT_BLEND_FRACTION) }
        ?: baseColor

    // Behind the player the wash must not animate per frame; snap to the
    // target and resume transitions when playback ends. Performance mode
    // keeps the wash but also snaps: no 600ms per-frame redraw on Go 2.
    val playbackActive by PlaybackWorkGate.playbackActive.collectAsState()
    val performanceMode by PerformanceSettingsRepository.effectiveEnabled.collectAsState()
    val washColor = animateColorAsState(
        targetValue = targetColor,
        animationSpec = if (playbackActive || performanceMode) {
            snap()
        } else {
            tween(durationMillis = COLOR_TRANSITION_MS, easing = LinearOutSlowInEasing)
        },
        label = "dynamic_artwork_wash_color",
    )

    Box(modifier = modifier.fillMaxSize().drawBehind { drawRect(washColor.value) }) {
        CompositionLocalProvider(
            LocalDynamicArtworkBackgroundActive provides true,
            LocalDynamicArtworkBackgroundColor provides washColor,
        ) {
            content()
        }
    }
}

private fun Color.blendTowards(target: Color, fraction: Float): Color {
    val clamped = fraction.coerceIn(0f, 1f)
    return Color(
        red = red + (target.red - red) * clamped,
        green = green + (target.green - green) * clamped,
        blue = blue + (target.blue - blue) * clamped,
        alpha = alpha + (target.alpha - alpha) * clamped,
    )
}
