package com.nuvio.app.core.ui

import coil3.request.ImageRequest
import coil3.size.Precision
import coil3.size.Scale
import com.nuvio.app.features.settings.PerformanceSettingsRepository

private const val DesktopCardPrefetchSizePx = 640

// Must match the Disabled tier in AsyncImage.desktop.kt.
private const val DesktopHeroPrefetchSizePx = 2048
private const val PerformanceHeroPrefetchSizePx = 1280

internal actual fun ImageRequest.Builder.applyDesktopCardPrefetchOptions(
    animated: Boolean,
): ImageRequest.Builder = apply {
    size(DesktopCardPrefetchSizePx)
    scale(Scale.FIT)
    precision(Precision.INEXACT)
    if (animated) {
        extras[NuvioAnimatedImageKey] = true
        memoryCacheKeyExtra("nuvio.animated", "true")
    }
}

internal actual fun ImageRequest.Builder.applyDesktopHeroPrefetchOptions(
    animated: Boolean,
): ImageRequest.Builder = apply {
    size(
        if (PerformanceSettingsRepository.isEnabled) {
            PerformanceHeroPrefetchSizePx
        } else {
            DesktopHeroPrefetchSizePx
        },
    )
    scale(Scale.FIT)
    precision(Precision.INEXACT)
    if (animated) {
        extras[NuvioAnimatedImageKey] = true
        memoryCacheKeyExtra("nuvio.animated", "true")
    }
}
