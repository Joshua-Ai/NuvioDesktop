package com.nuvio.app.features.livetv

// Deferred Live TV UI pieces that only need existing public/internal APIs:
//  - current EPG program title handed to the player through the channel name
//    (the launch title/streamTitle, which is also what Discord presence shows),
//  - a pre-play HLS quality entry backed by the player's quality resolver
//    (the in-player chooser is disabled for live playback), and
//  - source export/import as JSON text, applied through LiveTvRepository's
//    existing add/save functions. No repository or player changes.
//
// Labels are string resources; the non-composable transfer helpers below
// read them with runBlocking + getString, as elsewhere in commonMain.

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.player.PlayerQualityResolver
import com.nuvio.app.features.player.PlayerQualitySelectionState
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.live_tv_quality_play_anyway
import nuvio.composeapp.generated.resources.live_tv_transfer_duplicates_skipped
import nuvio.composeapp.generated.resources.live_tv_transfer_error_epg_no_url
import nuvio.composeapp.generated.resources.live_tv_transfer_error_not_export
import nuvio.composeapp.generated.resources.live_tv_transfer_error_playlist_no_source
import nuvio.composeapp.generated.resources.live_tv_transfer_error_too_large
import nuvio.composeapp.generated.resources.live_tv_transfer_error_too_many_entries
import nuvio.composeapp.generated.resources.live_tv_transfer_error_unsupported_version
import nuvio.composeapp.generated.resources.live_tv_transfer_imported_epg
import nuvio.composeapp.generated.resources.live_tv_transfer_imported_epg_name
import nuvio.composeapp.generated.resources.live_tv_transfer_imported_playlist_name
import nuvio.composeapp.generated.resources.live_tv_transfer_imported_playlists
import nuvio.composeapp.generated.resources.live_tv_transfer_stalker_replaced
import nuvio.composeapp.generated.resources.live_tv_transfer_summary_epg
import nuvio.composeapp.generated.resources.live_tv_transfer_summary_none
import nuvio.composeapp.generated.resources.live_tv_transfer_summary_playlists
import nuvio.composeapp.generated.resources.live_tv_transfer_summary_stalker
import nuvio.composeapp.generated.resources.live_tv_transfer_summary_xtream
import nuvio.composeapp.generated.resources.live_tv_transfer_xtream_replaced
import nuvio.composeapp.generated.resources.player_quality_auto
import nuvio.composeapp.generated.resources.player_quality_no_variants_channel
import nuvio.composeapp.generated.resources.player_quality_recommended_for_device
import nuvio.composeapp.generated.resources.player_quality_recommended_with_label
import nuvio.composeapp.generated.resources.player_toolbar_button_quality
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/** Localized string for the non-composable transfer code in this file. */
private fun transferString(resource: StringResource, vararg args: Any): String =
    runBlocking { getString(resource, *args) }

/**
 * Returns a copy whose name carries the program airing now, e.g.
 * "BBC One — News at Ten". The launch builder maps the channel name to the
 * player title/streamTitle, and the player publishes that title as the
 * Discord presence, so this one existing parameter covers both. The channel
 * id is unchanged, so recents/favorites and the in-player panel still match.
 */
internal fun LiveTvChannel.withCurrentProgramForPlayer(
    programs: List<LiveTvEpgProgram>,
    nowMillis: Long,
): LiveTvChannel {
    val programTitle = programs.currentProgram(nowMillis)?.title?.trim().orEmpty()
    if (programTitle.isEmpty() || name.contains(programTitle, ignoreCase = true)) return this
    return copy(name = "$name — $programTitle")
}

/**
 * Whether a pre-play quality entry can work for this channel: the resolver
 * needs a direct HLS master URL. Stalker channels only get a playable URL
 * from prepareForPlayback, and non-HLS (e.g. Xtream .ts) streams expose no
 * variants to pick from.
 */
internal fun LiveTvChannel.hasHlsQualityEntry(): Boolean =
    stalkerCommand.isNullOrBlank() && !isDrmBlockedOnThisPlatform &&
        (streamType.equals("hls", ignoreCase = true) ||
            streamUrl.contains(".m3u8", ignoreCase = true))

@Composable
internal fun LiveTvQualityDialog(
    channel: LiveTvChannel,
    onPlay: (LiveTvChannel) -> Unit,
    onDismiss: () -> Unit,
) {
    var state by remember(channel.id, channel.streamUrl) {
        mutableStateOf<PlayerQualitySelectionState?>(null)
    }
    LaunchedEffect(channel.id, channel.streamUrl) {
        state = PlayerQualityResolver.resolve(
            sourceUrl = channel.streamUrl,
            requestHeaders = channel.headers,
            // Same Surface Go 2 guard as the in-player chooser.
            maxRecommendedHeight = if (PerformanceSettingsRepository.isEnabled) 1080 else null,
        )
    }
    val resolved = state
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.player_toolbar_button_quality),
        message = channel.name,
    ) {
        when {
            resolved == null -> CircularProgressIndicator(color = MaterialTheme.nuvio.colors.accent)
            !resolved.hasSelectableQualities -> Text(
                text = resolved.errorMessage
                    ?: stringResource(Res.string.player_quality_no_variants_channel),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.nuvio.colors.textSecondary,
            )
            else -> Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DialogOption(
                    text = stringResource(Res.string.player_quality_auto),
                    description = resolved.labelFor(null)?.let {
                        stringResource(Res.string.player_quality_recommended_with_label, it)
                    },
                    selected = false,
                    onClick = { onPlay(channel) },
                )
                resolved.variants.forEach { variant ->
                    DialogOption(
                        text = variant.displayLabel,
                        description = if (variant.id == resolved.recommendedVariantId) {
                            stringResource(Res.string.player_quality_recommended_for_device)
                        } else {
                            null
                        },
                        selected = false,
                        onClick = { onPlay(channel.copy(streamUrl = variant.playbackUrl)) },
                    )
                }
            }
        }
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            if (resolved != null && !resolved.hasSelectableQualities) {
                DialogButton(text = stringResource(Res.string.live_tv_quality_play_anyway), onClick = { onPlay(channel) })
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Source export / import
// ---------------------------------------------------------------------------

internal data class LiveTvImportedSources(
    val playlists: List<LiveTvPlaylist>,
    val xtream: LiveTvXtreamSettings?,
    val stalker: LiveTvStalkerSettings?,
    val epgSources: List<LiveTvEpgSource>,
    val epgAutoDetectEnabled: Boolean?,
    val navigationEnabled: Boolean?,
) {
    val summary: String
        get() = buildList {
            if (playlists.isNotEmpty()) {
                add(transferString(Res.string.live_tv_transfer_summary_playlists, playlists.size))
            }
            if (xtream != null) add(transferString(Res.string.live_tv_transfer_summary_xtream))
            if (stalker != null) add(transferString(Res.string.live_tv_transfer_summary_stalker))
            if (epgSources.isNotEmpty()) {
                add(transferString(Res.string.live_tv_transfer_summary_epg, epgSources.size))
            }
        }.joinToString(", ").ifEmpty { transferString(Res.string.live_tv_transfer_summary_none) }
}

internal object LiveTvSourceTransfer {
    private const val FORMAT = "nuvio-live-tv-sources"
    private const val VERSION = 1
    private const val MAX_INPUT_CHARS = 10_000_000
    private const val MAX_ENTRIES = 100

    private val json = Json { prettyPrint = true }

    /**
     * Serializes every configured source. This deliberately includes
     * credentials (Xtream/Stalker passwords, credential-bearing playlist and
     * EPG URLs, local playlist contents) so the export can restore a setup;
     * callers must warn the user to keep it private.
     */
    fun encode(state: LiveTvUiState): String {
        val root = buildJsonObject {
            put("format", FORMAT)
            put("version", VERSION)
            put("playlists", buildJsonArray {
                state.playlists.forEach { playlist ->
                    add(buildJsonObject {
                        put("name", playlist.name)
                        put("type", playlist.type.name)
                        put("source", playlist.source)
                        put("isEnabled", playlist.isEnabled)
                    })
                }
            })
            if (state.xtreamSettings.isConfigured) {
                put("xtream", buildJsonObject {
                    put("serverUrl", state.xtreamSettings.serverUrl)
                    put("username", state.xtreamSettings.username)
                    put("password", state.xtreamSettings.password)
                    put("isEnabled", state.xtreamSettings.isEnabled)
                })
            }
            if (state.stalkerSettings.isConfigured) {
                put("stalker", buildJsonObject {
                    put("portalUrl", state.stalkerSettings.portalUrl)
                    put("macAddress", state.stalkerSettings.macAddress)
                    put("username", state.stalkerSettings.username)
                    put("password", state.stalkerSettings.password)
                    put("isEnabled", state.stalkerSettings.isEnabled)
                })
            }
            put("epgSources", buildJsonArray {
                state.epgSources.forEach { source ->
                    add(buildJsonObject {
                        put("name", source.name)
                        put("url", source.url)
                        put("isEnabled", source.isEnabled)
                    })
                }
            })
            put("epgAutoDetectEnabled", state.isEpgAutoDetectEnabled)
            put("navigationEnabled", state.isNavigationEnabled)
        }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    fun decode(text: String): Result<LiveTvImportedSources> = runCatching {
        require(text.length <= MAX_INPUT_CHARS) { transferString(Res.string.live_tv_transfer_error_too_large) }
        val root = Json.parseToJsonElement(text.trim()).jsonObject
        require(root.string("format") == FORMAT) { transferString(Res.string.live_tv_transfer_error_not_export) }
        val version = root["version"]?.jsonPrimitive?.intOrNull ?: VERSION
        require(version in 1..VERSION) {
            transferString(Res.string.live_tv_transfer_error_unsupported_version, version)
        }

        val playlists = root.array("playlists").mapIndexed { index, element ->
            val obj = element.jsonObject
            val source = obj.string("source")?.trim().orEmpty()
            require(source.isNotEmpty()) {
                transferString(Res.string.live_tv_transfer_error_playlist_no_source, index + 1)
            }
            // Imported sources are auto-fetched on apply, so validate
            // scheme/host and size here, not just format/count. (Private
            // LAN hosts stay allowed: local IPTV servers are legitimate
            // and the user confirms the import; non-http schemes are not.)
            if (obj.string("type") == LiveTvPlaylistType.LocalFile.name) {
                require(source.length <= LiveTvLimits.playlistMaxBytes) {
                    transferString(Res.string.live_tv_transfer_error_too_large)
                }
            } else {
                require(isImportableHttpUrl(source)) {
                    transferString(Res.string.live_tv_transfer_error_playlist_no_source, index + 1)
                }
            }
            LiveTvPlaylist(
                id = "imported-playlist-$index",
                name = obj.string("name")?.trim().orEmpty()
                    .ifEmpty { transferString(Res.string.live_tv_transfer_imported_playlist_name) },
                type = if (obj.string("type") == LiveTvPlaylistType.LocalFile.name) {
                    LiveTvPlaylistType.LocalFile
                } else {
                    LiveTvPlaylistType.Url
                },
                source = source,
                isEnabled = obj.boolean("isEnabled") ?: true,
            )
        }
        val xtream = root["xtream"]?.let { element ->
            val obj = element.jsonObject
            LiveTvXtreamSettings(
                serverUrl = obj.string("serverUrl").orEmpty(),
                username = obj.string("username").orEmpty(),
                password = obj.string("password").orEmpty(),
                isEnabled = obj.boolean("isEnabled") ?: true,
            ).takeIf { it.isConfigured && isImportableHttpUrl(it.serverUrl.trim()) }
        }
        val stalker = root["stalker"]?.let { element ->
            val obj = element.jsonObject
            LiveTvStalkerSettings(
                portalUrl = obj.string("portalUrl").orEmpty(),
                macAddress = obj.string("macAddress").orEmpty(),
                username = obj.string("username").orEmpty(),
                password = obj.string("password").orEmpty(),
                isEnabled = obj.boolean("isEnabled") ?: true,
            ).takeIf { it.isConfigured && isImportableHttpUrl(it.portalUrl.trim()) }
        }
        val epgSources = root.array("epgSources").mapIndexed { index, element ->
            val obj = element.jsonObject
            val url = obj.string("url")?.trim().orEmpty()
            require(url.isNotEmpty() && isImportableHttpUrl(url)) {
                transferString(Res.string.live_tv_transfer_error_epg_no_url, index + 1)
            }
            LiveTvEpgSource(
                id = "imported-epg-$index",
                name = obj.string("name")?.trim().orEmpty()
                    .ifEmpty { transferString(Res.string.live_tv_transfer_imported_epg_name) },
                url = url,
                isEnabled = obj.boolean("isEnabled") ?: true,
            )
        }
        LiveTvImportedSources(
            playlists = playlists,
            xtream = xtream,
            stalker = stalker,
            epgSources = epgSources,
            epgAutoDetectEnabled = root.boolean("epgAutoDetectEnabled"),
            navigationEnabled = root.boolean("navigationEnabled"),
        )
    }

    /**
     * Merges an import through the repository's existing API: playlists and
     * EPG sources are added (duplicate URLs / identical local playlists are
     * skipped), while an imported Xtream/Stalker provider replaces the
     * current one. Returns a human-readable summary.
     */
    fun apply(imported: LiveTvImportedSources): String {
        var addedPlaylists = 0
        var skippedPlaylists = 0
        imported.playlists.forEach { playlist ->
            val existing = LiveTvRepository.uiState.value.playlists
            val duplicate = existing.any {
                it.type == playlist.type &&
                    it.source.trim().equals(playlist.source.trim(), ignoreCase = playlist.type == LiveTvPlaylistType.Url)
            }
            if (duplicate) {
                skippedPlaylists++
                return@forEach
            }
            val beforeCount = LiveTvRepository.uiState.value.playlists.size
            when (playlist.type) {
                LiveTvPlaylistType.Url -> LiveTvRepository.addPlaylistUrl(playlist.name, playlist.source)
                LiveTvPlaylistType.LocalFile ->
                    LiveTvRepository.addLocalPlaylist(playlist.name, playlist.name, playlist.source)
            }
            if (LiveTvRepository.uiState.value.playlists.size == beforeCount) {
                skippedPlaylists++
                return@forEach
            }
            addedPlaylists++
            if (!playlist.isEnabled) {
                LiveTvRepository.uiState.value.playlists
                    .lastOrNull { it.source.trim() == playlist.source.trim() }
                    ?.let { LiveTvRepository.setPlaylistEnabled(it.id, false) }
            }
        }

        var addedEpg = 0
        imported.epgSources.forEach { source ->
            val before = LiveTvRepository.uiState.value.epgSources
            if (before.any { it.url.equals(source.url, ignoreCase = true) }) return@forEach
            LiveTvRepository.addEpgSource(source.name, source.url)
            if (LiveTvRepository.uiState.value.epgSources.size == before.size) return@forEach
            addedEpg++
            if (!source.isEnabled) {
                LiveTvRepository.uiState.value.epgSources
                    .lastOrNull { it.url.equals(source.url, ignoreCase = true) }
                    ?.let { LiveTvRepository.setEpgSourceEnabled(it.id, false) }
            }
        }

        imported.xtream?.let { LiveTvRepository.saveXtreamSettings(it) }
        imported.stalker?.let { LiveTvRepository.saveStalkerSettings(it) }
        imported.epgAutoDetectEnabled?.let { LiveTvRepository.setEpgAutoDetectEnabled(it) }
        imported.navigationEnabled?.let { LiveTvRepository.setNavigationEnabled(it) }

        return buildList {
            add(transferString(Res.string.live_tv_transfer_imported_playlists, addedPlaylists))
            if (skippedPlaylists > 0) {
                add(transferString(Res.string.live_tv_transfer_duplicates_skipped, skippedPlaylists))
            }
            if (addedEpg > 0) add(transferString(Res.string.live_tv_transfer_imported_epg, addedEpg))
            if (imported.xtream != null) add(transferString(Res.string.live_tv_transfer_xtream_replaced))
            if (imported.stalker != null) add(transferString(Res.string.live_tv_transfer_stalker_replaced))
        }.joinToString(", ") + "."
    }

    private fun isImportableHttpUrl(url: String): Boolean {
        if (url.length > LiveTvLimits.maxSourceUrlChars) return false
        val scheme = url.substringBefore("://", "").lowercase()
        if (scheme != "http" && scheme != "https") return false
        val host = url.substringAfter("://").substringBefore('/').substringBefore('?')
            .substringAfter('@').substringBefore(':')
        return host.isNotBlank() && host.none { it.isWhitespace() }
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.boolean(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.array(key: String): JsonArray {
        val array = (this[key] as? JsonArray) ?: return JsonArray(emptyList())
        require(array.size <= MAX_ENTRIES) {
            transferString(Res.string.live_tv_transfer_error_too_many_entries, key)
        }
        return array
    }
}
