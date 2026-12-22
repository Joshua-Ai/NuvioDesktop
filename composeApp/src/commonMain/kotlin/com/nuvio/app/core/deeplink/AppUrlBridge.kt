package com.nuvio.app.core.deeplink

import com.nuvio.app.core.network.isBlockedUntrustedHost
import com.nuvio.app.core.network.untrustedUrlHost
import com.nuvio.app.core.tracking.ensureTrackingProvidersRegistered
import com.nuvio.app.features.party.PARTY_CODE_LENGTH
import com.nuvio.app.features.party.normalizePartyCode
import com.nuvio.app.features.player.infusePlaybackCallbacks
import com.nuvio.app.features.tracking.TrackingProviderRegistry
import io.ktor.http.Url
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

internal sealed interface AppDeepLink {
    data class Meta(
        val type: String,
        val id: String,
    ) : AppDeepLink

    data class AddonInstall(
        val manifestUrl: String,
    ) : AppDeepLink

    data object Downloads : AppDeepLink

    data class Party(
        val code: String,
    ) : AppDeepLink
}

internal object AppDeepLinkRepository {
    // Queued, not a single StateFlow slot: a second link arriving while
    // the first is unconsumed (or an identical re-click, which StateFlow
    // conflation swallowed) must still be delivered, in order, and
    // links arriving before the collector starts are retained.
    // Bounded with drop-oldest so a link-spamming page cannot grow it.
    private val queue = Channel<AppDeepLink>(
        capacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val pendingDeepLink: Flow<AppDeepLink> = queue.receiveAsFlow()

    fun handleUrl(url: String) {
        parseAppDeepLink(url)?.let { deepLink ->
            queue.trySend(deepLink)
        }
    }

    /** Kept for call-site compatibility; delivery itself consumes. */
    fun markConsumed(@Suppress("UNUSED_PARAMETER") deepLink: AppDeepLink) = Unit
}

fun handleAppUrl(url: String) {
    // Scheme/host are case-insensitive, query/fragment (auth tokens) are
    // not. Normalize once here so every callback parser matches the
    // same way instead of some silently dropping uppercased redirects.
    val normalizedUrl = normalizeAppUrlSchemeAndHost(url.trim())
    if (normalizedUrl.isBlank()) return
    if (infusePlaybackCallbacks.handleUrl(normalizedUrl)) return

    ensureTrackingProvidersRegistered()
    TrackingProviderRegistry.handleAuthCallback(normalizedUrl)
    AppDeepLinkRepository.handleUrl(normalizedUrl)
}

fun buildMetaDeepLinkUrl(
    type: String,
    id: String,
): String = buildString {
    append("nuvio://meta?type=")
    append(type.trim().encodeURLParameter())
    append("&id=")
    append(id.trim().encodeURLParameter())
}

fun buildDownloadsDeepLinkUrl(): String = "nuvio://downloads"

internal fun parseAppDeepLink(url: String): AppDeepLink? {
    val parsedUrl = runCatching { Url(url) }.getOrNull() ?: return null
    val scheme = parsedUrl.protocol.name.lowercase()
    val host = parsedUrl.host.lowercase()
    val pathSegments = parsedUrl.pathSegments.map(String::trim).filter(String::isNotBlank)
    if (scheme == "stremio") {
        // Stremio share links: stremio://detail/series/tt0944947[/1/2]
        if (host == "detail" || host == "details") {
            return parseMetaFromPath(pathSegments)
        }
        if (host.isBlank() && pathSegments.firstOrNull() in setOf("detail", "details")) {
            return parseMetaFromPath(pathSegments.drop(1))
        }
        return addonInstallDeepLink(url, scheme, host)
    }
    if (scheme == "https") {
        return if (host == "nuvio.tv" && pathSegments.firstOrNull() == "party") partyDeepLink(pathSegments.getOrNull(1)) else null
    }
    if (scheme != "nuvio") return null

    return when (host) {
        "meta" -> {
            parseMetaFromParameters(parsedUrl)
                ?: parseMetaFromPath(pathSegments)
        }

        "detail", "details", "open", "watch" -> parseMetaFromPath(pathSegments)

        "movie", "movies", "series", "show", "shows", "tv" -> {
            val type = normalizeDeepLinkMediaType(host)
            val id = pathSegments.firstOrNull()?.let(::normalizeDeepLinkId).orEmpty()
            if (type.isBlank() || id.isBlank()) null else AppDeepLink.Meta(type = type, id = id)
        }

        "imdb", "tmdb" -> parseProviderMetaDeepLink(host, pathSegments, parsedUrl)

        "downloads" -> AppDeepLink.Downloads

        "party" -> partyDeepLink(pathSegments.firstOrNull() ?: firstParameter(parsedUrl, "code"))

        "auth" -> null

        else -> addonInstallDeepLink(url, scheme, host)
    }
}

private fun partyDeepLink(code: String?): AppDeepLink.Party? =
    code?.let(::normalizePartyCode)?.takeIf { it.length == PARTY_CODE_LENGTH }?.let(AppDeepLink::Party)

private fun parseMetaFromParameters(parsedUrl: Url): AppDeepLink.Meta? {
    val type = firstParameter(parsedUrl, "type", "mediaType", "media_type")
        ?.let(::normalizeDeepLinkMediaType)
        .orEmpty()
    val id = firstParameter(parsedUrl, "id", "imdb", "imdbId", "imdb_id")
        ?.let(::normalizeDeepLinkId)
        ?: firstParameter(parsedUrl, "tmdb", "tmdbId", "tmdb_id")
            ?.let { normalizeTmdbDeepLinkId(it) }
        ?: ""
    return if (type.isBlank() || id.isBlank()) null else AppDeepLink.Meta(type = type, id = id)
}

private fun parseMetaFromPath(pathSegments: List<String>): AppDeepLink.Meta? {
    if (pathSegments.size < 2) return null
    val type = normalizeDeepLinkMediaType(pathSegments[0])
    val id = normalizeDeepLinkId(pathSegments[1])
    return if (type.isBlank() || id.isBlank()) null else AppDeepLink.Meta(type = type, id = id)
}

private fun parseProviderMetaDeepLink(
    provider: String,
    pathSegments: List<String>,
    parsedUrl: Url,
): AppDeepLink.Meta? {
    val first = pathSegments.firstOrNull().orEmpty()
    val second = pathSegments.getOrNull(1).orEmpty()
    val firstAsType = normalizeDeepLinkMediaType(first)
    val queryType = firstParameter(parsedUrl, "type", "mediaType", "media_type")
        ?.let(::normalizeDeepLinkMediaType)
        .orEmpty()
    val type = firstAsType.ifBlank { queryType }
    val rawId = if (firstAsType.isNotBlank()) second else first
    val id = when (provider) {
        "tmdb" -> normalizeTmdbDeepLinkId(rawId)
        else -> normalizeDeepLinkId(rawId).takeIf(String::isNotBlank)
    }.orEmpty()
    return if (type.isBlank() || id.isBlank()) null else AppDeepLink.Meta(type = type, id = id)
}

private fun firstParameter(parsedUrl: Url, vararg keys: String): String? =
    keys.firstNotNullOfOrNull { key ->
        parsedUrl.parameters[key]?.trim()?.takeIf(String::isNotBlank)
    }

private fun normalizeDeepLinkMediaType(value: String): String =
    when (value.trim().lowercase()) {
        "movie", "movies", "film", "films" -> "movie"
        "series", "show", "shows", "tv", "tvshow", "tvshows" -> "series"
        else -> ""
    }

private fun normalizeTmdbDeepLinkId(value: String): String? {
    val numeric = value.trim().removePrefix("tmdb:").trim()
    return numeric.takeIf { it.isNotEmpty() && it.length <= 12 && it.all(Char::isDigit) }
        ?.let { "tmdb:$it" }
}

private fun normalizeDeepLinkId(value: String): String {
    val id = value.trim().removePrefix("imdb:")
    // Bound and charset-check ids from untrusted links before they flow
    // into repository fetches and routes: no control chars, whitespace,
    // or unbounded strings. Addon ids legitimately contain ':' (episode
    // ids), '.', '_', '-', '%' escapes and similar.
    if (id.isEmpty() || id.length > 128) return ""
    if (id.startsWith("tmdb:")) return normalizeTmdbDeepLinkId(id).orEmpty()
    val valid = id.all { ch ->
        ch.isLetterOrDigit() || ch in "._~:%+-"
    }
    return if (valid) id else ""
}

/**
 * Deep-link-triggered installs must not fetch LAN/localhost/private
 * destinations or carry userinfo, even with consent: any web page can
 * fire these schemes and social-engineer the tap. Manual paste in the
 * addons screen stays permissive for self-hosted addons.
 */
private fun addonInstallDeepLink(url: String, scheme: String, host: String): AppDeepLink? {
    if (!looksLikeAddonHost(host)) return null
    val httpsUrl = customSchemeToHttpsUrl(url, scheme) ?: return null
    val authority = httpsUrl.substringAfter("://").substringBefore('/').substringBefore('?')
    if ('@' in authority) return null // userinfo
    val destinationHost = untrustedUrlHost(httpsUrl) ?: return null
    if (isBlockedUntrustedHost(destinationHost)) return null
    return AppDeepLink.AddonInstall(httpsUrl)
}

internal fun normalizeAppUrlSchemeAndHost(url: String): String {
    val schemeEnd = url.indexOf("://")
    if (schemeEnd <= 0) return url
    val authorityEnd = url.indexOfAny(charArrayOf('/', '?', '#'), schemeEnd + 3)
        .let { if (it == -1) url.length else it }
    val authority = url.substring(schemeEnd + 3, authorityEnd)
    val userinfoEnd = authority.lastIndexOf('@')
    val hostPort = if (userinfoEnd >= 0) authority.substring(userinfoEnd + 1) else authority
    val userinfo = if (userinfoEnd >= 0) authority.substring(0, userinfoEnd + 1) else ""
    return url.substring(0, schemeEnd).lowercase() + "://" + userinfo +
        hostPort.lowercase() + url.substring(authorityEnd)
}

private fun looksLikeAddonHost(host: String): Boolean =
    host.contains('.') ||
        host.equals("localhost", ignoreCase = true) ||
        host.any(Char::isDigit)

private fun customSchemeToHttpsUrl(url: String, scheme: String): String? {
    val prefix = "$scheme://"
    val rest = url.trim()
        .takeIf { it.startsWith(prefix, ignoreCase = true) }
        ?.substring(prefix.length)
        ?.takeIf { it.isNotBlank() && !it.startsWith("/") }
        ?: return null
    return "https://$rest"
}
