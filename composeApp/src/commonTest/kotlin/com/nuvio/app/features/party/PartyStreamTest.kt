package com.nuvio.app.features.party

import com.nuvio.app.features.streams.StreamBadge
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PartyStreamTest {
    private val stream = PartyStream(
        mediaKey = "movie|tt1||",
        url = "https://cdn.example.com/movie.mkv",
        headers = mapOf("Referer" to "https://example.com"),
        responseHeaders = mapOf("Content-Type" to "video/x-matroska"),
        name = "TB HD",
        description = "Movie 2017\n1.5 GB",
        addonName = "Torrentio",
        addonId = "addon:torrentio",
        addonLogo = "https://example.com/logo.png",
        filename = "movie.mkv",
        videoSize = 1_500_000_000L,
        bingeGroup = "torrentio|720p",
        badges = listOf(StreamBadge(name = "HDR", imageURL = "https://example.com/hdr.png")),
    )

    @Test
    fun remoteLinksCanBeShared() {
        assertTrue(isShareableStreamUrl("https://cdn.example.com/movie.mkv"))
        assertTrue(isShareableStreamUrl("http://203.0.114.20:8096/video"))
        assertTrue(isShareableStreamUrl("https://[2606:4700:4700::1111]/video"))
        assertTrue(isShareableStreamUrl("https://cdn.example.com.:8443/movie.mkv"))
    }

    @Test
    fun localAndNonWebLinksCannotBeShared() {
        assertFalse(isShareableStreamUrl("http://127.0.0.1:11470/stream"))
        assertFalse(isShareableStreamUrl("http://localhost:8080/video"))
        assertFalse(isShareableStreamUrl("http://[::1]:8080/video"))
        assertFalse(isShareableStreamUrl("http://0.0.0.0/video"))
        assertFalse(isShareableStreamUrl("file:///data/movie.mkv"))
        assertFalse(isShareableStreamUrl("magnet:?xt=urn:btih:abc"))
    }

    @Test
    fun privateAndDisguisedLinksCannotBeShared() {
        // LAN / private / link-local / CGNAT targets a forged shared
        // stream could otherwise point a guest's player at.
        assertFalse(isShareableStreamUrl("http://192.168.1.20:8096/video"))
        assertFalse(isShareableStreamUrl("http://10.0.0.5/video"))
        assertFalse(isShareableStreamUrl("http://172.16.0.5/video"))
        assertFalse(isShareableStreamUrl("http://172.31.255.1/video"))
        assertTrue(isShareableStreamUrl("http://172.32.0.5/video"))
        assertFalse(isShareableStreamUrl("http://169.254.1.1/latest/meta-data"))
        assertFalse(isShareableStreamUrl("http://100.64.0.1/video"))
        assertFalse(isShareableStreamUrl("http://[fe80::1]/video"))
        assertFalse(isShareableStreamUrl("http://[fd00::1]/video"))
        assertFalse(isShareableStreamUrl("http://[::ffff:192.168.1.1]/video"))
        assertFalse(isShareableStreamUrl("http://nas.local:8096/video"))
        // Userinfo disguises the real host; non-canonical numeric forms
        // still resolve locally in URL parsers.
        assertFalse(isShareableStreamUrl("https://trusted.example@192.168.1.1/video"))
        assertFalse(isShareableStreamUrl("https://trusted.example@evil.example/video"))
        assertFalse(isShareableStreamUrl("http://127.1/video"))
        assertFalse(isShareableStreamUrl("http://0x7f000001/video"))
        assertFalse(isShareableStreamUrl("http://2130706433/video"))
        assertFalse(isShareableStreamUrl("http://0177.0.0.1/video"))
        assertFalse(isShareableStreamUrl("https://cdn.example.com:99999/video"))
        // Non-canonical IPv6 mapped/compatible and NAT64/documentation
        // forms (party-final2 C2) plus single-label/LAN names.
        assertFalse(isShareableStreamUrl("http://[0::ffff:127.0.0.1]/video"))
        assertFalse(isShareableStreamUrl("http://[00:0:0:0:0:ffff:192.168.1.1]/video"))
        assertFalse(isShareableStreamUrl("http://[0::ffff:7f00:1]/video"))
        assertFalse(isShareableStreamUrl("http://[::7f00:1]/video"))
        assertFalse(isShareableStreamUrl("http://[::c0a8:101]/video"))
        assertFalse(isShareableStreamUrl("http://[::ffff:0177.0.0.1]/video"))
        assertFalse(isShareableStreamUrl("http://[0064:ff9b::a9fe:a9fe]/video"))
        assertFalse(isShareableStreamUrl("http://[2001:0db8::1]/video"))
        assertFalse(isShareableStreamUrl("http://nas:8096/video"))
        assertFalse(isShareableStreamUrl("http://plex.lan:32400/video"))
        assertFalse(isShareableStreamUrl("http://server.home/video"))
        assertFalse(isShareableStreamUrl("http://intranet.corp/video"))
        assertFalse(isShareableStreamUrl("http://host.intranet/video"))
        assertFalse(isShareableStreamUrl("http://[100::1]/video"))
        assertFalse(isShareableStreamUrl("http://[fe80::1%25eth0]/video"))
        assertFalse(isShareableStreamUrl("http://127.0.0.1\\@cdn.example.com/video"))
        assertFalse(isShareableStreamUrl("http://cdn.example.com:0/video"))
    }

    @Test
    fun sharedStreamKeepsCardDetailsAndHeaders() {
        val item = stream.toStreamItem()
        assertEquals("https://cdn.example.com/movie.mkv", item.playableDirectUrl)
        assertEquals("TB HD", item.streamLabel)
        assertEquals("Movie 2017\n1.5 GB", item.streamSubtitle)
        assertEquals("Torrentio", item.addonName)
        assertEquals("https://example.com/logo.png", item.addonLogo)
        assertEquals(1_500_000_000L, item.behaviorHints.videoSize)
        assertEquals("movie.mkv", item.behaviorHints.filename)
        assertEquals(mapOf("Referer" to "https://example.com"), item.behaviorHints.proxyHeaders?.request)
        assertEquals("HDR", item.badges.single().name)
        assertFalse(item.isTorrentStream)
    }

    @Test
    fun guestsGetTheHostClearKeys() {
        val keys = "00112233445566778899aabbccddeeff:ffeeddccbbaa99887766554433221100"
        val payload = PartyApi.json.encodeToString(PartyStream.serializer(), stream.copy(clearKeys = keys))
        assertTrue(payload.contains("\"clear_keys\""))
        val decoded = PartyApi.json.decodeFromString(PartyStream.serializer(), payload)
        assertEquals(keys, decoded.toStreamItem().behaviorHints.clearKeys)
    }

    @Test
    fun sharedStreamSurvivesTheWire() {
        val encoded = PartyApi.json.encodeToString(PartyStream.serializer(), stream)
        assertEquals(stream, PartyApi.json.decodeFromString(PartyStream.serializer(), encoded))
    }
}
