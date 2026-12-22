package com.nuvio.app.features.downloads

import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DownloadReResolveTest {
    private val item = DownloadItem(
        id = "dl1",
        contentType = "series",
        parentMetaId = "show",
        parentMetaType = "series",
        videoId = "show:1:1",
        title = "Show",
        seasonNumber = 1,
        episodeNumber = 1,
        streamTitle = "1080p WEB",
        providerName = "Addon A",
        providerAddonId = "addon:a",
        bingeGroup = "group-1",
        sourceUrl = "https://cdn.example.test/video.mkv?token=expired",
        fileName = "show.mkv",
        status = DownloadStatus.Failed,
        createdAtEpochMs = 0,
        updatedAtEpochMs = 0,
    )

    private fun stream(
        addonId: String = "addon:a",
        addonName: String = "Addon A",
        name: String? = "1080p WEB",
        url: String? = "https://cdn.example.test/video.mkv?token=fresh",
        bingeGroup: String? = "group-1",
        clearKeys: String? = null,
    ) = StreamItem(
        name = name,
        url = url,
        addonName = addonName,
        addonId = addonId,
        behaviorHints = StreamBehaviorHints(bingeGroup = bingeGroup, clearKeys = clearKeys),
    )

    @Test fun `same provider binge group and label ranks first`() {
        val exact = stream()
        val labelOnly = stream(bingeGroup = "other")
        val ranked = rankedReResolveCandidates(item, listOf(labelOnly, exact))
        assertEquals(listOf(exact, labelOnly), ranked)
    }

    @Test fun `different provider is never substituted`() {
        val other = stream(addonId = "addon:b", addonName = "Addon B")
        assertTrue(rankedReResolveCandidates(item, listOf(other)).isEmpty())
    }

    @Test fun `same provider but different release is rejected`() {
        val different = stream(name = "720p CAM", bingeGroup = "group-2")
        assertTrue(rankedReResolveCandidates(item, listOf(different)).isEmpty())
    }

    @Test fun `clearkey and non downloadable streams are rejected`() {
        val drm = stream(clearKeys = "kid:key")
        val playlist = stream(url = "https://cdn.example.test/video.m3u8")
        assertTrue(rankedReResolveCandidates(item, listOf(drm, playlist)).isEmpty())
    }
}
