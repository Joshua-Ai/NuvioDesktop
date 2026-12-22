package com.nuvio.app.features.player

import com.nuvio.app.features.streams.StreamSubtitle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerStartupSubtitlesTest {
    @Test
    fun localUriDetectionMatchesFileAndContentSchemes() {
        assertTrue("file:///storage/emulated/0/Movie.en.srt".isLocalSubtitleUri())
        assertTrue("content://downloads/captions.vtt".isLocalSubtitleUri())
        assertTrue("android.resource://com.nuvio.app/raw/sample".isLocalSubtitleUri())
        assertTrue("/storage/emulated/0/Movie.en.srt".isLocalSubtitleUri())
        assertFalse("https://opensubtitles.example/download/12345".isLocalSubtitleUri())
        assertFalse("http://example.com/sub.srt".isLocalSubtitleUri())
        assertTrue("C:\\Users\\joshua\\Downloads\\Movie.en.srt".isLocalSubtitleUri())
        assertTrue("D:/subs/Movie.en.srt".isLocalSubtitleUri())
        assertTrue("\\\\server\\share\\Movie.en.srt".isLocalSubtitleUri())
    }

    @Test
    fun downloadedLocalSubtitlesJoinThePoolOnDesktopOnly() {
        val local = StreamSubtitle(
            url = "file:///downloads/Movie.mkv.subtitles/0.srt",
            language = "en",
            name = "English",
        )
        // Desktop mpv receives externalSubtitles only as a headers lookup,
        // so pooling is the only way downloaded subtitles are selectable.
        assertEquals(
            listOf(local.url),
            mergeStreamAndAddonSubtitles(emptyList(), listOf(local), includeLocalSubtitles = true)
                .map { it.url },
        )
        // Android/iOS load them as native tracks; pooling would duplicate.
        assertEquals(
            emptyList(),
            mergeStreamAndAddonSubtitles(emptyList(), listOf(local), includeLocalSubtitles = false),
        )
    }

    @Test
    fun remoteStreamSidecarsJoinTheAddonPoolWithoutReplacingFetchedAddons() {
        val fetched = listOf(
            AddonSubtitle(
                id = "addon-en",
                url = "https://addon.example/en.srt",
                language = "en",
                display = "English",
                addonName = "OpenSubtitles",
            ),
        )
        // Pin the non-desktop pooling rule: the default follows isDesktop,
        // and on desktop the local file below joins the pool by design
        // (see downloadedLocalSubtitlesJoinThePoolOnDesktopOnly).
        val merged = mergeStreamAndAddonSubtitles(
            includeLocalSubtitles = false,
            addonSubtitles = fetched,
            streamSubtitles = listOf(
                StreamSubtitle(
                    url = "https://stream.example/en.srt",
                    language = "en",
                    name = "Stream English",
                ),
                StreamSubtitle(
                    url = "file:///storage/Movie.en.srt",
                    language = "en",
                    name = "Downloaded",
                ),
            ),
        )

        assertEquals(
            listOf("https://stream.example/en.srt", "https://addon.example/en.srt"),
            merged.map { it.url },
        )
    }
}
