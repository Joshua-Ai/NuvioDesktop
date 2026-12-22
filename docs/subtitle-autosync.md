# Subtitle AutoSync

Subtitle AutoSync compares an add-on subtitle with subtitle timing embedded in the
playing video. Confident results can correct a constant delay, frame-rate drift,
or the timing of individual cue groups. Failed analysis keeps the selected subtitle
and its timing.

The **Auto Sync Subtitle** switch (playback settings, after choosing a preferred
subtitle language) is **on by default**. Its tolerance and Thorough/Quick search
controls appear only while the switch is on. Tolerance keeps the original timing
when the whole-film correction is within the chosen 100–500 ms limit (default
300 ms); Off applies all confident corrections. Thorough search is off by
default, and performance mode forces the passive/Quick search at runtime
regardless of the saved choice, so a low-end machine is not kept busy matching.

## Platform paths

- **Desktop (mpv):** AutoSync runs against the mpv player
  (`AutoSyncMpvCoordinator`). When a video has no usable embedded subtitle
  timing, an **opt-in speech-recognition (ASR) fallback** can analyze audio
  on-device instead (`MpvSpotAudioSyncFallback`, `DesktopAsrModel` /
  `DesktopSpeechRecognizer`); it is not used unless enabled, and it does not
  upload audio.
- **Android:** the internal ExoPlayer path with HTTP(S) streams and subtitles
  its sidecar renderer supports. ASS/SSA selected with libass, external
  players, and iOS continue using their existing subtitle behavior.

## Behaviour

At startup, AutoSync can try other add-on subtitles in the same language. When the
user selects a subtitle manually, it checks only that subtitle. An automatic
replacement updates the subtitle selection but does not persist an automatic pick
as a new manual preference for later episodes.

Success is indicated by **Auto synced** on the selected subtitle card. Only failures
show toasts. Changing subtitles, selecting an embedded track, disabling subtitles,
manually adjusting delay, or leaving playback cancels pending analysis. Index
requests start only after an add-on subtitle is selected for AutoSync.

## Sources

- Mobile integration and retimer:
  [NuvioMobile-Reshaped](https://github.com/DavidVamaiotu/NuvioMobile-Reshaped/tree/5332f76a).
- Reviewed matcher, parser, sampled-reference handling, and UX behavior:
  [NuvioTV PR #3703](https://github.com/NuvioMedia/NuvioTV/pull/3703), head `613dbd2d`.

## Verification

Runtime behaviour on the desktop mpv/ASR paths is unverified until the port
compiles and runs; see `ENHANCED_PORT.md` for the overall status. Physical
checks still required include: AutoSync on/off with ordinary subtitle
selection and manual delay, a video without embedded subtitles (ASR fallback
opt-in), unsupported ASS/libass rendering, and cancellation when switching
subtitles or leaving the player.
