package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackHeaderSecurityTest {

    @Test
    fun `CRLF and control bearing headers are dropped`() {
        val sanitized = sanitizePlaybackHeaders(
            mapOf(
                "Authorization" to "Bearer token",
                "X-Inject" to "value\r\nCookie: stolen",
                "X-Control" to "value\u0001",
                "Bad Name" to "value",
                "X-Ok" to "fine",
            ),
        )
        assertEquals(setOf("Authorization", "X-Ok"), sanitized.keys)
    }

    @Test
    fun `framing headers are dropped case-insensitively`() {
        val sanitized = sanitizePlaybackHeaders(
            mapOf(
                "Host" to "evil.example",
                "content-length" to "0",
                "Connection" to "close",
                "Transfer-Encoding" to "chunked",
                "Range" to "bytes=0-",
                "Referer" to "https://example.invalid/",
            ),
        )
        assertEquals(setOf("Referer"), sanitized.keys)
    }

    @Test
    fun `mpv source scheme allowlist`() {
        assertTrue(isAllowedMpvPlaybackSource("https://cdn.example/movie.mkv"))
        assertTrue(isAllowedMpvPlaybackSource("http://192.168.1.2:8096/stream"))
        assertTrue(isAllowedMpvPlaybackSource("rtsp://camera.example/live"))
        assertTrue(isAllowedMpvPlaybackSource("file:///storage/movie.mkv"))
        assertTrue(isAllowedMpvPlaybackSource("/home/user/movie.mkv"))
        assertTrue(isAllowedMpvPlaybackSource("C:\\Users\\user\\movie.mkv"))
        assertFalse(isAllowedMpvPlaybackSource("edl://!new_stream;file:///etc/passwd"))
        assertFalse(isAllowedMpvPlaybackSource("concat:file:///a|file:///b"))
        assertFalse(isAllowedMpvPlaybackSource("avdevice://dshow"))
        assertFalse(isAllowedMpvPlaybackSource("lavf://https://example.invalid/x"))
        assertFalse(isAllowedMpvPlaybackSource("fd://0"))
        assertFalse(isAllowedMpvPlaybackSource("https://example.invalid/x\r\nInjected: 1"))
    }

    @Test
    fun `lavf whitelist excludes file for remote sources`() {
        val remote = mpvDemuxerLavfOptions(null, "https://cdn.example/movie.m3u8")
        assertTrue(remote.startsWith("protocol_whitelist=%"))
        assertFalse(remote.contains("file"))
        assertTrue(remote.contains("https"))

        val local = mpvDemuxerLavfOptions(null, "/home/user/movie.mkv")
        assertTrue(local.contains("file"))

        val withKeys = mpvDemuxerLavfOptions(
            "00112233445566778899aabbccddeeff:ffeeddccbbaa99887766554433221100",
            "https://cdn.example/movie.mpd",
        )
        assertTrue(withKeys.contains("protocol_whitelist="))
        assertTrue(withKeys.contains("cenc_decryption_keys="))
    }
}
