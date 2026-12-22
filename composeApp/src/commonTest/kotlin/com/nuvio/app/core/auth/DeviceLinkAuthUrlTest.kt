package com.nuvio.app.core.auth

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The device-link verification URL comes from the server and is opened in
 * the OS browser, so it is pinned to the configured link origin (C8).
 */
class DeviceLinkAuthUrlTest {

    @Test
    fun officialLinkOriginIsTrusted() {
        assertTrue(
            isTrustedDeviceLinkUrl(
                "https://nuvio.tv/link?code=ABC123",
                "https://nuvio.tv/link",
            ),
        )
        assertTrue(
            isTrustedDeviceLinkUrl(
                "https://NUVIO.TV/link?code=ABC123",
                "https://nuvio.tv/link",
            ),
        )
    }

    @Test
    fun otherHostsSchemesAndPortsAreRejected() {
        val trusted = "https://nuvio.tv/link"
        assertFalse(isTrustedDeviceLinkUrl("https://evil.example/link", trusted))
        assertFalse(isTrustedDeviceLinkUrl("https://nuvio.tv.evil.example/link", trusted))
        assertFalse(isTrustedDeviceLinkUrl("http://nuvio.tv/link", trusted))
        assertFalse(isTrustedDeviceLinkUrl("https://nuvio.tv:8443/link", trusted))
        assertFalse(isTrustedDeviceLinkUrl("file:///etc/passwd", trusted))
        assertFalse(isTrustedDeviceLinkUrl("nuvio://link", trusted))
        assertFalse(isTrustedDeviceLinkUrl("not a url", trusted))
        assertFalse(isTrustedDeviceLinkUrl("", trusted))
    }

    @Test
    fun customServerOriginMustMatchExactly() {
        val trusted = "http://192.168.1.10:8000/link"
        assertTrue(isTrustedDeviceLinkUrl("http://192.168.1.10:8000/link?code=X", trusted))
        assertFalse(isTrustedDeviceLinkUrl("http://192.168.1.10/link", trusted))
        assertFalse(isTrustedDeviceLinkUrl("https://192.168.1.10:8000/link", trusted))
    }
}
