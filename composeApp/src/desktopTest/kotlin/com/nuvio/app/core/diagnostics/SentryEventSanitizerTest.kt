package com.nuvio.app.core.diagnostics

import io.sentry.Breadcrumb
import io.sentry.SentryEvent
import io.sentry.protocol.Message
import io.sentry.protocol.Request
import io.sentry.protocol.SentryException
import io.sentry.protocol.User
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SentryEventSanitizerTest {
    @Test
    fun removesPersonalAndRequestData() {
        val event = SentryEvent().apply {
            request = Request().apply { url = "https://example.com/private" }
            user = User().apply { email = "person@example.com" }
            serverName = "private-computer"
        }

        assertSame(event, SentryEventSanitizer.sanitize(event))
        assertNull(event.request)
        assertNull(event.user)
        assertNull(event.serverName)
    }

    @Test
    fun dropsIgnoredIssueMessages() {
        val event = SentryEvent().apply {
            message = Message().apply { formatted = "File IO on Main Thread" }
        }

        assertNull(SentryEventSanitizer.sanitize(event))
    }

    @Test
    fun scrubsUrlsPathsEmailsAndTokensFromExceptionText() {
        val event = SentryEvent().apply {
            exceptions = listOf(
                SentryException().apply {
                    type = "java.io.IOException"
                    value = "Failed https://user:pass@debrid.example/rest/1.0/unrestrict/" +
                        "SECRETTOKEN1234567890abcdef?apikey=abc123 " +
                        "at C:\\Users\\joshua\\AppData\\file.mkv " +
                        "for person@example.com token=supersecretvalue"
                },
            )
        }

        SentryEventSanitizer.sanitize(event)

        val value = event.exceptions!!.single().value!!
        assertTrue(value.contains("https://debrid.example/[redacted]"), value)
        assertFalse(value.contains("SECRETTOKEN"), value)
        assertFalse(value.contains("user:pass"), value)
        assertFalse(value.contains("joshua"), value)
        assertFalse(value.contains("person@example.com"), value)
        assertFalse(value.contains("supersecretvalue"), value)
    }

    @Test
    fun scrubsBreadcrumbsExtrasAndTags() {
        val breadcrumb = Breadcrumb.http(
            "https://addon.example/config/SECRETTOKEN1234567890abcdef/manifest.json",
            "GET",
            500,
        ).apply {
            setData("path", "/config/SECRETTOKEN1234567890abcdef/manifest.json")
            setData("error_message", "boom https://x.example/a?token=abc")
            setData("elapsed_ms", 42L)
        }
        val event = SentryEvent().apply {
            breadcrumbs = listOf(breadcrumb)
            setExtra("stream_url", "https://cdn.example/movie.mkv?sig=abcdef")
            setExtra("api_key", "should-not-leave")
            setTag("note", "mail me at person@example.com")
        }

        SentryEventSanitizer.sanitize(event)

        val data = breadcrumb.data
        assertFalse(data.toString().contains("SECRETTOKEN"), data.toString())
        assertFalse(data.toString().contains("token=abc"), data.toString())
        assertEquals(42L, data["elapsed_ms"])
        assertFalse(event.extras.toString().contains("sig=abcdef"), event.extras.toString())
        assertEquals("[redacted]", event.extras?.get("api_key"))
        assertFalse(event.tags.toString().contains("person@example.com"), event.tags.toString())
    }

    @Test
    fun scrubsUnixPathTailsFileAndMagnetUrisAndForwardSlashWindowsPaths() {
        val scrubbed = SentryEventSanitizer.scrubText(
            "open /home/joshua/Movies/Secret Title.mkv and C:/Users/joshua/Videos/Other.mkv " +
                "via file:///home/joshua/Movies/Third.mkv " +
                "magnet:?xt=urn:btih:abcdef&dn=Secret+Title stremio://addon.example/config/SECRETTOKEN",
        )!!
        assertFalse(scrubbed.contains("Secret"), scrubbed)
        assertFalse(scrubbed.contains("Other.mkv"), scrubbed)
        assertFalse(scrubbed.contains("Third.mkv"), scrubbed)
        assertFalse(scrubbed.contains("joshua"), scrubbed)
        assertFalse(scrubbed.contains("SECRETTOKEN"), scrubbed)
    }

    @Test
    fun scrubsJsonSecretsAndBasicCredentials() {
        val scrubbed = SentryEventSanitizer.scrubText(
            "{\"access_token\": \"jsonsecretvalue\", \"password\": \"hunter2\"} " +
                "Authorization: Basic dXNlcjpwYXNzd29yZA==",
        )!!
        assertFalse(scrubbed.contains("jsonsecretvalue"), scrubbed)
        assertFalse(scrubbed.contains("hunter2"), scrubbed)
        assertFalse(scrubbed.contains("dXNlcjpwYXNzd29yZA"), scrubbed)
    }

    @Test
    fun scrubsMapKeysAndNestedCollections() {
        val event = SentryEvent().apply {
            setExtra(
                "https://addon.example/config/SECRETTOKEN1234567890abcdef",
                listOf(mapOf("nested" to listOf("mail person@example.com"))),
            )
        }

        SentryEventSanitizer.sanitize(event)

        assertFalse(event.extras.toString().contains("SECRETTOKEN"), event.extras.toString())
        assertFalse(event.extras.toString().contains("person@example.com"), event.extras.toString())
    }

    @Test
    fun scrubsDataUrisAndPwdStyleSecrets() {
        val scrubbed = SentryEventSanitizer.scrubText(
            "data:text/plain;base64,SECRETpayloadhere pwd=hunter2 " +
                "client_secret: abcsecretvalue sig=signaturevalue",
        )!!
        assertFalse(scrubbed.contains("SECRETpayloadhere"), scrubbed)
        assertFalse(scrubbed.contains("hunter2"), scrubbed)
        assertFalse(scrubbed.contains("abcsecretvalue"), scrubbed)
        assertFalse(scrubbed.contains("signaturevalue"), scrubbed)
    }

    @Test
    fun scrubTextKeepsOrdinaryDiagnosticText() {
        assertEquals(
            "NullPointerException in PlayerScreen at line 42",
            SentryEventSanitizer.scrubText("NullPointerException in PlayerScreen at line 42"),
        )
        assertEquals(null, SentryEventSanitizer.scrubText(null))
    }
}
