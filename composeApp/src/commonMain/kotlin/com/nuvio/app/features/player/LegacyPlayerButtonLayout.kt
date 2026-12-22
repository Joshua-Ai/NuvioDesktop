package com.nuvio.app.features.player

/** Legacy-layout buttons; see [PlayerToolbarButton] for the porting notes. */
enum class LegacyBottomButton(val storageId: String) {
    RESIZE("resize"),
    SPEED("speed"),
    SUBTITLES("subtitles"),
    AUDIO("audio"),
    CHAPTERS("chapters"),
    SOURCES("sources"),
    EPISODES("episodes"),
    LIVE_CHANNELS("live_channels"),
    QUALITY("quality"),
}

enum class LegacyTopButton(val storageId: String) {
    SUBMIT_INTRO("submit_intro"),
    EXTERNAL_PLAYER("external_player"),
    PARTY("party"),
    CAST("cast"),
    LOCK("lock"),
    VIDEO_SETTINGS("video_settings"),
    SWITCH_ENGINE("switch_engine"),
    PLAYBACK_INFO("playback_info"),
}

data class PlayerButtonEntry<B : Enum<B>>(
    val button: B,
    val visible: Boolean,
)

data class PlayerButtonLayout<B : Enum<B>>(val entries: List<PlayerButtonEntry<B>>) {
    val visibleButtons: List<B>
        get() = entries.filter { it.visible }.map { it.button }

    fun withVisibility(button: B, visible: Boolean): PlayerButtonLayout<B> =
        PlayerButtonLayout(entries.map { if (it.button == button) it.copy(visible = visible) else it })

    fun moved(fromIndex: Int, toIndex: Int): PlayerButtonLayout<B> {
        if (fromIndex !in entries.indices || toIndex !in entries.indices || fromIndex == toIndex) return this
        val updated = entries.toMutableList()
        updated.add(toIndex, updated.removeAt(fromIndex))
        return PlayerButtonLayout(updated)
    }

    fun encode(storageId: (B) -> String): String = entries.joinToString(",") { entry ->
        "${storageId(entry.button)}:${if (entry.visible) "v" else "h"}"
    }

    companion object {
        fun <B : Enum<B>> allVisible(buttons: List<B>): PlayerButtonLayout<B> =
            PlayerButtonLayout(buttons.map { PlayerButtonEntry(it, visible = true) })

        fun <B : Enum<B>> decode(
            value: String?,
            buttons: List<B>,
            defaultLayout: PlayerButtonLayout<B>,
            storageId: (B) -> String,
        ): PlayerButtonLayout<B> {
            if (value.isNullOrBlank()) return defaultLayout
            val parsed = value.split(',').mapNotNull { token ->
                val id = token.substringBefore(':').trim()
                val button = buttons.firstOrNull { storageId(it) == id } ?: return@mapNotNull null
                PlayerButtonEntry(button, visible = token.substringAfter(':', "v").trim() != "h")
            }.distinctBy { it.button }
            // Buttons absent from a stored/synced value keep their Desktop
            // default visibility (quality/switch/info default hidden), unlike
            // Enhanced which defaults missing buttons to visible.
            val missing = defaultLayout.entries.filter { default -> parsed.none { it.button == default.button } }
            return PlayerButtonLayout(parsed + missing)
        }
    }
}

typealias LegacyBottomButtonLayout = PlayerButtonLayout<LegacyBottomButton>
typealias LegacyTopButtonLayout = PlayerButtonLayout<LegacyTopButton>

object LegacyPlayerButtonLayouts {
    /** Current Desktop legacy bottom pill; quality is opt-in. */
    val DefaultBottom: LegacyBottomButtonLayout = PlayerButtonLayout(
        LegacyBottomButton.entries.map {
            PlayerButtonEntry(it, visible = it != LegacyBottomButton.QUALITY)
        },
    )

    /** Current Desktop legacy header (close always stays); switch/info opt-in. */
    val DefaultTop: LegacyTopButtonLayout = PlayerButtonLayout(
        LegacyTopButton.entries.map {
            PlayerButtonEntry(
                it,
                visible = it != LegacyTopButton.SWITCH_ENGINE &&
                    it != LegacyTopButton.PLAYBACK_INFO,
            )
        },
    )

    fun encodeBottom(layout: LegacyBottomButtonLayout): String = layout.encode { it.storageId }
    fun encodeTop(layout: LegacyTopButtonLayout): String = layout.encode { it.storageId }

    fun decodeBottom(value: String?): LegacyBottomButtonLayout =
        PlayerButtonLayout.decode(value, LegacyBottomButton.entries, DefaultBottom) { it.storageId }

    fun decodeTop(value: String?): LegacyTopButtonLayout =
        PlayerButtonLayout.decode(value, LegacyTopButton.entries, DefaultTop) { it.storageId }
}
