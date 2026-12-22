package com.nuvio.app.features.livetv

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Live TV EPG had no tests at all (swarm3/test-gaps.md #4): XMLTV parsing,
 * the retained window, now/next lookup and channel matching are pure and
 * fixture-driven here. The desktop gzip path is covered in desktopTest.
 */
class LiveTvEpgTest {

    // 2026-01-01T00:00:00Z
    private val windowStart = 1_767_225_600_000L
    private val hour = 3_600_000L
    private val windowEnd = windowStart + 48 * hour

    private val guideXml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <tv>
          <channel id="News.One">
            <display-name>News One</display-name>
            <display-name>News One HD</display-name>
          </channel>
          <channel id="movies.example"><display-name>Movies</display-name></channel>
          <channel id="empty.example"><display-name>Empty</display-name></channel>
          <programme start="20251231220000 +0000" stop="20251231230000 +0000" channel="News.One">
            <title>Before Window</title>
          </programme>
          <programme start="20251231233000 +0000" stop="20260101003000 +0000" channel="News.One">
            <title>Overlaps Start</title>
          </programme>
          <programme start="20260101120000 +0000" stop="20260101130000 +0000" channel="News.One">
            <title>Midday &amp; Weather</title>
            <desc><![CDATA[News <live> & weather]]></desc>
            <category>News</category>
          </programme>
          <programme start="20260101130000 +0000" channel="News.One">
            <title>No Stop Time</title>
          </programme>
          <programme start="20260101140000 +0000" stop="20260101150000 +0000" channel="News.One">
            <title>Afternoon</title>
          </programme>
          <programme start="20260105000000 +0000" stop="20260105010000 +0000" channel="News.One">
            <title>After Window</title>
          </programme>
          <programme start="20260101120000 +0200" stop="20260101130000 +0200" channel="movies.example">
            <title>Offset Film</title>
          </programme>
          <programme start="not-a-time" stop="20260101130000 +0000" channel="movies.example">
            <title>Broken</title>
          </programme>
          <programme start="20260101120000 +0000" stop="20260101130000 +0000" channel="unknown.example">
            <title>Undeclared Channel</title>
          </programme>
        </tv>
    """.trimIndent()

    @Test
    fun parseKeepsOnlyWindowProgrammesSortedWithEntitiesDecoded() = runTest {
        val guide = parseXmltvGuide(guideXml, windowStart, windowEnd)

        val news = guide.programsByEpgKey.getValue("news.one")
        assertEquals(
            listOf("Overlaps Start", "Midday & Weather", "No Stop Time", "Afternoon"),
            news.map { it.title },
        )
        assertEquals("News <live> & weather", news[1].description)
        assertEquals("News", news[1].category)
        // Missing stop is inferred from the next programme's start.
        assertEquals(news[3].startMillis, news[2].endMillis)
        // Programmes for undeclared channels are still retained by id.
        assertEquals(
            listOf("Undeclared Channel"),
            guide.programsByEpgKey.getValue("unknown.example").map { it.title },
        )
        // Channels with no retained programmes get no name mapping.
        assertTrue(guide.epgKeysByName.values.none { it == "empty.example" })
    }

    @Test
    fun parseAppliesTimezoneOffsets() = runTest {
        val guide = parseXmltvGuide(guideXml, windowStart, windowEnd)
        val film = guide.programsByEpgKey.getValue("movies.example").single()
        // 12:00 at +0200 is 10:00 UTC, two hours before the UTC midday news.
        assertEquals(windowStart + 10 * hour, film.startMillis)
        assertEquals(windowStart + 11 * hour, film.endMillis)
    }

    @Test
    fun channelMatchingUsesEpgIdThenNormalizedName() = runTest {
        val guide = parseXmltvGuide(guideXml, windowStart, windowEnd)
        val channels = listOf(
            LiveTvChannel(id = "c1", name = "Whatever", streamUrl = "http://x/1", epgId = "NEWS.ONE"),
            LiveTvChannel(id = "c2", name = "UK: News One FHD", streamUrl = "http://x/2"),
            LiveTvChannel(id = "c3", name = "Movies (1080p)", streamUrl = "http://x/3"),
            LiveTvChannel(id = "c4", name = "No Guide", streamUrl = "http://x/4"),
        )
        val matched = matchEpgToChannels(channels, listOf(guide))
        assertEquals(4, matched.getValue("c1").size)
        assertEquals(matched.getValue("c1"), matched.getValue("c2"))
        assertEquals(listOf("Offset Film"), matched.getValue("c3").map { it.title })
        assertTrue("c4" !in matched)
        assertTrue(matchEpgToChannels(channels, emptyList()).isEmpty())
        assertTrue(matchEpgToChannels(emptyList(), listOf(guide)).isEmpty())
    }

    @Test
    fun currentNextAndUpcomingRespectBoundaries() {
        val programs = finalizeEpgPrograms(
            listOf(
                LiveTvEpgProgram("B", windowStart + hour, windowStart + 2 * hour),
                LiveTvEpgProgram("A", windowStart, windowStart + hour),
                LiveTvEpgProgram("A duplicate start", windowStart, windowStart + hour),
                LiveTvEpgProgram("C no end", windowStart + 2 * hour, -1L),
            ),
            windowStart,
        )
        assertEquals(listOf("A", "B", "C no end"), programs.map { it.title })
        // Last programme with no stop gets the one-hour default duration.
        assertEquals(windowStart + 3 * hour, programs.last().endMillis)

        assertEquals("A", programs.currentProgram(windowStart)?.title)
        assertEquals("B", programs.currentProgram(windowStart + hour)?.title)
        assertNull(programs.currentProgram(windowStart - 1))
        assertNull(programs.currentProgram(windowStart + 3 * hour))
        assertEquals("B", programs.nextProgram(windowStart + 1)?.title)
        assertEquals("B", programs.nextProgram(windowStart + hour)?.title)
        assertNull(programs.nextProgram(windowStart + 3 * hour))
        assertEquals(
            listOf("B", "C no end"),
            programs.upcomingPrograms(windowStart + hour).map { it.title },
        )
    }

    @Test
    fun finalizeDropsProgrammesEndingBeforeWindow() {
        val programs = finalizeEpgPrograms(
            listOf(
                LiveTvEpgProgram("Old", windowStart - 2 * hour, windowStart - hour),
                LiveTvEpgProgram("Current", windowStart - hour, windowStart + hour),
            ),
            windowStart,
        )
        assertEquals(listOf("Current"), programs.map { it.title })
    }

    @Test
    fun xmltvTimeParsing() {
        assertEquals(1_767_268_800_000L, parseXmltvTime("20260101120000 +0000"))
        assertEquals(1_767_261_600_000L, parseXmltvTime("20260101120000 +0200"))
        assertEquals(1_767_268_800_000L, parseXmltvTime("202601011200"))
        assertEquals(1_709_251_170_000L, parseXmltvTime("20240229235930 +0000"))
        assertNull(parseXmltvTime(""))
        assertNull(parseXmltvTime("20260101"))
        assertNull(parseXmltvTime("20261301120000 +0000"))
        assertNull(parseXmltvTime("20260101250000 +0000"))
        assertNull(parseXmltvTime("not-a-time"))
    }

    @Test
    fun channelNameNormalizationStripsQualityAndDecorations() {
        assertEquals("newsone", normalizeEpgChannelName("News One HD"))
        assertEquals("newsone", normalizeEpgChannelName("UK: News One [1080p]"))
        assertEquals("movies", normalizeEpgChannelName("Movies (4K)"))
        assertEquals("hd", normalizeEpgChannelName("HD"))
        assertEquals("", normalizeEpgChannelName("  "))
        assertEquals("news.one", liveTvEpgKey("  News.One "))
    }

    @Test
    fun xmlEntityDecoding() {
        assertEquals("a & b <c> \"d\" 'e'", decodeXmlEntities("a &amp; b &lt;c&gt; &quot;d&quot; &apos;e&apos;"))
        assertEquals("it's", decodeXmlEntities("it&#39;s"))
        assertEquals("it's", decodeXmlEntities("it&#x27;s"))
        assertEquals("plain", decodeXmlEntities("plain"))
        assertEquals("&unknown;", decodeXmlEntities("&unknown;"))
    }
}
