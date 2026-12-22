package com.nuvio.app.core.network

// Ported from NuvioMobile-Enhanced (androidMain NuvioDns) to jvmSharedMain so
// Android and Desktop share one resolver. Only OkHttp clients that install
// this Dns instance are covered; Ktor CIO/Darwin clients, the desktop
// download engine and mpv keep using the system resolver (stated in the
// settings UI). Coverage gaps that remain are documented in
// strings_desktop_settings_infra.xml, not hidden.
//
// Failure policy (was: silent fail-open): a DoH failure is recorded in
// DnsSettingsRepository.status and shown in Advanced settings. Default mode
// still falls back to the system resolver for reliability; strict mode
// (opt-in) fails closed instead of leaking the query to the system/ISP
// resolver. A circuit breaker stops a blocked endpoint taxing every lookup.

import co.touchlab.kermit.Logger
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.IDN
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal object NuvioDns : Dns {
    private val log = Logger.withTag("NuvioDns")

    @Volatile
    var provider: DnsProvider = DnsProvider.SYSTEM
        set(value) {
            field = value
            synchronized(cacheLock) { cache.clear() }
            inFlight.clear()
            consecutiveFailures.set(0)
            circuitOpenUntilMs = 0L
        }

    /** Fail closed instead of falling back to system DNS when DoH fails. */
    @Volatile
    var strictMode: Boolean = false

    private class CachedLookup(val addresses: List<InetAddress>, val expiresAtMs: Long)

    // Bounded LRU: addon scraping resolves many hosts; an unbounded cache
    // would grow for the whole process lifetime on low-memory hardware.
    private const val maxCacheEntries = 512
    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, CachedLookup>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedLookup>): Boolean =
            size > maxCacheEntries
    }

    /** Coalesces parallel lookups for the same host (image-grid stampede). */
    private val inFlight = ConcurrentHashMap<String, CompletableFuture<List<InetAddress>>>()

    // Circuit breaker: after a few consecutive DoH failures (blocked/slow
    // endpoint) stop paying the DoH timeout on every uncached lookup.
    private const val circuitFailureThreshold = 3
    private const val circuitOpenMs = 60_000L
    private val consecutiveFailures = AtomicInteger(0)

    @Volatile
    private var circuitOpenUntilMs = 0L

    override fun lookup(hostname: String): List<InetAddress> {
        // Apply a saved provider even if the settings UI was never opened.
        // ensureLoaded() is a cheap volatile check once loaded, and retries
        // (instead of latching SYSTEM) if platform storage was not ready.
        runCatching { DnsSettingsRepository.ensureLoaded() }
        val current = provider
        val endpoint = DohEndpoint.forProvider(current)
        if (endpoint == null || hostname.isIpLiteral() || isLocalHostname(hostname)) {
            // LAN/private names (nas.local, jellyfin.home.arpa, single-label
            // hosts) must never go to a public DoH provider: that leaks the
            // local name and the public NXDOMAIN would break the LAN service
            // even in non-strict mode. Strict mode does not change this --
            // these names only exist on the local resolver by definition.
            return Dns.SYSTEM.lookup(hostname)
        }
        val strict = strictMode
        // Punycode IDN instead of mangling non-ASCII into a wrong query.
        val asciiHostname = try {
            IDN.toASCII(hostname.trimEnd('.'))
        } catch (error: IllegalArgumentException) {
            // Report like any other DoH failure: falling back silently
            // here was a fail-open the settings status never showed.
            DnsSettingsRepository.reportDohFailure(current, strict, "Invalid host name")
            if (strict) throw UnknownHostException("Invalid host name (DNS over HTTPS via ${current.displayName})")
            return Dns.SYSTEM.lookup(hostname)
        }
        val key = "${current.storageId}|$strict|${asciiHostname.lowercase()}"
        val now = monotonicMs()
        synchronized(cacheLock) {
            cache[key]?.takeIf { it.expiresAtMs > now }?.let { cached ->
                if (cached.addresses.isEmpty()) throw noAddress(hostname, current)
                return cached.addresses
            }
        }

        val future = CompletableFuture<List<InetAddress>>()
        val existing = inFlight.putIfAbsent(key, future)
        if (existing != null) {
            return try {
                existing.get()
            } catch (error: ExecutionException) {
                throw error.cause ?: error
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                throw UnknownHostException("Interrupted while resolving $hostname")
            }
        }
        try {
            val result = resolveUncached(endpoint, current, hostname, asciiHostname, strict)
            future.complete(result)
            return result
        } catch (error: Throwable) {
            future.completeExceptionally(error)
            throw error
        } finally {
            inFlight.remove(key, future)
        }
    }

    private fun resolveUncached(
        endpoint: DohEndpoint,
        current: DnsProvider,
        hostname: String,
        asciiHostname: String,
        strict: Boolean,
    ): List<InetAddress> {
        val key = "${current.storageId}|$strict|${asciiHostname.lowercase()}"
        if (monotonicMs() < circuitOpenUntilMs) {
            // Endpoint recently unreachable: don't pay its timeout again.
            // Still report each fallback/refusal: fallbackCount must count
            // lookups that actually fell back, not only failures that
            // reached the endpoint (silent fail-open by undercount).
            DnsSettingsRepository.reportDohFailure(
                current, strict, "DoH endpoint unreachable (circuit open)",
            )
            if (strict) {
                throw UnknownHostException(
                    "DNS over HTTPS via ${current.displayName} is unreachable and strict mode is on",
                )
            }
            return Dns.SYSTEM.lookup(hostname)
        }

        val answer = try {
            DohClient.resolve(endpoint, asciiHostname)
        } catch (error: Exception) {
            // Any resolution error (IO, HTTP, malformed answer, invalid
            // label) goes through the same explicit fallback decision.
            val failures = consecutiveFailures.incrementAndGet()
            if (failures >= circuitFailureThreshold) {
                circuitOpenUntilMs = monotonicMs() + circuitOpenMs
            }
            DnsSettingsRepository.reportDohFailure(current, strict, error.message)
            // No hostname in the log: it is exactly what DoH users hide.
            log.w { "DoH lookup via ${current.displayName} failed (${error.message}); strict=$strict" }
            if (strict) {
                throw UnknownHostException(
                    "DNS over HTTPS via ${current.displayName} failed and strict mode is on: ${error.message}",
                )
            }
            return Dns.SYSTEM.lookup(hostname)
        }

        consecutiveFailures.set(0)
        DnsSettingsRepository.reportDohSuccess(current)
        // Cache NXDOMAIN/NODATA briefly too (also covers filtering
        // providers): a blocked domain must not re-query on every attempt.
        // Empty answers stay fail-closed — falling back would defeat the
        // filtering the user chose AdGuard/Quad9 for, and for non-filtering
        // providers an empty answer is authoritative.
        val ttlMs = if (answer.addresses.isEmpty()) {
            60_000L
        } else {
            answer.ttlSeconds.coerceIn(5L, 3_600L) * 1_000L
        }
        synchronized(cacheLock) {
            cache[key] = CachedLookup(answer.addresses, monotonicMs() + ttlMs)
        }
        if (answer.addresses.isEmpty()) throw noAddress(hostname, current)
        return answer.addresses
    }

    private fun noAddress(hostname: String, provider: DnsProvider): UnknownHostException =
        UnknownHostException(
            if (provider.filtersContent) {
                "$hostname has no address (DNS over HTTPS via ${provider.displayName}, which filters some domains)"
            } else {
                "$hostname has no address (DNS over HTTPS via ${provider.displayName})"
            },
        )

    private fun monotonicMs(): Long = System.nanoTime() / 1_000_000L

    // Reserved/local suffixes that only a LAN resolver can answer
    // (RFC 6762 .local, RFC 8375 .home.arpa, plus common router/corp zones).
    private val localSuffixes = listOf(
        ".local", ".home.arpa", ".internal", ".intranet",
        ".lan", ".home", ".corp", ".localhost",
    )

    internal fun isLocalHostname(hostname: String): Boolean {
        val name = hostname.trim().trimEnd('.').lowercase()
        if (name.isEmpty()) return false
        if (name == "localhost") return true
        // Single-label names (e.g. "nas") are search-domain/LAN names, never
        // public FQDNs; sending them to DoH leaks them and NXDOMAINs.
        if ('.' !in name) return true
        return localSuffixes.any { name.endsWith(it) }
    }

    private val ipv4Literal = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

    private fun String.isIpLiteral(): Boolean = contains(':') || ipv4Literal.matches(this)
}

internal class DohEndpoint private constructor(val host: String, val bootstrapAddresses: List<String>) {
    val url: String get() = "https://$host/dns-query"

    companion object {
        private val cloudflare = DohEndpoint("cloudflare-dns.com", listOf("1.1.1.1", "1.0.0.1"))
        private val google = DohEndpoint("dns.google", listOf("8.8.8.8", "8.8.4.4"))
        private val adguard = DohEndpoint("dns.adguard-dns.com", listOf("94.140.14.14", "94.140.15.15"))
        private val quad9 = DohEndpoint("dns.quad9.net", listOf("9.9.9.9", "149.112.112.112"))
        private val all = listOf(cloudflare, google, adguard, quad9)

        fun forProvider(provider: DnsProvider): DohEndpoint? = when (provider) {
            DnsProvider.SYSTEM -> null
            DnsProvider.CLOUDFLARE -> cloudflare
            DnsProvider.GOOGLE -> google
            DnsProvider.ADGUARD -> adguard
            DnsProvider.QUAD9 -> quad9
        }

        fun forHost(host: String): DohEndpoint? = all.firstOrNull { it.host.equals(host, ignoreCase = true) }
    }
}

internal class DohAnswer(val addresses: List<InetAddress>, val ttlSeconds: Long)

internal object DohClient {
    private const val TYPE_A = 1
    private const val TYPE_AAAA = 28

    private val dnsMessageMediaType = "application/dns-message".toMediaType()

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // OkHttp's Dns is a Kotlin interface (not a Java SAM type),
            // so it needs an object expression, not a lambda.
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    DohEndpoint.forHost(hostname)?.bootstrapAddresses
                        ?.map { InetAddress.getByName(it) }
                        ?: Dns.SYSTEM.lookup(hostname)
            })
            // A redirect would be followed to a system-resolved host with
            // the query attached; providers must answer directly.
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    // A and AAAA run concurrently (was serial: up to 2x timeout per host).
    // Bounded so a lookup burst cannot spawn unbounded threads on low-end
    // hardware; saturation falls back to running inline.
    // Bounded queue: newFixedThreadPool's unbounded LinkedBlockingQueue
    // meant RejectedExecutionException never fired and a burst of distinct
    // hosts queued unboundedly behind 8 threads (caller threads blocked in
    // future.get() for queue-time + the 8s call timeout). With a bounded
    // queue, saturation actually engages the inline fallback below.
    private val queryExecutor = ThreadPoolExecutor(
        8, 8, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(64),
    ) { runnable -> Thread(runnable, "nuvio-doh").apply { isDaemon = true } }

    fun resolve(endpoint: DohEndpoint, hostname: String): DohAnswer {
        val v4Future = submitQuery(endpoint, hostname, TYPE_A)
        val v6Future = submitQuery(endpoint, hostname, TYPE_AAAA)
        val v4 = runCatching { v4Future.get() }
        val v6 = runCatching { v6Future.get() }
        val v4Answer = v4.getOrNull()
        val v6Answer = v6.getOrNull()
        // A transport failure in EITHER family is a DoH failure, even if the
        // other family answered: returning v6-only results on an IPv4-only
        // network (or v4-only on v6-only) breaks connections system DNS
        // would have served, with no fallback/strict decision or status.
        // A clean empty (NXDOMAIN/NODATA) in one family + addresses in the
        // other stays success; clean empty in both is authoritative empty.
        val error = listOf(v4, v6).firstNotNullOfOrNull { it.exceptionOrNull() }
        if (error != null) {
            throw (error as? ExecutionException)?.cause as? Exception
                ?: IOException("DoH query failed", error)
        }
        val addresses = v4Answer?.addresses.orEmpty() + v6Answer?.addresses.orEmpty()
        val ttl = listOfNotNull(
            v4Answer?.ttlSeconds?.takeIf { v4Answer.addresses.isNotEmpty() },
            v6Answer?.ttlSeconds?.takeIf { v6Answer.addresses.isNotEmpty() },
        ).minOrNull() ?: 60L
        return DohAnswer(addresses, ttl)
    }

    private fun submitQuery(
        endpoint: DohEndpoint,
        hostname: String,
        type: Int,
    ): CompletableFuture<DohAnswer> =
        try {
            CompletableFuture.supplyAsync({ query(endpoint, hostname, type) }, queryExecutor)
        } catch (error: RejectedExecutionException) {
            CompletableFuture.completedFuture(query(endpoint, hostname, type))
        }

    private fun query(endpoint: DohEndpoint, hostname: String, type: Int): DohAnswer {
        // POST body instead of GET ?dns= so the query stays out of URLs/logs.
        val request = Request.Builder()
            .url(endpoint.url)
            .header("Accept", "application/dns-message")
            .post(DnsMessage.query(hostname, type).toRequestBody(dnsMessageMediaType))
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code} from ${endpoint.host}")
            val body = response.body?.bytes() ?: throw IOException("Empty response from ${endpoint.host}")
            return DnsMessage.parseAnswer(hostname, body, type)
        }
    }
}

internal object DnsMessage {
    private const val RCODE_NXDOMAIN = 3
    private const val TYPE_CNAME = 5
    private const val CLASS_IN = 1

    fun query(hostname: String, type: Int): ByteArray {
        val out = ByteArrayOutputStream()
        // Header: RD set, QDCOUNT=1, ARCOUNT=1 (EDNS0 OPT below).
        out.write(byteArrayOf(0, 0, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 1))
        hostname.trimEnd('.').split('.').forEach { label ->
            val bytes = label.toByteArray(Charsets.US_ASCII)
            require(bytes.size in 1..63) { "Invalid host name" }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        out.write(byteArrayOf((type shr 8).toByte(), type.toByte(), 0, 1))
        // EDNS0 OPT: root name, type 41, UDP size 1232, TTL 0, RDLEN 0.
        // Without it large answers truncate (TC) far more readily.
        out.write(byteArrayOf(0, 0, 41, (1232 shr 8).toByte(), 1232.toByte(), 0, 0, 0, 0, 0, 0))
        return out.toByteArray()
    }

    fun parseAnswer(hostname: String, data: ByteArray, type: Int): DohAnswer {
        fun u8(at: Int): Int {
            if (at !in data.indices) throw IOException("Truncated DNS answer")
            return data[at].toInt() and 0xFF
        }
        fun u16(at: Int): Int = (u8(at) shl 8) or u8(at + 1)
        fun u32(at: Int): Long = (u16(at).toLong() shl 16) or u16(at + 2).toLong()

        /** Decodes a possibly-compressed name; returns name to offset-after-name. */
        fun readName(start: Int): Pair<String, Int> {
            val labels = mutableListOf<String>()
            var at = start
            var next = -1
            var jumps = 0
            while (true) {
                val length = u8(at)
                when {
                    length == 0 -> return labels.joinToString(".") to if (next >= 0) next else at + 1
                    length and 0xC0 == 0xC0 -> {
                        if (next < 0) next = at + 2
                        at = ((length and 0x3F) shl 8) or u8(at + 1)
                        if (++jumps > 16) throw IOException("DNS name compression loop")
                    }
                    length and 0xC0 != 0 -> throw IOException("Invalid DNS label")
                    else -> {
                        if (at + 1 + length > data.size) throw IOException("Truncated DNS answer")
                        labels += String(data, at + 1, length, Charsets.US_ASCII)
                        at += length + 1
                    }
                }
            }
        }

        if (data.size < 12) throw IOException("Truncated DNS answer")
        val flags = u16(2)
        if (flags and 0x8000 == 0) throw IOException("DNS message is not a response")
        if (flags and 0x0200 != 0) throw IOException("Truncated DNS answer (TC bit set)")
        val rcode = flags and 0x0F
        if (rcode == RCODE_NXDOMAIN) return DohAnswer(emptyList(), 60L)
        if (rcode != 0) throw IOException("DNS error code $rcode")
        val questions = u16(4)
        val answers = u16(6)
        var at = 12
        repeat(questions) {
            val (questionName, afterName) = readName(at)
            // The answer must be for the question we asked.
            if (!questionName.equals(hostname.trimEnd('.'), ignoreCase = true) ||
                u16(afterName) != type || u16(afterName + 2) != CLASS_IN
            ) {
                throw IOException("DNS answer does not match the question")
            }
            at = afterName + 4
        }

        data class Record(val owner: String, val recordType: Int, val ttl: Long, val rdataStart: Int, val length: Int)

        val records = mutableListOf<Record>()
        repeat(answers) {
            val (owner, afterName) = readName(at)
            val recordType = u16(afterName)
            val recordTtl = u32(afterName + 4)
            val length = u16(afterName + 8)
            val dataStart = afterName + 10
            if (dataStart + length > data.size) throw IOException("Truncated DNS answer")
            records += Record(owner, recordType, recordTtl, dataStart, length)
            at = dataStart + length
        }

        // Only accept addresses owned by the queried name or by following
        // its CNAME chain — not any A/AAAA record that happens to be present.
        val acceptableOwners = mutableSetOf(hostname.trimEnd('.').lowercase())
        var followedCname = true
        while (followedCname) {
            followedCname = false
            for (record in records) {
                if (record.recordType == TYPE_CNAME && record.owner.lowercase() in acceptableOwners) {
                    val target = readName(record.rdataStart).first.lowercase()
                    if (acceptableOwners.add(target)) followedCname = true
                }
            }
        }

        val addresses = mutableListOf<InetAddress>()
        var ttl = Long.MAX_VALUE
        val expectedLength = if (type == 1) 4 else 16
        for (record in records) {
            if (record.recordType == type && record.length == expectedLength &&
                record.owner.lowercase() in acceptableOwners
            ) {
                addresses += InetAddress.getByAddress(
                    hostname,
                    data.copyOfRange(record.rdataStart, record.rdataStart + record.length),
                )
                ttl = minOf(ttl, record.ttl)
            }
        }
        return DohAnswer(addresses, if (ttl == Long.MAX_VALUE) 60L else ttl)
    }
}
