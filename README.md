<div align="center">

  <img src="https://nuvio.tv/assets/nuvio-app-logo-wordmark.webp" alt="Nuvio" width="320" />

  <p>
    A free, open-source media app for Windows, macOS, and Linux.
    <br />
    Bring your own sources. Nuvio turns them into a library with artwork, ratings, subtitles, and your place saved on every screen.
  </p>

  [Website](https://nuvio.tv) · [GitHub releases](https://github.com/NuvioMedia/NuvioDesktop/releases/latest) · [Support Nuvio](https://nuvio.tv/support)

</div>

## Get Nuvio Desktop

Download the latest build from [GitHub Releases](https://github.com/NuvioMedia/NuvioDesktop/releases/latest).

- Windows: MSI installer
- macOS: DMG installer
- Linux: DEB, RPM, Flatpak, or AppImage

Windows install notes: the MSI installs per-user (no administrator rights
needed) and bundles its own Java runtime, so you do not need to install Java.
It is **unsigned unless the release was built with MSI signing configured**
(and even then the inner exe/DLLs are unsigned), so Windows SmartScreen may
warn on first run — choose **More info → Run anyway** if you trust the
download. The
[Microsoft Edge WebView2 Runtime](https://developer.microsoft.com/microsoft-edge/webview2/)
must be present at runtime (it ships with current Windows 10/11; install the
Evergreen Runtime if the player overlay does not appear). There is no
bootstrapper in the MSI that installs it for you; on first run the app
detects a missing runtime and shows a one-time dialog linking to the
download instead of failing silently.

> **Enhanced port:** this tree may be the `enhanced-port` branch, which ports
> the desktop-relevant features of NuvioMobile-Enhanced into Nuvio Desktop.
> That port is **not** in the upstream GitHub releases above and, at the time
> of writing, the branch is local/unpushed. Desktop main code is
> compile-green (`:composeApp:compileKotlinDesktop`, 2026-12-21) and
> `desktopTest` passes (3,279 tests, 11 skipped, 2026-12-21), and runtime on Windows is
> unverified. See [ENHANCED_PORT.md](./ENHANCED_PORT.md) for what it
> contains and its known gaps. A plain clone of the upstream repository
> gets upstream's default branch, not the port; only clone with
> `-b enhanced-port` if that branch actually exists on the remote you are
> cloning from.
>
> **Prebuilt Windows build (Enhanced port):** once `enhanced-port` is
> pushed to a fork, run **Actions → "Windows prebuilt (Enhanced port)" →
> Run workflow** (`.github/workflows/windows-prebuilt.yml`). One run
> produces **both** the per-user MSI installer
> (`Nuvio-Enhanced-Windows-x64-<version>.msi`, no admin, no Java needed;
> unsigned, so SmartScreen: **More info → Run anyway**) **and** the
> portable zip (`Nuvio-Enhanced-Windows-x64-<version>-portable.zip` —
> unzip to a local folder and run `Nuvio.exe`), plus `README-FIRST.txt`
> and `SHA256SUMS.txt`, as a single downloadable artifact. No secrets are
> required (features needing API keys stay off without the optional
> `NUVIO_DESKTOP_LOCAL_PROPERTIES_BASE64` secret; see
> [ENHANCED_PORT.md](./ENHANCED_PORT.md#build-run-package)). **Do not
> accept in-app updates on this build** — the updater installs upstream
> Nuvio and would overwrite the Enhanced app; update by re-running the
> workflow.

## Features

Library and discovery over your own sources (addons, debrid, WebDAV, local
servers), with artwork, ratings, subtitles, downloads, Live TV (M3U/Xtream/
Stalker with EPG), tracking sync (Trakt, SIMKL, MDBList, AniList, WeTrakr,
PublicMetaDB), profiles, Discord Rich Presence over local IPC, and an mpv
player with adjustable skip time (3/5/10/15/30 s), HLS quality selection,
subtitle styling/AutoSync, Blu-ray/DVD disc-title picker, and
picture-in-picture on Windows/macOS. On the `enhanced-port` branch the
desktop code is compile-green but not yet runtime-verified (see the status
note above); its full feature list and honest status — including the
cast/backup/localization decisions — live in
[ENHANCED_PORT.md](./ENHANCED_PORT.md).

**Low-end hardware:** Settings → Advanced → **Performance mode**
(Auto/On/Off, per-device, never synced) scales caches, concurrency and
effects down for machines like a Surface Go 2 without overwriting your
saved preferences. Auto detects low-RAM/weak-CPU devices; override it if it
guesses wrong for yours.

## Build from source

### Prerequisites (all platforms)

- **JDK 25** — the build sets a Java 25 toolchain. CI uses **Temurin 25**;
  use that unless you know why you are not. This applies to running the app
  as well as packaging it, on every OS. Note two vendored modules
  (`vendor/compose-media-player/{mediaplayer,audioplayer}`) declare a
  **JDK 17 toolchain**; with the foojay resolver in `settings.gradle.kts`
  Gradle auto-provisions that second JDK on first build (a silent download,
  not an error) unless toolchain auto-download is disabled, in which case
  install a JDK 17 as well.
- **Git**, with network access on first build for dependency downloads.
- Use the Gradle wrapper in the repo root (`./gradlew` / `.\gradlew.bat`);
  do not substitute a system Gradle.

### Additional Windows prerequisites (run *and* package)

On Windows, even `:composeApp:run` builds the native player bridge, so all
of the following are needed just to run the app from source, not only to
package the MSI:

- **Visual Studio 2022** with the **"Desktop development with C++"**
  workload and a Windows SDK, x64. The build locates it via `vswhere.exe`
  and `vcvars64.bat`; the bridge compile fails without it.
- **Git LFS** installed (`git lfs install` once), because the bundled
  `libmpv-2.dll` and the rest of the Windows player runtime are LFS files.
- **The `nuget` CLI** on PATH, to fetch the **WebView2 SDK** — the bridge
  build hard-fails without `WebView2.h` / `WebView2Loader.dll.lib`.
- **WebView2 Runtime** installed, to actually run the player overlay.
- For the **MSI only**: **WiX Toolset 3.x** on PATH (jpackage's MSI backend
  requires it; CI's `windows-2022` image preinstalls it, a home machine
  usually does not have it).

### Optional: `local.properties` API keys

The build works without any keys, but some features are then silently
disabled because their credentials default to empty. To enable them, create
`local.properties` in the repo root (it is git-ignored; never commit real
values) with any of:

```properties
NUVIO_SUPABASE_URL=
NUVIO_SUPABASE_ANON_KEY=
NUVIO_SUPABASE_FALLBACK_URL=
TRAKT_CLIENT_ID=
TRAKT_CLIENT_SECRET=
TRAKT_REDIRECT_URI=
SIMKL_CLIENT_ID=
SIMKL_APP_NAME=
SIMKL_REDIRECT_URI=
MDBLIST_CLIENT_ID=
TMDB_API_KEY=
PREMIUMIZE_CLIENT_ID=
NUVIO_DISCORD_CLIENT_ID=
SENTRY_DSN=
SENTRY_DESKTOP_DSN=
```

Without them, the corresponding features do not work: Supabase-backed
account/sync, Trakt sign-in, SIMKL sign-in, MDBList integration, TMDB
enrichment, Premiumize, Discord Rich Presence (a default client id is
baked in; set this only to use your own Discord application), and Sentry
crash reporting (blank DSN = no reporting and no settings row, which is
the right default for a personal build). Redirect URIs and
`SIMKL_APP_NAME` (default `nuvio`) have working defaults and only need
setting for your own OAuth app registrations.
Release CI requires the Supabase, Trakt, and MDBList values; a personal
build does not. This list covers the feature-gating keys; the build also
reads a few cosmetic/URL keys (donations/contributions/supporters links)
and feature-endpoint keys (IntroDB/IMDb-ratings endpoints, where a blank
value disables the skip-segment/ratings feature) —
`composeApp/build.gradle.kts` is the full set.

### Clone

```bash
git clone https://github.com/NuvioMedia/NuvioDesktop.git
cd NuvioDesktop
```

(For the Enhanced port, see the note under
[Get Nuvio Desktop](#get-nuvio-desktop) — the branch is local/unpushed at
writing time, so there may be nothing to clone yet.)

### Run the app

```bash
./gradlew :composeApp:run
```

On Windows PowerShell, first materialize the LFS runtime and fetch the
WebView2 SDK (once per clone / SDK version), then run:

```powershell
git lfs pull --include="composeApp/src/desktopMain/native/windows/runtime/**" --exclude=""
nuget install Microsoft.Web.WebView2 -Version 1.0.4078.44 -OutputDirectory "$env:USERPROFILE\.nuget\packages" -DirectDownload -NonInteractive -NoCache
.\gradlew.bat :composeApp:run "-Pnuvio.webview2.dir=$env:USERPROFILE\.nuget\packages\Microsoft.Web.WebView2.1.0.4078.44"
```

### Package the app

Build a release package for the current host:

```bash
./gradlew :composeApp:packageReleaseDistributionForCurrentOS
```

On a Windows host that command builds the MSI and needs every Windows
prerequisite above (including WiX 3.x) — Windows builders should use the
explicit Windows flow below instead of treating the generic command as the
easy path.

Windows PowerShell:

```powershell
git lfs pull --include="composeApp/src/desktopMain/native/windows/runtime/**" --exclude=""
nuget install Microsoft.Web.WebView2 -Version 1.0.4078.44 -OutputDirectory "$env:USERPROFILE\.nuget\packages" -DirectDownload -NonInteractive -NoCache
.\gradlew.bat :composeApp:packageReleaseMsi "-Pnuvio.webview2.dir=$env:USERPROFILE\.nuget\packages\Microsoft.Web.WebView2.1.0.4078.44" "-Pcompose.desktop.packaging.checkJdkVendor=false" --no-configuration-cache
```

The MSI is written to
`composeApp\build\compose\release-msis\Nuvio-Windows-x64-<version>.msi`.
Note the Gradle/Kotlin daemon heap settings in `gradle.properties`
(Gradle 4608 MB + Kotlin daemon 2048 MB, sized down for low-end build machines)
still want a machine with RAM to spare; building on a desktop or in CI and
installing the MSI on low-memory machines such as a Surface Go 2 remains
the comfortable path. If you must build on a small machine, squeeze the
heaps further, e.g.:

```powershell
.\gradlew.bat :composeApp:packageReleaseMsi "-Dorg.gradle.jvmargs=-Xmx2g -Dfile.encoding=UTF-8" "-Pkotlin.daemon.jvmargs=-Xmx1g" --max-workers=2
```

(plus the `-Pnuvio.webview2.dir=…` property above). Expect this to be slow.

macOS:

```bash
./scripts/build-macos-release-dmgs.sh --package-only
```

macOS prerequisites beyond JDK 25 (Xcode Command Line Tools, and the
`NUVIO_MACOS_SIGNING_IDENTITY` / notarization environment variables the build
reads for signed release DMGs) are not fully documented here yet; the
desktop-release CI workflow is the reference.

Linux:

```bash
./gradlew :composeApp:packageReleaseDeb
```

Only the DEB command is documented here; CI also builds RPM, Flatpak, and
AppImage. Linux native dependencies are not fully documented here yet; the
desktop-release CI workflow is the reference.

The shared app is built with Kotlin Multiplatform and Compose Multiplatform.

## License

[GNU General Public License v3.0](./LICENSE)
