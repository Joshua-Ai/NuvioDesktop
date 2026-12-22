package com.nuvio.app.core.logging

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InAppLoggerTest {

    @BeforeTest
    fun setUp() {
        InAppLogger.setCaptureEnabled(false)
        InAppLogger.clear()
    }

    @AfterTest
    fun tearDown() {
        InAppLogger.setCaptureEnabled(false)
        InAppLogger.clear()
    }

    @Test
    fun captureIsOffByDefaultAndDropsEntries() {
        assertFalse(InAppLogger.captureEnabled.value)
        InAppLogger.info("App", "should not be retained")
        InAppLogger.error("App", "errors are dropped too while off")
        assertTrue(InAppLogger.entries.value.isEmpty())
    }

    @Test
    fun enablingCaptureRetainsEntriesAndClearEmpties() {
        InAppLogger.setCaptureEnabled(true)
        InAppLogger.info("Streams", "resolved 3 sources")
        assertTrue(InAppLogger.entries.value.any { it.message == "resolved 3 sources" })
        assertEquals(InAppLogger.entries.value.size, InAppLogger.lines.value.size)
        InAppLogger.clear()
        assertTrue(InAppLogger.entries.value.isEmpty())
        assertTrue(InAppLogger.lines.value.isEmpty())
    }

    @Test
    fun ringBufferIsCapped() {
        InAppLogger.setCaptureEnabled(true)
        repeat(InAppLogger.maxRetainedEntries + 50) { InAppLogger.debug("App", "entry $it") }
        assertEquals(InAppLogger.maxRetainedEntries, InAppLogger.entries.value.size)
        assertEquals(
            "entry ${InAppLogger.maxRetainedEntries + 49}",
            InAppLogger.entries.value.last().message,
        )
    }

    @Test
    fun secretsAreRedactedBeforeStorage() {
        InAppLogger.setCaptureEnabled(true)
        InAppLogger.info(
            "Network",
            "GET https://user:hunter2@example.com/path?token=abc123&quality=hd " +
                "Authorization: Bearer abcdef123456 password=hunter2 " +
                "{\"api_key\":\"sk-live-123\"} Cookie: session=xyz; theme=dark",
        )
        val line = InAppLogger.entries.value.last().line
        assertFalse(line.contains("hunter2"), line)
        assertFalse(line.contains("abc123"), line)
        assertFalse(line.contains("abcdef123456"), line)
        assertFalse(line.contains("sk-live-123"), line)
        assertFalse(line.contains("session=xyz"), line)
        assertTrue(line.contains("https://***@example.com/path"), line)
        assertTrue(line.contains("quality=hd"), line)
    }

    @Test
    fun jwtAndCredentialedUrlsAreRedacted() {
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.signaturepart"
        assertFalse(InAppLogger.redact("token is $jwt ok").contains(jwt))
        assertEquals(
            "https://example.com/stream.m3u8",
            InAppLogger.redactUrl("https://user:pass@example.com/stream.m3u8?token=abc#frag"),
        )
    }

    @Test
    fun pathCredentialsMagnetEmailAndPrefixedTokensAreRedacted() {
        val redacted = InAppLogger.redact(
            "play https://xtream.example/live/alice/hunter2/123.ts " +
                "magnet:?xt=urn:btih:abcdef&dn=Secret+Title " +
                "mail alice@example.com key sk-liveabcdefgh1234 " +
                "file /home/alice/Movies/x.mkv " +
                "get.php?username=alice&password=hunter2 {\"token\": unquotedsecret}",
        )
        for (secret in listOf(
            "alice", "hunter2", "Secret", "alice@example.com",
            "sk-liveabcdefgh1234", "unquotedsecret",
        )) assertFalse(redacted.contains(secret), redacted)
        assertEquals(
            "https://xtream.example/live/***/***/123.ts",
            InAppLogger.redactUrl("https://xtream.example/live/alice/hunter2/123.ts?token=x"),
        )
    }

    @Test
    fun throwableSummaryRedactsMessage() {
        val summary = InAppLogger.throwableSummary(
            IllegalStateException("login failed password=hunter2"),
        )
        assertFalse(summary.contains("hunter2"), summary)
    }
}
