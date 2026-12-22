package com.nuvio.app.core.network

/**
 * Shared host classification for URLs that untrusted content can influence
 * (plugin JS fetch, playlist-supplied EPG URLs, SVG embedded images,
 * imported/synced background URLs) and for the plugin-repository HTTPS
 * rule. One implementation, because the previous per-call-site prefix
 * checks (`host.startsWith("127.")` etc.) both under-blocked — `127.1`,
 * `0x7f000001`, `2130706433`, `0177.0.0.1`, `[::ffff:127.0.0.1]`,
 * `[fd00::1]` all reached loopback/LAN — and over-trusted, treating the
 * public name `127.evil.example` as a local dev host for plaintext-HTTP
 * plugin code.
 *
 * Residual risk (unchanged): a public DNS name that resolves to a private
 * address (rebinding) cannot be detected from common code; that needs a
 * resolving/pinning HTTP client per platform.
 */

/**
 * Host of an absolute URL, lowercased, without userinfo/port/brackets;
 * null when unparseable or when the authority contains characters that
 * URL parsers disagree on (`\` is a path delimiter to OkHttp/browsers
 * but not to naive splitting, so `http://127.0.0.1\@example.com/` would
 * otherwise be classified by the wrong host; whitespace/control and
 * percent-encoded hosts are likewise parser-dependent). Callers must
 * treat null as blocked for untrusted URLs.
 */
internal fun untrustedUrlHost(url: String): String? {
    val schemeEnd = url.indexOf("://")
    if (schemeEnd <= 0) return null
    val authority = url.substring(schemeEnd + 3)
        .substringBefore('/').substringBefore('?').substringBefore('#')
    if (authority.isEmpty() || authority.any { it == '\\' || it <= ' ' || it == '\u007F' }) {
        return null
    }
    val hostPort = authority.substringAfterLast('@')
    val host = if (hostPort.startsWith("[")) {
        val close = hostPort.indexOf(']')
        if (close <= 1) return null
        // Only an optional :port may follow the bracketed literal.
        val rest = hostPort.substring(close + 1)
        if (rest.isNotEmpty() && !rest.startsWith(":")) return null
        hostPort.substring(1, close)
    } else {
        hostPort.substringBefore(':')
    }
    val normalized = host.trimEnd('.').lowercase()
    if (normalized.isEmpty() || normalized.contains('%')) return null
    return normalized
}

private val LocalNameSuffixes = listOf(
    ".local", ".lan", ".home", ".internal", ".intranet", ".corp", ".home.arpa",
)

/**
 * True when untrusted content must not be allowed to fetch [host]:
 * loopback/private/link-local/reserved IP literals, local-network names,
 * single-label names, and non-canonical numeric IP forms (`127.1`,
 * `0177.0.0.1`, `0x7f000001`, `2130706433`) whose meaning depends on
 * which resolver parses them.
 */
internal fun isBlockedUntrustedHost(host: String): Boolean {
    if (host == "localhost" || LocalNameSuffixes.any { host.endsWith(it) }) return true
    if (host.contains(':')) return isNonPublicIpv6(host)
    if (!host.contains('.')) {
        // Single label: a local-network name — unless it is a bare number,
        // which is a non-canonical IPv4 form and blocked either way.
        return true
    }
    parseCanonicalIpv4(host)?.let { return isNonPublicIpv4(it) }
    // Dotted all-numeric/hex forms that are not canonical dotted-quad
    // (short inet_aton forms, octal/hex octets) are resolver-dependent.
    if (isNumericHostForm(host)) return true
    return false
}

/**
 * True only for provably local destinations where plaintext HTTP is
 * acceptable for a user-configured plugin repository (LAN dev server):
 * `localhost`, mDNS `.local` names, and canonical private/loopback/
 * link-local IP literals. Public names that merely start with a private
 * prefix (`127.evil.example`) and non-canonical numeric forms are not
 * local for this purpose.
 */
internal fun isLocalDevHost(host: String): Boolean {
    if (host == "localhost" || host.endsWith(".local")) return true
    if (host.contains(':')) return isNonPublicIpv6(host)
    val octets = parseCanonicalIpv4(host) ?: return false
    return isNonPublicIpv4(octets)
}

/** Canonical dotted-quad only: 4 decimal octets, no leading zeros. */
private fun parseCanonicalIpv4(host: String): IntArray? {
    val parts = host.split('.')
    if (parts.size != 4) return null
    val octets = parts.map { part ->
        if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return null
        if (part.length > 1 && part.startsWith("0")) return null
        part.toInt().takeIf { it in 0..255 } ?: return null
    }
    return octets.toIntArray()
}

private fun isNumericHostForm(host: String): Boolean =
    host.split('.').all { part ->
        part.isNotEmpty() &&
            (part.all { it.isDigit() } ||
                (part.startsWith("0x") && part.length > 2 &&
                    part.substring(2).all { it.isDigit() || it in 'a'..'f' }))
    }

private fun isNonPublicIpv4(o: IntArray): Boolean = when {
    o[0] == 0 || o[0] == 10 || o[0] == 127 -> true
    o[0] == 100 && o[1] in 64..127 -> true // CGNAT
    o[0] == 169 && o[1] == 254 -> true // link-local / cloud metadata
    o[0] == 172 && o[1] in 16..31 -> true
    o[0] == 192 && o[1] == 168 -> true
    o[0] == 192 && o[1] == 0 -> true
    o[0] == 192 && o[1] == 88 && o[2] == 99 -> true // 6to4 relay (deprecated)
    o[0] == 198 && (o[1] == 18 || o[1] == 19) -> true // benchmarking
    // TEST-NET documentation ranges are never a real public stream host.
    (o[0] == 192 && o[1] == 0 && o[2] == 2) ||
        (o[0] == 198 && o[1] == 51 && o[2] == 100) ||
        (o[0] == 203 && o[1] == 0 && o[2] == 113) -> true
    o[0] >= 224 -> true // multicast/reserved/broadcast
    else -> false
}

private fun isNonPublicIpv6(host: String): Boolean {
    val normalized = host.substringBefore('%').lowercase()
    // IPv4-mapped/compatible dotted forms defer to the IPv4 check.
    normalized.substringAfterLast(':').takeIf { it.contains('.') }?.let { v4 ->
        parseCanonicalIpv4(v4)?.let { return isNonPublicIpv4(it) }
        return true // non-canonical embedded IPv4: resolver-dependent
    }
    val groups = expandIpv6(normalized) ?: return true
    if (groups.all { it == 0 }) return true // unspecified ::
    if (groups.dropLast(1).all { it == 0 } && groups.last() == 1) return true // loopback ::1
    // IPv4-mapped ::ffff:a.b.c.d in hex form, expanded or compressed.
    if (groups.take(5).all { it == 0 } && groups[5] == 0xFFFF) {
        return isNonPublicIpv4(
            intArrayOf(groups[6] shr 8, groups[6] and 0xFF, groups[7] shr 8, groups[7] and 0xFF),
        )
    }
    // IPv4-compatible ::a.b.c.d in hex form (deprecated, still parsed).
    if (groups.take(6).all { it == 0 }) {
        return isNonPublicIpv4(
            intArrayOf(groups[6] shr 8, groups[6] and 0xFF, groups[7] shr 8, groups[7] and 0xFF),
        )
    }
    val first = groups[0]
    return when {
        first in 0xFE80..0xFEBF -> true // link-local
        first in 0xFC00..0xFDFF -> true // unique-local
        first in 0xFF00..0xFFFF -> true // multicast
        first == 0x0100 -> true // discard-only 100::/64 (first hextet)
        first == 0x2001 && groups[1] == 0x0DB8 -> true // documentation
        // NAT64 well-known (64:ff9b::/96) and local-use (64:ff9b:1::/48)
        // prefixes embed an IPv4 address that may be private.
        first == 0x0064 && groups[1] == 0xFF9B -> true
        else -> false
    }
}

/** Expands an IPv6 literal to its 8 hextets; null when malformed. */
private fun expandIpv6(host: String): IntArray? {
    fun parseGroups(part: String): List<Int>? {
        if (part.isEmpty()) return emptyList()
        return part.split(':').map { group ->
            if (group.isEmpty() || group.length > 4) return null
            group.toIntOrNull(16)?.takeIf { it in 0..0xFFFF } ?: return null
        }
    }
    val halves = host.split("::")
    if (halves.size > 2) return null
    val head = parseGroups(halves[0]) ?: return null
    if (halves.size == 1) {
        return if (head.size == 8) head.toIntArray() else null
    }
    val tail = parseGroups(halves[1]) ?: return null
    if (head.size + tail.size >= 8) return null
    return (head + List(8 - head.size - tail.size) { 0 } + tail).toIntArray()
}
