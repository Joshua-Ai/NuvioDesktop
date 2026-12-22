package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.party.PartyMedia
import kotlinx.coroutines.CancellationException

@Composable
internal fun PlayerScreen(
    profileId: Int,
    title: String,
    sourceUrl: String,
    sourceAudioUrl: String? = null,
    sourceHeaders: Map<String, String> = emptyMap(),
    sourceResponseHeaders: Map<String, String> = emptyMap(),
    externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle> = emptyList(),
    streamType: String? = null,
    providerName: String,
    streamTitle: String,
    streamSubtitle: String?,
    initialBingeGroup: String? = null,
    pauseDescription: String? = null,
    onBack: PlayerBackRequest,
    onSystemBackHandlerChanged: (handler: (() -> Unit)?) -> Unit = {},
    onOpenInExternalPlayer: ((ExternalPlayerPlaybackRequest) -> Boolean)? = null,
    onOpenExternalUrl: ((String) -> Unit)? = null,
    onOpenPartyMedia: (PartyMedia) -> Unit = {},
    onOpenMetaDetails: ((com.nuvio.app.features.home.MetaPreview) -> Unit)? = null,
    modifier: Modifier = Modifier,
    logo: String? = null,
    poster: String? = null,
    background: String? = null,
    seasonNumber: Int? = null,
    episodeNumber: Int? = null,
    episodeTitle: String? = null,
    episodeThumbnail: String? = null,
    contentType: String? = null,
    videoId: String? = null,
    parentMetaId: String,
    parentMetaType: String,
    providerAddonId: String? = null,
    torrentInfoHash: String? = null,
    torrentFileIdx: Int? = null,
    torrentFilename: String? = null,
    torrentTrackers: List<String> = emptyList(),
    initialPositionMs: Long = 0L,
    initialProgressFraction: Float? = null,
    contentLanguage: String? = null,
    subtitleExtras: SubtitleRequestExtras? = null,
    launchId: Long? = null,
    sourceFilename: String? = null,
    stream: com.nuvio.app.features.streams.StreamItem? = null,
    sourceFromLinkCache: Boolean = false,
    sourceAutoSelected: Boolean = false,
) {
    // Playback started without a logo (e.g. from Continue Watching) still gets
    // title artwork: cached meta first, then a meta fetch (cached, and the
    // runtime fetches the same meta for episode data). Mirrors Enhanced's
    // fetchLightweight lookup; Desktop has no lightweight variant, so this
    // uses fetch(), which does not touch the details UI state.
    // Only look a logo up when it will actually be shown: fetching meta for
    // artwork the user disabled wastes a network round-trip on low-end
    // hardware, and private viewing must not reveal the title to addons.
    val playerSettings by remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val logoLookupEnabled = playerSettings.showPlayerTitleLogo &&
        !playerSettings.privateViewingEnabled
    val resolvedLogo by produceState(
        initialValue = logo?.takeIf { it.isNotBlank() }
            ?: MetaDetailsRepository.peek(type = parentMetaType, id = parentMetaId)
                ?.logo?.takeIf { it.isNotBlank() },
        logo,
        parentMetaType,
        parentMetaId,
        logoLookupEnabled,
    ) {
        if (!logoLookupEnabled || value != null ||
            parentMetaType in PlayerLogoLookupSkippedTypes
        ) return@produceState
        value = try {
            MetaDetailsRepository.fetch(type = parentMetaType, id = parentMetaId)
                ?.logo?.takeIf { it.isNotBlank() }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            null
        }
    }
    PlayerScreenContent(
        PlayerScreenArgs(
            profileId = profileId,
            title = title,
            sourceUrl = sourceUrl,
            sourceAudioUrl = sourceAudioUrl,
            sourceHeaders = sourceHeaders,
            sourceResponseHeaders = sourceResponseHeaders,
            externalSubtitles = externalSubtitles,
            streamType = streamType,
            providerName = providerName,
            streamTitle = streamTitle,
            streamSubtitle = streamSubtitle,
            initialBingeGroup = initialBingeGroup,
            pauseDescription = pauseDescription,
            onBack = onBack,
            onSystemBackHandlerChanged = onSystemBackHandlerChanged,
            onOpenInExternalPlayer = onOpenInExternalPlayer,
            onOpenExternalUrl = onOpenExternalUrl,
            modifier = modifier,
            logo = resolvedLogo,
            poster = poster,
            background = background,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = episodeTitle,
            episodeThumbnail = episodeThumbnail,
            contentType = contentType,
            videoId = videoId,
            parentMetaId = parentMetaId,
            parentMetaType = parentMetaType,
            providerAddonId = providerAddonId,
            torrentInfoHash = torrentInfoHash,
            torrentFileIdx = torrentFileIdx,
            torrentFilename = torrentFilename,
            torrentTrackers = torrentTrackers,
            initialPositionMs = initialPositionMs,
            initialProgressFraction = initialProgressFraction,
            contentLanguage = contentLanguage,
            subtitleExtras = subtitleExtras,
            launchId = launchId,
            sourceFilename = sourceFilename,
            onOpenPartyMedia = onOpenPartyMedia,
            onOpenMetaDetails = onOpenMetaDetails,
            stream = stream,
            sourceFromLinkCache = sourceFromLinkCache,
            sourceAutoSelected = sourceAutoSelected,
        )
    )
}

private val PlayerLogoLookupSkippedTypes = setOf("tv", "channel")
