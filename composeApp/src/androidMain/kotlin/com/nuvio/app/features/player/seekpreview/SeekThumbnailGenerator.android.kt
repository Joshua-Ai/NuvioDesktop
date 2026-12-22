package com.nuvio.app.features.player.seekpreview

/**
 * No Android frame source in the Desktop tree: Enhanced's ExoPlayer/native
 * thumbnailer was not ported (desktop is the target). Returning null makes
 * seek thumbnails unavailable on Android instead of faking frames.
 */
internal actual fun openSeekThumbnailGenerator(
    url: String,
    headers: Map<String, String>,
    persistToDisk: Boolean,
): SeekThumbnailGenerator? = null
