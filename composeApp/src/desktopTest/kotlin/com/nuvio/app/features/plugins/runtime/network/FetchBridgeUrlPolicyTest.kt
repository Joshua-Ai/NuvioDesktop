package com.nuvio.app.features.plugins.runtime.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * S2 (swarm3/security-final.md): the hand-rolled plugin-fetch guard must
 * not classify a URL by a different host than OkHttp connects to, and
 * the TMDB key must only ever be substituted over https to the real API
 * host.
 */
class FetchBridgeUrlPolicyTest {

    @Test
    fun `public http and https URLs are allowed`() {
        requirePluginFetchUrlAllowed("https://api.example.com/3/movie")
        requirePluginFetchUrlAllowed("http://cdn.example.co.uk:8080/x?y=1")
        requirePluginFetchUrlAllowed("https://api.themoviedb.org/3/movie/603")
    }

    @Test
    fun `parser differential payloads are refused`() {
        listOf(
            // Backslash is a path delimiter to OkHttp, not to naive
            // splitting: guard would see the public host, OkHttp the
            // loopback/TMDB one (and vice versa for key substitution).
            "https://127.0.0.1\\@public.example/",
            "https://public.example\\@api.themoviedb.org/?api_key=x",
            "https://public.example\\@127.0.0.1/",
            // Userinfo, whitespace/control (OkHttp strips tab/newline).
            "https://user:pass@public.example/",
            "https://api.themoviedb.org@evil.example/",
            "https://evil.example@api.themoviedb.org/",
            "https://exa mple.com/",
            "https://example.com/\tpath",
            // Non-http(s) schemes.
            "file:///etc/passwd",
            "data:text/plain,hi",
            "ftp://public.example/",
        ).forEach { url ->
            assertFailsWith<IllegalArgumentException>(url) { requirePluginFetchUrlAllowed(url) }
        }
    }

    @Test
    fun `local and non-canonical numeric hosts are refused`() {
        listOf(
            "http://127.0.0.1/",
            "http://127.1/",
            "http://10.1/",
            "http://0177.0.0.1/",
            "http://0x7f.0.0.1/",
            "http://0x7f000001/",
            "http://2130706433/",
            "http://[::1]/",
            "http://[::ffff:127.0.0.1]/",
            "http://localhost/",
            "http://foo.localhost/",
            "http://foo.localhost:8080/",
            "http://printer.local/",
            "http://169.254.169.254/latest/meta-data/",
            "http://100.64.0.1/",
        ).forEach { url ->
            assertFailsWith<IllegalArgumentException>(url) { requirePluginFetchUrlAllowed(url) }
        }
    }

    @Test
    fun `tmdb key substitution is https and default port only`() {
        assertTrue(isTmdbKeySubstitutionAllowed("https://api.themoviedb.org/3/movie"))
        assertTrue(isTmdbKeySubstitutionAllowed("https://api.themoviedb.org:443/3/movie"))
        assertTrue(isTmdbKeySubstitutionAllowed("HTTPS://API.THEMOVIEDB.ORG/3/movie"))

        assertFalse(isTmdbKeySubstitutionAllowed("http://api.themoviedb.org/3/movie"))
        assertFalse(isTmdbKeySubstitutionAllowed("https://api.themoviedb.org:8443/3/movie"))
        assertFalse(isTmdbKeySubstitutionAllowed("https://api.themoviedb.org:/3/movie"))
        assertFalse(isTmdbKeySubstitutionAllowed("https://user@api.themoviedb.org/3/movie"))
        assertFalse(isTmdbKeySubstitutionAllowed("https://api.themoviedb.org@evil.example/3"))
        assertFalse(isTmdbKeySubstitutionAllowed("https://evil.example\\@api.themoviedb.org/3"))
        assertFalse(isTmdbKeySubstitutionAllowed("https://api.themoviedb.org.evil.example/3"))
    }

    @Test
    fun `redirect resolution stays on the base origin for relative locations`() {
        val bridge = FetchBridge()
        assertEquals(
            "https://example.com/next",
            bridge.resolveRedirectUrl("https://example.com", "next"),
        )
        assertEquals(
            "https://example.com/dir/next",
            bridge.resolveRedirectUrl("https://example.com/dir/page?x=1", "next"),
        )
        assertEquals(
            "https://example.com/root",
            bridge.resolveRedirectUrl("https://example.com/dir/page", "/root"),
        )
        assertEquals(
            "https://example.com/dir/page?y=2",
            bridge.resolveRedirectUrl("https://example.com/dir/page?x=1", "?y=2"),
        )
        // A relative Location whose query contains :// is not absolute.
        assertEquals(
            "https://example.com/r?u=https://other.example/",
            bridge.resolveRedirectUrl("https://example.com/dir/page", "/r?u=https://other.example/"),
        )
        assertEquals(
            "https://other.example/x",
            bridge.resolveRedirectUrl("https://example.com/dir/page", "//other.example/x"),
        )
        assertEquals(
            "https://other.example/x",
            bridge.resolveRedirectUrl("https://example.com/dir/page", "https://other.example/x"),
        )
        // Scheme-like locations are passed through for the next hop's
        // validation to refuse, not reinterpreted as relative paths.
        val dataLocation = bridge.resolveRedirectUrl("https://example.com/", "data:text/plain,hi")
        assertFailsWith<IllegalArgumentException> { requirePluginFetchUrlAllowed(dataLocation) }
    }
}
