package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadQueuePolicyTest {
    private fun item(
        id: String,
        status: DownloadStatus = DownloadStatus.Queued,
        createdAt: Long = 0,
        show: String? = "show",
        episode: Int? = 1,
    ) = DownloadItem(
        id = id,
        contentType = if (episode == null) "movie" else "series",
        parentMetaId = show.orEmpty(),
        parentMetaType = if (episode == null) "movie" else "series",
        videoId = id,
        title = id,
        seasonNumber = episode?.let { 1 },
        episodeNumber = episode,
        streamTitle = "stream",
        providerName = "provider",
        sourceUrl = "https://example.test/video.mkv",
        fileName = "$id.mkv",
        status = status,
        createdAtEpochMs = createdAt,
        updatedAtEpochMs = createdAt,
    )

    @Test fun `network policy blocks starts`() {
        assertFalse(DownloadQueuePolicy(3, 2, 2, false).canStart("show", emptyList()))
    }

    @Test fun `queued items remain queued while network policy disallows downloads`() {
        val queued = listOf(item("first", createdAt = 1), item("second", createdAt = 2))
        assertEquals(null, DownloadQueuePolicy(3, 2, 2, false).nextToStart(queued))
        assertEquals(2, queued.count { it.status == DownloadStatus.Queued })
    }

    @Test fun `total limit blocks starts`() {
        val running = listOf(item("a", DownloadStatus.Downloading), item("b", DownloadStatus.Downloading, show = "other"))
        assertFalse(DownloadQueuePolicy(2, 3, 3, true).canStart("third", running))
    }

    @Test fun `per show limit blocks starts`() {
        assertFalse(DownloadQueuePolicy(4, 1, 3, true).canStart("show", listOf(item("a", DownloadStatus.Downloading))))
    }

    @Test fun `max shows blocks new show`() {
        assertFalse(DownloadQueuePolicy(4, 2, 1, true).canStart("other", listOf(item("a", DownloadStatus.Downloading))))
    }

    @Test fun `movie with null show key may start`() {
        assertTrue(DownloadQueuePolicy(1, 1, 1, true).canStart(null, emptyList()))
    }

    @Test fun `performance cap of one demotes younger running downloads`() {
        val running = listOf(
            item("newest", DownloadStatus.Downloading, createdAt = 3, show = "c"),
            item("oldest", DownloadStatus.Downloading, createdAt = 1, show = "a"),
            item("middle", DownloadStatus.Downloading, createdAt = 2, show = "b"),
        )
        val excess = DownloadQueuePolicy(1, 3, 3, true).excessDownloading(running)
        assertEquals(listOf("middle", "newest"), excess.map { it.id })
    }

    @Test fun `running downloads within limits are not excess`() {
        val running = listOf(
            item("a", DownloadStatus.Downloading, createdAt = 1, show = "a"),
            item("b", DownloadStatus.Downloading, createdAt = 2, show = "b"),
        )
        assertEquals(emptyList(), DownloadQueuePolicy(2, 3, 3, true).excessDownloading(running))
    }

    @Test fun `per show shrink demotes excess episodes of that show only`() {
        val running = listOf(
            item("ep1", DownloadStatus.Downloading, createdAt = 1, show = "show", episode = 1),
            item("ep2", DownloadStatus.Downloading, createdAt = 2, show = "show", episode = 2),
            item("other", DownloadStatus.Downloading, createdAt = 3, show = "other", episode = 1),
        )
        val excess = DownloadQueuePolicy(5, 1, 5, true).excessDownloading(running)
        assertEquals(listOf("ep2"), excess.map { it.id })
    }

    @Test fun `next queued is oldest eligible and skips blocked item`() {
        val items = listOf(
            item("blocked", createdAt = 1, show = "blocked"),
            item("newer", createdAt = 3, show = "active"),
            item("older", createdAt = 2, show = "active"),
            item("running", DownloadStatus.Downloading, show = "active"),
        )
        val policy = DownloadQueuePolicy(3, 2, 1, true)
        assertEquals("older", policy.nextToStart(items)?.id)
    }

    @Test fun `download rate cap only beside playback`() {
        assertEquals(null, downloadRateCapBytesPerSecond(playbackActive = false, performanceMode = false))
        assertEquals(null, downloadRateCapBytesPerSecond(playbackActive = false, performanceMode = true))
        assertEquals(
            PlaybackDownloadRateCapBytesPerSecond,
            downloadRateCapBytesPerSecond(playbackActive = true, performanceMode = false),
        )
        assertEquals(
            PerformancePlaybackDownloadRateCapBytesPerSecond,
            downloadRateCapBytesPerSecond(playbackActive = true, performanceMode = true),
        )
        assertTrue(
            PerformancePlaybackDownloadRateCapBytesPerSecond <
                PlaybackDownloadRateCapBytesPerSecond,
        )
    }

    @Test fun `throttle delay paces bursts to the cap`() {
        val cap = PlaybackDownloadRateCapBytesPerSecond
        // A full second's budget written instantly waits the whole second.
        assertEquals(1_000L, downloadThrottleDelayMs(cap, cap, elapsedMs = 0L))
        // Half the budget in 250 ms waits the remaining 250 ms.
        assertEquals(250L, downloadThrottleDelayMs(cap / 2, cap, elapsedMs = 250L))
        // Already under the cap: no wait.
        assertEquals(0L, downloadThrottleDelayMs(cap / 2, cap, elapsedMs = 600L))
        assertEquals(0L, downloadThrottleDelayMs(0L, cap, elapsedMs = 0L))
        assertEquals(0L, downloadThrottleDelayMs(cap, capBytesPerSecond = 0L, elapsedMs = 0L))
    }

    @Test fun `progress persist interval stretches beside playback`() {
        assertEquals(5_000L, downloadProgressPersistIntervalMs(playbackActive = false, performanceMode = false))
        assertEquals(15_000L, downloadProgressPersistIntervalMs(playbackActive = true, performanceMode = false))
        assertEquals(20_000L, downloadProgressPersistIntervalMs(playbackActive = true, performanceMode = true))
    }
}
