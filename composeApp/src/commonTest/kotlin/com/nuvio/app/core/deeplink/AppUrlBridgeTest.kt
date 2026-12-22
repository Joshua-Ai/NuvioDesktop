package com.nuvio.app.core.deeplink

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AppUrlBridgeTest {

    @Test
    fun `parses party invites from the app and the website`() {
        assertEquals(AppDeepLink.Party("K7M2QX"), parseAppDeepLink("nuvio://party/k7m-2qx"))
        assertEquals(AppDeepLink.Party("K7M2QX"), parseAppDeepLink("https://nuvio.tv/party/K7M2QX"))
        assertEquals(AppDeepLink.Party("K7M2QX"), parseAppDeepLink("https://NUVIO.tv/party/K7M2QX/"))
        assertNull(parseAppDeepLink("https://nuvio.tv/party/K7M2Q"))
        assertNull(parseAppDeepLink("https://nuvio.tv/link?code=K7M2QX"))
        assertNull(parseAppDeepLink("https://evil.example/party/K7M2QX"))
        assertNull(parseAppDeepLink("http://nuvio.tv/party/K7M2QX"))
    }

    @Test
    fun `parses existing notification meta deeplink`() {
        assertEquals(
            AppDeepLink.Meta(type = "series", id = "tt0944947"),
            parseAppDeepLink("nuvio://meta?type=series&id=tt0944947"),
        )
    }

    @Test
    fun `parses direct nuvio addon install deeplink`() {
        assertEquals(
            AppDeepLink.AddonInstall("https://free.nebulapro.xyz/sports/i/free/manifest.json"),
            parseAppDeepLink("nuvio://free.nebulapro.xyz/sports/i/free/manifest.json"),
        )
    }

    @Test
    fun `parses stremio addon install deeplink`() {
        assertEquals(
            AppDeepLink.AddonInstall("https://free.nebulapro.xyz/sports/i/free/manifest.json"),
            parseAppDeepLink("stremio://free.nebulapro.xyz/sports/i/free/manifest.json"),
        )
    }

    @Test
    fun `parses direct imdb detail deeplink`() {
        assertEquals(
            AppDeepLink.Meta(type = "series", id = "tt0944947"),
            parseAppDeepLink("nuvio://series/tt0944947"),
        )
    }

    @Test
    fun `parses provider imdb detail deeplink`() {
        assertEquals(
            AppDeepLink.Meta(type = "series", id = "tt0944947"),
            parseAppDeepLink("nuvio://imdb/series/tt0944947"),
        )
    }

    @Test
    fun `parses provider tmdb detail deeplink`() {
        assertEquals(
            AppDeepLink.Meta(type = "series", id = "tmdb:1399"),
            parseAppDeepLink("nuvio://tmdb/tv/1399"),
        )
    }

    @Test
    fun `does not treat reserved auth link as addon install`() {
        assertNull(parseAppDeepLink("nuvio://auth/trakt?code=abc"))
    }

    @Test
    fun `parses stremio detail share link`() {
        assertEquals(
            AppDeepLink.Meta(type = "series", id = "tt0944947"),
            parseAppDeepLink("stremio://detail/series/tt0944947"),
        )
        assertEquals(
            AppDeepLink.Meta(type = "series", id = "tt0944947"),
            parseAppDeepLink("stremio://detail/series/tt0944947/1/2"),
        )
        assertEquals(
            AppDeepLink.Meta(type = "movie", id = "tt0111161"),
            parseAppDeepLink("stremio://detail/movie/tt0111161"),
        )
    }

    @Test
    fun `rejects private and userinfo addon install links`() {
        assertNull(parseAppDeepLink("nuvio://192.168.1.1/manifest.json"))
        assertNull(parseAppDeepLink("nuvio://localhost:8080/manifest.json"))
        assertNull(parseAppDeepLink("stremio://127.0.0.1/manifest.json"))
        assertNull(parseAppDeepLink("nuvio://trusted.example@evil.example/manifest.json"))
    }

    @Test
    fun `rejects malformed meta ids`() {
        assertNull(parseAppDeepLink("nuvio://tmdb/tv/not-a-number"))
        assertNull(parseAppDeepLink("nuvio://meta?type=series&tmdb=abc"))
        assertNull(parseAppDeepLink("nuvio://series/" + "x".repeat(200)))
    }

    @Test
    fun `normalizes scheme and host case but not query`() {
        assertEquals(
            "nuvio://auth/trakt?code=AbC",
            normalizeAppUrlSchemeAndHost("NUVIO://AUTH/trakt?code=AbC"),
        )
    }
}
