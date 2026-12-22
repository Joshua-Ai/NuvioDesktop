package com.nuvio.app.features.player

data class PlayerMediaInfo(
    val videoCodec: String? = null,
    val videoWidth: Int? = null,
    val videoHeight: Int? = null,
    val videoFrameRate: Float? = null,
    val videoBitrate: Int? = null,
    val audioCodec: String? = null,
    val audioChannels: Int? = null,
    val audioSampleRate: Int? = null,
    val audioProfiles: List<String> = emptyList(),
    val hdr: List<String> = emptyList(),
    val bitDepth: Int? = null,
    val hardwareDecoder: String? = null,
    /** Video track present but mpv reports no hwdec: decoding on CPU. */
    val softwareDecoding: Boolean = false,
    val cacheSpeedBytesPerSecond: Long? = null,
    val droppedFrames: Long? = null,
) {
    /**
     * Playback-info decoder badge. Software decode is shown loudly rather
     * than as a missing row: on low-end hardware it is usually the whole
     * explanation for lag (e.g. AV1/Hi10P a UHD 615 cannot decode), and
     * the fix is a different stream. Copy-back hwdec is flagged too —
     * zero-copy is the path low-end iGPUs need.
     */
    val decoderBadge: String?
        get() = when {
            hardwareDecoder != null ->
                if (hardwareDecoder.endsWith("-copy")) "$hardwareDecoder (copy-back)"
                else hardwareDecoder
            softwareDecoding -> "Software (CPU) — try an H.264/HEVC stream"
            else -> null
        }
}

internal fun mpvMediaInfo(property: (String) -> String?): PlayerMediaInfo =
    PlayerMediaInfo(
        videoCodec = property("current-tracks/video/codec")?.let(::mpvCodecLabel),
        videoWidth = property("video-params/w")?.toIntOrNull()?.takeIf { it > 0 },
        videoHeight = property("video-params/h")?.toIntOrNull()?.takeIf { it > 0 },
        videoFrameRate = property("container-fps")?.toFloatOrNull()?.takeIf { it > 0f },
        videoBitrate = property("video-bitrate")?.toDoubleOrNull()?.toInt()?.takeIf { it > 0 },
        audioCodec = property("current-tracks/audio/codec")?.let(::mpvCodecLabel),
        audioChannels = property("audio-params/channel-count")?.toIntOrNull()?.takeIf { it > 0 },
        audioSampleRate = property("audio-params/samplerate")?.toIntOrNull()?.takeIf { it > 0 },
        audioProfiles = listOfNotNull(property("current-tracks/audio/codec-profile")),
        hdr = buildList {
            if (!property("current-tracks/video/dolby-vision-profile").isNullOrBlank()) add("DV")
            when (property("video-params/gamma")) {
                "pq" -> add("HDR10")
                "hlg" -> add("HLG")
            }
        },
        bitDepth = property("video-params/pixelformat")?.let(::mpvBitDepth),
        hardwareDecoder = property("hwdec-current")?.takeIf { it.isNotBlank() && it != "no" },
        // Only claim software decode once a video codec is known;
        // before that hwdec-current is blank because nothing is up yet.
        softwareDecoding = !property("current-tracks/video/codec").isNullOrBlank() &&
            property("hwdec-current").let { it.isNullOrBlank() || it == "no" },
        cacheSpeedBytesPerSecond = property("cache-speed")?.toDoubleOrNull()?.toLong()?.takeIf { it > 0 },
        droppedFrames = property("frame-drop-count")?.toLongOrNull()?.takeIf { it >= 0 },
    )

private fun mpvBitDepth(pixelFormat: String): Int? = when {
    pixelFormat.contains("12") -> 12
    pixelFormat.contains("10") -> 10
    else -> null
}

private fun mpvCodecLabel(codec: String): String? =
    when (val c = codec.trim().lowercase()) {
        "" -> null
        "h264" -> "AVC"
        "ac3" -> "AC-3"
        "eac3" -> "E-AC-3"
        "truehd" -> "TrueHD"
        "opus" -> "Opus"
        "vorbis" -> "Vorbis"
        "dts" -> "DTS"
        else -> when {
            c.startsWith("pcm") -> "PCM"
            else -> codec.trim().uppercase()
        }
    }
