package com.nuvio.app.features.player.seekpreview

/**
 * No iOS frame source in the Desktop tree: Enhanced's FFmpeg seek-preview
 * generator was not ported (desktop is the target). Returning null makes
 * seek thumbnails unavailable on iOS instead of faking frames.
 */
internal actual fun openSeekThumbnailGenerator(
    url: String,
    headers: Map<String, String>,
    persistToDisk: Boolean,
): SeekThumbnailGenerator? = null
