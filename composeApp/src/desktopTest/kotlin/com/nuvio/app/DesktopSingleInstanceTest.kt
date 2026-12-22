package com.nuvio.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopSingleInstanceTest {

    @Test
    fun appUrlFilterAcceptsSchemesAndPinnedPartyInvite() {
        assertTrue(isDesktopAppUrl("nuvio://meta?type=series&id=tt0944947"))
        assertTrue(isDesktopAppUrl("stremio://detail/series/tt0944947"))
        assertTrue(isDesktopAppUrl("https://nuvio.tv/party/K7M2QX"))
        assertTrue(isDesktopAppUrl("HTTPS://NUVIO.TV/party/K7M2QX/"))
        assertFalse(isDesktopAppUrl("https://evil.example/party/K7M2QX"))
        assertFalse(isDesktopAppUrl("https://nuvio.tv/other/K7M2QX"))
        assertFalse(isDesktopAppUrl("http://nuvio.tv/party/K7M2QX"))
    }

    @Test
    fun forwardMessageRoundTrips() {
        val urls = listOf("nuvio://downloads", "https://nuvio.tv/party/K7M2QX")
        val payload = DesktopSingleInstance.encodeForwardMessage("token", urls)
        assertEquals(urls, DesktopSingleInstance.decodeForwardMessage(payload, "token"))
    }

    @Test
    fun forwardMessageRejectsWrongToken() {
        val payload = DesktopSingleInstance.encodeForwardMessage("token", listOf("nuvio://downloads"))
        assertNull(DesktopSingleInstance.decodeForwardMessage(payload, "other"))
    }

    @Test
    fun oversizeUrlIsDroppedNotWholeLaunch() {
        val oversize = "nuvio://" + "a".repeat(40_000)
        val payload = DesktopSingleInstance.encodeForwardMessage(
            "token",
            listOf(oversize, "nuvio://downloads"),
        )
        assertEquals(
            listOf("nuvio://downloads"),
            DesktopSingleInstance.decodeForwardMessage(payload, "token"),
        )
    }

    @Test
    fun endpointHeaderOnlyAcceptsLoopback() {
        val header = DesktopSingleInstance.encodeEndpointHeader(1234, "a".repeat(64), "192.168.1.1")
        assertEquals("127.0.0.1", DesktopSingleInstance.decodeEndpointHeader(header)?.address)
    }
}
