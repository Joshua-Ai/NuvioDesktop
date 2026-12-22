package com.nuvio.app.features.usenet

import com.nuvio.app.features.debrid.DebridSettings
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.Test

class DetailedPresetTest {
    // The detailed preset's templates, inline until DebridStreamFormatterDefaults carries them.
    val DETAILED_NAME_TEMPLATE =
        // The arrow leads only a name with something after it: one with nothing known renders blank and keeps its
        // usual text.
        "{stream.resolution::=2160p::or::stream.resolution::=1440p::or::stream.resolution::=1080p::or::stream.resolution::=720p" +
        "::or::stream.quality::exists::or::stream.visualTags::exists::or::stream.tier::exists[\"▶ \"||\"\"]}" +
        "{stream.resolution::=2160p[\"4K\"||\"\"]}{stream.resolution::=1440p[\"QHD\"||\"\"]}" +
        "{stream.resolution::=1080p[\"FHD\"||\"\"]}{stream.resolution::=720p[\"HD\"||\"\"]}" +
        "{stream.quality::exists[\" {stream.quality}\"||\"\"]}{stream.visualTags::exists[\" {stream.visualTags::join(' ')}\"||\"\"]}" +
        "{stream.tier::exists[\" {stream.tier}\"||\"\"]}"

    val DETAILED_DESCRIPTION_TEMPLATE = listOf(
        "{stream.title::exists[\"🎬 {stream.title}\"||\"\"]}{stream.year::exists[\" ({stream.year})\"||\"\"]}" +
            "{stream.seasonEpisode::exists[\" {stream.seasonEpisode::join(' ')}\"||\"\"]}{stream.edition::exists[\" · {stream.edition}\"||\"\"]}",
        "{stream.quality::exists[\"📀 {stream.quality}\"||\"\"]}{stream.encode::exists[\" · {stream.encode}\"||\"\"]}" +
            "{stream.network::exists[\" · 📺 {stream.network}\"||\"\"]}",
        "{stream.audioTags::exists[\"🔊 {stream.audioTags::join(' ')}\"||\"\"]}" +
            "{stream.audioChannels::exists[\" {stream.audioChannels::join(' ')}\"||\"\"]}" +
            "{stream.languageEmojis::exists[\" 🌐 {stream.languageEmojis::join(' ')}\"||\"\"]}",
        "{stream.size::>0[\"📦 {stream.size::bytes}\"||\"\"]}{stream.bitrate::exists[\" · {stream.bitrate}\"||\"\"]}" +
            "{stream.age::exists[\" · ⏳ {stream.age}\"||\"\"]}",
        "{service.shortName::exists[\"⚡ {service.shortName}\"||\"\"]}{stream.indexer::exists[\" · 🔎 {stream.indexer}\"||\"\"]}" +
            "{stream.releaseGroup::exists[\" · 🏷️ {stream.releaseGroup}\"||\"\"]}"
    ).joinToString("\n")
    private val preset = DebridSettings(streamNameTemplate = DETAILED_NAME_TEMPLATE,
        streamDescriptionTemplate = DETAILED_DESCRIPTION_TEMPLATE)
    private val now = 1_800_000_000_000L

    private fun render(title: String, ageDays: Long, bitrate: String?, tier: String?): Pair<String, String> {
        val release = UsenetRelease(title, "nzb", size = 60L shl 30, publishedAt = now - ageDays * 86_400_000L,
            indexerName = "Indexer")
        return StreamResultFormatter.render(preset, UsenetResultValues.of(release, episodeSize = null, failed = false,
            languageEmoji = StreamResultFormatter::languageEmoji, now = now, bitrate = bitrate, tier = tier))
    }

    @Test fun `the detailed preset shows a film's fields line by line`() {
        val (name, description) = render("Movie.Title.2024.2160p.UHD.BluRay.REMUX.DV.HDR10Plus.HEVC.TrueHD.Atmos.7.1-FraMeSToR",
            ageDays = 3, bitrate = "72 Mbps", tier = "T1")
        assertTrue(name.startsWith("▶ 4K") && "DV" in name && name.endsWith("T1"), name)
        val lines = description.lines()
        assertTrue(lines.any { it.startsWith("🔊 TrueHD Atmos 7.1") }, description)
        assertTrue(lines.any { it.startsWith("📦 ") && "72 Mbps" in it && "⏳ 3d" in it }, description)
        assertTrue(lines.any { it.startsWith("⚡ Usenet") && "🔎 Indexer" in it && "🏷️ FraMeSToR" in it }, description)
    }

    @Test fun `the detailed preset shows an episode and its network`() {
        val (_, description) = render("Show.Name.S01E01.2160p.AMZN.WEB-DL.DDP5.1.Atmos.DV.HDR10.H.265-NTb",
            ageDays = 12, bitrate = null, tier = null)
        assertTrue(description.lines().any { "S01E01" in it }, description)
        assertTrue(description.lines().any { "📺 Amazon" in it }, description)
    }

    @Test fun `a result the name says nothing about renders no name and keeps its usual one`() {
        // Without resolution, quality, picture tags or tier the arrow has nothing to lead.
        assertEquals("", render("a1b2c3d4e5f6a7b8", ageDays = 3, bitrate = null, tier = null).first)
        assertEquals("▶ BluRay", render("Movie.Title.2024.BluRay-GRP", ageDays = 3, bitrate = null, tier = null).first)
    }
}
