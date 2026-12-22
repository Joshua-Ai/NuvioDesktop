package com.nuvio.app.features.livetv

import com.nuvio.app.core.storage.AppFileCache
import com.nuvio.app.features.player.PlaybackDrm
import com.nuvio.app.features.player.PlaybackDrmScheme
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val ChannelsCacheFile = "channels.json"
private const val EpgCacheFile = "epg.json"
internal const val LiveTvSportsAddonSettingsFile = "sports_addon_sources.json"

// Pre-profile-scoping locations, deleted by clearAllProfiles().
private val legacyCachePaths = listOf(
    "live_tv/$ChannelsCacheFile",
    "live_tv/$EpgCacheFile",
    "live_tv/$LiveTvSportsAddonSettingsFile",
)

// Desktop cache caps: a huge playlist/guide must not turn into an unbounded
// JSON encode/decode (and resident list) on low-end hardware such as a
// Surface Go. Oversized channel lists simply are not cached (they refetch
// next launch instead of restoring a truncated, signature-matching list);
// EPG keeps the earliest programs per channel, which is what the guide and
// now/next rows read.
private val maxCachedChannels: Int
    get() = if (PerformanceSettingsRepository.isEnabled) 10_000 else 30_000
private val maxCachedEpgPrograms: Int
    get() = if (PerformanceSettingsRepository.isEnabled) 60_000 else 150_000
private val maxCachedEpgProgramsPerChannel: Int
    get() = if (PerformanceSettingsRepository.isEnabled) 64 else 128
// Split budgets, each a fraction of the shared AppFileCache total cap
// (desktop 16MB perf / 64MB normal): channels + EPG together must not be
// able to claim the whole budget and silently evict everything else.
private val maxChannelsPayloadChars: Int
    get() = if (PerformanceSettingsRepository.isEnabled) 4 * 1024 * 1024 else 16 * 1024 * 1024
private val maxEpgPayloadChars: Int
    get() = if (PerformanceSettingsRepository.isEnabled) 8 * 1024 * 1024 else 32 * 1024 * 1024

private val liveTvCacheJson = Json {
    ignoreUnknownKeys = true
}

@Serializable
private data class CachedLiveTvChannel(
    val id: String,
    val name: String,
    val streamUrl: String,
    val logoUrl: String? = null,
    val group: String? = null,
    val playlistId: String? = null,
    val playlistName: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val streamType: String? = null,
    val stalkerCommand: String? = null,
    val epgId: String? = null,
    val drm: CachedPlaybackDrm? = null,
)

@Serializable
private data class CachedPlaybackDrm(
    val scheme: String,
    val clearKeys: Map<String, String> = emptyMap(),
    val licenseUrl: String? = null,
    val licenseHeaders: Map<String, String> = emptyMap(),
)

private fun PlaybackDrm.toCached(): CachedPlaybackDrm = CachedPlaybackDrm(
    scheme = scheme.name,
    clearKeys = clearKeys,
    licenseUrl = licenseUrl,
    licenseHeaders = licenseHeaders,
)

private fun CachedPlaybackDrm.toPlaybackDrm(): PlaybackDrm? {
    val drmScheme = PlaybackDrmScheme.entries.firstOrNull { it.name == scheme } ?: return null
    return PlaybackDrm(
        scheme = drmScheme,
        clearKeys = clearKeys,
        licenseUrl = licenseUrl,
        licenseHeaders = licenseHeaders,
    )
}

@Serializable
private data class CachedLiveTvChannelsPayload(
    val signature: String,
    val savedAtMillis: Long,
    val epgUrls: List<String> = emptyList(),
    val channels: List<CachedLiveTvChannel> = emptyList(),
)

@Serializable
private data class CachedLiveTvProgram(
    val title: String,
    val startMillis: Long,
    val endMillis: Long,
    val description: String? = null,
    val category: String? = null,
)

@Serializable
private data class CachedLiveTvEpgPayload(
    val signature: String,
    val savedAtMillis: Long,
    val programs: Map<String, List<CachedLiveTvProgram>> = emptyMap(),
)

internal class LiveTvCachedChannels(
    val signature: String,
    val savedAtMillis: Long,
    val epgUrls: List<String>,
    val channels: List<LiveTvChannel>,
)

internal class LiveTvCachedEpg(
    val signature: String,
    val savedAtMillis: Long,
    val programs: Map<String, List<LiveTvEpgProgram>>,
)

internal object LiveTvCacheStore {
    fun loadChannels(profileId: Int): LiveTvCachedChannels? = runCatching {
        // Bounded read: an oversized cache file is rejected from its size
        // before/during the read, never loaded whole and checked after.
        val payload = AppFileCache.read(
            liveTvProfileCachePath(profileId, ChannelsCacheFile),
            maxChannelsPayloadChars.toLong(),
        )?.takeIf { it.isNotBlank() && it.length <= maxChannelsPayloadChars } ?: return null
        val decoded = liveTvCacheJson.decodeFromString<CachedLiveTvChannelsPayload>(payload)
        // Written under a larger cap (e.g. performance mode turned on since):
        // refetch rather than restore a list this mode would not have cached.
        if (decoded.channels.size > maxCachedChannels) return null
        val safeDecoded = decoded.channels.filterNot { cached ->
            cached.headers.isNotEmpty() || cached.stalkerCommand != null ||
                cached.drm != null || urlLooksCredentialed(cached.streamUrl)
        }
        if (safeDecoded.size != decoded.channels.size) return null
        LiveTvCachedChannels(
            signature = decoded.signature,
            savedAtMillis = decoded.savedAtMillis,
            epgUrls = decoded.epgUrls.filterNot { urlLooksCredentialed(it) },
            channels = safeDecoded.map { channel ->
                LiveTvChannel(
                    id = channel.id,
                    name = channel.name,
                    streamUrl = channel.streamUrl,
                    // Signed/token-bearing logo URLs must not persist (or
                    // be restored from a legacy cache) in plaintext.
                    logoUrl = channel.logoUrl?.takeUnless { urlLooksCredentialed(it) },
                    group = channel.group,
                    playlistId = channel.playlistId,
                    playlistName = channel.playlistName,
                    headers = channel.headers,
                    streamType = channel.streamType,
                    stalkerCommand = channel.stalkerCommand,
                    epgId = channel.epgId,
                    drm = channel.drm?.toPlaybackDrm(),
                )
            },
        )
    }.getOrNull()

    fun saveChannels(profileId: Int, signature: String, savedAtMillis: Long, epgUrls: List<String>, channels: List<LiveTvChannel>) {
        // Never persist credential-bearing channels: Xtream stream URLs embed
        // username+password, Stalker headers carry MAC + bearer token, DRM
        // entries carry ClearKeys. The cache lives in the OS cache dir, so
        // those channels simply refetch from settings on next launch.
        // All-or-nothing: caching a subset under the full signature would
        // restore a permanently truncated channel list.
        if (channels.any { it.isCredentialBearing() }) return
        // A credentialed logo URL alone should not forfeit the whole cache:
        // drop just the logo field before persisting.
        val safeChannels = channels.map { channel ->
            val logo = channel.logoUrl
            if (logo != null && urlLooksCredentialed(logo)) {
                channel.copy(logoUrl = null)
            } else {
                channel
            }
        }
        val safeEpgUrls = epgUrls.filterNot { urlLooksCredentialed(it) }
        if (safeChannels.size > maxCachedChannels) return
        // Estimate the encoded size first: long URLs/headers/logos can push
        // a within-count list past the payload cap, and encoding it anyway
        // would waste memory on a payload the loader would then reject.
        if (estimatedChannelsPayloadChars(signature, safeEpgUrls, safeChannels) > maxChannelsPayloadChars) return
        runCatching {
            val payload = CachedLiveTvChannelsPayload(
                signature = signature,
                savedAtMillis = savedAtMillis,
                epgUrls = safeEpgUrls,
                channels = safeChannels.map { channel ->
                    CachedLiveTvChannel(
                        id = channel.id,
                        name = channel.name,
                        streamUrl = channel.streamUrl,
                        logoUrl = channel.logoUrl,
                        group = channel.group,
                        playlistId = channel.playlistId,
                        playlistName = channel.playlistName,
                        headers = channel.headers,
                        streamType = channel.streamType,
                        stalkerCommand = channel.stalkerCommand,
                        epgId = channel.epgId,
                        drm = channel.drm?.toCached(),
                    )
                },
            )
            val encoded = liveTvCacheJson.encodeToString(payload)
            if (encoded.length <= maxChannelsPayloadChars) {
                AppFileCache.write(liveTvProfileCachePath(profileId, ChannelsCacheFile), encoded)
            }
        }
    }

    fun loadEpg(profileId: Int): LiveTvCachedEpg? = runCatching {
        val payload = AppFileCache.read(
            liveTvProfileCachePath(profileId, EpgCacheFile),
            maxEpgPayloadChars.toLong(),
        )?.takeIf { it.isNotBlank() && it.length <= maxEpgPayloadChars } ?: return null
        val decoded = liveTvCacheJson.decodeFromString<CachedLiveTvEpgPayload>(payload)
        LiveTvCachedEpg(
            signature = decoded.signature,
            savedAtMillis = decoded.savedAtMillis,
            programs = capEpgProgramsFairly(
                decoded.programs.mapValues { (_, programs) ->
                    programs.map { program ->
                        LiveTvEpgProgram(
                            title = program.title.take(LiveTvLimits.maxEpgTitleChars),
                            startMillis = program.startMillis,
                            endMillis = program.endMillis,
                            description = program.description?.take(LiveTvLimits.maxEpgDescriptionChars),
                            category = program.category?.take(LiveTvLimits.maxEpgCategoryChars),
                        )
                    }
                },
                maxCachedEpgProgramsPerChannel,
                maxCachedEpgPrograms,
            ),
        )
    }.getOrNull()

    fun saveEpg(profileId: Int, signature: String, savedAtMillis: Long, programs: Map<String, List<LiveTvEpgProgram>>) {
        runCatching {
            // Fair cap first; if long descriptions still push the payload
            // past the cache cap, halve the program budget and retry
            // instead of silently not caching (which refetched every
            // launch). Every channel keeps its earliest programs longest.
            var budget = maxCachedEpgPrograms
            var cappedPrograms = capEpgProgramsFairly(programs, maxCachedEpgProgramsPerChannel, budget)
            while (budget > 0 && estimatedEpgPayloadChars(signature, cappedPrograms) > maxEpgPayloadChars) {
                budget /= 2
                cappedPrograms = capEpgProgramsFairly(programs, maxCachedEpgProgramsPerChannel, budget)
            }
            // write() can still fail when the shared cache is full of
            // other data: halve the programme budget and retry instead of
            // discarding the result and refetching every launch.
            while (cappedPrograms.isNotEmpty()) {
                val payload = CachedLiveTvEpgPayload(
                    signature = signature,
                    savedAtMillis = savedAtMillis,
                    programs = cappedPrograms.mapValues { (_, list) ->
                        list.map { program ->
                            CachedLiveTvProgram(
                                title = program.title,
                                startMillis = program.startMillis,
                                endMillis = program.endMillis,
                                description = program.description,
                                category = program.category,
                            )
                        }
                    },
                )
                val encoded = liveTvCacheJson.encodeToString(payload)
                if (encoded.length <= maxEpgPayloadChars &&
                    AppFileCache.write(liveTvProfileCachePath(profileId, EpgCacheFile), encoded)
                ) {
                    break
                }
                if (budget <= 1) break
                budget /= 2
                cappedPrograms = capEpgProgramsFairly(programs, maxCachedEpgProgramsPerChannel, budget)
            }
        }
    }

    /**
     * Deletes every profile's Live TV cache files (channels, guide,
     * sports-addon choices) plus the pre-scoping unscoped files. Called
     * from [LiveTvRepository.clearLocalState] on account wipe.
     */
    fun clearAllProfiles(profileIds: IntRange) {
        profileIds.forEach { profileId ->
            AppFileCache.delete(liveTvProfileCachePath(profileId, ChannelsCacheFile))
            AppFileCache.delete(liveTvProfileCachePath(profileId, EpgCacheFile))
            AppFileCache.delete(liveTvProfileCachePath(profileId, LiveTvSportsAddonSettingsFile))
        }
        legacyCachePaths.forEach { AppFileCache.delete(it) }
    }
}

/**
 * Caps retained programs round-robin by position (earliest first, as lists
 * are time-sorted) so every channel keeps now/next and near-term programs
 * before any channel keeps far-future ones. Map-order truncation instead
 * gave early channels a full guide and later channels nothing.
 */
private fun capEpgProgramsFairly(
    programs: Map<String, List<LiveTvEpgProgram>>,
    maxPerChannel: Int,
    maxTotal: Int,
): Map<String, List<LiveTvEpgProgram>> {
    if (maxTotal <= 0 || maxPerChannel <= 0) return emptyMap()
    val kept = LinkedHashMap<String, MutableList<LiveTvEpgProgram>>()
    var remaining = maxTotal
    var position = 0
    while (remaining > 0 && position < maxPerChannel) {
        var addedAtPosition = false
        for ((channelId, list) in programs) {
            if (remaining <= 0) break
            val program = list.getOrNull(position) ?: continue
            kept.getOrPut(channelId) { mutableListOf() } += program
            remaining--
            addedAtPosition = true
        }
        if (!addedAtPosition) break
        position++
    }
    return kept
}

/** JSON-escaped length estimate: quotes/backslashes/control chars expand,
 * non-ASCII expands in UTF-8 bytes; plain length underestimates both. */
private val String.jsonEscapedLength: Int
    get() = length + count { it == '"' || it == '\\' || it < ' ' || it.code > 127 }

private fun estimatedChannelsPayloadChars(
    signature: String,
    epgUrls: List<String>,
    channels: List<LiveTvChannel>,
): Long {
    var total = 128L + signature.length + epgUrls.sumOf { it.jsonEscapedLength + 4L }
    for (channel in channels) {
        total += 160L + channel.id.jsonEscapedLength + channel.name.jsonEscapedLength + channel.streamUrl.jsonEscapedLength +
            (channel.logoUrl?.length ?: 0) + (channel.group?.length ?: 0) +
            (channel.playlistId?.length ?: 0) + (channel.playlistName?.length ?: 0) +
            (channel.streamType?.length ?: 0) + (channel.stalkerCommand?.length ?: 0) +
            (channel.epgId?.length ?: 0) +
            channel.headers.entries.sumOf { (key, value) -> key.jsonEscapedLength + value.jsonEscapedLength + 6L } +
            (channel.drm?.let { drm ->
                64L + (drm.licenseUrl?.length ?: 0) +
                    drm.clearKeys.entries.sumOf { (kid, key) -> kid.jsonEscapedLength + key.jsonEscapedLength + 6L } +
                    drm.licenseHeaders.entries.sumOf { (key, value) -> key.jsonEscapedLength + value.jsonEscapedLength + 6L }
            } ?: 0L)
        if (total > Int.MAX_VALUE) return total
    }
    return total
}

private fun estimatedEpgPayloadChars(
    signature: String,
    programs: Map<String, List<LiveTvEpgProgram>>,
): Long {
    var total = 128L + signature.length
    for ((channelId, list) in programs) {
        total += channelId.jsonEscapedLength + 8L
        for (program in list) {
            total += 96L + program.title.jsonEscapedLength +
                (program.description?.length ?: 0) + (program.category?.length ?: 0)
            if (total > Int.MAX_VALUE) return total
        }
    }
    return total
}

/**
 * Bumped when the channel list is read differently, so lists saved by an older version are
 * loaded again (3: VLC's user agent by default, Xtream panel links in the account's format).
 */
private const val ChannelsCacheFormat = 4

internal fun liveTvChannelSourceSignature(state: LiveTvUiState): String = buildString {
    append("v").append(ChannelsCacheFormat).append(';')
    state.playlists.filter { it.isEnabled }.forEach { playlist ->
        append(playlist.id).append('|').append(playlist.type.name).append('|')
        append(playlist.source.length).append(':').append(playlist.source.hashCode()).append(';')
    }
    val xtream = state.xtreamSettings
    if (xtream.isConfigured && xtream.isEnabled) {
        append("x|").append(xtream.serverUrl).append('|').append(xtream.username).append('|')
        append(xtream.password.hashCode()).append(';')
    }
    val stalker = state.stalkerSettings
    if (stalker.isConfigured && stalker.isEnabled) {
        append("s|").append(stalker.portalUrl).append('|').append(stalker.macAddress).append('|')
        append(stalker.username).append(';')
    }
}.let { raw -> "${raw.length}:${raw.hashCode()}" }

private fun LiveTvChannel.isCredentialBearing(): Boolean =
    headers.isNotEmpty() || stalkerCommand != null || drm != null ||
        urlLooksCredentialed(streamUrl)

private val sensitiveQueryKeys = setOf(
    "password", "pass", "pwd", "token", "auth", "api_key", "apikey", "key",
    "session", "sig", "signature", "username", "user",
)

/** Userinfo, sensitive query params, or Xtream-style /live/<user>/<pass>/<id> paths. */
internal fun urlLooksCredentialed(url: String): Boolean {
    val authority = url.substringAfter("://", "")
        .substringBefore('/').substringBefore('?').substringBefore('#')
    if (authority.contains('@')) return true
    val query = url.substringAfter('?', "").substringBefore('#')
    if (query.isNotEmpty() && query.split('&').any { pair ->
            pair.substringBefore('=').lowercase() in sensitiveQueryKeys
        }
    ) return true
    val path = url.substringAfter("://", url)
        .substringAfter('/', "").substringBefore('?').substringBefore('#')
    val segments = path.split('/').filter { it.isNotEmpty() }
    return segments.size >= 4 && segments.first().lowercase() in setOf("live", "movie", "series")
}
