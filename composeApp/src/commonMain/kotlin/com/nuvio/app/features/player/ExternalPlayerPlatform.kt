package com.nuvio.app.features.player

import com.nuvio.app.features.watchprogress.WatchProgressPlaybackSession

data class ExternalPlayerApp(
    val id: String,
    val name: String,
    val supportedHeaders: Set<String>? = null,
    // mpv/IINA can receive arbitrary headers (--http-header-fields-append),
    // so Authorization/Cookie/X-* streams are not a capability cliff there.
    val supportsArbitraryHeaders: Boolean = false,
) {
    val supportsPlaybackOptions: Boolean get() =
        supportsArbitraryHeaders || supportedHeaders?.isNotEmpty() != false

    internal fun acceptsHeaders(headers: Map<String, String>?): Boolean {
        if (headers.isNullOrEmpty()) return true
        if (supportedHeaders == null && !supportsArbitraryHeaders) return true
        // Validate the headers as given (trimmed, as sanitizePlaybackHeaders
        // would forward them), not the sanitized subset: sanitizing first
        // silently dropped unsafe headers, so a stream whose required
        // Authorization/Cookie could not be forwarded safely was handed
        // off without it instead of being refused. A header this player
        // cannot send exactly means no handoff.
        return headers.all { (rawKey, rawValue) ->
            val key = rawKey.trim()
            val value = rawValue.trim()
            // Nothing to forward: blank entries carry no requirement.
            // Range is the player's own to issue when it seeks, so a
            // source Range is dropped rather than forwarded or refused.
            if (key.isEmpty() || value.isEmpty() || key.equals("range", ignoreCase = true)) {
                return@all true
            }
            // RFC 7230 token name, control-free value, and no hop-by-hop /
            // framing headers: forwarding Host/Content-Length/Connection
            // would corrupt the request the player makes rather than
            // authenticate it, and dropping a required Host would send
            // the player to the wrong virtual host.
            if (!isSafePlaybackHeader(key, value)) return@all false
            val nameOk = supportsArbitraryHeaders ||
                key.lowercase() in supportedHeaders.orEmpty()
            // Comma would split the value into a second header field in
            // mpv's list syntax; control chars are header injection.
            // User-Agent/Referer go through dedicated options, not the
            // header-fields list, so commas stay legal there.
            nameOk &&
                (',' !in value || key.lowercase() in setOf("user-agent", "referer", "referrer"))
        }
    }
}

data class SubtitleInput(
    val url: String,
    val name: String,
    val lang: String,
)

data class ExternalPlayerPlaybackRequest(
    val sourceUrl: String,
    val title: String,
    val streamTitle: String? = null,
    val sourceHeaders: Map<String, String> = emptyMap(),
    val resumePositionMs: Long = 0L,
    val subtitles: List<SubtitleInput>? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    // JSON array of episode/movie skip segments, passed to players that support segment skipping.
    val skipSegmentsJson: String? = null,
    val durationMs: Long? = null,
    val playbackSession: WatchProgressPlaybackSession? = null,
    // The source is the torrent engine's local URL: keep the engine alive
    // (ExternalPlayerTorrentKeepAlive) until the external player exits.
    val keepTorrentEngineAlive: Boolean = false,
) {
    /**
     * Builds a display title for external players.
     * For series: "Show Name - S02E05" or "Show Name - S02E05 - Episode Title"
     * For movies: just the content name (title).
     */
    fun buildPlayerTitle(includeEpisodeTitle: Boolean = false): String {
        if (season == null || episode == null) return title
        val seasonEp = "S${season.toString().padStart(2, '0')}E${episode.toString().padStart(2, '0')}"
        return if (includeEpisodeTitle && !episodeTitle.isNullOrBlank()) {
            "$title - $seasonEp - $episodeTitle"
        } else {
            "$title - $seasonEp"
        }
    }
}

enum class ExternalPlayerOpenResult {
    Opened,
    NotConfigured,
    NoPlayerAvailable,
    Failed,
}

sealed interface ExternalPlayerIntentResult {
    data class Success(val intent: Any) : ExternalPlayerIntentResult
    data object NotConfigured : ExternalPlayerIntentResult
    data object Failed : ExternalPlayerIntentResult
}

internal expect object ExternalPlayerPlatform {
    fun defaultPlayerId(): String?
    fun availablePlayers(refresh: Boolean = false): List<ExternalPlayerApp>
    fun chooseCustomPlayer(title: String): ExternalPlayerApp?
    fun open(
        request: ExternalPlayerPlaybackRequest,
        playerId: String?,
    ): ExternalPlayerOpenResult
    fun buildIntent(
        request: ExternalPlayerPlaybackRequest,
        playerId: String?,
    ): ExternalPlayerIntentResult
}
