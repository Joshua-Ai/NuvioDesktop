package com.nuvio.app.features.player

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * S1 (swarm3/security-final.md): Android playback must use platform
 * TLS verification and must not follow https -> http downgrades, while
 * http -> https upgrades (common for stream CDNs) keep working.
 */
class PlayerPlaybackNetworkingSecurityTest {

    @Test
    fun playbackClientDoesNotFollowSslRedirects() {
        assertFalse(PlayerPlaybackNetworking.playbackHttpClient.followSslRedirects)
    }

    @Test
    fun httpsUpgradeIsFollowedAndKeepsSameHostAuthorization() {
        val seen = mutableListOf<Request>()
        val client = clientWithFakeTerminal(seen) { request ->
            if (request.url.scheme == "http") {
                redirectResponse(request, "https://cdn.example.com/movie.mkv")
            } else {
                okResponse(request)
            }
        }
        val request = Request.Builder()
            .url("http://cdn.example.com/movie.mkv")
            .header("Authorization", "Bearer stream-token")
            .build()
        client.newCall(request).execute().use { response ->
            assertEquals(200, response.code)
            assertEquals("https", response.request.url.scheme)
        }
        assertEquals(2, seen.size)
        assertEquals("Bearer stream-token", seen[1].header("Authorization"))
    }

    @Test
    fun crossHostHttpsUpgradeDropsAuthorizationAndCookie() {
        val seen = mutableListOf<Request>()
        val client = clientWithFakeTerminal(seen) { request ->
            if (request.url.scheme == "http") {
                redirectResponse(request, "https://other.example.net/movie.mkv")
            } else {
                okResponse(request)
            }
        }
        val request = Request.Builder()
            .url("http://cdn.example.com/movie.mkv")
            .header("Authorization", "Bearer stream-token")
            .header("Cookie", "session=secret")
            .build()
        client.newCall(request).execute().use { response ->
            assertEquals(200, response.code)
        }
        assertEquals(2, seen.size)
        assertNull(seen[1].header("Authorization"))
        assertNull(seen[1].header("Cookie"))
    }

    @Test
    fun httpsDowngradeIsNotFollowed() {
        val seen = mutableListOf<Request>()
        val client = clientWithFakeTerminal(seen) { request ->
            redirectResponse(request, "http://cdn.example.com/movie.mkv")
        }
        val request = Request.Builder()
            .url("https://cdn.example.com/movie.mkv")
            .header("Authorization", "Bearer stream-token")
            .build()
        client.newCall(request).execute().use { response ->
            assertEquals(302, response.code)
        }
        assertEquals(1, seen.size)
    }

    private fun clientWithFakeTerminal(
        seen: MutableList<Request>,
        respond: (Request) -> Response,
    ): OkHttpClient = OkHttpClient.Builder()
        .followSslRedirects(false)
        .addInterceptor(PlayerPlaybackNetworking.httpsUpgradeInterceptor)
        .addInterceptor { chain ->
            val request = chain.request()
            seen += request
            respond(request)
        }
        .build()

    private fun redirectResponse(request: Request, location: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(302)
            .message("Found")
            .header("Location", location)
            .body("".toResponseBody("text/plain".toMediaType()))
            .build()

    private fun okResponse(request: Request): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body("ok".toResponseBody("text/plain".toMediaType()))
            .build()
}
