package com.nuvio.app.core.network

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NuvioDnsTest {

    @Test
    fun `query carries EDNS0 and the question`() {
        val query = DnsMessage.query("example.com", 1)
        // QDCOUNT=1, ARCOUNT=1 (OPT), question name + type/class, OPT record.
        assertEquals(1, u16(query, 4))
        assertEquals(1, u16(query, 10))
        assertTrue(query.size > 12 + 13 + 4 + 11 - 1)
    }

    @Test
    fun `parses A answer for the queried name`() {
        val answer = DnsMessage.parseAnswer(
            "example.com",
            response(
                question = "example.com" to 1,
                answers = listOf(Record("example.com", 1, 300, byteArrayOf(93, 184.toByte(), 216.toByte(), 34))),
            ),
            1,
        )
        assertEquals(listOf("93.184.216.34"), answer.addresses.map { it.hostAddress })
        assertEquals(300L, answer.ttlSeconds)
    }

    @Test
    fun `follows CNAME chain but ignores unrelated owners`() {
        val answer = DnsMessage.parseAnswer(
            "www.example.com",
            response(
                question = "www.example.com" to 1,
                answers = listOf(
                    Record("www.example.com", 5, 60, encodeName("cdn.example.net")),
                    Record("cdn.example.net", 1, 60, byteArrayOf(10, 0, 0, 1)),
                    Record("evil.example.org", 1, 60, byteArrayOf(10, 0, 0, 2)),
                ),
            ),
            1,
        )
        assertEquals(listOf("10.0.0.1"), answer.addresses.map { it.hostAddress })
    }

    @Test
    fun `NXDOMAIN is an empty authoritative answer`() {
        val answer = DnsMessage.parseAnswer(
            "blocked.example.com",
            response(question = "blocked.example.com" to 1, answers = emptyList(), rcode = 3),
            1,
        )
        assertTrue(answer.addresses.isEmpty())
    }

    @Test
    fun `truncated and mismatched answers are errors, not empty`() {
        assertFailsWith<IOException> {
            DnsMessage.parseAnswer(
                "example.com",
                response(question = "example.com" to 1, answers = emptyList(), truncated = true),
                1,
            )
        }
        assertFailsWith<IOException> {
            DnsMessage.parseAnswer(
                "example.com",
                response(question = "other.example.com" to 1, answers = emptyList()),
                1,
            )
        }
        assertFailsWith<IOException> {
            DnsMessage.parseAnswer("example.com", byteArrayOf(0, 0, 0x81.toByte()), 1)
        }
    }

    @Test
    fun `LAN and single-label names bypass DoH, public names do not`() {
        for (host in listOf(
            "localhost", "nas", "nas.local", "jellyfin.home.arpa", "srv.internal",
            "printer.lan", "router.home", "host.corp", "app.localhost", "NAS.LOCAL.",
        )) assertTrue(NuvioDns.isLocalHostname(host), host)
        for (host in listOf(
            "example.com", "cdn.example.net", "notlocal.com", "home.example.com",
            "example.local.com",
        )) assertFalse(NuvioDns.isLocalHostname(host), host)
    }

    private data class Record(val owner: String, val type: Int, val ttl: Int, val rdata: ByteArray)

    private fun response(
        question: Pair<String, Int>,
        answers: List<Record>,
        rcode: Int = 0,
        truncated: Boolean = false,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val flags = 0x8180 or rcode or if (truncated) 0x0200 else 0
        out.write(byteArrayOf(0, 0, (flags shr 8).toByte(), flags.toByte()))
        out.write(u16Bytes(1))
        out.write(u16Bytes(answers.size))
        out.write(u16Bytes(0))
        out.write(u16Bytes(0))
        out.write(encodeName(question.first))
        out.write(u16Bytes(question.second))
        out.write(u16Bytes(1))
        answers.forEach { record ->
            out.write(encodeName(record.owner))
            out.write(u16Bytes(record.type))
            out.write(u16Bytes(1))
            out.write(byteArrayOf(
                (record.ttl shr 24).toByte(), (record.ttl shr 16).toByte(),
                (record.ttl shr 8).toByte(), record.ttl.toByte(),
            ))
            out.write(u16Bytes(record.rdata.size))
            out.write(record.rdata)
        }
        return out.toByteArray()
    }

    private fun encodeName(name: String): ByteArray {
        val out = ByteArrayOutputStream()
        name.split('.').forEach { label ->
            out.write(label.length)
            out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(0)
        return out.toByteArray()
    }

    private fun u16Bytes(value: Int): ByteArray =
        byteArrayOf((value shr 8).toByte(), value.toByte())

    private fun u16(data: ByteArray, at: Int): Int =
        ((data[at].toInt() and 0xFF) shl 8) or (data[at + 1].toInt() and 0xFF)
}
