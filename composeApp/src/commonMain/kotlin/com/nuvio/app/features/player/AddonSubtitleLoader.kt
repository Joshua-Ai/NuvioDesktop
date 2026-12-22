package com.nuvio.app.features.player

import com.nuvio.app.core.concurrent.PlaybackConcurrencyLimiter
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.core.network.isBlockedUntrustedHost
import com.nuvio.app.core.network.untrustedUrlHost
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.AddonResource
import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.addons.encodeAddonPathSegment
import com.nuvio.app.features.addons.fetchAddonResponseText
import com.nuvio.app.features.servers.ServerItemRef
import com.nuvio.app.features.streams.StreamBehaviorHints
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_addon_subtitle_display_format
import org.jetbrains.compose.resources.getString

@Serializable
data class SubtitleAddonRequest(
    val url: String,
    val addonId: String,
    val addonName: String,
)

data class SubtitleRequestExtras(
    val filename: String? = null,
    val videoSize: Long? = null,
    val videoHash: String? = null,
) {
    fun toPathSegment(): String? = buildList {
        videoHash?.trim()?.takeIf(String::isNotBlank)?.let { hash ->
            add("videoHash=${hash.encodeAddonPathSegment()}")
        }
        videoSize?.takeIf { it > 0L }?.let { size ->
            add("videoSize=$size")
        }
        filename?.trim()?.takeIf(String::isNotBlank)?.let { name ->
            add("filename=${name.encodeAddonPathSegment()}")
        }
    }.joinToString(separator = "&").ifBlank { null }

    companion object {
        fun from(hints: StreamBehaviorHints): SubtitleRequestExtras? =
            SubtitleRequestExtras(
                filename = hints.filename,
                videoSize = hints.videoSize,
                videoHash = hints.videoHash,
            ).takeIf { it.toPathSegment() != null }

        /**
         * Creates extras from stream behavior hints with a filename fallback
         * derived from the playback URL (same pattern as NuvioTV's
         * `streamFilenameFromUrl`).
         */
        fun from(hints: StreamBehaviorHints, sourceUrl: String?): SubtitleRequestExtras? {
            val filename = hints.filename ?: sourceUrl?.let(::sourceFilenameFromUrl)
            return SubtitleRequestExtras(
                filename = filename,
                videoSize = hints.videoSize,
                videoHash = hints.videoHash,
            ).takeIf { it.toPathSegment() != null }
        }
    }
}

internal fun buildSubtitleRequestUrl(
    manifestUrl: String,
    type: String,
    videoId: String,
    extras: SubtitleRequestExtras? = null,
): String = buildAddonResourceUrl(
    manifestUrl = manifestUrl,
    resource = "subtitles",
    type = canonicalSubtitleType(type),
    id = videoId,
    extraPathSegment = extras?.toPathSegment(),
)

internal fun addonSubtitleRequests(
    type: String,
    videoId: String,
    extras: SubtitleRequestExtras? = null,
): List<SubtitleAddonRequest> {
    if (ServerItemRef.isServerId(videoId)) return emptyList()
    val requestType = canonicalSubtitleType(type)
    return AddonRepository.uiState.value.addons.enabledAddons().mapNotNull { addon ->
        val manifest = addon.manifest ?: return@mapNotNull null
        if (manifest.resources.none { resource ->
                (resource.name.equals("subtitles", true) || resource.name.equals("subtitle", true)) &&
                    resource.supportsSubtitleType(requestType, videoId)
            }) return@mapNotNull null
        SubtitleAddonRequest(
            url = buildSubtitleRequestUrl(manifest.transportUrl, requestType, videoId, extras),
            addonId = manifest.id,
            addonName = addon.displayTitle,
        )
    }
}

private const val MAX_ADDON_SUBTITLES_PER_ADDON = 200
private const val MAX_ADDON_SUBTITLE_URL_CHARS = 4096
private const val MAX_CONCURRENT_SUBTITLE_REQUESTS = 4
private const val MAX_CONCURRENT_SUBTITLE_REQUESTS_PLAYBACK = 3
private const val MAX_CONCURRENT_SUBTITLE_REQUESTS_PERF = 2

/**
 * Subtitle fan-out cap (C12): each response is materialised + parsed, so
 * concurrency is transient memory/CPU beside the decoder. Halved in
 * performance mode, tightened during any playback, full width only when
 * fetching outside the player (offline preparation).
 */
internal fun subtitleFanOutCap(playbackActive: Boolean, performanceMode: Boolean): Int = when {
    performanceMode -> MAX_CONCURRENT_SUBTITLE_REQUESTS_PERF
    playbackActive -> MAX_CONCURRENT_SUBTITLE_REQUESTS_PLAYBACK
    else -> MAX_CONCURRENT_SUBTITLE_REQUESTS
}

/**
 * Outcome of an addon subtitle fan-out. [failedRequests] distinguishes
 * "addon errored/timed out" from "addon legitimately has no subtitles",
 * which callers that persist a completeness flag (offline subtitle
 * preparation) need: treating a discovery failure as "none exist"
 * marked the manifest complete and was never retried.
 */
internal data class AddonSubtitleLoadResult(
    val subtitles: List<AddonSubtitle>,
    val failedRequests: Int,
)

internal suspend fun loadAddonSubtitles(
    requests: List<SubtitleAddonRequest>,
    // Suspending so callers can serialise the concurrent per-addon callbacks.
    onLoaded: suspend (SubtitleAddonRequest, List<AddonSubtitle>) -> Unit = { _, _ -> },
): List<AddonSubtitle> = loadAddonSubtitlesResult(requests, onLoaded).subtitles

internal suspend fun loadAddonSubtitlesResult(
    requests: List<SubtitleAddonRequest>,
    onLoaded: suspend (SubtitleAddonRequest, List<AddonSubtitle>) -> Unit = { _, _ -> },
): AddonSubtitleLoadResult = supervisorScope {
    // Dynamic limiter, not a fixed semaphore: the cap is re-read while
    // requests queue, so entering playback (or toggling performance mode)
    // mid-fan-out tightens admission instead of grandfathering it.
    val gate = PlaybackConcurrencyLimiter {
        subtitleFanOutCap(
            playbackActive = PlaybackWorkGate.isPlaybackActive,
            performanceMode = PlaybackWorkGate.isPerformanceMode,
        )
    }
    val perRequest = requests.map { request ->
        async {
            gate.withPermit {
                var failed = false
                val subtitles = try {
                    withTimeoutOrNull(10_000L) {
                        parseAddonSubtitles(fetchAddonResponseText(request.url), request)
                    } ?: run {
                        failed = true
                        emptyList()
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    failed = true
                    emptyList()
                }
                currentCoroutineContext().ensureActive()
                onLoaded(request, subtitles)
                subtitles to failed
            }
        }
    }.awaitAll()
    AddonSubtitleLoadResult(
        // The same track offered by several addons is one choice, not
        // several identical rows (and one download, not N).
        subtitles = perRequest.flatMap { it.first }
            .distinctBy { it.url to it.language },
        failedRequests = perRequest.count { it.second },
    )
}

private suspend fun parseAddonSubtitles(response: String, request: SubtitleAddonRequest): List<AddonSubtitle> {
    val subtitles = Json.parseToJsonElement(response).jsonObject["subtitles"]?.jsonArray.orEmpty()
    return subtitles.take(MAX_ADDON_SUBTITLES_PER_ADDON).mapIndexedNotNull { index, element ->
        val obj = element as? JsonObject ?: return@mapIndexedNotNull null
        val url = obj.stringValue("url")?.takeIf { isAllowedAddonSubtitleUrl(it, request.url) }
            ?: return@mapIndexedNotNull null
        val language = listOf("lang", "language", "languageCode", "locale", "label")
            .firstNotNullOfOrNull(obj::stringValue) ?: "unknown"
        val addonProvidedId = obj.stringValue("id")
        AddonSubtitle(
            id = addonProvidedId ?: "${request.addonId}_$index",
            url = url,
            language = normalizeLanguageCode(language) ?: language,
            display = getString(
                Res.string.player_addon_subtitle_display_format,
                getLanguageLabelForCode(language),
                request.addonName,
            ),
            addonName = request.addonName,
            label = addonProvidedId?.takeIf { it != language && it != url },
            title = obj.stringValue("label"),
        )
    }
}

private fun canonicalSubtitleType(type: String): String =
    if (type.equals("tv", ignoreCase = true)) "series" else type.lowercase()

private fun AddonResource.supportsSubtitleType(type: String, videoId: String): Boolean {
    val canonical = canonicalSubtitleType(type)
    val typeMatches = types.isEmpty() || types.any { canonicalSubtitleType(it).equals(canonical, ignoreCase = true) }
    return typeMatches && (idPrefixes.isEmpty() || idPrefixes.any { videoId.startsWith(it) })
}

private fun JsonObject.stringValue(name: String): String? =
    this[name]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }

/**
 * Subtitle URLs come from addon responses and are handed to mpv `sub-add`,
 * so only http(s) may reach the player: `file:`/exotic schemes and
 * private/LAN hosts are rejected, except the addon origin itself (a
 * user-installed LAN/localhost addon may serve its own subtitles).
 */
private fun isAllowedAddonSubtitleUrl(url: String, requestUrl: String): Boolean {
    if (url.length > MAX_ADDON_SUBTITLE_URL_CHARS) return false
    val scheme = url.substringBefore("://", missingDelimiterValue = "").lowercase()
    if (scheme != "http" && scheme != "https") return false
    val host = untrustedUrlHost(url) ?: return false
    if (!isBlockedUntrustedHost(host)) return true
    return host == untrustedUrlHost(requestUrl)
}
