const root = document.getElementById("playerRoot");
const seek = document.getElementById("seek");
const seekThumbnailCard = document.getElementById("seekThumbnailCard");
const seekThumbnailImage = document.getElementById("seekThumbnailImage");
const seekThumbnailTime = document.getElementById("seekThumbnailTime");
// Scrub resolution: 0..100000 is ~72ms/step on a 2h film (was 0..1000,
// ~7s/step). Keep in sync with max= in controls.html. Arrow keys on the
// focused slider are intercepted in the keydown handler (a native step
// would now be a sub-100ms seek), so step=1 only quantizes drags.
const SEEK_RANGE_MAX = 100000;
const positionLabel = document.getElementById("position");
const durationLabel = document.getElementById("duration");
const timeLabel = document.getElementById("timeLabel");
const volumeControl = document.getElementById("volumeControl");
const volumeButton = document.getElementById("volumeButton");
const volumeIcon = document.getElementById("volumeIcon");
const volumeSlider = document.getElementById("volumeSlider");
const bufferingStatus = document.getElementById("bufferingStatus");
const bufferingLabel = document.getElementById("bufferingLabel");
const playbackError = document.getElementById("playbackError");
const playbackErrorTitle = document.getElementById("playbackErrorTitle");
const playbackErrorMessage = document.getElementById("playbackErrorMessage");
const playbackErrorAction = document.getElementById("playbackErrorAction");
const playbackErrorActionLabel = document.getElementById("playbackErrorActionLabel");
const pauseMetadataOverlay = document.getElementById("pauseMetadataOverlay");
const pauseWatchingLabel = document.getElementById("pauseWatchingLabel");
const pauseLogo = document.getElementById("pauseLogo");
const pauseTitle = document.getElementById("pauseTitle");
const pauseEpisodeInfo = document.getElementById("pauseEpisodeInfo");
const pauseEpisodeTitle = document.getElementById("pauseEpisodeTitle");
const pauseDescription = document.getElementById("pauseDescription");
const toggle = document.getElementById("toggle");
const toggleIcon = document.getElementById("toggleIcon");
const toggleLabel = document.getElementById("toggleLabel");
const seekBackButton = document.getElementById("seekBackButton");
const seekBackLabel = document.getElementById("seekBackLabel");
const seekForwardButton = document.getElementById("seekForwardButton");
const seekForwardLabel = document.getElementById("seekForwardLabel");
const nextEpisodeButton = document.getElementById("nextEpisodeButton");
const nextEpisodeButtonLabel = document.getElementById("nextEpisodeButtonLabel");
const fullscreenButton = document.getElementById("fullscreenButton");
const externalPlayerButton = document.getElementById("externalPlayerButton");
const pipButton = document.getElementById("pipButton");
const fullscreenIcon = document.getElementById("fullscreenIcon");
const title = document.getElementById("title");
const titleLogo = document.getElementById("titleLogo");
const endsAtLabel = document.getElementById("endsAtLabel");
const episode = document.getElementById("episode");
const streamTitle = document.getElementById("streamTitle");
const providerName = document.getElementById("providerName");
const playerBadges = document.getElementById("playerBadges");
const resizeLabel = document.getElementById("resizeLabel");
const speedLabel = document.getElementById("speedLabel");
const subtitlesLabel = document.getElementById("subtitlesLabel");
const audioLabel = document.getElementById("audioLabel");
const sourcesLabel = document.getElementById("sourcesLabel");
const episodesLabel = document.getElementById("episodesLabel");
const submitIntroButton = document.getElementById("submitIntroButton");
const videoSettingsButton = document.getElementById("videoSettingsButton");
const backButton = document.getElementById("backButton");
const openingOverlay = document.getElementById("openingOverlay");
const openingArtwork = document.getElementById("openingArtwork");
const openingBackButton = document.getElementById("openingBackButton");
const openingFullscreenButton = document.getElementById("openingFullscreenButton");
const openingFullscreenIcon = document.getElementById("openingFullscreenIcon");
const openingLogoSlot = document.getElementById("openingLogoSlot");
const openingLogoBase = document.getElementById("openingLogoBase");
const openingLogoFillClip = document.getElementById("openingLogoFillClip");
const openingLogoFill = document.getElementById("openingLogoFill");
const openingTitle = document.getElementById("openingTitle");
const openingSpinner = document.getElementById("openingSpinner");
const openingLoadingIndicator = window.createLoadingIndicator(openingSpinner);
const bufferingLoadingIndicator = window.createLoadingIndicator(bufferingStatus.querySelector("canvas"));
const openingStatus = document.getElementById("openingStatus");
const openingMessage = document.getElementById("openingMessage");
const openingNetworkSpeed = document.getElementById("openingNetworkSpeed");
const openingProgressTrack = document.getElementById("openingProgressTrack");
const openingProgressBar = document.getElementById("openingProgressBar");
const parentalGuide = document.getElementById("parentalGuide");
const parentalGuideLine = document.getElementById("parentalGuideLine");
const parentalGuideList = document.getElementById("parentalGuideList");
const skipPrompt = document.getElementById("skipPrompt");
const skipPromptLabel = document.getElementById("skipPromptLabel");
const skipPromptProgress = document.getElementById("skipPromptProgress");
const nextEpisodeCard = document.getElementById("nextEpisodeCard");
const nextEpisodeThumb = document.getElementById("nextEpisodeThumb");
const nextEpisodeHeader = document.getElementById("nextEpisodeHeader");
const nextEpisodeTitle = document.getElementById("nextEpisodeTitle");
const nextEpisodeStatus = document.getElementById("nextEpisodeStatus");
const nextEpisodeAction = document.getElementById("nextEpisodeAction");
const nextEpisodeExit = document.getElementById("nextEpisodeExit");
const nextEpisodeExitLabel = document.getElementById("nextEpisodeExitLabel");
const movieRecommendationsCard = document.getElementById("movieRecommendationsCard");
const movieRecommendationsHeader = document.getElementById("movieRecommendationsHeader");
const movieRecommendationsDismiss = document.getElementById("movieRecommendationsDismiss");
const movieRecommendationsList = document.getElementById("movieRecommendationsList");
const sourcesButton = document.getElementById("sourcesButton");
const customizeButtonsButton = document.getElementById("customizeButtonsButton");
const customizeButtonsLabel = document.getElementById("customizeButtonsLabel");
const episodesButton = document.getElementById("episodesButton");
const chaptersButton = document.getElementById("chaptersButton");
const chaptersLabel = document.getElementById("chaptersLabel");
const chapterTitle = document.getElementById("chapterTitle");
const chapterMarks = document.getElementById("chapterMarks");
const chaptersModal = document.getElementById("chaptersModal");
const streamInfoButton = document.getElementById("streamInfoButton");
const headerActions = document.querySelector(".header-actions");
const actionRow = document.querySelector(".action-row");
const actionPill = document.querySelector(".action-pill");
const overflowToggleButton = document.getElementById("overflowToggleButton");
const overflowToggleLabel = document.getElementById("overflowToggleLabel");
const streamInfoLabel = document.getElementById("streamInfoLabel");
const streamInfoModal = document.getElementById("streamInfoModal");
const streamInfoContent = document.getElementById("streamInfoContent");
const chaptersPanelTitle = document.getElementById("chaptersPanelTitle");
const chaptersCloseButton = document.getElementById("chaptersCloseButton");
const chapterList = document.getElementById("chapterList");
const discTitlesButton = document.getElementById("discTitlesButton");
const discTitlesLabel = document.getElementById("discTitlesLabel");
const discTitlesModal = document.getElementById("discTitlesModal");
const discTitlesPanelTitle = document.getElementById("discTitlesPanelTitle");
const discTitlesCloseButton = document.getElementById("discTitlesCloseButton");
const discTitleList = document.getElementById("discTitleList");
const audioModal = document.getElementById("audioModal");
const subtitleModal = document.getElementById("subtitleModal");
const speedModal = document.getElementById("speedModal");
const qualityButton = document.getElementById("qualityButton");
const qualityLabel = document.getElementById("qualityLabel");
const qualityModal = document.getElementById("qualityModal");
const castButton = document.getElementById("castButton");
const shortcutHelpModal = document.getElementById("shortcutHelpModal");
const shortcutHelpCloseButton = document.getElementById("shortcutHelpCloseButton");
const qualityPanelTitle = document.getElementById("qualityPanelTitle");
const qualityOptionList = document.getElementById("qualityOptionList");
const speedOptionList = document.getElementById("speedOptionList");
const speedPanelTitle = document.getElementById("speedPanelTitle");
const audioPanelTitle = document.getElementById("audioPanelTitle");
const audioTrackList = document.getElementById("audioTrackList");
const subtitleTrackList = document.getElementById("subtitleTrackList");
const subtitlePanelTitle = document.getElementById("subtitlePanelTitle");
const subtitleSyncStatus = document.getElementById("subtitleSyncStatus");
const subtitleLanguageRailTitle = document.getElementById("subtitleLanguageRailTitle");
const subtitleOptionsRailTitle = document.getElementById("subtitleOptionsRailTitle");
const subtitleStyleRail = document.getElementById("subtitleStyleRail");
const subtitleStyleRailTitle = document.getElementById("subtitleStyleRailTitle");
const addonSubtitleList = document.getElementById("addonSubtitleList");
const subtitleStylePanel = document.getElementById("subtitleStylePanel");
const customSubtitleStyleSection = document.getElementById("customSubtitleStyleSection");
const customSubtitleStyleLabel = document.getElementById("customSubtitleStyleLabel");
const customSubtitleStyleToggle = document.getElementById("customSubtitleStyleToggle");
const subtitleDelayLabel = document.getElementById("subtitleDelayLabel");
const subtitleDelayMinus = document.getElementById("subtitleDelayMinus");
const subtitleDelayValue = document.getElementById("subtitleDelayValue");
const subtitleDelayPlus = document.getElementById("subtitleDelayPlus");
const subtitleDelayReset = document.getElementById("subtitleDelayReset");
const autoSyncLabel = document.getElementById("autoSyncLabel");
const syncByEarLabel = document.getElementById("syncByEarLabel");
const syncByEarHint = document.getElementById("syncByEarHint");
const syncByEarHeard = document.getElementById("syncByEarHeard");
const syncByEarSaw = document.getElementById("syncByEarSaw");
const autoSyncReload = document.getElementById("autoSyncReload");
const autoSyncCapture = document.getElementById("autoSyncCapture");
const autoSyncStatus = document.getElementById("autoSyncStatus");
const autoSyncCueList = document.getElementById("autoSyncCueList");
const fontSizeLabel = document.getElementById("fontSizeLabel");
const fontSizeMinus = document.getElementById("fontSizeMinus");
const fontSizeValue = document.getElementById("fontSizeValue");
const fontSizePlus = document.getElementById("fontSizePlus");
const outlineLabel = document.getElementById("outlineLabel");
const outlineToggle = document.getElementById("outlineToggle");
const subtitleFontLabel = document.getElementById("subtitleFontLabel");
const subtitleFontRow = document.getElementById("subtitleFontRow");
const subtitleFontName = document.getElementById("subtitleFontName");
const subtitleFontModal = document.getElementById("subtitleFontModal");
const subtitleFontModalTitle = document.getElementById("subtitleFontModalTitle");
const subtitleFontList = document.getElementById("subtitleFontList");
const subtitleFontHint = document.getElementById("subtitleFontHint");
const subtitleFontError = document.getElementById("subtitleFontError");
const subtitleFontImport = document.getElementById("subtitleFontImport");
const subtitleFontDone = document.getElementById("subtitleFontDone");
const backgroundColorLabel = document.getElementById("backgroundColorLabel");
const backgroundColorSwatches = document.getElementById("backgroundColorSwatches");
const backgroundOpacityLabel = document.getElementById("backgroundOpacityLabel");
const backgroundOpacityValue = document.getElementById("backgroundOpacityValue");
const backgroundOpacityMinus = document.getElementById("backgroundOpacityMinus");
const backgroundOpacityPlus = document.getElementById("backgroundOpacityPlus");
const outlineColorSection = document.getElementById("outlineColorSection");
const shadowOpacitySection = document.getElementById("shadowOpacitySection");
const shadowSizeSection = document.getElementById("shadowSizeSection");
let fontPickerOpen = false;
const shadowLabel = document.getElementById("shadowLabel");
const shadowToggle = document.getElementById("shadowToggle");
const shadowOpacityLabel = document.getElementById("shadowOpacityLabel");
const shadowOpacityValue = document.getElementById("shadowOpacityValue");
const shadowOpacityMinus = document.getElementById("shadowOpacityMinus");
const shadowOpacityPlus = document.getElementById("shadowOpacityPlus");
const shadowSizeLabel = document.getElementById("shadowSizeLabel");
const shadowSizeValue = document.getElementById("shadowSizeValue");
const shadowSizeMinus = document.getElementById("shadowSizeMinus");
const shadowSizePlus = document.getElementById("shadowSizePlus");
const outlineBlurSection = document.getElementById("outlineBlurSection");
const outlineBlurLabel = document.getElementById("outlineBlurLabel");
const outlineBlurValue = document.getElementById("outlineBlurValue");
const outlineBlurMinus = document.getElementById("outlineBlurMinus");
const outlineBlurPlus = document.getElementById("outlineBlurPlus");
const backgroundPerLineLabel = document.getElementById("backgroundPerLineLabel");
const backgroundPerLineToggle = document.getElementById("backgroundPerLineToggle");
const audioAdjustments = document.getElementById("audioAdjustments");
const audioAmplificationSection = document.getElementById("audioAmplificationSection");
const audioAmplificationLabel = document.getElementById("audioAmplificationLabel");
const audioAmplificationValue = document.getElementById("audioAmplificationValue");
const audioAmplificationMinus = document.getElementById("audioAmplificationMinus");
const audioAmplificationPlus = document.getElementById("audioAmplificationPlus");
const nightModeSection = document.getElementById("nightModeSection");
const nightModeLabel = document.getElementById("nightModeLabel");
const nightModeToggle = document.getElementById("nightModeToggle");
const audioDelaySection = document.getElementById("audioDelaySection");
const audioDelayLabel = document.getElementById("audioDelayLabel");
const audioDelayValue = document.getElementById("audioDelayValue");
const audioDelayMinus = document.getElementById("audioDelayMinus");
const audioDelayPlus = document.getElementById("audioDelayPlus");
const audioDelayReset = document.getElementById("audioDelayReset");
const centerMixSection = document.getElementById("centerMixSection");
const centerMixLabel = document.getElementById("centerMixLabel");
const centerMixValue = document.getElementById("centerMixValue");
const centerMixMinus = document.getElementById("centerMixMinus");
const centerMixPlus = document.getElementById("centerMixPlus");
const centerMixReset = document.getElementById("centerMixReset");
const boldLabel = document.getElementById("boldLabel");
const boldToggle = document.getElementById("boldToggle");
const bottomOffsetLabel = document.getElementById("bottomOffsetLabel");
const bottomOffsetMinus = document.getElementById("bottomOffsetMinus");
const bottomOffsetValue = document.getElementById("bottomOffsetValue");
const bottomOffsetPlus = document.getElementById("bottomOffsetPlus");
const subtitleColorLabel = document.getElementById("subtitleColorLabel");
const subtitleColorSwatches = document.getElementById("subtitleColorSwatches");
const textOpacityLabel = document.getElementById("textOpacityLabel");
const textOpacityMinus = document.getElementById("textOpacityMinus");
const textOpacityValue = document.getElementById("textOpacityValue");
const textOpacityPlus = document.getElementById("textOpacityPlus");
const outlineColorLabel = document.getElementById("outlineColorLabel");
const outlineColorSwatches = document.getElementById("outlineColorSwatches");
const subtitleStyleReset = document.getElementById("subtitleStyleReset");
const sourceModal = document.getElementById("sourceModal");
const sourcePanelTitle = document.getElementById("sourcePanelTitle");
const sourceReloadButton = document.getElementById("sourceReloadButton");
const sourceCloseButton = document.getElementById("sourceCloseButton");
const sourceContextLabel = document.getElementById("sourceContextLabel");
const sourceFilterList = document.getElementById("sourceFilterList");
const sourceList = document.getElementById("sourceList");
const episodesModal = document.getElementById("episodesModal");
const episodeListView = document.getElementById("episodeListView");
const episodeStreamsView = document.getElementById("episodeStreamsView");
const episodesPanelTitle = document.getElementById("episodesPanelTitle");
const episodesCloseButton = document.getElementById("episodesCloseButton");
const seasonFilterList = document.getElementById("seasonFilterList");
const episodeList = document.getElementById("episodeList");
const streamsPanelTitle = document.getElementById("streamsPanelTitle");
const episodeBackButton = document.getElementById("episodeBackButton");
const episodeReloadButton = document.getElementById("episodeReloadButton");
const episodeStreamsCloseButton = document.getElementById("episodeStreamsCloseButton");
const episodeStreamContextLabel = document.getElementById("episodeStreamContextLabel");
const episodeStreamFilterList = document.getElementById("episodeStreamFilterList");
const episodeStreamList = document.getElementById("episodeStreamList");
const submitIntroModal = document.getElementById("submitIntroModal");
const submitIntroPanelTitle = document.getElementById("submitIntroPanelTitle");
const submitIntroCloseButton = document.getElementById("submitIntroCloseButton");
const segmentTypeLabel = document.getElementById("segmentTypeLabel");
const segmentIntroButton = document.getElementById("segmentIntroButton");
const segmentRecapButton = document.getElementById("segmentRecapButton");
const segmentOutroButton = document.getElementById("segmentOutroButton");
const startTimeLabel = document.getElementById("startTimeLabel");
const endTimeLabel = document.getElementById("endTimeLabel");
const submitIntroStartInput = document.getElementById("submitIntroStartInput");
const submitIntroEndInput = document.getElementById("submitIntroEndInput");
const captureStartButton = document.getElementById("captureStartButton");
const captureEndButton = document.getElementById("captureEndButton");
const submitIntroStatus = document.getElementById("submitIntroStatus");
const submitIntroCancelButton = document.getElementById("submitIntroCancelButton");
const submitIntroSubmitButton = document.getElementById("submitIntroSubmitButton");
const p2pConsentModal = document.getElementById("p2pConsentModal");
const p2pConsentTitle = document.getElementById("p2pConsentTitle");
const p2pConsentCloseButton = document.getElementById("p2pConsentCloseButton");
const p2pConsentBody = document.getElementById("p2pConsentBody");
const p2pConsentCancelButton = document.getElementById("p2pConsentCancelButton");
const p2pConsentEnableButton = document.getElementById("p2pConsentEnableButton");
const playerToast = document.getElementById("playerToast");
const playerToastIcon = document.getElementById("playerToastIcon");
const playerToastIconUse = document.getElementById("playerToastIconUse");
const playerToastText = document.getElementById("playerToastText");

let state = {
  title: "",
  episodeText: "",
  streamTitle: "",
  providerName: "",
  pauseOverlayEnabled: false,
  pauseOverlayWatchingLabel: "You're watching",
  pauseOverlayLogo: "",
  pauseOverlayEpisodeInfo: "",
  pauseOverlayEpisodeTitle: "",
  pauseOverlayDescription: "",
  resizeModeLabel: "Fit",
  playbackSpeedLabel: "1x",
  holdToSpeedEnabled: true,
  holdToSpeedValue: 2.0,
  skipBackwardSeconds: 10,
  skipForwardSeconds: 10,
  isFullscreen: false,
  volumeLevel: null,
  subtitlesLabel: "Subs",
  audioLabel: "Audio",
  sourcesLabel: "Sources",
  episodesLabel: "Episodes",
  externalPlayerLabel: "External",
  playLabel: "Play",
  pauseLabel: "Pause",
  closeLabel: "Close player",
  mutedLabel: "",
  volumeLevelLabelFormat: "",
  lockLabel: "Lock player controls",
  muteLabel: "Mute",
  unmuteLabel: "Unmute",
  showRemainingTimeLabel: "Show remaining time",
  showElapsedTimeLabel: "Show elapsed time",
  unlockLabel: "Unlock player controls",
  submitIntroLabel: "Submit Intro",
  videoSettingsLabel: "Video settings",
  playbackErrorTitle: "Playback error",
  playbackErrorMessage: "",
  playbackErrorActionLabel: "Go back",
  sourcesPanelTitle: "Sources",
  episodesPanelTitle: "Episodes",
  streamsPanelTitle: "Streams",
  allFilterLabel: "All",
  reloadLabel: "Reload",
  backLabel: "Back",
  panelCloseLabel: "Close",
  cancelLabel: "Cancel",
  playingLabel: "Playing",
  noStreamsLabel: "No streams found",
  noEpisodesLabel: "No episodes available",
  submitIntroPanelTitle: "Submit Timestamps",
  submitIntroSegmentTypeLabel: "SEGMENT TYPE",
  submitIntroSegmentIntroLabel: "Intro",
  submitIntroSegmentRecapLabel: "Recap",
  submitIntroSegmentOutroLabel: "Outro",
  submitIntroStartTimeLabel: "START TIME (MM:SS)",
  submitIntroEndTimeLabel: "END TIME (MM:SS)",
  submitIntroCaptureLabel: "Capture",
  submitIntroSubmitLabel: "Submit",
  p2pConsentTitle: "P2P Streaming",
  p2pConsentBody: "",
  p2pConsentEnableLabel: "Enable P2P",
  p2pConsentCancelLabel: "Cancel",
  speedPanelTitle: "Playback Speed",
  audioTracksPanelTitle: "Audio Tracks",
  noAudioTracksLabel: "No audio tracks available",
  subtitlesPanelTitle: "Subtitles",
  subtitleLanguagesLabel: "Languages",
  subtitleBuiltInTabLabel: "Built-in",
  subtitleAddonsTabLabel: "Addons",
  subtitleStyleTabLabel: "Style",
  customSubtitleStyleLabel: "Customize ASS/SSA styling",
  forcedLabel: "Forced",
  noneLabel: "None",
  noSubtitlesLabel: "No subtitles found",
  subtitleDelayLabel: "Subtitle Delay",
  syncByEarLabel: "Sync by ear",
  syncByEarHint: "",
  syncByEarHeardLabel: "Heard",
  syncByEarSawLabel: "Saw",
  syncByEarHeardCaptured: false,
  syncByEarSawCaptured: false,
  resetLabel: "Reset",
  autoSyncLabel: "Auto Sync",
  reloadSmallLabel: "Reload",
  captureLineLabel: "Capture",
  selectAddonSubtitleFirstLabel: "Select an addon subtitle first",
  loadingSubtitleLinesLabel: "Loading subtitle lines...",
  fontSizeLabel: "Font Size",
  outlineLabel: "Outline",
  boldLabel: "Bold",
  bottomOffsetLabel: "Bottom Offset",
  colorLabel: "Color",
  textOpacityLabel: "Text Opacity",
  outlineColorLabel: "Outline Color",
  fontLabel: "Font",
  backgroundColorLabel: "Background Color",
  backgroundOpacityLabel: "Background opacity",
  fontImportLabel: "Import font",
  fontImportHint: "",
  fontImportError: "",
  doneLabel: "Done",
  fontRemoveLabel: "Remove {name}",
  subtitleFontImportFailed: false,
  shadowLabel: "Drop shadow",
  outlineBlurLabel: "Outline blur",
  backgroundPerLineLabel: "Background per line",
  audioAmplificationLabel: "Amplification",
  showAudioAmplification: false,
  audioAmplificationDb: 0,
  nightModeLabel: "Night Mode",
  showNightMode: false,
  nightModeValueLabel: "Off",
  audioDelayLabel: "Audio Delay",
  showAudioDelay: false,
  audioDelayMs: 0,
  centerMixLabel: "Center Mix Level",
  showCenterMix: false,
  centerMixLevelDb: 0,
  shadowOpacityLabel: "Shadow opacity",
  shadowSizeLabel: "Shadow size",
  subtitleFonts: [],
  noSubtitleLinesFoundLabel: "No subtitle lines found",
  resetDefaultsLabel: "Reset Defaults",
  onLabel: "On",
  offLabel: "Off",
  themeAccentColor: "#2f6fed",
  themeAccentGradientColors: [],
  themeAccentStrongColor: "#3c7bff",
  themeOnAccentColor: "#fff",
  themeFocusColor: "#9ecaff",
  themeSelectedSurfaceColor: "#26384f",
  themeSelectedSurfaceHoverColor: "#2d4565",
  themeSelectedRingColor: "rgba(47, 111, 237, .35)",
  themeTimelineFillColor: "#fff",
  themeTimelineTrackColor: "rgba(255, 255, 255, .3)",
  themeBufferingColor: "#fff",
  themeBufferingTrackColor: "rgba(255, 255, 255, .35)",
  themeControlForegroundColor: "#fff",
  themeSurfaceElevatedColor: "#16171d",
  themeSurfaceCardColor: "rgba(255, 255, 255, .08)",
  themeSurfacePopoverColor: "rgba(255, 255, 255, .08)",
  themeTextPrimaryColor: "#fff",
  themeTextSecondaryColor: "rgba(255, 255, 255, .72)",
  themeTextMutedColor: "rgba(255, 255, 255, .6)",
  themeBorderDefaultColor: "rgba(255, 255, 255, .12)",
  themeDangerColor: "#e5484d",
  isPlaying: false,
  isLoading: true,
  pipLabel: "",
  isInPip: false,
  controlsVisible: true,
  parentalWarnings: [],
  showParentalGuide: false,
  showOpeningOverlay: false,
  openingArtwork: "",
  openingLogo: "",
  openingTitle: "",
  openingMessage: "",
  openingNetworkSpeed: "",
  titleLogo: "",
  playerControlGlassEnabled: true,
  performanceMode: false,
  showSkipButtons: true,
  showEndTime: true,
  // Customizable player buttons (see applyButtonLayout). Null/absent keeps
  // the current native layout; Kotlin sends toolbarButtons
  // [{id, placement: "bar"|"overflow"|"hidden"}], legacyTopButtons /
  // legacyBottomButtons [{id, visible}] and toolbarAlignment
  // "left"|"center"|"right".
  toolbarAlignment: "left",
  toolbarButtons: null,
  legacyTopButtons: null,
  legacyBottomButtons: null,
  moreControlsLabel: "",
  fewerControlsLabel: "",
  endsAtLabelFormat: "Ends at {time}",
  bufferingLabel: "Buffering…",
  openingProgress: null,
  skipPromptVisible: false,
  skipPromptLabel: "Skip",
  skipPromptStartMs: 0,
  skipPromptEndMs: 0,
  skipPromptDismissed: false,
  nextEpisodeVisible: false,
  nextEpisodeHeaderLabel: "Next episode",
  nextEpisodeTitle: "",
  nextEpisodeThumbnail: "",
  nextEpisodeThumbnailBlurred: false,
  seekThumbnailsEnabled: false,
  seekThumbnailImage: "",
  seekThumbnailPositionMs: -1,
  nextEpisodeStatus: "",
  nextEpisodeActionLabel: "Play",
  nextEpisodePlayable: false,
  nextEpisodeExitLabel: "",
  movieRecommendationsVisible: false,
  movieRecommendationStage: 0,
  movieRecommendationsDismissed: false,
  movieRecommendationsHeaderLabel: "More Like This",
  movieRecommendationItems: [],
  showSubmitIntro: false,
  showVideoSettings: false,
  customizeButtonsLabel: "Player buttons",
  showSources: false,
  showEpisodes: false,
  showExternalPlayer: false,
  durationMs: 0,
  positionMs: 0,
  bufferedPositionMs: 0,
  audioTracks: [],
  subtitleTracks: [],
  sourceIsLoading: false,
  sourceFilters: [],
  sourceItems: [],
  episodeItems: [],
  episodeSeasons: [],
  episodeStreamsVisible: false,
  episodeStreamsIsLoading: false,
  selectedEpisodeLabel: "",
  episodeStreamFilters: [],
  episodeStreamItems: [],
  blurUnwatchedEpisodes: false,
  submitIntroSegmentType: "intro",
  submitIntroStartTime: "00:00",
  submitIntroEndTime: "00:00",
  isSubmitIntroSubmitting: false,
  submitIntroStatusMessage: "",
  showP2pConsent: false,
  subtitleActiveTab: "BuiltIn",
  subtitleLanguageItems: [],
  subtitleOptionItems: [],
  selectedSubtitleLanguageKey: "__off__",
  selectedSubtitleOptionId: "",
  addonSubtitleItems: [],
  isLoadingAddonSubtitles: false,
  selectedAddonSubtitleId: "",
  useCustomSubtitles: false,
  showCustomSubtitleStyleToggle: false,
  customSubtitleStylingEnabled: false,
  subtitleDelayMs: 0,
  hasSelectedAddonSubtitle: false,
  subtitleAutoSyncCapturedPositionMs: -1,
  subtitleAutoSyncCues: [],
  subtitleAutoSyncIsLoading: false,
  subtitleAutoSyncErrorMessage: "",
  subtitleStyle: {
    textColor: "#FFFFFFFF",
    outlineColor: "#FF000000",
    backgroundColor: "#00000000",
    outlineEnabled: true,
    bold: false,
    fontSizeSp: 18,
    bottomOffset: 20,
    fontId: "default",
    shadowEnabled: false,
    shadowOpacity: 75,
    shadowSize: 2,
    outlineBlur: 0,
    backgroundPerLine: true,
  },
  subtitleColorSwatches: [],
  subtitleOutlineColorSwatches: [],
  closeModalsToken: 0,
  submitIntroContentKey: "",
  notificationMessage: "",
  notificationToken: 0,
  submitIntroSuccessToken: 0,
  badges: [],
  chapters: [],
  chapterTitleEnabled: true,
  chaptersLabel: "Chapters",
  chaptersPanelTitle: "Chapters",
  chapterRemainingTemplate: "{time} left",
  discTitles: [],
  discTitlesLabel: "Disc titles",
  discTitlesPanelTitle: "Disc titles",
  autoSyncedLabel: "Auto synced",
  subtitleSyncState: "",
  subtitleSyncStateLabel: "",
  subtitleSyncStatusTitle: "Auto sync status",
  streamInfoLabel: "Stream info",
  qualityLabel: "Quality",
  qualityPanelTitle: "Quality",
  showQuality: false,
  castAvailable: false,
  castDeviceName: "",
  castLabel: "Cast",
  isLiveTv: false,
  qualityItems: [],
  streamInfoSections: [],
  party: {},
};
let isScrubbing = false;
let scrubPositionMs = 0;
// Pending-seek guard (C3): after a scrub/fine seek lands, native ticks keep
// reporting the pre-seek position until mpv catches up. Remember the target
// so those ticks cannot snap the bar back; cleared once a tick lands within
// 1s of the target (mirroring the Kotlin hold), on expiry, or after a hard
// cap while a rebuffer keeps extending the window.
let pendingSeekTargetMs = null;
let pendingSeekFromMs = 0;
let pendingSeekUntilMs = 0;
let pendingSeekDeadlineMs = 0;
let tapTimer = 0;
let activeModal = "";
let pressedButton = null;
let focusedActionCommand = "";
let sourceFilterId = "";
let sourceVirtualKey = "";
let sourceVirtualItems = [];
let sourceVirtualHeights = [];
let sourceVirtualOffsets = [];
let sourceVirtualTotalHeight = 0;
let sourceVirtualSpacer = null;
let sourceVirtualRenderRaf = 0;
let appliedRememberedVolume = false;
let rememberedEpisodeSeason = null;
let currentEpisodeStreamItems = [];
let currentEpisodeItems = [];
let selectedEpisodeSeason = null;
let episodeStreamFilterId = "";
let activeSubtitleLanguageKey = "";
let pendingSubtitleOptionId = "";
let pendingIsPlaying = null;
let pendingPlaybackTimer = 0;
let lastNativeIsPlaying = true;
let suppressNextPointerToggleClick = false;
let pendingCustomSubtitleStyling = null;
let pendingCustomSubtitleStylingTimer = 0;
const clearPendingCustomSubtitleStyling = () => {
  pendingCustomSubtitleStyling = null;
  window.clearTimeout(pendingCustomSubtitleStylingTimer);
  pendingCustomSubtitleStylingTimer = 0;
};
let pendingSpeedIndex = null;
let pendingSpeedTimer = 0;
let submitIntroDraft = {
  contentKey: "",
  segmentType: "intro",
  startTime: "00:00",
  endTime: "00:00",
  status: "",
};
let hasReceivedPlayerControls = false;
let parentalGuideRunId = 0;
let parentalGuideStartedKey = "";
let parentalGuideCompletedKey = "";
let skipPromptKey = "";
let skipPromptWasDismissed = false;
let skipPromptAutoHidden = false;
let skipPromptAutoHideTimer = 0;
let skipPromptAutoHideActive = false;
let movieRecommendationsStageSeen = 0;
let movieRecommendationsAutoHidden = false;
let movieRecommendationsAutoHideTimer = 0;
let movieRecommendationsItemsKey = null;
let pauseMetadataReady = false;
let pauseMetadataTimer = 0;
let pauseMetadataEligibilityKey = "";
let chromeAutoHideTimer = 0;
let chromeAutoHideKey = "";
let chromeAutoHideActivity = 0;
let chromeInteractionLastNotedAt = 0;
let isChromePointerInside = false;
let isChromePointerDown = false;
let isChromeFocusInside = false;
let nativeViewportTimer = 0;
let playerToastTimer = 0;
let playerToastToken = 0;
let pendingSettingToastCommand = "";
let pendingSettingToastToken = 0;
let timeLabelShowRemaining = false;
let isPipLocked = false;
const pipLockButton = document.getElementById("pipLockButton");
const pipLockOverlay = document.getElementById("pipLockOverlay");
const pipLockBadge = document.getElementById("pipLockBadge");
const pipLockLabel = () => String(state.lockLabel || "Lock player controls").trim();
const pipUnlockLabel = () => String(state.unlockLabel || "Unlock player controls").trim();
const setTextContent = (element, text) => {
  const value = String(text ?? "");
  const only = element.firstChild;
  if (only && only === element.lastChild && only.nodeType === 3) {
    if (only.data !== value) only.data = value;
  } else if (value || only) {
    element.textContent = value;
  }
};

const setAttr = (element, name, value) => {
  const text = String(value);
  if (element.getAttribute(name) !== text) element.setAttribute(name, text);
};

const syncPipLockLabels = () => {
  const lockLabel = isPipLocked ? pipUnlockLabel() : pipLockLabel();
  if (pipLockButton) {
    setAttr(pipLockButton, "aria-label", lockLabel);
    setAttr(pipLockButton, "title", lockLabel);
  }
  if (pipLockBadge) {
    const unlockLabel = pipUnlockLabel();
    setAttr(pipLockBadge, "aria-label", unlockLabel);
    setAttr(pipLockBadge, "title", unlockLabel);
  }
};
const setPipLocked = locked => {
  isPipLocked = locked;
  if (locked && document.body.style.cursor && document.body.style.cursor.includes("resize")) {
    document.body.style.cursor = "";
  }
  root.classList.toggle("pip-locked", locked);
  if (pipLockButton) {
    pipLockButton.setAttribute("aria-pressed", String(locked));
    const useEl = pipLockButton.querySelector("use");
    if (useEl) useEl.setAttribute("href", locked ? "#icon-lock-open" : "#icon-lock");
  }
  if (pipLockOverlay) {
    pipLockOverlay.setAttribute("aria-hidden", "true");
  }
  if (pipLockBadge) {
    pipLockBadge.hidden = !locked;
  }
  syncPipLockLabels();
};
const prefersReducedMotion = window.matchMedia &&
  window.matchMedia("(prefers-reduced-motion: reduce)").matches;
const modalTransitionMs = prefersReducedMotion ? 1 : 240;
const chromeAutoHideDelayMs = 3500;
const chromeActivityThrottleMs = 300;

// Performance-mode signal from Kotlin (performanceMode in the controls JSON,
// sourced from PerformanceSettingsRepository). Drops backdrop blur and the
// decorative infinite animations (opening drift/pulse, image shimmer) that
// otherwise run at full cost on low-end GPUs. Injected from JS because
// controls.css has no perf-mode rules yet; the class is toggled as well so
// CSS can take over later. Functional transitions (skip-prompt progress,
// modal fades) are deliberately untouched, as are loading spinners.
let perfModeStyleEl = null;
let appliedPerformanceMode = null;
const applyPerformanceMode = () => {
  const enabled = state.performanceMode === true;
  if (enabled === appliedPerformanceMode) return;
  appliedPerformanceMode = enabled;
  root.classList.toggle("perf-mode", enabled);
  if (enabled && !perfModeStyleEl) {
    perfModeStyleEl = document.createElement("style");
    perfModeStyleEl.textContent = [
      ".player.perf-mode *, .player.perf-mode *::before, .player.perf-mode *::after { backdrop-filter: none !important; -webkit-backdrop-filter: none !important; will-change: auto !important; }",
      ".player.perf-mode .opening-artwork, .player.perf-mode .opening-logo, .player.perf-mode .opening-title { animation: none !important; }",
      ".player.perf-mode .image-loading::before, .player.perf-mode .opening-overlay::before { animation: none !important; }",
      ".player.perf-mode .opening-artwork, .player.perf-mode .opening-logo, .player.perf-mode .next-episode-thumb img, .player.perf-mode .episode-thumb img { filter: none !important; }",
    ].join("\n");
    document.head.appendChild(perfModeStyleEl);
  } else if (!enabled && perfModeStyleEl) {
    perfModeStyleEl.remove();
    perfModeStyleEl = null;
  }
};
const playerToastDurationMs = 1400;
const chromeInteractionSelector = [
  "button",
  "input",
  "textarea",
  "select",
  "[contenteditable='true']",
  ".header-actions",
  ".center-controls",
  ".progress",
  ".modal-layer",
  ".skip-prompt",
  ".next-episode-card",
  ".movie-recommendations-card",
].join(",");

const send = (type, value = 0) => {
  const bridge = window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.player;
  if (bridge) {
    bridge.postMessage({ type, value });
    return;
  }
  const webViewBridge = window.chrome && window.chrome.webview;
  if (webViewBridge) webViewBridge.postMessage({ type, value });
};

const syncFullscreenButtons = () => {
  const isFullscreen = Boolean(state.isFullscreen);
  const icon = isFullscreen ? "#icon-fullscreen-exit" : "#icon-fullscreen";
  const label = isFullscreen ? "Exit fullscreen" : "Enter fullscreen";
  if (fullscreenIcon) setAttr(fullscreenIcon, "href", icon);
  if (openingFullscreenIcon) setAttr(openingFullscreenIcon, "href", icon);
  if (fullscreenButton) {
    setAttr(fullscreenButton, "aria-label", label);
    setAttr(fullscreenButton, "title", `${label} (F)`);
  }
  if (openingFullscreenButton) setAttr(openingFullscreenButton, "aria-label", label);
};

const togglePlayerFullscreen = (fromEscape = false) => {
  send("toggleFullscreen", fromEscape ? 1 : 0);
};

const hidePlayerToast = token => {
  if (!playerToast || (token != null && token !== playerToastToken)) return;
  if (isSpeedBoosting) {
    const speedValueFormatted = formatSpeedBoostString(normalizedSpeedBoost());
    showPlayerToast(`${speedValueFormatted}x`, { icon: "icon-speed", persistent: true });
    return;
  }
  playerToast.classList.remove("visible");
  playerToast.setAttribute("aria-hidden", "true");
};

const showPlayerToast = (message, { durationMs = playerToastDurationMs, icon = null, persistent = false } = {}) => {
  const cleanMessage = String(message || "").trim();
  if (!playerToast || !playerToastText || !cleanMessage) return;
  window.clearTimeout(playerToastTimer);
  playerToastToken += 1;
  const token = playerToastToken;
  playerToastText.textContent = cleanMessage;
  if (playerToastIcon && playerToastIconUse) {
    if (icon) {
      playerToastIconUse.setAttribute("href", icon.startsWith("#") ? icon : `#${icon}`);
      playerToastIcon.removeAttribute("hidden");
    } else {
      playerToastIcon.setAttribute("hidden", "hidden");
    }
  }
  playerToast.setAttribute("aria-hidden", "false");
  playerToast.classList.add("visible");
  if (!persistent && durationMs > 0) {
    playerToastTimer = window.setTimeout(() => hidePlayerToast(token), durationMs);
  }
};

const settingToastLabel = command => {
  if (command === "resize") return state.resizeModeLabel || "Fit";
  if (command === "speed") return state.playbackSpeedLabel || "1x";
  return "";
};

const maxVolumeLevel = 2;
const standardMaxVolumeLevel = 1;
const volumeStepLevel = 0.05;

const clampVolumeLevel = level => Math.max(0, Math.min(maxVolumeLevel, level));

const volumeToastLabel = (fallbackDelta = 0) => {
  const volumeLevel = state.volumeLevel;
  if (typeof volumeLevel === "number" && Number.isFinite(volumeLevel)) {
    const percent = Math.round(clampVolumeLevel(volumeLevel) * 100);
    const mutedStr = state.mutedLabel || "";
    const volumeFormat = state.volumeLevelLabelFormat || "";
    return percent === 0 ? mutedStr : volumeFormat.replace("%s", `${percent}%`).replace("%1$s", `${percent}%`);
  }
  return "";
};

let lastSyncedVolumeKey = "";
const syncVolumeControl = () => {
  if (!volumeControl || !volumeSlider || !volumeIcon) return;
  const volumeLevel = state.volumeLevel;
  const hasLevel = typeof volumeLevel === "number" && Number.isFinite(volumeLevel);
  const clampedLevel = hasLevel ? clampVolumeLevel(volumeLevel) : 1;
  const percent = Math.round(clampedLevel * 100);
  const sliderPosition = Math.round((clampedLevel / maxVolumeLevel) * 100);
  const mutedStr = state.mutedLabel || "";
  const volumeFormat = state.volumeLevelLabelFormat || "";
  const label = percent === 0 ? mutedStr : volumeFormat.replace("%s", `${percent}%`).replace("%1$s", `${percent}%`);
  const syncKey = `${percent}|${label}|${state.muteLabel || ""}|${state.unmuteLabel || ""}`;
  if (syncKey === lastSyncedVolumeKey) return;
  lastSyncedVolumeKey = syncKey;
  volumeControl.style.setProperty("--volume-position", `${sliderPosition}%`);
  volumeSlider.value = String(percent);
  volumeSlider.setAttribute("aria-label", label);
  volumeSlider.setAttribute("aria-valuetext", percent > 100 ? `${percent}%, boosted` : `${percent}%`);
  volumeSlider.setAttribute("title", label);
  volumeIcon.setAttribute("href", percent === 0 ? "#icon-volume-muted" : "#icon-volume");
  if (volumeButton) {
    const btnLabel = percent === 0 ? (state.unmuteLabel || "Unmute") : (state.muteLabel || "Mute");
    volumeButton.setAttribute("aria-label", btnLabel);
    volumeButton.setAttribute("title", btnLabel);
  }
};

const skipSecondsLabel = (seconds, sign) => {
  const value = Number(seconds);
  return `${sign}${Number.isFinite(value) && value > 0 ? value : 10}s`;
};

const seekToastLabel = command => {
  if (command === "seekBack" || command === "keyboardSeekBack") return skipSecondsLabel(state.skipBackwardSeconds, "-");
  if (command === "seekForward" || command === "keyboardSeekForward") return skipSecondsLabel(state.skipForwardSeconds, "+");
  if (command === "pictureInPicture" || command === "pip") return state.pipLabel || "";
  return "";
};

const showCommandToast = command => {
  queueSettingToast(command);
  const seekLabel = seekToastLabel(command);
  if (seekLabel) {
    showPlayerToast(seekLabel);
  }
};

const queueSettingToast = command => {
  if (command !== "resize" && command !== "speed") return;
  pendingSettingToastCommand = command;
  pendingSettingToastToken += 1;
  const token = pendingSettingToastToken;
  window.setTimeout(() => {
    if (pendingSettingToastCommand !== command || pendingSettingToastToken !== token) return;
    const icon = command === "speed" ? "icon-speed" : command === "resize" ? "icon-aspect" : null;
    showPlayerToast(settingToastLabel(command), { icon });
  }, 900);
  window.setTimeout(() => {
    if (pendingSettingToastCommand !== command || pendingSettingToastToken !== token) return;
    pendingSettingToastCommand = "";
  }, 2500);
};

const animationDelay = ms => new Promise(resolve => {
  window.setTimeout(resolve, prefersReducedMotion ? 1 : ms);
});

const normalizedParentalWarnings = () =>
  Array.isArray(state.parentalWarnings)
    ? state.parentalWarnings
        .map(warning => ({
          label: String(warning && warning.label || "").trim(),
          severity: String(warning && warning.severity || "").trim(),
        }))
        .filter(warning => warning.label || warning.severity)
        .slice(0, 5)
    : [];

const parentalWarningKey = warnings =>
  warnings.map(warning => `${warning.label}\u0000${warning.severity}`).join("\u0001");

const hideParentalGuide = () => {
  root.classList.remove("parental-visible", "parental-line-visible");
  parentalGuide.setAttribute("aria-hidden", "true");
  parentalGuideList.querySelectorAll(".parental-guide-row").forEach(row => {
    row.classList.remove("visible");
  });
};

const renderParentalGuideRows = warnings => {
  parentalGuideList.innerHTML = "";
  const rowHeight = 18;
  const rowGap = 2;
  const totalHeight = warnings.length > 0
    ? (rowHeight * warnings.length) + (rowGap * (warnings.length - 1))
    : 0;
  parentalGuideLine.style.height = `${totalHeight}px`;

  warnings.forEach(warning => {
    const row = document.createElement("div");
    row.className = "parental-guide-row";

    const label = document.createElement("span");
    label.className = "parental-guide-label";
    label.textContent = warning.label;

    const separator = document.createElement("span");
    separator.className = "parental-guide-separator";
    separator.textContent = " · ";

    const severity = document.createElement("span");
    severity.className = "parental-guide-severity";
    severity.textContent = warning.severity;

    row.appendChild(label);
    row.appendChild(separator);
    row.appendChild(severity);
    parentalGuideList.appendChild(row);
  });
};

const runParentalGuideAnimation = async (warnings, key, runId) => {
  renderParentalGuideRows(warnings);
  parentalGuide.setAttribute("aria-hidden", "false");
  root.classList.add("parental-visible");
  await animationDelay(300);
  if (runId !== parentalGuideRunId) return;

  root.classList.add("parental-line-visible");
  await animationDelay(400);
  if (runId !== parentalGuideRunId) return;

  const rows = Array.from(parentalGuideList.querySelectorAll(".parental-guide-row"));
  for (const row of rows) {
    await animationDelay(80);
    if (runId !== parentalGuideRunId) return;
    row.classList.add("visible");
    await animationDelay(200);
    if (runId !== parentalGuideRunId) return;
  }

  await animationDelay(5000);
  if (runId !== parentalGuideRunId) return;

  for (const row of rows.slice().reverse()) {
    await animationDelay(60);
    if (runId !== parentalGuideRunId) return;
    row.classList.remove("visible");
    await animationDelay(150);
    if (runId !== parentalGuideRunId) return;
  }

  await animationDelay(100);
  if (runId !== parentalGuideRunId) return;
  root.classList.remove("parental-line-visible");

  await animationDelay(300);
  if (runId !== parentalGuideRunId) return;

  await animationDelay(200);
  if (runId !== parentalGuideRunId) return;
  root.classList.remove("parental-visible");
  await animationDelay(300);
  if (runId !== parentalGuideRunId) return;
  parentalGuide.setAttribute("aria-hidden", "true");
  parentalGuideCompletedKey = key;
  send("parentalGuideComplete", 0);
};

const syncParentalGuide = showOpening => {
  const warnings = normalizedParentalWarnings();
  const shouldShow = Boolean(state.showParentalGuide && warnings.length && !showOpening);
  if (!shouldShow) {
    parentalGuideRunId += 1;
    parentalGuideStartedKey = "";
    if (!state.showParentalGuide) {
      parentalGuideCompletedKey = "";
    }
    hideParentalGuide();
    return;
  }

  const key = parentalWarningKey(warnings);
  if (parentalGuideStartedKey === key || parentalGuideCompletedKey === key) return;
  parentalGuideStartedKey = key;
  parentalGuideRunId += 1;
  runParentalGuideAnimation(warnings, key, parentalGuideRunId);
};

const cssColorOrFallback = (value, fallback) => {
  const text = String(value || "").trim();
  return /^(#[0-9a-fA-F]{3,8}|rgba?\([^)]+\))$/.test(text) ? text : fallback;
};

let lastAppliedThemeKey = null;
const applyTheme = () => {
  const themeKey = [
    state.themeAccentColor, state.themeAccentStrongColor, state.themeOnAccentColor,
    state.themeFocusColor, state.themeSelectedSurfaceColor, state.themeSelectedSurfaceHoverColor,
    state.themeSelectedRingColor, state.themeTimelineFillColor, state.themeTimelineTrackColor,
    state.themeBufferingColor, state.themeBufferingTrackColor, state.themeControlForegroundColor,
    state.themeSurfaceElevatedColor, state.themeSurfaceCardColor, state.themeSurfacePopoverColor,
    state.themeTextPrimaryColor, state.themeTextSecondaryColor, state.themeTextMutedColor,
    state.themeBorderDefaultColor, state.themeDangerColor,
    Array.isArray(state.themeAccentGradientColors) ? state.themeAccentGradientColors.join(",") : "",
  ].join("|");
  if (themeKey === lastAppliedThemeKey) return;
  lastAppliedThemeKey = themeKey;
  const style = document.documentElement.style;
  const gradientColors = Array.isArray(state.themeAccentGradientColors)
    ? state.themeAccentGradientColors.map(color => cssColorOrFallback(color, "")).filter(Boolean)
    : [];
  const loadingColors = gradientColors.length > 0
    ? gradientColors
    : [cssColorOrFallback(state.themeAccentColor, "#2f6fed")];
  openingLoadingIndicator.setColors(loadingColors);
  bufferingLoadingIndicator.setColors(loadingColors);
  if (gradientColors.length > 1) {
    style.setProperty("--theme-accent-gradient", `linear-gradient(to right, ${gradientColors.join(", ")})`);
    style.setProperty("--theme-accent-gradient-vertical", `linear-gradient(to bottom, ${gradientColors.join(", ")})`);
  } else {
    style.removeProperty("--theme-accent-gradient");
    style.removeProperty("--theme-accent-gradient-vertical");
  }
  const setColor = (name, value, fallback) => {
    style.setProperty(name, cssColorOrFallback(value, fallback));
  };
  setColor("--theme-accent", state.themeAccentColor, "#2f6fed");
  setColor("--theme-accent-strong", state.themeAccentStrongColor, "#3c7bff");
  setColor("--theme-on-accent", state.themeOnAccentColor, "#fff");
  setColor("--theme-focus", state.themeFocusColor, "#9ecaff");
  setColor("--theme-selected-surface", state.themeSelectedSurfaceColor, "#26384f");
  setColor("--theme-selected-surface-hover", state.themeSelectedSurfaceHoverColor, "#2d4565");
  setColor("--theme-selected-ring", state.themeSelectedRingColor, "rgba(47, 111, 237, .35)");
  setColor("--theme-timeline-fill", state.themeTimelineFillColor, "#fff");
  setColor("--theme-timeline-track", state.themeTimelineTrackColor, "rgba(255, 255, 255, .3)");
  setColor("--theme-buffering", state.themeBufferingColor, "#fff");
  setColor("--theme-buffering-track", state.themeBufferingTrackColor, "rgba(255, 255, 255, .35)");
  setColor("--theme-control-foreground", state.themeControlForegroundColor, "#fff");
  setColor("--theme-surface-elevated", state.themeSurfaceElevatedColor, "#16171d");
  setColor("--theme-surface-card", state.themeSurfaceCardColor, "rgba(255, 255, 255, .08)");
  setColor("--theme-surface-popover", state.themeSurfacePopoverColor, "rgba(255, 255, 255, .08)");
  setColor("--theme-text-primary", state.themeTextPrimaryColor, "#fff");
  setColor("--theme-text-secondary", state.themeTextSecondaryColor, "rgba(255, 255, 255, .72)");
  setColor("--theme-text-muted", state.themeTextMutedColor, "rgba(255, 255, 255, .6)");
  setColor("--theme-border-default", state.themeBorderDefaultColor, "rgba(255, 255, 255, .12)");
  setColor("--theme-danger", state.themeDangerColor, "#e36a8a");
};

const formatTime = milliseconds => {
  if (!Number.isFinite(milliseconds) || milliseconds < 0) milliseconds = 0;
  const total = Math.floor(milliseconds / 1000);
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  return h > 0
    ? `${h}:${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`
    : `${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`;
};

let lastEndsAtKey = "";
const updateEndsAtLabel = (positionMs, durationMs) => {
  if (!endsAtLabel) return;
  const showEndTime = state.showEndTime !== false && durationMs > 0;
  if (endsAtLabel.hidden === showEndTime) endsAtLabel.hidden = !showEndTime;
  if (!showEndTime) return;
  const speed = Number.parseFloat(String(state.playbackSpeedLabel || "1")) || 1;
  const remainingMs = Math.max(0, durationMs - positionMs) / (speed > 0 ? speed : 1);
  // The label only changes when the wall-clock minute flips.
  const endMinute = Math.floor((Date.now() + remainingMs) / 60000);
  const key = `${endMinute}|${state.endsAtLabelFormat || ""}`;
  if (key === lastEndsAtKey) return;
  lastEndsAtKey = key;
  const endAt = new Date(endMinute * 60000);
  const clock = `${String(endAt.getHours()).padStart(2, "0")}:${String(endAt.getMinutes()).padStart(2, "0")}`;
  setTextContent(endsAtLabel, String(state.endsAtLabelFormat || "Ends at {time}").replace("{time}", clock));
};

let lastSeekValue = -1;
let lastProgressVar = "";
let lastBufferVar = "";
let lastProgressLabelSecond = "";
const setProgress = (positionMs, durationMs, bufferedPositionMs) => {
  const percent = durationMs > 0 ? Math.max(0, Math.min(100, positionMs / durationMs * 100)) : 0;
  const bufferPercent = bufferedPositionMs > 0 && durationMs > 0 ?
    Math.max(0, Math.min(100, bufferedPositionMs / durationMs * 100)) : 0;
  const seekValue = Math.round(percent / 100 * SEEK_RANGE_MAX);
  if (seekValue !== lastSeekValue) {
    lastSeekValue = seekValue;
    seek.value = seekValue;
  }
  // No seekable duration (still opening) or live TV (duration grows):
  // disable rather than let keyboard arrows on the focused slider fire
  // scrubFinish 0 and restart. Ended stays enabled so the user can scrub
  // back; targets clamp to duration-1s (clampSeekTargetMs).
  const seekDisabled = durationMs <= 0 || state.isLiveTv === true;
  if (seek.disabled !== seekDisabled) seek.disabled = seekDisabled;
  const progressVar = `${percent.toFixed(3)}%`;
  if (progressVar !== lastProgressVar) {
    lastProgressVar = progressVar;
    seek.style.setProperty("--progress", progressVar);
  }
  const bufferVar = `${bufferPercent.toFixed(3)}%`;
  if (bufferVar !== lastBufferVar) {
    lastBufferVar = bufferVar;
    seek.style.setProperty("--bufferProgress", bufferVar);
  }
  updateEndsAtLabel(positionMs, durationMs);
  // Time text only changes once per second; skip formatting/DOM work between.
  const labelSecond = `${Math.floor(positionMs / 1000)}|${Math.floor(durationMs / 1000)}|${timeLabelShowRemaining ? 1 : 0}`;
  if (labelSecond === lastProgressLabelSecond) return;
  lastProgressLabelSecond = labelSecond;
  // Screen readers would otherwise announce the raw 0..100000 value.
  seek.setAttribute("aria-valuetext", `${formatTime(positionMs)} of ${formatTime(durationMs)}`);
  setTextContent(positionLabel, formatTime(positionMs));
  setTextContent(durationLabel, formatTime(durationMs));
  if (timeLabel) {
    durationMs = durationMs - (durationMs % 1000);
    if (timeLabelShowRemaining) {
      let remainingTimeMs = durationMs - positionMs + (positionMs % 1000 == 0 ? 0 : 1000);
      setTextContent(timeLabel, `-${formatTime(remainingTimeMs)}`);
    } else {
      setTextContent(timeLabel, `${formatTime(positionMs)} / ${formatTime(durationMs)}`);
    }
  }
};

// --- Playback update fast paths ---
// Native pushes playerUpdate every ~500ms. A position-only tick must not
// rebuild the ~200-field state or re-render the whole chrome: it only moves
// the seek fill (a background-size paint via --progress) and, once per
// second, the time text. Between native ticks the fill is interpolated
// locally so the bar glides instead of stepping twice a second. While the
// chrome is hidden (most of playback) a tick performs zero DOM writes.
const progressPaintIntervalMs =
  (window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.overlayDirty)
    ? 100 // macOS: each mutation batch posts to the native overlayDirty bridge
    : 50;
let progressAnchorPositionMs = 0;
let progressAnchorAtMs = 0;
let progressInterpolationRaf = 0;
let lastProgressPaintAtMs = 0;
let lastPaintedProgressSecond = -1;

const anchorProgress = positionMs => {
  progressAnchorPositionMs = Math.max(0, Number(positionMs) || 0);
  progressAnchorAtMs = window.performance ? window.performance.now() : Date.now();
};

const displayedPositionMs = () => {
  if (isScrubbing) return scrubPositionMs;
  const baseMs = Math.max(0, Number(state.positionMs) || 0);
  if (!state.isPlaying || state.isLoading || !progressAnchorAtMs) return baseMs;
  // A local seek or a stale controls push moves positionMs far from the
  // native anchor; trust positionMs until the next native tick re-anchors.
  if (Math.abs(baseMs - progressAnchorPositionMs) > 1500) return baseMs;
  const nowMs = window.performance ? window.performance.now() : Date.now();
  const elapsedMs = Math.min(750, Math.max(0, nowMs - progressAnchorAtMs));
  const speed = Number.parseFloat(String(state.playbackSpeedLabel || "1")) || 1;
  const extrapolatedMs = progressAnchorPositionMs + elapsedMs * (speed > 0 ? speed : 1);
  const durationMs = Math.max(0, Number(state.durationMs) || 0);
  return durationMs > 0 ? Math.min(durationMs, extrapolatedMs) : extrapolatedMs;
};

const notePendingSeek = (targetMs, fromMs) => {
  pendingSeekTargetMs = Math.max(0, Number(targetMs) || 0);
  pendingSeekFromMs = Math.max(0, Number(fromMs) || 0);
  const nowMs = Date.now();
  pendingSeekUntilMs = nowMs + 1500;
  pendingSeekDeadlineMs = nowMs + 10000;
};

// Returns the position to display for a native/Kotlin-reported position:
// the seek target while a pending seek has not landed yet, else the report.
const guardPendingSeekPosition = (reportedMs, isLoading) => {
  if (pendingSeekTargetMs === null) return reportedMs;
  const nowMs = Date.now();
  const forward = pendingSeekTargetMs >= pendingSeekFromMs;
  const landed = forward
    ? reportedMs >= pendingSeekTargetMs - 1000
    : reportedMs <= pendingSeekTargetMs + 1000;
  if (landed || nowMs > pendingSeekDeadlineMs ||
      (nowMs > pendingSeekUntilMs && !isLoading)) {
    pendingSeekTargetMs = null;
    return reportedMs;
  }
  // Still rebuffering into the target: keep holding (bounded by deadline).
  if (isLoading) pendingSeekUntilMs = nowMs + 1500;
  return pendingSeekTargetMs;
};

const paintProgress = () => {
  if (!state.controlsVisible && !activeModal) return;
  setProgress(
    displayedPositionMs(),
    Math.max(0, Number(state.durationMs) || 0),
    Math.max(0, Number(state.bufferedPositionMs) || 0),
  );
  const second = Math.floor((Number(state.positionMs) || 0) / 1000);
  if (second === lastPaintedProgressSecond) return;
  lastPaintedProgressSecond = second;
  if (Array.isArray(state.chapters) && state.chapters.length > 0) renderChapterMarks();
  if (activeModal === "chapters" && state.isPlaying) renderActiveModal();
};

const progressInterpolationTick = nowMs => {
  progressInterpolationRaf = 0;
  if (!state.isPlaying || state.isLoading || isScrubbing ||
      (!state.controlsVisible && !activeModal)) return;
  const paintIntervalMs = state.performanceMode === true
    ? Math.max(progressPaintIntervalMs, 100)
    : progressPaintIntervalMs;
  if (nowMs - lastProgressPaintAtMs >= paintIntervalMs) {
    lastProgressPaintAtMs = nowMs;
    paintProgress();
  }
  progressInterpolationRaf = window.requestAnimationFrame(progressInterpolationTick);
};

const ensureProgressInterpolation = () => {
  if (progressInterpolationRaf || !state.isPlaying || state.isLoading || isScrubbing ||
      (!state.controlsVisible && !activeModal)) return;
  progressInterpolationRaf = window.requestAnimationFrame(progressInterpolationTick);
};

// Coalesce native-driven renders: several playerUpdate/playerControls pushes
// inside one frame produce a single DOM pass. The timeout fallback covers a
// WebView that stops delivering animation frames while occluded.
let scheduledRenderKind = "";
let scheduledRenderModalOpened = false;
let scheduledRenderRaf = 0;
let scheduledRenderTimer = 0;
const flushScheduledRender = () => {
  if (!scheduledRenderKind) return;
  const kind = scheduledRenderKind;
  const modalOpened = scheduledRenderModalOpened;
  scheduledRenderKind = "";
  scheduledRenderModalOpened = false;
  if (scheduledRenderRaf) window.cancelAnimationFrame(scheduledRenderRaf);
  if (scheduledRenderTimer) window.clearTimeout(scheduledRenderTimer);
  scheduledRenderRaf = 0;
  scheduledRenderTimer = 0;
  if (kind === "full") render(modalOpened);
  else renderChrome();
  ensureProgressInterpolation();
};
const scheduleRender = (kind, modalOpened = false) => {
  if (kind === "full") scheduledRenderKind = "full";
  else if (!scheduledRenderKind) scheduledRenderKind = "chrome";
  scheduledRenderModalOpened = scheduledRenderModalOpened || modalOpened;
  if (scheduledRenderRaf || scheduledRenderTimer) return;
  scheduledRenderRaf = window.requestAnimationFrame(flushScheduledRender);
  scheduledRenderTimer = window.setTimeout(flushScheduledRender, 120);
};

// Allocation-free track-list diff (the signature-string version allocated
// several arrays/strings per 500ms tick even when nothing changed).
const trackListsEqual = (current, next) => {
  const a = Array.isArray(current) ? current : [];
  const b = Array.isArray(next) ? next : [];
  let index = 0;
  for (let i = 0; i < b.length; i += 1) {
    const track = b[i];
    if (!track || typeof track !== "object") continue;
    const existing = a[index];
    index += 1;
    if (!existing ||
        String(existing.id ?? "") !== String(track.id ?? "") ||
        String(existing.index ?? "") !== String(track.index ?? "") ||
        String(existing.label ?? "") !== String(track.label ?? "") ||
        String(existing.language ?? "") !== String(track.language ?? "") ||
        Boolean(existing.selected) !== Boolean(track.selected)) {
      return false;
    }
  }
  return index === a.length;
};

const setText = (element, text) => {
  setTextContent(element, text || "");
  element.hidden = !text;
};

function formatCssColor(colorStr) {
  if (!colorStr) return null;
  let str = String(colorStr).trim();
  if (!str) return null;
  const hex = str.replace(/^#/, "");
  if (/^[0-9a-fA-F]{6}$/.test(hex)) {
    return '#' + hex;
  }
  if (/^[0-9a-fA-F]{8}$/.test(hex)) {
    const a = parseInt(hex.substring(0, 2), 16) / 255;
    const r = parseInt(hex.substring(2, 4), 16);
    const g = parseInt(hex.substring(4, 6), 16);
    const b = parseInt(hex.substring(6, 8), 16);
    if (a <= 0) return null;
    return `rgba(${r}, ${g}, ${b}, ${a.toFixed(3)})`;
  }
  return str.startsWith('#') ? str : '#' + str;
}

let playerBadgesSignature = "";
let lastRenderedBadgesRef = null;

const renderPlayerBadges = () => {
  if (state.badges === lastRenderedBadgesRef) return;
  lastRenderedBadgesRef = state.badges;
  const badges = Array.isArray(state.badges) ? state.badges : [];
  const signature = JSON.stringify(badges);
  if (signature === playerBadgesSignature) return;
  playerBadgesSignature = signature;
  playerBadges.textContent = "";
  badges.forEach((badge) => {
    const chip = document.createElement("span");
    chip.className = "player-badge";
    if (String(badge.tagStyle || "").toLowerCase() === "filled") {
      const bg = formatCssColor(badge.tagColor);
      if (bg) chip.style.background = bg;
    }
    const borderColor = formatCssColor(badge.borderColor);
    if (borderColor) chip.style.borderColor = borderColor;
    const image = document.createElement("img");
    image.alt = badge.name || "";
    image.draggable = false;
    image.addEventListener("error", () => chip.remove());
    image.addEventListener("load", () => { playerBadges.hidden = !playerBadges.childElementCount; });
    image.src = badge.imageUrl;
    chip.appendChild(image);
    playerBadges.appendChild(chip);
  });
  playerBadges.hidden = badges.length === 0;
};

const setVisible = (element, visible) => {
  element.hidden = !visible;
};


// ---- Customizable player buttons -------------------------------------
// Native desktop is a hybrid bar (legacy-shaped header + bottom pill)
// while the settings UI on desktop edits the toolbar layout, so both
// configs are honored: legacyTopButtons orders/hides header buttons,
// toolbarButtons orders/places bottom-pill buttons (bar shown, overflow
// behind the expand toggle, hidden removed), and a customized
// legacyBottomButtons is used for the pill only when the toolbar config
// is untouched. Seek/play/seek and PiP/fullscreen/close are fixed and
// never customizable. Availability (showSources, chapters present, ...)
// still gates buttons via [hidden]; config hiding is a separate class so
// the two never fight. PiP and small-width (.optional) CSS hiding still
// wins over placement (see controls.css).
//
// Kotlin always sends its model defaults, which describe the Compose
// bars, not this native layout (e.g. quality/playback-info would vanish
// and half the pill would move behind overflow). To keep the default
// native layout unchanged, an entries list exactly equal to the Kotlin
// default is treated as "not customized" for that bar; alignment is
// always honored. Keep these lists in sync with PlayerToolbarLayout /
// LegacyPlayerButtonLayouts defaults in Kotlin.
const DEFAULT_TOOLBAR_BUTTONS = [
  ["next_episode", "bar"], ["subtitles", "bar"], ["audio", "bar"],
  ["chapters", "bar"], ["sources", "bar"], ["episodes", "overflow"],
  ["live_channels", "overflow"], ["speed", "overflow"],
  ["resize", "overflow"], ["external_player", "overflow"],
  ["quality", "overflow"], ["playback_info", "overflow"],
  ["video_settings", "overflow"], ["submit_intro", "overflow"],
  ["cast", "overflow"], ["switch_engine", "hidden"], ["party", "overflow"],
];
const DEFAULT_LEGACY_TOP_BUTTONS = [
  ["submit_intro", true], ["external_player", true], ["party", true],
  ["cast", true], ["lock", true], ["video_settings", true],
  ["switch_engine", false], ["playback_info", false],
];
const DEFAULT_LEGACY_BOTTOM_BUTTONS = [
  ["resize", true], ["speed", true], ["subtitles", true],
  ["audio", true], ["chapters", true], ["sources", true],
  ["episodes", true], ["live_channels", true], ["quality", false],
];
// Current native order, used when a bar is not customized.
const HEADER_BUTTON_ORDER = ["submit_intro", "party", "cast", "video_settings", "lock", "external_player"];
const PILL_BUTTON_ORDER = [
  "next_episode", "resize", "speed", "subtitles", "audio",
  "sources", "episodes", "chapters", "disc_titles", "quality", "playback_info",
  "customize_buttons",
];

const normalizeButtonConfig = (value, kind) => {
  if (!Array.isArray(value) || !value.length) return null;
  const seen = new Set();
  const entries = [];
  value.forEach(entry => {
    const id = String((entry && entry.id) || "").trim();
    if (!id || seen.has(id)) return;
    seen.add(id);
    if (kind === "toolbar") {
      const placement = String(entry.placement || "bar").trim().toLowerCase();
      entries.push([id, ["bar", "overflow", "hidden"].includes(placement) ? placement : "bar"]);
    } else {
      entries.push([id, entry.visible !== false]);
    }
  });
  return entries.length ? entries : null;
};

const isDefaultButtonConfig = (entries, defaults) =>
  Boolean(entries) && entries.length === defaults.length &&
  entries.every((entry, index) => entry[0] === defaults[index][0] && entry[1] === defaults[index][1]);

const layoutButtonsById = container => {
  const byId = new Map();
  if (container) {
    container.querySelectorAll("[data-layout-id]").forEach(button => {
      byId.set(button.dataset.layoutId, button);
    });
  }
  return byId;
};

let buttonLayoutSignature = "";
let buttonOverflowExpanded = false;

const updateOverflowToggle = () => {
  if (!actionPill || !overflowToggleButton) return;
  const hasOverflow = Array.from(actionPill.querySelectorAll(".action.config-overflow"))
    .some(button => !button.hidden);
  if (!hasOverflow) buttonOverflowExpanded = false;
  overflowToggleButton.hidden = !hasOverflow;
  actionPill.classList.toggle("overflow-expanded", buttonOverflowExpanded);
  overflowToggleButton.setAttribute("aria-expanded", String(buttonOverflowExpanded));
  const label = buttonOverflowExpanded
    ? (state.fewerControlsLabel || "Fewer controls")
    : (state.moreControlsLabel || "More controls");
  setAttr(overflowToggleButton, "aria-label", label);
  setAttr(overflowToggleButton, "title", label);
  if (overflowToggleLabel) {
    setTextContent(overflowToggleLabel, buttonOverflowExpanded ? "Less" : "More");
  }
};

const applyButtonLayout = () => {
  const toolbar = normalizeButtonConfig(state.toolbarButtons, "toolbar");
  const legacyTop = normalizeButtonConfig(state.legacyTopButtons, "legacy");
  const legacyBottom = normalizeButtonConfig(state.legacyBottomButtons, "legacy");
  const alignment = ["left", "center", "right"].includes(state.toolbarAlignment)
    ? state.toolbarAlignment : "left";
  if (actionRow && actionRow.dataset.align !== alignment) {
    actionRow.dataset.align = alignment;
  }
  const signature = JSON.stringify([toolbar, legacyTop, legacyBottom, Boolean(state.isLiveTv)]);
  if (signature !== buttonLayoutSignature) {
    buttonLayoutSignature = signature;
    const toolbarCustom = Boolean(toolbar) && !isDefaultButtonConfig(toolbar, DEFAULT_TOOLBAR_BUTTONS);
    const legacyTopCustom = Boolean(legacyTop) && !isDefaultButtonConfig(legacyTop, DEFAULT_LEGACY_TOP_BUTTONS);
    const legacyBottomCustom = Boolean(legacyBottom) &&
      !isDefaultButtonConfig(legacyBottom, DEFAULT_LEGACY_BOTTOM_BUTTONS);

    // Header: legacy top order/visibility, else current order. A
    // customized toolbar's "hidden" placement also hides the header
    // buttons it names (submit/external/video settings live here, not in
    // the pill), so the desktop toolbar dialog can remove them.
    if (headerActions) {
      const byId = layoutButtonsById(headerActions);
      const ordered = [];
      if (legacyTopCustom) {
        legacyTop.forEach(([id, visible]) => {
          const button = byId.get(id);
          if (!button) return; // switch_engine/playback_info: no header DOM
          button.classList.toggle("config-hidden", !visible);
          ordered.push(button);
          byId.delete(id);
        });
      }
      HEADER_BUTTON_ORDER.forEach(id => {
        const button = byId.get(id);
        if (!button) return;
        button.classList.remove("config-hidden");
        ordered.push(button);
        byId.delete(id);
      });
      byId.forEach(button => ordered.push(button));
      if (toolbarCustom) {
        const headerById = layoutButtonsById(headerActions);
        toolbar.forEach(([id, placement]) => {
          if (placement === "hidden" && headerById.has(id)) {
            headerById.get(id).classList.add("config-hidden");
          }
        });
      }
      // Fixed PiP/fullscreen/close always stay last.
      ordered.concat([pipButton, fullscreenButton, backButton])
        .filter(Boolean)
        .forEach(button => headerActions.appendChild(button));
    }

    // Bottom pill: customized toolbar placement/order wins, then a
    // customized legacy bottom layout, else the current layout.
    if (actionPill) {
      const byId = layoutButtonsById(actionPill);
      const ordered = [];
      const place = (id, configClass) => {
        const button = byId.get(id);
        if (!button) return; // live_channels etc.: no pill DOM
        button.classList.toggle("config-hidden", configClass === "config-hidden");
        button.classList.toggle("config-overflow", configClass === "config-overflow");
        ordered.push(button);
        byId.delete(id);
      };
      if (toolbarCustom) {
        toolbar.forEach(([id, placement]) => {
          const configClass = placement === "hidden" ? "config-hidden"
            : placement === "overflow" ? "config-overflow" : "";
          // No live_channels pill DOM: in live the sources button IS the
          // Live Channels button, so it takes live_channels' placement
          // and the sources placement does not apply to it.
          if (state.isLiveTv && id === "sources") return;
          if (state.isLiveTv && id === "live_channels") {
            place("sources", configClass);
            return;
          }
          place(id, configClass);
        });
      } else if (legacyBottomCustom) {
        // next_episode/playback_info are not legacy-bottom buttons; keep
        // them at their current ends of the customizable segment.
        place("next_episode", "");
        legacyBottom.forEach(([id, visible]) => {
          if (state.isLiveTv && id === "sources") return;
          if (state.isLiveTv && id === "live_channels") {
            place("sources", visible ? "" : "config-hidden");
            return;
          }
          place(id, visible ? "" : "config-hidden");
        });
        place("playback_info", "");
      }
      PILL_BUTTON_ORDER.forEach(id => place(id, ""));
      byId.forEach(button => {
        button.classList.remove("config-hidden", "config-overflow");
        ordered.push(button);
      });
      // Fixed seek/play/seek stay first, overflow toggle last.
      [seekBackButton, toggle, seekForwardButton]
        .concat(ordered, [overflowToggleButton])
        .filter(Boolean)
        .forEach(button => actionPill.appendChild(button));
    }
  }
  // The toolbar-editor entry lives behind the overflow arrow (Compose
  // parity) and is not itself customizable: force it there after every
  // layout pass, which also keeps the overflow toggle available.
  if (customizeButtonsButton) {
    customizeButtonsButton.classList.remove("config-hidden");
    customizeButtonsButton.classList.add("config-overflow");
  }
  updateOverflowToggle();
};

if (overflowToggleButton) {
  overflowToggleButton.addEventListener("click", event => {
    event.stopPropagation();
    buttonOverflowExpanded = !buttonOverflowExpanded;
    noteChromeActivity(true);
    updateOverflowToggle();
  });
}

const actionButtonCache = new Map();
const setActionButtonLabel = (command, label) => {
  let button = actionButtonCache.get(command);
  if (!button) {
    button = document.querySelector(`.action[data-command="${command}"]`);
    if (button) actionButtonCache.set(command, button);
  }
  if (!button) return;
  const text = String(label || "").trim();
  if (!text) return;
  setAttr(button, "aria-label", text);
  // Discoverability: append the keyboard shortcut to the tooltip only
  // (aria-label stays clean). Mirrors DesktopShortcutHelp.
  const hint = {
    subtitles: "S", audio: "A", sources: "Q", episodes: "E",
    quality: "R", speed: "`", seekBack: "Left/J", seekForward: "Right/L",
    playNextEpisode: "Shift+N",
  }[command];
  setAttr(button, "title", hint ? `${text} (${hint})` : text);
};

const setImageVisualState = (element, stateName) => {
  const frame = element.parentElement;
  [element, frame].filter(Boolean).forEach(target => {
    target.classList.remove("image-loading", "image-loaded", "image-error");
    if (stateName) target.classList.add(`image-${stateName}`);
  });
};

const setImageSource = (element, source) => {
  const url = String(source || "").trim();
  if (!url) {
    element.removeAttribute("src");
    element.removeAttribute("data-loaded-src");
    setImageVisualState(element, "");
    return "";
  }
  const currentUrl = element.getAttribute("src") || "";
  const loadedUrl = element.getAttribute("data-loaded-src") || "";
  if (currentUrl !== url) {
    element.setAttribute("decoding", "async");
    setImageVisualState(element, "loading");
    element.onload = () => {
      if (element.getAttribute("src") !== url) return;
      element.setAttribute("data-loaded-src", url);
      window.requestAnimationFrame(() => setImageVisualState(element, "loaded"));
    };
    element.onerror = () => {
      if (element.getAttribute("src") !== url) return;
      element.removeAttribute("data-loaded-src");
      setImageVisualState(element, "error");
    };
    element.setAttribute("src", url);
    if (element.complete && element.naturalWidth > 0) {
      element.onload();
    }
  } else if (loadedUrl === url) {
    setImageVisualState(element, "loaded");
  }
  return url;
};

const resetPauseMetadataTimer = () => {
  window.clearTimeout(pauseMetadataTimer);
  pauseMetadataTimer = 0;
  pauseMetadataReady = false;
  pauseMetadataEligibilityKey = "";
};

const syncPauseMetadataTimer = showOpening => {
  const durationMs = Math.max(0, Number(state.durationMs) || 0);
  const eligible = Boolean(!state.isPlaying && !state.isLoading && durationMs > 0 && !showOpening);
  const key = eligible ? `${Math.round(durationMs)}:${state.title || ""}:${state.pauseOverlayEpisodeInfo || ""}` : "";
  if (!eligible) {
    resetPauseMetadataTimer();
    return;
  }
  if (pauseMetadataEligibilityKey === key) return;
  window.clearTimeout(pauseMetadataTimer);
  pauseMetadataReady = false;
  pauseMetadataEligibilityKey = key;
  pauseMetadataTimer = window.setTimeout(() => {
    pauseMetadataTimer = 0;
    pauseMetadataReady = true;
    renderChrome();
  }, prefersReducedMotion ? 1 : 5000);
};

const renderPauseMetadataOverlay = showOpening => {
  syncPauseMetadataTimer(showOpening);

  const logoUrl = setImageSource(pauseLogo, state.pauseOverlayLogo);
  const titleText = String(state.title || "").trim();
  const episodeInfo = String(state.pauseOverlayEpisodeInfo || state.providerName || "").trim();
  const episodeTitleText = String(state.pauseOverlayEpisodeTitle || "").trim();
  const descriptionText = String(state.pauseOverlayDescription || "").trim();
  const showOverlay = Boolean(
    pauseMetadataReady &&
    !state.controlsVisible &&
    !activeModal &&
    !showOpening,
  );

  setTextContent(pauseWatchingLabel, state.pauseOverlayWatchingLabel || "You're watching");
  pauseLogo.hidden = !logoUrl;
  setTextContent(pauseTitle, titleText);
  pauseTitle.hidden = Boolean(logoUrl || !titleText);
  setTextContent(pauseEpisodeInfo, episodeInfo);
  pauseEpisodeInfo.hidden = !episodeInfo;
  setTextContent(pauseEpisodeTitle, episodeTitleText);
  pauseEpisodeTitle.hidden = !episodeTitleText;
  setTextContent(pauseDescription, descriptionText);
  pauseDescription.hidden = !descriptionText;
  pauseMetadataOverlay.classList.toggle("visible", showOverlay);
  setAttr(pauseMetadataOverlay, "aria-hidden", showOverlay ? "false" : "true");
};

const normalizedOpeningProgress = () => {
  const progress = Number(state.openingProgress);
  return Number.isFinite(progress) ? Math.max(0, Math.min(1, progress)) : null;
};

const playbackErrorText = () => String(state.playbackErrorMessage || "").trim();

// Clamp a seek target into [0, duration-1s]: seeking to exactly EOF takes
// the ended/next-episode path, which a scrub to the end of the bar (or a
// fine-seek past the end) should not trigger by accident. Short clips keep
// their full range.
const clampSeekTargetMs = (targetMs, durationMs) => {
  const target = Math.max(0, Number(targetMs) || 0);
  if (!(durationMs > 0)) return target;
  return Math.min(durationMs > 2000 ? durationMs - 1000 : durationMs, target);
};

const rangePositionMs = () => {
  const durationMs = Math.max(0, Number(state.durationMs) || 0);
  return durationMs > 0
    ? clampSeekTargetMs(Math.round(durationMs * Number(seek.value) / SEEK_RANGE_MAX), durationMs)
    : 0;
};

const modalByName = {
  audio: audioModal,
  subtitles: subtitleModal,
  speed: speedModal,
  sources: sourceModal,
  episodes: episodesModal,
  chapters: chaptersModal,
  discTitles: discTitlesModal,
  streamInfo: streamInfoModal,
  quality: qualityModal,
  submitIntro: submitIntroModal,
  p2pConsent: p2pConsentModal,
  party: partyModal,
  shortcutHelp: shortcutHelpModal,
};
const modalElements = Object.values(modalByName);
const modalCloseTimers = new Map();

const setModalVisibility = (modal, visible, animated = true) => {
  const pendingTimer = modalCloseTimers.get(modal);
  if (pendingTimer) {
    window.clearTimeout(pendingTimer);
    modalCloseTimers.delete(modal);
  }
  if (visible) {
    modal.dataset.modalState = "open";
    modal.hidden = false;
    modal.classList.remove("modal-closing");
    window.requestAnimationFrame(() => {
      if (modal.dataset.modalState === "open") {
        modal.classList.add("modal-visible");
      }
    });
    return;
  }

  modal.dataset.modalState = "closed";
  modal.classList.remove("modal-visible");
  if (!animated || modal.hidden) {
    modal.hidden = true;
    modal.classList.remove("modal-closing");
    return;
  }

  modal.classList.add("modal-closing");
  const timer = window.setTimeout(() => {
    modalCloseTimers.delete(modal);
    if (modal.dataset.modalState === "closed") {
      modal.hidden = true;
      modal.classList.remove("modal-closing");
    }
  }, modalTransitionMs);
  modalCloseTimers.set(modal, timer);
};

// Modal focus management: opening a panel moves focus into it (selected
// row first), Tab is trapped inside the topmost panel, and closing
// restores focus to the control that opened it instead of dropping to
// <body> behind the chrome.
let modalOpener = null;
let fontPickerOpener = null;
const modalFocusableElements = modal => Array.from(modal.querySelectorAll(
  'button:not([disabled]):not([hidden]), input:not([disabled]):not([hidden]), ' +
  'textarea:not([disabled]):not([hidden]), select:not([disabled]):not([hidden]), ' +
  'a[href], [tabindex]:not([tabindex="-1"])',
)).filter(el => el.offsetWidth > 0 || el.offsetHeight > 0);
const focusIntoModal = modal => {
  if (!modal) return;
  const focusable = modalFocusableElements(modal);
  const target = focusable.find(el => el.classList.contains("selected") ||
      el.getAttribute("aria-current") === "true") || focusable[0] || modal;
  target.focus({ preventScroll: true });
};
const restoreModalFocus = opener => {
  const target = opener && opener.isConnected && opener !== document.body &&
      (opener === root || opener.offsetWidth > 0 || opener.offsetHeight > 0)
    ? opener
    : root;
  target.focus({ preventScroll: true });
};
const topModalElement = () => {
  if (typeof isPartyConfirmOpen === "function" && isPartyConfirmOpen()) return partyConfirm;
  if (fontPickerOpen) return subtitleFontModal;
  return activeModal ? modalByName[activeModal] : null;
};

const closePlayerModal = (notifyDismiss = false, animated = true) => {
  const closingModal = activeModal;
  activeModal = "";
  clearPendingCustomSubtitleStyling();
  if (fontPickerOpen) setFontPickerOpen(false);
  modalElements.forEach(modal => {
    setModalVisibility(modal, false, animated);
  });
  if (notifyDismiss && closingModal === "p2pConsent") {
    send("cancelP2pForPlayerControls", 0);
  }
  if (closingModal === "episodes") onEpisodesModalClosed();
  if (closingModal === "party") onPartyModalClosed();
  renderChrome();
  if (closingModal) {
    restoreModalFocus(modalOpener);
    modalOpener = null;
  }
};

const openPlayerModal = modal => {
  const targetModal = modalByName[modal];
  if (!targetModal) {
    closePlayerModal(false);
    return;
  }
  if (activeModal === "party" && modal !== "party") onPartyModalClosed();
  if (modal === "party" && activeModal !== "party") onPartyModalOpened();
  // Switching panels keeps the original opener; only a fresh open records it.
  const previousModal = activeModal;
  if (!activeModal) modalOpener = document.activeElement;
  activeModal = modal;
  if (modal === "submitIntro") {
    const contentKey = state.submitIntroContentKey || "";
    if (submitIntroDraft.contentKey !== contentKey) {
      submitIntroDraft = {
        contentKey: contentKey,
        segmentType: state.submitIntroSegmentType || "intro",
        startTime: state.submitIntroStartTime || "00:00",
        endTime: state.submitIntroEndTime || "00:00",
        status: "",
      };
    }
  }
  if (modal === "subtitles") {
    resetSubtitleSelectionState();
  }
  renderActiveModal(modal === "chapters" || modal === "discTitles");
  modalElements.forEach(modalElement => {
    setModalVisibility(modalElement, modalElement === targetModal);
  });
  renderChrome();
  // Re-opening the panel already shown must not yank focus from a row
  // the user has tabbed to; only move focus on a fresh/switch open, or
  // when focus is currently outside the panel.
  if (previousModal !== modal || !targetModal.contains(document.activeElement)) {
    focusIntoModal(targetModal);
  }
};

const onEpisodesModalClosed = () => {
  currentEpisodeItems = [];
  currentEpisodeStreamItems = [];
  selectedEpisodeSeason = null;
  episodeStreamFilterId = "";
  send("backToEpisodes", 0);
};

const normalizeTracks = tracks =>
  Array.isArray(tracks) ? tracks.filter(track => track && typeof track === "object") : [];

const trackIdValue = track => {
  const parsed = Number(track && track.id);
  return Number.isFinite(parsed) ? parsed : -1;
};

const buildCheckIcon = () => {
  const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
  svg.setAttribute("class", "track-check");
  svg.setAttribute("aria-hidden", "true");
  const use = document.createElementNS("http://www.w3.org/2000/svg", "use");
  use.setAttribute("href", "#icon-check");
  svg.appendChild(use);
  return svg;
};

const appendEmptyTrackState = (container, label) => {
  const empty = document.createElement("div");
  empty.className = "track-empty";
  empty.textContent = label;
  container.appendChild(empty);
};

const speedOptions = [
  { value: 0.25, label: "0.25x" },
  { value: 0.5, label: "0.5x" },
  { value: 0.75, label: "0.75x" },
  { value: 1.0, label: "1x" },
  { value: 1.25, label: "1.25x" },
  { value: 1.5, label: "1.5x" },
  { value: 1.75, label: "1.75x" },
  { value: 2.0, label: "2x" },
];

const renderSpeedOptionList = () => {
  if (!speedOptionList) return;
  speedOptionList.textContent = "";
  if (speedPanelTitle) {
    speedPanelTitle.textContent = state.speedPanelTitle || "Playback Speed";
  }

  const currentSpeedStr = String(state.playbackSpeedLabel || "1x");
  const currentSpeedNum = parseFloat(currentSpeedStr.replace("x", "")) || 1.0;

  speedOptions.forEach(opt => {
    const isSelected = Math.abs(currentSpeedNum - opt.value) < 0.05;
    const row = document.createElement("button");
    row.type = "button";
    row.className = `track-row${isSelected ? " selected" : ""}`;
    if (isSelected) row.setAttribute("aria-current", "true");
    row.addEventListener("click", event => {
      event.stopPropagation();
      send("setPlaybackSpeed", opt.value);
      window.setTimeout(closePlayerModal, 120);
    });
    const labelElement = document.createElement("span");
    labelElement.className = "track-label";
    labelElement.textContent = opt.label;
    row.appendChild(labelElement);
    row.appendChild(buildCheckIcon());
    speedOptionList.appendChild(row);
  });
};

const renderQualityOptionList = () => {
  qualityPanelTitle.textContent = state.qualityPanelTitle || "Quality";
  qualityOptionList.textContent = "";
  const items = Array.isArray(state.qualityItems) ? state.qualityItems : [];
  items.forEach((item, index) => {
    const row = document.createElement("button");
    row.type = "button";
    row.className = `track-row${item.isSelected ? " selected" : ""}`;
    if (item.isSelected) row.setAttribute("aria-current", "true");
    row.addEventListener("click", event => {
      event.stopPropagation();
      send("selectQuality", index);
      window.setTimeout(closePlayerModal, 120);
    });
    const copy = document.createElement("span");
    copy.className = "audio-track-copy";
    const name = document.createElement("span");
    name.className = "audio-track-name";
    name.textContent = item.label || "";
    copy.appendChild(name);
    if (item.detail) {
      const detail = document.createElement("span");
      detail.className = "audio-track-language";
      detail.textContent = item.detail;
      copy.appendChild(detail);
    }
    row.appendChild(copy);
    row.appendChild(buildCheckIcon());
    qualityOptionList.appendChild(row);
  });
};

const renderAudioTrackList = () => {
  audioPanelTitle.textContent = state.audioTracksPanelTitle || "Audio Tracks";
  audioAdjustments.hidden = !(state.showAudioAmplification || state.showNightMode || state.showAudioDelay || state.showCenterMix);
  audioDelaySection.hidden = !state.showAudioDelay;
  audioDelayLabel.textContent = state.audioDelayLabel || "Audio Delay";
  audioDelayValue.textContent = formatDelay(state.audioDelayMs);
  audioDelayReset.textContent = state.resetLabel || "Reset";
  audioAmplificationSection.hidden = !state.showAudioAmplification;
  audioAmplificationLabel.textContent = state.audioAmplificationLabel || "Amplification";
  audioAmplificationValue.textContent = `${Number(state.audioAmplificationDb) || 0} dB`;
  centerMixSection.hidden = !state.showCenterMix;
  centerMixLabel.textContent = state.centerMixLabel || "Center Mix Level";
  const centerMixDb = Number(state.centerMixLevelDb) || 0;
  centerMixValue.textContent = `${centerMixDb > 0 ? "+" : ""}${centerMixDb} dB`;
  centerMixReset.textContent = state.resetLabel || "Reset";
  nightModeSection.hidden = !state.showNightMode;
  nightModeLabel.textContent = state.nightModeLabel || "Night Mode";
  nightModeToggle.textContent = state.nightModeValueLabel || "Off";
  audioTrackList.textContent = "";
  const tracks = normalizeTracks(state.audioTracks);
  if (tracks.length === 0) {
    appendEmptyTrackState(audioTrackList, state.noAudioTracksLabel || "No audio tracks available");
    return;
  }
  tracks.forEach(track => {
    const row = document.createElement("button");
    row.type = "button";
    row.className = `track-row audio-track-row${track.selected ? " selected" : ""}`;
    if (track.selected) row.setAttribute("aria-current", "true");
    row.addEventListener("click", event => {
      event.stopPropagation();
      send("selectAudioTrack", trackIdValue(track));
      window.setTimeout(closePlayerModal, 120);
    });
    const copy = document.createElement("span");
    copy.className = "audio-track-copy";
    const name = document.createElement("span");
    name.className = "audio-track-name";
    name.textContent = track.label || displayLanguageName(track.language) || `Track ${Number(track.index || 0) + 1}`;
    copy.appendChild(name);
    const language = normalizedLanguageCode(track.language);
    if (language && language !== "und") {
      const detail = document.createElement("span");
      detail.className = "audio-track-language";
      detail.textContent = displayLanguageName(language);
      copy.appendChild(detail);
    }
    row.appendChild(copy);
    row.appendChild(buildCheckIcon());
    audioTrackList.appendChild(row);
  });
};

const normalizedLanguageCode = value => String(value || "")
  .trim()
  .toLowerCase()
  .replace(/_/g, "-");

const displayLanguageName = (language, fallback = "") => {
  const normalized = normalizedLanguageCode(language);
  if (!normalized || normalized === "__unknown__" || normalized === "und") return fallback || "Unknown";
  try {
    const locale = document.documentElement.lang || navigator.language || "en";
    const displayNames = new Intl.DisplayNames([locale], { type: "language" });
    return displayNames.of(normalized) || fallback || normalized.toUpperCase();
  } catch (_) {
    return fallback || normalized.toUpperCase();
  }
};

const subtitleSelectionOptions = () => normalizeItems(state.subtitleOptionItems).map(item => ({
  id: String(item.id || ""),
  kind: item.kind === "addon" ? "addon" : "builtIn",
  languageKey: String(item.languageKey || "__unknown__"),
  sourceLabel: String(item.sourceLabel || ""),
  title: String(item.title || ""),
  metadata: String(item.metadata || ""),
  formatBadge: String(item.formatBadge || ""),
  selected: Boolean(item.isSelected),
  autoSynced: Boolean(item.isAutoSynced),
  index: Number(item.index) || 0,
}));

const subtitleLanguages = () => normalizeItems(state.subtitleLanguageItems).map(item => ({
  key: String(item.key || "__unknown__"),
  count: Math.max(0, Number(item.count) || 0),
  label: String(item.label || ""),
  selected: Boolean(item.isSelected),
}));

const selectedSubtitleOption = options => options.find(option => option.selected) ||
  options.find(option => option.id === String(state.selectedSubtitleOptionId || ""));

const resetSubtitleSelectionState = () => {
  const options = subtitleSelectionOptions();
  const languages = subtitleLanguages();
  const selected = selectedSubtitleOption(options);
  const selectedLanguageKey = String(state.selectedSubtitleLanguageKey || "__off__");
  activeSubtitleLanguageKey = languages.some(item => item.key === selectedLanguageKey)
    ? selectedLanguageKey
    : (selected ? selected.languageKey : "__off__");
  pendingSubtitleOptionId = String(state.selectedSubtitleOptionId || (selected ? selected.id : ""));
  clearPendingCustomSubtitleStyling();
};

const appendSubtitleLanguageRow = item => {
  const row = document.createElement("button");
  row.type = "button";
  row.className = `track-row subtitle-language-row${item.key === activeSubtitleLanguageKey ? " selected" : ""}`;
  row.addEventListener("click", event => {
    event.stopPropagation();
    activeSubtitleLanguageKey = item.key;
    const options = subtitleSelectionOptions().filter(option => option.languageKey === item.key);
    pendingSubtitleOptionId = options.some(option => option.id === pendingSubtitleOptionId) ? pendingSubtitleOptionId : "";
    clearPendingCustomSubtitleStyling();
    showHiddenSubtitles();
    if (item.key === "__off__") send("selectBuiltInSubtitleTrack", -1);
    renderSubtitleModal();
    if (event.detail === 0 && item.key !== "__off__") {
      window.requestAnimationFrame(() => {
        const firstOption = addonSubtitleList.querySelector('.track-row:not([disabled]):not([hidden])');
        if (firstOption) firstOption.focus();
      });
    }
  });
  const label = document.createElement("span");
  label.className = "track-label";
  label.textContent = item.label;
  row.appendChild(label);
  if (item.count > 0) {
    const count = document.createElement("span");
    count.className = "subtitle-count";
    count.textContent = String(item.count);
    row.appendChild(count);
  }
  subtitleTrackList.appendChild(row);
};

const appendSubtitleOptionRow = option => {
  const selected = option.id === pendingSubtitleOptionId || (!pendingSubtitleOptionId && option.selected);
  const row = document.createElement("button");
  row.type = "button";
  row.className = `track-row subtitle-option-row${selected ? " selected" : ""}`;
  if (selected) row.setAttribute("aria-current", "true");
  row.addEventListener("click", event => {
    event.stopPropagation();
    pendingSubtitleOptionId = option.id;
    clearPendingCustomSubtitleStyling();
    showHiddenSubtitles();
    if (option.kind === "builtIn") send("selectBuiltInSubtitleTrack", option.index);
    else send("selectAddonSubtitle", option.index);
    renderSubtitleModal();
  });
  const copy = document.createElement("span");
  copy.className = "subtitle-option-copy";
  const sourceRow = document.createElement("span");
  sourceRow.className = "subtitle-source-row";
  const source = document.createElement("span");
  source.className = "subtitle-source-chip";
  source.textContent = option.sourceLabel;
  sourceRow.appendChild(source);
  if (option.autoSynced) {
    const chip = document.createElement("span");
    chip.className = "autosynced-chip";
    chip.innerHTML = '<svg aria-hidden="true"><use href="#icon-sync"></use></svg>';
    const text = document.createElement("span");
    text.textContent = state.autoSyncedLabel || "Auto synced";
    chip.appendChild(text);
    sourceRow.appendChild(chip);
  }
  copy.appendChild(sourceRow);
  const titleRow = document.createElement("span");
  titleRow.className = "subtitle-option-title-row";
  const title = document.createElement("span");
  title.className = "subtitle-option-title";
  title.textContent = option.title;
  titleRow.appendChild(title);
  if (option.formatBadge) {
    const badge = document.createElement("span");
    badge.className = "subtitle-format-chip";
    badge.textContent = option.formatBadge;
    titleRow.appendChild(badge);
  }
  copy.appendChild(titleRow);
  if (option.metadata) {
    const metadata = document.createElement("span");
    metadata.className = "subtitle-option-metadata";
    metadata.textContent = option.metadata;
    copy.appendChild(metadata);
  }
  row.appendChild(copy);
  row.appendChild(buildCheckIcon());
  addonSubtitleList.appendChild(row);
};

const appendSubtitleOptionsEmptyState = label => appendEmptyTrackState(addonSubtitleList, label);

const renderSubtitleSelectionRails = () => {
  const options = subtitleSelectionOptions();
  const languages = subtitleLanguages();
  const selected = selectedSubtitleOption(options);
  if (!languages.some(language => language.key === activeSubtitleLanguageKey)) {
    const selectedLanguage = languages.find(language => language.selected);
    activeSubtitleLanguageKey = selectedLanguage ? selectedLanguage.key : (selected ? selected.languageKey : "__off__");
  }
  if (!pendingSubtitleOptionId && selected && selected.languageKey === activeSubtitleLanguageKey) {
    pendingSubtitleOptionId = selected.id;
  }
  subtitleTrackList.textContent = "";
  languages.forEach(appendSubtitleLanguageRow);
  addonSubtitleList.textContent = "";
  const activeOptions = options.filter(option => option.languageKey === activeSubtitleLanguageKey);
  if (activeSubtitleLanguageKey === "__off__") {
    appendSubtitleOptionsEmptyState(state.noneLabel || "None");
  } else if (activeOptions.length > 0) {
    activeOptions.forEach(appendSubtitleOptionRow);
  } else if (state.isLoadingAddonSubtitles) {
    appendSubtitleOptionsEmptyState("Loading subtitles...");
  } else {
    appendSubtitleOptionsEmptyState(state.noSubtitlesLabel || "No subtitles found");
  }
  const styleVisible = activeSubtitleLanguageKey !== "__off__" && activeOptions.some(option =>
    option.id === pendingSubtitleOptionId || (!pendingSubtitleOptionId && option.selected));
  subtitleStyleRail.hidden = !styleVisible;
  subtitleStyleRail.parentElement.classList.toggle("style-visible", styleVisible);
  if (!styleVisible && fontPickerOpen) setFontPickerOpen(false);
  if (styleVisible) renderSubtitleStylePanel();
};

const formatDelay = delayMs => {
  const value = Number(delayMs) || 0;
  const sign = value >= 0 ? "+" : "-";
  const absolute = Math.abs(value);
  const seconds = Math.floor(absolute / 1000);
  const millis = absolute % 1000;
  return `${sign}${seconds}.${String(millis).padStart(3, "0")}s`;
};

const parseArgb = value => {
  const raw = String(value || "").replace("#", "");
  const hex = raw.length === 8 ? raw : `FF${raw.padStart(6, "0")}`;
  const alpha = parseInt(hex.slice(0, 2), 16);
  const red = parseInt(hex.slice(2, 4), 16);
  const green = parseInt(hex.slice(4, 6), 16);
  const blue = parseInt(hex.slice(6, 8), 16);
  return { alpha, red, green, blue, css: `rgba(${red}, ${green}, ${blue}, ${(alpha / 255).toFixed(3)})` };
};

const sameRgb = (left, right) => {
  const a = parseArgb(left);
  const b = parseArgb(right);
  return a.red === b.red && a.green === b.green && a.blue === b.blue;
};

const renderSwatches = (container, colors, selectedColor, eventType) => {
  container.textContent = "";
  const items = Array.isArray(colors) ? colors : [];
  items.forEach((color, index) => {
    const parsed = parseArgb(color);
    const swatch = document.createElement("button");
    swatch.type = "button";
    swatch.className = `swatch${parsed.alpha === 0 ? " transparent" : ""}${sameRgb(color, selectedColor) ? " selected" : ""}`;
    swatch.style.setProperty("--swatch", parsed.css);
    swatch.addEventListener("click", event => {
      event.stopPropagation();
      send(eventType, index);
    });
    container.appendChild(swatch);
  });
};

const renderAutoSyncCues = () => {
  autoSyncCueList.textContent = "";
  autoSyncReload.disabled = !state.hasSelectedAddonSubtitle;
  autoSyncCapture.disabled = !state.hasSelectedAddonSubtitle;
  if (!state.hasSelectedAddonSubtitle) {
    autoSyncStatus.textContent = state.selectAddonSubtitleFirstLabel || "Select an addon subtitle first";
    return;
  }
  if (state.subtitleAutoSyncIsLoading) {
    autoSyncStatus.textContent = state.loadingSubtitleLinesLabel || "Loading subtitle lines...";
  } else if (state.subtitleAutoSyncErrorMessage) {
    autoSyncStatus.textContent = state.subtitleAutoSyncErrorMessage;
  } else if (Number(state.subtitleAutoSyncCapturedPositionMs) >= 0 && normalizeItems(state.subtitleAutoSyncCues).length === 0) {
    autoSyncStatus.textContent = state.noSubtitleLinesFoundLabel || "No subtitle lines found";
  } else {
    autoSyncStatus.textContent = "";
  }
  normalizeItems(state.subtitleAutoSyncCues).forEach(cue => {
    const row = document.createElement("button");
    row.type = "button";
    row.className = "sync-cue";
    row.addEventListener("click", event => {
      event.stopPropagation();
      send("subtitleAutoSyncCue", Number(cue.index) || 0);
    });
    const time = document.createElement("span");
    time.className = "sync-time";
    time.textContent = cue.timeLabel || "";
    const text = document.createElement("span");
    text.className = "sync-text";
    text.dir = "auto";
    text.textContent = cue.text || "";
    row.appendChild(time);
    row.appendChild(text);
    autoSyncCueList.appendChild(row);
  });
};

const renderSubtitleStylePanel = () => {
  const style = state.subtitleStyle || {};
  const pendingOption = pendingSubtitleOptionId && pendingSubtitleOptionId !== String(state.selectedSubtitleOptionId || "")
    ? subtitleSelectionOptions().find(option => option.id === pendingSubtitleOptionId)
    : null;
  const showCustomStyleToggle = pendingOption
    ? false
    : state.showCustomSubtitleStyleToggle === true;
  const storedCustomStyling = state.customSubtitleStylingEnabled === true;
  if (!showCustomStyleToggle || (pendingCustomSubtitleStyling !== null && pendingCustomSubtitleStyling === storedCustomStyling)) {
    clearPendingCustomSubtitleStyling();
  }
  const customStylingEnabled = pendingCustomSubtitleStyling ?? storedCustomStyling;
  subtitleDelayLabel.textContent = state.subtitleDelayLabel || "Subtitle Delay";
  subtitleDelayValue.textContent = formatDelay(state.subtitleDelayMs);
  subtitleDelayReset.textContent = state.resetLabel || "Reset";
  autoSyncLabel.textContent = state.autoSyncLabel || "Auto Sync";
  syncByEarLabel.textContent = state.syncByEarLabel || "Sync by ear";
  syncByEarHint.textContent = state.syncByEarHint || "";
  syncByEarHeard.textContent = state.syncByEarHeardLabel || "Heard";
  syncByEarSaw.textContent = state.syncByEarSawLabel || "Saw";
  syncByEarHeard.classList.toggle("primary", Boolean(state.syncByEarHeardCaptured));
  syncByEarSaw.classList.toggle("primary", Boolean(state.syncByEarSawCaptured));
  autoSyncReload.textContent = state.reloadSmallLabel || "Reload";
  autoSyncCapture.textContent = state.captureLineLabel || "Capture";
  customSubtitleStyleSection.hidden = !showCustomStyleToggle;
  customSubtitleStyleLabel.textContent = state.customSubtitleStyleLabel || "Customize ASS/SSA styling";
  customSubtitleStyleToggle.textContent = customStylingEnabled
    ? (state.onLabel || "On")
    : (state.offLabel || "Off");
  customSubtitleStyleToggle.classList.toggle("primary", customStylingEnabled);
  customSubtitleStyleToggle.setAttribute("aria-pressed", customStylingEnabled ? "true" : "false");
  fontSizeLabel.textContent = state.fontSizeLabel || "Font Size";
  fontSizeValue.textContent = `${Number(style.fontSizeSp) || 18}sp`;
  outlineLabel.textContent = state.outlineLabel || "Outline";
  outlineToggle.textContent = style.outlineEnabled ? (state.onLabel || "On") : (state.offLabel || "Off");
  outlineToggle.classList.toggle("primary", Boolean(style.outlineEnabled));
  boldLabel.textContent = state.boldLabel || "Bold";
  boldToggle.textContent = style.bold ? (state.onLabel || "On") : (state.offLabel || "Off");
  boldToggle.classList.toggle("primary", Boolean(style.bold));
  bottomOffsetLabel.textContent = state.bottomOffsetLabel || "Bottom Offset";
  bottomOffsetValue.textContent = String(Number(style.bottomOffset) || 0);
  subtitleColorLabel.textContent = state.colorLabel || "Color";
  textOpacityLabel.textContent = state.textOpacityLabel || "Text Opacity";
  const textAlpha = Math.round((parseArgb(style.textColor).alpha / 255) * 100);
  textOpacityValue.textContent = `${textAlpha}%`;
  outlineColorLabel.textContent = state.outlineColorLabel || "Outline Color";
  subtitleStyleReset.textContent = state.resetDefaultsLabel || "Reset Defaults";
  subtitleFontLabel.textContent = state.fontLabel || "Font";
  const activeFont = (state.subtitleFonts || []).find(font => font.id === (style.fontId || "default"));
  subtitleFontName.textContent = activeFont ? activeFont.label : ((state.subtitleFonts || [])[0] || {}).label || "";
  renderFontPicker();
  shadowLabel.textContent = state.shadowLabel || "Drop shadow";
  shadowToggle.textContent = style.shadowEnabled ? (state.onLabel || "On") : (state.offLabel || "Off");
  shadowToggle.classList.toggle("primary", Boolean(style.shadowEnabled));
  shadowOpacityLabel.textContent = state.shadowOpacityLabel || "Shadow opacity";
  shadowOpacityValue.textContent = `${Number(style.shadowOpacity) || 0}%`;
  shadowSizeLabel.textContent = state.shadowSizeLabel || "Shadow size";
  shadowSizeValue.textContent = String(Number(style.shadowSize) || 1);
  renderSwatches(subtitleColorSwatches, state.subtitleColorSwatches, style.textColor, "subtitleTextColor");
  renderSwatches(outlineColorSwatches, state.subtitleColorSwatches, style.outlineColor, "subtitleOutlineColor");
  backgroundColorLabel.textContent = state.backgroundColorLabel || "Background Color";
  backgroundOpacityLabel.textContent = state.backgroundOpacityLabel || "Background opacity";
  backgroundOpacityValue.textContent = `${Math.round((parseArgb(style.backgroundColor).alpha / 255) * 100)}%`;
  renderSwatches(backgroundColorSwatches, state.subtitleColorSwatches, style.backgroundColor, "subtitleBackgroundColor");
  outlineColorSection.hidden = !style.outlineEnabled;
  shadowOpacitySection.hidden = !style.shadowEnabled;
  shadowSizeSection.hidden = !style.shadowEnabled;
  outlineBlurLabel.textContent = state.outlineBlurLabel || "Outline blur";
  outlineBlurValue.textContent = String(Number(style.outlineBlur) || 0);
  outlineBlurSection.hidden = !style.outlineEnabled;
  backgroundPerLineLabel.textContent = state.backgroundPerLineLabel || "Background per line";
  backgroundPerLineToggle.textContent = style.backgroundPerLine === false ? (state.offLabel || "Off") : (state.onLabel || "On");
  backgroundPerLineToggle.classList.toggle("primary", style.backgroundPerLine !== false);
  renderAutoSyncCues();
};

const isBuiltInFont = id => ["default", "sans", "serif", "mono"].includes(id);
const fontSampleFamily = id => ({ sans: "sans-serif", serif: "serif", mono: "monospace" })[id] || "inherit";

const renderFontPicker = () => {
  subtitleFontModalTitle.textContent = state.fontLabel || "Font";
  subtitleFontImport.textContent = state.fontImportLabel || "Import font";
  subtitleFontDone.textContent = state.doneLabel || "Done";
  subtitleFontHint.textContent = state.fontImportHint || "";
  subtitleFontError.textContent = state.fontImportError || "";
  subtitleFontError.hidden = !state.subtitleFontImportFailed;
  if (!fontPickerOpen) return;
  const selectedId = (state.subtitleStyle || {}).fontId || "default";
  subtitleFontList.textContent = "";
  (state.subtitleFonts || []).forEach((font, index) => {
    const wrapper = document.createElement("div");
    wrapper.className = "font-option";
    const row = document.createElement("button");
    row.type = "button";
    row.className = `track-row${font.id === selectedId ? " selected" : ""}`;
    row.addEventListener("click", event => {
      event.stopPropagation();
      send("subtitleFont", index);
    });
    const sample = document.createElement("span");
    sample.className = "font-option-sample";
    sample.style.fontFamily = fontSampleFamily(font.id);
    sample.textContent = "Aa";
    const label = document.createElement("span");
    label.className = "track-label";
    label.textContent = font.label;
    row.append(sample, label);
    if (font.id === selectedId) row.appendChild(buildCheckIcon());
    wrapper.appendChild(row);
    if (!isBuiltInFont(font.id)) {
      const remove = document.createElement("button");
      remove.type = "button";
      remove.className = "panel-button";
      remove.textContent = "×";
      remove.setAttribute("aria-label", (state.fontRemoveLabel || "Remove {name}").replace("{name}", font.label));
      remove.addEventListener("click", event => {
        event.stopPropagation();
        send("subtitleFontRemove", index);
      });
      wrapper.appendChild(remove);
    }
    subtitleFontList.appendChild(wrapper);
  });
};

const setFontPickerOpen = open => {
  const wasOpen = fontPickerOpen;
  fontPickerOpen = open;
  if (open) {
    if (!wasOpen) fontPickerOpener = document.activeElement;
    renderFontPicker();
  }
  setModalVisibility(subtitleFontModal, open);
  if (open) {
    focusIntoModal(subtitleFontModal);
  } else if (wasOpen && activeModal) {
    // Back to the subtitles panel control that opened the picker.
    // (When the whole modal is closing, closePlayerModal restores next.)
    restoreModalFocus(fontPickerOpener);
    fontPickerOpener = null;
  }
};

const subtitleSyncStatusIcons = {
  synced: "icon-check",
  not_needed: "icon-sync-status-arrow",
  in_progress: "icon-sync",
  no_fit: "icon-sync-status-priority",
  no_reference: "icon-sync-status-minus",
  failed: "icon-sync-status-close",
};

const renderSubtitleSyncStatus = () => {
  const syncState = state.subtitleSyncState || "";
  subtitleSyncStatus.hidden = !syncState;
  subtitleModal.classList.toggle("has-sync-status", Boolean(syncState));
  subtitleSyncStatus.dataset.state = syncState;
  subtitleSyncStatus.textContent = "";
  if (!syncState) return;
  const icon = document.createElement("span");
  icon.className = "subtitle-sync-status-icon";
  icon.innerHTML = `<svg aria-hidden="true"><use href="#${subtitleSyncStatusIcons[syncState] || "icon-sync"}"></use></svg>`;
  const text = document.createElement("span");
  text.className = "subtitle-sync-status-text";
  const title = document.createElement("span");
  title.className = "subtitle-sync-status-title";
  title.textContent = state.subtitleSyncStatusTitle || "Auto sync status";
  const label = document.createElement("span");
  label.className = "subtitle-sync-status-label";
  label.textContent = state.subtitleSyncStateLabel || "";
  text.append(title, label);
  subtitleSyncStatus.append(icon, text);
};

const renderSubtitleModal = () => {
  subtitlePanelTitle.textContent = state.subtitlesPanelTitle || "Subtitles";
  subtitleLanguageRailTitle.textContent = state.subtitleLanguagesLabel || "Languages";
  subtitleOptionsRailTitle.textContent = state.subtitlesPanelTitle || "Subtitles";
  subtitleStyleRailTitle.textContent = state.subtitleStyleTabLabel || "Style";
  renderSubtitleSelectionRails();
  renderSubtitleSyncStatus();
};

const filterRows = document.querySelectorAll(".filter-row");
let filterRowPointerId = null;
let filterRowStartX = null;
let filterRowStartY = null;
let filterRowDragging = false;

const resetFilterRowDragHelpers = () => {
  filterRowPointerId = null;
  filterRowStartX = null;
  filterRowStartY = null;
  filterRowDragging = false;
};

const releaseFilterRowPointerCaptures = () => {
  filterRows.forEach(filterRow => {
    if (filterRow?.hasPointerCapture(filterRowPointerId)) {
      filterRow.releasePointerCapture(filterRowPointerId);
      resetFilterRowDragHelpers();
    }
  });
};

filterRows.forEach(filterRow => {
  const setXYValues = (event) => {
    filterRowStartX = event.screenX;
    filterRowStartY = event.screenY;
  };
  const prepareDrag = (event) => {
    resetFilterRowDragHelpers();
    setXYValues(event);
  }
  const shouldDragStart = (event) => {
    const dx = Math.abs(event.screenX - filterRowStartX);
    const dy = Math.abs(event.screenY - filterRowStartY);
    if (dx > 8 || dy > 8) {
      filterRow.setPointerCapture(event.pointerId);
      filterRowPointerId = event.pointerId;
      filterRowDragging = true;
    }
  };
  const clearDrag = (event) => {
    filterRow.releasePointerCapture(event.pointerId);
    resetFilterRowDragHelpers();
  };
  const drag = (event) => {
    if (filterRowStartX && !filterRowDragging) shouldDragStart(event);
    if (filterRow.hasPointerCapture(event.pointerId)) filterRow.scrollLeft -= event.movementX;
  };

  filterRow.addEventListener("pointerdown", (event) => {
    if (event.button == 0) prepareDrag(event);
  });
  filterRow.addEventListener("pointermove", drag);
  filterRow.addEventListener("pointerup", clearDrag);
  filterRow.addEventListener("pointercancel", clearDrag);
});

const normalizeItems = items =>
  Array.isArray(items) ? items.filter(item => item && typeof item === "object") : [];

const scrollChildIntoContainer = (container, child, axis = "x", behavior = "instant", blockAlign = "start") => {
  if (!container || !child) return;
  if (axis === "x") {
    const left = Math.max(0, child.offsetLeft - container.offsetLeft);
    if (behavior === "smooth" && typeof container.scrollTo === "function") {
      container.scrollTo({ left, behavior: "smooth" });
    } else {
      container.scrollLeft = left;
    }
    return;
  }
  const offset = blockAlign === "center"
    ? child.offsetTop - container.offsetTop - (container.clientHeight / 2)
    : child.offsetTop - container.offsetTop;
  container.scrollTop = Math.max(0, offset);
};

const appendFilterChip = (container, label, selected, onSelect, isLoading = false, hasError = false) => {
  const chip = document.createElement("button");
  chip.type = "button";
  chip.className = `filter-chip${selected ? " selected" : ""}${hasError ? " has-error" : ""}`;
  if (isLoading) {
    const loading = document.createElement("span");
    loading.className = "filter-chip-loading";
    chip.appendChild(loading);
  }
  const text = document.createElement("span");
  text.textContent = label;
  chip.appendChild(text);
  chip.addEventListener("click", event => {
    event.stopPropagation();
    if (!selected) {
      scrollChildIntoContainer(container, chip, "x", "smooth");
      onSelect();
    }
  });
  container.appendChild(chip);
};

const renderFilterRow = (container, filters, selectedId, onSelect) => {
  container.textContent = "";
  const list = normalizeItems(filters);
  container.hidden = list.length === 0;
  list.forEach(filter => {
    appendFilterChip(
      container,
      filter.label || state.allFilterLabel || "All",
      String(filter.id ?? "") === String(selectedId ?? ""),
      () => onSelect(String(filter.id ?? "")),
      Boolean(filter.isLoading),
      Boolean(filter.hasError),
    );
  });
};

const SourceRowEstimatedHeight = 116;
const SourceRowGap = 8;
const SourceRowOverscanPx = 720;

const sourceKeyForItems = items => {
  const first = items[0] || {};
  const last = items[items.length - 1] || {};
  return [
    sourceFilterId || "",
    items.length,
    first.index == null ? "" : first.index,
    first.label || "",
    last.index == null ? "" : last.index,
    last.label || "",
  ].join("\u0001");
};

const resetSourceVirtualState = (items, key) => {
  sourceVirtualKey = key;
  sourceVirtualItems = items;
  sourceVirtualHeights = new Array(items.length).fill(SourceRowEstimatedHeight);
  sourceVirtualOffsets = [];
  sourceVirtualTotalHeight = 0;
  sourceVirtualSpacer = null;
  window.cancelAnimationFrame(sourceVirtualRenderRaf);
  sourceVirtualRenderRaf = 0;
};

const rebuildSourceVirtualLayout = () => {
  let offset = 0;
  sourceVirtualOffsets = sourceVirtualItems.map((_, index) => {
    const current = offset;
    offset += sourceVirtualHeights[index] || SourceRowEstimatedHeight;
    if (index < sourceVirtualItems.length - 1) offset += SourceRowGap;
    return current;
  });
  sourceVirtualTotalHeight = offset;
  if (sourceVirtualSpacer) {
    sourceVirtualSpacer.style.height = `${sourceVirtualTotalHeight}px`;
  }
};

const sourceIndexForOffset = offset => {
  let low = 0;
  let high = sourceVirtualOffsets.length - 1;
  let result = 0;
  while (low <= high) {
    const mid = Math.floor((low + high) / 2);
    const rowBottom = sourceVirtualOffsets[mid] + (sourceVirtualHeights[mid] || SourceRowEstimatedHeight);
    if (rowBottom < offset) {
      low = mid + 1;
    } else {
      result = mid;
      high = mid - 1;
    }
  }
  return result;
};

const buildSourceRow = (item, onSelect) => {
  const row = document.createElement("button");
  row.type = "button";
  row.className = `track-row stream-row source-row${item.isCurrent ? " selected" : ""}${item.isEnabled === false ? " disabled" : ""}`;
  row.disabled = item.isEnabled === false;
  row.addEventListener("click", event => {
    event.stopPropagation();
    onSelect(item);
  });

  const copy = document.createElement("span");
  copy.className = "track-copy";

  const top = document.createElement("span");
  top.className = "track-row-top";
  const name = document.createElement("span");
  name.className = "stream-name";
  name.textContent = item.label || "Stream";
  top.appendChild(name);
  if (item.isCurrent) {
    const chip = document.createElement("span");
    chip.className = "status-chip";
    chip.textContent = state.playingLabel || "Playing";
    top.appendChild(chip);
  }

  let subtitle = null;
  if (item.subtitle) {
    subtitle = document.createElement("span");
    subtitle.className = "stream-subtitle";
    subtitle.textContent = item.subtitle;
  }

  const isTopPlacement = (item.badgePlacement || "").toUpperCase() === "TOP";
  const badges = Array.isArray(item.badges) ? item.badges.filter(b => b && b.imageURL) : [];
  const hasSize = Boolean(item.formattedSize);
  let badgeRow = null;
  if (badges.length > 0 || hasSize) {
    badgeRow = document.createElement("span");
    badgeRow.className = `stream-badge-row${isTopPlacement ? " badge-placement-top" : ""}`;

    badges.forEach(badge => {
      const container = document.createElement("span");
      container.className = "stream-badge-chip-container";
      
      const tagStyle = (badge.tagStyle || "").trim().toLowerCase();
      const isFilled = tagStyle === "filled";
      
      if (badge.tagColor && isFilled) {
        const bg = formatCssColor(badge.tagColor);
        if (bg) container.style.backgroundColor = bg;
      }
      
      if (badge.borderColor) {
        const borderCol = formatCssColor(badge.borderColor);
        if (borderCol) container.style.border = `1px solid ${borderCol}`;
      }

      const img = document.createElement("img");
      img.className = "stream-badge-chip-img";
      img.alt = badge.name || "";
      img.loading = "lazy";
      setImageSource(img, badge.imageURL);
      container.appendChild(img);
      badgeRow.appendChild(container);
    });

    if (hasSize) {
      const sizeBadge = document.createElement("span");
      sizeBadge.className = "stream-size-badge";
      sizeBadge.textContent = item.formattedSize;
      badgeRow.appendChild(sizeBadge);
    }
  }

  if (isTopPlacement) {
    if (badgeRow) copy.appendChild(badgeRow);
    copy.appendChild(top);
    if (subtitle) copy.appendChild(subtitle);
  } else {
    copy.appendChild(top);
    if (subtitle) copy.appendChild(subtitle);
    if (badgeRow) copy.appendChild(badgeRow);
  }

  row.appendChild(copy);

  if (item.showAddonLogo && (item.addonLogo || item.addonName)) {
    const addonCol = document.createElement("span");
    addonCol.className = "stream-addon-col";

    if (item.addonLogo) {
      const logoImg = document.createElement("img");
      logoImg.className = "stream-addon-logo";
      logoImg.alt = item.addonName || "";
      setImageSource(logoImg, item.addonLogo);
      addonCol.appendChild(logoImg);
    }

    if (item.addonName) {
      const addonLabel = document.createElement("span");
      addonLabel.className = "stream-addon-label";
      addonLabel.textContent = item.addonName;
      addonCol.appendChild(addonLabel);
    }

    row.appendChild(addonCol);
  }

  return row;
};

const renderSourceVirtualRows = () => {
  sourceVirtualRenderRaf = 0;
  if (!sourceVirtualSpacer) return;
  const count = sourceVirtualItems.length;
  if (count === 0) return;

  const viewportTop = Math.max(0, sourceList.scrollTop - SourceRowOverscanPx);
  const viewportBottom = sourceList.scrollTop + sourceList.clientHeight + SourceRowOverscanPx;
  const start = sourceIndexForOffset(viewportTop);
  let end = start;
  while (end < count && sourceVirtualOffsets[end] <= viewportBottom) {
    end += 1;
  }
  end = Math.min(count, Math.max(end + 1, start + 1));

  sourceVirtualSpacer.textContent = "";
  const fragment = document.createDocumentFragment();
  const rendered = [];
  for (let index = start; index < end; index += 1) {
    const item = sourceVirtualItems[index];
    const wrapper = document.createElement("div");
    wrapper.className = "source-virtual-row";
    wrapper.style.transform = `translateY(${sourceVirtualOffsets[index]}px)`;
    const row = buildSourceRow(item, selected => {
      send("selectSource", Number(selected.index) || 0);
      window.setTimeout(closePlayerModal, 120);
    });
    wrapper.appendChild(row);
    fragment.appendChild(wrapper);
    rendered.push({ index, wrapper });
  }
  sourceVirtualSpacer.appendChild(fragment);

  window.requestAnimationFrame(() => {
    let changed = false;
    rendered.forEach(({ index, wrapper }) => {
      const measured = Math.ceil(wrapper.getBoundingClientRect().height);
      if (measured > 0 && Math.abs((sourceVirtualHeights[index] || SourceRowEstimatedHeight) - measured) > 1) {
        sourceVirtualHeights[index] = measured;
        changed = true;
      }
    });
    if (changed) {
      rebuildSourceVirtualLayout();
      requestSourceVirtualRender();
    }
  });
};

const requestSourceVirtualRender = () => {
  if (sourceVirtualRenderRaf) return;
  sourceVirtualRenderRaf = window.requestAnimationFrame(renderSourceVirtualRows);
};

const renderSourceModal = (modalOpened = false) => {
  sourcePanelTitle.textContent = state.sourcesPanelTitle || "Sources";
  sourceReloadButton.textContent = state.reloadLabel || "Reload";
  sourceCloseButton.textContent = state.panelCloseLabel || "Close";
  sourceContextLabel.textContent = state.episodeText || state.title || "";
  sourceContextLabel.hidden = !sourceContextLabel.textContent;

  const filters = normalizeItems(state.sourceFilters);
  if (sourceFilterId && !filters.some(filter => String(filter.id || "") === sourceFilterId)) {
    sourceFilterId = "";
  }
  renderFilterRow(sourceFilterList, filters, sourceFilterId, id => {
    sourceFilterId = id;
    sourceList.scrollTop = 0;
    renderSourceModal(true);
  });

  if (!modalOpened || !sourceVirtualSpacer) {
    window.requestAnimationFrame(() => {
      scrollChildIntoContainer(sourceFilterList, sourceFilterList.querySelector(".filter-chip.selected"), "x");
    });
  }

  sourceList.textContent = "";
  sourceList.classList.remove("virtualized");
  let items = normalizeItems(state.sourceItems);
  if (sourceFilterId) {
    items = items.filter(item => String(item.filterId || "") === sourceFilterId);
  }
  if (items.length === 0) {
    sourceVirtualItems = [];
    sourceVirtualSpacer = null;
    window.cancelAnimationFrame(sourceVirtualRenderRaf);
    sourceVirtualRenderRaf = 0;
    appendEmptyTrackState(
      sourceList,
      state.sourceIsLoading ? "Loading streams..." : (state.noStreamsLabel || "No streams found"),
    );
    return;
  }
  const nextKey = sourceKeyForItems(items);
  if (nextKey !== sourceVirtualKey) {
    resetSourceVirtualState(items, nextKey);
    sourceList.scrollTop = 0;
  } else {
    sourceVirtualItems = items;
  }
  sourceList.classList.add("virtualized");
  sourceVirtualSpacer = document.createElement("div");
  sourceVirtualSpacer.className = "source-virtual-spacer";
  sourceList.appendChild(sourceVirtualSpacer);
  rebuildSourceVirtualLayout();
  requestSourceVirtualRender();
};

const appendEpisodeRow = (container, item) => {
  const row = document.createElement("button");
  row.type = "button";
  row.className = `track-row episode-row${item.isCurrent ? " selected" : ""}`;
  if (item.isCurrent) row.setAttribute("aria-current", "true");
  row.addEventListener("click", event => {
    event.stopPropagation();
    send("selectEpisode", Number(item.index) || 0);
  });

  const thumb = document.createElement("span");
  thumb.className = `episode-thumb${state.blurUnwatchedEpisodes && !item.isWatched && !item.isCurrent ? " blurred" : ""}`;
  if (item.thumbnail) {
    const image = document.createElement("img");
    image.alt = "";
    image.loading = "lazy";
    setImageSource(image, item.thumbnail);
    thumb.appendChild(image);
  }
  if (item.code) {
    const code = document.createElement("span");
    code.className = "episode-code";
    code.textContent = item.code;
    thumb.appendChild(code);
  }
  if (item.isWatched) {
    const watched = document.createElement("span");
    watched.className = "episode-watched";
    watched.appendChild(buildCheckIcon());
    thumb.appendChild(watched);
  }
  row.appendChild(thumb);

  const copy = document.createElement("span");
  copy.className = "episode-copy";
  const name = document.createElement("span");
  name.className = "episode-name";
  name.textContent = item.title || item.code || "Episode";
  copy.appendChild(name);
  if (item.released) {
    const released = document.createElement("span");
    released.className = "episode-release";
    released.textContent = item.released;
    copy.appendChild(released);
  }
  if (item.overview) {
    const overview = document.createElement("span");
    overview.className = "episode-overview";
    overview.textContent = item.overview;
    copy.appendChild(overview);
  }
  row.appendChild(copy);
  container.appendChild(row);
};

const ensureEpisodeSeason = (modalOpened) => {
  const seasons = normalizeItems(state.episodeSeasons);
  if (seasons.length === 0) {
    selectedEpisodeSeason = null;
    rememberedEpisodeSeason = null;
    return null;
  }
  if (
    selectedEpisodeSeason == null ||
    !seasons.some(season => Number(season.season) === Number(selectedEpisodeSeason))
  ) {
    const preferred = seasons.find(season => Boolean(season.isSelected)) || seasons[0];
    selectedEpisodeSeason = Number(preferred.season) || 0;
    rememberedEpisodeSeason = selectedEpisodeSeason;
  }
  return modalOpened ? selectedEpisodeSeason : rememberedEpisodeSeason;
};

const compareArrays = (prevArray, currArray) => {
  if (prevArray === null || currArray === null) return false;
  if (!Array.isArray(prevArray) || !Array.isArray(currArray)) return false;
  if (prevArray.length !== currArray.length) return false;
  return (JSON.stringify(currArray) === JSON.stringify(prevArray));
};

const renderEpisodeList = (modalOpened = false) => {
  episodesPanelTitle.textContent = state.episodesPanelTitle || "Episodes";
  episodesCloseButton.textContent = state.panelCloseLabel || "Close";

  const selectedSeason = ensureEpisodeSeason(modalOpened);
  const seasons = normalizeItems(state.episodeSeasons);
  renderFilterRow(
    seasonFilterList,
    seasons.map(season => ({ id: String(season.season), label: season.label })),
    selectedSeason == null ? "" : String(selectedSeason),
    id => {
      selectedEpisodeSeason = Number(id);
      currentEpisodeItems = [];
      renderEpisodeList(true);
    },
  );

  if (!modalOpened) {
    window.requestAnimationFrame(() => {
      scrollChildIntoContainer(seasonFilterList, seasonFilterList.querySelector(".filter-chip.selected"), "x");
    });
  }

  let items = normalizeItems(state.episodeItems);
  if (selectedSeason != null) {
    items = items.filter(item => Number(item.season) === Number(selectedSeason));
  }
  if (items.length === 0) {
    episodeList.textContent = "";
    appendEmptyTrackState(episodeList, state.noEpisodesLabel || "No episodes available");
    return;
  }

  if (!compareArrays(currentEpisodeItems, items)) {
    episodeList.textContent = "";
    items.forEach(item => appendEpisodeRow(episodeList, item));
    currentEpisodeItems = items;

    window.requestAnimationFrame(() => {
      const selectedEpisode = episodeList.querySelector(".track-row.episode-row.selected");
      if (selectedEpisode) {
        scrollChildIntoContainer(episodeList, selectedEpisode, "y");
      } else {
        episodeList.scrollTop = 0;
      }
    });
  }
};

const renderEpisodeStreams = (modalOpened = false) => {
  streamsPanelTitle.textContent = state.streamsPanelTitle || "Streams";
  episodeBackButton.textContent = state.backLabel || "Back";
  episodeReloadButton.textContent = state.reloadLabel || "Reload";
  episodeStreamsCloseButton.textContent = state.panelCloseLabel || "Close";
  episodeStreamContextLabel.textContent = state.selectedEpisodeLabel || "";
  episodeStreamContextLabel.hidden = !episodeStreamContextLabel.textContent;

  const filters = normalizeItems(state.episodeStreamFilters);
  if (episodeStreamFilterId && !filters.some(filter => String(filter.id || "") === episodeStreamFilterId)) {
    episodeStreamFilterId = "";
  }
  renderFilterRow(episodeStreamFilterList, filters, episodeStreamFilterId, id => {
    episodeStreamFilterId = id;
    episodeStreamList.scrollTop = 0;
    currentEpisodeStreamItems = [];
    renderEpisodeStreams(true);
  });

  if (!modalOpened && currentEpisodeStreamItems?.length === 0) {
    window.requestAnimationFrame(() => {
      scrollChildIntoContainer(episodeStreamFilterList, episodeStreamFilterList.querySelector(".filter-chip.selected"), "x");
    });
  }

  let items = normalizeItems(state.episodeStreamItems);
  if (episodeStreamFilterId) {
    items = items.filter(item => String(item.filterId || "") === episodeStreamFilterId);
  }
  if (items.length === 0) {
    episodeStreamList.textContent = "";
    appendEmptyTrackState(
      episodeStreamList,
      state.episodeStreamsIsLoading ? "Loading streams..." : (state.noStreamsLabel || "No streams found"),
    );
    return;
  }
  if (!compareArrays(currentEpisodeStreamItems, items)) {
    episodeStreamList.textContent = "";
    items.forEach(item => {
      episodeStreamList.appendChild(buildSourceRow(item, selected => {
        send("selectEpisodeStream", Number(selected.index) || 0);
        window.setTimeout(closePlayerModal, 120);
      }));
    });
    currentEpisodeStreamItems = items;
  };
};

const renderEpisodesModal = (modalOpened = false) => {
  const showStreams = Boolean(state.episodeStreamsVisible);
  episodeListView.hidden = showStreams;
  episodeStreamsView.hidden = !showStreams;
  if (showStreams) {
    renderEpisodeStreams();
  } else {
    renderEpisodeList(modalOpened);
  }
};

const setInputValue = (input, value) => {
  if (document.activeElement !== input && input.value !== value) {
    input.value = value;
  }
};

const renderSubmitIntroModal = () => {
  submitIntroPanelTitle.textContent = state.submitIntroPanelTitle || "Submit Timestamps";
  submitIntroCloseButton.textContent = state.panelCloseLabel || "Close";
  segmentTypeLabel.textContent = state.submitIntroSegmentTypeLabel || "SEGMENT TYPE";
  segmentIntroButton.textContent = state.submitIntroSegmentIntroLabel || "Intro";
  segmentRecapButton.textContent = state.submitIntroSegmentRecapLabel || "Recap";
  segmentOutroButton.textContent = state.submitIntroSegmentOutroLabel || "Outro";
  startTimeLabel.textContent = state.submitIntroStartTimeLabel || "START TIME (MM:SS)";
  endTimeLabel.textContent = state.submitIntroEndTimeLabel || "END TIME (MM:SS)";
  captureStartButton.textContent = state.submitIntroCaptureLabel || "Capture";
  captureEndButton.textContent = state.submitIntroCaptureLabel || "Capture";
  submitIntroCancelButton.textContent = state.cancelLabel || "Cancel";
  submitIntroSubmitButton.textContent = state.isSubmitIntroSubmitting
    ? `${state.submitIntroSubmitLabel || "Submit"}...`
    : (state.submitIntroSubmitLabel || "Submit");
  submitIntroSubmitButton.disabled = Boolean(state.isSubmitIntroSubmitting);

  [segmentIntroButton, segmentRecapButton, segmentOutroButton].forEach(button => {
    button.classList.toggle("selected", button.dataset.segment === submitIntroDraft.segmentType);
  });
  setInputValue(submitIntroStartInput, submitIntroDraft.startTime);
  setInputValue(submitIntroEndInput, submitIntroDraft.endTime);
  submitIntroStatus.textContent = submitIntroDraft.status || state.submitIntroStatusMessage || "";
};

const renderP2pConsentModal = () => {
  p2pConsentTitle.textContent = state.p2pConsentTitle || "P2P Streaming";
  p2pConsentBody.textContent = state.p2pConsentBody || "";
  p2pConsentCloseButton.textContent = state.p2pConsentCancelLabel || "Cancel";
  p2pConsentCancelButton.textContent = state.p2pConsentCancelLabel || "Cancel";
  p2pConsentEnableButton.textContent = state.p2pConsentEnableLabel || "Enable P2P";
};

const formatChapterClock = ms => {
  const total = Math.max(0, Math.floor(ms / 1000));
  const hours = Math.floor(total / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  const seconds = total % 60;
  const pad = value => String(value).padStart(2, "0");
  return hours > 0 ? `${hours}:${pad(minutes)}:${pad(seconds)}` : `${pad(minutes)}:${pad(seconds)}`;
};

const currentChapterIndex = chapters => {
  // Follow the scrub/fine-seek target, not the pre-scrub playback position,
  // so the chapter title tracks the thumb across chapter boundaries.
  const positionMs = displayedPositionMs();
  let index = -1;
  chapters.forEach((chapter, i) => {
    if (chapter.startMs <= positionMs) index = i;
  });
  return index;
};

let chapterListSignature = "";

let streamInfoSignature = "";

const renderStreamInfoModal = () => {
  const sections = Array.isArray(state.streamInfoSections) ? state.streamInfoSections : [];
  const signature = JSON.stringify(sections);
  if (signature === streamInfoSignature) return;
  streamInfoSignature = signature;
  streamInfoContent.textContent = "";
  sections.forEach(section => {
    const block = document.createElement("div");
    block.className = "stream-info-section";
    const title = document.createElement("div");
    title.className = "stream-info-section-title";
    title.textContent = String(section.title || "").toUpperCase();
    block.appendChild(title);
    if (section.name) {
      const head = document.createElement("div");
      head.className = "stream-info-source";
      if (section.logo) {
        const logo = document.createElement("img");
        logo.className = "stream-info-logo";
        logo.alt = "";
        logo.draggable = false;
        logo.addEventListener("error", () => logo.remove());
        logo.src = section.logo;
        head.appendChild(logo);
      }
      const names = document.createElement("div");
      names.className = "stream-info-names";
      const name = document.createElement("div");
      name.className = "stream-info-name";
      name.textContent = section.name;
      names.appendChild(name);
      if (section.subtitle) {
        const subtitle = document.createElement("div");
        subtitle.className = "stream-info-secondary";
        subtitle.textContent = section.subtitle;
        names.appendChild(subtitle);
      }
      head.appendChild(names);
      block.appendChild(head);
      if (section.description) {
        const description = document.createElement("div");
        description.className = "stream-info-secondary";
        description.textContent = section.description;
        block.appendChild(description);
      }
    }
    if (Array.isArray(section.items) && section.items.length) {
      const row = document.createElement("div");
      row.className = "stream-info-row";
      section.items.forEach(item => {
        const cell = document.createElement("div");
        cell.className = "stream-info-item";
        const label = document.createElement("div");
        label.className = "stream-info-label";
        label.textContent = item.label;
        const value = document.createElement("div");
        value.className = "stream-info-value";
        value.textContent = item.value;
        cell.append(label, value);
        row.appendChild(cell);
      });
      block.appendChild(row);
    }
    streamInfoContent.appendChild(block);
  });
};

const renderChaptersModal = (modalOpened = false) => {
  const chapters = Array.isArray(state.chapters) ? state.chapters : [];
  const durationMs = Math.max(0, Number(state.durationMs) || 0);
  const positionMs = displayedPositionMs();
  chaptersPanelTitle.textContent = state.chaptersPanelTitle || "Chapters";
  chaptersCloseButton.textContent = state.panelCloseLabel || "Close";
  const signature = JSON.stringify(chapters);
  if (signature !== chapterListSignature) {
    chapterListSignature = signature;
    chapterList.textContent = "";
    chapters.forEach((chapter, index) => {
      const row = document.createElement("button");
      row.type = "button";
      row.className = "chapter-row";
      row.addEventListener("click", event => {
        event.stopPropagation();
        send("selectChapter", index);
        window.setTimeout(closePlayerModal, 120);
      });
      const main = document.createElement("span");
      main.className = "chapter-row-main";
      const lead = document.createElement("span");
      lead.className = "chapter-row-lead";
      lead.textContent = String(index + 1);
      const name = document.createElement("span");
      name.className = "chapter-row-name";
      name.textContent = chapter.title;
      const time = document.createElement("span");
      time.className = "chapter-row-time";
      time.textContent = formatChapterClock(chapter.startMs);
      main.append(lead, name, time);
      const extra = document.createElement("span");
      extra.className = "chapter-row-extra";
      extra.hidden = true;
      const bar = document.createElement("span");
      bar.className = "chapter-row-bar";
      bar.appendChild(document.createElement("span"));
      const remaining = document.createElement("span");
      remaining.className = "chapter-row-remaining";
      extra.append(bar, remaining);
      row.append(main, extra);
      chapterList.appendChild(row);
    });
  }
  const current = currentChapterIndex(chapters);
  Array.from(chapterList.children).forEach((row, index) => {
    const isCurrent = index === current;
    row.classList.toggle("current", isCurrent);
    const lead = row.querySelector(".chapter-row-lead");
    const hasIcon = lead.firstElementChild !== null;
    if (isCurrent && !hasIcon) {
      lead.innerHTML = '<svg aria-hidden="true"><use href="#icon-play"></use></svg>';
    } else if (!isCurrent && hasIcon) {
      lead.textContent = String(index + 1);
    }
    const extra = row.querySelector(".chapter-row-extra");
    extra.hidden = !isCurrent;
    if (!isCurrent) return;
    const startMs = chapters[index].startMs;
    const endMs = chapters[index + 1] ? chapters[index + 1].startMs : durationMs;
    if (endMs > startMs) {
      const fraction = Math.min(1, Math.max(0, (positionMs - startMs) / (endMs - startMs)));
      row.querySelector(".chapter-row-bar > span").style.width = `${fraction * 100}%`;
      row.querySelector(".chapter-row-remaining").textContent = (state.chapterRemainingTemplate || "{time} left")
        .replace("{time}", formatChapterClock(Math.max(0, endMs - positionMs)));
    }
  });
  if (modalOpened && current >= 0) {
    const row = chapterList.children[current];
    if (row) scrollChildIntoContainer(chapterList, row, "y", "instant", "center");
  }
};

let chapterMarksSignature = "";
let lastChapterMarksRef = null;
let lastChapterMarksDurationMs = -1;

const renderChapterMarks = () => {
  const chapters = Array.isArray(state.chapters) ? state.chapters : [];
  const durationMs = Math.max(0, Number(state.durationMs) || 0);
  // playerUpdate keeps the chapters array reference stable, so the common
  // case skips signature building entirely.
  const marksUnchanged = state.chapters === lastChapterMarksRef &&
    durationMs === lastChapterMarksDurationMs;
  lastChapterMarksRef = state.chapters;
  lastChapterMarksDurationMs = durationMs;
  const signature = marksUnchanged ? chapterMarksSignature
    : `${durationMs}|${JSON.stringify(chapters.map(chapter => chapter.startMs))}`;
  if (signature !== chapterMarksSignature) {
    chapterMarksSignature = signature;
    chapterMarks.textContent = "";
    if (durationMs > 0) {
      chapters.forEach(chapter => {
        const fraction = chapter.startMs / durationMs;
        if (fraction <= 0 || fraction >= 1) return;
        const mark = document.createElement("span");
        mark.className = "chapter-mark";
        mark.style.left = `${fraction * 100}%`;
        chapterMarks.appendChild(mark);
      });
    }
  }
  const index = currentChapterIndex(chapters);
  setText(chapterTitle, index >= 0 && state.chapterTitleEnabled !== false ? chapters[index].title : "");
};

let discTitleListSignature = "";

const renderDiscTitlesModal = (modalOpened = false) => {
  const titles = Array.isArray(state.discTitles) ? state.discTitles : [];
  discTitlesPanelTitle.textContent = state.discTitlesPanelTitle || "Disc titles";
  discTitlesCloseButton.textContent = state.panelCloseLabel || "Close";
  const signature = JSON.stringify(titles);
  if (signature === discTitleListSignature) return;
  discTitleListSignature = signature;
  discTitleList.textContent = "";
  let currentRow = null;
  titles.forEach((title, index) => {
    const row = document.createElement("button");
    row.type = "button";
    row.className = "chapter-row" + (title.isCurrent ? " current" : "");
    row.addEventListener("click", event => {
      event.stopPropagation();
      send("selectDiscTitle", index);
      window.setTimeout(closePlayerModal, 120);
    });
    const main = document.createElement("span");
    main.className = "chapter-row-main";
    const lead = document.createElement("span");
    lead.className = "chapter-row-lead";
    if (title.isCurrent) {
      lead.innerHTML = '<svg aria-hidden="true"><use href="#icon-play"></use></svg>';
      currentRow = row;
    }
    const name = document.createElement("span");
    name.className = "chapter-row-name";
    name.textContent = title.name || "";
    main.append(lead, name);
    row.appendChild(main);
    if (title.detail) {
      const detail = document.createElement("span");
      detail.className = "disc-title-detail";
      detail.textContent = title.detail;
      row.appendChild(detail);
    }
    discTitleList.appendChild(row);
  });
  if (modalOpened && currentRow) {
    scrollChildIntoContainer(discTitleList, currentRow, "y", "instant", "center");
  }
};

const renderActiveModal = (modalOpened = false) => {
  if (activeModal === "audio") renderAudioTrackList();
  if (activeModal === "subtitles") renderSubtitleModal();
  if (activeModal === "speed") renderSpeedOptionList();
  if (activeModal === "quality") renderQualityOptionList();
  if (activeModal === "sources") renderSourceModal(modalOpened);
  if (activeModal === "episodes") renderEpisodesModal(modalOpened);
  if (activeModal === "chapters") renderChaptersModal(modalOpened);
  if (activeModal === "discTitles") renderDiscTitlesModal(modalOpened);
  if (activeModal === "streamInfo") renderStreamInfoModal();
  if (activeModal === "submitIntro") renderSubmitIntroModal();
  if (activeModal === "p2pConsent") renderP2pConsentModal();
  if (activeModal === "party") renderPartyModal();
};

const trackListSignature = tracks =>
  normalizeTracks(tracks)
    .map(track => [
      track.id == null ? "" : String(track.id),
      track.index == null ? "" : String(track.index),
      track.label == null ? "" : String(track.label),
      track.language == null ? "" : String(track.language),
      Boolean(track.selected) ? "1" : "0",
    ].join(":"))
    .join("|");

let openingHideTimer = 0;
let lastOpeningProgressWidth = "";

const renderOpeningOverlay = suppress => {
  const progress = normalizedOpeningProgress();
  const artworkUrl = setImageSource(openingArtwork, state.openingArtwork);
  const logoUrl = setImageSource(openingLogoBase, state.openingLogo);
  setImageSource(openingLogoFill, state.openingLogo);

  const hasProgress = progress !== null;
  const openingBootstrap = !hasReceivedPlayerControls;
  const wantsOpening = Boolean(openingBootstrap || state.showOpeningOverlay);
  const showOpening = Boolean(!suppress && wantsOpening && state.isLoading);
  const titleText = String(state.openingTitle || state.title || "").trim();
  const messageText = String(state.openingMessage || "").trim();
  const showHorizontalProgress = hasProgress && !logoUrl;

  if (showOpening) {
    if (openingHideTimer) {
      window.clearTimeout(openingHideTimer);
      openingHideTimer = 0;
    }
    if (openingOverlay.hidden) {
      openingOverlay.hidden = false;
      void openingOverlay.offsetWidth;
    }
  } else if (!openingOverlay.hidden && !openingHideTimer) {
    openingHideTimer = window.setTimeout(() => {
      openingHideTimer = 0;
      openingOverlay.hidden = true;
    }, 260);
  }
  root.classList.toggle("opening-active", showOpening);
  openingOverlay.classList.toggle("visible", showOpening);
  openingOverlay.classList.toggle("has-artwork", Boolean(artworkUrl));
  setAttr(openingOverlay, "aria-hidden", showOpening ? "false" : "true");
  setAttr(openingBackButton, "aria-label", state.closeLabel || "Close player");
  syncFullscreenButtons();

  openingLogoSlot.hidden = !logoUrl;
  const openingProgressWidth = `${Math.round((progress || 0) * 1000) / 10}%`;
  if (openingProgressWidth !== lastOpeningProgressWidth) {
    lastOpeningProgressWidth = openingProgressWidth;
    openingLogoFillClip.style.width = openingProgressWidth;
    openingProgressBar.style.width = openingProgressWidth;
  }

  setTextContent(openingTitle, titleText);
  openingTitle.hidden = Boolean(logoUrl || !titleText);
  // Always animate while opening: with a logo/title and the loading-status
  // text setting off, a hidden spinner left a static screen that reads as
  // a hang on slow hardware/networks. Status text stays optional; motion
  // does not.
  openingSpinner.hidden = !showOpening;
  openingLoadingIndicator.setActive(showOpening);

  setTextContent(openingMessage, messageText);
  const networkSpeedText = String(state.openingNetworkSpeed || "").trim();
  setTextContent(openingNetworkSpeed, networkSpeedText);
  openingNetworkSpeed.hidden = !networkSpeedText;
  openingStatus.hidden = !(messageText || networkSpeedText || showHorizontalProgress);
  openingProgressTrack.hidden = !showHorizontalProgress;

  return showOpening;
};

// Volatile-only controls pushes (openingNetworkSpeed/openingProgress, sent
// ~1x/sec while opening/buffering) update just the opening speed/progress
// DOM instead of the full render() the ~300-field state used to trigger.
// In performance mode paints are coalesced to at most 2x/sec; the trailing
// paint reads current state, so the final value always lands.
let lastVolatileOpeningPaintAt = 0;
let volatileOpeningPaintTimer = 0;
const paintVolatileOpening = () => {
  volatileOpeningPaintTimer = 0;
  lastVolatileOpeningPaintAt = Date.now();
  if (openingOverlay.hidden) return;
  const progress = normalizedOpeningProgress();
  const width = `${Math.round((progress || 0) * 1000) / 10}%`;
  if (width !== lastOpeningProgressWidth) {
    lastOpeningProgressWidth = width;
    openingLogoFillClip.style.width = width;
    openingProgressBar.style.width = width;
  }
  setTextContent(openingMessage, String(state.openingMessage || "").trim());
  const networkSpeedText = String(state.openingNetworkSpeed || "").trim();
  setTextContent(openingNetworkSpeed, networkSpeedText);
  openingNetworkSpeed.hidden = !networkSpeedText;
  const showHorizontalProgress = progress !== null && openingLogoSlot.hidden;
  openingProgressTrack.hidden = !showHorizontalProgress;
  openingStatus.hidden = !(
    String(state.openingMessage || "").trim() ||
    networkSpeedText ||
    showHorizontalProgress
  );
};
const scheduleVolatileOpeningPaint = () => {
  if (state.performanceMode !== true) {
    paintVolatileOpening();
    return;
  }
  const elapsedMs = Date.now() - lastVolatileOpeningPaintAt;
  if (elapsedMs >= 500) {
    paintVolatileOpening();
  } else if (!volatileOpeningPaintTimer) {
    volatileOpeningPaintTimer = window.setTimeout(
      paintVolatileOpening, 500 - elapsedMs);
  }
};

const renderPlaybackError = () => {
  const messageText = playbackErrorText();
  const showError = Boolean(messageText);
  const titleText = String(state.playbackErrorTitle || "Playback error").trim();
  const actionText = String(state.playbackErrorActionLabel || "Go back").trim();

  root.classList.toggle("error-active", showError);
  playbackError.classList.toggle("visible", showError);
  setAttr(playbackError, "aria-hidden", showError ? "false" : "true");
  setAttr(playbackError, "aria-label", titleText || "Playback error");
  setTextContent(playbackErrorTitle, titleText || "Playback error");
  setTextContent(playbackErrorMessage, messageText);
  setTextContent(playbackErrorActionLabel, actionText || "Go back");
  setAttr(playbackErrorAction, "aria-label", actionText || "Go back");

  return showError;
};

const resetSkipPromptAutoHide = () => {
  window.clearTimeout(skipPromptAutoHideTimer);
  skipPromptAutoHideTimer = 0;
  skipPromptAutoHideActive = false;
  skipPromptAutoHidden = false;
  if (skipPromptProgress.style.width !== "0%") {
    skipPromptProgress.style.transition = "none";
    skipPromptProgress.style.width = "0%";
  }
};

const startSkipPromptAutoHide = () => {
  if (skipPromptAutoHideActive || skipPromptAutoHidden) return;
  skipPromptAutoHideActive = true;
  skipPromptProgress.style.transition = "none";
  skipPromptProgress.style.width = "0%";
  window.requestAnimationFrame(() => {
    window.requestAnimationFrame(() => {
      skipPromptProgress.style.transition = `width ${prefersReducedMotion ? 1 : 10000}ms linear`;
      skipPromptProgress.style.width = "100%";
    });
  });
  skipPromptAutoHideTimer = window.setTimeout(() => {
    skipPromptAutoHideActive = false;
    skipPromptAutoHidden = true;
    renderNativePlaybackPrompts();
  }, prefersReducedMotion ? 1 : 10000);
};

let cachedSkipPromptHeight = 0;
let cachedSkipPromptHeightKey = "";
let lastNextEpisodeLift = -1;
let lastMovieRecommendationsLift = -1;
const syncSkipPromptPlacement = showSkip => {
  // The skip prompt sits bottom-right; the next-episode card shares that
  // corner and lifts above it while both are visible.
  const showNextEpisode = Boolean(state.nextEpisodeVisible) && !state.isInPip;
  const needsHeight = Boolean(showSkip && !state.isInPip);
  if (needsHeight) {
    const heightKey = `${state.skipPromptLabel || ""}|${window.innerWidth}x${window.innerHeight}`;
    if (heightKey !== cachedSkipPromptHeightKey || cachedSkipPromptHeight <= 0) {
      cachedSkipPromptHeightKey = heightKey;
      cachedSkipPromptHeight = skipPrompt.offsetHeight;
    }
  }
  const lift = needsHeight && showNextEpisode ? cachedSkipPromptHeight + 8 : 0;
  if (lift !== lastNextEpisodeLift) {
    lastNextEpisodeLift = lift;
    nextEpisodeCard.style.setProperty("--next-episode-lift", `${lift}px`);
  }
  // The movie recommendations card shares the corner the same way.
  const movieLift = needsHeight ? cachedSkipPromptHeight + 8 : 0;
  if (movieLift !== lastMovieRecommendationsLift) {
    lastMovieRecommendationsLift = movieLift;
    movieRecommendationsCard.style.setProperty("--movie-recommendations-lift", `${movieLift}px`);
  }
};

// End-of-movie "More Like This" card, mirroring the Compose
// MovieRecommendationCard contract documented on PlayerControlsState: show
// while stage > 0 and (!dismissed || controls visible), auto-hide after 10s
// unless controls are visible or stage is 3 (ended). A stage change resets
// the auto-hide, so each stage gets its own 10s window.
const renderMovieRecommendations = () => {
  const items = Array.isArray(state.movieRecommendationItems)
    ? state.movieRecommendationItems
    : [];
  const stage = Number(state.movieRecommendationStage) || 0;
  if (stage !== movieRecommendationsStageSeen) {
    movieRecommendationsStageSeen = stage;
    movieRecommendationsAutoHidden = false;
    window.clearTimeout(movieRecommendationsAutoHideTimer);
    movieRecommendationsAutoHideTimer = 0;
  }
  const ended = stage >= 3;
  const shouldShow = Boolean(
    items.length > 0 &&
    stage > 0 &&
    (!state.movieRecommendationsDismissed || state.controlsVisible),
  );
  const visible = Boolean(
    shouldShow && (ended || !movieRecommendationsAutoHidden || state.controlsVisible),
  );

  const headerLabel = state.movieRecommendationsHeaderLabel || "More Like This";
  setTextContent(movieRecommendationsHeader, headerLabel);
  setAttr(movieRecommendationsCard, "aria-label", headerLabel);

  const itemsKey = items
    .map(item => [item?.id || "", item?.type || "", item?.title || "", item?.poster || ""].join("\u0001"))
    .join("\u0002");
  if (itemsKey !== movieRecommendationsItemsKey) {
    movieRecommendationsItemsKey = itemsKey;
    movieRecommendationsList.replaceChildren(...items.map((item, index) => {
      const titleText = String(item?.title || "");
      const button = document.createElement("button");
      button.type = "button";
      button.className = "movie-recommendation-item";
      button.dataset.index = String(index);
      button.setAttribute("aria-label", titleText);
      button.title = titleText;
      const poster = document.createElement("span");
      poster.className = "movie-recommendation-poster";
      const image = document.createElement("img");
      image.alt = "";
      poster.append(image);
      setImageSource(image, item?.poster);
      const label = document.createElement("span");
      label.className = "movie-recommendation-item-title";
      label.textContent = titleText;
      button.append(poster, label);
      return button;
    }));
  }

  setAttr(movieRecommendationsCard, "aria-hidden", visible ? "false" : "true");
  movieRecommendationsCard.classList.toggle("visible", visible);
  movieRecommendationsCard.inert = !visible;

  const autoHideEligible = Boolean(
    shouldShow && !movieRecommendationsAutoHidden && !state.controlsVisible && !ended,
  );
  if (autoHideEligible) {
    if (!movieRecommendationsAutoHideTimer) {
      movieRecommendationsAutoHideTimer = window.setTimeout(() => {
        movieRecommendationsAutoHideTimer = 0;
        movieRecommendationsAutoHidden = true;
        renderNativePlaybackPrompts();
      }, 10000);
    }
  } else if (movieRecommendationsAutoHideTimer) {
    window.clearTimeout(movieRecommendationsAutoHideTimer);
    movieRecommendationsAutoHideTimer = 0;
  }
};

const renderNativePlaybackPrompts = () => {
  const nextSkipKey = [
    state.skipPromptStartMs || 0,
    state.skipPromptEndMs || 0,
    state.skipPromptLabel || "",
  ].join(":");
  if (
    nextSkipKey !== skipPromptKey ||
    !state.skipPromptVisible ||
    (skipPromptWasDismissed && !state.skipPromptDismissed)
  ) {
    skipPromptKey = nextSkipKey;
    resetSkipPromptAutoHide();
  }
  skipPromptWasDismissed = Boolean(state.skipPromptDismissed);

  const shouldShowSkip = Boolean(state.skipPromptVisible && (!state.skipPromptDismissed || state.controlsVisible));
  const showSkip = Boolean(shouldShowSkip && (!skipPromptAutoHidden || state.controlsVisible));
  const showSkipProgress = Boolean(showSkip && !state.controlsVisible && !skipPromptAutoHidden && !state.skipPromptDismissed);
  setTextContent(skipPromptLabel, state.skipPromptLabel || "Skip");
  setAttr(skipPrompt, "aria-label", state.skipPromptLabel || "Skip");
  setAttr(skipPrompt, "aria-hidden", showSkip ? "false" : "true");
  skipPrompt.classList.toggle("visible", showSkip);
  skipPrompt.classList.toggle("show-progress", showSkipProgress);
  syncSkipPromptPlacement(showSkip);
  if (showSkipProgress) {
    startSkipPromptAutoHide();
  } else if (!showSkip || state.controlsVisible || state.skipPromptDismissed) {
    window.clearTimeout(skipPromptAutoHideTimer);
    skipPromptAutoHideTimer = 0;
    skipPromptAutoHideActive = false;
  }

  const showNextEpisode = Boolean(state.nextEpisodeVisible);
  const nextThumbUrl = setImageSource(nextEpisodeThumb, state.nextEpisodeThumbnail);
  const blurNextThumb = Boolean(nextThumbUrl) && Boolean(state.nextEpisodeThumbnailBlurred);
  setTextContent(nextEpisodeHeader, state.nextEpisodeHeaderLabel || "Next episode");
  setTextContent(nextEpisodeTitle, state.nextEpisodeTitle || "");
  setTextContent(nextEpisodeStatus, state.nextEpisodeStatus || "");
  nextEpisodeStatus.hidden = !state.nextEpisodeStatus;
  setTextContent(nextEpisodeAction, state.nextEpisodeActionLabel || "Play");
  setTextContent(nextEpisodeExitLabel, state.nextEpisodeExitLabel || "");
  nextEpisodeExit.hidden = !state.nextEpisodeExitLabel;
  setAttr(nextEpisodeCard, "aria-hidden", showNextEpisode ? "false" : "true");
  nextEpisodeCard.classList.toggle("visible", showNextEpisode);
  nextEpisodeCard.classList.toggle("playable", Boolean(state.nextEpisodePlayable));
  nextEpisodeCard.classList.toggle("has-thumb", Boolean(nextThumbUrl));
  nextEpisodeCard.classList.toggle("blur-thumb", blurNextThumb);
  updateSeekThumbnailCard();
  renderMovieRecommendations();
};

const isOpeningOverlayActive = () =>
  Boolean((!hasReceivedPlayerControls || state.showOpeningOverlay) && state.isLoading);

const isChromeInteractionTarget = target =>
  Boolean(target && target.closest && target.closest(chromeInteractionSelector));

const isInteractingWithChrome = () =>
  Boolean(isChromePointerInside || isChromePointerDown || isChromeFocusInside);

const canAutoHideChrome = showOpening => Boolean(
  state.controlsVisible &&
  !state.isLoading &&
  !activeModal &&
  !isScrubbing &&
  !isInteractingWithChrome() &&
  !playbackErrorText() &&
  !showOpening,
);

const currentChromeAutoHideKey = showOpening => {
  if (!canAutoHideChrome(showOpening)) return "";
  return [
    chromeAutoHideActivity,
    state.controlsVisible ? "visible" : "hidden",
    state.isPlaying ? "playing" : "paused",
    state.isLoading ? "loading" : "ready",
    activeModal || "none",
    isScrubbing ? "scrubbing" : "idle",
    isInteractingWithChrome() ? "interacting" : "idle-controls",
    showOpening ? "opening" : "ready",
  ].join(":");
};

const clearChromeAutoHideTimer = () => {
  window.clearTimeout(chromeAutoHideTimer);
  chromeAutoHideTimer = 0;
  chromeAutoHideKey = "";
};

const revealChrome = () => {
  if (state.controlsVisible || playbackErrorText() || activeModal || isPipLocked) return;
  state = { ...state, controlsVisible: true };
  renderChrome();
  send("cursorActivity", 0);
};

const hideChromeFromAutoTimer = () => {
  if (!canAutoHideChrome(isOpeningOverlayActive())) return;
  state = { ...state, controlsVisible: false };
  if (isChromeInteractionTarget(document.activeElement)) focusShortcutRoot();
  renderChrome();
  send("hideChrome", 0);
};

const syncChromeAutoHideTimer = showOpening => {
  const key = currentChromeAutoHideKey(showOpening);
  if (!key) {
    clearChromeAutoHideTimer();
    return;
  }
  if (chromeAutoHideKey === key) return;

  window.clearTimeout(chromeAutoHideTimer);
  chromeAutoHideKey = key;
  chromeAutoHideTimer = window.setTimeout(() => {
    chromeAutoHideTimer = 0;
    if (currentChromeAutoHideKey(isOpeningOverlayActive()) !== key) return;
    chromeAutoHideKey = "";
    hideChromeFromAutoTimer();
  }, chromeAutoHideDelayMs);
};

const noteChromeActivity = (force = false) => {
  if (!state.controlsVisible) return;
  const now = window.performance ? window.performance.now() : Date.now();
  if (!force && now - chromeInteractionLastNotedAt < chromeActivityThrottleMs) {
    syncChromeAutoHideTimer(isOpeningOverlayActive());
    return;
  }
  chromeInteractionLastNotedAt = now;
  chromeAutoHideActivity += 1;
  syncChromeAutoHideTimer(isOpeningOverlayActive());
  send("keepChromeVisible", 0);
};

const updateChromePointerInside = inside => {
  if (isChromePointerInside === inside) return;
  isChromePointerInside = inside;
  noteChromeActivity(true);
};

const finishChromePointerInteraction = event => {
  isChromePointerDown = false;
  if (event && event.type !== "pointercancel" && event.pointerType !== "touch") {
    isChromePointerInside = isChromeInteractionTarget(event.target);
  } else {
    isChromePointerInside = false;
  }
  clearPressedButton();
  noteChromeActivity(true);
};

// Buffering spinner hysteresis: isLoading includes core-idle, which flickers
// during seeks/track switches. Delay showing ~400ms so sub-second idles
// never flash the spinner, and keep it up ~600ms minimum once shown so
// repeated short stalls don't strobe. Timers apply visibility directly;
// renderChrome only records whether buffering is wanted.
const bufferingShowDelayMs = 400;
const bufferingMinDisplayMs = 600;
let bufferingWanted = false;
let bufferingVisible = false;
let bufferingVisibleSinceMs = 0;
let bufferingShowTimer = 0;
let bufferingHideTimer = 0;
const applyBufferingVisibility = () => {
  bufferingStatus.classList.toggle("visible", bufferingVisible);
  setAttr(bufferingStatus, "aria-hidden", bufferingVisible ? "false" : "true");
  const label = String(state.bufferingLabel || "Buffering…").trim();
  setAttr(bufferingStatus, "aria-label", label);
  // Buffered-ahead seconds, when the cache is ahead of the playhead.
  const aheadSec = Math.floor(
    (Math.max(0, Number(state.bufferedPositionMs) || 0) - displayedPositionMs()) / 1000,
  );
  if (bufferingLabel) {
    setTextContent(bufferingLabel, aheadSec > 0 ? `${label} · ${aheadSec}s` : label);
  }
  bufferingLoadingIndicator.setActive(bufferingVisible);
};
const syncBufferingVisibility = wanted => {
  bufferingWanted = wanted;
  if (wanted) {
    if (bufferingHideTimer) {
      window.clearTimeout(bufferingHideTimer);
      bufferingHideTimer = 0;
    }
    if (bufferingVisible) {
      applyBufferingVisibility(); // refresh buffered-ahead text
      return;
    }
    if (bufferingShowTimer) return;
    bufferingShowTimer = window.setTimeout(() => {
      bufferingShowTimer = 0;
      if (!bufferingWanted) return;
      bufferingVisible = true;
      bufferingVisibleSinceMs = Date.now();
      applyBufferingVisibility();
    }, bufferingShowDelayMs);
    return;
  }
  if (bufferingShowTimer) {
    window.clearTimeout(bufferingShowTimer);
    bufferingShowTimer = 0;
  }
  if (!bufferingVisible || bufferingHideTimer) return;
  const remainingMs = bufferingMinDisplayMs - (Date.now() - bufferingVisibleSinceMs);
  if (remainingMs <= 0) {
    bufferingVisible = false;
    applyBufferingVisibility();
    return;
  }
  bufferingHideTimer = window.setTimeout(() => {
    bufferingHideTimer = 0;
    if (bufferingWanted) return;
    bufferingVisible = false;
    applyBufferingVisibility();
  }, remainingMs);
};

const renderChrome = () => {
  const durationMs = Math.max(0, Number(state.durationMs) || 0);
  const positionMs = displayedPositionMs();
  const bufferedPositionMs = Math.max(0, Number(state.bufferedPositionMs) || 0);
  const isPlaying = Boolean(state.isPlaying);
  const showError = renderPlaybackError();
  const timeLabelAria = timeLabelShowRemaining
    ? (state.showElapsedTimeLabel || "Show elapsed time")
    : (state.showRemainingTimeLabel || "Show remaining time");
  root.classList.toggle("pip-mode", Boolean(state.isInPip));
  root.classList.toggle("plain-controls", state.playerControlGlassEnabled === false);
  if (!state.isInPip && isPipLocked) setPipLocked(false);
  root.classList.toggle("chrome-hidden", Boolean(showError || !state.controlsVisible));
  root.classList.toggle("modal-open", Boolean(activeModal));
  root.classList.toggle("info-open", activeModal === "streamInfo");
  root.classList.toggle("source-visible", Boolean(!showError && !isPlaying && !state.isLoading && (state.streamTitle || state.providerName)));
  root.classList.toggle("cursor-hidden", !showError && !state.controlsVisible && !activeModal);
  const showOpening = renderOpeningOverlay(showError);
  if (state.pauseOverlayEnabled || showError) renderPauseMetadataOverlay(showOpening || showError);
  syncParentalGuide(showOpening || showError);

  setTextContent(title, state.title || "");
  // Title logo replaces the text title only once it has actually loaded;
  // until then (or on failure) the text stays as the fallback.
  const titleLogoUrl = setImageSource(titleLogo, state.titleLogo);
  const titleLogoLoaded = Boolean(titleLogoUrl) &&
    titleLogo.getAttribute("data-loaded-src") === titleLogoUrl;
  if (titleLogoUrl && !titleLogoLoaded && titleLogo.dataset.pendingRenderUrl !== titleLogoUrl) {
    titleLogo.dataset.pendingRenderUrl = titleLogoUrl;
    titleLogo.addEventListener("load", () => renderChrome(), { once: true });
  }
  titleLogo.hidden = !titleLogoLoaded;
  titleLogo.alt = state.title || "";
  title.hidden = titleLogoLoaded;
  setText(episode, state.episodeText);
  setText(streamTitle, state.streamTitle);
  setText(providerName, state.providerName);
  renderPlayerBadges();
  const showSkipButtons = state.showSkipButtons !== false;
  seekBackButton.hidden = !showSkipButtons;
  seekForwardButton.hidden = !showSkipButtons;
  setTextContent(seekBackLabel, skipSecondsLabel(state.skipBackwardSeconds, "-"));
  setTextContent(seekForwardLabel, skipSecondsLabel(state.skipForwardSeconds, "+"));
  setActionButtonLabel("seekBack", skipSecondsLabel(state.skipBackwardSeconds, "-"));
  setActionButtonLabel("seekForward", skipSecondsLabel(state.skipForwardSeconds, "+"));
  setTextContent(resizeLabel, state.resizeModeLabel || "Fit");
  setTextContent(speedLabel, state.playbackSpeedLabel || "1x");
  setTextContent(subtitlesLabel, state.subtitlesLabel || "Subs");
  setTextContent(audioLabel, state.audioLabel || "Audio");
  const sourcesButtonLabel = state.isLiveTv ? (state.liveChannelsLabel || "Channels") : (state.sourcesLabel || "Sources");
  setTextContent(sourcesLabel, sourcesButtonLabel);
  setTextContent(customizeButtonsLabel, state.customizeButtonsLabel || "Player buttons");
  setAttr(customizeButtonsButton, "aria-label", state.customizeButtonsLabel || "Player buttons");
  setTextContent(episodesLabel, state.episodesLabel || "Episodes");
  setAttr(timeLabel, "aria-label", timeLabelAria);
  setAttr(timeLabel, "title", timeLabelAria);
  setActionButtonLabel("resize", state.resizeModeLabel || "Fit");
  setActionButtonLabel("speed", state.playbackSpeedLabel || "1x");
  setActionButtonLabel("subtitles", state.subtitlesLabel || "Subs");
  setActionButtonLabel("audio", state.audioLabel || "Audio");
  setActionButtonLabel("sources", sourcesButtonLabel);
  setActionButtonLabel("episodes", state.episodesLabel || "Episodes");
  if (pipButton) {
    const pipLabel = String(state.pipLabel || "").trim();
    setAttr(pipButton, "aria-label", pipLabel);
    setAttr(pipButton, "title", pipLabel);
    pipButton.hidden = !pipLabel;
  }
  if (castButton) {
    // Android Chromecast only; desktop state never sets castAvailable.
    const casting = Boolean(String(state.castDeviceName || "").trim());
    castButton.hidden = !(state.castAvailable || casting);
    castButton.classList.toggle("casting", casting);
    const castLabel = String(state.castLabel || "Cast");
    setAttr(castButton, "aria-label", casting ? `${castLabel}: ${state.castDeviceName}` : castLabel);
    setAttr(castButton, "title", casting ? `${castLabel}: ${state.castDeviceName}` : castLabel);
  }
  syncPipLockLabels();
  // Not suppressed by modals: a stall behind an open panel still needs an
  // indication (the status sits above the modal layer, pointer-events none).
  syncBufferingVisibility(Boolean(!showError && state.isLoading && !showOpening));

  setVisible(externalPlayerButton, Boolean(state.showExternalPlayer));
  setAttr(externalPlayerButton, "aria-label", state.externalPlayerLabel);
  setAttr(externalPlayerButton, "title", state.externalPlayerLabel);
  setVisible(submitIntroButton, Boolean(state.showSubmitIntro));
  setVisible(videoSettingsButton, Boolean(state.showVideoSettings));
  // Live TV repurposes this slot as the mouse/touch Live Channels button
  // (channels panel is Compose-side); showSources itself is gated off in live.
  setVisible(sourcesButton, Boolean(state.showSources || state.isLiveTv));
  setVisible(episodesButton, Boolean(state.showEpisodes));
  const hasChapters = Array.isArray(state.chapters) && state.chapters.length > 0;
  setVisible(chaptersButton, hasChapters);
  setTextContent(chaptersLabel, state.chaptersLabel || "Chapters");
  setActionButtonLabel("chapters", state.chaptersLabel || "Chapters");
  const hasDiscTitles = Array.isArray(state.discTitles) && state.discTitles.length > 1;
  setVisible(discTitlesButton, hasDiscTitles);
  setTextContent(discTitlesLabel, state.discTitlesLabel || "Disc titles");
  setActionButtonLabel("discTitles", state.discTitlesLabel || "Disc titles");
  if (!hasDiscTitles && activeModal === "discTitles") closePlayerModal(false);
  if (activeModal === "discTitles") renderDiscTitlesModal();
  setTextContent(streamInfoLabel, state.streamInfoLabel || "Stream info");
  qualityButton.hidden = !state.showQuality;
  setTextContent(qualityLabel, state.qualityLabel || "Quality");
  setActionButtonLabel("quality", state.qualityLabel || "Quality");
  setActionButtonLabel("streamInfo", state.streamInfoLabel || "Stream info");
  renderChapterMarks();
  if (!hasChapters && activeModal === "chapters") closePlayerModal(false);
  syncActionFocusState();

  const playPauseLabel = isPlaying ? state.pauseLabel : state.playLabel;
  if (toggle) {
    setAttr(toggle, "aria-label", playPauseLabel || (isPlaying ? "Pause" : "Play"));
  }
  if (toggleIcon) {
    setAttr(toggleIcon, "href", isPlaying ? "#icon-pause" : "#icon-play");
  }
  if (toggleLabel) {
    setTextContent(toggleLabel, playPauseLabel || (isPlaying ? "Pause" : "Play"));
  }
  if (nextEpisodeButton) {
    nextEpisodeButton.hidden = !state.nextEpisodePlayable;
    const nextLabel = state.nextEpisodeHeaderLabel || "Next episode";
    setAttr(nextEpisodeButton, "aria-label", nextLabel);
    setAttr(nextEpisodeButton, "title", nextLabel);
    if (nextEpisodeButtonLabel) nextEpisodeButtonLabel.textContent = nextLabel;
  }
  syncFullscreenButtons();
  setAttr(backButton, "aria-label", state.closeLabel || "Close player");
  setAttr(submitIntroButton, "aria-label", state.submitIntroLabel || "Submit Intro");
  setAttr(videoSettingsButton, "aria-label", state.videoSettingsLabel || "Video settings");
  setProgress(positionMs, durationMs, bufferedPositionMs);
  if (showError) {
    skipPrompt.classList.remove("visible", "show-progress");
    setAttr(skipPrompt, "aria-hidden", "true");
    nextEpisodeCard.classList.remove("visible");
    setAttr(nextEpisodeCard, "aria-hidden", "true");
    movieRecommendationsCard.classList.remove("visible");
    setAttr(movieRecommendationsCard, "aria-hidden", "true");
    movieRecommendationsCard.inert = true;
  } else {
    renderNativePlaybackPrompts();
  }
  renderPartyChrome();
  applyButtonLayout();
  syncActionFocusState();
  syncChromeAutoHideTimer(showOpening);
  ensureProgressInterpolation();
};

const render = (modalOpened = false) => {
  applyTheme();
  renderChrome();
  renderActiveModal(modalOpened);
};

const focusShortcutRoot = () => {
  if (document.activeElement !== root) {
    root.focus({ preventScroll: true });
  }
};

const isTextEntryTarget = target => {
  const element = target && target.closest && target.closest("input, textarea, select, [contenteditable='true']");
  return Boolean(element && element.type !== "range");
};

const requestPlaybackState = (eventType, revealControls) => {
  const currentIsPlaying = pendingIsPlaying === null
    ? Boolean(state.isPlaying)
    : pendingIsPlaying;
  const nextIsPlaying = !currentIsPlaying;
  pendingIsPlaying = nextIsPlaying;
  state = {
    ...state,
    isPlaying: nextIsPlaying,
    controlsVisible: revealControls ? true : state.controlsVisible,
  };
  renderChrome();
  send(eventType, nextIsPlaying ? 1 : 0);

  window.clearTimeout(pendingPlaybackTimer);
  pendingPlaybackTimer = window.setTimeout(() => {
    pendingPlaybackTimer = 0;
    pendingIsPlaying = null;
    state = { ...state, isPlaying: lastNativeIsPlaying };
    renderChrome();
  }, 1500);
};

const isInteractiveControlTarget = target => Boolean(
  target && target.closest && target.closest("button, input, textarea, select, a, [contenteditable='true']"),
);
const shortcutCommandForEvent = event => {
  if (event.metaKey || event.ctrlKey || event.altKey) return "";
  const isShift = Boolean(event.shiftKey);
  switch (event.code) {
    case "KeyK":
      return "keyboardToggle";
    case "ArrowLeft":
    case "KeyJ":
      return isShift ? "keyboardFineSeekBack" : "keyboardSeekBack";
    case "ArrowRight":
    case "KeyL":
      return isShift ? "keyboardFineSeekForward" : "keyboardSeekForward";
    case "ArrowUp":
      return "keyboardVolumeUp";
    case "ArrowDown":
      return "keyboardVolumeDown";
    default:
      return "";
  }
};

const visibleActionButtons = () =>
  Array.from(document.querySelectorAll(".action-pill .action"))
    .filter(button => !button.hidden && !button.disabled && window.getComputedStyle(button).display !== "none");

const setFocusedActionButton = (button, { focus = true } = {}) => {
  if (!button || button.hidden || button.disabled) return false;
  visibleActionButtons().forEach(control => {
    if (control !== button) control.classList.remove("focused");
  });
  focusedActionCommand = button.dataset.command || "";
  button.classList.add("focused");
  if (focus) {
    button.focus({ preventScroll: true });
  }
  return true;
};

const ensureActionFocus = ({ focus = true } = {}) => {
  const controls = visibleActionButtons();
  if (!controls.length) {
    focusedActionCommand = "";
    return false;
  }
  const current = controls.find(button => button.classList.contains("focused"));
  const preferred = current ||
    controls.find(button => button.dataset.command === focusedActionCommand) ||
    controls[0];
  return setFocusedActionButton(preferred, { focus });
};

const syncActionFocusState = () => {
  const controls = visibleActionButtons();
  const visibleSet = new Set(controls);
  document.querySelectorAll(".action-pill .action.focused").forEach(button => {
    if (!visibleSet.has(button)) button.classList.remove("focused");
  });
  if (controls.some(button => button.classList.contains("focused"))) return;
  if (!focusedActionCommand) return;
  const preferred = controls.find(button => button.dataset.command === focusedActionCommand);
  if (preferred) {
    setFocusedActionButton(preferred, { focus: false });
  }
};

const keepChromeVisibleFromKeyboard = () => {
  noteChromeActivity(true);
};

let fineSeekTimer = 0;
let fineSeekAccumulatedMs = 0;
let fineSeekDirection = null;
let partySeekTimer = 0;
const partySeekSettleMs = 300;

// scrubChange is only a displayed-position hint for the Kotlin side, but a
// high-report-rate drag (or party wheel flick) used to send one bridge
// message + log line per input event. Coalesce to one send per 50ms with a
// trailing send so the final position still lands.
const scrubChangeCoalesceMs = 50;
let scrubChangeTimer = 0;
let scrubChangePendingMs = null;
let lastScrubChangeSentAtMs = 0;
const sendScrubChangeCoalesced = positionMs => {
  const nowMs = Date.now();
  const sinceLastMs = nowMs - lastScrubChangeSentAtMs;
  if (!scrubChangeTimer && sinceLastMs >= scrubChangeCoalesceMs) {
    lastScrubChangeSentAtMs = nowMs;
    send("scrubChange", positionMs);
    return;
  }
  scrubChangePendingMs = positionMs;
  if (scrubChangeTimer) return;
  scrubChangeTimer = window.setTimeout(() => {
    scrubChangeTimer = 0;
    if (scrubChangePendingMs === null) return;
    const pendingMs = scrubChangePendingMs;
    scrubChangePendingMs = null;
    lastScrubChangeSentAtMs = Date.now();
    send("scrubChange", pendingMs);
  }, Math.max(0, scrubChangeCoalesceMs - sinceLastMs));
};
// A scrubFinish supersedes any queued scrubChange: sending the hint after
// the finish would put the Kotlin side back into scrubbing state.
const cancelPendingScrubChange = () => {
  if (scrubChangeTimer) window.clearTimeout(scrubChangeTimer);
  scrubChangeTimer = 0;
  scrubChangePendingMs = null;
};

// Non-party fine/wheel seeks used to send one exact mpv seek per wheel
// event / key auto-repeat (dozens per trackpad flick on the Go 2). Send the
// first immediately (single ticks stay responsive), then coalesce the rest
// of a burst into one trailing seek per window with the latest target.
const fineSeekCoalesceMs = 250;
let fineSeekSendTimer = 0;
let fineSeekPendingTargetMs = null;
const flushPendingFineSeek = () => {
  fineSeekSendTimer = 0;
  if (fineSeekPendingTargetMs === null) return;
  const targetMs = fineSeekPendingTargetMs;
  fineSeekPendingTargetMs = null;
  send("scrubFinish", targetMs);
  fineSeekSendTimer = window.setTimeout(flushPendingFineSeek, fineSeekCoalesceMs);
};
const sendFineSeekCoalesced = targetMs => {
  if (!fineSeekSendTimer) {
    send("scrubFinish", targetMs);
    fineSeekSendTimer = window.setTimeout(flushPendingFineSeek, fineSeekCoalesceMs);
    return;
  }
  fineSeekPendingTargetMs = targetMs;
};
// A timeline scrub (or party seek) supersedes a queued fine seek, which
// would otherwise fire after it and jump playback back.
const cancelPendingFineSeek = () => {
  if (fineSeekSendTimer) window.clearTimeout(fineSeekSendTimer);
  fineSeekSendTimer = 0;
  fineSeekPendingTargetMs = null;
};

const finishPartySeek = () => {
  partySeekTimer = 0;
  cancelPendingScrubChange();
  isScrubbing = false;
  notePendingSeek(scrubPositionMs, state.positionMs);
  state.positionMs = scrubPositionMs;
  send("scrubFinish", scrubPositionMs);
  render();
};

const fineSeek = (isForward, stepMsOverride) => {
  const durationMs = Math.max(0, Number(state.durationMs) || 0);
  if (durationMs <= 0 || state.isLiveTv) return; // live / unknown: nothing to seek in
  const direction = isForward ? "forward" : "backward";
  const step = Math.max(500, Number(stepMsOverride) || 1000);
  const stepMs = isForward ? step : -step;

  if (fineSeekDirection === direction) {
    fineSeekAccumulatedMs += stepMs;
  } else {
    fineSeekDirection = direction;
    fineSeekAccumulatedMs = stepMs;
  }

  const partySeek = Boolean(partySeekTimer || currentParty().synced);
  // While a burst is coalescing, state.positionMs may have been overwritten
  // by a native tick reporting the pre-seek position; the optimistic scrub
  // target is the base the next step must accumulate from.
  const currentPosMs = Math.max(0, Number(
    partySeekTimer || fineSeekSendTimer ? scrubPositionMs : state.positionMs,
  ) || 0);
  const bufferedPositionMs = Math.max(0, Number(state.bufferedPositionMs) || 0);
  const targetPosMs = clampSeekTargetMs(currentPosMs + stepMs, durationMs);

  notePendingSeek(targetPosMs, currentPosMs);
  state.positionMs = targetPosMs;
  scrubPositionMs = targetPosMs;
  setProgress(targetPosMs, durationMs, bufferedPositionMs);
  if (Array.isArray(state.chapters) && state.chapters.length > 0) renderChapterMarks();

  const deltaSec = Math.round(fineSeekAccumulatedMs / 1000);
  const sign = deltaSec > 0 ? "+" : "";
  showPlayerToast(`${sign}${deltaSec}s`);

  if (partySeek) {
    cancelPendingFineSeek();
    isScrubbing = true;
    sendScrubChangeCoalesced(targetPosMs);
    window.clearTimeout(partySeekTimer);
    partySeekTimer = window.setTimeout(finishPartySeek, partySeekSettleMs);
  } else {
    sendFineSeekCoalesced(targetPosMs);
  }

  if (fineSeekTimer) {
    window.clearTimeout(fineSeekTimer);
  }
  fineSeekTimer = window.setTimeout(() => {
    fineSeekAccumulatedMs = 0;
    fineSeekDirection = null;
  }, 800);
};

const sendKeyboardVolume = delta => {
  const currentLevel = typeof state.volumeLevel === "number" && Number.isFinite(state.volumeLevel)
    ? state.volumeLevel
    : 1;
  if (delta > 0 && currentLevel >= standardMaxVolumeLevel) {
    showPlayerToast(volumeToastLabel(delta));
    return;
  }
  const adjustedLevel = currentLevel + (delta * volumeStepLevel);
  const nextLevel = delta > 0
    ? Math.min(standardMaxVolumeLevel, clampVolumeLevel(adjustedLevel))
    : clampVolumeLevel(adjustedLevel);
  state.volumeLevel = nextLevel;
  if (nextLevel > 0) {
    preMuteVolumeLevel = nextLevel;
  }
  syncVolumeControl();
  showPlayerToast(volumeToastLabel(delta));
  send("volumeChange", nextLevel);
};

const setChromeVisibleFromKeyboard = (visible, { focusAction = false } = {}) => {
  if (playbackErrorText()) return false;
  const nextVisible = Boolean(visible);
  if (state.controlsVisible !== nextVisible) {
    state = { ...state, controlsVisible: nextVisible };
    renderChrome();
    send(nextVisible ? "toggleChrome" : "hideChrome", 0);
  }
  if (nextVisible) {
    keepChromeVisibleFromKeyboard();
    if (focusAction) {
      ensureActionFocus({ focus: true });
    }
  } else {
    clearChromeAutoHideTimer();
    focusShortcutRoot();
  }
  return true;
};

const toggleChrome = () => {
  if (playbackErrorText()) return;
  const nextControlsVisible = !state.controlsVisible;
  if (nextControlsVisible) {
    chromeAutoHideActivity += 1;
  } else {
    clearChromeAutoHideTimer();
  }
  state = { ...state, controlsVisible: nextControlsVisible };
  renderChrome();
  send("toggleChrome", 0);
};

const clearPressedButton = () => {
  if (!pressedButton) return;
  pressedButton.classList.remove("is-pressed");
  pressedButton = null;
};

document.addEventListener("pointerdown", event => {
  if (event.button === 3) {
    cancelPendingFineSeek();
    showCommandToast("seekBack");
    send("seekBack", 0);
    return;
  } else if (event.button === 4) {
    cancelPendingFineSeek();
    showCommandToast("seekForward");
    send("seekForward", 0);
    return;
  }
  isChromeFocusInside = false;
  const interactingWithChrome = isChromeInteractionTarget(event.target);
  if (interactingWithChrome) {
    isChromePointerDown = true;
    isChromePointerInside = true;
    noteChromeActivity(true);
  }
  if (!isTextEntryTarget(event.target) && !isInteractiveControlTarget(event.target)) {
    focusShortcutRoot();
    if (!interactingWithChrome) {
      noteChromeActivity(true);
    }
  }
  const button = event.target.closest("button");
  if (!button || button.disabled) return;
  clearPressedButton();
  pressedButton = button;
  button.classList.add("is-pressed");
}, true);

document.addEventListener("pointermove", event => {
  revealChrome();
  updateChromePointerInside(isChromeInteractionTarget(event.target));
  noteChromeActivity();
}, true);

document.addEventListener("pointerup", finishChromePointerInteraction, true);
document.addEventListener("pointercancel", finishChromePointerInteraction, true);
document.addEventListener("dragend", clearPressedButton, true);
document.addEventListener("pointerleave", event => {
  if (!event.relatedTarget) updateChromePointerInside(false);
}, true);
document.addEventListener("focusin", event => {
  isChromeFocusInside = !isChromePointerDown &&
    isChromeInteractionTarget(event.target) && event.target.matches(":focus-visible");
  const actionButton = event.target.closest && event.target.closest(".action-pill .action");
  if (actionButton) {
    setFocusedActionButton(actionButton, { focus: false });
  }
  if (isChromeFocusInside) {
    revealChrome();
    noteChromeActivity(true);
  }
}, true);
document.addEventListener("focusout", () => {
  isChromeFocusInside = false;
  noteChromeActivity(true);
}, true);
window.addEventListener("blur", () => {
  isChromePointerInside = false;
  isChromePointerDown = false;
  isChromeFocusInside = false;
  clearPressedButton();
  syncChromeAutoHideTimer(isOpeningOverlayActive());
  clearSpeedBoostTimers();
  spacePressed = false;
  clearNextEpisodeCardDrag();
  releaseFilterRowPointerCaptures();
  if (isHoldSpeedActive || isSpaceBoosting || isSpeedBoosting) {
    suppressNextRootClick = true;
    stopSpeedBoost();
  }
});

if (shortcutHelpCloseButton) {
  shortcutHelpCloseButton.addEventListener("click", () => {
    closePlayerModal(true);
    focusShortcutRoot();
  });
}

document.querySelectorAll("[data-command]").forEach(button => {
  button.addEventListener("click", event => {
    event.stopPropagation();
    if (button.closest(".action-pill")) {
      setFocusedActionButton(button, { focus: false });
    }
    noteChromeActivity(true);
    const command = button.dataset.command;
    if (command === "toggle") {
      if (event.detail !== 0 && suppressNextPointerToggleClick) {
        suppressNextPointerToggleClick = false;
        return;
      }
      requestPlaybackState("setPlaybackState", true);
      return;
    }
    if (command === "audio") {
      openPlayerModal("audio");
      return;
    }
    if (command === "subtitles") {
      openPlayerModal("subtitles");
      return;
    }
    if (command === "speed") {
      openPlayerModal("speed");
      return;
    }
    if (command === "sources") {
      if (state.isLiveTv) {
        if (activeModal) closePlayerModal(true);
        send("keyboardLiveChannelsOrSources", 0);
        return;
      }
      sourceFilterId = "";
      openPlayerModal("sources");
      send("sources", 0);
      return;
    }
    if (command === "episodes") {
      episodeStreamFilterId = "";
      openPlayerModal("episodes");
      send("episodes", 0);
      return;
    }
    if (command === "chapters") {
      openPlayerModal("chapters");
      return;
    }
    if (command === "discTitles") {
      send("discTitles", 0);
      openPlayerModal("discTitles");
      return;
    }
    if (command === "quality") {
      renderQualityOptionList();
      openPlayerModal("quality");
      return;
    }
    if (command === "customizeButtons") {
      // Toolbar editor is a Compose panel; Kotlin handles the event.
      if (activeModal) closePlayerModal(true);
      send("customizeButtons", 0);
      return;
    }
    if (command === "streamInfo") {
      streamInfoSignature = "";
      send("streamInfo", 0);
      openPlayerModal("streamInfo");
      return;
    }
    if (command === "submitIntro") {
      openPlayerModal("submitIntro");
      return;
    }
    if (command === "toggleFullscreen") {
      togglePlayerFullscreen();
      return;
    }
    if (command === "seekBack" || command === "seekForward") cancelPendingFineSeek();
    showCommandToast(command);
    send(command, 0);
  });
});

toggle.addEventListener("pointerdown", event => {
  if (!event.isPrimary || event.button !== 0) return;
  suppressNextPointerToggleClick = true;
  requestPlaybackState("setPlaybackState", true);
});

openingOverlay.addEventListener("click", event => {
  event.stopPropagation();
  if (!event.target.closest("button,input")) {
    toggleChrome();
  }
});

modalElements.forEach(modal => {
  modal.addEventListener("click", event => {
    event.stopPropagation();
    if (modal.classList.contains("player-rail-modal")) {
      if (event.target === modal) closePlayerModal(true);
      return;
    }
    if (event.target === modal) closePlayerModal(true);
  });
});

subtitleDelayMinus.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleDelayDelta", -100);
});
subtitleDelayPlus.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleDelayDelta", 100);
});
subtitleDelayReset.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleDelayReset", 0);
});
autoSyncReload.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleAutoSyncReload", 0);
});
autoSyncCapture.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleAutoSyncCapture", 0);
});
customSubtitleStyleToggle.addEventListener("click", event => {
  event.stopPropagation();
  if (state.showCustomSubtitleStyleToggle !== true) return;
  const current = pendingCustomSubtitleStyling ?? (state.customSubtitleStylingEnabled === true);
  pendingCustomSubtitleStyling = !current;
  renderSubtitleStylePanel();
  send("subtitleCustomStyleToggle", 0);
  window.clearTimeout(pendingCustomSubtitleStylingTimer);
  pendingCustomSubtitleStylingTimer = window.setTimeout(() => {
    clearPendingCustomSubtitleStyling();
    if (activeModal === "subtitles" && !subtitleStyleRail.hidden) renderSubtitleStylePanel();
  }, 1500);
});
fontSizeMinus.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleFontSizeDelta", -2);
});
fontSizePlus.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleFontSizeDelta", 2);
});
outlineToggle.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleOutlineToggle", 0);
});
boldToggle.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleBoldToggle", 0);
});
bottomOffsetMinus.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleBottomOffsetDelta", -5);
});
bottomOffsetPlus.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleBottomOffsetDelta", 5);
});
textOpacityMinus.addEventListener("click", event => {
  event.stopPropagation();
  const style = state.subtitleStyle || {};
  const next = Math.max(0, Math.round((parseArgb(style.textColor).alpha / 255) * 100) - 5);
  send("subtitleTextOpacity", next);
});
textOpacityPlus.addEventListener("click", event => {
  event.stopPropagation();
  const style = state.subtitleStyle || {};
  const next = Math.min(100, Math.round((parseArgb(style.textColor).alpha / 255) * 100) + 5);
  send("subtitleTextOpacity", next);
});
backgroundOpacityMinus.addEventListener("click", event => {
  event.stopPropagation();
  const style = state.subtitleStyle || {};
  send("subtitleBackgroundOpacity", Math.max(0, Math.round((parseArgb(style.backgroundColor).alpha / 255) * 100) - 5));
});
backgroundOpacityPlus.addEventListener("click", event => {
  event.stopPropagation();
  const style = state.subtitleStyle || {};
  send("subtitleBackgroundOpacity", Math.min(100, Math.round((parseArgb(style.backgroundColor).alpha / 255) * 100) + 5));
});
subtitleFontRow.addEventListener("click", event => {
  event.stopPropagation();
  setFontPickerOpen(true);
});
subtitleFontDone.addEventListener("click", event => {
  event.stopPropagation();
  setFontPickerOpen(false);
});
subtitleFontImport.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleFontImport", 0);
});
subtitleFontModal.addEventListener("click", event => {
  event.stopPropagation();
  if (event.target === subtitleFontModal) setFontPickerOpen(false);
});
shadowToggle.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleShadowToggle", 0);
});
shadowOpacityMinus.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleShadowOpacityDelta", -5);
});
shadowOpacityPlus.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleShadowOpacityDelta", 5);
});
shadowSizeMinus.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleShadowSizeDelta", -1);
});
outlineBlurMinus.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleOutlineBlurDelta", -1);
});
outlineBlurPlus.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleOutlineBlurDelta", 1);
});
backgroundPerLineToggle.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleBackgroundPerLineToggle", 0);
});
audioAmplificationMinus.addEventListener("click", event => {
  event.stopPropagation();
  send("audioAmplificationDelta", -1);
});
audioAmplificationPlus.addEventListener("click", event => {
  event.stopPropagation();
  send("audioAmplificationDelta", 1);
});
nightModeToggle.addEventListener("click", event => {
  event.stopPropagation();
  send("nightModeCycle", 0);
});
audioDelayMinus.addEventListener("click", event => {
  event.stopPropagation();
  send("audioDelayDelta", -25);
});
audioDelayPlus.addEventListener("click", event => {
  event.stopPropagation();
  send("audioDelayDelta", 25);
});
audioDelayReset.addEventListener("click", event => {
  event.stopPropagation();
  send("audioDelayReset", 0);
});
centerMixMinus.addEventListener("click", event => {
  event.stopPropagation();
  send("centerMixDelta", -1);
});
centerMixPlus.addEventListener("click", event => {
  event.stopPropagation();
  send("centerMixDelta", 1);
});
centerMixReset.addEventListener("click", event => {
  event.stopPropagation();
  send("centerMixReset", 0);
});
syncByEarHeard.addEventListener("click", event => {
  event.stopPropagation();
  send("syncByEarHeard", 0);
});
syncByEarSaw.addEventListener("click", event => {
  event.stopPropagation();
  send("syncByEarSaw", 0);
});
shadowSizePlus.addEventListener("click", event => {
  event.stopPropagation();
  send("subtitleShadowSizeDelta", 1);
});
subtitleStyleReset.addEventListener("click", event => {
  event.stopPropagation();
  clearPendingCustomSubtitleStyling();
  send("subtitleStyleReset", 0);
});

sourceReloadButton.addEventListener("click", event => {
  event.stopPropagation();
  send("reloadSources", 0);
});
sourceCloseButton.addEventListener("click", event => {
  event.stopPropagation();
  closePlayerModal();
});
sourceList.addEventListener("scroll", () => {
  if (activeModal === "sources") {
    requestSourceVirtualRender();
  }
}, { passive: true });
chaptersCloseButton.addEventListener("click", event => {
  event.stopPropagation();
  closePlayerModal();
});

discTitlesCloseButton.addEventListener("click", event => {
  event.stopPropagation();
  closePlayerModal();
});

episodesCloseButton.addEventListener("click", event => {
  event.stopPropagation();
  closePlayerModal();
});
episodeStreamsCloseButton.addEventListener("click", event => {
  event.stopPropagation();
  closePlayerModal();
});
episodeBackButton.addEventListener("click", event => {
  event.stopPropagation();
  episodeStreamFilterId = "";
  currentEpisodeStreamItems = [];
  send("backToEpisodes", 0);
});
episodeReloadButton.addEventListener("click", event => {
  event.stopPropagation();
  currentEpisodeStreamItems = [];
  send("reloadEpisodeStreams", 0);
});

const updateSubmitSegment = segment => {
  submitIntroDraft.segmentType = segment;
  submitIntroDraft.status = "";
  renderSubmitIntroModal();
};

[segmentIntroButton, segmentRecapButton, segmentOutroButton].forEach(button => {
  button.addEventListener("click", event => {
    event.stopPropagation();
    updateSubmitSegment(button.dataset.segment || "intro");
  });
});

const currentTimeText = () => {
  // The submission fields use MM:SS even when the playback clock shows hours.
  const positionMs = isScrubbing ? scrubPositionMs : state.positionMs;
  const total = Number.isFinite(positionMs) ? Math.max(0, Math.floor(positionMs / 1000)) : 0;
  const minutes = Math.floor(total / 60);
  return `${String(minutes).padStart(2, "0")}:${String(total % 60).padStart(2, "0")}`;
};

captureStartButton.addEventListener("click", event => {
  event.stopPropagation();
  submitIntroDraft.startTime = currentTimeText();
  submitIntroDraft.status = "";
  renderSubmitIntroModal();
});
captureEndButton.addEventListener("click", event => {
  event.stopPropagation();
  submitIntroDraft.endTime = currentTimeText();
  submitIntroDraft.status = "";
  renderSubmitIntroModal();
});

submitIntroStartInput.addEventListener("input", () => {
  submitIntroDraft.startTime = submitIntroStartInput.value;
});

submitIntroEndInput.addEventListener("input", () => {
  submitIntroDraft.endTime = submitIntroEndInput.value;
});

submitIntroCloseButton.addEventListener("click", event => {
  event.stopPropagation();
  closePlayerModal();
});
submitIntroCancelButton.addEventListener("click", event => {
  event.stopPropagation();
  closePlayerModal();
});

const parseIntroTime = raw => {
  const value = String(raw || "").trim();
  if (!value) return null;
  const separator = value.includes(":") ? ":" : (value.includes(".") ? "." : "");
  if (separator) {
    const parts = value.split(separator);
    if (parts.length !== 2) return null;
    const minutes = Number(parts[0]);
    const seconds = Number(parts[1]);
    if (!Number.isFinite(minutes) || !Number.isFinite(seconds) || seconds < 0 || seconds >= 60) return null;
    return minutes * 60 + seconds;
  }
  const seconds = Number(value);
  return Number.isFinite(seconds) && seconds >= 0 ? seconds : null;
};

submitIntroSubmitButton.addEventListener("click", event => {
  event.stopPropagation();
  submitIntroDraft.startTime = submitIntroStartInput.value;
  submitIntroDraft.endTime = submitIntroEndInput.value;
  const start = parseIntroTime(submitIntroDraft.startTime);
  const end = parseIntroTime(submitIntroDraft.endTime);
  if (start == null || end == null || end <= start) {
    submitIntroDraft.status = "Check the start and end times.";
    renderSubmitIntroModal();
    return;
  }
  const segmentIndex = submitIntroDraft.segmentType === "recap" ? 1 : (submitIntroDraft.segmentType === "outro" ? 2 : 0);
  submitIntroDraft.status = "";
  send("submitIntroSegment", segmentIndex);
  send("submitIntroStart", start);
  send("submitIntroEnd", end);
  send("submitIntroCommit", 0);
});

const cancelP2pConsent = () => {
  send("cancelP2pForPlayerControls", 0);
  closePlayerModal();
};

p2pConsentCloseButton.addEventListener("click", event => {
  event.stopPropagation();
  cancelP2pConsent();
});
p2pConsentCancelButton.addEventListener("click", event => {
  event.stopPropagation();
  cancelP2pConsent();
});
p2pConsentEnableButton.addEventListener("click", event => {
  event.stopPropagation();
  send("enableP2pForPlayerControls", 0);
});

skipPrompt.addEventListener("click", event => {
  event.stopPropagation();
  send("skipInterval", 0);
});

movieRecommendationsList.addEventListener("click", event => {
  const item = event.target.closest(".movie-recommendation-item");
  if (!item) return;
  event.stopPropagation();
  send("openMovieRecommendation", Number(item.dataset.index) || 0);
});

movieRecommendationsDismiss.addEventListener("click", event => {
  event.stopPropagation();
  send("dismissMovieRecommendations", 0);
});

nextEpisodeCardStartRight =
  Number(getComputedStyle(nextEpisodeCard).getPropertyValue("--hp").replace(/[^0-9.-]/g, ''));
nextEpisodeCardStartX = null;
nextEpisodeCardPointerId = null;
nextEpisodeCardDragging = false;

nextEpisodeCard.addEventListener("pointerdown", event => {
  if (event.button == 0) nextEpisodeCardStartX = event.screenX;
});

nextEpisodeCard.addEventListener("pointermove", event => {
  if (nextEpisodeCardStartX) {
    const dx = event.screenX - nextEpisodeCardStartX;
    if (dx > 8) {
      if (!nextEpisodeCardDragging) {
        nextEpisodeCardDragging = true;
        nextEpisodeCard.setPointerCapture(event.pointerId);
        nextEpisodeCardPointerId = event.pointerId;
      }
      if (nextEpisodeCard.hasPointerCapture(event.pointerId)) {
        nextEpisodeCard.style.right = `${Number(nextEpisodeCardStartRight - dx)}px`;
      }
    }
  }
});

const checkNextEpisodeCardClickType = (event) => {
  let dismissed = false;
  if (nextEpisodeCardDragging) {
    const nextEpisodeCardRight =
      Number(getComputedStyle(nextEpisodeCard).right.replace(/[^0-9.]/g, ''));
    if (nextEpisodeCardRight > nextEpisodeCardStartRight) {
      dismissed = true;
      send("dismissNextEpisode", 0);
    }
  } else if (event && event.button == 0 && state.nextEpisodeExitLabel && event.target.closest("#nextEpisodeExit")) {
    send("exitStillWatching", 0);
  } else if (event && event.button == 0 && state.nextEpisodePlayable) {
    send("playNextEpisode", 0);
  }
  clearNextEpisodeCardDrag(event, dismissed);
};

const clearNextEpisodeCardDrag = (event = null, dismissed = false) => {
  if (event || nextEpisodeCardDragging) {
    if (nextEpisodeCard.hasPointerCapture(nextEpisodeCardPointerId)) {
      nextEpisodeCard.releasePointerCapture(nextEpisodeCardPointerId);
    }
    nextEpisodeCardStartRight =
      Number(getComputedStyle(nextEpisodeCard).getPropertyValue("--hp").replace(/[^0-9.-]/g, ''));
    if (dismissed) {
      nextEpisodeCard.classList.toggle("dismissed", true);
      window.setTimeout(resetDismissedNextEpisodeCard, 320);
    } else {
      nextEpisodeCard.style.right = `${nextEpisodeCardStartRight}px`;
    }
    nextEpisodeCardStartX = null;
    nextEpisodeCardPointerId = null;
    nextEpisodeCardDragging = false;
  }
};

const resetDismissedNextEpisodeCard = () => {
  nextEpisodeCard.classList.toggle("dismissed", false);
  nextEpisodeCard.style.right = `${nextEpisodeCardStartRight}px`;
};

nextEpisodeCard.addEventListener("pointerup", checkNextEpisodeCardClickType);
nextEpisodeCard.addEventListener("pointercancel", checkNextEpisodeCardClickType);

// Tap/click-to-seek: jump straight to the clicked point on the timeline
// instead of relying on the range input's own track-click behaviour (which
// pages in some WebViews). The native input/change events that follow carry
// the same value into the scrub handlers below.
// Seek-bar thumbnails (opt-in): hover/scrub asks Kotlin for the frame near
// the pointer (one request per 10s bucket); the frame returns as a data URL
// in state and is shown only while it is within 20s of the pointer, mirroring
// the Compose timeline. Card position/time are local, so pointer moves do
// not push controls state.
let seekHoverMs = null;
let seekHoverSentBucket = null;
const updateSeekThumbnailCard = () => {
  const durationMs = Math.max(0, Number(state.durationMs) || 0);
  const targetMs = isScrubbing ? scrubPositionMs : seekHoverMs;
  const frameMs = Number(state.seekThumbnailPositionMs);
  const show = Boolean(state.seekThumbnailsEnabled) && durationMs > 0 &&
    targetMs !== null && targetMs !== undefined &&
    typeof state.seekThumbnailImage === "string" && state.seekThumbnailImage &&
    Number.isFinite(frameMs) && frameMs >= 0 &&
    Math.abs(frameMs - targetMs) <= 20000;
  seekThumbnailCard.hidden = !show;
  seekThumbnailCard.setAttribute("aria-hidden", show ? "false" : "true");
  if (!show) return;
  if (seekThumbnailImage.getAttribute("src") !== state.seekThumbnailImage) {
    seekThumbnailImage.setAttribute("src", state.seekThumbnailImage);
  }
  seekThumbnailTime.textContent = formatTime(targetMs);
  const width = seek.getBoundingClientRect().width;
  const cardWidth = 176;
  const fraction = Math.max(0, Math.min(1, targetMs / durationMs));
  const left = Math.max(0, Math.min(Math.max(0, width - cardWidth), fraction * width - cardWidth / 2));
  seekThumbnailCard.style.left = `${left}px`;
};
seek.addEventListener("pointermove", event => {
  if (!state.seekThumbnailsEnabled) return;
  const durationMs = Math.max(0, Number(state.durationMs) || 0);
  if (durationMs <= 0) return;
  const rect = seek.getBoundingClientRect();
  if (rect.width <= 0) return;
  const fraction = Math.max(0, Math.min(1, (event.clientX - rect.left) / rect.width));
  seekHoverMs = Math.round(fraction * durationMs);
  const bucket = Math.round(seekHoverMs / 10000);
  if (bucket !== seekHoverSentBucket) {
    seekHoverSentBucket = bucket;
    send("seekThumbnailHover", seekHoverMs);
  }
  updateSeekThumbnailCard();
});
seek.addEventListener("pointerleave", () => {
  if (seekHoverMs === null) return;
  seekHoverMs = null;
  seekHoverSentBucket = null;
  if (state.seekThumbnailsEnabled) send("seekThumbnailHover", -1);
  updateSeekThumbnailCard();
});

seek.addEventListener("pointerdown", event => {
  const durationMs = Math.max(0, Number(state.durationMs) || 0);
  if (durationMs <= 0 || event.button !== 0) return;
  const rect = seek.getBoundingClientRect();
  if (rect.width <= 0) return;
  const fraction = Math.max(0, Math.min(1, (event.clientX - rect.left) / rect.width));
  seek.value = String(Math.round(fraction * SEEK_RANGE_MAX));
});

seek.addEventListener("input", () => {
  if (seek.disabled || state.isLiveTv || !(Number(state.durationMs) > 0)) return;
  noteChromeActivity();
  cancelPendingFineSeek();
  isScrubbing = true;
  scrubPositionMs = rangePositionMs();
  setProgress(scrubPositionMs, state.durationMs, state.bufferedPositionMs);
  // Chapter title follows the thumb (marks signature is cached; this is a
  // text swap only when the chapter actually changes).
  if (Array.isArray(state.chapters) && state.chapters.length > 0) renderChapterMarks();
  sendScrubChangeCoalesced(scrubPositionMs);
  updateSeekThumbnailCard();
});

seek.addEventListener("change", () => {
  if (seek.disabled || state.isLiveTv || !(Number(state.durationMs) > 0)) return;
  noteChromeActivity();
  cancelPendingFineSeek();
  cancelPendingScrubChange();
  scrubPositionMs = rangePositionMs();
  isScrubbing = false;
  updateSeekThumbnailCard();
  notePendingSeek(scrubPositionMs, state.positionMs);
  send("scrubFinish", scrubPositionMs);
  state.positionMs = scrubPositionMs;
  anchorProgress(scrubPositionMs);
  render();
});

// If the WebView cancels the drag gesture, "change" may never fire and
// isScrubbing would stick (chrome never auto-hides, interpolation stops).
// Abandon the scrub without seeking; the next native tick repaints.
seek.addEventListener("pointercancel", () => {
  if (!isScrubbing) return;
  cancelPendingScrubChange();
  isScrubbing = false;
  render();
});

volumeSlider.addEventListener("input", event => {
  if (event && !event.isTrusted) return;
  noteChromeActivity();
  const percent = Math.max(0, Math.min(maxVolumeLevel * 100, Number(volumeSlider.value) || 0));
  const nextLevel = percent / 100;
  state.volumeLevel = nextLevel;
  if (nextLevel > 0) {
    preMuteVolumeLevel = nextLevel;
  }
  syncVolumeControl();
  showPlayerToast(volumeToastLabel());
  send("volumeChange", nextLevel);
});

let preMuteVolumeLevel = 1.0;
let subtitlesHidden = false;

function showHiddenSubtitles() {
  if (!subtitlesHidden) return;
  subtitlesHidden = false;
  send("subtitleVisibility", 1);
}

volumeButton.addEventListener("click", () => {
  noteChromeActivity();
  if (state.volumeLevel > 0) {
    preMuteVolumeLevel = state.volumeLevel;
    state.volumeLevel = 0;
  } else {
    state.volumeLevel = preMuteVolumeLevel > 0 ? preMuteVolumeLevel : 1.0;
  }
  syncVolumeControl();
  send("volumeChangeTemporary", state.volumeLevel);
});

timeLabel.addEventListener("click", () => {
  noteChromeActivity();
  timeLabelShowRemaining = !timeLabelShowRemaining;
  renderChrome();
});

let lastAudioTracksSignature = "";
let lastSubtitleTracksSignature = "";

window.playerUpdate = update => {
  if (!update || typeof update !== "object") return;
  const durationMs = Math.round((Number(update.duration) || 0) * 1000);
  const positionMs = Math.round((Number(update.position) || 0) * 1000);
  const bufferedPositionMs = Math.round((Number(update.bufferedPosition) || 0) * 1000);
  const reportedVolumeLevel = Number(update.volumeLevel);
  const volumeLevel = Number.isFinite(reportedVolumeLevel)
    ? clampVolumeLevel(reportedVolumeLevel)
    : state.volumeLevel;
  const audioTracksChanged = !trackListsEqual(state.audioTracks, update.audioTracks);
  const subtitleTracksChanged = !trackListsEqual(state.subtitleTracks, update.subtitleTracks);
  const nativeIsPlaying = !Boolean(update.paused);
  lastNativeIsPlaying = nativeIsPlaying;
  if (pendingIsPlaying !== null && nativeIsPlaying === pendingIsPlaying) {
    pendingIsPlaying = null;
    window.clearTimeout(pendingPlaybackTimer);
    pendingPlaybackTimer = 0;
  }
  const nextIsPlaying = pendingIsPlaying === null ? nativeIsPlaying : pendingIsPlaying;
  const nextIsLoading = Boolean(update.loading || update.isLoading);
  const playingChanged = state.isPlaying !== nextIsPlaying;
  const loadingChanged = state.isLoading !== nextIsLoading;
  const volumeChanged = state.volumeLevel !== volumeLevel;
  const durationChanged = state.durationMs !== durationMs;
  // Mutate in place: a 500ms tick must not spread-rebuild the ~200-field
  // state object. Track arrays keep their identity unless they changed, so
  // reference-keyed render caches (badges, chapter marks) stay valid.
  state.durationMs = durationMs;
  // Pending-seek guard: don't let a pre-seek tick snap the bar back.
  const effectivePositionMs = isScrubbing
    ? positionMs
    : guardPendingSeekPosition(positionMs, nextIsLoading);
  state.positionMs = effectivePositionMs;
  state.bufferedPositionMs = bufferedPositionMs;
  state.isPlaying = nextIsPlaying;
  state.isLoading = nextIsLoading;
  state.volumeLevel = volumeLevel;
  if (audioTracksChanged) state.audioTracks = normalizeTracks(update.audioTracks);
  if (subtitleTracksChanged) state.subtitleTracks = normalizeTracks(update.subtitleTracks);
  anchorProgress(effectivePositionMs);
  if (!appliedRememberedVolume) {
    appliedRememberedVolume = true;
    syncVolumeControl();
  } else if (volumeChanged && document.activeElement !== volumeSlider) {
    // Reflect external volume changes without fighting a slider drag.
    syncVolumeControl();
  }
  if (typeof volumeLevel === "number" && volumeLevel > 0) {
    preMuteVolumeLevel = volumeLevel;
  }
  const partyActive = Boolean(state.party && state.party.active);
  if (playingChanged || loadingChanged || partyActive) {
    // Play/pause/buffering flips real chrome (toggle icon, spinner, pause
    // overlay, auto-hide); coalesce bursts into one frame.
    scheduleRender("chrome");
  } else {
    // Position/buffered/duration-only tick: paint progress only. This is
    // the steady state during playback, and a no-op while chrome is hidden.
    if (durationChanged && (state.controlsVisible || activeModal === "chapters")) {
      renderChapterMarks();
    }
    paintProgress();
    ensureProgressInterpolation();
  }
  if (audioTracksChanged && activeModal === "audio") {
    renderActiveModal();
  }
};

const volatileControlsKeys = new Set([
  "volumeLevel", "openingProgress", "openingNetworkSpeed", "openingMessage",
]);
window.playerControls = nextState => {
  if (nextState && nextState.volatileOnly === true) {
    // Opening speed/progress only (see paintVolatileOpening); every other
    // field is unchanged by construction on the Kotlin side. Before the
    // first full push, just store the values: bootstrap opening state and
    // hasReceivedPlayerControls must wait for the real state.
    state = {
      ...state,
      openingMessage: nextState.openingMessage,
      openingNetworkSpeed: nextState.openingNetworkSpeed,
      openingProgress: nextState.openingProgress,
    };
    if (hasReceivedPlayerControls) scheduleVolatileOpeningPaint();
    return;
  }
  if (hasReceivedPlayerControls && nextState && typeof nextState === "object" &&
      nextState.volatileOnly !== true) {
    const nextKeys = Object.keys(nextState);
    if (nextKeys.length > 0 && nextKeys.every(key => volatileControlsKeys.has(key))) {
      Object.assign(state, nextState);
      if ("volumeLevel" in nextState) {
        if (typeof state.volumeLevel === "number" && state.volumeLevel > 0) {
          preMuteVolumeLevel = state.volumeLevel;
        }
        if (document.activeElement !== volumeSlider) syncVolumeControl();
      }
      if ("openingProgress" in nextState || "openingNetworkSpeed" in nextState ||
          "openingMessage" in nextState) {
        renderOpeningOverlay(Boolean(playbackErrorText()));
      }
      return;
    }
  }
  const previousCloseToken = Number(state.closeModalsToken) || 0;
  const previousSubmitIntroSuccessToken = Number(state.submitIntroSuccessToken) || 0;
  const previousNotificationToken = Number(state.notificationToken) || 0;
  const previousResizeLabel = state.resizeModeLabel || "";
  const previousSpeedLabel = state.playbackSpeedLabel || "";
  const previousEpisodeStreamsVisible = Boolean(state.episodeStreamsVisible);
  const previousSelectedSubtitleLanguageKey = state.selectedSubtitleLanguageKey || "__off__";
  const previousSelectedSubtitleOptionId = state.selectedSubtitleOptionId || "";
  const previousParty = state.party;
  const replayingParty = !hasReceivedPlayerControls;
  const currentPlaybackState = pendingIsPlaying === null
    ? state.isPlaying
    : pendingIsPlaying;
  const currentVolumeLevel = hasReceivedPlayerControls ? state.volumeLevel : undefined;
  state = {
    ...state,
    ...nextState,
    isPlaying: currentPlaybackState,
    volumeLevel: currentVolumeLevel ?? nextState.volumeLevel,
  };
  if (typeof state.volumeLevel === "number" && state.volumeLevel > 0) {
    preMuteVolumeLevel = state.volumeLevel;
  }
  // Same pending-seek guard for Kotlin controls pushes, whose positionMs
  // can still be the pre-seek snapshot right after a scrub release.
  if (!isScrubbing && typeof state.positionMs === "number") {
    state.positionMs = guardPendingSeekPosition(
      Math.max(0, state.positionMs), Boolean(state.isLoading));
  }
  hasReceivedPlayerControls = true;
  applyPerformanceMode();
  const closeToken = Number(state.closeModalsToken) || 0;
  const submitIntroSuccessToken = Number(state.submitIntroSuccessToken) || 0;
  if (closeToken !== previousCloseToken) {
    closePlayerModal();
  }
  if (submitIntroSuccessToken !== previousSubmitIntroSuccessToken) {
    submitIntroDraft.segmentType = "intro";
    submitIntroDraft.startTime = "00:00";
    submitIntroDraft.endTime = "00:00";
    submitIntroDraft.status = "";
  }
  const notificationToken = Number(state.notificationToken) || 0;
  if (notificationToken !== previousNotificationToken) {
    showPlayerToast(state.notificationMessage);
  }
  if (!replayingParty) applyPartyControls(previousParty);
  if (state.showP2pConsent && activeModal !== "p2pConsent") {
    openPlayerModal("p2pConsent");
  } else if (!state.showP2pConsent && activeModal === "p2pConsent") {
    closePlayerModal();
  } else if (state.episodeStreamsVisible && !previousEpisodeStreamsVisible && activeModal !== "episodes") {
    openPlayerModal("episodes");
  }
  if (
    activeModal === "subtitles" &&
    ((state.selectedSubtitleLanguageKey || "__off__") !== previousSelectedSubtitleLanguageKey ||
      (state.selectedSubtitleOptionId || "") !== previousSelectedSubtitleOptionId)
  ) {
    resetSubtitleSelectionState();
  }
  if (state.showCustomSubtitleStyleToggle !== true ||
      (pendingCustomSubtitleStyling !== null && pendingCustomSubtitleStyling === (state.customSubtitleStylingEnabled === true))) {
    clearPendingCustomSubtitleStyling();
  }
  const preventModalAutoScrolling = activeModal === "sources" || activeModal === "episodes";
  scheduleRender("full", preventModalAutoScrolling);
  if (pendingSettingToastCommand === "resize" && (state.resizeModeLabel || "") !== previousResizeLabel) {
    pendingSettingToastCommand = "";
    showPlayerToast(settingToastLabel("resize"), { icon: "icon-aspect" });
  } else if (pendingSettingToastCommand === "speed" && (state.playbackSpeedLabel || "") !== previousSpeedLabel) {
    pendingSettingToastCommand = "";
    showPlayerToast(settingToastLabel("speed"), { icon: "icon-speed" });
  }
};


const isControlsSurfaceEvent = event => {
  if (activeModal) return true;
  if (event.target.closest("button, input, textarea, select, a, .action-pill, .volume-control, .modal-layer, .skip-prompt, .next-episode-card, .movie-recommendations-card")) {
    return true;
  }

  const seekEl = document.getElementById("seek");
  if (seekEl && event.clientY >= seekEl.getBoundingClientRect().top - 6) {
    return true;
  }

  const metaRow = document.querySelector(".meta-row");
  const mediaInfo = [title, episode, metaRow, playerBadges, chapterTitle];

  const infoClick = mediaInfo.some(info => info.checkVisibility() && info.contains(event.target));
  if (infoClick) return true;

  const header = document.querySelector(".header");
  if (header && event.clientY <= header.getBoundingClientRect().bottom + 10) {
    return true;
  }

  return false;
};

let preSpeedBoostRate = null;
let isSpeedBoosting = false;
let speedBoostHoldTimer = null;
let isHoldSpeedActive = false;
let suppressNextRootClick = false;
let suppressClickTimer = null;

const setSuppressNextRootClick = () => {
  suppressNextRootClick = true;
  if (suppressClickTimer) {
    window.clearTimeout(suppressClickTimer);
  }
  suppressClickTimer = window.setTimeout(() => {
    suppressNextRootClick = false;
    suppressClickTimer = null;
  }, 250);
};

const clearSuppressNextRootClick = () => {
  suppressNextRootClick = false;
  if (suppressClickTimer) {
    window.clearTimeout(suppressClickTimer);
    suppressClickTimer = null;
  }
};

// Single definition each: native bridges call these on window resize/PiP
// geometry changes (macOS/Windows). The timer is a fallback in case the
// matching resize-ended call never arrives.
window.nuvioNativeViewportChanged = () => {
  root.classList.add("native-resizing");
  window.clearTimeout(nativeViewportTimer);
  const timeoutMs = state.isInPip ? 5000 : 180;
  nativeViewportTimer = window.setTimeout(() => {
    root.classList.remove("native-resizing");
  }, timeoutMs);
  syncSkipPromptPlacement(skipPrompt.classList.contains("visible"));
  if (activeModal) renderActiveModal();
};

window.nuvioNativeResizeEnded = () => {
  pipPointerDown = false;
  clearSuppressNextRootClick();
  window.clearTimeout(nativeViewportTimer);
  root.classList.remove("native-resizing");
  if (document.body.style.cursor && document.body.style.cursor.includes("resize")) {
    document.body.style.cursor = "";
  }
  noteChromeActivity(true);
  syncSkipPromptPlacement(skipPrompt.classList.contains("visible"));
  if (activeModal) renderActiveModal();
};

let rootPointerStartX = 0;
let rootPointerStartY = 0;
let pipPointerStartX = 0;
let pipPointerStartY = 0;
let pipPointerDown = false;
let spacePressed = false;
let spaceHoldTimer = null;
let isSpaceBoosting = false;
let pausedBeforeSpeedBoosting = false;

const clearSpeedBoostHoldTimer = () => {
  if (speedBoostHoldTimer) {
    window.clearTimeout(speedBoostHoldTimer);
    speedBoostHoldTimer = null;
  }
}

const clearSpaceHoldTimer = () => {
  if (spaceHoldTimer) {
    window.clearTimeout(spaceHoldTimer);
    spaceHoldTimer = null;
  }
}

const clearSpeedBoostTimers = () => {
  clearSpeedBoostHoldTimer();
  clearSpaceHoldTimer();
}

const preventClickAndStopSpeedBoost = () => {
  if (isHoldSpeedActive) {
    suppressNextRootClick = true;
    isHoldSpeedActive = false;
    stopSpeedBoost();
  }
}

const clearSpaceHoldTimerAndStopSpeedBoost = () => {
  spacePressed = false;
  clearSpaceHoldTimer();
  if (isSpaceBoosting || isSpeedBoosting) {
    isSpaceBoosting = false;
    stopSpeedBoost();
    return true;
  }
  return false;
}

const normalizedSpeedBoost = () => {
  const speedValue = Number(state.holdToSpeedValue);
  return Number.isFinite(speedValue) ? Math.max(1.0, Math.min(4.0, speedValue)) : 2.0;
};

const formatSpeedBoostString = (speedValue) => {
  return Number.isSafeInteger(speedValue) ? speedValue.toPrecision(1) : speedValue;
};

const getCurrentPlaybackSpeed = () => {
  const currentSpeedStr = String(state.playbackSpeedLabel || "1x");
  return parseFloat(currentSpeedStr.replace("x", "")) || 1.0;
};

const canSpeedBoostStart = () => {
  return state.holdToSpeedEnabled && (getCurrentPlaybackSpeed() !== normalizedSpeedBoost());
};

const startSpeedBoost = () => {
  if (isSpeedBoosting) return;
  isSpeedBoosting = true;
  if (preSpeedBoostRate == null) preSpeedBoostRate = getCurrentPlaybackSpeed();
  if (!state.isPlaying) {
    pausedBeforeSpeedBoosting = true;
    requestPlaybackState("setPlaybackStateQuiet", false);
  }
  const speedBoostValue = normalizedSpeedBoost();
  showPlayerToast(`${formatSpeedBoostString(speedBoostValue)}x`, { icon: "icon-speed", persistent: true });
  send("setPlaybackSpeed", speedBoostValue);
};

const stopSpeedBoost = () => {
  clearSpeedBoostTimers();
  if (!isSpeedBoosting) return;
  isSpeedBoosting = false;
  isHoldSpeedActive = false;
  isSpaceBoosting = false;
  const restoreSpeed = preSpeedBoostRate != null ? preSpeedBoostRate : 1.0;
  preSpeedBoostRate = null;
  if (pausedBeforeSpeedBoosting) {
    pausedBeforeSpeedBoosting = false;
    requestPlaybackState("setPlaybackStateQuiet", false);
  }
  send("setPlaybackSpeed", restoreSpeed);
  hidePlayerToast();
};

root.addEventListener("contextmenu", event => {
  event.preventDefault();
});

root.addEventListener("pointerdown", event => {
  if (event.pointerType === "touch" && !state.controlsVisible && !isPipLocked &&
      !activeModal && !playbackErrorText() && !isChromeInteractionTarget(event.target)) {
    revealChrome();
    suppressNextRootClick = true;
    return;
  }
  if (!canSpeedBoostStart() || state.isInPip || playbackErrorText() || isControlsSurfaceEvent(event)) return;
  if (event.button !== 0) return;

  rootPointerStartX = event.clientX;
  rootPointerStartY = event.clientY;
  isHoldSpeedActive = false;
  suppressNextRootClick = false;

  clearSpeedBoostHoldTimer();
  speedBoostHoldTimer = window.setTimeout(() => {
    isHoldSpeedActive = true;
    suppressNextRootClick = true;
    startSpeedBoost();
  }, 220);
});

const PIP_RESIZE_BORDER = 8;

const getPipEdgeHit = (clientX, clientY) => {
  if (!state.isInPip || isPipLocked) return null;
  const w = window.innerWidth;
  const h = window.innerHeight;
  if (w <= 0 || h <= 0) return null;
  const left = clientX < PIP_RESIZE_BORDER;
  const right = clientX >= w - PIP_RESIZE_BORDER;
  const top = clientY < PIP_RESIZE_BORDER;
  const bottom = clientY >= h - PIP_RESIZE_BORDER;

  if (top && left) return { hit: 13, cursor: "nwse-resize" };
  if (top && right) return { hit: 14, cursor: "nesw-resize" };
  if (bottom && left) return { hit: 16, cursor: "nesw-resize" };
  if (bottom && right) return { hit: 17, cursor: "nwse-resize" };
  if (left) return { hit: 10, cursor: "ew-resize" };
  if (right) return { hit: 11, cursor: "ew-resize" };
  if (top) return { hit: 12, cursor: "ns-resize" };
  if (bottom) return { hit: 15, cursor: "ns-resize" };
  return null;
};

window.addEventListener("pointermove", event => {
  if (speedBoostHoldTimer && !isHoldSpeedActive) {
    const dx = Math.abs(event.clientX - rootPointerStartX);
    const dy = Math.abs(event.clientY - rootPointerStartY);
    if (dx > 12 || dy > 12) clearSpeedBoostHoldTimer();
  }
  if (state.isInPip && !isPipLocked) {
    if (event.target && event.target.closest && event.target.closest("button, input, select, textarea, [data-command], a, #seek, .volume-control, .pip-lock-badge, .modal")) {
      if (document.body.style.cursor && document.body.style.cursor.includes("resize")) {
        document.body.style.cursor = "";
      }
    } else {
      const edge = getPipEdgeHit(event.clientX, event.clientY);
      if (edge) {
        document.body.style.cursor = edge.cursor;
      } else if (document.body.style.cursor && document.body.style.cursor.includes("resize")) {
        document.body.style.cursor = "";
      }
    }
  }
  if (pipPointerDown && state.isInPip) {
    const dx = Math.abs(event.clientX - pipPointerStartX);
    const dy = Math.abs(event.clientY - pipPointerStartY);
    if (dx > 6 || dy > 6) {
      pipPointerDown = false;
      setSuppressNextRootClick();
      if (event.target && event.target.releasePointerCapture) {
        try { event.target.releasePointerCapture(event.pointerId); } catch (_) {}
      }
      send("dragWindow", 0);
    }
  }
});

window.addEventListener("pointerup", () => {
  pipPointerDown = false;
  clearSpeedBoostHoldTimer();
  preventClickAndStopSpeedBoost();
});

window.addEventListener("pointercancel", () => {
  pipPointerDown = false;
  clearSuppressNextRootClick();
  clearSpeedBoostHoldTimer();
  preventClickAndStopSpeedBoost();
});

window.addEventListener("blur", () => {
  pipPointerDown = false;
  clearSuppressNextRootClick();
  if (document.body.style.cursor && document.body.style.cursor.includes("resize")) {
    document.body.style.cursor = "";
  }
});

root.addEventListener("click", event => {
  if (event.button !== 0) return;
  if (isPipLocked) return;
  if (suppressNextRootClick) {
    clearSuppressNextRootClick();
    window.clearTimeout(tapTimer);
    event.stopPropagation();
    event.preventDefault();
    return;
  }
  if (playbackErrorText() || isControlsSurfaceEvent(event)) return;
  window.clearTimeout(tapTimer);
  tapTimer = window.setTimeout(() => {
    requestPlaybackState("setPlaybackStateQuiet", false);
  }, 220);
});

root.addEventListener("pointerdown", event => {
  if (!state.isInPip || event.button !== 0) return;
  if (activeModal) return;

  if (event.target.closest("button, input, select, textarea, [data-command], a, #seek, .volume-control, .pip-lock-badge, .modal")) return;

  if (!isPipLocked) {
    const edge = getPipEdgeHit(event.clientX, event.clientY);
    if (edge) {
      event.preventDefault();
      event.stopPropagation();
      setSuppressNextRootClick();
      pipPointerDown = false;
      root.classList.add("native-resizing");
      if (event.target && event.target.releasePointerCapture) {
        try { event.target.releasePointerCapture(event.pointerId); } catch (_) {}
      }
      send("resizeWindow", edge.hit);
      return;
    }
  }

  pipPointerStartX = event.clientX;
  pipPointerStartY = event.clientY;
  pipPointerDown = true;
});

if (pipLockButton) {
  pipLockButton.addEventListener("click", () => {
    setPipLocked(!isPipLocked);
  });
}

if (pipLockBadge) {
  pipLockBadge.addEventListener("click", event => {
    event.stopPropagation();
    setPipLocked(false);
  });
}


root.addEventListener("dblclick", event => {
  if (event.button !== 0) return;
  if (isPipLocked) return;
  if (playbackErrorText() || isControlsSurfaceEvent(event)) return;
  event.preventDefault();
  window.clearTimeout(tapTimer);
  if (state.isInPip) {
    send("pictureInPicture", 0);
    return;
  }
  togglePlayerFullscreen();
});

root.addEventListener("wheel", event => {
  if (playbackErrorText() || activeModal || isPipLocked || event.ctrlKey || event.metaKey) return;
  const isProgressTarget = Boolean(event.target.closest("#seek, .time-row, .time-pill, .scrub"));
  if (!isProgressTarget && !event.shiftKey && Math.abs(event.deltaX) > Math.abs(event.deltaY)) return;
  const delta = event.deltaY !== 0 ? Math.sign(event.deltaY) * -1 : Math.sign(event.deltaX);
  if (delta === 0) return;
  event.preventDefault();
  noteChromeActivity();
  if (isProgressTarget || event.shiftKey) {
    fineSeek(delta > 0, 5000);
    return;
  }
  sendKeyboardVolume(delta);
}, { passive: false });

document.addEventListener("keyup", event => {
  if (event.key === "Alt" || event.key === "Control" || event.key === "Meta" || event.metaKey || event.ctrlKey || event.altKey) {
    clearSpaceHoldTimerAndStopSpeedBoost();
    return;
  }
  if (event.code === "Space") {
    if (!spacePressed || clearSpaceHoldTimerAndStopSpeedBoost()) return;
    if (event.metaKey || event.ctrlKey || event.altKey) return;
    if (activeModal || isTextEntryTarget(event.target)) return;
    event.preventDefault();
    focusShortcutRoot();
    noteChromeActivity();
    requestPlaybackState("setPlaybackStateQuiet", false);
  }
});

document.addEventListener("keydown", event => {
  if (event.code === "Tab" && !event.ctrlKey && !event.metaKey && !event.altKey) {
    const modal = topModalElement();
    if (modal) {
      const focusable = modalFocusableElements(modal);
      event.preventDefault();
      revealChrome();
      if (focusable.length === 0) {
        modal.focus({ preventScroll: true });
        return;
      }
      const index = focusable.indexOf(document.activeElement);
      const next = index === -1
        ? (event.shiftKey ? focusable[focusable.length - 1] : focusable[0])
        : focusable[(index + (event.shiftKey ? -1 : 1) + focusable.length) % focusable.length];
      next.focus({ preventScroll: true });
      return;
    }
  }
  if (event.key === "Escape" && event.repeat) {
    // Held Esc must not close a modal and then navigate back on repeat.
    event.preventDefault();
    return;
  }
  if (event.altKey && !event.ctrlKey && !event.metaKey && event.code === "ArrowLeft" &&
      !isTextEntryTarget(event.target)) {
    // Alt+Left = back, same layering as Esc (Compose path parity).
    event.preventDefault();
    clearSpaceHoldTimerAndStopSpeedBoost();
    if (activeModal) {
      closePlayerModal(true);
    } else if (state.isInPip) {
      send("pictureInPicture", 0);
    } else if (state.isFullscreen) {
      togglePlayerFullscreen(true);
    } else {
      send("back", 0);
    }
    return;
  }
  if (!event.ctrlKey && !event.metaKey && !event.altKey && !isTextEntryTarget(event.target) &&
      (event.code === "F1" || event.key === "?" ||
        (event.code === "Slash" && event.shiftKey))) {
    event.preventDefault();
    if (event.repeat) return;
    if (activeModal === "shortcutHelp") closePlayerModal(true);
    else openPlayerModal("shortcutHelp");
    return;
  }
  if (event.key === "Escape" && isPartyConfirmOpen()) {
    event.preventDefault();
    closePartyConfirm();
    return;
  }
  if (event.key === "Escape" && activeModal) {
    clearSpaceHoldTimerAndStopSpeedBoost();
    event.preventDefault();
    closePlayerModal(true);
    return;
  }
  if (event.key === "Escape") {
    clearSpaceHoldTimerAndStopSpeedBoost();
    event.preventDefault();
    if (state.isInPip) {
      send("pictureInPicture", 0);
    } else if (state.isFullscreen) {
      togglePlayerFullscreen(true);
    } else {
      send("back", 0);
    }
    return;
  }
  if (playbackErrorText()) return;
  const isMacFullscreenShortcut = event.code === "KeyF" && event.metaKey && event.ctrlKey && !event.altKey;
  const isPlainKeyF = event.code === "KeyF" && !event.metaKey && !event.ctrlKey && !event.altKey && !event.shiftKey;
  if (event.code === "F11" || isMacFullscreenShortcut || (isPlainKeyF && !isTextEntryTarget(event.target))) {
    clearSpaceHoldTimerAndStopSpeedBoost();
    event.preventDefault();
    if (event.repeat) return;
    focusShortcutRoot();
    togglePlayerFullscreen();
    return;
  }
  if (event.metaKey || event.ctrlKey || event.altKey || event.key === "Alt" || event.key === "Control" || event.key === "Meta") {
    clearSpaceHoldTimerAndStopSpeedBoost();
    return;
  }
  if (isTextEntryTarget(event.target)) {
    return;
  }
  // Toggle keys must not flicker at the OS repeat rate while held; seek,
  // volume, delay, opacity-down, speed steps and channel zap may repeat.
  if (event.repeat && [
    "KeyA", "KeyT", "KeyS", "KeyE", "KeyQ", "KeyC", "KeyR", "Backquote",
    "KeyM", "KeyP", "KeyB", "KeyV", "KeyO", "KeyK", "Enter", "Slash",
  ].includes(event.code)) {
    event.preventDefault();
    return;
  }
  if (event.repeat && event.shiftKey && event.code === "KeyN") {
    event.preventDefault();
    return;
  }
  // Plain letters require no Shift (explicit Shift bindings are Shift+N,
  // Shift+J/L/arrows fine-seek, Shift+,/. speed, Shift+/ help above), so
  // Shift/Caps accidents do not open panels — Compose path parity.
  if (event.shiftKey && [
    "KeyA", "KeyT", "KeyS", "KeyE", "KeyQ", "KeyC", "KeyR", "KeyG", "KeyH",
    "KeyM", "KeyP", "KeyB", "KeyV", "KeyO", "KeyI", "KeyK", "Backquote",
    "Space", "Enter",
  ].includes(event.code)) {
    return;
  }
  if (event.code === "Tab") revealChrome();
  // Focused seek slider: a native arrow step is now 1/100000 of the duration
  // (sub-100ms, one exact seek per auto-repeat). Route through the coalesced
  // fine-seek instead: 5s, Shift for 1s, PageUp/PageDown for 60s.
  if (event.target === seek &&
      (event.code.startsWith("Arrow") || event.code === "PageUp" || event.code === "PageDown")) {
    event.preventDefault();
    noteChromeActivity();
    const isForward = event.code === "ArrowRight" || event.code === "ArrowUp" || event.code === "PageUp";
    const stepMs = event.code.startsWith("Page") ? 60000 : event.shiftKey ? 1000 : 5000;
    fineSeek(isForward, stepMs);
    return;
  }
  if (event.code.startsWith("Arrow") && event.target.matches?.('input[type="range"]')) return;

  if ((activeModal === "episodes" || activeModal === "sources") && (event.code === "ArrowLeft" || event.code === "ArrowRight")) {
    const chips = Array.from(document.querySelectorAll('.filter-chip:not([hidden])')).filter(el => el.offsetWidth > 0 || el.offsetHeight > 0);
    if (chips.length > 0) {
      let selectedIndex = chips.findIndex(el => el.classList.contains('selected'));
      if (selectedIndex === -1) selectedIndex = 0;
      let nextIndex = selectedIndex;
      if (event.code === "ArrowRight") {
        nextIndex = selectedIndex < chips.length - 1 ? selectedIndex + 1 : 0;
      } else {
        nextIndex = selectedIndex > 0 ? selectedIndex - 1 : chips.length - 1;
      }
      if (nextIndex !== selectedIndex) {
        event.preventDefault();
        chips[nextIndex].click();
      }
      return;
    }
  }

  if (activeModal === "audio" && (event.code === "ArrowUp" || event.code === "ArrowDown")) {
    event.preventDefault();
    if (state.audioTracks && state.audioTracks.length > 0) {
      const currentIndex = state.audioTracks.findIndex(t => t.selected);
      let nextIndex = currentIndex;
      if (event.code === "ArrowUp") {
        nextIndex = currentIndex > 0 ? currentIndex - 1 : state.audioTracks.length - 1;
      } else {
        nextIndex = currentIndex >= 0 && currentIndex < state.audioTracks.length - 1 ? currentIndex + 1 : 0;
      }
      if (nextIndex !== currentIndex && nextIndex >= 0) {
        send("selectAudioTrack", trackIdValue(state.audioTracks[nextIndex]));
      }
    }
    return;
  }

  if (activeModal === "speed" && (event.code === "ArrowUp" || event.code === "ArrowDown")) {
    event.preventDefault();
    const currentSpeedStr = String(state.playbackSpeedLabel || "1x");
    let currentIndex = pendingSpeedIndex !== null ? pendingSpeedIndex : speedOptions.findIndex(o => currentSpeedStr.startsWith(o.label.split(" ")[0]));
    if (currentIndex >= 0) {
      if (event.code === "ArrowUp") {
        currentIndex = currentIndex > 0 ? currentIndex - 1 : speedOptions.length - 1;
      } else {
        currentIndex = currentIndex < speedOptions.length - 1 ? currentIndex + 1 : 0;
      }
      pendingSpeedIndex = currentIndex;
      window.clearTimeout(pendingSpeedTimer);
      pendingSpeedTimer = window.setTimeout(() => pendingSpeedIndex = null, 1000);
      queueSettingToast("speed");
      send("setPlaybackSpeed", speedOptions[currentIndex].value);
    }
    return;
  }

  if (activeModal && event.code.startsWith("Arrow") && (!document.activeElement || document.activeElement.tagName === "BODY" || document.activeElement === root)) {
    let items;
    if (activeModal === "subtitles") {
      items = Array.from(document.querySelectorAll('.subtitle-language-row:not([disabled]):not([hidden])'))
        .filter(el => el.offsetWidth > 0 || el.offsetHeight > 0);
    } else {
      items = Array.from(document.querySelectorAll('.track-row:not([disabled]):not([hidden])'))
        .filter(el => el.offsetWidth > 0 || el.offsetHeight > 0);
    }
    if (items.length) {
      let selectedIndex = items.findIndex(el => el.classList.contains('selected'));
      if (selectedIndex === -1) selectedIndex = 0;
      let nextIndex = selectedIndex;
      if (event.code === 'ArrowDown' || event.code === 'ArrowRight') {
        nextIndex = selectedIndex < items.length - 1 ? selectedIndex + 1 : 0;
      } else if (event.code === 'ArrowUp' || event.code === 'ArrowLeft') {
        nextIndex = selectedIndex > 0 ? selectedIndex - 1 : items.length - 1;
      }
      event.preventDefault();
      items[nextIndex].focus();
      return;
    }
  }

  if (activeModal && event.code.startsWith("Arrow") && document.activeElement && document.activeElement.tagName !== "BODY" && document.activeElement !== root) {
    const modalEl = isPartyConfirmOpen() ? partyConfirm : modalByName[activeModal];
    if (!modalEl) return;
    const focusable = Array.from(modalEl.querySelectorAll('button:not([disabled]):not([hidden]), input:not([disabled]):not([hidden]), [tabindex]:not([tabindex="-1"])'))
      .filter(el => el.offsetWidth > 0 || el.offsetHeight > 0);
    if (focusable.length) {
      const currentIndex = focusable.indexOf(document.activeElement);
      if (currentIndex >= 0) {
        if (event.code === 'ArrowRight' || event.code === 'ArrowDown') {
          event.preventDefault();
          const next = (currentIndex + 1) % focusable.length;
          focusable[next].focus();
          return;
        }
        if (event.code === 'ArrowLeft' || event.code === 'ArrowUp') {
          event.preventDefault();
          const next = currentIndex > 0 ? currentIndex - 1 : focusable.length - 1;
          focusable[next].focus();
          return;
        }
      }
    }
  }

  if (event.code === "Backquote") {
    event.preventDefault();
    if (activeModal === "speed") closePlayerModal(true);
    else openPlayerModal("speed");
    return;
  }

  if (event.code === "KeyA" || event.code === "KeyT") {
    event.preventDefault();
    if (activeModal === "audio") closePlayerModal(true);
    else openPlayerModal("audio");
    return;
  }
  if (event.code === "KeyC") {
    event.preventDefault();
    if (state.isLiveTv) {
      // Live channels panel lives in Compose; C toggles it there.
      if (activeModal) closePlayerModal(true);
      send("keyboardLiveChannelsOrSources", 0);
    } else if (activeModal === "sources") {
      closePlayerModal(true);
    } else {
      sourceFilterId = "";
      openPlayerModal("sources");
      send("sources", 0);
    }
    return;
  }
  if (event.code === "KeyR") {
    event.preventDefault();
    if (activeModal === "quality") {
      closePlayerModal(true);
    } else if (state.showQuality) {
      renderQualityOptionList();
      openPlayerModal("quality");
    } else {
      // No selectable quality: runtime falls back to live channels.
      if (activeModal) closePlayerModal(true);
      send("keyboardQuality", 0);
    }
    return;
  }
  if (event.code === "KeyS") {
    event.preventDefault();
    if (activeModal === "subtitles") closePlayerModal(true);
    else openPlayerModal("subtitles");
    return;
  }
  if (event.code === "KeyE") {
    event.preventDefault();
    if (activeModal === "episodes") {
      closePlayerModal(true);
    } else {
      episodeStreamFilterId = "";
      openPlayerModal("episodes");
      send("episodes", 0);
    }
    return;
  }
  if (event.code === "KeyQ") {
    event.preventDefault();
    if (state.isLiveTv) {
      if (activeModal) closePlayerModal(true);
      send("keyboardLiveChannelsOrSources", 0);
    } else if (activeModal === "sources") {
      closePlayerModal(true);
    } else {
      sourceFilterId = "";
      openPlayerModal("sources");
      send("sources", 0);
    }
    return;
  }

  if (activeModal) {
    return;
  }

  if (event.code === "PageUp" || event.code === "PageDown") {
    event.preventDefault();
    send(event.code === "PageUp" ? "keyboardChannelNext" : "keyboardChannelPrevious", 0);
    return;
  }
  if (event.code === "Enter" && state.skipPromptVisible) {
    const activeEl = document.activeElement;
    if (!activeEl || activeEl.tagName === "BODY" || activeEl === root) {
      event.preventDefault();
      send("skipInterval", 0);
      return;
    }
  }
  if (event.code === "Enter" && !state.skipPromptVisible) {
    // Compose-path parity: Enter on the video toggles playback; Enter on a
    // focused button still activates that button natively.
    const activeEl = document.activeElement;
    if (!activeEl || activeEl.tagName === "BODY" || activeEl === root) {
      event.preventDefault();
      requestPlaybackState("setPlaybackStateQuiet", false);
      return;
    }
  }
  if (event.shiftKey && event.code === "KeyN") {
    event.preventDefault();
    send("playNextEpisode", 0);
    return;
  }
  if (event.code === "KeyB") {
    event.preventDefault();
    if (state.audioTracks && state.audioTracks.length > 0) {
      const currentIndex = state.audioTracks.findIndex(t => t.selected);
      const nextIndex = currentIndex >= 0 ? (currentIndex + 1) % state.audioTracks.length : 0;
      send("selectAudioTrack", trackIdValue(state.audioTracks[nextIndex]));
    }
    return;
  }
  if (event.code === "KeyV") {
    event.preventDefault();
    const isOff = !normalizeTracks(state.subtitleTracks).some(t => t.selected);
    if (subtitlesHidden && !isOff) {
      showHiddenSubtitles();
    } else if (isOff) {
      if (window.lastActiveSubtitle) {
        if (window.lastActiveSubtitle.kind === "builtIn") send("selectBuiltInSubtitleTrack", window.lastActiveSubtitle.index);
        else send("selectAddonSubtitle", window.lastActiveSubtitle.index);
      } else {
        const options = subtitleSelectionOptions();
        if (options.length > 0) {
          if (options[0].kind === "builtIn") send("selectBuiltInSubtitleTrack", options[0].index);
          else send("selectAddonSubtitle", options[0].index);
        } else if (state.subtitleTracks && state.subtitleTracks.length > 0) {
          send("selectBuiltInSubtitleTrack", state.subtitleTracks[0].index);
        }
      }
    } else {
      subtitlesHidden = true;
      send("subtitleVisibility", 0);
    }
    return;
  }
  if (event.code === "KeyG") {
    event.preventDefault();
    send("subtitleDelayDelta", -100);
    return;
  }
  if (event.code === "KeyH") {
    event.preventDefault();
    send("subtitleDelayDelta", 100);
    return;
  }
  if (event.code === "KeyM") {
    event.preventDefault();
    if (state.volumeLevel > 0) {
      preMuteVolumeLevel = state.volumeLevel;
      state.volumeLevel = 0;
    } else {
      state.volumeLevel = preMuteVolumeLevel > 0 ? preMuteVolumeLevel : 1.0;
    }
    syncVolumeControl();
    send("volumeChangeTemporary", state.volumeLevel);
    showPlayerToast(volumeToastLabel(0), { icon: state.volumeLevel > 0 ? "icon-volume" : "icon-volume-muted" });
    return;
  }
  if (event.code === "KeyO") {
    event.preventDefault();
    const style = state.subtitleStyle || {};
    const currentOpacity = Math.round((parseArgb(style.textColor).alpha / 255) * 100);
    if (currentOpacity > 50) {
      window.lastSubtitleOpacity = currentOpacity;
      send("subtitleTextOpacity", 50);
    } else {
      send("subtitleTextOpacity", window.lastSubtitleOpacity && window.lastSubtitleOpacity > 50 ? window.lastSubtitleOpacity : 100);
    }
    return;
  }
  if (event.code === "KeyP") {
    event.preventDefault();
    send("pictureInPicture", 0);
    return;
  }
  if (event.code === "KeyI") {
    event.preventDefault();
    const style = state.subtitleStyle || {};
    const currentOpacity = Math.round((parseArgb(style.textColor).alpha / 255) * 100);
    send("subtitleTextOpacity", Math.max(0, currentOpacity - 10));
    return;
  }
  if (event.shiftKey && event.code === "Comma") {
    event.preventDefault();
    const currentSpeedStr = String(state.playbackSpeedLabel || "1x");
    let currentIndex = pendingSpeedIndex !== null ? pendingSpeedIndex : speedOptions.findIndex(o => currentSpeedStr.startsWith(o.label.split(" ")[0]));
    if (currentIndex > 0) {
      pendingSpeedIndex = currentIndex - 1;
      window.clearTimeout(pendingSpeedTimer);
      pendingSpeedTimer = window.setTimeout(() => pendingSpeedIndex = null, 1000);
      queueSettingToast("speed");
      send("setPlaybackSpeed", speedOptions[pendingSpeedIndex].value);
    }
    return;
  }
  if (event.shiftKey && event.code === "Period") {
    event.preventDefault();
    const currentSpeedStr = String(state.playbackSpeedLabel || "1x");
    let currentIndex = pendingSpeedIndex !== null ? pendingSpeedIndex : speedOptions.findIndex(o => currentSpeedStr.startsWith(o.label.split(" ")[0]));
    if (currentIndex >= 0 && currentIndex < speedOptions.length - 1) {
      pendingSpeedIndex = currentIndex + 1;
      window.clearTimeout(pendingSpeedTimer);
      pendingSpeedTimer = window.setTimeout(() => pendingSpeedIndex = null, 1000);
      queueSettingToast("speed");
      send("setPlaybackSpeed", speedOptions[pendingSpeedIndex].value);
    }
    return;
  }
  if (event.code === "Slash" && !event.shiftKey) {
    event.preventDefault();
    pendingSpeedIndex = speedOptions.findIndex(o => o.value === 1.0);
    window.clearTimeout(pendingSpeedTimer);
    pendingSpeedTimer = window.setTimeout(() => pendingSpeedIndex = null, 1000);
    queueSettingToast("speed");
    send("setPlaybackSpeed", 1.0);
    return;
  }

  if (event.code === "Space") {
    if (isInteractiveControlTarget(event.target)) return;
    event.preventDefault();
    if (event.repeat) return;
    spacePressed = true;
    if (!canSpeedBoostStart()) return;
    clearSpaceHoldTimer();
    isSpaceBoosting = false;
    spaceHoldTimer = window.setTimeout(() => {
      isSpaceBoosting = true;
      startSpeedBoost();
    }, 220);
    return;
  }
  const command = shortcutCommandForEvent(event);
  if (!command) {
    return;
  }
  event.preventDefault();
  focusShortcutRoot();
  noteChromeActivity();
  if (command === "keyboardVolumeUp") {
    sendKeyboardVolume(1);
    return;
  }
  if (command === "keyboardVolumeDown") {
    sendKeyboardVolume(-1);
    return;
  }
  if (command === "keyboardToggle") {
    requestPlaybackState("setPlaybackStateQuiet", false);
    return;
  }
  if (command === "keyboardFineSeekForward") {
    fineSeek(true);
    return;
  }
  if (command === "keyboardFineSeekBack") {
    fineSeek(false);
    return;
  }
  if (command === "keyboardSeekBack" || command === "keyboardSeekForward") {
    // Held plain-skip used to send one exact seek per OS auto-repeat.
    // Route through the fine-seek coalescer (first seek immediate, repeats
    // accumulate into one trailing absolute seek per 250ms window); live /
    // unknown-duration keeps the relative command path.
    const forward = command === "keyboardSeekForward";
    const stepMs = Math.max(0, Number(forward ? state.skipForwardSeconds : state.skipBackwardSeconds) || 0) * 1000;
    if (!state.isLiveTv && stepMs > 0 && Number(state.durationMs) > 0) {
      fineSeek(forward, stepMs);
      return;
    }
  }
  showCommandToast(command);
  send(command, 0);
});

const overlayDirtyBridge = window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.overlayDirty;
if (overlayDirtyBridge) {
  let overlayDirtyQueued = false;
  const markOverlayDirty = () => {
    if (overlayDirtyQueued) return;
    overlayDirtyQueued = true;
    window.setTimeout(() => {
      overlayDirtyQueued = false;
      overlayDirtyBridge.postMessage(0);
    }, 0);
  };
  const isOverlayMutationVisible = record => {
    if (record.type === "attributes" &&
        record.oldValue === record.target.getAttribute(record.attributeName)) {
      return false;
    }
    if (record.type === "childList" &&
        record.addedNodes.length === 1 &&
        record.removedNodes.length === 1 &&
        record.addedNodes[0].nodeType === Node.TEXT_NODE &&
        record.removedNodes[0].nodeType === Node.TEXT_NODE &&
        record.addedNodes[0].data === record.removedNodes[0].data) {
      return false;
    }
    const node = record.type === "childList" ? record.target : record.target.parentElement;
    if (!node || typeof node.checkVisibility !== "function") return true;
    return node.checkVisibility({ opacityProperty: true, visibilityProperty: true });
  };
  new MutationObserver(records => {
    if (records.some(isOverlayMutationVisible)) markOverlayDirty();
  }).observe(document.documentElement, {
    subtree: true,
    childList: true,
    attributes: true,
    attributeOldValue: true,
    characterData: true,
  });
  [
    "transitionrun",
    "transitionend",
    "transitioncancel",
    "animationstart",
    "animationiteration",
    "animationend",
    "animationcancel",
    "load",
    "error",
    "scroll",
    "input",
    "focusin",
    "focusout",
    "pointerover",
    "pointerout",
    "pointerdown",
    "pointerup",
  ].forEach(type => document.addEventListener(type, markOverlayDirty, true));
  if (document.fonts) document.fonts.addEventListener("loadingdone", markOverlayDirty);
}

setProgress(0, 0, 0);
focusShortcutRoot();
render();
send("controlsReady", 0);
