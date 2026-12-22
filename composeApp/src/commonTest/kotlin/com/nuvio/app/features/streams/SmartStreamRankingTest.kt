package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SmartStreamRankingTest {

    private fun device(
        performanceMode: Boolean = false,
        memoryMb: Int = 16_384,
        longSidePx: Int = 3840,
        shortSidePx: Int = 2160,
    ) = SmartDeviceProfile(
        screen = SmartScreenInfo(
            longSidePx = longSidePx,
            shortSidePx = shortSidePx,
            hdrFormats = emptySet(),
            hevcHardware = true,
            av1Hardware = false,
            decodes4k = true,
            externalDisplay = false,
            isTablet = false,
        ),
        memoryMb = memoryMb,
        performanceMode = performanceMode,
    )

    private fun stream(name: String, addonId: String = "addon:test") = StreamItem(
        name = name,
        url = "https://example.com/${name.hashCode()}.mkv",
        addonName = "Test",
        addonId = addonId,
    )

    @Test
    fun `performance mode caps AUTO at 1080p even on a 4K monitor`() {
        val target = SmartStreamRanking.target(device(performanceMode = true), SmartStreamSettings())
        assertEquals(1080, target.lines)
    }

    @Test
    fun `AUTO follows the monitor when performance mode is off`() {
        val target = SmartStreamRanking.target(device(), SmartStreamSettings())
        assertEquals(2160, target.lines)
    }

    @Test
    fun `explicit 4K limit overrides the performance cap`() {
        val settings = SmartStreamSettings(resolutionLimit = SmartResolutionLimit.P4K)
        assertEquals(2160, SmartStreamRanking.target(device(performanceMode = true), settings).lines)
    }

    @Test
    fun `best match prefers instant 1080p over 4K DV AV1 in performance mode`() {
        val streams = listOf(
            stream("Movie 2160p DV AV1 REMUX 40 GB"),
            stream("Movie 1080p WEB-DL x264 4 GB"),
        )
        val ranking = SmartStreamRanking.rankForAutoPlay(
            streams = streams,
            settings = SmartStreamSettings(),
            device = device(performanceMode = true),
            debridEnabled = true,
            isEpisode = false,
        )
        assertTrue(ranking.ranked.first().stream.name!!.contains("1080p"))
    }

    @Test
    fun `downloaded copy groups first in smart sorted list`() {
        val downloaded = stream("Movie 720p", addonId = DOWNLOADED_ADDON_ID)
        val state = StreamsUiState(
            groups = listOf(
                AddonStreamGroup("Test", "addon:test", listOf(stream("Movie 1080p WEB-DL x264"))),
                AddonStreamGroup("Downloaded", DOWNLOADED_ADDON_ID, listOf(downloaded)),
            ),
        )
        val result = SmartStreamRanking.compute(
            listState = state,
            allState = state,
            settings = SmartStreamSettings(sortMode = SmartSortMode.HIGHEST_QUALITY),
            device = device(),
            debridEnabled = true,
            isEpisode = false,
        )
        assertEquals(downloaded, result.sortedStreams!!.first())
        assertEquals(downloaded, result.best!!.stream)
    }

    @Test
    fun `addon order mode leaves sorted list null for pin splitting`() {
        val state = StreamsUiState(
            groups = listOf(
                AddonStreamGroup("Test", "addon:test", listOf(stream("Movie 1080p"))),
            ),
        )
        val result = SmartStreamRanking.compute(
            listState = state,
            allState = state,
            settings = SmartStreamSettings(sortMode = SmartSortMode.ADDON_ORDER),
            device = device(),
            debridEnabled = true,
            isEpisode = false,
        )
        assertEquals(null, result.sortedStreams)
    }

    @Test
    fun `filters hide CAM and non-instant when asked`() {
        val cam = SmartStreamQuality.read(stream("Movie CAM 720p"))
        assertTrue(cam.isLowQuality)
        assertFalse(SmartStreamRanking.matches(cam, SmartStreamFilters()))
        assertTrue(SmartStreamRanking.matches(cam, SmartStreamFilters(hideLowQuality = false)))
    }

    @Test
    fun `own copies are instant and external or youtube streams are not`() {
        val cloud = StreamItem(
            name = "Movie 1080p",
            addonName = "Cloud",
            addonId = "nuvio-cloud",
        )
        assertEquals(SmartInstant.YES, SmartStreamQuality.read(cloud).instant)
        assertTrue(
            SmartStreamRanking.matches(
                SmartStreamQuality.read(cloud),
                SmartStreamFilters(instantOnly = true, hideLowQuality = false),
            ),
        )

        val external = StreamItem(
            name = "Movie 1080p",
            externalUrl = "https://example.com/watch",
            addonName = "Test",
            addonId = "addon:test",
        )
        assertEquals(SmartInstant.NO, SmartStreamQuality.read(external).instant)

        val youtube = StreamItem(
            name = "Movie 1080p",
            ytId = "dQw4w9WgXcQ",
            addonName = "Test",
            addonId = "addon:test",
        )
        assertEquals(SmartInstant.NO, SmartStreamQuality.read(youtube).instant)
    }

    @Test
    fun `settings encode decode round trips without mobile data`() {
        val settings = SmartStreamSettings(
            sortMode = SmartSortMode.SMALLEST_FILE,
            resolutionLimit = SmartResolutionLimit.P1080,
            autoPlay = true,
            smartSorting = false,
            filters = SmartStreamFilters(
                resolutions = setOf(SmartResolution.FHD1080),
                instantOnly = true,
                maxSizeGb = 10,
            ),
        )
        val decoded = SmartStreamSettingsRepository.decode(
            SmartStreamSettingsRepository.encode(settings),
        )
        assertEquals(settings, decoded)
        // A payload written by Enhanced (with a mobile= field) still decodes.
        val legacy = SmartStreamSettingsRepository.decode(
            SmartStreamSettingsRepository.encode(settings) + ";mobile=SAVE_DATA",
        )
        assertEquals(settings, legacy)
    }

    @Test
    fun `usenet is instant and cached external is not`() {
        val usenet = StreamItem(
            name = "Movie 1080p",
            nzbUrl = "https://example.com/movie.nzb",
            addonName = "Usenet",
            addonId = "usenet",
        )
        assertEquals(SmartInstant.YES, SmartStreamQuality.read(usenet).instant)

        val externalCached = StreamItem(
            name = "Movie 1080p",
            externalUrl = "https://example.com/watch",
            addonName = "Test",
            addonId = "addon:test",
            debridCacheStatus = StreamDebridCacheStatus(
                providerId = "premiumize",
                providerName = "Premiumize",
                state = StreamDebridCacheState.CACHED,
            ),
        )
        assertEquals(SmartInstant.NO, SmartStreamQuality.read(externalCached).instant)
    }

    @Test
    fun `play best respects provider filter and pins lead smart list`() {
        val pinned = stream("Movie 720p", addonId = "addon:pinned")
        val other = stream("Movie 2160p REMUX", addonId = "addon:other")
        val state = StreamsUiState(
            groups = listOf(
                AddonStreamGroup("Pinned", "addon:pinned", listOf(pinned)),
                AddonStreamGroup("Other", "addon:other", listOf(other)),
            ),
            selectedFilter = "addon:pinned",
        )
        val result = SmartStreamRanking.compute(
            listState = state,
            allState = state,
            settings = SmartStreamSettings(sortMode = SmartSortMode.HIGHEST_QUALITY),
            device = device(),
            debridEnabled = true,
            isEpisode = false,
            pinnedSourceIds = listOf(
                PinnedStreamSourcesRepository.sourceKeyFor(addonId = "addon:pinned", sourceName = null),
            ),
        )
        assertEquals(pinned, result.best!!.stream)
        assertEquals(pinned, result.sortedStreams!!.first())
    }
}
