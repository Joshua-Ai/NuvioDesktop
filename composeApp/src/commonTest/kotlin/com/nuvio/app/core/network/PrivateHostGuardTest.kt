package com.nuvio.app.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrivateHostGuardTest {
    @Test
    fun `blocks canonical private and loopback literals`() {
        listOf(
            "127.0.0.1", "10.0.0.5", "192.168.1.1", "172.16.0.1", "172.31.255.1",
            "169.254.169.254", "0.0.0.0", "100.64.0.1", "224.0.0.1",
            "::1", "::", "fe80::1", "fd00::1", "fc00::1", "ff02::1",
            "::ffff:127.0.0.1", "::ffff:7f00:1", "0:0:0:0:0:ffff:7f00:1",
            "localhost", "nas.local", "router.lan", "printer.home", "nas",
            "64:ff9b::a9fe:a9fe", "0064:ff9b:1::1", "2001:0db8::1",
            "192.0.2.1", "198.51.100.1", "203.0.113.1", "192.88.99.1",
        ).forEach { host -> assertTrue(isBlockedUntrustedHost(host), host) }
    }

    @Test
    fun `blocks non-canonical numeric ip forms`() {
        // inet_aton/resolver-dependent spellings of loopback and LAN.
        listOf(
            "127.1", "127.0.1", "0177.0.0.1", "0x7f000001", "2130706433",
            "192.168.1", "10.1", "0x7f.1", "3232235521",
        ).forEach { host -> assertTrue(isBlockedUntrustedHost(host), host) }
    }

    @Test
    fun `allows public hosts including private-looking names`() {
        listOf(
            "api.themoviedb.org", "example.com", "8.8.8.8", "172.32.0.1",
            "127.evil.example", "192.168.evil.example", "2606:4700:4700::1111",
            "::ffff:808:808",
        ).forEach { host -> assertFalse(isBlockedUntrustedHost(host), host) }
    }

    @Test
    fun `local dev host is provably local only`() {
        listOf("localhost", "nas.local", "127.0.0.1", "192.168.1.10", "::1", "fd00::2")
            .forEach { host -> assertTrue(isLocalDevHost(host), host) }
        // Public names with private-looking prefixes and non-canonical
        // numeric forms must not unlock plaintext-HTTP plugin code.
        listOf(
            "127.evil.example", "192.168.evil.example", "10.evil.example",
            "127.1", "0177.0.0.1", "example.com", "8.8.8.8", "nas.lan",
        ).forEach { host -> assertFalse(isLocalDevHost(host), host) }
    }

    @Test
    fun `authority parsing rejects parser-disagreement forms`() {
        assertEquals("example.com", untrustedUrlHost("https://user:pass@Example.COM:8443/x"))
        assertEquals("::1", untrustedUrlHost("http://[::1]:8080/x"))
        assertEquals("api.themoviedb.org", untrustedUrlHost("https://api.themoviedb.org./3"))
        // Backslash is a path delimiter to OkHttp: the real host here is
        // 127.0.0.1, not example.com, so the URL is refused outright.
        assertNull(untrustedUrlHost("http://127.0.0.1\\@example.com/"))
        assertNull(untrustedUrlHost("http://example.com\\@127.0.0.1/"))
        assertNull(untrustedUrlHost("http://exa mple.com/"))
        assertNull(untrustedUrlHost("http://%31%32%37.0.0.1/"))
        assertNull(untrustedUrlHost("example.com/no-scheme"))
    }
}
