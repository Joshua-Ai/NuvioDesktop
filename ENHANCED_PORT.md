# Nuvio Enhanced → Nuvio Desktop port

This branch ports the desktop-relevant extra features of
[NuvioMobile-Enhanced](https://github.com/luqmanfadlli/NuvioMobile-Enhanced)
into [NuvioDesktop](https://github.com/NuvioMedia/NuvioDesktop), skipping
mobile-only features. It is a feature-by-feature merge, **not** a wholesale
overwrite of the shared code: Desktop's own adaptations (controller/gamepad
focus, hover previews, desktop navigation and scrollbars, system tray,
renderer settings, the native player overlay) are preserved and the Enhanced
features are adapted around them.

> **Status, honestly:** desktop main code is **compile-green** —
> `:composeApp:compileKotlinDesktop` BUILD SUCCESSFUL on 2026-12-21, and
> `desktopTest` **passes** (3,279 tests, 11 skipped, BUILD SUCCESSFUL 2026-12-21 sandbox),
> so there are no test pass/fail counts yet (see
> [Status labels](#status-labels)). That is not "released" and not
> runtime-verified: nothing here has been run on Windows / a Surface Go 2
> yet, and Android/iOS targets were not compiled. This document was written
> on 2026-12-21 while the port was still in flight and re-checked against
> the tree repeatedly the same day after audits found claims already stale
> (features that had since landed, performance-mode numbers that had been
> reversed, a backup decision that had since been taken). Where a claim
> could not be verified in the code, it is labelled **unverified**.

## Branch and provenance

- Branch: `enhanced-port`, based on Desktop `Dev` at `1e3982b`.
- Source: NuvioMobile-Enhanced, `enhanced` branch at `d9b8e52`.
- **Not pushed.** As of 2026-12-21, `enhanced-port` exists only locally;
  there is no upstream tracking branch. 22 commits sit on top of `Dev`
  (HEAD `cdc84d2` at that date: the eight checkpoint commits — resource
  union, build/CI/docs, commonMain, desktopMain, Android actuals, iOS
  actuals, tests, remaining — followed by audit-sweep, compile-fix and
  CI/docs commits). The Windows prebuilt workflow below therefore only
  becomes runnable once the branch is pushed to a fork.
  Where both apps defined the same resource, the Desktop version wins.
  File/string counts for that union in the porting notes disagree with each
  other (154 vs 168 files), so no count is relied on here.
- Target hardware note: a Microsoft Surface Go 2 (Pentium Gold 4425Y /
  Core m3-8100Y, 4–8 GB RAM, Intel UHD 615) is a first-class target. Heavy
  features are opt-in or gated by
  [performance mode](#surface-go-2--performance-mode).
- Upstreaming warning: upstream `CONTRIBUTING.md` forbids exactly this shape
  of change (new major features / dependency additions / large PRs without
  maintainer approval). Treat this as a personal fork unless the maintainers
  agree otherwise; do not expect it to be mergeable upstream as-is.

## Status labels

Every feature below carries one of these labels. They mean exactly what they
say — no more.

| Label | Meaning |
|---|---|
| **Implemented — static-checked** | The code is in the tree and was reviewed/grepped for consistency (call sites, storage, settings UI, sync payloads), Desktop main code compile-verified 2026-12-21 (see Build); runtime on Windows/Go 2 not yet verified. |
| **Compile-verified** | A Gradle build including the code succeeded. `:composeApp:compileKotlinDesktop` BUILD SUCCESSFUL 2026-12-21 (Gradle 9.4.1/Kotlin 2.5.0, sandbox mirror); desktopTest passes: 3,279 tests, 11 skipped; Android/iOS not compiled. |
| **Stub / partial** | Code exists but is incomplete, covers only some surfaces/paths, or is a placeholder that degrades gracefully. Called out explicitly wherever it applies. |
| **Already present** | Desktop already had the feature (sometimes in a better desktop-native form); it was not re-ported. |
| **Blocked** | Cannot work on desktop as-is (e.g. Widevine); the app detects it and explains instead of failing silently. |
| **Skipped — mobile-only** | Deliberately not ported; see the list near the end. |
| **Unverified** | Claimed by the porting notes or expected from the feature list, but not confirmed in the code when this document was written. Treat as "not done until proven otherwise". |

A note on the two player UIs: Desktop has a Compose player UI **and** a native
WebView overlay (`player-ui/controls.js`) fed from the same state. Player
features generally need wiring in both paths; where only one path is known to
be covered, that is noted.

---

## What was ported

### Home

*Implemented — static-checked, unless noted.*

- Hero trailer autoplay in the hero carousel — **already present** in Desktop
  (different repository); the carousel behaviour was kept.
- Watch party / watch-together — **already present** upstream in Desktop
  (including the desktop native player overlay, which Enhanced lacks); not
  re-ported. Only the Enhanced glass join card and a Settings search entry
  were added.
- Trailer start with sound, and trailer start delay (instant to 10 s), for
  both the home hero and the details hero.
- Hero style: Full-bleed or Card.
- Dynamic background tinted from the featured artwork's colours.
- Catalog accent underline.
- Cleaner Continue Watching cards: hide the title and/or the status badge.
- Smart hero framing (keeps the subject in frame when cropping artwork).
  Desktop now has a real backdrop sampler for it (staged downscale, capped
  sample size, per-URL cache, fallback alignment when sampling is not cheap)
  rather than the earlier null stub. Runtime behaviour on real artwork is
  still **unverified**.
- Accent gradient on more surfaces (settings/Profile Insights icons, Taste
  DNA, buttons, …). Partially verified — individual surfaces were not all
  audited for this document.
- Instant home: a cached home snapshot per profile (`HomeSnapshot`) so the
  home screen paints immediately on launch and refreshes behind it. The
  desktop entry point now actually calls `preloadSnapshot()` at startup
  (it previously had no callers); first-paint timing is **unverified**.
- Library icon on saved items.
- Episode shuffle — **already present** upstream in Desktop
  (`features/shuffle/`); not re-ported, listed so its absence elsewhere in
  this document is not read as "not scoped".
- Details & discovery (grouped here for brevity):
  - Episode navigator (search, jump to episode, sort options).
  - More Like This → View All paged grid, with generation-guarded loads and
    a sticky episode navigator (details batch landed; runtime unverified).
  - Icon action row on the details page (including external-link icon), a
    Download button under Play, download-season, and OMDb/rewatch wiring.
  - Progress bars on episode cards — **already present**.
  - Original-language artwork (logos/posters/backdrops) preference — added
    in the port; the details title now also switches to TMDB's original
    title when that preference is on. (An earlier draft of this document
    had this inverted.)
  - Budget and revenue in movie details.
  - In-app ratings 1–10 syncing to the connected providers (Trakt, SIMKL,
    MDBList, AniList, WeTrakr, PublicMetaDB rating providers are all
    registered in code) — see [Tracking](#tracking). Live sync against
    real accounts is **unverified**.

### Appearance

*Implemented — static-checked, unless noted.*

- App background from a photo or image URL (JPG/PNG/GIF/WebP). On desktop the
  background image works on its own; it does not require Glass UI.
- Glass UI (experimental): Dark / Balanced / Vivid presets. **Partial by
  design:** the glass backdrop is applied to navigation (top pill/sidebar),
  dialogs/popups, and the party join card — not to cards or sheets
  generally (settings copy says so). It is **off by default**; performance
  mode keeps the static pre-blurred slice (cheap) rather than removing it.
- Navigation default (unselected) icon colour + hex/picker, applied to the
  desktop top bar, sidebar, and floating nav; device-local like Enhanced.
  The liquid-glass effect sliders are **skipped as mobile-only** (iOS
  liquid-glass surface tuning; desktop glass uses the presets above).
- Custom interface font: import a `.ttf`/`.otf` (up to 10 MB) via a desktop
  file picker; remove to return to the default font.
- Accent/theme settings continue to work as before; new appearance settings
  are included in settings search and config transfer (see
  [Settings](#settings)).

### Player

*Implemented — static-checked, unless noted. Desktop already had a richer
keyboard shortcut set, buffered-range display, hold-to-speed, subtitle
transparency/shadow/custom fonts, per-device audio delay, and an
always-on-top picture-in-picture window (arguably better than the mobile PiP
button); those were kept, not re-ported.*

- **Adjustable skip/seek time: 3 / 5 / 10 / 15 / 30 seconds** (default 10 s).
  The 3-second option is a desktop-port addition. The setting applies
  consistently to the on-screen skip buttons, arrow keys, gamepad, and the
  native overlay's seek toast (`controls.js` reads the same values instead
  of a hardcoded 10 s).
- Tap/click-to-seek on the timeline.
- HLS stream quality chooser plus a quality indicator. Playback starts on the
  master playlist (mpv adapts) and only switches when you pick a quality;
  variants are resolved in the background via a temporary playlist. In
  performance mode the recommended (Auto) variant is capped by height.
- Playback info (video/audio details), including in the native controls.
- Volume boost past 100% and Night Mode audio (Light +6 dB / Medium +10 dB /
  Strong +15 dB). These existed as settings but were engine no-ops on
  desktop; they now share one mpv audio-filter (`af`) chain builder in the
  desktop bridge, so boost and Night Mode compose instead of overwriting
  each other. The chain is emitted as a single `lavfi=[...]` graph (an
  earlier version omitted the wrapper, which likely made it dead); there
  are unit tests for the generated strings, but audible effect in mpv is
  **unverified**.
- Subtitles: background per line, outline blur (coordinated with the existing
  shadow blur rather than fighting it), style preferences per device, and
  sync-by-ear (tap **Heard** / **Saw** to set the offset). Sync-by-ear is
  wired into the native overlay labels as well as the Compose UI.
- Anime4K upscaler + line sharpener via bundled GLSL shaders for desktop mpv
  (shader sets extracted at runtime). **Off by default, and forced off in
  performance mode** — a Surface Go 2's UHD 615 is not the place for CNN
  upscaling. Your saved preset is not overwritten; turning performance mode
  off restores it.
- Plain controls: hide glass backgrounds, skip buttons, and/or the Ends-at
  time.
- Title logo in the player instead of title text.
- Skip Intro timing offset.
- Skip buttons on the right, above Ends-at.
- Watched threshold setting (80–99%, default 90%). The completion threshold
  is read live from the setting (not a hardcoded 90% constant) in the
  watch-progress/tracking paths checked.
- Ended-early guard: don't mark something watched if the stream stops
  abruptly.
- Download speed shown while loading (from mpv's cache speed).
- Private viewing: no progress, history, or tracker sync for the session.
- Hebrew subtitle punctuation fix: ported from Enhanced's iOS
  `MPVSubtitleRtlFix` for desktop mpv/libass rendering
  (`SubtitleRtlFix.kt`, wired into the desktop subtitle cache/download
  path). Legacy-ordered Hebrew SRT/VTT files are rewritten; correctly
  authored files are left untouched. (An earlier draft listed this as
  skipped/iOS-only; that was wrong.)
- Live TV channels panel inside the player (see [Live TV](#live-tv)).
- Seek-bar thumbnails (preview frame while scrubbing): implemented
  end-to-end — Compose timeline (`seekpreview/SeekThumbnails.kt` plus a
  desktop generator), settings toggle, capped frame cache, and native
  overlay rendering. Real decode cost on low-end hardware is unverified.
- Customizable player buttons: toolbar layout model (choose/order/hide,
  alignment) with persisted settings, a settings dialog, and native
  overlay support.
- Movie recommendations card in the last 4 minutes: card, eligibility, and
  open/dismiss handling, including native-overlay events; the Compose card
  is suppressed on desktop in favour of the overlay path.
- Blu-ray/DVD disc titles: titles are read from mpv (`disc-title-list`, or
  edition-shaped entries on older builds — Matroska editions and HLS
  variants deliberately do not surface) with a picker panel wired into the
  player runtime (`PlayerDiscTitles.kt`).

### Live TV

*Implemented — static-checked, unless noted. This is an entire feature area
upstream Desktop did not have.*

- M3U playlists (including a desktop file picker for local playlists).
- Xtream provider (server URL + username + password), including Xtream
  VOD/series on-demand catalogs.
- Stalker Portal provider (portal URL + MAC, optional login).
- TV guide / EPG: XMLTV auto-detection plus custom `.xml` / `.xml.gz` URLs,
  now/next rows and a full guide. EPG and channel data are cached, with
  smaller cache caps in performance mode.
- Category search, and a sports section.
- Show/hide Live TV in navigation: the tab stays hidden until a source is
  configured.
- In-player channels panel for switching channels without leaving playback.
- HLS quality chooser for channels (same variant machinery as the player
  chooser, with live-specific rules: Auto stays on the adaptive master
  playlist with no claimed "recommended" height, and the performance-mode
  cap does not force a variant reload at the live edge; a capped variant
  can still be picked explicitly).
- DRM channels: local ClearKey key pairs from the playlist play through
  mpv's ClearKey path. Widevine / license-URL channels are **blocked** — see
  below.

### Streams

*Implemented — static-checked, unless noted.*

- Pinned sources: pin an addon/scraper to the top of the stream list, per
  profile.
- Stream list search bar (multi-term filter).
- Last-used badge on streams.
- Smart Streams: sorting (Best match / quality / size / addon order) and
  filters (resolution, HDR/DV, codec, audio, source, size, Instant-only;
  CAM hidden by default), "Play best for this device" with an explanation,
  device-aware ranking (hardware decoding, HDR support, memory, network),
  preferred-audio-language ranking, and a Smart auto-play selection mode.
  Desktop adaptation: the mobile-data logic is dropped (a desktop is not on
  a metered phone plan); ranking is monitor/device-based instead, and in
  performance mode recommendations are capped at 1080p so a Surface Go 2 is
  not handed a stream it cannot decode comfortably.
- Plugin scraping concurrency setting: how many plugin scrapers may run at
  once during a source search (1/2/3/5/10/unlimited, default 3, stored
  per-device on desktop). Performance mode caps the effective value at 2
  without overwriting the saved preference, and the search layer narrows
  further during playback (2 normally, 1 in performance mode); a session
  ceiling also bounds 10/unlimited so scrapers cannot outrun the desktop
  runtime.

### Library

*Implemented — static-checked, unless noted.*

- Library Calendar (release dates for ongoing series) — **already present**
  in Desktop as a full calendar route; the Enhanced inline panel was
  deliberately not ported on top of it.
- Cloud library as posters: debrid/WebDAV files matched to titles, with
  poster grid, filters, and fix-match for correcting wrong matches.
- Cloud files as a stream source.
- WebDAV servers in the cloud library (see also [Settings](#settings)).
  Performance mode crawls WebDAV shallower, slower, and with smaller
  response caps.
- WeTrakr, AniList, and PublicMetaDB as Library sources (see
  [Tracking](#tracking)).
- Local library status system (Plan to Watch / Watching / Completed /
  On Hold / Dropped tabs; `LibraryStatusAutomation.kt` plus rules/storage/
  sync moves items between statuses from watch/release state, and delta
  sync carries status), list management, display settings (view mode,
  sort, section/type/genre/year/watched facets), and Saved / Downloaded /
  Cloud / Servers modes.
- **Not ported:** release-info (year) hydration for saved posters missing
  it (stored value only; some tracker imports show no year), and the
  inline release-schedule panel (full calendar route instead, above).
- TorBox/Premiumize cloud lists — **already present**.

### Downloads

*Implemented — static-checked, unless noted. Basic downloads with `.part`
resume were already present.*

- Downloads settings page.
- Custom download location via a desktop folder picker.
- Queue policy: limits on concurrent downloads; performance mode forces one
  download at a time.
- Smart Downloads: auto-delete watched, auto-download next episode,
  same-release-group preference. Desktop adaptation: no Wi-Fi/mobile-data
  gating (see skipped list).
- Batch/season downloads with release details.
- Player-side hooks for Smart Downloads have landed: Smart triggers fire
  during playback (progress/enter/exit hooks in the player runtime), not
  only from the downloads screen.

### Tracking

*Implemented — static-checked, unless noted. Trakt/SIMKL sync and Discord
Rich Presence over local IPC were already present in Desktop; the mobile
Discord gateway/token approach was deliberately not ported — only the
settings granularity was.*

- AniList sync (progress, status, scores; Continue Watching + Library
  source). Sign-in is OAuth in the browser with a **paste-the-callback-URL
  fallback** for when the browser can't hand the redirect back to the app.
- WeTrakr sync (lists, history, ratings, scrobbles; Library source) with
  device-code sign-in.
- PublicMetaDB sync via API key (scrobbles, ratings, lists, history;
  Library source).
- Device-code sign-in sheet for Trakt and SIMKL.
- In-app ratings 1–10, adapted to Desktop's tracking interface
  (`TrackingRatingRecords`), syncing to the connected providers. A Trakt
  ratings provider is registered alongside SIMKL/MDBList/AniList/WeTrakr/
  PublicMetaDB (it was missing in an earlier draft of this document);
  live account sync is **unverified**.
- Discord Rich Presence settings granularity (what is shown), still over
  Desktop's native IPC — no account token involved. Includes hide-when-
  paused (clears presence while paused). **Desktop-only:** Android/iOS
  builds from this tree have no Discord presence at all (the mobile
  gateway/token flow was not ported), so the settings section is absent
  there — a deliberate regression vs Enhanced on mobile, not an oversight.
  The manager exposes a connection-status flow and a test-presence action
  for the settings UI; seek/duration changes and Live TV labelling do not
  yet update presence (publisher-side, known gap).
- Credential storage note: desktop credential-bearing stores use
  `DesktopStorage.secureStore` — AES-256-GCM at rest with the data key held
  by the OS (Windows DPAPI / macOS Keychain / Linux Secret Service,
  documented fallback file otherwise). That covers the new trackers
  (AniList, WeTrakr, PublicMetaDB), Trakt/SIMKL/MDBList, debrid, WebDAV,
  Live TV, TMDB/OMDb keys, addons/plugins, servers, usenet, and the
  Supabase session (migrated out of auth-kt's plaintext `java.util.prefs`
  copy, which is deleted on migration). Legacy plaintext in a secure store
  is re-encrypted in place on first load; if the OS key is unavailable,
  writes stay in memory for the session rather than falling back to
  plaintext on disk. (An earlier draft said these were stored
  unencrypted; secureStore landed after it was written.)

### Profiles

*Implemented — static-checked, unless noted.*

- Profile Insights: activity, library, and taste breakdowns (including Taste
  DNA). This is a large screen (~3,500 lines); treat its numbers as
  static-checked only until the app has actually run.
- Custom profile background via image URL.
- Profile-scoped settings generally: new per-profile settings (pinned
  sources, appearance, player, …) follow the existing profile sync payload
  conventions. The one deliberate exception is performance mode, which is
  per-device and never synced (see below).

### Settings

*Implemented — static-checked, unless noted.*

- Settings search covers the new settings (pages↔search parity verified
  across all 47 settings pages); config transfer (export/import, including
  the cross-app section-name dual-read) and profile settings sync were
  extended for the new keys. Residual sync-trigger gaps are specific
  (catalog-accent, hero-trailer, Continue Watching card style), not blanket.
- Backup, by decision: **credentials are never exported, with no opt-in
  exception** (Enhanced's `includeCredentials` precedent was deliberately
  not ported). The settings export is credential-scrubbed both ways, and a
  credential-free anonymous local-backup core exists
  (`AnonymousLocalBackup.kt`: scrubbed settings + identity-only library
  items + scrubbed collections, merge-on-restore) — but it has **no UI
  wiring yet**, so it is reachable only from code/tests, not from the app.
  See [Blocked / incomplete](#blocked--incomplete).
- DNS over HTTPS provider picker (Cloudflare / Google / AdGuard / Quad9, or
  system DNS). **Partial coverage, by design:** DoH applies to the OkHttp
  clients (including image loading). It does **not** cover Ktor CIO traffic,
  downloads, or mpv's own networking — those still resolve via system DNS.
  Do not treat the picker as "all app traffic is DoH".
- WebDAV server management for the cloud library.
- Plugin provider test tool.
- Performance mode control (Auto / On / Off) in Advanced settings — see the
  next section.
- Crash reporting (Sentry) is pre-existing upstream, not part of the port,
  but was hardened during it: events/breadcrumbs are scrubbed before send
  (URLs reduced to scheme+host, home paths/emails/tokens redacted),
  session tracking is off, opting out purges queued envelopes and
  survives sign-out, and fatal startup crashes are persisted and replayed
  on next launch if reporting is still on. It is **on by default** when a
  DSN is baked into the build (blank DSN = fully off, no settings row),
  with the toggle in Settings → Advanced; there is no first-run prompt
  yet. Native crashes (libmpv/JNI/WebView2) are **not** captured — only
  unhandled application errors. iOS has no Sentry.

---

## Cast / Chromecast / AirPlay scope

*Decision recorded 2026-12-21 (swarm3 cast audit); Android restored,
desktop JVM deliberately not supported in this port.*

- **Android (this repo's Android target): Chromecast restored** from
  Enhanced — `PlayerCastBridge.android.kt` + `PlayerCastOptionsProvider`,
  snapshot `castAvailable`/`castDeviceName`, `showCastDialog()`, cast button
  in the toolbar/legacy/fold layouts and the native-controls state, the
  `cast` toolbar/legacy-top button entries (self-hiding when no route is
  available), Play Services Cast + MediaRouter dependencies (androidMain
  only) and the manifest options-provider meta-data. Local playback pauses
  while a receiver session is connected and resumes at the receiver position
  when it ends. Needs a real Chromecast/Google TV device test; discovery on
  de-Googled builds degrades to no button via the Play Services availability
  guard.
- **Desktop JVM (Windows/macOS/Linux): no in-app cast, by decision.** Google
  ships Cast sender SDKs for Android/iOS/Chrome only; there is nothing to
  port. The cast button never appears on desktop (`castAvailable` is never
  set there). Use OS-level mirroring outside the app instead (Windows
  wireless display/Miracast, macOS AirPlay mirroring). **DLNA/UPnP and the
  unofficial Cast V2 protocol were considered and deferred**, not silently
  dropped: DLNA renderer codec/seek behaviour varies wildly per TV, and Cast
  V2 means owning mDNS discovery, TLS/protobuf, device-auth quirks and
  Windows firewall prompts with unmaintained JVM libraries. Either is a
  deliberate future feature (discovery on demand only, never a background
  poll — Surface Go 2), not part of this port.
- **Castability limits (inherited from Enhanced):** direct http(s) URLs
  only. Localhost/torrent-proxy, file, split-audio and ClearKey/DRM streams
  (the receiver has no keys) keep playing
  locally with a toast; making torrent streams castable would need a
  LAN re-hosting proxy with a per-session token (bind only while casting,
  range requests, never expose the raw torrent proxy). The default receiver
  cannot send custom headers (header-gated streams 403 and fall back
  locally) and offers no subtitle/audio track selection or next-episode
  queue while casting. Live streams are sent as `STREAM_TYPE_LIVE`. Signed
  stream URLs are handed to the receiver as-is, as Cast requires. Private-LAN
  and cleartext http URLs are castable as-is, so tapping cast can make the
  receiver fetch a LAN address supplied by an addon stream.
- **AirPlay: absent in both repos** (no regression). iOS may get system
  audio routing from AVPlayer; there is no in-app AirPlay route picker on
  iOS or macOS, and mpv on macOS cannot do in-app AirPlay video. Labelled
  not-supported rather than implying parity.

## Keyboard shortcuts

Desktop shortcuts are listed in-app: press `?` or `F1` anywhere (including
the player overlay) for the help dialog, generated from
`DesktopShortcutHelp` with the overlay modal kept in sync by test. The
Compose-focus and native-overlay player layers implement the same binding
table (panel keys toggle, `T`/`C`/`R`/`PageUp`/`PageDown` included);
toggle keys ignore auto-repeat, plain letters require no Shift, and
modified arrows/Space/Enter are not stolen from text editing. `Ctrl+F`
aliases search, `Alt+Left` is back. Hold-Space speed boost remains
overlay-only; Backquote cycles speed in the Compose layer and opens the
speed modal in the overlay.

## Surface Go 2 / performance mode

Performance mode exists so the Enhanced feature set doesn't make a low-end
machine (the reference device is a Surface Go 2: Pentium Gold 4425Y /
Core m3-8100Y, 4–8 GB RAM, Intel UHD 615) feel worse than stock Desktop.

**Setting:** Advanced settings → Performance mode: **Auto** (default),
**On**, or **Off**. It is stored per-device, is not profile-scoped, and is
never synced — your desktop and your Surface Go 2 can disagree, correctly.

**Auto detection** is a conservative heuristic over total RAM and CPU thread
count (no model-name sniffing):

- ≤ ~8.5 GiB total RAM counts as low-end on its own (the slack covers how
  vendors/OSes report an "8 GB" machine), so both 4 GB and 8 GB Surface Go 2
  models trigger it.
- ≤ 4 hardware threads with ≤ 12 GiB RAM also counts, catching weak-CPU
  machines whose RAM was upgraded.
- If total RAM can't be read, it falls back to JVM heap cap + thread count.
- Detection failure of any kind falls back to "not low-end" and never blocks
  startup. The settings page tells you whether Auto detected this device as
  low-end, and you can always override with On/Off.

**Design principle: invisible optimizations first, visible-effect reduction
last.** Performance mode is an *effective-value layer*: it scales features
down at read time and **never overwrites your saved preferences**, so turning
it off restores your previous behaviour exactly. The levers are pulled in
this order:

1. **Invisible (no visual change):** smaller caches (desktop image memory
   cache 128 MB vs 256 MB; the image *disk* cache deliberately stays at
   512 MB — disk is cheap and evicting it only buys re-downloads; smaller
   app-file cache; Live TV channel/EPG cache caps roughly halved;
   artwork-colour cache 64 vs 256 entries), fewer concurrent requests
   (image dispatcher 64/16 → 16/6, connection pool 16 → 6), lower
   background concurrency (cloud metadata, AniList/PublicMetaDB lookups,
   WebDAV crawl depth/requests), one download at a time, smaller
   instant-home snapshot, memory-relief pass when the mode turns on.
2. **Near-invisible (same look, cheaper pixels):** TMDB backdrop
   *originals* capped at w1280 (not w780 — that visibly softened the hero
   for negligible saving, so it was reversed); Smart Streams / HLS Auto
   recommendations capped (1080p / height cap) so playback stays within
   hardware-decode comfort; hero/hover trailers stay **on** but capped
   (720p hero / 480p hover) rather than gated off.
3. **Visible effects, only as the last lever:** dynamic artwork wash /
   glass / app-background effects use their cheap dispatched variants,
   rating-star idle twinkle off, Anime4K forced off. Glass UI is off by
   default for everyone and should stay off here.

(An earlier draft described the pre-reversal behaviour — w780 backdrops,
wash forced off, trailers gated, 80/256 MB caches. That is no longer what
the code does; the keep-the-beauty policy won those trade-offs.)

Most gates apply live when you toggle the setting. The exception is the
desktop image loader's cache/concurrency caps, which are read once when the
loader is built — those apply on next launch.

---

## Desktop adaptations (where the port deliberately differs from mobile)

- **No wholesale merge.** Desktop's controller focus, hover previews, desktop
  nav/scrollbars, tray, and renderer settings win over the mobile equivalents
  wherever they conflict.
- **Two player UIs kept in sync.** Features are wired into both the Compose
  player and the native `controls.js` overlay (e.g. skip-seconds toast,
  sync-by-ear labels, playback info), not just one.
- **File/folder pickers** instead of mobile document pickers: custom download
  location, custom interface/subtitle fonts, local M3U playlists, app
  background image.
- **Smart Streams without mobile-data logic**; ranking is based on the
  monitor/device and network instead.
- **Smart Downloads without Wi-Fi-only gating.**
- **Discord Rich Presence via Desktop's native IPC**, with Enhanced's
  settings granularity; the mobile gateway/token flow was not ported.
- **AniList OAuth with a paste-callback fallback**, because a desktop browser
  redirect can't always reach the app.
- **Library Calendar kept as Desktop's full route**; the mobile inline panel
  was not layered on top.
- **Glass UI on a subset of surfaces, off by default**, and app background
  usable without glass.
- **Performance mode** (above) has no mobile equivalent in this form; it is
  the desktop answer to "Enhanced, but on a Surface Go 2".
- **Skip time includes a 3-second option** (3/5/10/15/30 s), requested for
  desktop use.

## Skipped — mobile-only

Deliberately not ported:

- Notch / rounded-corner avoidance.
- iOS Liquid Glass tab bar, floating bottom nav, blurred bottom sheets, and
  other iOS look-and-feel items (Skia animated-artwork tweaks, bundled CJK
  font fix, subtitles/Dolby Vision in iOS PiP).
- Swipe gestures and gesture readouts (seek/volume/brightness), Swipe to Seek.
- Biometric unlock for PIN-locked profiles.
- Android external-player picker ("any Android app as external player") and
  the Android mini-player floating window. (Partial: desktop has an
  always-on-top PiP window on Windows/macOS only — Linux has no PiP, and
  there is no docked mini-player, so you cannot browse inside Nuvio while
  it plays; the main window shows a placeholder until PiP is restored.)
- Wi-Fi-only / mobile-data toggles for downloads and streams.
- iOS background downloads, legacy download mode, keeps-playing-behind-
  Notification-Center / on-audio-device-change quirks.
- Phone/tablet-only layouts, including "more posters per row in landscape"
  and the tablet floating nav bar / nav-bar position. Desktop already has
  its own navigation layout settings.
- Anime4K motion smoothing to 60 fps (iOS preset); the desktop port is the
  GLSL shader set only.

## Blocked / incomplete

- **Widevine / license-server DRM: blocked.** Desktop playback is mpv-based
  and has no Widevine CDM, so Widevine and license-URL DRM streams (notably
  Live TV channels) cannot play. The playlist DRM info is parsed, and
  launching such a channel shows a clear "not supported on desktop" message
  instead of a cryptic failure. Channels/streams carrying **local ClearKey
  key pairs** do play, through mpv's existing ClearKey path. There is no
  workaround in this port; adding a CDM is out of scope.
- **Compile + desktop tests green.** `:composeApp:compileKotlinDesktop`
  and `:composeApp:desktopTest` succeeded on 2026-12-21 in the sandbox
  (3,279 tests, 11 skipped; executor crash was an IPv4/IPv6 sandbox
  mismatch, fixed via test JVM IPv4 flag). CI remains the Windows gate. Runtime on
  Windows / Surface Go 2 is likewise unverified — "implemented" above
  means *in the tree, static-checked, and included in the green desktop
  compile*, not *proven to run*.
- **Android/iOS targets: not compile-checked.** The shared code keeps
  Android/iOS `actual`s for the new `expect`s (copied/adapted from Enhanced),
  but they could not be compiled in the porting environment (no Android SDK
  / Xcode). Desktop is the target of this branch; treat the mobile targets
  as best-effort until CI says otherwise.
- **Known issues not yet covered above** (re-swept 2026-12-21 against the
  final2 audits): playback-lag/memory-relief wiring and the Trakt
  scrobble/preparePlayback/refresh contract have landed (steady-state
  performance and live sync still runtime-unverified); profile PIN/switch
  reload and profile-deletion inheritance are fixed.
- **Localization: English fallback, translation pass deferred.** The base
  `values/` resources hold 4,795 strings; per-locale coverage lags by
  roughly 750–3,450 missing strings depending on locale (median ~1,950;
  best: Indonesian/Traditional Chinese/Portuguese-BR, worst: German).
  Missing strings fall back to English at runtime rather than breaking,
  and translating the port's new strings was explicitly not a blocker for
  this branch — but non-English locales will show a lot of English until
  a translation pass happens. (The gap is not all port-added; upstream
  locales already lagged.)
- **Glass UI:** subset of surfaces only, experimental, off by default.
- **DoH coverage:** OkHttp clients only; CIO/downloads/mpv excluded — see
  [Settings](#settings).
- **Settings sync-trigger gaps** remain for specific keys (hero-trailer,
  Continue Watching card style; catalog-accent sync has landed);
  search/config-transfer coverage itself is complete — see
  [Settings](#settings).
- **Full backup: decided — credentials are never exported.** The settings
  export file is deliberately *not* a full backup: it excludes
  library/watch data, addons, collections, Live TV sources,
  WebDAV/media-server credentials, trackers and the account itself, and
  credentials are scrubbed both ways. There is no credential-bearing
  backup and no opt-in to create one (Enhanced's `includeCredentials`
  precedent was deliberately not ported; addon manifest / playlist URLs
  are treated as credential-bearing). What exists instead is the
  credential-free anonymous local-backup core
  (`AnonymousLocalBackup.kt`): scrubbed settings, identity-only library
  items (URLs dropped) and scrubbed collections, merge-on-restore,
  collections only into an empty local set. **It is not wired into the
  settings UI yet**, so today signed-in users restore via account sync
  and anonymous users still lose local-only data on reinstall (the export
  copy warns about this honestly) until that UI lands. Watch
  progress/watched history and library status fields are not in the
  backup either (no bulk merge/import API exists for them yet). Known
  smaller gaps in neither file nor sync: cloud fix-match overrides,
  per-show shuffle settings, ratings preferences.
- **Rewatch / OMDb:** rewatch actions/marks and OMDb ratings settings are
  in the tree (*implemented — static-checked*); live behaviour against
  real accounts/libraries is **unverified**.
- **Chromecast/cast:** Android restored; no desktop JVM cast sender —
  see [Cast / Chromecast / AirPlay scope](#cast--chromecast--airplay-scope)
  for the recorded decision and deferred DLNA/Cast V2 options.
- **What's New:** in the tree (`features/whatsnew/`, prompt host +
  screen + seen-store) — *implemented — static-checked*, runtime
  **unverified**.
- **Episode release notifications:** desktop implementation exists via an
  AWT tray icon/balloon, **Windows only** (macOS/Linux report unsupported
  honestly), and only while the app is running (including hidden to
  tray) — there is no OS scheduler behind it. Same-day catch-up after a
  missed trigger is persisted/deduped. Reachable from desktop Settings on
  Windows (`notificationsEnabled = isWindowsDesktop` in
  `AppFeaturePolicy.desktop.kt`). *Stub / partial* by platform, not
  by omission.

---

## Build, run, package

The canonical build/run/package instructions live in
[README.md](./README.md) — prerequisites (JDK 25 Temurin on every OS; on
Windows also Visual Studio 2022 C++ workload, Git LFS, the `nuget` CLI +
WebView2 SDK, WiX 3.x for the MSI, and the WebView2 Runtime to run),
optional `local.properties` API keys, and the exact Windows run/MSI
commands. They are deliberately not duplicated here: an earlier draft of
this section documented a bare `packageReleaseMsi --rerun-tasks` command
that fails on a fresh Windows machine and contradicted the README.

**Prebuilt Windows build (no local toolchain):**
`.github/workflows/windows-prebuilt.yml` ("Windows prebuilt (Enhanced
port)", manual `workflow_dispatch` only) produces **both** deliverables in
one run on `windows-2022`: the per-user MSI
(`Nuvio-Enhanced-Windows-x64-<version>.msi`) **and** the portable zip
(`Nuvio-Enhanced-Windows-x64-<version>-portable.zip`, unzip and run
`Nuvio.exe`, no Java needed), plus `README-FIRST.txt` and
`SHA256SUMS.txt`, uploaded as one artifact (30-day retention). It
optionally gates on CI first (`run_tests`, default on), verifies the
portable image contains the native DLLs and bundled JRE, and smoke-tests
that the unzipped app opens a window. **No secrets are required**; the
optional `NUVIO_DESKTOP_LOCAL_PROPERTIES_BASE64` secret bakes API keys in
(extractable from the artifact — keep the fork private if used), and
without it the corresponding features stay off. The MSI is unsigned
(SmartScreen: More info → Run anyway). **Do not accept in-app updates on
this build** — the updater points at upstream NuvioMedia/NuvioDesktop and
would overwrite the Enhanced app; update by re-running the workflow. The
branch is not pushed yet, so this runs once `enhanced-port` is on a fork.

Two port-specific notes on top of the README flow:

- The Gradle wrapper is Gradle 9.4.1, required by the Android Gradle Plugin
  version in the catalog. Use `./gradlew` / `.\gradlew.bat`; don't
  substitute a system Gradle.
- Network access is needed on first build for dependency downloads, plus
  the desktop native-player bridge artifacts the build fetches.
- Tests/CI, as of 2026-12-21: ~3,100 `@Test`s in `commonTest` +
  `desktopTest` alone (~3,800 across all targets), desktop main compile green 2026-12-21; desktopTest passes (3,279 tests, 11 skipped, 2026-12-21). CI
  (`.github/workflows/ci.yml`) is a merged compile + test workflow
  (`compileKotlinDesktop` + `desktopTest` incl. `commonTest`, plus a
  separate player-ui job for `controls.js`; release packaging and the
  windows-prebuilt workflow gate on it via `workflow_call`);
  `androidHostTest` /
  `androidFullHostTest` and `iosTest` have no CI job yet.
  `desktop-release.yml` additionally has optional MSI signing and an
  install/launch smoke test.

### Kotlin 2.5.0 bump — read this before merging

This branch bumps the Kotlin version in `gradle/libs.versions.toml` from
**2.4.10 → 2.5.0** (and adds two dependencies: `kotlinx-datetime` 0.8.0, and
`io.github.kyant0:backdrop` 2.0.1, which was added for Glass UI but is
currently **unused** — glass is hand-rolled/Haze and no `kyant` usage was
found in the tree; it is a candidate for removal).

Why: in the porting environment, the Kotlin 2.4.10 Gradle plugin failed to
apply under the required Gradle 9.4.1 (`KotlinDependenciesImpl` decoration /
abstract `getApi()`), reproduced on JDK 21 and 25, with and without
configuration cache. A minimal Kotlin Multiplatform project on Kotlin 2.5.0
applied cleanly on the same Gradle. Compatibility tables also line up:
Kotlin 2.4.10 supports AGP up to 9.1.0 while this repo is on AGP 9.2.0;
Kotlin 2.5.0 supports AGP up to 9.4.1 / Gradle up to 9.8.1.

Caveats, honestly:

- The failure may be specific to the porting sandbox (CI already builds
  `Dev` with the 9.4.1 wrapper + JDK 25). The bump was made to get compile
  verification moving, and it is a **separate, revertible logical change** —
  if CI is green on 2.4.10 with the port applied, reverting the version line
  is a one-line change.
- Conversely, if the bump stays, it should be validated by a full CI run
  (all desktop OSes + Android) before release, since a Kotlin minor bump can
  shift Compose compiler behaviour.

### A note on the porting environment

The port was developed in a sandbox where the Gradle daemon could not reach
the network normally, so dependencies were prefetched through a local file
repository and heap sizes were overridden down from the project's defaults
(`gradle.properties` now asks for a 4608 MB Gradle heap / 2048 MB Kotlin
daemon / 4608 MB Kotlin/Native heap, sized down from the earlier
12 GB / 8 GB / 16 GB for low-end build
machines; on a Surface Go 2-class machine you may still want the further
overrides in the README packaging section). None of that is part of
the branch — on a normal development machine, the README flow is all you
need. The JDK 17 toolchain requirement is real but narrow: the vendored
`vendor/compose-media-player/{mediaplayer,audioplayer}` modules declare
`jvmToolchain(17)`, and the foojay resolver in `settings.gradle.kts`
auto-provisions that second JDK on first build (README prerequisites now
say so). Desktop main has since compiled green in that
sandbox; the first ordinary CI run and the first Windows packaging run
remain real milestones for this branch, not formalities.

---

*Sources for this document: the Enhanced feature list
(`nuvio-enhanced-features-for-desktop.md`), the porting notes
(`PORTING_NOTES.md`, outside the repo), and direct inspection of the
`enhanced-port` working tree on 2026-12-21. Items that could not be confirmed
in code are labelled unverified rather than repeated from the notes.*
