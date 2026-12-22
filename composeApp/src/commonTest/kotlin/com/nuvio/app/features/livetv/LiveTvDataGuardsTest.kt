package com.nuvio.app.features.livetv

import com.nuvio.app.features.player.PlaybackDrm
import com.nuvio.app.features.player.PlaybackDrmScheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveTvDataGuardsTest {
    private fun channel(
        streamUrl: String = "https://example.com/live.m3u8",
        streamType: String? = null,
        drm: PlaybackDrm? = null,
    ) = LiveTvChannel(id = "1", name = "One", streamUrl = streamUrl, streamType = streamType, drm = drm)

    @Test
    fun widevineIsBlockedButLocalClearKeyPlays() {
        val widevine = channel(
            drm = PlaybackDrm(PlaybackDrmScheme.Widevine, licenseUrl = "https://license.example.com/wv"),
        )
        assertTrue(widevine.isDrmBlockedOnThisPlatform)
        assertFalse(widevine.hasHlsQualityEntry())

        val clearKey = channel(
            drm = PlaybackDrm(
                PlaybackDrmScheme.ClearKey,
                clearKeys = mapOf("0123456789abcdef0123456789abcdef" to "fedcba9876543210fedcba9876543210"),
            ),
        )
        assertFalse(clearKey.isDrmBlockedOnThisPlatform)
        assertTrue(clearKey.hasHlsQualityEntry())
    }

    @Test
    fun hlsQualityEntryUsesDeclaredStreamType() {
        // Extensionless HLS declared via KODIPROP manifest_type.
        assertTrue(channel(streamUrl = "https://example.com/live", streamType = "hls").hasHlsQualityEntry())
        assertFalse(channel(streamUrl = "https://example.com/live.ts", streamType = "ts").hasHlsQualityEntry())
    }

    @Test
    fun hashedCacheKeyDoesNotContainCredentials() {
        val key = liveTvHashedKey("xmltv", "https://example.com/xmltv.php?username=u&password=secret")
        assertFalse(key.contains("secret"))
        assertFalse(key.contains("example.com"))
        assertEquals(key, liveTvHashedKey("xmltv", "https://example.com/xmltv.php?username=u&password=secret"))
    }

    @Test
    fun credentialedUrlsAreDetectedForCacheExclusion() {
        assertTrue(urlLooksCredentialed("https://example.com/logo.png?token=abc"))
        assertTrue(urlLooksCredentialed("https://user:pass@example.com/logo.png"))
        assertFalse(urlLooksCredentialed("https://example.com/logo.png"))
    }

    @Test
    fun autoDetectedEpgUrlsBlockPrivateHosts() {
        val urls = sanitizeAutoDetectedEpgUrls(
            listOf(
                "https://example.com/guide.xml",
                "http://127.0.0.1/guide.xml",
                "file:///etc/passwd",
            ),
        )
        assertEquals(listOf("https://example.com/guide.xml"), urls)
    }
}
