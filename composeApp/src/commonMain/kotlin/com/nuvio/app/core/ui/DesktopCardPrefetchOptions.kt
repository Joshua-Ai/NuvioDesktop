package com.nuvio.app.core.ui

import coil3.request.ImageRequest

internal expect fun ImageRequest.Builder.applyDesktopCardPrefetchOptions(
    animated: Boolean = false,
): ImageRequest.Builder

/**
 * Request options matching the desktop hero backdrop decode
 * ([NuvioDesktopImageScaling.Disabled]: 2048px cap, 1280px in performance
 * mode), so a prefetched next-hero backdrop lands under the exact memory
 * cache key the hero layer will request. No-op off desktop.
 */
internal expect fun ImageRequest.Builder.applyDesktopHeroPrefetchOptions(
    animated: Boolean = false,
): ImageRequest.Builder
