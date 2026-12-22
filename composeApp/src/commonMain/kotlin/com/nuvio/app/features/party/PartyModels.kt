package com.nuvio.app.features.party

import com.nuvio.app.core.network.isBlockedUntrustedHost
import com.nuvio.app.features.streams.StreamBadge
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamProxyHeaders
import com.nuvio.app.features.streams.toStreamClearKeys
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class PartySource(
    @SerialName("info_hash") val infoHash: String? = null,
    @SerialName("file_idx") val fileIdx: Int? = null,
    val filename: String? = null,
    @SerialName("video_size") val videoSize: Long? = null,
    @SerialName("binge_group") val bingeGroup: String? = null,
    @SerialName("addon_id") val addonId: String? = null,
    val name: String? = null,
)

@Serializable
data class PartyMedia(
    val type: String,
    @SerialName("meta_id") val metaId: String,
    @SerialName("meta_type") val metaType: String,
    @SerialName("video_id") val videoId: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val title: String = "",
    @SerialName("episode_title") val episodeTitle: String? = null,
    val description: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val source: PartySource? = null,
) {
    val key: String
        get() = partyMediaKey(metaType, metaId, season, episode)
}

@Serializable
data class PartyStream(
    @SerialName("media_key") val mediaKey: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    @SerialName("response_headers") val responseHeaders: Map<String, String> = emptyMap(),
    val name: String? = null,
    val description: String? = null,
    @SerialName("addon_name") val addonName: String = "",
    @SerialName("addon_id") val addonId: String = "",
    @SerialName("addon_logo") val addonLogo: String? = null,
    val filename: String? = null,
    @SerialName("video_size") val videoSize: Long? = null,
    @SerialName("binge_group") val bingeGroup: String? = null,
    @SerialName("stream_type") val streamType: String? = null,
    val badges: List<StreamBadge> = emptyList(),
    // Guests need the host's ClearKey pairs to play the same stream.
    @SerialName("clear_keys") val clearKeys: String? = null,
) {
    fun toStreamItem(): StreamItem = StreamItem(
        name = name,
        description = description,
        url = url,
        addonName = addonName,
        addonId = addonId,
        addonLogo = addonLogo,
        streamType = streamType,
        behaviorHints = StreamBehaviorHints(
            bingeGroup = bingeGroup,
            videoSize = videoSize,
            filename = filename,
            proxyHeaders = StreamProxyHeaders(request = headers, response = responseHeaders),
            clearKeys = clearKeys?.let(::JsonPrimitive).toStreamClearKeys(),
        ),
        badges = badges,
    )
}

/**
 * A shared stream is fetched by every guest's player, so only public
 * http(s) hosts may be shared: no userinfo (which disguises the real
 * host), no localhost/mDNS names, and no private, loopback, link-local,
 * CGNAT, multicast or reserved IP literals. This is checked both when
 * the host offers a stream and when a guest receives one, so a forged
 * broadcast cannot point a guest at LAN services.
 */
internal fun isShareableStreamUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (trimmed != url || trimmed.any { it.isWhitespace() || it.isISOControl() }) return false
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd <= 0) return false
    val scheme = trimmed.substring(0, schemeEnd).lowercase()
    if (scheme != "http" && scheme != "https") return false
    val authority = trimmed.substring(schemeEnd + 3)
        .substringBefore('/').substringBefore('?').substringBefore('#')
    if (authority.isEmpty() || '@' in authority) return false

    val host: String
    if (authority.startsWith("[")) {
        val close = authority.indexOf(']')
        if (close <= 1) return false
        host = authority.substring(1, close)
        if ('%' in host) return false // no zone ids
        val rest = authority.substring(close + 1)
        if (rest.isNotEmpty() && !rest.isValidPortSuffix()) return false
        // Host classification is shared with PrivateHostGuard: its expanded
        // IPv6 parsing catches non-canonical mapped/compatible forms
        // (0::ffff:127.0.0.1, ::7f00:1, 0064:ff9b::...) that string-prefix
        // checks here used to miss.
        return !isBlockedUntrustedHost(host.lowercase())
    }
    val hostAndPort = authority.split(':')
    if (hostAndPort.size > 2) return false
    if (hostAndPort.size == 2 && !(":" + hostAndPort[1]).isValidPortSuffix()) return false
    host = hostAndPort[0].lowercase().removeSuffix(".")
    if (host.isEmpty()) return false
    val labels = host.split('.')
    if (labels.any { label ->
            label.length !in 1..63 || label.startsWith("-") || label.endsWith("-") ||
                !label.all { it.isLetterOrDigit() || it == '-' }
        }
    ) {
        return false
    }
    // PrivateHostGuard blocks localhost/LAN suffixes, single-label names,
    // private/reserved literals and non-canonical numeric forms (127.1,
    // 0x7f000001, octal) that parsers still resolve locally.
    return !isBlockedUntrustedHost(host)
}

private fun String.isValidPortSuffix(): Boolean {
    if (!startsWith(":") || length == 1) return false
    val port = drop(1).toIntOrNull() ?: return false
    return port in 1..65535
}

/** Inbound caps: a forged/oversized broadcast must not re-serialize into every controls push. */
internal const val PARTY_MAX_MEMBERS_CAP = 32
internal const val PARTY_NAME_MAX = 40
internal const val PARTY_AVATAR_URL_MAX = 512

/** Truncate by code points so a surrogate pair is never split. */
internal fun String.takeCodePoints(max: Int): String {
    if (length <= max) return this
    var count = 0
    var index = 0
    while (index < length && count < max) {
        index += if (this[index].isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate()) 2 else 1
        count++
    }
    return substring(0, index)
}

private val PARTY_COLOR_PATTERN = Regex("^#[0-9A-Fa-f]{6}$")

/** Only a plain #RRGGBB colour may reach Compose/CSS avatar rendering. */
internal fun String?.cappedAvatarColor(): String? = this?.takeIf { PARTY_COLOR_PATTERN.matches(it) }

internal fun PartyMember.capped(): PartyMember = copy(
    id = id.take(128),
    displayName = displayName.takeCodePoints(PARTY_NAME_MAX),
    avatarUrl = avatarUrl?.takeIf { it.length <= PARTY_AVATAR_URL_MAX },
    avatarColor = avatarColor.cappedAvatarColor(),
)

internal fun List<PartyMember>.cappedPartyMembers(): List<PartyMember> =
    take(PARTY_MAX_MEMBERS_CAP).map { it.capped() }

/** True for Live TV media, which must never sync/launch through a party. */
internal val PartyMedia.isLive: Boolean
    get() = type.equals("live", ignoreCase = true) || metaType.equals("live", ignoreCase = true)

private fun String?.cappedUrl(): String? = this?.takeIf { it.length <= 2048 }

/** Inbound media is server/host-asserted; bound every string it carries. */
internal fun PartyMedia.capped(): PartyMedia = copy(
    type = type.take(32),
    metaId = metaId.take(256),
    metaType = metaType.take(32),
    videoId = videoId?.take(512),
    title = title.takeCodePoints(200),
    episodeTitle = episodeTitle?.takeCodePoints(200),
    description = description?.takeCodePoints(2000),
    poster = poster.cappedUrl(),
    background = background.cappedUrl(),
    logo = logo.cappedUrl(),
    source = source?.copy(
        infoHash = source.infoHash?.take(128),
        filename = source.filename?.take(512),
        videoSize = source.videoSize?.coerceAtLeast(0L),
        bingeGroup = source.bingeGroup?.take(256),
        addonId = source.addonId?.take(256),
        name = source.name?.takeCodePoints(200),
    ),
)

internal fun PartyPreview.capped(): PartyPreview = copy(
    media = media?.capped(),
    host = host?.capped(),
    members = members.coerceIn(0, PARTY_MAX_MEMBERS_CAP),
    maxMembers = maxMembers.coerceIn(0, PARTY_MAX_MEMBERS_CAP),
    error = error?.take(64),
)

private fun Map<String, String>.cappedHeaders(): Map<String, String> =
    entries.take(32).associate { (k, v) -> k.take(128) to v.take(2048) }

/** Guest-side bound on a host-asserted shared stream (party-final2 C7). */
internal fun PartyStream.capped(): PartyStream = copy(
    mediaKey = mediaKey.take(256),
    // Oversized URLs are rejected by the caller, never truncated into a broken one.
    url = url,
    headers = headers.cappedHeaders(),
    responseHeaders = responseHeaders.cappedHeaders(),
    name = name?.takeCodePoints(200),
    description = description?.takeCodePoints(2000),
    addonName = addonName.takeCodePoints(100),
    addonId = addonId.take(256),
    addonLogo = addonLogo.cappedUrl(),
    filename = filename?.take(512),
    videoSize = videoSize?.coerceAtLeast(0L),
    bingeGroup = bingeGroup?.take(256),
    streamType = streamType?.take(64),
    badges = badges.take(16).map {
        it.copy(
            name = it.name.takeCodePoints(64),
            imageURL = it.imageURL.take(2048),
            tagColor = it.tagColor.take(32),
            tagStyle = it.tagStyle.take(32),
            textColor = it.textColor.take(32),
            borderColor = it.borderColor.take(32),
        )
    },
    clearKeys = clearKeys?.takeIf { it.length <= 4096 },
)

internal fun PartyPresence.capped(): PartyPresence = copy(
    memberId = memberId.take(128),
    mediaKey = mediaKey?.takeIf { it.length <= 256 },
    behindMs = behindMs?.coerceIn(0L, 86_400_000L),
)

/** Forged state must not drive insane rates/positions into the player. */
internal fun PartyPlayback.sanitized(): PartyPlayback = copy(
    seq = seq.coerceAtLeast(0L),
    memberId = memberId?.take(128),
    positionMs = positionMs.coerceIn(0L, 86_400_000L),
    rate = if (rate.isFinite()) rate.coerceIn(0.25f, 4f) else 1f,
    mediaKey = mediaKey?.takeIf { it.length <= 256 },
)

internal fun partyMediaKey(metaType: String, metaId: String, season: Int?, episode: Int?): String =
    listOf(metaType.lowercase(), metaId, season?.toString().orEmpty(), episode?.toString().orEmpty())
        .joinToString("|")

@Serializable
data class PartyPlayback(
    val seq: Long,
    @SerialName("member_id") val memberId: String? = null,
    val paused: Boolean,
    @SerialName("position_ms") val positionMs: Long,
    val rate: Float = 1f,
    val at: Long,
    @SerialName("media_key") val mediaKey: String? = null,
    val waiting: Boolean = false,
)

@Serializable
data class PartyMember(
    val id: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("avatar_color") val avatarColor: String? = null,
)

@Serializable
data class PartyPreview(
    val media: PartyMedia? = null,
    val host: PartyMember? = null,
    val members: Int = 0,
    @SerialName("max_members") val maxMembers: Int = 0,
    val error: String? = null,
) {
    val isFull: Boolean
        get() = maxMembers in 1..members
}

@Serializable
enum class PartyMemberStatus {
    @SerialName("browsing") Browsing,
    @SerialName("loading") Loading,
    @SerialName("buffering") Buffering,
    @SerialName("ready") Ready,
    @SerialName("behind") Behind,
}

@Serializable
data class PartyPresence(
    @SerialName("member_id") val memberId: String,
    val status: PartyMemberStatus = PartyMemberStatus.Browsing,
    @SerialName("media_key") val mediaKey: String? = null,
    @SerialName("behind_ms") val behindMs: Long? = null,
)

@Serializable
internal data class PartyInfo(
    val id: String,
    val code: String,
    @SerialName("host_member_id") val hostMemberId: String? = null,
    @SerialName("host_only") val hostOnly: Boolean = false,
    val media: PartyMedia,
    val playback: PartyPlayback? = null,
    @SerialName("max_members") val maxMembers: Int = 3,
)

@Serializable
internal data class PartySnapshot(
    val party: PartyInfo? = null,
    val members: List<PartyMember> = emptyList(),
    @SerialName("member_id") val memberId: String? = null,
    @SerialName("server_time_ms") val serverTimeMs: Long? = null,
    val error: String? = null,
    val ok: Boolean? = null,
)

@Serializable
internal data class PartyChatPayload(
    val id: Long,
    @SerialName("member_id") val memberId: String,
    val name: String = "",
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("avatar_color") val avatarColor: String? = null,
    val body: String,
    @SerialName("client_id") val clientId: String? = null,
    @SerialName("sent_at") val sentAt: Long = 0L,
    val mine: Boolean = false,
)

@Serializable
internal data class PartyChatSendResult(
    val message: PartyChatPayload? = null,
    val error: String? = null,
)

@Serializable
internal data class PartyChatHistory(
    val messages: List<PartyChatPayload> = emptyList(),
    val error: String? = null,
)

enum class PartyError {
    NotFound,
    Full,
    Removed,
    Ended,
    RateLimited,
    SignInRequired,
    PrivateViewing,
    Unavailable,
    Network,
}

internal fun partyErrorOf(code: String?): PartyError? = when (code) {
    null -> null
    "party_not_found" -> PartyError.NotFound
    "party_full" -> PartyError.Full
    "removed", "not_member" -> PartyError.Removed
    "party_ended" -> PartyError.Ended
    "rate_limited" -> PartyError.RateLimited
    "unavailable" -> PartyError.Unavailable
    else -> PartyError.Network
}

data class ActiveParty(
    val id: String,
    val code: String,
    val memberId: String,
    val hostMemberId: String?,
    val members: List<PartyMember>,
    val presence: Map<String, PartyPresence>,
    val media: PartyMedia,
    val maxMembers: Int,
    val connected: Boolean,
    val hostOnly: Boolean = false,
    val sharing: Boolean = false,
) {
    val isHost: Boolean
        get() = memberId == hostMemberId

    val canControl: Boolean
        get() = !hostOnly || isHost

    fun member(id: String?): PartyMember? = members.firstOrNull { it.id == id }
}

data class PartyUiState(
    val party: ActiveParty? = null,
    val busy: Boolean = false,
)

sealed interface PartyEvent {
    data class MemberJoined(val name: String) : PartyEvent
    data class MemberLeft(val name: String) : PartyEvent
    data object Removed : PartyEvent
    data object Ended : PartyEvent
    data class MediaChanged(val media: PartyMedia) : PartyEvent
    data class ControlChanged(val hostOnly: Boolean) : PartyEvent
}

enum class PartyAction {
    Paused,
    Resumed,
    Seeked,
    Speed,
}

data class PartyNotice(
    val name: String,
    val action: PartyAction,
    val positionMs: Long,
    val rate: Float,
)
