package com.nuvio.app.features.player

/**
 * Customizable player buttons, ported from NuvioMobile-Enhanced
 * (PlayerToolbarLayout / LegacyPlayerButtonLayout) with Desktop defaults:
 * [PlayerToolbarLayout.Default] reproduces the pre-existing Desktop bottom
 * bar (first five actions on the bar, the rest behind the overflow arrow,
 * switch-engine only in the top toolbar), and the legacy defaults reproduce
 * the pre-existing legacy header / bottom pill. Storage ids and the encoded
 * format match Enhanced so profile sync values stay interchangeable; buttons
 * Desktop cannot render (rate, PiP, orientation, customize) are
 * dropped on decode, and Desktop-only live channels was added. Cast renders
 * only on Android (Chromecast); on desktop JVM it self-hides because no Cast
 * route is ever available (see ENHANCED_PORT.md cast scope).
 */
enum class PlayerToolbarButton(val storageId: String) {
    NEXT_EPISODE("next_episode"),
    SUBTITLES("subtitles"),
    AUDIO("audio"),
    CHAPTERS("chapters"),
    SOURCES("sources"),
    EPISODES("episodes"),
    LIVE_CHANNELS("live_channels"),
    SPEED("speed"),
    RESIZE("resize"),
    EXTERNAL_PLAYER("external_player"),
    QUALITY("quality"),
    PLAYBACK_INFO("playback_info"),
    VIDEO_SETTINGS("video_settings"),
    SUBMIT_INTRO("submit_intro"),
    SWITCH_ENGINE("switch_engine"),
    CAST("cast"),
    // Header button, not a bottom-bar action: BAR/OVERFLOW both show it in
    // the top toolbar, HIDDEN removes it (status pill still opens panel).
    PARTY("party"),
    ;

    companion object {
        fun fromStorageId(value: String): PlayerToolbarButton? =
            entries.firstOrNull { it.storageId == value }
    }
}

enum class PlayerControlBarAlignment(val storageId: String) {
    LEFT("left"),
    CENTER("center"),
    RIGHT("right"),
    ;

    companion object {
        fun fromStorageId(value: String?): PlayerControlBarAlignment =
            entries.firstOrNull { it.storageId.equals(value?.trim(), ignoreCase = true) } ?: LEFT
    }
}

enum class PlayerToolbarPlacement(val storageCode: String) {
    BAR("v"),
    OVERFLOW("o"),
    HIDDEN("h"),
    ;

    companion object {
        fun fromStorageCode(code: String, legacyHiddenMeansOverflow: Boolean): PlayerToolbarPlacement =
            when (code.trim().lowercase()) {
                "o" -> OVERFLOW
                "h" -> if (legacyHiddenMeansOverflow) OVERFLOW else HIDDEN
                else -> BAR
            }
    }
}

data class PlayerToolbarEntry(
    val button: PlayerToolbarButton,
    val placement: PlayerToolbarPlacement = PlayerToolbarPlacement.BAR,
) {
    constructor(button: PlayerToolbarButton, visible: Boolean) : this(
        button = button,
        placement = if (visible) PlayerToolbarPlacement.BAR else PlayerToolbarPlacement.OVERFLOW,
    )

    val visible: Boolean
        get() = placement == PlayerToolbarPlacement.BAR
}

data class PlayerToolbarLayout(
    val entries: List<PlayerToolbarEntry>,
    val alignment: PlayerControlBarAlignment = PlayerControlBarAlignment.LEFT,
) {
    val visibleButtons: List<PlayerToolbarButton>
        get() = entries.filter { it.placement == PlayerToolbarPlacement.BAR }.map { it.button }

    val overflowButtons: List<PlayerToolbarButton>
        get() = entries.filter { it.placement == PlayerToolbarPlacement.OVERFLOW }.map { it.button }

    val hiddenButtons: List<PlayerToolbarButton>
        get() = entries.filter { it.placement == PlayerToolbarPlacement.HIDDEN }.map { it.button }

    val showOverflowArrow: Boolean
        get() = overflowButtons.isNotEmpty()

    fun withPlacement(button: PlayerToolbarButton, placement: PlayerToolbarPlacement): PlayerToolbarLayout =
        copy(entries = entries.map { if (it.button == button) it.copy(placement = placement) else it })

    fun withVisibility(button: PlayerToolbarButton, visible: Boolean): PlayerToolbarLayout =
        withPlacement(button, if (visible) PlayerToolbarPlacement.BAR else PlayerToolbarPlacement.HIDDEN)

    fun withAlignment(newAlignment: PlayerControlBarAlignment): PlayerToolbarLayout =
        copy(alignment = newAlignment)

    fun moved(fromIndex: Int, toIndex: Int): PlayerToolbarLayout {
        if (fromIndex !in entries.indices || toIndex !in entries.indices || fromIndex == toIndex) return this
        val updated = entries.toMutableList()
        updated.add(toIndex, updated.removeAt(fromIndex))
        return copy(entries = updated)
    }

    fun encode(): String {
        val base = entries.joinToString(",") { entry ->
            "${entry.button.storageId}:${entry.placement.storageCode}"
        }
        return "$base;v2;align=${alignment.storageId}"
    }

    companion object {
        /** Current Desktop layout: first five actions on the bar, rest in overflow. */
        val Default = PlayerToolbarLayout(
            entries = listOf(
                PlayerToolbarButton.NEXT_EPISODE,
                PlayerToolbarButton.SUBTITLES,
                PlayerToolbarButton.AUDIO,
                PlayerToolbarButton.CHAPTERS,
                PlayerToolbarButton.SOURCES,
            ).map { PlayerToolbarEntry(it, PlayerToolbarPlacement.BAR) } +
                listOf(
                    PlayerToolbarButton.EPISODES,
                    PlayerToolbarButton.LIVE_CHANNELS,
                    PlayerToolbarButton.SPEED,
                    PlayerToolbarButton.RESIZE,
                    PlayerToolbarButton.EXTERNAL_PLAYER,
                    PlayerToolbarButton.QUALITY,
                    PlayerToolbarButton.PLAYBACK_INFO,
                    PlayerToolbarButton.VIDEO_SETTINGS,
                    PlayerToolbarButton.SUBMIT_INTRO,
                    // Self-hides unless an Android Cast route is available.
                    PlayerToolbarButton.CAST,
                ).map { PlayerToolbarEntry(it, PlayerToolbarPlacement.OVERFLOW) } +
                // Switch-engine lives in the top toolbar on Desktop; opt-in here.
                PlayerToolbarEntry(PlayerToolbarButton.SWITCH_ENGINE, PlayerToolbarPlacement.HIDDEN) +
                // Party also lives in the header; OVERFLOW = shown there.
                PlayerToolbarEntry(PlayerToolbarButton.PARTY, PlayerToolbarPlacement.OVERFLOW),
        )

        fun decode(value: String?): PlayerToolbarLayout {
            if (value.isNullOrBlank()) return Default
            val segments = value.split(';')
            val entriesPart = segments.firstOrNull().orEmpty()
            var isV2 = false
            var alignment = PlayerControlBarAlignment.LEFT
            var legacyOverflowEnabled = true
            for (meta in segments.drop(1)) {
                val trimmed = meta.trim()
                if (trimmed.equals("v2", ignoreCase = true)) {
                    isV2 = true
                    continue
                }
                val key = trimmed.substringBefore('=').trim().lowercase()
                val rawVal = trimmed.substringAfter('=', "").trim()
                when (key) {
                    "align" -> alignment = PlayerControlBarAlignment.fromStorageId(rawVal)
                    "overflow" -> legacyOverflowEnabled = rawVal == "1" || rawVal.equals("true", ignoreCase = true)
                }
            }
            val rawTokens = entriesPart.split(',')
            val hasExplicitOverflowToken = rawTokens.any { token ->
                token.substringAfter(':', "").trim().equals("o", ignoreCase = true)
            }
            val legacyHiddenMeansOverflow = !isV2 && !hasExplicitOverflowToken && legacyOverflowEnabled
            val parsed = rawTokens.mapNotNull { token ->
                val button = PlayerToolbarButton.fromStorageId(token.substringBefore(':').trim())
                    ?: return@mapNotNull null
                val rawCode = token.substringAfter(':', "v")
                PlayerToolbarEntry(
                    button = button,
                    placement = PlayerToolbarPlacement.fromStorageCode(
                        code = rawCode,
                        legacyHiddenMeansOverflow = legacyHiddenMeansOverflow,
                    ),
                )
            }.distinctBy { it.button }
            val missing = Default.entries.filter { default -> parsed.none { it.button == default.button } }
            return PlayerToolbarLayout(
                entries = parsed + missing,
                alignment = alignment,
            )
        }
    }
}
