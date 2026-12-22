package com.nuvio.app.features.livetv

import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.settings.PerformanceSettingsRepository

/**
 * Resource caps for Live TV, sized so they are invisible in normal use and
 * only bite on pathological playlists/guides. Performance mode (e.g. a
 * Surface Go 2) gets stricter caps and serialized fetches: the same screens
 * and channels, just less resident memory and fewer parallel downloads
 * competing for a weak CPU. Nothing here changes what is shown for
 * playlists/guides under the caps.
 */
internal object LiveTvLimits {
    val isPerformanceMode: Boolean
        get() = runCatching { PerformanceSettingsRepository.isEnabled }.getOrDefault(false)

    /** Max bytes accepted for one M3U playlist / portal channel list. */
    val playlistMaxBytes: Int
        get() = if (isPerformanceMode) 24 * 1024 * 1024 else 64 * 1024 * 1024

    /** Channels kept from one playlist/provider parse. */
    val maxChannelsPerSource: Int
        get() = if (isPerformanceMode) 20_000 else 60_000

    /** Channels kept after merging every source. */
    val maxChannelsTotal: Int
        get() = if (isPerformanceMode) 25_000 else 80_000

    /** Playlist/provider fetches in flight at once during a refresh. */
    val playlistFetchConcurrency: Int
        get() = if (isPerformanceMode) 1 else 3

    /** Max bytes downloaded for one EPG guide (compressed size for .gz). */
    val epgDownloadMaxBytes: Int
        get() = if (isPerformanceMode) 16 * 1024 * 1024 else 32 * 1024 * 1024

    /** Max decompressed XML bytes accepted for one EPG guide. */
    val epgXmlMaxBytes: Int
        get() = if (isPerformanceMode) 40 * 1024 * 1024 else 96 * 1024 * 1024

    /** EPG guides fetched/parsed at once; serialized in performance mode. */
    val epgGuideConcurrency: Int
        get() = if (isPerformanceMode) 1 else 2

    /** Programs retained per channel in memory (the guide window is ~51h). */
    val maxEpgProgramsPerChannel: Int
        get() = if (isPerformanceMode) 96 else 192

    /** Programs retained in total, per guide and after channel matching. */
    val maxEpgProgramsTotal: Int
        get() = if (isPerformanceMode) 60_000 else 150_000

    /**
     * Guides loaded in one refresh. Auto-detection can otherwise yield a
     * guide per playlist plus portal guides, each retaining up to
     * [maxEpgProgramsTotal] programs before matching; extra guides beyond
     * this are skipped (user sources are requested first).
     */
    val maxEpgGuides: Int
        get() = if (isPerformanceMode) 6 else 12

    /** Retained programme text caps: a guide may carry multi-KB synopses. */
    val maxEpgTitleChars: Int get() = 256
    val maxEpgDescriptionChars: Int
        get() = if (isPerformanceMode) 512 else 1024
    val maxEpgCategoryChars: Int get() = 128

    /** Max bytes accepted for one sports scoreboard / addon catalog payload. */
    val sportsPayloadMaxBytes: Int
        get() = if (isPerformanceMode) 4 * 1024 * 1024 else 8 * 1024 * 1024

    /** Playlists kept at once; each enabled one is fetched on refresh. */
    val maxPlaylists: Int
        get() = if (isPerformanceMode) 20 else 50

    /** EPG sources kept at once (guides per refresh are capped separately). */
    val maxEpgSources: Int
        get() = if (isPerformanceMode) 20 else 50

    /** A playlist/EPG URL longer than this is not a URL, it is a payload. */
    val maxSourceUrlChars: Int get() = 8_192

    /**
     * Aggregate bytes of local playlist sources resident in state + the
     * settings blob. One local playlist may use [playlistMaxBytes]; many
     * of them may not each do so.
     */
    val maxLocalPlaylistsAggregateBytes: Int
        get() = playlistMaxBytes * if (isPerformanceMode) 2 else 4

    /** Sports league fetches in flight at once. */
    val sportsFetchConcurrency: Int
        get() = if (isPerformanceMode) 2 else 4
}

/**
 * Cache files under `live_tv/` are scoped to the active profile, matching
 * the profile-scoped [LiveTvStorage] keys: one profile's channels, guide
 * and sports-addon choices are never read back under another profile.
 * (Files written before scoping, directly under `live_tv/`, are orphaned
 * and simply refetched/recreated once.)
 */
internal fun liveTvProfileCachePath(fileName: String): String =
    "live_tv/profile_${ProfileRepository.activeProfileId}/$fileName"

internal fun liveTvProfileCachePath(profileId: Int, fileName: String): String =
    "live_tv/profile_$profileId/$fileName"

/**
 * Text GET with a hard response-size cap enforced while reading (desktop/
 * Android stream at most [maxBytes] + 1 bytes; iOS truncates after receipt,
 * which still bounds what is retained/parsed). Throws instead of returning
 * a silently truncated payload. Binary payloads must not use this or the
 * generic raw helper on desktop (body is charset-decoded there); EPG uses
 * [liveTvFetchEpgXml].
 */
internal suspend fun liveTvHttpGetTextBounded(
    url: String,
    headers: Map<String, String>,
    maxBytes: Int,
): String {
    val response = httpRequestRaw(
        method = "GET",
        url = url,
        headers = headers,
        body = "",
        maxResponseBodyBytes = maxBytes + 1,
    )
    require(response.status in 200..299) { "Request failed with HTTP ${response.status}" }
    // The reader already stopped at maxBytes + 1 wire bytes; the suffix is
    // its truncation marker. (bodyBytes is not compared here: on desktop it
    // is the decoded text re-encoded, which can grow past the wire size.)
    require(!response.body.endsWith(LiveTvTruncationSuffix) && response.body.length <= maxBytes) {
        "Response larger than $maxBytes bytes"
    }
    return response.body
}

// Appended by the platform raw-HTTP readers when a body was cut at the cap.
private const val LiveTvTruncationSuffix = "\n...[truncated]"
