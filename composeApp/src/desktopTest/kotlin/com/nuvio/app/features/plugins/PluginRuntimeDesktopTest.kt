package com.nuvio.app.features.plugins

import com.nuvio.app.features.plugins.runtime.PluginRuntime
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

class PluginRuntimeDesktopTest {
    @BeforeTest
    fun resumeSearch() = PluginRuntime.setSearchPaused(false)

    @Test
    fun `scraper fetch to loopback is blocked`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.use { exchange.sendResponseHeaders(200, -1) }
        }
        server.start()
        try {
            val streams = PluginRuntime.executePlugin(
                code = """
                    module.exports.getStreams = async function(tmdbId) {
                        const response = await fetch("http://127.0.0.1:${server.address.port}/" + tmdbId);
                        return response.ok ? [{ title: "Test", url: "https://example.test/" + tmdbId }] : [];
                    };
                """.trimIndent(),
                tmdbId = "1",
                mediaType = "movie",
                season = null,
                episode = null,
                scraperId = "desktop-fetch-blocked",
            )
            assertEquals(emptyList(), streams)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `scrapers do not receive the real TMDB API key`() = runBlocking {
        val results = PluginRuntime.executePlugin(
            code = """
                module.exports.getStreams = async function() {
                    return [{ title: String(TMDB_API_KEY), url: "https://example.test/movie.mp4" }];
                };
            """.trimIndent(),
            tmdbId = "603",
            mediaType = "movie",
            season = null,
            episode = null,
            scraperId = "desktop-tmdb-key-test",
        )
        assertEquals("__NUVIO_TMDB_KEY_PLACEHOLDER__", results.single().title)
    }

    @Test
    fun `desktop runtime executes scraper code`() = runBlocking {
        val results = PluginRuntime.executePlugin(
            code = """
                module.exports.getStreams = async function(tmdbId, mediaType) {
                    return [{
                        title: "Desktop stream " + tmdbId + " " + mediaType,
                        url: "https://example.test/movie.mp4",
                        quality: "1080p",
                        provider: "Desktop Test"
                    }];
                };
            """.trimIndent(),
            tmdbId = "603",
            mediaType = "movie",
            season = null,
            episode = null,
            scraperId = "desktop-runtime-test",
        )

        assertEquals(1, results.size)
        assertEquals("Desktop stream 603 movie", results.single().title)
        assertEquals("https://example.test/movie.mp4", results.single().url)
        assertEquals("1080p", results.single().quality)
        assertEquals("Desktop Test", results.single().provider)
    }

    @Test
    fun `busy-looping scraper is interrupted and does not wedge the pool`() = runBlocking {
        PluginRuntime.scrapeTimeoutOverrideMs = 750L
        try {
            val startedMs = System.currentTimeMillis()
            assertFails {
                PluginRuntime.executePlugin(
                    code = "while (true) {}",
                    tmdbId = "603",
                    mediaType = "movie",
                    season = null,
                    episode = null,
                    scraperId = "desktop-hung-scraper",
                )
            }
            val elapsedMs = System.currentTimeMillis() - startedMs
            assertTrue(elapsedMs < 10_000L, "hung scraper took ${elapsedMs}ms to interrupt")
        } finally {
            PluginRuntime.scrapeTimeoutOverrideMs = null
        }

        // The pool thread/permit must be usable again afterwards.
        val results = PluginRuntime.executePlugin(
            code = """
                module.exports.getStreams = async function() {
                    return [{ title: "After hang", url: "https://example.test/after.mp4" }];
                };
            """.trimIndent(),
            tmdbId = "603",
            mediaType = "movie",
            season = null,
            episode = null,
            scraperId = "desktop-after-hang",
        )
        assertEquals("https://example.test/after.mp4", results.single().url)
    }

    @Test
    fun `desktop runtime handles concurrent scraper executions`() = runBlocking {
        val results = coroutineScope {
            (0 until 32).map { index ->
                async(Dispatchers.Default) {
                    PluginRuntime.executePlugin(
                        code = """
                            module.exports.getStreams = async function(tmdbId, mediaType) {
                                await Promise.resolve();
                                return [{
                                    title: "Concurrent stream " + tmdbId + " " + mediaType,
                                    url: "https://example.test/" + tmdbId + ".mp4",
                                    provider: "Desktop Stress Test"
                                }];
                            };
                        """.trimIndent(),
                        tmdbId = index.toString(),
                        mediaType = "movie",
                        season = null,
                        episode = null,
                        scraperId = "desktop-runtime-stress-$index",
                    )
                }
            }.awaitAll()
        }

        assertEquals(32, results.size)
        results.forEachIndexed { index, streams ->
            assertEquals(1, streams.size)
            assertEquals("https://example.test/$index.mp4", streams.single().url)
        }
    }
}
