package com.nuvio.app.features.player

import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlin.math.abs
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class SubtitleAppearance(
    val fontId: String = "default",
    val backgroundRadius: Int = 0,
    val shadowEnabled: Boolean = false,
    val shadowOpacity: Int = 75,
    val shadowSize: Int = 2,
    val outlineBlur: Int = 0,
    val customizeAss: Boolean = false,
    val backgroundPerLine: Boolean = true,
) {
    // Keep the existing constructor used by Swift callers.
    constructor(
        fontId: String,
        backgroundRadius: Int,
        shadowEnabled: Boolean,
        shadowOpacity: Int,
        shadowSize: Int,
    ) : this(fontId, backgroundRadius, shadowEnabled, shadowOpacity, shadowSize, customizeAss = false)

    fun normalized(): SubtitleAppearance = copy(
        fontId = fontId.takeIf { it in BuiltInSubtitleFonts || it.matches(Regex("custom-[a-f0-9-]{36}")) } ?: "default",
        backgroundRadius = backgroundRadius.coerceIn(0, 24),
        shadowOpacity = shadowOpacity.coerceIn(0, 100),
        shadowSize = shadowSize.coerceIn(1, 8),
        outlineBlur = outlineBlur.coerceIn(SUBTITLE_OUTLINE_BLUR_MIN, SUBTITLE_OUTLINE_BLUR_MAX),
    )
}

const val SUBTITLE_OUTLINE_BLUR_MIN = 0
const val SUBTITLE_OUTLINE_BLUR_MAX = 10

/** Softness scale Enhanced applies before handing outline blur to mpv's sub-blur. */
internal const val SUBTITLE_BLUR_SOFTNESS_SCALE = 1.5f
internal const val MPV_SUBTITLE_BLUR_MAX = 20f

/**
 * Performance-mode cap on outline blur handed to mpv's `sub-blur`. The blur is a
 * gaussian pass over the whole subtitle bitmap, paid per cue change and per frame
 * for animated ASS, so the full 0..15 range is too expensive on low-end GPUs
 * (Surface Go 2). The user's setting is untouched; turning performance mode off
 * restores it on the next style apply.
 */
internal const val PERFORMANCE_MODE_SUBTITLE_BLUR_MAX = 3f

internal fun cappedMpvSubtitleBlur(amount: Float, performanceMode: Boolean): Float =
    if (performanceMode) amount.coerceAtMost(PERFORMANCE_MODE_SUBTITLE_BLUR_MAX) else amount

/**
 * The single effective mpv `sub-blur` for a style. mpv has one blur for
 * outline+shadow, and the per-line opaque box consumes the outline slot, so
 * outline blur must not soften the box edge there. Computing this once (and
 * handing only this value to the deduping bridges) avoids the old desync:
 * bridge cached `max(shadow, outline)`, Kotlin then overwrote `sub-blur`
 * with the shadow value for per-line, and toggling per-line off deduped
 * against the cached max so the outline blur silently stayed gone. The
 * performance cap applies to the effective value, shadow included.
 */
internal fun SubtitleStyleState.mpvEffectiveSubtitleBlur(
    shadowBlur: Float,
    // Injectable so tests do not depend on the global repository, whose
    // Auto mode resolves from low-end detection of the host running them.
    performanceMode: Boolean =
        runCatching { PerformanceSettingsRepository.isEnabled }.getOrDefault(false),
): Float {
    val cappedShadow = cappedMpvSubtitleBlur(shadowBlur, performanceMode)
    return if (mpvSubtitleBorderStyle == "opaque-box") {
        cappedShadow
    } else {
        // Thread the same performanceMode through: the outline amount must not
        // re-read the global repository, or an injected/explicit mode would cap
        // the shadow but not the outline (and a mode toggle between the two
        // reads could mix capped and uncapped inputs in one effective value).
        maxOf(cappedShadow, mpvNativeOutlineBlurAmountFor(performanceMode))
    }
}

internal val BuiltInSubtitleFonts = listOf("default", "sans", "serif", "mono")
private val subtitleAppearanceJson = Json { ignoreUnknownKeys = true }

internal fun decodeSubtitleAppearance(value: String?): SubtitleAppearance =
    value?.let { runCatching { subtitleAppearanceJson.decodeFromString<SubtitleAppearance>(it).normalized() }.getOrNull() }
        ?: SubtitleAppearance()

internal fun SubtitleAppearance.encode(): String = subtitleAppearanceJson.encodeToString(normalized())

@Serializable
private data class StoredAssSubtitleStyle(
    val textColor: String? = null,
    val backgroundColor: String? = null,
    val outlineColor: String? = null,
    val outlineEnabled: Boolean? = null,
    val outlineWidth: Int? = null,
    val bold: Boolean? = null,
    val fontSizeSp: Int? = null,
    val bottomOffset: Int? = null,
    val appearance: SubtitleAppearance? = null,
)

internal fun decodeAssSubtitleStyle(value: String?): SubtitleStyleState {
    val defaults = SubtitleStyleState.DEFAULT
    val stored = value?.let {
        runCatching { subtitleAppearanceJson.decodeFromString<StoredAssSubtitleStyle>(it) }.getOrNull()
    } ?: return defaults
    return defaults.copy(
        textColor = subtitleColorFromStorage(stored.textColor) ?: defaults.textColor,
        backgroundColor = subtitleColorFromStorage(stored.backgroundColor) ?: defaults.backgroundColor,
        outlineColor = subtitleColorFromStorage(stored.outlineColor) ?: defaults.outlineColor,
        outlineEnabled = stored.outlineEnabled ?: defaults.outlineEnabled,
        outlineWidth = (stored.outlineWidth ?: defaults.outlineWidth).coerceIn(subtitleOutlineWidthRange),
        bold = stored.bold ?: defaults.bold,
        fontSizeSp = (stored.fontSizeSp ?: defaults.fontSizeSp).coerceIn(subtitleFontSizeRangeSp),
        bottomOffset = (stored.bottomOffset ?: defaults.bottomOffset).coerceIn(0, 200),
        appearance = stored.appearance?.normalized() ?: defaults.appearance,
    )
}

internal fun SubtitleStyleState.encodeAssStyle(): String = subtitleAppearanceJson.encodeToString(
    StoredAssSubtitleStyle(
        textColor = textColor.toStorageHexString(),
        backgroundColor = backgroundColor.toStorageHexString(),
        outlineColor = outlineColor.toStorageHexString(),
        outlineEnabled = outlineEnabled,
        outlineWidth = outlineWidth,
        bold = bold,
        fontSizeSp = fontSizeSp,
        bottomOffset = bottomOffset,
        appearance = appearance.normalized(),
    ),
)

internal val SubtitleStyleState.usesStyledOverlay: Boolean
    get() = appearance.fontId != "default" ||
        backgroundColor.alpha > 0f ||
        appearance.shadowEnabled ||
        (outlineEnabled && outlineWidth != SUBTITLE_OUTLINE_WIDTH_DEFAULT) ||
        (outlineEnabled && outlineWidth > 0 && appearance.outlineBlur > SUBTITLE_OUTLINE_BLUR_MIN)

internal val SubtitleStyleState.mpvNativeOutlineBlurLevel: Int
    get() = if (outlineEnabled && outlineWidth > 0) {
        appearance.outlineBlur.coerceIn(SUBTITLE_OUTLINE_BLUR_MIN, SUBTITLE_OUTLINE_BLUR_MAX)
    } else {
        SUBTITLE_OUTLINE_BLUR_MIN
    }

/**
 * mpv sub-blur amount for the outline blur setting (0..15, within mpv's range),
 * capped in performance mode (see [PERFORMANCE_MODE_SUBTITLE_BLUR_MAX]).
 * [performanceMode] is explicit so callers that already resolved it (see
 * [mpvEffectiveSubtitleBlur]) apply one consistent cap to shadow and outline.
 */
internal fun SubtitleStyleState.mpvNativeOutlineBlurAmountFor(performanceMode: Boolean): Float =
    cappedMpvSubtitleBlur(
        amount = (mpvNativeOutlineBlurLevel * SUBTITLE_BLUR_SOFTNESS_SCALE)
            .coerceIn(SUBTITLE_OUTLINE_BLUR_MIN.toFloat(), MPV_SUBTITLE_BLUR_MAX),
        performanceMode = performanceMode,
    )

internal val SubtitleStyleState.mpvNativeOutlineBlurAmount: Float
    get() = mpvNativeOutlineBlurAmountFor(
        performanceMode = runCatching { PerformanceSettingsRepository.isEnabled }.getOrDefault(false),
    )

/**
 * mpv `sub-border-style` for this style. The native bridges only know
 * background-box vs outline-and-shadow, which made "background per line" a dead
 * toggle in desktop playback: per-line needs libass BorderStyle 3 (opaque-box,
 * one box per line) instead of BorderStyle 4 (background-box, one box per event).
 * Trade-off: opaque-box consumes the outline slot (outline colour/size become box
 * colour/padding), so per-line + background loses the glyph outline in mpv.
 */
/**
 * Reduce the outline's ink density as blur increases (Enhanced parity), so a
 * blurred outline does not look like a wider, still-opaque border. Level 0 is 1.
 */
internal fun subtitleOutlineBlurOpacity(level: Int): Float {
    val safeLevel = level.coerceIn(SUBTITLE_OUTLINE_BLUR_MIN, SUBTITLE_OUTLINE_BLUR_MAX)
    return 1f / (1f + safeLevel * 0.4f)
}

internal val SubtitleStyleState.mpvSubtitleBorderStyle: String
    get() = when {
        // Match the bridges' "#00" alpha check on the serialized colour.
        backgroundColor.alpha * 255f < 1f -> "outline-and-shadow"
        appearance.backgroundPerLine -> "opaque-box"
        else -> "background-box"
    }

object SubtitleRendering {
    private fun isAss(codec: String): Boolean =
        codec.equals("ass", ignoreCase = true) || codec.equals("ssa", ignoreCase = true)

    fun assOverride(codec: String, customizeAss: Boolean, assScale: Double = 1.0): String = when {
        !isAss(codec) -> "no"
        customizeAss -> "force"
        abs(assScale - 1.0) > 0.001 -> "scale"
        else -> "no"
    }

    fun supportsTextOverlay(codec: String): Boolean = codec.lowercase() in setOf(
        "subrip", "srt", "webvtt", "text", "mov_text", "microdvd", "mpl2", "subviewer", "subviewer1", "sami", "realtext",
    )
}

internal val SubtitleStyleState.assScale: Double
    get() = fontSizeSp.toDouble() / SubtitleStyleState.DEFAULT.fontSizeSp

internal fun SubtitleStyleState.resetAppearance(): SubtitleStyleState = SubtitleStyleState.DEFAULT.copy(
    stripSdh = stripSdh,
    useForcedSubtitles = useForcedSubtitles,
    showOnlyPreferredLanguages = showOnlyPreferredLanguages,
)
