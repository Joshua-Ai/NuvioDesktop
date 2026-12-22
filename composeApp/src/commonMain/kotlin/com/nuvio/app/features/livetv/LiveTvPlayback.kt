package com.nuvio.app.features.livetv

import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem

/**
 * Thrown by [LiveTvRepository.prepareForPlayback] when a channel cannot be
 * made playable (e.g. a Stalker portal link could not be resolved). Launch
 * sites must abort with an error toast instead of falling back to the
 * unresolved channel, whose stream URL is a portal command/placeholder.
 * [LiveTvRepository.prepareForPlaybackOrNull] does exactly that.
 */
class LiveTvPlaybackException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

/**
 * Whether this channel's DRM cannot play on the current platform/engine.
 *
 * Only local ClearKey pairs are playable anywhere today: desktop mpv has no
 * CDM, and the Android/iOS engines likewise only consume ClearKey pairs
 * (Android ExoPlayer ClearKey session manager, iOS mpv ClearKey lavf
 * options). Nothing reads `PlaybackDrmRegistry.forUrl`, so a Widevine /
 * license-URL descriptor has no engine consumer on any platform. Such
 * channels are therefore blocked at launch with a clear toast instead of
 * passing the gate and failing opaquely inside the engine. Relax this only
 * together with real Widevine/FairPlay engine wiring.
 */
internal val LiveTvChannel.isDrmBlockedOnThisPlatform: Boolean
    get() = drm != null && !drm.hasLocalClearKeys

/**
 * The channel as handed to the player on this platform.
 *
 * The DRM descriptor is kept on every platform so the launch-site gate
 * (`drm.isUnsupportedByMpv()`) blocks Widevine/license-URL channels
 * consistently; dropping it on Android/iOS (the previous behaviour) let
 * them through to engines that cannot play them. Local ClearKey pairs are
 * kept too: every engine plays them.
 */
internal fun LiveTvChannel.forThisPlatformPlayback(): LiveTvChannel = this

/**
 * The stream item handed to the player for a live channel. Carrying the
 * playlist's local ClearKey pairs in [StreamBehaviorHints.clearKeys] routes
 * them through the existing ClearKey paths (desktop/iOS mpv
 * `clearKeyLavfOptions`, Android ExoPlayer ClearKey session manager).
 * Widevine / license-URL channels never reach the player: the launch gate
 * blocks them on every platform (see [isDrmBlockedOnThisPlatform]).
 */
internal fun LiveTvChannel.toPlaybackStreamItem(): StreamItem = StreamItem(
    name = name,
    title = group,
    url = streamUrl,
    addonName = "Live TV",
    addonId = "live-tv",
    streamType = streamType,
    behaviorHints = StreamBehaviorHints(
        clearKeys = drm
            ?.takeIf { it.hasLocalClearKeys }
            ?.clearKeys
            ?.entries
            ?.joinToString(",") { (kid, key) -> "$kid:$key" },
    ),
)
