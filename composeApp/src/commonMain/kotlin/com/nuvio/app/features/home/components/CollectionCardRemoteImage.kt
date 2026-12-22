package com.nuvio.app.features.home.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale

@Composable
internal expect fun CollectionCardRemoteImage(
    imageUrl: String,
    staticImageUrl: String? = null,
    contentDescription: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    animateIfPossible: Boolean = false,
    animateOnHoverOnly: Boolean = false,
)

/**
 * Base-layer URL for a collection card: always the static cover when one
 * exists. Picking [imageUrl] (the GIF) when animation is off — perf mode,
 * artwork Off, inactive tab — made Coil download+decode the GIF anyway,
 * defeating the gate (home-final2 C1). With no cover the GIF itself is the
 * only artwork, so it stays as a bounded still-frame decode.
 */
internal fun collectionCardBaseImageUrl(imageUrl: String, staticImageUrl: String?): String =
    staticImageUrl?.takeIf { it.isNotBlank() } ?: imageUrl
