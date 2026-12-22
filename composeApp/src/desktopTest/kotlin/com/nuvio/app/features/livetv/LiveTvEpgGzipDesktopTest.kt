package com.nuvio.app.features.livetv

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails

/**
 * Desktop gunzip for .gz XMLTV guides. Regression context: the generic
 * raw-HTTP helper charset-decoded the gzip body to a String and re-encoded
 * it, corrupting the guide; the bounded byte path must round-trip exactly
 * (including non-ASCII XML) and fail loudly on a truncated body instead of
 * returning a partial guide that parses as complete.
 */
class LiveTvEpgGzipDesktopTest {

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    @Test
    fun gunzipRoundTripsUtf8XmlExactly() {
        val xml = "<tv><channel id=\"café.example\"><display-name>Café ☕</display-name></channel></tv>"
            .repeat(200)
        val bytes = xml.encodeToByteArray()
        assertContentEquals(bytes, liveTvGunzip(gzip(bytes), maxOutputBytes = bytes.size))
        assertEquals(xml, liveTvGunzip(gzip(bytes), maxOutputBytes = bytes.size).decodeToString())
    }

    @Test
    fun gunzipOfEmptyGuideIsEmpty() {
        assertEquals(0, liveTvGunzip(gzip(ByteArray(0)), maxOutputBytes = 1024).size)
    }

    @Test
    fun truncatedOrCorruptGzipFailsInsteadOfReturningPartialGuide() {
        val compressed = gzip("<tv>guide</tv>".repeat(500).encodeToByteArray())
        assertFails { liveTvGunzip(compressed.copyOf(compressed.size / 2), maxOutputBytes = 1_000_000) }
        assertFails { liveTvGunzip("not gzip at all".encodeToByteArray(), maxOutputBytes = 1024) }
        assertFails { liveTvGunzip(ByteArray(0), maxOutputBytes = 1024) }
    }

    @Test
    fun gunzipOutputIsBoundedByCap() {
        val bytes = "x".repeat(100_000).encodeToByteArray()
        val capped = liveTvGunzip(gzip(bytes), maxOutputBytes = 4096)
        assertEquals(4096, capped.size)
        assertContentEquals(bytes.copyOf(4096), capped)
    }
}
