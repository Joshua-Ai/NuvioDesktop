package com.nuvio.app.features.cloud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * WebDAV cloud library ported from NuvioMobile-Enhanced (which has no test
 * for it; its cloud tests cover Torbox/Premiumize only). Covers the pure
 * URL/credential helpers; PROPFIND listing needs a live server.
 */
class WebDavConnectionsTest {

    @Test
    fun `bare host gets https and trailing slashes are trimmed`() {
        assertEquals("https://example.com/dav", normalizeWebDavUrl("  example.com/dav/  "))
        assertEquals("https://example.com", normalizeWebDavUrl("example.com///"))
    }

    @Test
    fun `explicit http and https urls are kept as entered`() {
        assertEquals("http://nas.local:8080/dav", normalizeWebDavUrl("http://nas.local:8080/dav/"))
        assertEquals("https://example.com/dav", normalizeWebDavUrl("https://example.com/dav"))
    }

    @Test
    fun `blank non-http and credentialed urls are rejected`() {
        assertNull(normalizeWebDavUrl(""))
        assertNull(normalizeWebDavUrl("   "))
        assertNull(normalizeWebDavUrl("ftp://example.com/dav"))
        assertNull(normalizeWebDavUrl("https:///dav"))
        // Credentials belong in the username/password fields, not the URL.
        assertNull(normalizeWebDavUrl("https://user:pass@example.com/dav"))
    }

    @Test
    fun `provider id round trips through the webdav prefix check`() {
        val connection = WebDavConnection(id = "abc123", name = "NAS", url = "https://example.com/dav")
        assertEquals("webdav-abc123", connection.providerId)
        assertTrue(isWebDavProviderId(connection.providerId))
        assertTrue(isWebDavProviderId("WEBDAV-abc123"))
        assertFalse(isWebDavProviderId("torbox"))
        assertFalse(isWebDavProviderId(null))
    }

    @Test
    fun `authorization header is basic auth only when credentials are set`() {
        val anonymous = WebDavConnection(id = "1", name = "NAS", url = "https://example.com/dav")
        assertEquals(emptyMap(), anonymous.authorizationHeader)

        val authed = anonymous.copy(username = "user", password = "pass")
        assertEquals(mapOf("Authorization" to "Basic dXNlcjpwYXNz"), authed.authorizationHeader)

        val passwordOnly = anonymous.copy(password = "pass")
        assertEquals(mapOf("Authorization" to "Basic OnBhc3M="), passwordOnly.authorizationHeader)
    }

    @Test
    fun `percent decoding handles utf8 and leaves invalid escapes alone`() {
        assertEquals("My Movie (2024).mkv", WebDavClient.percentDecode("My%20Movie%20%282024%29.mkv"))
        assertEquals("Café.mkv", WebDavClient.percentDecode("Caf%C3%A9.mkv"))
        assertEquals("plain.mkv", WebDavClient.percentDecode("plain.mkv"))
        assertEquals("100%zz.mkv", WebDavClient.percentDecode("100%zz.mkv"))
        assertEquals("trailing%2", WebDavClient.percentDecode("trailing%2"))
    }

    @Test
    fun `authorization header is only sent to the configured origin`() {
        val connection = WebDavConnection(
            id = "1", name = "NAS", url = "https://nas.example:8443/dav",
            username = "user", password = "pass",
        )
        assertTrue(connection.authorizationHeaderFor("https://nas.example:8443/dav/movie.mkv").isNotEmpty())
        assertTrue(connection.authorizationHeaderFor("https://NAS.example:8443/dav/movie.mkv").isNotEmpty())
        // Cross-host, cross-port, downgrade and userinfo targets get nothing.
        assertEquals(emptyMap(), connection.authorizationHeaderFor("https://attacker.example/dav/movie.mkv"))
        assertEquals(emptyMap(), connection.authorizationHeaderFor("https://nas.example/dav/movie.mkv"))
        assertEquals(emptyMap(), connection.authorizationHeaderFor("http://nas.example:8443/dav/movie.mkv"))
        assertEquals(emptyMap(), connection.authorizationHeaderFor("https://user:pass@nas.example:8443/dav/movie.mkv"))
        assertEquals(emptyMap(), connection.authorizationHeaderFor("ftp://nas.example:8443/dav/movie.mkv"))
        assertFalse(connection.isTrustedUrl("https://nas.example.evil.example:8443/dav"))
    }

    @Test
    fun `http to https upgrade on the same host is trusted, downgrade is not`() {
        val http = WebDavConnection(id = "1", name = "NAS", url = "http://nas.local/dav", username = "u", password = "p")
        assertTrue(http.isTrustedUrl("https://nas.local/dav/movie.mkv"))
        assertFalse(http.isTrustedUrl("https://nas.local:8443/dav/movie.mkv"))
        val https = http.copy(url = "https://nas.local/dav")
        assertFalse(https.isTrustedUrl("http://nas.local/dav/movie.mkv"))
        assertTrue(http.usesCleartextHttp)
        assertFalse(https.usesCleartextHttp)
    }

    @Test
    fun `normalize strips query and fragment and validates port and host`() {
        assertEquals("https://example.com/dav", normalizeWebDavUrl("https://EXAMPLE.com:443/dav?x=1#frag"))
        assertEquals("http://nas.local:8080/dav", normalizeWebDavUrl("http://nas.local:8080/dav?x=1"))
        assertNull(normalizeWebDavUrl("https://example.com:99999/dav"))
        assertNull(normalizeWebDavUrl("https://example.com:0/dav"))
        assertNull(normalizeWebDavUrl("https://exa mple.com/dav"))
        assertNull(normalizeWebDavUrl("https://example.com\\@evil.example/dav"))
    }

    @Test
    fun `href resolution handles relative dot segments and protocol relative`() {
        val base = "https://nas.example/dav/movies/"
        assertEquals("https://nas.example/dav/movies/a.mkv", resolveWebDavHref(base, "a.mkv"))
        assertEquals("https://nas.example/dav/other.mkv", resolveWebDavHref(base, "../other.mkv"))
        assertEquals("https://nas.example/root.mkv", resolveWebDavHref(base, "/root.mkv"))
        assertEquals("https://attacker.example/x.mkv", resolveWebDavHref(base, "//attacker.example/x.mkv"))
        assertEquals("https://nas.example/dav/movies/a.mkv", resolveWebDavHref(base, "a.mkv?token=1#frag"))
        assertNull(resolveWebDavHref(base, "https://user:pass@nas.example/a.mkv"))
        assertNull(resolveWebDavHref(base, "javascript:alert(1)"))
    }

    @Test
    fun `xml unescape handles cdata and numeric entities`() {
        assertEquals("a & b.mkv", WebDavClient.unescapeXml("<![CDATA[a & b.mkv]]>"))
        assertEquals("it's.mkv", WebDavClient.unescapeXml("it&#x27;s.mkv"))
        assertEquals("it's.mkv", WebDavClient.unescapeXml("it&#39;s.mkv"))
    }

    @Test
    fun `sha256 matches the known test vector`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            CloudHash.sha256Hex("abc"),
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            CloudHash.sha256Hex(""),
        )
    }

    // ---- credential-origin regressions (auth-leak fix) ----

    private fun authedConnection(url: String) = WebDavConnection(
        id = "1", name = "NAS", url = url, username = "user", password = "pass",
    )

    @Test
    fun `protocol relative and absolute cross origin hrefs never receive auth`() {
        val connection = authedConnection("https://nas.example/dav")
        val base = "https://nas.example/dav/movies/"
        // A malicious/compromised server answering PROPFIND with hrefs that
        // point elsewhere: resolution may produce the URL, but the origin
        // check must withhold credentials from every one of them.
        val hostileHrefs = listOf(
            "//attacker.example/x.mkv",
            "https://attacker.example/x.mkv",
            "//nas.example@attacker.example/x.mkv",
            "https://nas.example.attacker.example/x.mkv",
            "https://attackernas.example/x.mkv",
            "//nas.example:8443/x.mkv",
            "http://nas.example/x.mkv",
        )
        hostileHrefs.forEach { href ->
            val resolved = resolveWebDavHref(base, href)
            assertTrue(
                resolved == null || connection.authorizationHeaderFor(resolved).isEmpty(),
                "href $href resolved to $resolved and must not receive auth",
            )
        }
        // Same-origin hrefs (relative, absolute-path, protocol-relative to
        // the same host) keep working with auth.
        listOf("a.mkv", "/dav/a.mkv", "//nas.example/dav/a.mkv", "https://nas.example/dav/a.mkv")
            .forEach { href ->
                val resolved = resolveWebDavHref(base, href)
                assertTrue(
                    resolved != null && connection.authorizationHeaderFor(resolved).isNotEmpty(),
                    "href $href resolved to $resolved and should receive auth",
                )
            }
    }

    @Test
    fun `default port and trailing dot host are the same origin, other ports are not`() {
        val connection = authedConnection("https://nas.example/dav")
        assertTrue(connection.isTrustedUrl("https://nas.example:443/dav/a.mkv"))
        assertTrue(connection.isTrustedUrl("https://nas.example./dav/a.mkv"))
        assertFalse(connection.isTrustedUrl("https://nas.example:444/dav/a.mkv"))
        assertFalse(connection.isTrustedUrl("https://nas.example:80/dav/a.mkv"))
        val explicit = authedConnection("https://nas.example:443/dav")
        assertTrue(explicit.isTrustedUrl("https://nas.example/dav/a.mkv"))
    }

    @Test
    fun `ipv6 origins are trusted only for the exact address and port`() {
        val connection = authedConnection("http://[::1]:8080/dav")
        assertTrue(connection.isTrustedUrl("http://[::1]:8080/dav/a.mkv"))
        assertTrue(connection.isTrustedUrl("https://[::1]:8080/dav/a.mkv"))
        assertFalse(connection.isTrustedUrl("http://[::2]:8080/dav/a.mkv"))
        assertFalse(connection.isTrustedUrl("http://[::1]:8081/dav/a.mkv"))
        assertFalse(connection.isTrustedUrl("http://[0:0:0:0:0:0:0:1]:8080/dav/a.mkv"))
        assertNull(parseWebDavOrigin("http://[::1/dav"))
        assertNull(parseWebDavOrigin("http://[::1]evil/dav"))
    }

    @Test
    fun `malformed and smuggled authorities are rejected outright`() {
        val connection = authedConnection("https://nas.example/dav")
        listOf(
            "https://nas.example:443@attacker.example/dav",
            "https://nas.example%2eattacker.example/dav",
            "https://nas.example\\@attacker.example/dav",
            "https://nas.example:0443x/dav",
            "https://nas.example:/dav",
            "https://.nas.example/dav",
            "https://nas..example/dav",
            "https://nas.example:65536/dav",
            "javascript://nas.example/dav",
            "//nas.example/dav",
            "nas.example/dav",
            "",
        ).forEach { url ->
            assertFalse(connection.isTrustedUrl(url), url)
            assertEquals(emptyMap(), connection.authorizationHeaderFor(url), url)
        }
    }

    @Test
    fun `href dot segments including percent encoded cannot escape the origin`() {
        val base = "https://nas.example/dav/movies/"
        assertEquals(
            "https://nas.example/secret.mkv",
            resolveWebDavHref(base, "../../secret.mkv"),
        )
        assertEquals(
            "https://nas.example/dav/secret.mkv",
            resolveWebDavHref(base, "%2e%2e/secret.mkv"),
        )
        assertEquals(
            "https://nas.example/dav/movies/a.mkv",
            resolveWebDavHref(base, "./a.mkv"),
        )
        // Control characters / backslashes in an href are refused, not
        // reinterpreted as a different authority by a downstream parser.
        assertNull(resolveWebDavHref(base, "\\\\attacker.example\\x.mkv"))
        assertNull(resolveWebDavHref(base, "a.mkv\nhttps://attacker.example/"))
        assertNull(resolveWebDavHref(base, ""))
    }

    @Test
    fun `anonymous connections never emit an authorization header`() {
        val anonymous = WebDavConnection(id = "1", name = "NAS", url = "https://nas.example/dav")
        assertEquals(emptyMap(), anonymous.authorizationHeaderFor("https://nas.example/dav/a.mkv"))
        assertFalse(anonymous.usesCleartextHttp)
        assertTrue(authedConnection("http://nas.example/dav").usesCleartextHttp)
    }
}
