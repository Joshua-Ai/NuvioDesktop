package com.nuvio.app.features.player.desktop

import com.nuvio.app.features.player.AUDIO_AMPLIFICATION_MAX_DB
import com.nuvio.app.features.player.AUDIO_AMPLIFICATION_MIN_DB
import com.nuvio.app.features.player.CENTER_MIX_LEVEL_MAX_DB
import com.nuvio.app.features.player.CENTER_MIX_LEVEL_MIN_DB
import com.nuvio.app.features.player.NightMode
import kotlin.math.pow

/**
 * The ONE owner of mpv's `af` property on desktop: volume boost and Night
 * Mode and center mix share this chain so none clobbers another. Empty
 * string clears `af` (all off). Nothing else may set `af`.
 *
 * Night Mode mirrors the Android presets (NightModeAudioProcessor): an
 * upward compressor whose makeup gain is cancelled by gain reduction at
 * 0 dBFS (threshold = -makeup * ratio / (ratio - 1)), so quiet dialogue is
 * lifted by up to the makeup amount while peaks stay put. FFmpeg's
 * acompressor is a downward compressor, which with the same threshold,
 * ratio and makeup gain gives the same static curve. A limiter at the end
 * keeps boost + makeup from clipping.
 *
 * `acompressor`/`alimiter`/`volume=<n>dB` are FFmpeg (libavfilter) filters,
 * not native mpv audio filters, so the whole graph must go inside mpv's
 * `lavfi=[...]` wrapper (Enhanced's construction in PlayerNightMode.mpvFilter)
 * or mpv rejects the `af` chain outright. Inside the brackets the commas and
 * colons stay unescaped: the brackets quote the graph for mpv's option
 * parser, and FFmpeg's graph parser needs them bare as its filter/option
 * separators. No `@label:` prefix (Enhanced needs one for `af add`/`remove`
 * alongside other filters); here this chain is assigned to `af` wholesale.
 * `detection=rms` and the limiter's `level=0` (no auto-level renormalizing
 * the makeup/boost away) also match Enhanced.
 */
internal fun desktopAudioFilterChain(
    audioAmplificationDb: Int,
    nightMode: NightMode,
    centerMixLevelDb: Int = 0,
    // mpv `audio-params/hr-channels` of the playing track (e.g. "5.1(side)").
    // The center stage is an identity `pan` for that exact layout, so it is
    // omitted until the layout is known and for layouts without a center.
    centerMixLayout: String? = null,
): String {
    val boostDb = audioAmplificationDb.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB)
    val preset = when (nightMode) {
        NightMode.OFF -> null
        NightMode.LIGHT -> NightPreset(makeupDb = 6.0, ratio = 2.0)
        NightMode.MEDIUM -> NightPreset(makeupDb = 10.0, ratio = 3.0)
        NightMode.STRONG -> NightPreset(makeupDb = 15.0, ratio = 4.0)
    }
    val centerPan = desktopCenterMixPanFilter(centerMixLayout, centerMixLevelDb)
    if (preset == null && boostDb == 0 && centerPan == null) return ""
    val graph = buildList {
        // Center first: dialogue gain lands before compression/boost, and
        // mpv downmixes to the output layout after `af`, so this works for
        // stereo downmix and full surround output alike. The limiter below
        // still caps the result (center range is -10..+30 dB).
        if (centerPan != null) add(centerPan)
        if (preset != null) {
            val thresholdDb = -preset.makeupDb * preset.ratio / (preset.ratio - 1.0)
            val threshold = 10.0.pow(thresholdDb / 20.0)
            add(
                "acompressor=threshold=${formatFilterValue(threshold)}" +
                    ":ratio=${formatFilterValue(preset.ratio)}:attack=5:release=300:knee=2.828:detection=rms",
            )
            add("volume=${formatFilterValue(preset.makeupDb)}dB")
        }
        if (boostDb != 0) add("volume=${boostDb}dB")
        add("alimiter=limit=0.95:attack=5:release=50:level=0")
    }.joinToString(",")
    return "lavfi=[$graph]"
}

private data class NightPreset(val makeupDb: Double, val ratio: Double)

/** Locale-independent decimal for mpv/FFmpeg filter arguments. */
private fun formatFilterValue(value: Double): String {
    val scaled = kotlin.math.round(value * 100_000.0) / 100_000.0
    return if (scaled == scaled.toLong().toDouble()) scaled.toLong().toString() else scaled.toString()
}

/**
 * Identity FFmpeg `pan` for [layout] (mpv `audio-params/hr-channels`) with
 * only the front-center channel scaled by [levelDb], or null when the level
 * is 0, the layout is unknown, or it has no front center (mono/stereo/quad).
 * Layouts not in the table are left alone rather than guessed: a wrong
 * channel list would remap or silence channels. Passthrough never reaches
 * `af` (encoded audio is not decoded), so callers must not report center
 * mix as active while it is on.
 */
internal fun desktopCenterMixPanFilter(layout: String?, levelDb: Int): String? {
    val db = levelDb.coerceIn(CENTER_MIX_LEVEL_MIN_DB, CENTER_MIX_LEVEL_MAX_DB)
    if (db == 0 || layout.isNullOrBlank()) return null
    val channels = CENTER_MIX_LAYOUT_CHANNELS[layout.trim()] ?: return null
    val gain = formatFilterValue(10.0.pow(db / 20.0))
    val assignments = channels.joinToString("|") { channel ->
        if (channel == "FC") "FC=$gain*FC" else "$channel=$channel"
    }
    return "pan=${layout.trim()}|$assignments"
}

/** FFmpeg channel names per mpv layout name, front-center layouts only. */
private val CENTER_MIX_LAYOUT_CHANNELS: Map<String, List<String>> = mapOf(
    "3.0" to listOf("FL", "FR", "FC"),
    "3.1" to listOf("FL", "FR", "FC", "LFE"),
    "4.0" to listOf("FL", "FR", "FC", "BC"),
    "4.1" to listOf("FL", "FR", "FC", "LFE", "BC"),
    "5.0" to listOf("FL", "FR", "FC", "BL", "BR"),
    "5.0(side)" to listOf("FL", "FR", "FC", "SL", "SR"),
    "5.1" to listOf("FL", "FR", "FC", "LFE", "BL", "BR"),
    "5.1(side)" to listOf("FL", "FR", "FC", "LFE", "SL", "SR"),
    "6.1" to listOf("FL", "FR", "FC", "LFE", "BC", "SL", "SR"),
    "7.0" to listOf("FL", "FR", "FC", "BL", "BR", "SL", "SR"),
    "7.1" to listOf("FL", "FR", "FC", "LFE", "BL", "BR", "SL", "SR"),
)
