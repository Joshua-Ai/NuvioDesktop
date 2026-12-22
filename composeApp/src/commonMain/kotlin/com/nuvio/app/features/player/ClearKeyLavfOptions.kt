package com.nuvio.app.features.player

/**
 * libmpv's `demuxer-lavf-o` value for ClearKey `kid:key,kid:key` pairs (hex): FFmpeg's DASH demuxer
 * reads `cenc_decryption_keys`, MP4 `decryption_keys`, and HLS hands `seg_format_options` to the MP4
 * demuxer of its fMP4 segments. HLS also needs an FFmpeg whose demuxer keeps the full
 * `SAMPLE-AES-CTR` method (an 11-byte buffer cut it to `SAMPLE-AES`); Android keeps HLS on ExoPlayer.
 *
 * A single pair is also given as the one-key `cenc_decryption_key` / `decryption_key`, the only
 * form older FFmpeg builds (before the per-KID dictionaries, e.g. the desktop runtimes) understand.
 * Several pairs are not: one key applied to every track would turn the other tracks into noise.
 * FFmpeg leaves the options it does not know unused, so both forms can always be passed.
 */
internal fun clearKeyLavfOptions(clearKeys: String): String {
    val pairs = clearKeys.split(',')
    val keys = pairs.joinToString(":") { it.replace(':', '=') }
    // Nested in seg_format_options, the dictionary's own `=`/`:` separators are escaped one level.
    val segmentOptions = "decryption_keys=" + keys.replace("=", "\\=").replace(":", "\\:")
    // %n% quoting keeps FFmpeg's separators inside one mpv key-value entry.
    fun quoted(value: String) = "%${value.length}%$value"
    val singleKey = pairs.singleOrNull()?.substringAfter(':')
        ?.let { key -> ",cenc_decryption_key=$key,decryption_key=$key" }
        .orEmpty()
    return "cenc_decryption_keys=${quoted(keys)},decryption_keys=${quoted(keys)}," +
        "seg_format_options=${quoted(segmentOptions)}$singleKey"
}

/**
 * Full `demuxer-lavf-o` for a load: always carries an FFmpeg
 * `protocol_whitelist` so a remote playlist/manifest cannot pull segments
 * (or keys) over exotic protocols — notably `file:` for remote sources,
 * which would read local files (security S6). Local sources keep `file`
 * for their own nested references. ClearKey options ride along when present.
 */
internal fun mpvDemuxerLavfOptions(clearKeys: String?, sourceUrl: String?): String {
    val scheme = sourceUrl?.trim()?.substringBefore("://", missingDelimiterValue = "")
        ?.lowercase().orEmpty()
    val isRemote = scheme in setOf("http", "https", "rtsp", "rtsps", "rtmp", "rtmps", "udp", "rtp")
    val protocols = buildList {
        if (!isRemote) add("file")
        addAll(listOf("crypto", "data", "http", "https", "tcp", "tls", "udp", "rtp", "rtsp", "rtmp"))
    }.joinToString(",")
    // %n% quoting keeps the commas inside one mpv key-value entry.
    val whitelist = "protocol_whitelist=%${protocols.length}%$protocols"
    val keys = clearKeys?.takeIf { it.isNotBlank() }?.let(::clearKeyLavfOptions)
    return if (keys == null) whitelist else "$whitelist,$keys"
}
