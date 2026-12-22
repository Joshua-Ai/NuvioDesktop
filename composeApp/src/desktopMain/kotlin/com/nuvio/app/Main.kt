package com.nuvio.app

import co.touchlab.kermit.Logger
import com.nuvio.app.features.autosync.AutoSyncPreferencesDesktop
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.awt.SwingWindow
import androidx.compose.ui.configureSwingGlobalsForCompose
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import com.nuvio.app.core.DesktopIdleGc
import com.nuvio.app.core.logging.LoggingConfig
import com.nuvio.app.core.ui.AppPresenceState
import com.nuvio.app.core.ui.PresenceSnapshot
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.NuvioToastSeverity
import com.nuvio.app.core.window.DesktopTrayOwner
import com.nuvio.app.core.window.shouldHideWindowToTray
import com.nuvio.app.core.window.shouldPausePlaybackOnHideToTray
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.deeplink.handleAppUrl
import com.nuvio.app.features.addons.registerDesktopUrlProtocols
import com.nuvio.app.core.diagnostics.SentryInitializer
import com.nuvio.app.core.storage.DesktopJnaBootstrap
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.ProvideDesktopWindowInsets
import com.nuvio.app.core.ui.platformTouchScroll
import com.nuvio.app.features.discordrpc.DiscordPresenceManager
import com.nuvio.app.features.home.HomeRepository
import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.plugins.configureDesktopQuickJsLibrary
import com.nuvio.app.features.player.PlatformPlayerSurface
import com.nuvio.app.features.player.PlayerCommand
import com.nuvio.app.features.player.PlayerControllerBridge
import com.nuvio.app.features.player.desktop.DesktopPlayerPictureInPicture
import com.nuvio.app.features.player.desktop.DesktopAppFullscreenController
import com.nuvio.app.features.player.desktop.DesktopHostOs
import com.nuvio.app.features.player.desktop.DesktopWindowGeometry
import com.nuvio.app.features.player.desktop.DesktopWindowModeStorage
import com.nuvio.app.features.player.desktop.desktopPrimaryWorkArea
import com.nuvio.app.features.player.desktop.NativePlayerBridge
import com.nuvio.app.features.player.desktop.applyNativeDesktopWindowChrome
import com.nuvio.app.features.player.desktop.configureMacosWindowBeforePeer
import com.nuvio.app.features.player.desktop.installDesktopAppFullscreenShortcuts
import com.nuvio.app.features.player.desktop.macosTitleBarDoubleClick
import com.nuvio.app.features.player.desktop.MacosAppMenuBar
import com.nuvio.app.features.player.desktop.preloadNativePlayerBridgeAsync
import com.nuvio.app.features.player.desktop.registerDesktopAppFullscreenToggle
import com.nuvio.app.features.player.desktop.trackMaximizedBoundsForCurrentScreen
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.settings.AppIconOption
import com.nuvio.app.features.settings.AppIconRepository
import com.nuvio.app.features.settings.DesktopTraySettings
import com.nuvio.app.features.settings.LocalAppIconPreview
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.nuvio.app.features.settings.WindowsAppShortcutIconUpdater
import com.nuvio.app.features.settings.applyDesktopRendererPreference
import com.nuvio.app.features.settings.transparentPreviewResource
import com.nuvio.app.features.settings.windowIcons
import com.nuvio.app.features.settings.windowsIconPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.awt.Dimension
import java.awt.Image
import java.io.IOException
import javax.imageio.ImageIO
import java.awt.Color as AwtColor
import javax.swing.JComponent
import javax.swing.SwingUtilities
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.desktop_tray_install_failed
import nuvio.composeapp.generated.resources.desktop_tray_open
import nuvio.composeapp.generated.resources.desktop_tray_quit

private val NuvioDesktopNativeBackground = AwtColor(0x0D, 0x0D, 0x0D)
private const val MacosDarkAquaAppearance = "NSAppearanceNameDarkAqua"
private val log = Logger.withTag("DesktopMain")

@OptIn(ExperimentalComposeUiApi::class)
fun main(args: Array<String>) {
    val smokePlayerUrl = (
        System.getProperty("nuvio.desktop.smokePlayerUrl")
            ?: System.getenv("NUVIO_DESKTOP_SMOKE_PLAYER_URL")
        )
        ?.takeIf { it.isNotBlank() }
    // Single-instance gate first, before logging/Sentry/JNA/native/profile
    // loads and before URL-protocol registration: a second launch (shortcut
    // while the first instance is in the tray, or a nuvio://stremio://
    // browser click) forwards its URLs to the running instance — which owns
    // the pending auth state and current profile — and exits, instead of
    // duplicating the whole process and clobbering shared stores. The
    // bypass keeps dev runs and the smoke harness from forwarding into an
    // installed instance. If the gate cannot be established we still start
    // (see DesktopSingleInstance) rather than eating the user's click.
    val gate = DesktopSingleInstance.acquire(
        args = args,
        allowMultipleInstances = smokePlayerUrl != null ||
            System.getenv("NUVIO_ALLOW_MULTIPLE_INSTANCES") == "1" ||
            System.getProperty("nuvio.allowMultipleInstances") == "true",
    )
    if (gate is DesktopInstanceGate.ForwardedToPrimary) {
        System.err.println("Nuvio is already running; forwarded this launch to it.")
        return
    }
    DesktopSingleInstance.setForwardedLaunchHandler { urls ->
        surfaceMainWindow()
        urls.forEach(::handleAppUrl)
    }
    // Warn floor by default so debug/info log lambdas are never evaluated
    // (scrub/P2P hot paths included); NUVIO_DEBUG=1 or -Dnuvio.debug=true
    // keeps Debug for terminal debugging. In-app capture lowers it live.
    LoggingConfig.install(
        verboseOverride = System.getenv("NUVIO_DEBUG") == "1" ||
            System.getProperty("nuvio.debug") == "true",
    )
    if (gate is DesktopInstanceGate.Fallback) {
        log.w {
            "Single-instance gate unavailable (${gate.reason}); " +
                "starting as an additional instance"
        }
    }
    // On Linux, initialize GTK BEFORE AWT/Compose/Skia to prevent GdkDisplayManager
    // type registration conflict (Skiko partially loads GDK without full GTK init).
    // That is the one platform where the native bridge must load synchronously
    // pre-window; on Windows/macOS it loads in the background after the window
    // is composed (see the deferred startup effect below), so the ~110 MB
    // libmpv payload no longer blocks first frame.
    if (System.getProperty("os.name", "").lowercase().contains("linux")) {
        runCatching {
            NativePlayerBridge.ensureLoaded()
            NativePlayerBridge.initGtkEarly()
        }
    }
    applyDesktopRendererPreference()
    // Only the buffering crash handler goes in pre-window; the full Sentry SDK
    // init (settings read + SDK class loading) is deferred to after the window
    // exists, and buffered startup crashes are replayed then.
    SentryInitializer.installEarlyCrashBuffer()
    // Both are stamp-versioned existence checks now (jar size+CRC, no byte
    // reads/hashes, pruning on a delayed background thread), so they stay
    // synchronous: JNA/QuickJS system properties must be set before first use.
    DesktopJnaBootstrap.configure()
    configureDesktopQuickJsLibrary()
    configureDesktopChrome()
    configureLinuxSwingGlobalsBeforeAwt()
    installDesktopOpenUriHandler()
    registerDesktopUrlProtocols()
    handleDesktopLaunchArgs(args)
    // Load cached profile data synchronously so the profile color is available
    // on the very first Compose frame (matching Android's SharedPreferences behavior).
    ProfileRepository.loadCachedProfiles()
    AppIconRepository.ensureLoaded()
    // Only installs persistence lambdas (cheap, and player/settings reads must
    // never race it), so this stays synchronous. Everything deferrable --
    // native player preload, Sentry init, Discord presence, instant-home
    // snapshot -- starts from the window's LaunchedEffect below.
    AutoSyncPreferencesDesktop.initialize()

    application {
        val appIconState by AppIconRepository.state.collectAsState()
        val closeToTrayEnabled by DesktopTraySettings.closeToTray.collectAsState()
        val trayInstalled = remember { mutableStateOf(false) }
        val mainWindow = remember { mutableStateOf<ComposeWindow?>(null) }
        val trayOpenLabel = stringResource(Res.string.desktop_tray_open)
        val trayQuitLabel = stringResource(Res.string.desktop_tray_quit)
        val trayInstallFailedLabel = stringResource(Res.string.desktop_tray_install_failed)
        val wasFullscreenOnLastExit = remember { DesktopWindowModeStorage.loadWasFullscreen() }
        val wasMaximizedOnLastExit = remember { DesktopWindowModeStorage.loadWasMaximized() }
        val savedGeometry = remember { DesktopWindowModeStorage.loadWindowedGeometry() }
        val primaryWorkArea = remember { desktopPrimaryWorkArea() }
        val restoresMaximizedWindowPlacement = DesktopHostOs.current != DesktopHostOs.MACOS
        val windowedPlacement = if (restoresMaximizedWindowPlacement && (wasMaximizedOnLastExit != false || savedGeometry == null)) {
            WindowPlacement.Maximized
        } else {
            WindowPlacement.Floating
        }
        val initialPlacement = if (wasFullscreenOnLastExit && DesktopHostOs.current != DesktopHostOs.WINDOWS) {
            WindowPlacement.Fullscreen
        } else {
            windowedPlacement
        }
        val windowState = rememberWindowState(
            // Default size clamped to the primary work area (macOS first
            // launch on a small display opened taller than the screen).
            width = savedGeometry?.width?.dp
                ?: minOf(1280, primaryWorkArea?.width ?: 1280).dp,
            height = savedGeometry?.height?.dp
                ?: minOf(820, primaryWorkArea?.height ?: 820).dp,
            position = savedGeometry?.let { WindowPosition.Absolute(x = it.x.dp, y = it.y.dp) }
                ?: WindowPosition.PlatformDefault,
            // Windows fullscreen is emulated natively (see DesktopAppFullscreenController)
            // rather than driven by WindowPlacement, so it's restored separately below.
            placement = initialPlacement,
        )
        val fullscreenController = remember { DesktopAppFullscreenController(windowedPlacement) }
        val quitApplication = {
            P2pStreamingEngine.shutdown()
            DiscordPresenceManager.shutdown()
            SentryInitializer.close()
            exitApplication()
        }
        val closeApplication = {
            val window = mainWindow.value
            if (
                window != null &&
                shouldHideWindowToTray(
                    closeToTrayEnabled = closeToTrayEnabled,
                    trayIconInstalled = trayInstalled.value && DesktopTrayOwner.isCloseToTrayInstalled,
                )
            ) {
                // Pause before hiding so mpv does not keep decoding and
                // rendering invisibly in the tray. Presence is the playing
                // signal available here; TogglePlayback only fires when it
                // reports playing (never resumes a paused player), and PiP
                // playback stays visible so it is left alone. The player
                // composition stays alive while hidden, so the dispatched
                // toggle still applies. Private viewing suppresses the
                // presence snapshot, so it cannot be paused from here.
                val presence = AppPresenceState.current.value as? PresenceSnapshot.Player
                if (
                    shouldPausePlaybackOnHideToTray(
                        isPlaying = presence?.isPlaying == true,
                        isInPictureInPicture = DesktopPlayerPictureInPicture.isEnabled,
                    )
                ) {
                    PlayerControllerBridge.dispatch(PlayerCommand.TogglePlayback)
                }
                window.isVisible = false
                // Idle in the tray: return grown heap to the OS (concurrent
                // cycle, delayed; see DesktopIdleGc).
                DesktopIdleGc.scheduleAfterPlaybackOrIdle("hiddenToTray")
            } else {
                quitApplication()
            }
        }

        SwingWindow(
            onCloseRequest = closeApplication,
            title = if (smokePlayerUrl == null) "Nuvio" else "Nuvio Player Smoke",
            state = windowState,
            icon = remember(appIconState.selected) { windowsIconPreview(appIconState.selected) }
                ?: painterResource(appIconState.selected.transparentPreviewResource),
            init = ::configureMacosWindowBeforePeer,
        ) {
            MacosAppMenuBar(
                onCloseRequest = closeApplication,
                onMinimizeRequest = { windowState.isMinimized = true },
            )
            SideEffect {
                mainWindow.value = window
                registerMainWindowSurface {
                    // Runs on the EDT (see surfaceMainWindow). A hidden
                    // (tray) or minimized window is brought forward; a
                    // visible fullscreen player is left alone -- the link
                    // is still handled, it just must not yank playback
                    // out of fullscreen to steal focus.
                    val isFullscreen = windowState.placement == WindowPlacement.Fullscreen ||
                        fullscreenController.isFullscreen(window, windowState)
                    if (!window.isVisible || !isFullscreen) {
                        windowState.isMinimized = false
                        window.isVisible = true
                        window.toFront()
                        window.requestFocus()
                    }
                }
                // Sensible floor (near the 768dp tablet breakpoint), clamped
                // to the primary work area so small displays can still fit.
                val minimum = Dimension(
                    minOf(720, primaryWorkArea?.width ?: 720),
                    minOf(480, primaryWorkArea?.height ?: 480),
                )
                if (window.minimumSize != minimum) window.minimumSize = minimum
                window.background = NuvioDesktopNativeBackground
                window.rootPane.background = NuvioDesktopNativeBackground
                window.contentPane.background = NuvioDesktopNativeBackground
                (window.contentPane as? JComponent)?.isOpaque = true
            }
            LaunchedEffect(Unit) {
                // Deferred startup: everything here used to run synchronously
                // before application {} (or not at all) and delay first frame
                // on low-end hardware (Surface Go 2). Each item runs in
                // parallel on IO / its own low-priority thread, after the
                // window is composed; none of it is needed to paint home.
                launch(Dispatchers.IO) {
                    // Settings disk read in start(); presence IPC is async.
                    DiscordPresenceManager.start()
                }
                launch(Dispatchers.IO) {
                    // Full Sentry SDK init; replays crashes buffered by the
                    // pre-window handler.
                    SentryInitializer.start()
                }
                launch(Dispatchers.IO) {
                    // Instant-home snapshot: decode the persisted home rows
                    // now (cached active profile) so HomeRepository can apply
                    // them synchronously at first refresh instead of racing
                    // the network with an async restore. A profile switch
                    // afterwards is safe: restore checks the profile key and
                    // falls back to the async load for the new profile.
                    runCatching { HomeRepository.preloadSnapshot() }
                }
                launch {
                    // Native player bridge (~110 MB of DLLs incl. libmpv):
                    // background load after first frames, longer delay and no
                    // WebView2 warmup in performance mode so it does not fight
                    // home warm-up/rendering on 2 cores. Player entry joins
                    // the load via ensureLoaded() if the user gets there first.
                    val performanceMode = withContext(Dispatchers.IO) {
                        runCatching { PerformanceSettingsRepository.isEnabled }.getOrDefault(false)
                    }
                    delay(if (performanceMode) 600L else 150L)
                    preloadNativePlayerBridgeAsync(warmUpWebView = !performanceMode)
                    // Window chrome + Windows fullscreen restore call into the
                    // bridge, so they wait for the load (off the main thread)
                    // instead of forcing it synchronously at first composition.
                    withContext(Dispatchers.IO) {
                        runCatching { NativePlayerBridge.ensureLoaded() }
                    }
                    applyNativeDesktopWindowChrome(window)
                    fullscreenController.applyRestoredFullscreenState(
                        window,
                        windowState,
                        wasFullscreenOnLastExit,
                    )
                }
            }
            LaunchedEffect(window, appIconState.selected) {
                val images = appIconState.selected.windowIcons()
                if (images.isNotEmpty()) window.iconImages = images
                WindowsAppShortcutIconUpdater.refreshCachedIcon(appIconState.selected)
            }

            LaunchedEffect(window) {
                installLinuxExtendedMouseButtons()
                installWindowsTouchScroll()
                // Native window chrome and Windows fullscreen restore live in
                // the deferred startup effect above: both call into the native
                // player bridge and must wait for its background load rather
                // than forcing the ~110 MB DLL load at first composition.
                // (Windows fullscreen is emulated natively and isn't reflected
                // by WindowPlacement, so it is re-applied there once loaded.)
            }
            DisposableEffect(
                window,
                appIconState.selected,
                closeToTrayEnabled,
                trayOpenLabel,
                trayQuitLabel,
                trayInstallFailedLabel,
            ) {
                if (!closeToTrayEnabled || !DesktopTraySettings.isSupported) {
                    onDispose {}
                } else {
                    // Shared with episode-release notifications: one tray
                    // icon however many features need it. A missing icon
                    // image (Gold ships no PNG) falls back inside
                    // loadDesktopTrayImage; a genuine install failure keeps
                    // the user's setting and tells them, instead of the
                    // toggle silently flipping itself back off.
                    val installed = DesktopTrayOwner.acquireCloseToTray(
                        image = loadDesktopTrayImage(appIconState.selected),
                        openLabel = trayOpenLabel,
                        quitLabel = trayQuitLabel,
                        onOpen = { surfaceMainWindow() },
                        onQuit = quitApplication,
                    )
                    trayInstalled.value = installed
                    if (!installed) {
                        NuvioToastController.show(
                            trayInstallFailedLabel,
                            severity = NuvioToastSeverity.Error,
                        )
                    }
                    onDispose {
                        DesktopTrayOwner.releaseCloseToTray()
                        trayInstalled.value = false
                    }
                }
            }
            LaunchedEffect(windowState) {
                // Minimized = idle: schedule a delayed concurrent GC to hand
                // heap back on low-RAM machines. Restoring does not cancel it;
                // starting playback does (NativePlayerController.attach).
                snapshotFlow { windowState.isMinimized }
                    .collect { minimized ->
                        if (minimized) {
                            DesktopIdleGc.scheduleAfterPlaybackOrIdle("windowMinimized")
                        }
                    }
            }
            LaunchedEffect(windowState) {
                // Covers OS-driven placement changes too (e.g. the native macOS
                // green-button fullscreen toggle), not just our own shortcuts.
                if (DesktopHostOs.current != DesktopHostOs.WINDOWS) {
                    snapshotFlow { windowState.placement }
                        .collect { placement ->
                            DesktopWindowModeStorage.saveWasFullscreen(placement == WindowPlacement.Fullscreen)
                        }
                }
            }
            LaunchedEffect(windowState) {
                // Only persist geometry while windowed: fullscreen/native-Windows-fullscreen
                // coordinates aren't a meaningful "windowed position" to restore later.
                // Trailing-debounced via collectLatest: a drag emits dozens of
                // intermediate geometries and each save rewrites a properties
                // file — on the Go 2's eMMC that write storm competed with the
                // drag itself. The finally flush covers closing the window
                // inside the debounce window.
                fun persistWindowState() {
                    if (windowState.isMinimized) return
                    if (fullscreenController.isFullscreen(window, windowState)) return
                    if (restoresMaximizedWindowPlacement) {
                        DesktopWindowModeStorage.saveWasMaximized(
                            windowState.placement == WindowPlacement.Maximized,
                        )
                    }
                    val position = windowState.position
                    if (windowState.placement == WindowPlacement.Floating && position.isSpecified) {
                        DesktopWindowModeStorage.saveWindowedGeometry(
                            DesktopWindowGeometry(
                                x = position.x.value,
                                y = position.y.value,
                                width = windowState.size.width.value,
                                height = windowState.size.height.value,
                            ),
                        )
                    }
                }
                try {
                    snapshotFlow {
                        if (windowState.isMinimized) null
                        else Triple(windowState.placement, windowState.position, windowState.size)
                    }.collectLatest { geometry ->
                        if (geometry == null) return@collectLatest
                        delay(500L)
                        persistWindowState()
                    }
                } finally {
                    persistWindowState()
                }
            }
            DisposableEffect(window, windowState) {
                val unregisterFullscreenToggle = registerDesktopAppFullscreenToggle(
                    handler = { targetWindow ->
                        if (targetWindow == null || targetWindow === window) {
                            fullscreenController.toggle(window, windowState)
                            DesktopWindowModeStorage.saveWasFullscreen(
                                fullscreenController.isFullscreen(window, windowState),
                            )
                        }
                    },
                    isFullscreen = { targetWindow ->
                        (targetWindow == null || targetWindow === window) &&
                            fullscreenController.isFullscreen(window, windowState)
                    },
                )
                val uninstallFullscreenShortcuts = installDesktopAppFullscreenShortcuts(window)
                val untrackMaximizedBounds = window.trackMaximizedBoundsForCurrentScreen()
                onDispose {
                    fullscreenController.dispose(window)
                    uninstallFullscreenShortcuts()
                    untrackMaximizedBounds()
                    unregisterFullscreenToggle()
                }
            }

            if (smokePlayerUrl == null) {
                ClickableHandCursor(window)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .platformTouchScroll()
                        .macosTitleBarDoubleClick(window = window, windowState = windowState),
                ) {
                    ProvideDesktopWindowInsets(
                        isFullscreen = windowState.placement == WindowPlacement.Fullscreen,
                    ) {
                        CompositionLocalProvider(
                            LocalLaunchIcon provides appIconState.selected,
                            LocalAppIconPreview provides ::windowsIconPreview,
                        ) {
                            MiddleClickAutoscroll { App() }
                        }
                    }
                }
            } else {
                // The player surface reads LocalNuvioPlatformDensity, which only
                // NuvioTheme provides — the bare smoke harness must supply it too.
                NuvioTheme {
                    PlatformPlayerSurface(
                        sourceUrl = smokePlayerUrl,
                        modifier = Modifier.fillMaxSize(),
                        onControllerReady = {},
                        onSnapshot = {},
                        onError = {},
                    )
                }
            }
        }
    }
}

/**
 * Tray image for the selected app icon. Goes through [windowIcons] (the
 * Windows .ico decoder) rather than a PNG path: Gold ships only an .ico, so
 * the old PNG load returned null for exactly those users and close-to-tray
 * silently disabled itself. Falls back to the original icon rather than
 * failing; the generated placeholder is a last resort so this never returns
 * null and never takes the user's setting down with it.
 */
private fun loadDesktopTrayImage(icon: AppIconOption): Image {
    fun pick(images: List<java.awt.image.BufferedImage>): Image? =
        images.filter { it.width > 0 && it.height > 0 }
            .minByOrNull { kotlin.math.abs(it.width - 32) }
    pick(icon.windowIcons())?.let { return it }
    if (icon != AppIconOption.ORIGINAL) {
        log.w { "No tray image for app icon ${icon.key}; falling back to the original icon" }
        pick(AppIconOption.ORIGINAL.windowIcons())?.let { return it }
    }
    log.e { "No tray icon resource for ${icon.key} or the original icon; using a placeholder" }
    return java.awt.image.BufferedImage(32, 32, java.awt.image.BufferedImage.TYPE_INT_ARGB).apply {
        val graphics = createGraphics()
        try {
            graphics.color = java.awt.Color(0x2B, 0x2B, 0x2B)
            graphics.fillOval(2, 2, 28, 28)
        } finally {
            graphics.dispose()
        }
    }
}

private fun configureDesktopChrome() {
    if (System.getProperty("os.name").contains("mac", ignoreCase = true)) {
        System.setProperty("apple.awt.application.appearance", MacosDarkAquaAppearance)
        // AWT only installs a window's JMenuBar in the macOS screen menu bar when this is set
        // before AWT starts; otherwise it would be drawn inside our full-window-content window.
        System.setProperty("apple.laf.useScreenMenuBar", "true")
    }
}

// application {} applies Compose's Swing globals, which on Linux include Skiko's
// display-scale detection (it sets sun.java2d.uiScale). AWT reads that property
// once, when its graphics environment starts, and installDesktopOpenUriHandler()
// starts it before application {} runs, which left the UI at 1x on HiDPI Linux
// desktops (#514). Apply the globals before anything touches AWT.
@OptIn(ExperimentalComposeUiApi::class)
private fun configureLinuxSwingGlobalsBeforeAwt() {
    if (DesktopHostOs.current != DesktopHostOs.LINUX) return
    if (System.getProperty("compose.application.configure.swing.globals") != "true") return
    // Skiko's detection overwrites sun.java2d.uiScale, so keep an explicitly
    // set scale (the documented #514 workaround) working by skipping it.
    configureSwingGlobalsForCompose(
        useAutoDpiOnLinux = System.getProperty("sun.java2d.uiScale") == null &&
            System.getProperty("skiko.linux.autodpi", "true") == "true",
    )
}

private fun installDesktopOpenUriHandler() {
    if (!Desktop.isDesktopSupported()) return
    val desktop = runCatching { Desktop.getDesktop() }.getOrNull() ?: return
    if (!desktop.isSupported(Desktop.Action.APP_OPEN_URI)) return

    runCatching {
        desktop.setOpenURIHandler { event ->
            event.uri
                ?.toString()
                ?.trim()
                ?.takeIf(::isDesktopAppUrl)
                ?.let { url ->
                    surfaceMainWindow()
                    handleAppUrl(url)
                }
        }
    }
}

private fun handleDesktopLaunchArgs(args: Array<String>) {
    args.asSequence()
        .map(String::trim)
        .filter(::isDesktopAppUrl)
        .forEach(::handleAppUrl)
}

// --- Main-window surfacing -------------------------------------------------
// Registered once the window exists; forwarded launches, tray-open and the
// macOS open-URI handler all surface through here so a link clicked while
// Nuvio is tray-hidden or minimized is not navigated to invisibly.
@Volatile
private var surfaceMainWindowAction: (() -> Unit)? = null

@Volatile
private var surfaceRequestedBeforeWindow = false

private fun surfaceMainWindow() {
    val action = surfaceMainWindowAction
    if (action == null) {
        // Cold start (window not composed yet): it will be visible anyway,
        // but remember the request so registration brings it to front.
        surfaceRequestedBeforeWindow = true
        return
    }
    SwingUtilities.invokeLater(action)
}

private fun registerMainWindowSurface(action: () -> Unit) {
    surfaceMainWindowAction = action
    if (surfaceRequestedBeforeWindow) {
        surfaceRequestedBeforeWindow = false
        SwingUtilities.invokeLater(action)
    }
}
