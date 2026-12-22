package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.nuvio.app.features.streams.StreamBadge

interface PlayerEngineController {
    val playbackEngine: AndroidPlaybackEngine? get() = null
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun trySeekTo(positionMs: Long): Boolean {
        seekTo(positionMs)
        return true
    }
    fun seekBy(offsetMs: Long)
    fun retry()
    /** Reloads the current stream with the audio track disabled (e.g. missing ClearKey audio key). */
    fun playWithoutAudio() {}
    /** Android Chromecast device picker; no-op where Cast is unsupported (desktop JVM, iOS). */
    fun showCastDialog() {}
    fun setPlaybackSpeed(speed: Float)
    /** Current download rate while opening/buffering, or null when the engine cannot report one. */
    fun networkSpeedBytesPerSecond(): Long? = null
    fun setMuted(muted: Boolean) {}
    /** Adjusts output volume by [deltaFraction] on a 0..1 scale; true when the platform applied it. */
    fun adjustVolumeBy(deltaFraction: Float): Boolean = false
    /** Current output volume on a 0..1 scale, or null when the engine cannot report one. */
    fun currentVolumeLevel(): Float? = null
    /** Pinch zoom scale (1 = unzoomed); engines without a zoomable surface ignore it. */
    fun setVideoZoom(scale: Float) {}
    /** Sends encoded audio to the output device undecoded where the engine supports it. */
    fun setAudioPassthroughEnabled(enabled: Boolean) {}
    /**
     * Mixes surround audio down to [channels] in the engine (desktop mpv
     * `audio-channels`); [maintainOriginalVolume] off lets downmix
     * normalization lower the overall level. Engines that downmix elsewhere
     * (Android's FFmpeg decoder, gated by decoder priority) ignore this.
     */
    fun setAudioDownmix(
        enabled: Boolean,
        channels: AudioOutputChannels,
        maintainOriginalVolume: Boolean,
    ) {}
    fun getAudioTracks(): List<AudioTrack>
    fun getSubtitleTracks(): List<SubtitleTrack>
    fun applyAudioLanguagePreferences(languages: List<String>)
    fun selectAudioTrack(index: Int)
    fun selectSubtitleTrack(index: Int)
    fun setSubtitleUri(url: String)
    fun clearExternalSubtitle()
    fun clearExternalSubtitleAndSelect(trackIndex: Int)
    fun applySubtitleStyle(style: SubtitleStyleState, useLibass: Boolean = false) {}
    fun applySubtitlePreferences(
        preferredLanguage: String,
        secondaryPreferredLanguage: String? = null,
        useForcedSubtitles: Boolean,
        autoSelectionApplied: Boolean,
        hasActiveSubtitle: Boolean,
        useCustomSubtitles: Boolean = false,
    ) {}
    fun setSubtitleVisible(visible: Boolean) {}
    fun setSubtitleDelayMs(delayMs: Int) {}
    val supportsAssStyleCustomization: Boolean get() = false
    val rendersAssNatively: Boolean get() = false
    /** Whether [setAudioDelayMs] has an effect; the player hides the audio delay control otherwise. */
    val supportsAudioDelay: Boolean get() = false
    /** Plays the audio [delayMs] later than the video; negative values play it earlier. */
    fun setAudioDelayMs(delayMs: Int) {}
    /** Whether [setAudioAmplificationDb] has an effect; the player hides the amplification control otherwise. */
    val supportsAudioAmplification: Boolean get() = false
    /** Boosts the audio by [db] decibels, from 0 (off) to [AUDIO_AMPLIFICATION_MAX_DB]. */
    fun setAudioAmplificationDb(db: Int) {}
    /** Whether the audio playing now goes through a downmix whose center level [setCenterMixLevelDb] changes. */
    fun isCenterMixActive(): Boolean = false
    /** Center channel level in the downmix, from [CENTER_MIX_LEVEL_MIN_DB] to [CENTER_MIX_LEVEL_MAX_DB]. */
    fun setCenterMixLevelDb(db: Int) {}
    /** Whether [setNightMode] has an effect; the player hides the night mode control otherwise. */
    val supportsNightMode: Boolean get() = false
    /** Lifts dialogue and quiet sounds by the [mode]'s level; [NightMode.OFF] leaves the audio as mixed. */
    fun setNightMode(mode: NightMode) {}
    fun configureIosVideoOutput(settings: PlayerSettingsUiState) {}
    /** Anime4K preset 0=off..3; desktop mpv only. */
    fun setAnimePresetIndex(index: Int) {}
    fun updateNowPlayingMetadata(info: PlayerNowPlayingInfo) {}
    fun clearNowPlayingInfo() {}

    /** Optional barrier for platforms that must release native resources before their route is removed. */
    fun releaseBeforeNavigation(
        onReleased: () -> Unit,
        onReleaseFailed: (String) -> Unit = {},
    ) {
        onReleased()
    }

    suspend fun getMediaInfo(): PlayerMediaInfo = PlayerMediaInfo()
    /** The loaded file's chapters, unsorted; empty when the engine cannot read them. */
    suspend fun getChapters(): List<PlayerChapter> = emptyList()

    /**
     * (Re)reads the Blu-ray/DVD title list into the playback snapshot.
     * Desktop mpv lists titles itself; engines that publish titles through
     * the snapshot on their own (the Android disc reader) ignore this.
     */
    suspend fun refreshDiscTitles() {}
    /** Plays disc title [index] of the snapshot's title list; extras start at 0. */
    fun selectDiscTitle(index: Int) {}
    /** Fills in per-title details (chapter count, track languages) for the panel. */
    fun loadDiscTitleDetails() {}
}

enum class PlayerControlsAction {
    ToggleChrome,
    RevealLockedOverlay,
    Back,
    TogglePlayback,
    KeyboardTogglePlayback,
    SeekBack,
    KeyboardSeekBack,
    SeekForward,
    KeyboardSeekForward,
    KeyboardVolumeDown,
    KeyboardVolumeUp,
    PictureInPicture,
    ResizeMode,
    Speed,
    Subtitles,
    Audio,
    Sources,
    Episodes,
    OpenExternalPlayer,
    SubmitIntro,
    LockToggle,
    VideoSettings,
    DoubleTapSeekBack,
    DoubleTapSeekForward,
}

data class PlayerControlSubtitleFont(
    val id: String,
    val label: String,
)

data class PlayerControlChapter(
    val startMs: Long,
    val title: String,
)

data class PlayerControlDiscTitleItem(
    val name: String,
    /** Preformatted "Feature · 1:23:45 · 12 chapters · 00800.mpls" line. */
    val detail: String = "",
    val isCurrent: Boolean = false,
)

data class PlayerControlInfoItem(
    val label: String,
    val value: String,
)

data class PlayerControlInfoSection(
    val title: String,
    val logo: String? = null,
    val name: String? = null,
    val subtitle: String? = null,
    val description: String? = null,
    val items: List<PlayerControlInfoItem> = emptyList(),
)

/**
 * State pushed to the native (WebView) player controls overlay.
 *
 * The fields are grouped into holder data classes instead of living in one
 * flat data class: at 270 constructor parameters (280 JVM slots, counting
 * the ten `Long`s twice) a flat class exceeds the JVM's 255-slot method
 * limit, so its constructor and generated `copy$default` fail class loading
 * with `ClassFormatError: Too many arguments`. Each holder stays far below
 * that limit (largest: [PlayerControlsPanelState], 63 parameters / 70 slots).
 *
 * Flat read access is preserved through the delegating properties below, so
 * consumers (including the desktop controls-JSON serializer) read
 * `state.title`, `state.positionMs`, ... exactly as before; only
 * construction names the holders. Equality/hash code are value-based over
 * all holders, matching the old data-class semantics the desktop structure
 * key relies on.
 */
class PlayerControlsState(
    val header: PlayerControlsHeaderState = PlayerControlsHeaderState(),
    val chrome: PlayerControlsChromeState = PlayerControlsChromeState(),
    val menus: PlayerControlsMenuLabelState = PlayerControlsMenuLabelState(),
    val subtitleAudio: PlayerControlsSubtitleAudioState = PlayerControlsSubtitleAudioState(),
    val theme: PlayerControlsThemeState = PlayerControlsThemeState(),
    val playback: PlayerControlsPlaybackState = PlayerControlsPlaybackState(),
    val panels: PlayerControlsPanelState = PlayerControlsPanelState(),
) {

    // Title block, pause overlay, and primary playback controls.
    val title: String get() = header.title
    val episodeText: String get() = header.episodeText
    val streamTitle: String get() = header.streamTitle
    val providerName: String get() = header.providerName
    val pauseOverlayEnabled: Boolean get() = header.pauseOverlayEnabled
    val pauseOverlayWatchingLabel: String get() = header.pauseOverlayWatchingLabel
    val pauseOverlayLogo: String? get() = header.pauseOverlayLogo
    val pauseOverlayEpisodeInfo: String get() = header.pauseOverlayEpisodeInfo
    val pauseOverlayEpisodeTitle: String get() = header.pauseOverlayEpisodeTitle
    val pauseOverlayDescription: String get() = header.pauseOverlayDescription
    val resizeModeLabel: String get() = header.resizeModeLabel
    val playbackSpeedLabel: String get() = header.playbackSpeedLabel
    val holdToSpeedEnabled: Boolean get() = header.holdToSpeedEnabled
    val holdToSpeedValue: Float? get() = header.holdToSpeedValue
    val skipBackwardSeconds: Int get() = header.skipBackwardSeconds
    val skipForwardSeconds: Int get() = header.skipForwardSeconds
    val volumeLevel: Float? get() = header.volumeLevel

    // Toolbar/button labels plus PiP, cast, and playback-error text.
    val subtitlesLabel: String get() = chrome.subtitlesLabel
    val audioLabel: String get() = chrome.audioLabel
    val sourcesLabel: String get() = chrome.sourcesLabel
    val liveChannelsLabel: String get() = chrome.liveChannelsLabel
    val episodesLabel: String get() = chrome.episodesLabel
    val externalPlayerLabel: String get() = chrome.externalPlayerLabel
    val playLabel: String get() = chrome.playLabel
    val pauseLabel: String get() = chrome.pauseLabel
    val closeLabel: String get() = chrome.closeLabel
    val mutedLabel: String get() = chrome.mutedLabel
    val muteLabel: String get() = chrome.muteLabel
    val unmuteLabel: String get() = chrome.unmuteLabel
    val showRemainingTimeLabel: String get() = chrome.showRemainingTimeLabel
    val showElapsedTimeLabel: String get() = chrome.showElapsedTimeLabel
    val volumeLevelLabelFormat: String get() = chrome.volumeLevelLabelFormat
    val lockLabel: String get() = chrome.lockLabel
    val unlockLabel: String get() = chrome.unlockLabel
    val submitIntroLabel: String get() = chrome.submitIntroLabel
    val videoSettingsLabel: String get() = chrome.videoSettingsLabel
    val customizeButtonsLabel: String get() = chrome.customizeButtonsLabel
    val tapToUnlockLabel: String get() = chrome.tapToUnlockLabel
    val pipLabel: String get() = chrome.pipLabel
    val castAvailable: Boolean get() = chrome.castAvailable
    val castDeviceName: String? get() = chrome.castDeviceName
    val castLabel: String get() = chrome.castLabel
    val isLiveTv: Boolean get() = chrome.isLiveTv
    val pipPlaceholderTitle: String get() = chrome.pipPlaceholderTitle
    val pipRestoreLabel: String get() = chrome.pipRestoreLabel
    val pipWindowTitle: String get() = chrome.pipWindowTitle
    val playbackErrorTitle: String get() = chrome.playbackErrorTitle
    val playbackErrorMessage: String get() = chrome.playbackErrorMessage
    val playbackErrorActionLabel: String get() = chrome.playbackErrorActionLabel

    // Panel/menu titles and labels (sources, episodes, submit-intro, P2P, speed, audio, subtitles).
    val sourcesPanelTitle: String get() = menus.sourcesPanelTitle
    val episodesPanelTitle: String get() = menus.episodesPanelTitle
    val streamsPanelTitle: String get() = menus.streamsPanelTitle
    val allFilterLabel: String get() = menus.allFilterLabel
    val reloadLabel: String get() = menus.reloadLabel
    val backLabel: String get() = menus.backLabel
    val panelCloseLabel: String get() = menus.panelCloseLabel
    val cancelLabel: String get() = menus.cancelLabel
    val playingLabel: String get() = menus.playingLabel
    val noStreamsLabel: String get() = menus.noStreamsLabel
    val noEpisodesLabel: String get() = menus.noEpisodesLabel
    val submitIntroPanelTitle: String get() = menus.submitIntroPanelTitle
    val submitIntroSegmentTypeLabel: String get() = menus.submitIntroSegmentTypeLabel
    val submitIntroSegmentIntroLabel: String get() = menus.submitIntroSegmentIntroLabel
    val submitIntroSegmentRecapLabel: String get() = menus.submitIntroSegmentRecapLabel
    val submitIntroSegmentOutroLabel: String get() = menus.submitIntroSegmentOutroLabel
    val submitIntroStartTimeLabel: String get() = menus.submitIntroStartTimeLabel
    val submitIntroEndTimeLabel: String get() = menus.submitIntroEndTimeLabel
    val submitIntroCaptureLabel: String get() = menus.submitIntroCaptureLabel
    val submitIntroSubmitLabel: String get() = menus.submitIntroSubmitLabel
    val p2pConsentTitle: String get() = menus.p2pConsentTitle
    val p2pConsentBody: String get() = menus.p2pConsentBody
    val p2pConsentEnableLabel: String get() = menus.p2pConsentEnableLabel
    val p2pConsentCancelLabel: String get() = menus.p2pConsentCancelLabel
    val speedPanelTitle: String get() = menus.speedPanelTitle
    val audioTracksPanelTitle: String get() = menus.audioTracksPanelTitle
    val noAudioTracksLabel: String get() = menus.noAudioTracksLabel
    val subtitlesPanelTitle: String get() = menus.subtitlesPanelTitle
    val subtitleLanguagesLabel: String get() = menus.subtitleLanguagesLabel
    val subtitleBuiltInTabLabel: String get() = menus.subtitleBuiltInTabLabel
    val subtitleAddonsTabLabel: String get() = menus.subtitleAddonsTabLabel
    val subtitleStyleTabLabel: String get() = menus.subtitleStyleTabLabel
    val customSubtitleStyleLabel: String get() = menus.customSubtitleStyleLabel
    val forcedLabel: String get() = menus.forcedLabel
    val noneLabel: String get() = menus.noneLabel
    val noSubtitlesLabel: String get() = menus.noSubtitlesLabel
    val subtitleDelayLabel: String get() = menus.subtitleDelayLabel

    // Subtitle sync/style labels and audio-processing controls.
    val syncByEarLabel: String get() = subtitleAudio.syncByEarLabel
    val syncByEarHint: String get() = subtitleAudio.syncByEarHint
    val syncByEarHeardLabel: String get() = subtitleAudio.syncByEarHeardLabel
    val syncByEarSawLabel: String get() = subtitleAudio.syncByEarSawLabel
    val syncByEarHeardCaptured: Boolean get() = subtitleAudio.syncByEarHeardCaptured
    val syncByEarSawCaptured: Boolean get() = subtitleAudio.syncByEarSawCaptured
    val resetLabel: String get() = subtitleAudio.resetLabel
    val autoSyncLabel: String get() = subtitleAudio.autoSyncLabel
    val reloadSmallLabel: String get() = subtitleAudio.reloadSmallLabel
    val captureLineLabel: String get() = subtitleAudio.captureLineLabel
    val selectAddonSubtitleFirstLabel: String get() = subtitleAudio.selectAddonSubtitleFirstLabel
    val loadingSubtitleLinesLabel: String get() = subtitleAudio.loadingSubtitleLinesLabel
    val fontSizeLabel: String get() = subtitleAudio.fontSizeLabel
    val outlineLabel: String get() = subtitleAudio.outlineLabel
    val boldLabel: String get() = subtitleAudio.boldLabel
    val bottomOffsetLabel: String get() = subtitleAudio.bottomOffsetLabel
    val colorLabel: String get() = subtitleAudio.colorLabel
    val textOpacityLabel: String get() = subtitleAudio.textOpacityLabel
    val outlineColorLabel: String get() = subtitleAudio.outlineColorLabel
    val fontLabel: String get() = subtitleAudio.fontLabel
    val backgroundColorLabel: String get() = subtitleAudio.backgroundColorLabel
    val backgroundOpacityLabel: String get() = subtitleAudio.backgroundOpacityLabel
    val fontImportLabel: String get() = subtitleAudio.fontImportLabel
    val fontImportHint: String get() = subtitleAudio.fontImportHint
    val fontImportError: String get() = subtitleAudio.fontImportError
    val doneLabel: String get() = subtitleAudio.doneLabel
    val fontRemoveLabel: String get() = subtitleAudio.fontRemoveLabel
    val subtitleFontImportFailed: Boolean get() = subtitleAudio.subtitleFontImportFailed
    val shadowLabel: String get() = subtitleAudio.shadowLabel
    val shadowOpacityLabel: String get() = subtitleAudio.shadowOpacityLabel
    val shadowSizeLabel: String get() = subtitleAudio.shadowSizeLabel
    val outlineBlurLabel: String get() = subtitleAudio.outlineBlurLabel
    val backgroundPerLineLabel: String get() = subtitleAudio.backgroundPerLineLabel
    val audioAmplificationLabel: String get() = subtitleAudio.audioAmplificationLabel
    val showAudioAmplification: Boolean get() = subtitleAudio.showAudioAmplification
    val audioAmplificationDb: Int get() = subtitleAudio.audioAmplificationDb
    val nightModeLabel: String get() = subtitleAudio.nightModeLabel
    val showNightMode: Boolean get() = subtitleAudio.showNightMode
    val nightModeValueLabel: String get() = subtitleAudio.nightModeValueLabel
    val audioDelayLabel: String get() = subtitleAudio.audioDelayLabel
    val showAudioDelay: Boolean get() = subtitleAudio.showAudioDelay
    val audioDelayMs: Int get() = subtitleAudio.audioDelayMs
    val centerMixLabel: String get() = subtitleAudio.centerMixLabel
    val showCenterMix: Boolean get() = subtitleAudio.showCenterMix
    val centerMixLevelDb: Int get() = subtitleAudio.centerMixLevelDb
    val subtitleFonts: List<PlayerControlSubtitleFont> get() = subtitleAudio.subtitleFonts
    val noSubtitleLinesFoundLabel: String get() = subtitleAudio.noSubtitleLinesFoundLabel
    val resetDefaultsLabel: String get() = subtitleAudio.resetDefaultsLabel
    val onLabel: String get() = subtitleAudio.onLabel
    val offLabel: String get() = subtitleAudio.offLabel

    // CSS colors for the native controls overlay.
    val themeAccentColor: String get() = theme.themeAccentColor
    val themeAccentGradientColors: List<String> get() = theme.themeAccentGradientColors
    val themeAccentStrongColor: String get() = theme.themeAccentStrongColor
    val themeOnAccentColor: String get() = theme.themeOnAccentColor
    val themeFocusColor: String get() = theme.themeFocusColor
    val themeSelectedSurfaceColor: String get() = theme.themeSelectedSurfaceColor
    val themeSelectedSurfaceHoverColor: String get() = theme.themeSelectedSurfaceHoverColor
    val themeSelectedRingColor: String get() = theme.themeSelectedRingColor
    val themeTimelineFillColor: String get() = theme.themeTimelineFillColor
    val themeTimelineTrackColor: String get() = theme.themeTimelineTrackColor
    val themeBufferingColor: String get() = theme.themeBufferingColor
    val themeBufferingTrackColor: String get() = theme.themeBufferingTrackColor
    val themeControlForegroundColor: String get() = theme.themeControlForegroundColor
    val themeSurfaceElevatedColor: String get() = theme.themeSurfaceElevatedColor
    val themeSurfaceCardColor: String get() = theme.themeSurfaceCardColor
    val themeSurfacePopoverColor: String get() = theme.themeSurfacePopoverColor
    val themeTextPrimaryColor: String get() = theme.themeTextPrimaryColor
    val themeTextSecondaryColor: String get() = theme.themeTextSecondaryColor
    val themeTextMutedColor: String get() = theme.themeTextMutedColor
    val themeBorderDefaultColor: String get() = theme.themeBorderDefaultColor
    val themeDangerColor: String get() = theme.themeDangerColor

    // Live playback/overlay state: playing, opening, toolbar, skip/next-episode/recommendation prompts.
    val isPlaying: Boolean get() = playback.isPlaying
    val isLoading: Boolean get() = playback.isLoading
    val isLocked: Boolean get() = playback.isLocked
    val lockedOverlayVisible: Boolean get() = playback.lockedOverlayVisible
    val controlsVisible: Boolean get() = playback.controlsVisible
    val parentalWarnings: List<ParentalWarning> get() = playback.parentalWarnings
    val showParentalGuide: Boolean get() = playback.showParentalGuide
    val showOpeningOverlay: Boolean get() = playback.showOpeningOverlay
    val openingArtwork: String? get() = playback.openingArtwork
    val openingLogo: String? get() = playback.openingLogo
    val openingTitle: String get() = playback.openingTitle
    val openingMessage: String? get() = playback.openingMessage
    val openingProgress: Float? get() = playback.openingProgress
    val openingNetworkSpeed: String? get() = playback.openingNetworkSpeed
    val titleLogo: String? get() = playback.titleLogo
    val playerControlGlassEnabled: Boolean get() = playback.playerControlGlassEnabled
    val showSkipButtons: Boolean get() = playback.showSkipButtons
    val showEndTime: Boolean get() = playback.showEndTime
    val toolbarLayout: PlayerToolbarLayout get() = playback.toolbarLayout
    val legacyTopButtons: LegacyTopButtonLayout get() = playback.legacyTopButtons
    val legacyBottomButtons: LegacyBottomButtonLayout get() = playback.legacyBottomButtons
    val endsAtLabelFormat: String get() = playback.endsAtLabelFormat
    val bufferingLabel: String get() = playback.bufferingLabel
    val skipPromptVisible: Boolean get() = playback.skipPromptVisible
    val skipPromptLabel: String get() = playback.skipPromptLabel
    val skipPromptStartMs: Long get() = playback.skipPromptStartMs
    val skipPromptEndMs: Long get() = playback.skipPromptEndMs
    val skipPromptDismissed: Boolean get() = playback.skipPromptDismissed
    val nextEpisodeVisible: Boolean get() = playback.nextEpisodeVisible
    val nextEpisodeHeaderLabel: String get() = playback.nextEpisodeHeaderLabel
    val nextEpisodeTitle: String get() = playback.nextEpisodeTitle
    val nextEpisodeThumbnail: String get() = playback.nextEpisodeThumbnail
    val nextEpisodeThumbnailBlurred: Boolean get() = playback.nextEpisodeThumbnailBlurred
    val seekThumbnailsEnabled: Boolean get() = playback.seekThumbnailsEnabled
    val seekThumbnailImage: String get() = playback.seekThumbnailImage
    val seekThumbnailPositionMs: Long get() = playback.seekThumbnailPositionMs
    val nextEpisodeStatus: String get() = playback.nextEpisodeStatus
    val nextEpisodeActionLabel: String get() = playback.nextEpisodeActionLabel
    val nextEpisodePlayable: Boolean get() = playback.nextEpisodePlayable
    val nextEpisodeExitLabel: String get() = playback.nextEpisodeExitLabel
    val movieRecommendationsVisible: Boolean get() = playback.movieRecommendationsVisible
    val movieRecommendationStage: Int get() = playback.movieRecommendationStage
    val movieRecommendationsDismissed: Boolean get() = playback.movieRecommendationsDismissed
    val movieRecommendationsHeaderLabel: String get() = playback.movieRecommendationsHeaderLabel
    val movieRecommendationItems: List<PlayerControlRecommendationItem> get() = playback.movieRecommendationItems
    val showSubmitIntro: Boolean get() = playback.showSubmitIntro
    val showVideoSettings: Boolean get() = playback.showVideoSettings
    val showSources: Boolean get() = playback.showSources
    val showEpisodes: Boolean get() = playback.showEpisodes
    val showExternalPlayer: Boolean get() = playback.showExternalPlayer

    // Panel contents and selections (sources, episodes, subtitles, chapters, disc, quality) plus tokens.
    val durationMs: Long get() = panels.durationMs
    val positionMs: Long get() = panels.positionMs
    val bufferedPositionMs: Long get() = panels.bufferedPositionMs
    val sourceIsLoading: Boolean get() = panels.sourceIsLoading
    val sourceFilters: List<PlayerControlFilterItem> get() = panels.sourceFilters
    val sourceItems: List<PlayerControlSourceItem> get() = panels.sourceItems
    val episodeItems: List<PlayerControlEpisodeItem> get() = panels.episodeItems
    val episodeSeasons: List<PlayerControlSeasonItem> get() = panels.episodeSeasons
    val episodeStreamsVisible: Boolean get() = panels.episodeStreamsVisible
    val episodeStreamsIsLoading: Boolean get() = panels.episodeStreamsIsLoading
    val selectedEpisodeLabel: String get() = panels.selectedEpisodeLabel
    val episodeStreamFilters: List<PlayerControlFilterItem> get() = panels.episodeStreamFilters
    val episodeStreamItems: List<PlayerControlSourceItem> get() = panels.episodeStreamItems
    val blurUnwatchedEpisodes: Boolean get() = panels.blurUnwatchedEpisodes
    val submitIntroSegmentType: String get() = panels.submitIntroSegmentType
    val submitIntroStartTime: String get() = panels.submitIntroStartTime
    val submitIntroEndTime: String get() = panels.submitIntroEndTime
    val isSubmitIntroSubmitting: Boolean get() = panels.isSubmitIntroSubmitting
    val submitIntroStatusMessage: String get() = panels.submitIntroStatusMessage
    val showP2pConsent: Boolean get() = panels.showP2pConsent
    val subtitleActiveTab: String get() = panels.subtitleActiveTab
    val subtitleLanguageItems: List<PlayerControlSubtitleLanguageItem> get() = panels.subtitleLanguageItems
    val subtitleOptionItems: List<PlayerControlSubtitleOptionItem> get() = panels.subtitleOptionItems
    val selectedSubtitleLanguageKey: String get() = panels.selectedSubtitleLanguageKey
    val selectedSubtitleOptionId: String get() = panels.selectedSubtitleOptionId
    val addonSubtitleItems: List<PlayerControlAddonSubtitleItem> get() = panels.addonSubtitleItems
    val isLoadingAddonSubtitles: Boolean get() = panels.isLoadingAddonSubtitles
    val selectedAddonSubtitleId: String get() = panels.selectedAddonSubtitleId
    val useCustomSubtitles: Boolean get() = panels.useCustomSubtitles
    val showCustomSubtitleStyleToggle: Boolean get() = panels.showCustomSubtitleStyleToggle
    val customSubtitleStylingEnabled: Boolean get() = panels.customSubtitleStylingEnabled
    val subtitleStyle: SubtitleStyleState get() = panels.subtitleStyle
    val subtitleDelayMs: Int get() = panels.subtitleDelayMs
    val hasSelectedAddonSubtitle: Boolean get() = panels.hasSelectedAddonSubtitle
    val subtitleAutoSyncCapturedPositionMs: Long get() = panels.subtitleAutoSyncCapturedPositionMs
    val subtitleAutoSyncCues: List<PlayerControlSubtitleCueItem> get() = panels.subtitleAutoSyncCues
    val subtitleAutoSyncIsLoading: Boolean get() = panels.subtitleAutoSyncIsLoading
    val subtitleAutoSyncErrorMessage: String get() = panels.subtitleAutoSyncErrorMessage
    val closeModalsToken: Long get() = panels.closeModalsToken
    val submitIntroContentKey: String get() = panels.submitIntroContentKey
    val submitIntroSuccessToken: Long get() = panels.submitIntroSuccessToken
    val notificationMessage: String get() = panels.notificationMessage
    val notificationToken: Long get() = panels.notificationToken
    val party: PlayerControlPartyState get() = panels.party
    val badges: List<StreamBadge> get() = panels.badges
    val chapters: List<PlayerControlChapter> get() = panels.chapters
    val chapterTitleEnabled: Boolean get() = panels.chapterTitleEnabled
    val chaptersLabel: String get() = panels.chaptersLabel
    val chaptersPanelTitle: String get() = panels.chaptersPanelTitle
    val chapterRemainingTemplate: String get() = panels.chapterRemainingTemplate
    val discTitles: List<PlayerControlDiscTitleItem> get() = panels.discTitles
    val discTitlesLabel: String get() = panels.discTitlesLabel
    val discTitlesPanelTitle: String get() = panels.discTitlesPanelTitle
    val autoSyncedLabel: String get() = panels.autoSyncedLabel
    val subtitleSyncState: String get() = panels.subtitleSyncState
    val subtitleSyncStateLabel: String get() = panels.subtitleSyncStateLabel
    val subtitleSyncStatusTitle: String get() = panels.subtitleSyncStatusTitle
    val streamInfoLabel: String get() = panels.streamInfoLabel
    val streamInfoSections: List<PlayerControlInfoSection> get() = panels.streamInfoSections
    val qualityLabel: String get() = panels.qualityLabel
    val qualityPanelTitle: String get() = panels.qualityPanelTitle
    val showQuality: Boolean get() = panels.showQuality
    val qualityItems: List<PlayerControlQualityItem> get() = panels.qualityItems

    /**
     * Copy with the volatile playback fields replaced. Deliberately narrow:
     * these are the only fields any caller copies (desktop volume/position
     * updates and the structure-key strip in NativePlayerController). Add a
     * parameter here if a new caller needs to copy another field; do not
     * widen this back toward a generated data-class `copy`.
     */
    fun copy(
        volumeLevel: Float? = this.volumeLevel,
        isPlaying: Boolean = this.isPlaying,
        isLoading: Boolean = this.isLoading,
        openingMessage: String? = this.openingMessage,
        openingNetworkSpeed: String? = this.openingNetworkSpeed,
        openingProgress: Float? = this.openingProgress,
        durationMs: Long = this.durationMs,
        positionMs: Long = this.positionMs,
        bufferedPositionMs: Long = this.bufferedPositionMs,
    ): PlayerControlsState = PlayerControlsState(
        header = if (volumeLevel == this.volumeLevel) {
            header
        } else {
            header.copy(volumeLevel = volumeLevel)
        },
        chrome = chrome,
        menus = menus,
        subtitleAudio = subtitleAudio,
        theme = theme,
        playback = if (
            isPlaying == this.isPlaying &&
            isLoading == this.isLoading &&
            openingMessage == this.openingMessage &&
            openingNetworkSpeed == this.openingNetworkSpeed &&
            openingProgress == this.openingProgress
        ) {
            playback
        } else {
            playback.copy(
                isPlaying = isPlaying,
                isLoading = isLoading,
                openingMessage = openingMessage,
                openingNetworkSpeed = openingNetworkSpeed,
                openingProgress = openingProgress,
            )
        },
        panels = if (
            durationMs == this.durationMs &&
            positionMs == this.positionMs &&
            bufferedPositionMs == this.bufferedPositionMs
        ) {
            panels
        } else {
            panels.copy(
                durationMs = durationMs,
                positionMs = positionMs,
                bufferedPositionMs = bufferedPositionMs,
            )
        },
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PlayerControlsState) return false
        // Cheapest/most-volatile holders first so a changed push exits early.
        return playback == other.playback &&
            panels == other.panels &&
            header == other.header &&
            chrome == other.chrome &&
            menus == other.menus &&
            subtitleAudio == other.subtitleAudio &&
            theme == other.theme
    }

    override fun hashCode(): Int {
        var result = header.hashCode()
        result = 31 * result + chrome.hashCode()
        result = 31 * result + menus.hashCode()
        result = 31 * result + subtitleAudio.hashCode()
        result = 31 * result + theme.hashCode()
        result = 31 * result + playback.hashCode()
        result = 31 * result + panels.hashCode()
        return result
    }

    override fun toString(): String =
        "PlayerControlsState(header=$header, chrome=$chrome, menus=$menus, " +
            "subtitleAudio=$subtitleAudio, theme=$theme, playback=$playback, panels=$panels)"
}

/** Title block, pause overlay, and primary playback controls. See [PlayerControlsState]. */
data class PlayerControlsHeaderState(
    val title: String = "",
    val episodeText: String = "",
    val streamTitle: String = "",
    val providerName: String = "",
    val pauseOverlayEnabled: Boolean = true,
    val pauseOverlayWatchingLabel: String = "You're watching",
    val pauseOverlayLogo: String? = null,
    val pauseOverlayEpisodeInfo: String = "",
    val pauseOverlayEpisodeTitle: String = "",
    val pauseOverlayDescription: String = "",
    val resizeModeLabel: String = "Fit",
    val playbackSpeedLabel: String = "1x",
    val holdToSpeedEnabled: Boolean = true,
    val holdToSpeedValue: Float? = 2f,
    val skipBackwardSeconds: Int = PLAYER_SKIP_SECONDS_DEFAULT,
    val skipForwardSeconds: Int = PLAYER_SKIP_SECONDS_DEFAULT,
    val volumeLevel: Float? = null,
)

/** Toolbar/button labels plus PiP, cast, and playback-error text. See [PlayerControlsState]. */
data class PlayerControlsChromeState(
    val subtitlesLabel: String = "Subs",
    val audioLabel: String = "Audio",
    val sourcesLabel: String = "Sources",
    val liveChannelsLabel: String = "Channels",
    val episodesLabel: String = "Episodes",
    val externalPlayerLabel: String = "External",
    val playLabel: String = "Play",
    val pauseLabel: String = "Pause",
    val closeLabel: String = "Close player",
    val mutedLabel: String = "",
    val muteLabel: String = "Mute",
    val unmuteLabel: String = "Unmute",
    val showRemainingTimeLabel: String = "Show remaining time",
    val showElapsedTimeLabel: String = "Show elapsed time",
    val volumeLevelLabelFormat: String = "",
    val lockLabel: String = "Lock player controls",
    val unlockLabel: String = "Unlock player controls",
    val submitIntroLabel: String = "Submit Intro",
    val videoSettingsLabel: String = "Video settings",
    /** Overflow entry that opens the in-player toolbar editor (native overlay). */
    val customizeButtonsLabel: String = "Player buttons",
    val tapToUnlockLabel: String = "Tap to unlock",
    val pipLabel: String = "",
    /** Cast button visibility for native controls; only Android ever sets this. */
    val castAvailable: Boolean = false,
    val castDeviceName: String? = null,
    val castLabel: String = "Cast",
    /** Live TV playback, so overlay C/R/PageUp/PageDown match the Compose path. */
    val isLiveTv: Boolean = false,
    val pipPlaceholderTitle: String = "",
    val pipRestoreLabel: String = "",
    val pipWindowTitle: String = "",
    val playbackErrorTitle: String = "Playback error",
    val playbackErrorMessage: String = "",
    val playbackErrorActionLabel: String = "Go back",
)

/**
 * Panel/menu titles and labels (sources, episodes, submit-intro, P2P, speed,
 * audio, subtitles). See [PlayerControlsState].
 */
data class PlayerControlsMenuLabelState(
    val sourcesPanelTitle: String = "Sources",
    val episodesPanelTitle: String = "Episodes",
    val streamsPanelTitle: String = "Streams",
    val allFilterLabel: String = "All",
    val reloadLabel: String = "Reload",
    val backLabel: String = "Back",
    val panelCloseLabel: String = "Close",
    val cancelLabel: String = "Cancel",
    val playingLabel: String = "Playing",
    val noStreamsLabel: String = "No streams found",
    val noEpisodesLabel: String = "No episodes available",
    val submitIntroPanelTitle: String = "Submit Timestamps",
    val submitIntroSegmentTypeLabel: String = "SEGMENT TYPE",
    val submitIntroSegmentIntroLabel: String = "Intro",
    val submitIntroSegmentRecapLabel: String = "Recap",
    val submitIntroSegmentOutroLabel: String = "Outro",
    val submitIntroStartTimeLabel: String = "START TIME (MM:SS)",
    val submitIntroEndTimeLabel: String = "END TIME (MM:SS)",
    val submitIntroCaptureLabel: String = "Capture",
    val submitIntroSubmitLabel: String = "Submit",
    val p2pConsentTitle: String = "P2P Streaming",
    val p2pConsentBody: String = "",
    val p2pConsentEnableLabel: String = "Enable P2P",
    val p2pConsentCancelLabel: String = "Cancel",
    val speedPanelTitle: String = "Playback Speed",
    val audioTracksPanelTitle: String = "Audio Tracks",
    val noAudioTracksLabel: String = "No audio tracks available",
    val subtitlesPanelTitle: String = "Subtitles",
    val subtitleLanguagesLabel: String = "Languages",
    val subtitleBuiltInTabLabel: String = "Built-in",
    val subtitleAddonsTabLabel: String = "Addons",
    val subtitleStyleTabLabel: String = "Style",
    val customSubtitleStyleLabel: String = "Customize ASS/SSA styling",
    val forcedLabel: String = "Forced",
    val noneLabel: String = "None",
    val noSubtitlesLabel: String = "No subtitles found",
    val subtitleDelayLabel: String = "Subtitle Delay",
)

/** Subtitle sync/style labels and audio-processing controls. See [PlayerControlsState]. */
data class PlayerControlsSubtitleAudioState(
    val syncByEarLabel: String = "Sync by ear",
    val syncByEarHint: String = "",
    val syncByEarHeardLabel: String = "Heard",
    val syncByEarSawLabel: String = "Saw",
    val syncByEarHeardCaptured: Boolean = false,
    val syncByEarSawCaptured: Boolean = false,
    val resetLabel: String = "Reset",
    val autoSyncLabel: String = "Auto Sync",
    val reloadSmallLabel: String = "Reload",
    val captureLineLabel: String = "Capture",
    val selectAddonSubtitleFirstLabel: String = "Select an addon subtitle first",
    val loadingSubtitleLinesLabel: String = "Loading subtitle lines...",
    val fontSizeLabel: String = "Font Size",
    val outlineLabel: String = "Outline",
    val boldLabel: String = "Bold",
    val bottomOffsetLabel: String = "Bottom Offset",
    val colorLabel: String = "Color",
    val textOpacityLabel: String = "Text Opacity",
    val outlineColorLabel: String = "Outline Color",
    val fontLabel: String = "Font",
    val backgroundColorLabel: String = "Background Color",
    val backgroundOpacityLabel: String = "Background opacity",
    val fontImportLabel: String = "Import font",
    val fontImportHint: String = "",
    val fontImportError: String = "",
    val doneLabel: String = "Done",
    val fontRemoveLabel: String = "Remove {name}",
    val subtitleFontImportFailed: Boolean = false,
    val shadowLabel: String = "Drop shadow",
    val shadowOpacityLabel: String = "Shadow opacity",
    val shadowSizeLabel: String = "Shadow size",
    val outlineBlurLabel: String = "Outline blur",
    val backgroundPerLineLabel: String = "Background per line",
    val audioAmplificationLabel: String = "Amplification",
    val showAudioAmplification: Boolean = false,
    val audioAmplificationDb: Int = 0,
    val nightModeLabel: String = "Night Mode",
    val showNightMode: Boolean = false,
    val nightModeValueLabel: String = "Off",
    val audioDelayLabel: String = "Audio Delay",
    val showAudioDelay: Boolean = false,
    val audioDelayMs: Int = 0,
    val centerMixLabel: String = "Center Mix Level",
    val showCenterMix: Boolean = false,
    val centerMixLevelDb: Int = 0,
    val subtitleFonts: List<PlayerControlSubtitleFont> = emptyList(),
    val noSubtitleLinesFoundLabel: String = "No subtitle lines found",
    val resetDefaultsLabel: String = "Reset Defaults",
    val onLabel: String = "On",
    val offLabel: String = "Off",
)

/** CSS colors for the native controls overlay. See [PlayerControlsState]. */
data class PlayerControlsThemeState(
    val themeAccentColor: String = "#2f6fed",
    val themeAccentGradientColors: List<String> = emptyList(),
    val themeAccentStrongColor: String = "#3c7bff",
    val themeOnAccentColor: String = "#ffffff",
    val themeFocusColor: String = "#9ecaff",
    val themeSelectedSurfaceColor: String = "#26384f",
    val themeSelectedSurfaceHoverColor: String = "#2d4565",
    val themeSelectedRingColor: String = "rgba(47, 111, 237, .35)",
    val themeTimelineFillColor: String = "#ffffff",
    val themeTimelineTrackColor: String = "rgba(255, 255, 255, .3)",
    val themeBufferingColor: String = "#ffffff",
    val themeBufferingTrackColor: String = "rgba(255, 255, 255, .35)",
    val themeControlForegroundColor: String = "#ffffff",
    val themeSurfaceElevatedColor: String = "#16171d",
    val themeSurfaceCardColor: String = "rgba(255, 255, 255, .08)",
    val themeSurfacePopoverColor: String = "rgba(255, 255, 255, .08)",
    val themeTextPrimaryColor: String = "#ffffff",
    val themeTextSecondaryColor: String = "rgba(255, 255, 255, .72)",
    val themeTextMutedColor: String = "rgba(255, 255, 255, .60)",
    val themeBorderDefaultColor: String = "rgba(255, 255, 255, .12)",
    val themeDangerColor: String = "#e5484d",
)

/**
 * Live playback/overlay state: playing, opening, toolbar,
 * skip/next-episode/recommendation prompts. See [PlayerControlsState].
 */
data class PlayerControlsPlaybackState(
    val isPlaying: Boolean = false,
    val isLoading: Boolean = false,
    val isLocked: Boolean = false,
    val lockedOverlayVisible: Boolean = false,
    val controlsVisible: Boolean = true,
    val parentalWarnings: List<ParentalWarning> = emptyList(),
    val showParentalGuide: Boolean = false,
    val showOpeningOverlay: Boolean = false,
    val openingArtwork: String? = null,
    val openingLogo: String? = null,
    val openingTitle: String = "",
    val openingMessage: String? = null,
    val openingProgress: Float? = null,
    val openingNetworkSpeed: String? = null,
    /** Title artwork shown in the header instead of the text title, when enabled and available. */
    val titleLogo: String? = null,
    /** False renders plain controls: no pill backgrounds or backdrop blur. */
    val playerControlGlassEnabled: Boolean = true,
    val showSkipButtons: Boolean = true,
    val showEndTime: Boolean = true,
    /**
     * Customizable player buttons config for the native controls overlay.
     * GAP: controls.js does not consume these yet (JS rendering is a later
     * batch); the Compose controls already honor them.
     */
    val toolbarLayout: PlayerToolbarLayout = PlayerToolbarLayout.Default,
    val legacyTopButtons: LegacyTopButtonLayout = LegacyPlayerButtonLayouts.DefaultTop,
    val legacyBottomButtons: LegacyBottomButtonLayout = LegacyPlayerButtonLayouts.DefaultBottom,
    /** Localized "Ends at {time}" template for the native controls. */
    val endsAtLabelFormat: String = "Ends at {time}",
    /** Localized mid-playback buffering label for the native controls. */
    val bufferingLabel: String = "Buffering…",
    val skipPromptVisible: Boolean = false,
    val skipPromptLabel: String = "Skip",
    val skipPromptStartMs: Long = 0L,
    val skipPromptEndMs: Long = 0L,
    val skipPromptDismissed: Boolean = false,
    val nextEpisodeVisible: Boolean = false,
    val nextEpisodeHeaderLabel: String = "Next episode",
    val nextEpisodeTitle: String = "",
    val nextEpisodeThumbnail: String = "",
    val nextEpisodeThumbnailBlurred: Boolean = false,
    /** Seek-bar thumbnails (opt-in, desktop): overlay may request frames. */
    val seekThumbnailsEnabled: Boolean = false,
    /** JPEG data URL of the frame near the hover/scrub target, or "". */
    val seekThumbnailImage: String = "",
    val seekThumbnailPositionMs: Long = -1L,
    val nextEpisodeStatus: String = "",
    val nextEpisodeActionLabel: String = "Play",
    val nextEpisodePlayable: Boolean = false,
    val nextEpisodeExitLabel: String = "",
    /**
     * End-of-movie More Like This card for the native controls overlay. The overlay
     * mirrors the Compose card: show while [movieRecommendationStage] > 0 and
     * (![movieRecommendationsDismissed] || controls visible), auto-hide after 10s
     * unless controls are visible or stage is 3 (ended). Clicking item i sends the
     * "openMovieRecommendation" event with value i; the close button sends
     * "dismissMovieRecommendations". [movieRecommendationsVisible] is eligibility
     * only (stage reached, items present, setting on, controls unlocked); final
     * visibility is the overlay rule above, so a dismissed card can still return
     * while controls are visible.
     */
    val movieRecommendationsVisible: Boolean = false,
    val movieRecommendationStage: Int = 0,
    val movieRecommendationsDismissed: Boolean = false,
    val movieRecommendationsHeaderLabel: String = "More Like This",
    val movieRecommendationItems: List<PlayerControlRecommendationItem> = emptyList(),
    val showSubmitIntro: Boolean = false,
    val showVideoSettings: Boolean = false,
    val showSources: Boolean = false,
    val showEpisodes: Boolean = false,
    val showExternalPlayer: Boolean = false,
)

/**
 * Panel contents and selections (sources, episodes, subtitles, chapters,
 * disc, quality) plus tokens. See [PlayerControlsState].
 */
data class PlayerControlsPanelState(
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val sourceIsLoading: Boolean = false,
    val sourceFilters: List<PlayerControlFilterItem> = emptyList(),
    val sourceItems: List<PlayerControlSourceItem> = emptyList(),
    val episodeItems: List<PlayerControlEpisodeItem> = emptyList(),
    val episodeSeasons: List<PlayerControlSeasonItem> = emptyList(),
    val episodeStreamsVisible: Boolean = false,
    val episodeStreamsIsLoading: Boolean = false,
    val selectedEpisodeLabel: String = "",
    val episodeStreamFilters: List<PlayerControlFilterItem> = emptyList(),
    val episodeStreamItems: List<PlayerControlSourceItem> = emptyList(),
    val blurUnwatchedEpisodes: Boolean = false,
    val submitIntroSegmentType: String = "intro",
    val submitIntroStartTime: String = "00:00",
    val submitIntroEndTime: String = "00:00",
    val isSubmitIntroSubmitting: Boolean = false,
    val submitIntroStatusMessage: String = "",
    val showP2pConsent: Boolean = false,
    val subtitleActiveTab: String = "BuiltIn",
    val subtitleLanguageItems: List<PlayerControlSubtitleLanguageItem> = emptyList(),
    val subtitleOptionItems: List<PlayerControlSubtitleOptionItem> = emptyList(),
    val selectedSubtitleLanguageKey: String = "__off__",
    val selectedSubtitleOptionId: String = "",
    val addonSubtitleItems: List<PlayerControlAddonSubtitleItem> = emptyList(),
    val isLoadingAddonSubtitles: Boolean = false,
    val selectedAddonSubtitleId: String = "",
    val useCustomSubtitles: Boolean = false,
    val showCustomSubtitleStyleToggle: Boolean = false,
    val customSubtitleStylingEnabled: Boolean = false,
    val subtitleStyle: SubtitleStyleState = SubtitleStyleState.DEFAULT,
    val subtitleDelayMs: Int = 0,
    val hasSelectedAddonSubtitle: Boolean = false,
    val subtitleAutoSyncCapturedPositionMs: Long = -1L,
    val subtitleAutoSyncCues: List<PlayerControlSubtitleCueItem> = emptyList(),
    val subtitleAutoSyncIsLoading: Boolean = false,
    val subtitleAutoSyncErrorMessage: String = "",
    val closeModalsToken: Long = 0L,
    val submitIntroContentKey: String = "",
    val submitIntroSuccessToken: Long = 0L,
    val notificationMessage: String = "",
    val notificationToken: Long = 0L,
    val party: PlayerControlPartyState = PlayerControlPartyState(),
    val badges: List<StreamBadge> = emptyList(),
    val chapters: List<PlayerControlChapter> = emptyList(),
    val chapterTitleEnabled: Boolean = true,
    val chaptersLabel: String = "Chapters",
    val chaptersPanelTitle: String = "Chapters",
    val chapterRemainingTemplate: String = "{time} left",
    /** Blu-ray/DVD titles for the native overlay; empty unless the source is a disc. */
    val discTitles: List<PlayerControlDiscTitleItem> = emptyList(),
    val discTitlesLabel: String = "Disc titles",
    val discTitlesPanelTitle: String = "Disc titles",
    val autoSyncedLabel: String = "Auto synced",
    val subtitleSyncState: String = "",
    val subtitleSyncStateLabel: String = "",
    val subtitleSyncStatusTitle: String = "Auto sync status",
    val streamInfoLabel: String = "Stream info",
    val streamInfoSections: List<PlayerControlInfoSection> = emptyList(),
    val qualityLabel: String = "Quality",
    val qualityPanelTitle: String = "Quality",
    val showQuality: Boolean = false,
    val qualityItems: List<PlayerControlQualityItem> = emptyList(),
)

data class PlayerControlRecommendationItem(
    val id: String = "",
    val type: String = "",
    val title: String = "",
    val poster: String = "",
)

data class PlayerControlQualityItem(
    val id: String = "",
    val label: String = "",
    val detail: String = "",
    val isSelected: Boolean = false,
)

data class PlayerControlFilterItem(
    val id: String = "",
    val label: String = "",
    val isSelected: Boolean = false,
    val isLoading: Boolean = false,
    val hasError: Boolean = false,
)

data class PlayerControlSeasonItem(
    val season: Int = 0,
    val label: String = "",
    val isSelected: Boolean = false,
)

data class PlayerControlSourceBadgeItem(
    val name: String = "",
    val imageURL: String = "",
    val tagColor: String = "",
    val tagStyle: String = "",
    val borderColor: String = "",
)

data class PlayerControlSourceItem(
    val index: Int = 0,
    val filterId: String = "",
    val label: String = "",
    val subtitle: String = "",
    val addonName: String = "",
    val addonLogo: String = "",
    val showAddonLogo: Boolean = false,
    val isCurrent: Boolean = false,
    val isEnabled: Boolean = true,
    val badges: List<PlayerControlSourceBadgeItem> = emptyList(),
    val formattedSize: String = "",
    val badgePlacement: String = "BOTTOM",
)

data class PlayerControlEpisodeItem(
    val index: Int = 0,
    val id: String = "",
    val title: String = "",
    val code: String = "",
    val overview: String = "",
    val thumbnail: String = "",
    val released: String = "",
    val season: Int = 0,
    val episode: Int = 0,
    val isCurrent: Boolean = false,
    val isWatched: Boolean = false,
)

data class PlayerControlAddonSubtitleItem(
    val index: Int = 0,
    val id: String = "",
    val display: String = "",
    val language: String = "",
    val languageLabel: String = "",
    val addonName: String = "",
    val isSelected: Boolean = false,
)

data class PlayerControlSubtitleLanguageItem(
    val key: String = "",
    val label: String = "",
    val count: Int = 0,
    val isSelected: Boolean = false,
)

data class PlayerControlSubtitleOptionItem(
    val id: String = "",
    val languageKey: String = "",
    val kind: String = "",
    val index: Int = 0,
    val sourceLabel: String = "",
    val title: String = "",
    val metadata: String = "",
    val formatBadge: String = "",
    val isSelected: Boolean = false,
    val isAutoSynced: Boolean = false,
)

data class PlayerControlSubtitleCueItem(
    val index: Int = 0,
    val timeMs: Long = 0L,
    val timeLabel: String = "",
    val text: String = "",
)

/**
 * Headers ultimately come from addon/playlist content and are joined into
 * mpv's `http-header-fields` (`"Name: value"` lines) or handed to HTTP
 * clients. A CR/LF/control-bearing value (e.g. M3U `%0D%0A` decoded) would
 * inject arbitrary extra headers, and hop-by-hop/framing headers
 * (Host/Content-Length/Connection/Transfer-Encoding/Range) let a stream
 * redefine the request. Keep only RFC 7230 token names with control-free
 * values; drop the framing set outright (security S6).
 */
private val forbiddenPlaybackHeaders = setOf(
    "host", "content-length", "connection", "transfer-encoding",
    "range", "te", "trailer", "upgrade", "proxy-connection",
)

internal fun isSafePlaybackHeader(name: String, value: String): Boolean {
    if (name.isEmpty() || name.length > 128 || value.isEmpty() || value.length > 8192) return false
    if (name.lowercase() in forbiddenPlaybackHeaders) return false
    if (!name.all { it.isLetterOrDigit() || it in "!#\$%&'*+-.^_`|~" }) return false
    return value.none { it.code < 0x20 || it.code == 0x7f }
}

internal fun sanitizePlaybackHeaders(headers: Map<String, String>?): Map<String, String> {
    val rawHeaders = headers ?: return emptyMap()
    if (rawHeaders.isEmpty()) return emptyMap()

    val sanitized = LinkedHashMap<String, String>(rawHeaders.size)
    rawHeaders.forEach { (rawKey, rawValue) ->
        val key = rawKey.trim()
        val value = rawValue.trim()
        if (!isSafePlaybackHeader(key, value)) return@forEach
        sanitized[key] = value
    }
    return sanitized
}

internal fun sanitizePlaybackResponseHeaders(headers: Map<String, String>?): Map<String, String> =
    sanitizePlaybackHeaders(headers)

/**
 * Scheme allowlist for anything handed to mpv `loadfile`/`sub-add`/
 * `audio-add`: exotic mpv/FFmpeg schemes (`edl:`, `concat:`, `avdevice:`,
 * `lavf:`, `fd:`...) from playlist/addon content must never reach the
 * player. Local paths (downloads, drive-letter paths) and `file:` stay
 * allowed — they are how legit local playback arrives; the lavf protocol
 * whitelist (see mpvDemuxerLavfOptions) keeps a *remote* playlist from
 * referencing local files for its segments.
 */
internal fun isAllowedMpvPlaybackSource(url: String): Boolean {
    val trimmed = url.trim()
    if (trimmed.isEmpty() || trimmed.length > 16384) return false
    if (trimmed.any { it.code < 0x20 || it.code == 0x7f }) return false
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd < 0) {
        // No authority: a bare "scheme:" prefix is rejected; a local path
        // has no colon, or only a drive-letter colon.
        val colon = trimmed.indexOf(':')
        if (colon < 0) return true
        val slash = trimmed.indexOfFirst { it == '/' || it == '\\' }
        if (slash in 0 until colon) return true
        return colon == 1 && trimmed[0].isLetter()
    }
    return when (trimmed.substring(0, schemeEnd).lowercase()) {
        "http", "https", "rtsp", "rtsps", "rtmp", "rtmps", "udp", "rtp", "file" -> true
        else -> false
    }
}

@Composable
expect fun PlatformPlayerSurface(
    sourceUrl: String,
    sourceAudioUrl: String? = null,
    sourceHeaders: Map<String, String> = emptyMap(),
    sourceResponseHeaders: Map<String, String> = emptyMap(),
    // ClearKey DRM pairs (`kid:key,kid:key`, hex) of the stream, or null.
    clearKeys: String? = null,
    externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle> = emptyList(),
    streamType: String? = null,
    useYoutubeChunkedPlayback: Boolean = false,
    modifier: Modifier = Modifier,
    playWhenReady: Boolean = true,
    initialPositionMs: Long? = null,
    initialProgressFraction: Float? = null,
    initialPositionRequestKey: String? = null,
    resizeMode: PlayerResizeMode = PlayerResizeMode.Fit,
    playbackEngine: AndroidPlaybackEngine? = null,
    useNativeController: Boolean = false,
    playerControlsState: PlayerControlsState = PlayerControlsState(),
    onPlayerControlsAction: (PlayerControlsAction) -> Boolean = { false },
    onPlayerControlsEvent: (String, Double) -> Boolean = { _, _ -> false },
    onPlayerControlsScrubChange: (Long) -> Boolean = { false },
    onPlayerControlsScrubFinished: (Long) -> Boolean = { false },
    onInitialPositionHandled: (key: String, handled: Boolean) -> Unit = { _, _ -> },
    onControllerReady: (PlayerEngineController) -> Unit,
    onSnapshot: (PlayerPlaybackSnapshot) -> Unit,
    onError: (String?) -> Unit,
    sourceAvailable: Boolean = true,
)
