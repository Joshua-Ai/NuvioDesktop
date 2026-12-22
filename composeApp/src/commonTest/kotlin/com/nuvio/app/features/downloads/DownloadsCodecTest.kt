package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadsCodecTest {
    private fun item(
        id: String,
        season: Int? = 1,
        episode: Int? = 1,
        fileName: String = "$id.mkv",
        status: DownloadStatus = DownloadStatus.Completed,
        replacesDownloadId: String? = null,
    ) = DownloadItem(
        id = id,
        contentType = "series",
        parentMetaId = "show",
        parentMetaType = "series",
        videoId = "video-$id",
        title = id,
        seasonNumber = season,
        episodeNumber = episode,
        streamTitle = "stream",
        providerName = "provider",
        sourceUrl = "https://example.test/video.mkv",
        fileName = fileName,
        status = status,
        replacesDownloadId = replacesDownloadId,
        createdAtEpochMs = 0,
        updatedAtEpochMs = 0,
    )

    @Test fun `decode dedupes ids and logical keys keeping first`() {
        val payload = DownloadsCodec.encodePayload(
            listOf(
                item("a", episode = 1),
                item("a", episode = 2),
                item("b", episode = 1),
                item("c", episode = 3),
            ),
        )
        val decoded = DownloadsCodec.decodePayload(payload).items
        assertEquals(listOf("a", "c"), decoded.map { it.id })
    }

    @Test fun `decode keeps completed copy a replacement supersedes`() {
        // M5: the old completed download shares the replacement's
        // logical key until the replacement succeeds; a restart must
        // not dedupe it away.
        val payload = DownloadsCodec.encodePayload(
            listOf(
                item("new", status = DownloadStatus.Downloading, replacesDownloadId = "old"),
                item("old"),
                item("dupe"),
            ),
        )
        val decoded = DownloadsCodec.decodePayload(payload).items
        assertEquals(listOf("new", "old"), decoded.map { it.id })
        assertEquals("old", decoded.first().replacesDownloadId)
    }

    @Test fun `decode disambiguates shared file names`() {
        val payload = DownloadsCodec.encodePayload(
            listOf(
                item("a", episode = 1, fileName = "same.mkv"),
                item("b", episode = 2, fileName = "same.mkv"),
            ),
        )
        val decoded = DownloadsCodec.decodePayload(payload).items
        assertEquals(2, decoded.map { it.fileName }.distinct().size)
    }

    @Test fun `stored names reject traversal reserved and partial suffixes`() {
        assertEquals("x.mkv", sanitizedStoredDownloadFileName("../../x.mkv", "a"))
        assertEquals("download_a.mp4", sanitizedStoredDownloadFileName("CON.mkv", "a"))
        assertEquals("download_a.mp4", sanitizedStoredDownloadFileName("movie.mkv.part", "a"))
        assertEquals("download_a.mp4", sanitizedStoredDownloadFileName("movie.mkv.part.meta", "a"))
        assertEquals("download_a.mp4", sanitizedStoredDownloadFileName("movie.mkv.", "a"))
    }

    @Test fun `isDecodable distinguishes corrupt payloads`() {
        assertTrue(DownloadsCodec.isDecodable(DownloadsCodec.encodePayload(emptyList())))
        assertFalse(DownloadsCodec.isDecodable("{not json"))
        assertFalse(DownloadsCodec.isDecodable("[1,2]"))
    }
}
