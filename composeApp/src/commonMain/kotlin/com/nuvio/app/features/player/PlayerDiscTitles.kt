package com.nuvio.app.features.player

/**
 * Disc titles read from mpv through a string property getter, as the desktop
 * bridge exposes it.
 *
 * Newer mpv builds list Blu-ray/DVD titles as `disc-title-list` (selected
 * through the `disc-title` property). Older builds expose the same titles as
 * editions instead: `edition-list` entries titled
 * `title: 1 (00:00:26.000) (00000.mpls)` (the playlist part is Blu-ray only),
 * selected through the `edition` property. Only entries in that disc shape
 * count, so Matroska editions and HLS variants never surface as disc titles.
 *
 * The feature is the longest title; mpv's own default edition is usually the
 * main title, but a default pointing at a menu-length title must not become
 * the feature watch progress is tracked against.
 */
internal data class MpvDiscTitleList(
    val titles: List<PlayerDiscTitle>,
    val activeIndex: Int,
    val featureIndex: Int,
    /** Value to write to [selectProperty] for each title, by title index. */
    val selectIds: List<Int>,
    /** `disc-title` or `edition`, whichever listed the titles. */
    val selectProperty: String,
) {
    val activeSelectId: Int get() = selectIds.getOrElse(activeIndex) { -1 }
}

internal fun mpvDiscTitles(property: (String) -> String?): MpvDiscTitleList? =
    mpvDiscTitleList(property) ?: mpvEditionDiscTitles(property)

private fun mpvDiscTitleList(property: (String) -> String?): MpvDiscTitleList? {
    val count = property("disc-title-list/count")?.trim()?.toIntOrNull() ?: return null
    if (count < 2) return null
    val entries = (0 until count).map { i ->
        val durationSeconds = property("disc-title-list/$i/duration")?.trim()?.toDoubleOrNull()
            ?: property("disc-title-list/$i/length")?.trim()?.toDoubleOrNull()
        DiscEntry(
            name = property("disc-title-list/$i/title")?.trim()?.takeIf { it.isNotBlank() }
                ?: "Title ${i + 1}",
            durationMs = ((durationSeconds ?: 0.0) * 1000.0).toLong().coerceAtLeast(0L),
            selectId = property("disc-title-list/$i/id")?.trim()?.toIntOrNull() ?: i,
            playlistName = null,
        )
    }
    val activeId = property("disc-title")?.trim()?.toIntOrNull()
    return entries.toDiscTitleList(
        activeIndex = entries.indexOfFirst { it.selectId == activeId },
        selectProperty = "disc-title",
    )
}

private val MpvDiscEditionTitle = Regex(
    """^title:\s*(\d+)\s*\((\d+):(\d{2}):(\d{2})(?:\.(\d+))?\)(?:\s*\(([^)]+)\))?\s*$""",
    RegexOption.IGNORE_CASE,
)

private fun mpvEditionDiscTitles(property: (String) -> String?): MpvDiscTitleList? {
    val count = property("edition-list/count")?.trim()?.toIntOrNull() ?: return null
    if (count < 2) return null
    val entries = (0 until count).mapNotNull { i ->
        val title = property("edition-list/$i/title")?.trim() ?: return@mapNotNull null
        val match = MpvDiscEditionTitle.matchEntire(title) ?: return@mapNotNull null
        val (number, hours, minutes, seconds, fraction, playlist) = match.destructured
        val durationMs = ((hours.toLong() * 3600 + minutes.toLong() * 60 + seconds.toLong()) * 1000) +
            fraction.padEnd(3, '0').take(3).toLongOrNull().let { it ?: 0L }
        DiscEntry(
            name = "Title $number",
            durationMs = durationMs,
            selectId = property("edition-list/$i/id")?.trim()?.toIntOrNull() ?: i,
            playlistName = playlist.takeIf { it.isNotBlank() },
        )
    }
    if (entries.size < 2) return null
    val activeId = property("edition")?.trim()?.toIntOrNull()
    return entries.toDiscTitleList(
        activeIndex = entries.indexOfFirst { it.selectId == activeId },
        selectProperty = "edition",
    )
}

private data class DiscEntry(
    val name: String,
    val durationMs: Long,
    val selectId: Int,
    val playlistName: String?,
)

private fun List<DiscEntry>.toDiscTitleList(activeIndex: Int, selectProperty: String): MpvDiscTitleList {
    val featureIndex = indices.maxByOrNull { this[it].durationMs } ?: 0
    return MpvDiscTitleList(
        titles = mapIndexed { index, entry ->
            PlayerDiscTitle(
                name = entry.name,
                durationMs = entry.durationMs,
                isFeature = index == featureIndex,
                playlistName = entry.playlistName,
            )
        },
        // mpv may sit on a non-title edition (a disc menu); the feature is
        // the least wrong "current" until playback lands on a title.
        activeIndex = if (activeIndex >= 0) activeIndex else featureIndex,
        featureIndex = featureIndex,
        selectIds = map { it.selectId },
        selectProperty = selectProperty,
    )
}
