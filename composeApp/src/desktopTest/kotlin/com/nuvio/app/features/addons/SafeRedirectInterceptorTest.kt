package com.nuvio.app.features.addons

import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class SafeRedirectInterceptorTest {

    private class FakeChain(
        private val initial: Request,
        private val responses: ArrayDeque<Response.Builder>,
    ) : Interceptor.Chain {
        val seen = mutableListOf<Request>()
        override fun request(): Request = initial
        override fun proceed(request: Request): Response {
            seen += request
            return responses.removeFirst().request(request).build()
        }
        override fun connection(): Connection? = null
        override fun call(): Call = throw UnsupportedOperationException()
        override fun connectTimeoutMillis(): Int = 0
        override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun readTimeoutMillis(): Int = 0
        override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun writeTimeoutMillis(): Int = 0
        override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
    }

    private fun response(code: Int, location: String? = null): Response.Builder =
        Response.Builder()
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("test")
            .apply { location?.let { header("Location", it) } }
            .body("".toResponseBody(null))

    private fun request(url: String): Request = Request.Builder()
        .url(url)
        .header("Authorization", "Bearer secret")
        .header("Cookie", "mac=secret")
        .header("X-Custom", "secret")
        .header("Accept", "application/json")
        .build()

    @Test
    fun `https to http downgrade is not followed`() {
        val chain = FakeChain(
            request("https://addon.example/manifest.json"),
            ArrayDeque(listOf(response(302, "http://addon.example/manifest.json"))),
        )
        val result = SafeRedirectInterceptor.intercept(chain)
        assertEquals(302, result.code)
        assertEquals(1, chain.seen.size)
    }

    @Test
    fun `cross-origin hop strips credential and custom headers`() {
        val chain = FakeChain(
            request("https://addon.example/manifest.json"),
            ArrayDeque(
                listOf(
                    response(302, "https://cdn.other.example/manifest.json"),
                    response(200),
                ),
            ),
        )
        val result = SafeRedirectInterceptor.intercept(chain)
        assertEquals(200, result.code)
        val hop = chain.seen[1]
        assertNull(hop.header("Authorization"))
        assertNull(hop.header("Cookie"))
        assertNull(hop.header("X-Custom"))
        assertEquals("application/json", hop.header("Accept"))
    }

    @Test
    fun `same-origin hop and http upgrade keep headers`() {
        val chain = FakeChain(
            request("http://addon.example/manifest.json"),
            ArrayDeque(
                listOf(
                    response(301, "https://addon.example/manifest.json"),
                    response(200),
                ),
            ),
        )
        val result = SafeRedirectInterceptor.intercept(chain)
        assertEquals(200, result.code)
        assertEquals("Bearer secret", chain.seen[1].header("Authorization"))
    }
}
