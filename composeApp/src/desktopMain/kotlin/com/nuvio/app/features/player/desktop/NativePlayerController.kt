package com.nuvio.app.features.player.desktop

import androidx.compose.ui.graphics.Color
import co.touchlab.kermit.Logger
import com.nuvio.app.core.DesktopIdleGc
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.features.player.PlayerControlAddonSubtitleItem
import com.nuvio.app.features.player.PlayerControlEpisodeItem
import com.nuvio.app.features.player.PlayerControlFilterItem
import com.nuvio.app.features.player.PlayerControlPartyState
import com.nuvio.app.features.player.PlayerControlSeasonItem
import com.nuvio.app.features.player.PlayerControlSourceItem
import com.nuvio.app.features.player.PlayerControlSubtitleCueItem
import com.nuvio.app.features.player.PlayerControlSubtitleLanguageItem
import com.nuvio.app.features.player.PlayerControlSubtitleOptionItem
import com.nuvio.app.features.player.AudioTrack
import com.nuvio.app.features.player.ParentalWarning
import com.nuvio.app.features.player.PlayerControlsAction
import com.nuvio.app.features.player.PlayerControlsState
import com.nuvio.app.features.player.PlayerChapter
import com.nuvio.app.features.player.MpvDiscTitleList
import com.nuvio.app.features.player.mpvDiscTitles
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.MpvErrorLog
import com.nuvio.app.features.player.PlayerEngineController
import com.nuvio.app.features.player.isAllowedMpvPlaybackSource
import com.nuvio.app.features.player.isSafePlaybackHeader
import com.nuvio.app.features.player.PlayerMediaInfo
import com.nuvio.app.features.player.AUDIO_DELAY_MAX_MS
import com.nuvio.app.features.player.AUDIO_DELAY_MIN_MS
import com.nuvio.app.features.player.CENTER_MIX_LEVEL_MAX_DB
import com.nuvio.app.features.player.CENTER_MIX_LEVEL_MIN_DB
import com.nuvio.app.features.player.AudioOutputChannels
import com.nuvio.app.features.player.NightMode
import com.nuvio.app.features.player.mpvEffectiveSubtitleBlur
import com.nuvio.app.features.player.mpvNativeOutlineBlurLevel
import com.nuvio.app.features.player.mpvSubtitleBorderStyle
import com.nuvio.app.features.player.subtitleOutlineBlurOpacity
import com.nuvio.app.features.player.mpvHttpStatusCode
import com.nuvio.app.features.player.mpvMediaInfo
import com.nuvio.app.features.player.PlayerPlaybackSnapshot
import com.nuvio.app.features.player.PlayerResizeMode
import com.nuvio.app.features.player.SUBTITLE_DELAY_MAX_MS
import com.nuvio.app.features.player.findPreferredAudioTrackIndex
import com.nuvio.app.features.player.SUBTITLE_DELAY_MIN_MS
import com.nuvio.app.features.player.SubtitleColorSwatches
import com.nuvio.app.features.player.SubtitleFontResolver
import com.nuvio.app.features.player.prepareRtlFixedSubtitleCopy
import com.nuvio.app.features.player.SubtitleOutlineColorSwatches
import com.nuvio.app.features.player.SubtitleStyleState
import com.nuvio.app.features.player.SubtitleTrack
import com.nuvio.app.features.player.inferForcedSubtitleTrack
import com.nuvio.app.features.player.resumeStartFraction
import com.nuvio.app.features.player.subtitleFormatBadgeForCodec
import com.nuvio.app.features.player.toStorageHexString
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_error_previous_shutting_down
import nuvio.composeapp.generated.resources.player_error_previous_starting
import org.jetbrains.compose.resources.getString
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.awt.Component
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.util.concurrent.CountDownLatch
import javax.swing.SwingUtilities
import kotlin.concurrent.Volatile
import kotlin.math.roundToInt

internal typealias NativePlayerCreate = (
    Long,
    String,
    Array<String>,
    String,
    Boolean,
    Long,
    Float,
    String,
    Int,
    Boolean,
    Boolean,
    NativePlayerEventSink,
) -> Long

internal class NativePlayerController(
    private val host: NativePlayerHost,
    private val nativeCreate: NativePlayerCreate = { hostViewPtr, source, headers, lavfOptions, playWhenReady, positionMs, fraction, controlsUrl, decoder, rtx, rtxHdr, sink ->
        NativePlayerBridge.ensureLoaded()
        NativePlayerBridge.create(hostViewPtr, source, headers, lavfOptions, playWhenReady, positionMs, fraction, controlsUrl, decoder, rtx, rtxHdr, sink)
    },
    private val nativeDispose: (Long) -> Unit = NativePlayerBridge::dispose,
    private val nativeSeekTo: (Long, Long) -> Unit = NativePlayerBridge::seekTo,
    private val isHostDisplayable: () -> Boolean = { host.isDisplayable },
    private val resolveHostView: () -> Long = { AwtNativeViewResolver.resolveNativeViewPointer(host) },
    private val createWaitTimeoutMs: Long = 5_000L,
    private val releaseTimeoutMs: Long = 10_000L,
    private val onCreateWaitCompleted: () -> Unit = {},
    private val nativeSetLogLevel: (Long, Boolean) -> Unit = NativePlayerBridge::setLogLevel,
) : PlayerEngineController {
    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        val log = Logger.withTag("NativePlayerControls")

        /** Cap on waiting for the previous player's teardown so a hung one cannot block playback. */
        const val TEARDOWN_WAIT_MS = 5_000L

        /** hwdec-current poll: ~10s covers slow stream starts without lingering. */
        const val HWDEC_VERIFY_ATTEMPTS = 20
        const val HWDEC_VERIFY_POLL_MS = 500L

        @Volatile
        var rememberedVolumeLevel: Float = DesktopPlayerVolumeStorage.loadVolumeLevel() ?: 1f

        @Volatile
        var rememberedResizeMode: PlayerResizeMode = PlayerResizeMode.Fit
    }

    private data class ReleaseCallback(
        val onReleased: () -> Unit,
        val onFailed: (String) -> Unit,
    )

    private val lifecycleLock = Any()
    private val stateReadLock = Any()
    private var currentNowPlayingTitle: String = ""
    private var currentNowPlayingSubtitle: String = ""
    private var currentArtworkUrl: String = ""

    @Volatile
    private var handle: Long = 0L

    /** Native teardown of the previous player, if one is still running. */
    @Volatile
    private var disposeInFlight: Thread? = null

    @Volatile
    private var pendingSource: PendingSource? = null
    @Volatile
    private var fallbackUserAgentHostToRemember: String? = null
    @Volatile
    private var releaseRequested: Boolean = false
    val isReleasing: Boolean
        get() = releaseRequested
    private val createsInFlight = mutableSetOf<Thread>()
    private var createWaitInFlight: Thread? = null
    private val releaseCallbacks = mutableListOf<ReleaseCallback>()
    private var releaseInFlight: Thread? = null
    private var releaseTimedOut: Boolean = false
    private var terminalReleaseFailure: String? = null
    private var controlsState = PlayerControlsState()
    private var pictureInPictureActive = false
    @Volatile
    private var currentVolumeLevel = rememberedVolumeLevel.coerceDesktopPlayerVolumeLevel()
    private var pendingSubtitleDelayMs: Int? = null
    private var pendingAudioAmplificationDb: Int = 0
    private var pendingNightMode: NightMode = NightMode.OFF
    private var pendingCenterMixLevelDb: Int = 0
    /** Layout the last applied `af` chain's center stage was built for. */
    private var appliedCenterMixLayout: String? = null
    @Volatile
    private var cachedAudioLayout: String? = null
    @Volatile
    private var cachedAudioLayoutAtMs: Long = 0L
    private var pendingAnimePresetIndex: Int = 0
    private var pendingVideoZoomScale: Float = 1f
    private var pendingAudioPassthroughEnabled: Boolean = false
    private var pendingAudioDelayMs: Int = 0
    private var pendingDownmixEnabled: Boolean = false
    private var pendingDownmixChannels: AudioOutputChannels = AudioOutputChannels.default
    private var pendingDownmixMaintainOriginalVolume: Boolean = true
    private var pendingSubtitleStyle: SubtitleStyleState? = null
    private var pendingUseLibass: Boolean = false

    /** Watches effective performance mode so a manual toggle reaches mpv live. */
    private val performanceConfigScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val subtitleRtlScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var performanceConfigJob: Job? = null
    private var logCaptureJob: Job? = null

    /** Handle whose mpv floor capture raised to info, so disable restores only that one. */
    @Volatile
    private var logCaptureRaisedHandle: Long = 0L

    @Volatile
    private var appliedPerformanceConfig: Pair<Long, Boolean>? = null
    private var lastSentControlsStructureKey: NativeControlsStructureKey? = null

    /** Last opening speed/progress pair sent (full or volatile-only push). */
    private var lastSentVolatileOpening: Triple<String?, String?, Int?>? = null
    private var lastStructureSourceState: PlayerControlsState? = null

    // Parsed track-list cache, keyed by the raw native JSON (and handle, so a
    // new player never inherits the previous file's tracks). Unchanged JSON
    // returns the same list instance: callers can identity-check instead of
    // re-running track-selection logic, and the JSON decode + mapping (plus,
    // for subtitles, the per-track external-id JNI reads) only happens when
    // the track list actually changed. The runtime additionally rate-limits
    // how often it polls these getters at all (TrackListPollGate).
    private val trackCacheLock = Any()
    private var cachedAudioTracksHandle: Long = 0L
    private var cachedAudioTracksJson: String? = null
    private var cachedAudioTracks: List<AudioTrack> = emptyList()
    private var cachedSubtitleTracksHandle: Long = 0L
    private var cachedSubtitleTracksJson: String? = null
    private var cachedSubtitleTracksExternalVersion: Long = -1L
    private var cachedSubtitleTracks: List<SubtitleTrack> = emptyList()

    // Video size for the 250 ms snapshot poll: two allocating string-property
    // JNI reads that almost never change. Cached per handle and re-read only
    // while loading (new file/episode) or every 8th tick (2 s) as a safety
    // net for mid-stream resolution switches.
    private var cachedVideoSizeHandle: Long = 0L
    private var cachedVideoSize: androidx.compose.ui.unit.IntSize =
        androidx.compose.ui.unit.IntSize.Zero
    private var snapshotTicksSinceVideoSizeRead: Int = Int.MAX_VALUE

    /**
     * Blu-ray/DVD titles of the current handle, read on demand
     * ([refreshDiscTitles]) rather than per snapshot poll: the 250 ms poll
     * only copies this cache into the snapshot. [DiscState.pendingSeekMs]
     * is the position to land on once an edition/title switch has loaded
     * (extras start at 0, the feature resumes where it was left).
     */
    private data class DiscState(
        val handle: Long,
        val list: MpvDiscTitleList,
        val featurePositionMs: Long = 0L,
        val pendingSeekMs: Long? = null,
    ) {
        val extraPlaying: Boolean get() = list.activeIndex != list.featureIndex
    }

    @Volatile
    private var discState: DiscState? = null

    /** Bumped whenever external subtitles are added/removed through this controller. */
    @Volatile
    private var externalSubtitleVersion: Long = 0L

    private var onAction: (PlayerControlsAction) -> Boolean = { false }
    private var onEvent: (String, Double) -> Boolean = { _, _ -> false }
    private var onScrubChange: (Long) -> Boolean = { false }
    private var onScrubFinished: (Long) -> Boolean = { false }
    private fun eventSinkFor(source: PendingSource): NativePlayerEventSink {
        val errorLog = MpvErrorLog()
        return object : NativePlayerEventSink {
            override fun onPlayerEvent(type: String, value: Double) {
                val logLine = errorLog.logLine()
                val errorMessage = if (type == "mpvEndFileError") {
                    mpvEndFileErrorMessage(value.toInt(), logLine).also { message ->
                        log.w { "mpv_error code=${value.toInt()} source=${source.sourceUrl.toPlaybackLogKey()} message=${message.replace('\n', ' ')}" }
                    }
                } else {
                    null
                }
                SwingUtilities.invokeLater {
                    if (errorMessage != null) {
                        if (!releaseRequested && pendingSource === source &&
                            !retryWithOtherUserAgent(source, mpvHttpStatusCode(logLine))
                        ) {
                            source.onError(errorMessage)
                        }
                    } else {
                        handlePlayerEvent(type, value)
                    }
                }
            }

            override fun onPlayerLog(prefix: String, level: Int, text: String) {
                mpvDiagnosticLogLine(prefix, level, text)?.let { line -> log.w { line } }
                errorLog.onLog(prefix, level, text)
                // In-app debug capture: forward mpv lines to the viewer.
                // Boolean check first so capture-off costs nothing here;
                // mpv itself is floored at warn then, info while capturing
                // (see ensureLogCaptureWatcher / native setLogLevel).
                if (InAppLogger.captureEnabled.value) {
                    InAppLogger.logMpv(
                        platform = "desktop",
                        prefix = prefix,
                        level = when {
                            level <= 10 -> "fatal"
                            level <= 20 -> "error"
                            level <= 30 -> "warn"
                            level <= 40 -> "info"
                            else -> "debug"
                        },
                        message = text,
                    )
                }
            }
        }
    }

    fun attach(
        sourceUrl: String,
        sourceHeaders: Map<String, String>,
        // libmpv `demuxer-lavf-o` value (ClearKey keys), empty for clear streams.
        lavfOptions: String = "",
        playWhenReady: Boolean,
        initialPositionMs: Long,
        initialProgressFraction: Float? = null,
        decoderPriority: Int,
        nvidiaRtxSuperResolutionEnabled: Boolean,
        nvidiaRtxHdrEnabled: Boolean = false,
        disableAudio: Boolean = false,
        sourceAudioUrl: String? = null,
        onError: (String?) -> Unit,
    ) {
        // Scheme allowlist before mpv (security S6): exotic schemes from
        // addon/playlist content (edl:, concat:, avdevice:) never load.
        // The Windows bridge re-checks; Linux/other paths rely on this.
        if (!isAllowedMpvPlaybackSource(sourceUrl) ||
            (sourceAudioUrl != null && sourceAudioUrl.isNotBlank() &&
                !isAllowedMpvPlaybackSource(sourceAudioUrl))
        ) {
            log.w { "attach refused disallowed source scheme" }
            onError(null)
            return
        }
        // Playback is (re)starting: a pending post-playback GC must not land
        // mid-stream and compete with mpv for cores on low-end hardware.
        DesktopIdleGc.cancelPending()
        val requestedHeaders = DesktopPlaybackUserAgent.withDefaultUserAgent(sourceHeaders)
        val fallbackFromHostCache = DesktopPlaybackUserAgent.usesFallbackForHost(sourceUrl, requestedHeaders)
        val sentHeaders = if (fallbackFromHostCache) {
            DesktopPlaybackUserAgent.withFallbackUserAgent(requestedHeaders)
        } else {
            requestedHeaders
        }
        fallbackUserAgentHostToRemember = null
        attachSource(
            PendingSource(
                sourceUrl = sourceUrl,
                sourceAudioUrl = sourceAudioUrl,
                headerLines = sentHeaders.toHeaderLines(),
                lavfOptions = lavfOptions,
                requestedHeaders = requestedHeaders,
                fallbackFromHostCache = fallbackFromHostCache,
                userAgentRetried = false,
                playWhenReady = playWhenReady,
                initialPositionMs = initialPositionMs.coerceAtLeast(0L),
                initialProgressFraction = initialProgressFraction,
                decoderPriority = decoderPriority,
                nvidiaRtxSuperResolutionEnabled = nvidiaRtxSuperResolutionEnabled,
                nvidiaRtxHdrEnabled = nvidiaRtxHdrEnabled,
                disableAudio = disableAudio,
                onError = onError,
            )
        )
    }

    private fun retryWithOtherUserAgent(source: PendingSource, httpStatus: Int?): Boolean {
        val retryHeaders = DesktopPlaybackUserAgent.retryHeaders(
            httpStatus = httpStatus,
            sentHeaders = source.headerLines.toHeaderMap(),
            requestedHeaders = source.requestedHeaders,
            fallbackFromHostCache = source.fallbackFromHostCache,
            alreadyRetried = source.userAgentRetried,
        ) ?: return false
        if (source.fallbackFromHostCache) {
            DesktopPlaybackUserAgent.forgetFallbackUserAgentHost(source.sourceUrl)
        }
        val positionMs = handle.takeIf { it != 0L }
            ?.let { current -> runCatching { NativePlayerBridge.positionMs(current) }.getOrNull() }
            ?.takeIf { it > 0L }
            ?: source.initialPositionMs
        log.w {
            "retrying source=${source.sourceUrl.toPlaybackLogKey()} with " +
                "${if (source.fallbackFromHostCache) "browser" else "fallback"} User-Agent after HTTP $httpStatus"
        }
        fallbackUserAgentHostToRemember = source.sourceUrl.takeIf { !source.fallbackFromHostCache }
        attachSource(
            source.copy(
                headerLines = retryHeaders.toHeaderLines(),
                fallbackFromHostCache = false,
                userAgentRetried = true,
                initialPositionMs = positionMs,
            )
        )
        return true
    }

    private fun attachSource(pending: PendingSource) {
        var terminalFailure: String? = null
        val accepted = synchronized(lifecycleLock) {
            when {
                releaseRequested -> false
                terminalReleaseFailure != null -> {
                    terminalFailure = terminalReleaseFailure
                    false
                }
                else -> {
                    pendingSource = pending
                    discState = null
                    true
                }
            }
        }
        if (!accepted) {
            terminalFailure?.let { message -> SwingUtilities.invokeLater { pending.onError(message) } }
            return
        }
        log.d {
            "attach requested source=${pending.sourceUrl.toPlaybackLogKey()} headers=${pending.headerLines.size} " +
                "playWhenReady=${pending.playWhenReady} initialPositionMs=${pending.initialPositionMs} " +
                "decoderPriority=${pending.decoderPriority}"
        }
        host.onPeerReady = { attachPending() }
        if (isHostDisplayable()) {
            attachPending()
        }
    }

    private fun attachPending() {
        val pending = pendingSource ?: return
        SwingUtilities.invokeLater {
            val terminalFailure = synchronized(lifecycleLock) { terminalReleaseFailure }
            if (terminalFailure != null) {
                if (!releaseRequested && pendingSource === pending) pending.onError(terminalFailure)
                return@invokeLater
            }
            if (
                releaseRequested ||
                pendingSource !== pending ||
                !isHostDisplayable()
            ) {
                return@invokeLater
            }
            if (deferAttachUntilCreatesComplete()) return@invokeLater
            disposePlayerHandle()
            val teardown = disposeInFlight
            if (teardown == null || !teardown.isAlive) {
                createPlayer(pending)
                return@invokeLater
            }
            // The previous player is still tearing down natively. It owns child windows of this
            // same host, so creating the next one on top of it races its teardown and can leave the
            // new player wedged (controls never resized, playback never starts). Wait for it, but
            // off the EDT, because the teardown itself needs the EDT to keep pumping messages.
            Thread({
                runCatching { teardown.join(TEARDOWN_WAIT_MS) }
                val teardownCompleted = !teardown.isAlive
                SwingUtilities.invokeLater {
                    val terminalFailure = synchronized(lifecycleLock) { terminalReleaseFailure }
                    if (terminalFailure != null) {
                        if (!releaseRequested && pendingSource === pending) pending.onError(terminalFailure)
                        return@invokeLater
                    }
                    if (!releaseRequested && isHostDisplayable() && pendingSource === pending) {
                        if (teardownCompleted) {
                            createPlayer(pending)
                        } else {
                            log.w { "attach aborted because previous native teardown exceeded ${TEARDOWN_WAIT_MS}ms" }
                            if (!releaseRequested && pendingSource === pending) {
                                pending.onError(runBlocking { getString(Res.string.player_error_previous_shutting_down) })
                            }
                        }
                    }
                }
            }, "nuvio-player-attach").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun deferAttachUntilCreatesComplete(): Boolean = synchronized(lifecycleLock) {
        createsInFlight.removeAll { worker -> !worker.isAlive }
        if (createsInFlight.isEmpty()) return@synchronized false
        if (createWaitInFlight?.isAlive == true) return@synchronized true
        val workers = createsInFlight.toList()
        val pendingAtWaitStart = pendingSource
        val worker = Thread({
            val deadlineNanos = System.nanoTime() + createWaitTimeoutMs * 1_000_000L
            var interrupted = false
            workers.forEach { create ->
                while (create.isAlive) {
                    val remainingNanos = deadlineNanos - System.nanoTime()
                    if (remainingNanos <= 0L) break
                    try {
                        val millis = (remainingNanos / 1_000_000L).coerceAtLeast(1L)
                        create.join(millis)
                    } catch (_: InterruptedException) {
                        interrupted = true
                    }
                }
            }
            if (interrupted) Thread.currentThread().interrupt()
            synchronized(lifecycleLock) {
                if (createWaitInFlight === Thread.currentThread()) createWaitInFlight = null
            }
            runCatching { onCreateWaitCompleted() }
            SwingUtilities.invokeLater {
                if (releaseRequested || !runCatching { isHostDisplayable() }.getOrDefault(false)) {
                    return@invokeLater
                }
                val (current, terminalFailure) = synchronized(lifecycleLock) {
                    createsInFlight.removeAll { create -> !create.isAlive }
                    pendingSource to terminalReleaseFailure
                }
                if (terminalFailure != null) {
                    current?.onError(terminalFailure)
                    return@invokeLater
                }
                val capturedCreatesRemain = workers.any { create -> create.isAlive }
                when {
                    current == null -> Unit
                    !capturedCreatesRemain -> attachPending()
                    current !== pendingAtWaitStart -> attachPending()
                    else -> current.onError(runBlocking { getString(Res.string.player_error_previous_starting) })
                }
            }
        }, "nuvio-player-create-wait").apply { isDaemon = true }
        createWaitInFlight = worker
        worker.start()
        true
    }

    private fun createPlayer(pending: PendingSource) {
        val terminalFailure = synchronized(lifecycleLock) { terminalReleaseFailure }
        if (terminalFailure != null) {
            if (!releaseRequested && pendingSource === pending) pending.onError(terminalFailure)
            return
        }
        // Resolving the AWT peer must happen on the EDT; everything after it must not.
        val hostViewPtr = runCatching { resolveHostView() }
            .getOrElse { error ->
                log.w { "attach failed to resolve host source=${pending.sourceUrl.toPlaybackLogKey()} (${error::class.simpleName})" }
                if (!releaseRequested && pendingSource === pending) pending.onError(error.message)
                return
            }
        val resolvedSource = mpvPlaybackSource(pending.sourceUrl, pending.sourceAudioUrl)

        // Native create blocks until the player's own UI thread finishes initialising, and that
        // thread creates child windows of the AWT host, which needs the EDT to keep pumping
        // messages. Creating on the EDT is therefore the same circular wait that the teardown had:
        // the app stops responding and Windows closes it as "stopped interacting" (Hang 1002).
        // Create off the EDT and come back to it for the parts that touch Swing state.
        val createWorker = Thread({
            try {
                runCatching {
                    nativeCreate(
                        hostViewPtr,
                        resolvedSource,
                        pending.headerLines.toTypedArray(),
                        pending.lavfOptions,
                        pending.playWhenReady,
                        pending.initialPositionMs,
                        pending.initialProgressFraction.resumeStartFraction(pending.initialPositionMs) ?: 0f,
                        NativePlayerBridge.controlsPageUrl,
                        pending.decoderPriority,
                        pending.nvidiaRtxSuperResolutionEnabled,
                        pending.nvidiaRtxHdrEnabled,
                        eventSinkFor(pending),
                    ).also { if (it == 0L) error("Native player did not return a handle.") }
                }.onSuccess { created ->
                    val accepted = synchronized(lifecycleLock) {
                        if (!releaseRequested && terminalReleaseFailure == null && pendingSource === pending) {
                            handle = created
                            if (InAppLogger.captureEnabled.value) {
                                logCaptureRaisedHandle = created
                                runCatching { nativeSetLogLevel(created, true) }
                            }
                            if (pending.disableAudio) {
                                runCatching { NativePlayerBridge.selectAudioTrack(created, -1) }
                            }
                            true
                        } else {
                            false
                        }
                    }
                    if (!accepted) {
                        runCatching { nativeDispose(created) }
                            .onFailure { error -> recordTerminalDisposeFailure(error, "superseded create", created) }
                        return@onSuccess
                    }
                    SwingUtilities.invokeLater {
                        val shouldConfigure = synchronized(lifecycleLock) {
                            when {
                                handle != created -> false
                                pendingSource !== pending || !isHostDisplayable() -> {
                                    handle = 0L
                                    lastSentControlsStructureKey = null
                                    startTrackedDisposeLocked(created)
                                    false
                                }
                                else -> true
                            }
                        }
                        if (!shouldConfigure) return@invokeLater
                        log.d {
                            "attach created handle=$created source=${resolvedSource.toPlaybackLogKey()} " +
                                "initialPositionMs=${pending.initialPositionMs}"
                        }
                        DesktopPlayerPictureInPicture.onSurfaceCreated(this)
                        applyPerformancePlaybackConfig(created)
                        ensurePerformanceConfigWatcher()
                        ensureLogCaptureWatcher()
                        verifyHwdecOnce(created, pending.decoderPriority)
                        applyRememberedVolume()
                        updateControls(controlsState)
                        setResizeMode(rememberedResizeMode)
                        if (currentNowPlayingTitle.isNotEmpty() || currentArtworkUrl.isNotEmpty()) {
                            setNowPlayingMetadata(currentNowPlayingTitle, currentNowPlayingSubtitle, currentArtworkUrl)
                        }
                        applyPendingEngineSettings()
                    }
                }.onFailure { error ->
                    log.w { "attach failed source=${pending.sourceUrl.toPlaybackLogKey()} (${error::class.simpleName})" }
                    SwingUtilities.invokeLater {
                        if (!releaseRequested && pendingSource === pending) pending.onError(error.message)
                    }
                }
            } finally {
                synchronized(lifecycleLock) {
                    createsInFlight.remove(Thread.currentThread())
                }
            }
        }, "nuvio-player-create").apply { isDaemon = true }
        var admissionFailure: String? = null
        val admitted = synchronized(lifecycleLock) {
            when {
                releaseRequested || pendingSource !== pending -> false
                terminalReleaseFailure != null -> {
                    admissionFailure = terminalReleaseFailure
                    false
                }
                else -> {
                    createsInFlight += createWorker
                    createWorker.start()
                    true
                }
            }
        }
        if (!admitted) {
            admissionFailure?.let { message ->
                SwingUtilities.invokeLater {
                    if (!releaseRequested && pendingSource === pending) pending.onError(message)
                }
            }
            return
        }
    }

    fun setControlCallbacks(
        onAction: (PlayerControlsAction) -> Boolean,
        onEvent: (String, Double) -> Boolean,
        onScrubChange: (Long) -> Boolean,
        onScrubFinished: (Long) -> Boolean,
    ) {
        this.onAction = onAction
        this.onEvent = onEvent
        this.onScrubChange = onScrubChange
        this.onScrubFinished = onScrubFinished
        log.d { "control callbacks attached handle=$handle" }
        host.onCursorActivity = {
            this.onEvent("cursorActivity", 0.0)
        }
    }

    // The embedded controls WebView can lose keyboard focus when the desktop
    // window is reactivated (for example after alt-tab). Re-apply native focus
    // whenever the host window gains focus. Returns the uninstaller; null until
    // the host is inside a window (the ancestor does not exist before first paint).
    fun installWindowFocusForwarding(): (() -> Unit)? {
        val window = SwingUtilities.getWindowAncestor(host) ?: return null
        val listener = object : WindowAdapter() {
            override fun windowGainedFocus(event: WindowEvent) {
                requestKeyboardFocus()
            }
        }
        window.addWindowFocusListener(listener)
        return { window.removeWindowFocusListener(listener) }
    }

    @Synchronized
    fun updateControls(state: PlayerControlsState) {
        host.setControlsVisible(state.controlsVisible)
        val currentHandle = handle
        val current = currentHandle.takeIf { it != 0L } ?: run {
            controlsState = state
            return
        }
        val resolvedVolumeLevel = resolveDesktopPlayerVolumeLevel(
            requestedLevel = state.volumeLevel,
            currentLevel = currentVolumeLevel,
            rememberedLevel = rememberedVolumeLevel,
        )
        val stateWithVolume = if (resolvedVolumeLevel == state.volumeLevel) {
            state
        } else {
            state.copy(volumeLevel = resolvedVolumeLevel)
        }
        currentVolumeLevel = stateWithVolume.volumeLevel ?: currentVolumeLevel
        controlsState = stateWithVolume
        // A persisted center-mix level is applied at attach before mpv knows
        // the track layout, and the layout can change with the audio track:
        // rebuild the chain once it is known / changes. Only center-mix
        // users pay the one property read per controls push.
        if (pendingCenterMixLevelDb != 0) {
            val layout = readAudioLayout(current)?.takeIf {
                desktopCenterMixPanFilter(it, pendingCenterMixLevelDb) != null
            }
            if (layout != appliedCenterMixLayout) {
                applyAudioFilterChain(current)
            }
        }
        val isFullscreen = isDesktopAppFullscreen(SwingUtilities.getWindowAncestor(host))
        val performanceMode = runCatching { PerformanceSettingsRepository.isEnabled }
            .getOrDefault(false)
        val isInPip = DesktopPlayerPictureInPicture.isEnabled
        val lastStructureKey = lastSentControlsStructureKey
        // Identity fast path: repeat pushes of the same state object (PiP /
        // fullscreen collectors) skip the structure copy + ~300-field equals.
        val structureKey = if (
            lastStructureKey != null &&
            stateWithVolume === lastStructureSourceState &&
            lastStructureKey.isFullscreen == isFullscreen &&
            lastStructureKey.isInPip == isInPip &&
            lastStructureKey.performanceMode == performanceMode
        ) {
            lastStructureKey
        } else {
            lastStructureSourceState = stateWithVolume
            NativeControlsStructureKey(
                state = stateWithVolume.nativeControlsStructureKey(),
                isFullscreen = isFullscreen,
                isInPip = isInPip,
                performanceMode = performanceMode,
            )
        }
        // Progress quantized to the 0.1% the WebView actually paints, so
        // sub-quantum float jitter does not push at all.
        val volatileOpening = Triple(
            stateWithVolume.openingMessage,
            stateWithVolume.openingNetworkSpeed,
            stateWithVolume.openingProgress?.let { (it * 1000).roundToInt() },
        )
        if (structureKey == lastSentControlsStructureKey) {
            // Opening speed/progress tick ~1x/sec while opening/buffering;
            // they are excluded from the structure key, so deliver them as a
            // tiny volatile-only push instead of re-serializing ~300 fields
            // and re-rendering the whole controls UI in the WebView.
            if (volatileOpening != lastSentVolatileOpening) {
                lastSentVolatileOpening = volatileOpening
                NativePlayerBridge.updateControls(
                    current, stateWithVolume.toVolatileControlsJson())
            }
            return
        }
        lastSentControlsStructureKey = structureKey
        lastSentVolatileOpening = volatileOpening
        log.d {
            "updateControls handle=$current title=${stateWithVolume.title.take(40)} " +
                "pos=${stateWithVolume.positionMs} duration=${stateWithVolume.durationMs} " +
                "speed=${stateWithVolume.playbackSpeedLabel} audioLabel=${stateWithVolume.audioLabel} " +
                "subsLabel=${stateWithVolume.subtitlesLabel} fullscreen=$isFullscreen"
        }
        NativePlayerBridge.updateControls(current, stateWithVolume.toControlsJson(isFullscreen, performanceMode, ::refreshControlsForImage))
    }

    private fun refreshControlsForImage() {
        SwingUtilities.invokeLater {
            if (releaseRequested) return@invokeLater
            lastSentControlsStructureKey = null
            updateControls(controlsState)
        }
    }

    fun onDesktopFullscreenChanged() {
        lastSentControlsStructureKey = null
        updateControls(controlsState)
        requestKeyboardFocus()
    }

    fun reparentSurface(host: Component): Boolean {
        val current = handle.takeIf { it != 0L } ?: return false
        if (!host.isDisplayable) return false
        val pointer = runCatching { AwtNativeViewResolver.resolveNativeViewPointer(host) }
            .onFailure { error -> log.w(error) { "failed to resolve PiP native host ${host.javaClass.name}" } }
            .getOrNull() ?: return false
        return NativePlayerBridge.reparentSurface(current, pointer)
    }

    fun layoutNativeSubviews() {
        val current = handle.takeIf { it != 0L } ?: return
        NativePlayerBridge.layoutNativeSubviews(current)
    }

    fun requestKeyboardFocus() {
        SwingUtilities.invokeLater {
            val current = handle.takeIf { it != 0L } ?: return@invokeLater
            if (DesktopPlayerPictureInPicture.isEnabled) {
                DesktopPlayerPictureInPicture.pipWindow?.videoHolderPanel?.requestFocusInWindow()
                NativePlayerBridge.requestFocus(current)
                return@invokeLater
            }
            if (!isHostDisplayable()) return@invokeLater
            host.requestFocusInWindow()
            NativePlayerBridge.requestFocus(current)
        }
    }

    fun setNowPlayingMetadata(title: String?, subtitle: String?, artworkUrl: String?) {
        if (DesktopHostOs.current != DesktopHostOs.MACOS) return
        currentNowPlayingTitle = title.orEmpty()
        currentNowPlayingSubtitle = subtitle.orEmpty()
        currentArtworkUrl = artworkUrl.orEmpty()
        handle.takeIf { it != 0L }?.let { current ->
            NativePlayerBridge.setNowPlayingMetadata(
                current,
                currentNowPlayingTitle,
                currentNowPlayingSubtitle,
                currentArtworkUrl,
            )
        }
    }

    fun dispatchMediaPlayback(play: Boolean?) {
        SwingUtilities.invokeLater {
            if (handle == 0L || releaseRequested) return@invokeLater
            val paused = runCatching { NativePlayerBridge.isPaused(handle) }.getOrDefault(true)
            if (play == null || play == paused) {
                handlePlayerEvent("keyboardToggle", 0.0)
            }
        }
    }

    @Synchronized
    fun setResizeMode(mode: PlayerResizeMode) {
        rememberedResizeMode = mode
        applyResizeMode()
    }

    @Synchronized
    fun setPictureInPictureActive(active: Boolean) {
        pictureInPictureActive = active
        applyResizeMode()
    }

    private fun applyResizeMode() {
        val mode = desktopEffectiveResizeMode(rememberedResizeMode, pictureInPictureActive)
        handle.takeIf { it != 0L }?.let { current ->
            NativePlayerBridge.setResizeMode(
                handle = current,
                mode = when (mode) {
                    PlayerResizeMode.Fit -> 0
                    PlayerResizeMode.Fill -> 1
                    PlayerResizeMode.Zoom -> 2
                    PlayerResizeMode.Stretch -> 3
                },
            )
        }
    }

    private fun handlePlayerEvent(type: String, value: Double) {
        if (type.shouldLogNativeControlEvent()) {
            log.d { "event received handle=$handle type=$type value=$value" }
        }
        when (type) {
            "cursorActivity" -> host.noteCursorActivity()
            "scrubChange" -> {
                // No per-event log: a drag sends these at pointer rate.
                val handled = onScrubChange(value.toLong())
                if (!handled) {
                    updateLocalProgress(value.toLong())
                }
            }
            "scrubFinish" -> {
                val scrubHandled = onScrubFinished(value.toLong())
                log.d { "scrubFinish positionMs=${value.toLong()} handled=$scrubHandled handle=$handle" }
                if (!scrubHandled) {
                    seekTo(value.toLong())
                }
            }
            "toggleFullscreen" -> {
                if (onEvent(type, value)) 
                    return
                if (DesktopPlayerPictureInPicture.isEnabled) {
                    DesktopPlayerPictureInPicture.toggle()
                } else {
                    toggleDesktopAppFullscreen(SwingUtilities.getWindowAncestor(host))
                    onDesktopFullscreenChanged()
                }
            }
            "dragWindow" -> NativePlayerBridge.beginWindowDrag(handle)
            "volumeChange" -> {
                setFallbackVolume(value.toFloat())
                onEvent(type, value)
            }
            "volumeChangeTemporary" -> {
                setTemporaryVolume(value.toFloat())
                onEvent(type, value)
            }
            "setPlaybackSpeed" -> {
                if (onEvent(type, value)) return
                setPlaybackSpeed(value.toFloat())
            }
            else -> {
                val eventHandled = onEvent(type, value)
                if (type.shouldLogNativeControlEvent()) {
                    log.d { "event delegated type=$type handled=$eventHandled handle=$handle" }
                }
                if (eventHandled) return
                val action = type.toPlayerControlsAction()
                if (action == null) return
                val actionHandled = onAction(action)
                log.d { "action delegated action=$action handled=$actionHandled handle=$handle" }
                if (!actionHandled) {
                    handleFallbackAction(action)
                }
            }
        }
    }

    @Synchronized
    private fun updateLocalProgress(positionMs: Long) {
        controlsState = controlsState.copy(positionMs = positionMs)
        updateControls(controlsState)
    }

    private fun handleFallbackAction(action: PlayerControlsAction) {
        log.d { "fallback action=$action handle=$handle" }
        when (action) {
            PlayerControlsAction.TogglePlayback,
            PlayerControlsAction.KeyboardTogglePlayback -> {
                val current = handle
                if (current == 0L) return
                val isEnded = NativePlayerBridge.isEnded(current)
                val isPaused = NativePlayerBridge.isPaused(current)
                if (isEnded) {
                    NativePlayerBridge.seekTo(current, 0L)
                    NativePlayerBridge.setPaused(current, false)
                } else {
                    NativePlayerBridge.setPaused(current, !isPaused)
                }
            }
            PlayerControlsAction.SeekBack,
            PlayerControlsAction.KeyboardSeekBack ->
                fallbackSeekBy(-controlsState.skipBackwardSeconds * 1_000L)
            PlayerControlsAction.SeekForward,
            PlayerControlsAction.KeyboardSeekForward ->
                fallbackSeekBy(controlsState.skipForwardSeconds * 1_000L)
            PlayerControlsAction.KeyboardVolumeDown -> adjustFallbackVolume(-10f)
            PlayerControlsAction.KeyboardVolumeUp -> adjustFallbackVolume(10f)
            PlayerControlsAction.PictureInPicture -> togglePictureInPictureFromShortcut()
            PlayerControlsAction.Speed -> cycleFallbackSpeed()
            else -> Unit
        }
    }

    fun togglePictureInPictureFromShortcut() {
        DesktopPlayerPictureInPicture.toggle()
    }

    override fun adjustVolumeBy(deltaFraction: Float): Boolean {
        adjustFallbackVolume(deltaFraction * 100f)
        return true
    }

    override fun currentVolumeLevel(): Float = currentVolumeLevel

    override fun setVideoZoom(scale: Float) {
        pendingVideoZoomScale = scale.coerceIn(0.25f, 4f)
        handle.takeIf { it != 0L }?.let(::applyVideoZoom)
    }

    private fun applyVideoZoom(current: Long) {
        // mpv video-zoom is log2 of the scale factor.
        val zoom = kotlin.math.ln(pendingVideoZoomScale.toDouble()) / kotlin.math.ln(2.0)
        if (!NativePlayerBridge.setStringProperty(current, "video-zoom", zoom.toString())) {
            log.w { "mpv rejected video-zoom handle=$current" }
        }
    }

    override fun setAudioPassthroughEnabled(enabled: Boolean) {
        pendingAudioPassthroughEnabled = enabled
        handle.takeIf { it != 0L }?.let { current ->
            applyAudioPassthrough(current)
            // Center mix is inactive under passthrough; rebuild without it
            // (and restore it when passthrough turns back off).
            if (pendingCenterMixLevelDb != 0) applyAudioFilterChain(current)
        }
    }

    override val supportsAudioDelay: Boolean = true

    override fun setAudioDelayMs(delayMs: Int) {
        pendingAudioDelayMs = delayMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS)
        handle.takeIf { it != 0L }?.let(::applyAudioDelay)
    }

    private fun applyAudioDelay(current: Long) {
        // mpv audio-delay is in seconds; positive plays the audio later,
        // matching the interface contract. Kotlin's Double.toString always
        // uses a dot, so this is locale-safe.
        val seconds = pendingAudioDelayMs / 1000.0
        if (!NativePlayerBridge.setStringProperty(current, "audio-delay", seconds.toString())) {
            log.w { "mpv rejected audio-delay handle=$current" }
        }
    }

    override fun setAudioDownmix(
        enabled: Boolean,
        channels: AudioOutputChannels,
        maintainOriginalVolume: Boolean,
    ) {
        pendingDownmixEnabled = enabled
        pendingDownmixChannels = channels
        pendingDownmixMaintainOriginalVolume = maintainOriginalVolume
        handle.takeIf { it != 0L }?.let(::applyAudioDownmix)
    }

    private fun applyAudioDownmix(current: Long) {
        // mpv downmixes to the requested layout itself; "auto" hands the
        // choice back to the output device. Passthrough (audio-spdif)
        // still wins for encoded streams, which mpv does not decode.
        // maintainOriginalVolume maps to mpv's downmix normalization:
        // normalizing lowers the overall level, maintaining does not.
        val layout = if (pendingDownmixEnabled) {
            pendingDownmixChannels.ffmpegLayoutName
        } else {
            "auto"
        }
        if (!NativePlayerBridge.setStringProperty(current, "audio-channels", layout)) {
            log.w { "mpv rejected audio-channels handle=$current" }
        }
        val normalize = if (pendingDownmixMaintainOriginalVolume) "no" else "yes"
        if (!NativePlayerBridge.setStringProperty(current, "audio-normalize-downmix", normalize)) {
            log.w { "mpv rejected audio-normalize-downmix handle=$current" }
        }
    }

    private fun applyAudioPassthrough(current: Long) {
        val codecs = if (pendingAudioPassthroughEnabled) {
            "ac3,eac3,dts,dts-hd,truehd"
        } else {
            ""
        }
        if (!NativePlayerBridge.setStringProperty(current, "audio-spdif", codecs)) {
            log.w { "mpv rejected audio-spdif handle=$current" }
        }
    }

    @Synchronized
    private fun adjustFallbackVolume(delta: Float) {
        val current = handle
        if (current != 0L) {
            val currentLevel = resolveDesktopPlayerVolumeLevel(
                requestedLevel = null,
                currentLevel = currentVolumeLevel,
                rememberedLevel = rememberedVolumeLevel,
            )
            val nextLevel = (currentLevel + (delta / 100f)).coerceDesktopPlayerVolumeLevel()
            setFallbackVolume(nextLevel)
        }
    }

    @Synchronized
    private fun setFallbackVolume(level: Float) {
        val current = handle
        if (current != 0L) {
            val nextLevel = level.coerceDesktopPlayerVolumeLevel()
            rememberedVolumeLevel = nextLevel
            currentVolumeLevel = nextLevel
            DesktopPlayerVolumeStorage.saveVolumeLevel(nextLevel)
            NativePlayerBridge.setVolume(current, nextLevel)
            controlsState = controlsState.copy(volumeLevel = nextLevel)
            updateControls(controlsState)
        }
    }

    @Synchronized
    private fun setTemporaryVolume(level: Float) {
        val current = handle
        if (current != 0L) {
            val nextLevel = level.coerceDesktopPlayerVolumeLevel()
            currentVolumeLevel = nextLevel
            NativePlayerBridge.setVolume(current, nextLevel)
            controlsState = controlsState.copy(volumeLevel = nextLevel)
            updateControls(controlsState)
        }
    }

    @Synchronized
    private fun applyRememberedVolume() {
        val current = handle
        if (current == 0L) return
        val level = rememberedVolumeLevel.coerceDesktopPlayerVolumeLevel()
        currentVolumeLevel = level
        NativePlayerBridge.setVolume(current, level)
        controlsState = controlsState.copy(volumeLevel = level)
        log.d { "applied remembered volume level=$level handle=$current" }
    }

    private fun fallbackSeekBy(offsetMs: Long) {
        val current = handle
        if (current != 0L) {
            NativePlayerBridge.seekBy(current, offsetMs)
        }
    }

    private fun cycleFallbackSpeed() {
        val current = handle
        if (current == 0L) return
        val speeds = listOf(1f, 1.25f, 1.5f, 2f)
        val currentSpeed = NativePlayerBridge.speed(current)
        val next = speeds.firstOrNull { it > currentSpeed + 0.01f } ?: speeds.first()
        NativePlayerBridge.setSpeed(current, next)
    }

    fun snapshot(): PlayerPlaybackSnapshot = readState(PlayerPlaybackSnapshot(isLoading = true)) { current ->
        val isLoading = NativePlayerBridge.isLoading(current)
        var isEnded = NativePlayerBridge.isEnded(current)
        val disc = discState?.takeIf { it.handle == current }
        if (disc != null) {
            when {
                // An extra ending returns to the feature instead of ending
                // the item; suppress the ended snapshot while switching.
                isEnded && disc.extraPlaying && disc.pendingSeekMs == null -> {
                    isEnded = false
                    selectDiscTitle(disc.list.featureIndex)
                }
                disc.pendingSeekMs != null -> {
                    isEnded = false
                    val loaded = NativePlayerBridge.stringProperty(current, disc.list.selectProperty)
                        .toIntOrNull() == disc.list.activeSelectId
                    if (loaded && !isLoading && NativePlayerBridge.durationMs(current) > 0L) {
                        val targetMs = disc.pendingSeekMs
                        discState = disc.copy(pendingSeekMs = null)
                        nativeSeekTo(current, targetMs)
                    }
                }
            }
        }
        snapshotTicksSinceVideoSizeRead++
        val videoSize = if (
            cachedVideoSizeHandle == current && !isLoading &&
            cachedVideoSize.width > 0 && snapshotTicksSinceVideoSizeRead < 8
        ) {
            cachedVideoSize
        } else {
            desktopMpvVideoSize { name -> NativePlayerBridge.stringProperty(current, name) }
                .also { size ->
                    cachedVideoSizeHandle = current
                    cachedVideoSize = size
                    snapshotTicksSinceVideoSizeRead = 0
                }
        }
        fallbackUserAgentHostToRemember?.let { url ->
            if (!isLoading && videoSize.width > 0) {
                fallbackUserAgentHostToRemember = null
                DesktopPlaybackUserAgent.rememberFallbackUserAgentHost(url)
            }
        }
        PlayerPlaybackSnapshot(
            isLoading = isLoading,
            isPlaying = !NativePlayerBridge.isPaused(current) && !isLoading && !isEnded,
            isEnded = isEnded,
            durationMs = NativePlayerBridge.durationMs(current),
            positionMs = NativePlayerBridge.positionMs(current),
            bufferedPositionMs = NativePlayerBridge.bufferedPositionMs(current),
            playbackSpeed = NativePlayerBridge.speed(current),
            videoWidth = videoSize.width,
            videoHeight = videoSize.height,
            discTitles = disc?.list?.titles.orEmpty(),
            activeDiscTitleIndex = disc?.list?.activeIndex ?: -1,
            discExtraPlaying = disc?.extraPlaying == true,
            discFeaturePositionMs = disc?.featurePositionMs ?: 0L,
        )
    }

    private inline fun <T> readState(fallback: T, read: (Long) -> T): T = synchronized(stateReadLock) {
        val current = handle
        if (current == 0L) fallback else runCatching { read(current) }.getOrDefault(fallback)
    }

    private fun awaitStateReads() = synchronized(stateReadLock) {}

    fun releaseBeforeNavigation(onReleased: () -> Unit) {
        releaseBeforeNavigation(onReleased, onReleaseFailed = {})
    }

    override fun releaseBeforeNavigation(
        onReleased: () -> Unit,
        onReleaseFailed: (String) -> Unit,
    ) {
        // Playback is ending for navigation: hand grown heap back once the
        // UI settles (delayed/coalesced in DesktopIdleGc; cancelled if a new
        // stream attaches first).
        DesktopIdleGc.scheduleAfterPlaybackOrIdle("releaseBeforeNavigation")
        synchronized(lifecycleLock) {
            releaseRequested = true
        }
        host.resetCursorVisibility()
        invalidateForRelease()
        val callback = ReleaseCallback(onReleased, onReleaseFailed)
        var shouldStart = false
        var immediateFailure: String? = null
        val worker = synchronized(lifecycleLock) {
            val active = releaseInFlight?.takeIf { it.isAlive }
            when {
                terminalReleaseFailure != null -> {
                    immediateFailure = terminalReleaseFailure
                    active ?: Thread.currentThread()
                }
                active != null && releaseTimedOut -> {
                    immediateFailure = "Native player is still shutting down. Please retry or quit Nuvio."
                    active
                }
                else -> {
                    releaseCallbacks += callback
                    active ?: Thread({
                    awaitThreadCompletion(disposeInFlight, "native teardown")
                    awaitInFlightCreates()
                    // A create worker publishes/configures its result on the EDT before leaving
                    // createsInFlight. Release must drain those already-queued callbacks before
                    // taking the final disposal snapshot: a stale publication can reject its
                    // handle and start a tracked disposal after the create thread has exited.
                    awaitSwingCallbacksQueuedByCreates()
                    awaitThreadCompletion(disposeInFlight, "native teardown queued by create")
                    var failureMessage = synchronized(lifecycleLock) { terminalReleaseFailure }
                    val current = if (failureMessage == null) detachPlayerHandle() else 0L
                    if (current != 0L) {
                        log.d { "pre-navigation dispose started handle=$current" }
                        awaitStateReads()
                        runCatching { nativeDispose(current) }
                            .onSuccess { log.d { "pre-navigation dispose completed handle=$current" } }
                            .onFailure { error ->
                                failureMessage = "Native player shutdown failed. Quit Nuvio before removing the player."
                                log.w(error) { "pre-navigation dispose failed handle=$current" }
                            }
                    }
                    val callbacks = synchronized(lifecycleLock) {
                        releaseInFlight = null
                        releaseTimedOut = false
                        if (failureMessage != null) terminalReleaseFailure = failureMessage
                        releaseCallbacks.toList().also { releaseCallbacks.clear() }
                    }
                    SwingUtilities.invokeLater {
                        callbacks.forEach { pending ->
                            val invoke = if (failureMessage == null) {
                                { pending.onReleased() }
                            } else {
                                { pending.onFailed(failureMessage) }
                            }
                            runCatching(invoke)
                                .onFailure { error -> log.w(error) { "release callback failed" } }
                        }
                    }
                }, "nuvio-player-release").apply {
                    isDaemon = true
                    releaseInFlight = this
                    releaseTimedOut = false
                    shouldStart = true
                }
            }
        }
        }
        if (immediateFailure != null) {
            SwingUtilities.invokeLater {
                runCatching { callback.onFailed(immediateFailure) }
                    .onFailure { error -> log.w(error) { "immediate release failure callback failed" } }
            }
            return
        }
        if (shouldStart) {
            worker.start()
            startReleaseWatchdog(worker)
        }
    }

    private fun startReleaseWatchdog(worker: Thread) {
        Thread({
            try {
                Thread.sleep(releaseTimeoutMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return@Thread
            }
            val callbacks = synchronized(lifecycleLock) {
                if (releaseInFlight !== worker || !worker.isAlive) return@synchronized emptyList()
                releaseTimedOut = true
                releaseCallbacks.toList().also { releaseCallbacks.clear() }
            }
            if (callbacks.isEmpty()) return@Thread
            SwingUtilities.invokeLater {
                callbacks.forEach { pending ->
                    runCatching {
                        pending.onFailed("Native player shutdown timed out. Please retry or quit Nuvio.")
                    }.onFailure { error -> log.w(error) { "release timeout callback failed" } }
                }
            }
        }, "nuvio-player-release-watchdog").apply {
            isDaemon = true
            start()
        }
    }

    fun dispose() {
        host.resetCursorVisibility()
        val accepted = synchronized(lifecycleLock) {
            if (releaseRequested) {
                false
            } else {
                pendingSource = null
                true
            }
        }
        if (!accepted) return
        performanceConfigJob?.cancel()
        performanceConfigJob = null
        logCaptureJob?.cancel()
        logCaptureJob = null
        logCaptureRaisedHandle = 0L
        appliedPerformanceConfig = null
        host.onPeerReady = null
        disposePlayerHandle()
        DesktopIdleGc.scheduleAfterPlaybackOrIdle("playerDispose")
    }

    private fun cancelPendingAttachment() {
        synchronized(lifecycleLock) {
            pendingSource = null
        }
        host.onPeerReady = null
    }

    private fun invalidateForRelease() {
        performanceConfigJob?.cancel()
        performanceConfigJob = null
        logCaptureJob?.cancel()
        logCaptureJob = null
        logCaptureRaisedHandle = 0L
        cancelPendingAttachment()
        host.onCursorActivity = null
        onAction = { false }
        onEvent = { _, _ -> false }
        onScrubChange = { false }
        onScrubFinished = { false }
    }

    private fun awaitInFlightCreates() {
        while (true) {
            val workers = synchronized(lifecycleLock) {
                createsInFlight.removeAll { worker -> !worker.isAlive }
                createsInFlight.toList()
            }
            if (workers.isEmpty()) return
            workers.forEach { worker -> awaitThreadCompletion(worker, "native create") }
        }
    }

    private fun awaitSwingCallbacksQueuedByCreates() {
        val completed = CountDownLatch(1)
        SwingUtilities.invokeLater { completed.countDown() }
        var interrupted = false
        while (true) {
            try {
                completed.await()
                break
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt()
            log.w { "interrupted while awaiting queued native create callbacks; completion was preserved" }
        }
    }

    private fun awaitThreadCompletion(thread: Thread?, operation: String) {
        if (thread == null || thread === Thread.currentThread()) return
        var interrupted = false
        while (thread.isAlive) {
            try {
                thread.join()
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt()
            log.w { "interrupted while awaiting $operation; completion was preserved" }
        }
    }

    private fun detachPlayerHandle(): Long = synchronized(lifecycleLock) {
        val current = handle
        handle = 0L
        lastSentControlsStructureKey = null
        current
    }

    private fun recordTerminalDisposeFailure(error: Throwable, operation: String, nativeHandle: Long) {
        synchronized(lifecycleLock) {
            terminalReleaseFailure = "Native player shutdown failed. Quit Nuvio before removing the player."
        }
        log.w(error) { "$operation dispose failed handle=$nativeHandle" }
    }

    /** Must be called while holding [lifecycleLock]. */
    private fun startTrackedDisposeLocked(current: Long) {
        val prior = disposeInFlight?.takeIf { it.isAlive }
        disposeInFlight = Thread(
            {
                awaitThreadCompletion(prior, "prior native teardown")
                awaitStateReads()
                runCatching { nativeDispose(current) }
                    .onFailure { error -> recordTerminalDisposeFailure(error, "native", current) }
            },
            "nuvio-player-dispose",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun disposePlayerHandle() {
        synchronized(lifecycleLock) {
            if (releaseRequested) return
            val current = handle
            if (current == 0L) return
            handle = 0L
            lastSentControlsStructureKey = null
            // Register and start teardown atomically so terminal release cannot sample an empty
            // worker slot between detaching the handle and starting native disposal.
            startTrackedDisposeLocked(current)
        }
    }

    override fun play() {
        log.d { "play handle=$handle" }
        handle.takeIf { it != 0L }?.let { NativePlayerBridge.setPaused(it, false) }
    }

    override fun pause() {
        log.d { "pause handle=$handle" }
        handle.takeIf { it != 0L }?.let { NativePlayerBridge.setPaused(it, true) }
    }

    override fun seekTo(positionMs: Long) {
        log.d { "seekTo positionMs=$positionMs handle=$handle" }
        handle.takeIf { it != 0L }?.let { nativeSeekTo(it, positionMs) }
    }

    override fun trySeekTo(positionMs: Long): Boolean {
        val current = handle.takeIf { it != 0L } ?: return false
        log.d { "trySeekTo positionMs=$positionMs handle=$current" }
        nativeSeekTo(current, positionMs)
        return true
    }

    override fun seekBy(offsetMs: Long) {
        log.d { "seekBy offsetMs=$offsetMs handle=$handle" }
        handle.takeIf { it != 0L }?.let { NativePlayerBridge.seekBy(it, offsetMs) }
    }

    override fun playWithoutAudio() {
        val pending = pendingSource ?: return
        val positionMs = handle.takeIf { it != 0L }
            ?.let { current -> runCatching { NativePlayerBridge.positionMs(current) }.getOrNull() }
            ?: pending.initialPositionMs
        attach(
            sourceUrl = pending.sourceUrl,
            sourceHeaders = pending.headerLines.toHeaderMap(),
            lavfOptions = pending.lavfOptions,
            playWhenReady = pending.playWhenReady,
            initialPositionMs = positionMs.coerceAtLeast(0L),
            initialProgressFraction = pending.initialProgressFraction,
            decoderPriority = pending.decoderPriority,
            nvidiaRtxSuperResolutionEnabled = pending.nvidiaRtxSuperResolutionEnabled,
            nvidiaRtxHdrEnabled = pending.nvidiaRtxHdrEnabled,
            disableAudio = true,
            onError = pending.onError,
        )
    }

    override fun retry() {
        val pending = pendingSource ?: return
        attach(
            sourceUrl = pending.sourceUrl,
            sourceAudioUrl = pending.sourceAudioUrl,
            sourceHeaders = pending.requestedHeaders,
            lavfOptions = pending.lavfOptions,
            playWhenReady = pending.playWhenReady,
            initialPositionMs = pending.initialPositionMs,
            initialProgressFraction = pending.initialProgressFraction,
            decoderPriority = pending.decoderPriority,
            nvidiaRtxSuperResolutionEnabled = pending.nvidiaRtxSuperResolutionEnabled,
            nvidiaRtxHdrEnabled = pending.nvidiaRtxHdrEnabled,
            onError = pending.onError,
        )
    }

    override fun networkSpeedBytesPerSecond(): Long? {
        val current = handle
        if (current == 0L || releaseRequested) return null
        // mpv reports the demuxer cache fill rate in bytes/second; it is
        // absent (empty) for local files and before the cache starts.
        return NativePlayerBridge.stringProperty(current, "cache-speed")
            .toLongOrNull()
            ?.takeIf { it >= 0L }
    }

    override fun setPlaybackSpeed(speed: Float) {
        log.d { "setPlaybackSpeed speed=$speed handle=$handle" }
        handle.takeIf { it != 0L }?.let { NativePlayerBridge.setSpeed(it, speed) }
    }

    override fun getAudioTracks(): List<AudioTrack> {
        val current = handle.takeIf { it != 0L } ?: return emptyList()
        val rawJson = runCatching { NativePlayerBridge.audioTracksJson(current) }
            .getOrElse { return emptyList() }
        synchronized(trackCacheLock) {
            if (cachedAudioTracksHandle == current && cachedAudioTracksJson == rawJson) {
                return cachedAudioTracks
            }
        }
        val decoded = decodeTracksJson(rawJson) ?: return emptyList()
        val tracks = decoded.map { track ->
            AudioTrack(
                index = track.index,
                id = track.id,
                label = track.label,
                language = track.language.takeUnless(String::isBlank),
                isSelected = track.selected,
            )
        }
        synchronized(trackCacheLock) {
            // A concurrent caller may have cached the same JSON first; keep
            // one canonical instance so identity checks stay stable.
            if (cachedAudioTracksHandle == current && cachedAudioTracksJson == rawJson) {
                return cachedAudioTracks
            }
            cachedAudioTracksHandle = current
            cachedAudioTracksJson = rawJson
            cachedAudioTracks = tracks
        }
        return tracks
    }

    override suspend fun getChapters(): List<PlayerChapter> {
        if (!PlayerSettingsRepository.uiState.value.androidExoChaptersEnabled) return emptyList()
        val current = handle.takeIf { it != 0L } ?: return emptyList()
        val count = NativePlayerBridge.stringProperty(current, "chapter-list/count").toIntOrNull() ?: return emptyList()
        return (0 until count).mapNotNull { index ->
            val seconds = NativePlayerBridge.stringProperty(current, "chapter-list/$index/time").toDoubleOrNull()
                ?: return@mapNotNull null
            PlayerChapter(
                startMs = (seconds * 1000.0).toLong(),
                title = NativePlayerBridge.stringProperty(current, "chapter-list/$index/title").takeIf { it.isNotBlank() },
            )
        }
    }

    override suspend fun refreshDiscTitles() = refreshDiscTitlesNow()

    private fun refreshDiscTitlesNow() {
        val current = handle.takeIf { it != 0L } ?: return
        val existing = discState?.takeIf { it.handle == current }
        if (existing != null && existing.pendingSeekMs != null) return
        val parsed = mpvDiscTitles { name ->
            NativePlayerBridge.stringProperty(current, name).takeIf { it.isNotBlank() }
        }
        if (parsed == null) {
            if (existing != null) discState = null
            return
        }
        if (existing == null) {
            // First sight of a disc: mpv may have opened a menu-length
            // title; the feature is what the item's resume position means.
            val initialPositionMs = pendingSource?.initialPositionMs ?: 0L
            discState = DiscState(handle = current, list = parsed, featurePositionMs = initialPositionMs)
            log.i {
                "disc titles=${parsed.titles.size} feature=${parsed.featureIndex} " +
                    "active=${parsed.activeIndex} via=${parsed.selectProperty}"
            }
            if (parsed.activeIndex != parsed.featureIndex) {
                selectDiscTitle(parsed.featureIndex)
            }
        } else if (existing.list.titles != parsed.titles ||
            existing.list.activeIndex != parsed.activeIndex
        ) {
            // Keep details already filled in (chapter count, languages).
            val merged = parsed.copy(
                titles = parsed.titles.mapIndexed { index, title ->
                    val old = existing.list.titles.getOrNull(index)
                    if (old == null) title else title.copy(
                        chapterCount = old.chapterCount,
                        audioLanguages = old.audioLanguages,
                        subtitleLanguages = old.subtitleLanguages,
                    )
                },
            )
            discState = existing.copy(list = merged)
        }
    }

    override fun selectDiscTitle(index: Int) {
        val current = handle.takeIf { it != 0L } ?: return
        val disc = discState?.takeIf { it.handle == current } ?: return
        if (index !in disc.list.titles.indices || index == disc.list.activeIndex) return
        val featurePositionMs = if (disc.extraPlaying) {
            disc.featurePositionMs
        } else {
            NativePlayerBridge.positionMs(current).coerceAtLeast(0L)
        }
        val targetMs = if (index == disc.list.featureIndex) featurePositionMs else 0L
        discState = disc.copy(
            list = disc.list.copy(activeIndex = index),
            featurePositionMs = featurePositionMs,
            pendingSeekMs = targetMs,
        )
        log.i { "selectDiscTitle index=$index targetMs=$targetMs via=${disc.list.selectProperty}" }
        NativePlayerBridge.setStringProperty(
            current,
            disc.list.selectProperty,
            disc.list.selectIds[index].toString(),
        )
    }

    override fun loadDiscTitleDetails() {
        // The active title may have moved since the list was read (disc
        // menu navigation); re-read before filling in its details.
        refreshDiscTitlesNow()
        val current = handle.takeIf { it != 0L } ?: return
        val disc = discState?.takeIf { it.handle == current } ?: return
        val chapterCount = NativePlayerBridge.stringProperty(current, "chapter-list/count")
            .toIntOrNull()?.coerceAtLeast(0) ?: 0
        val trackCount = NativePlayerBridge.stringProperty(current, "track-list/count")
            .toIntOrNull() ?: 0
        val audioLanguages = LinkedHashSet<String>()
        val subtitleLanguages = LinkedHashSet<String>()
        for (i in 0 until trackCount) {
            val language = NativePlayerBridge.stringProperty(current, "track-list/$i/lang")
                .trim().takeIf { it.isNotBlank() } ?: continue
            when (NativePlayerBridge.stringProperty(current, "track-list/$i/type")) {
                "audio" -> audioLanguages += language
                "sub" -> subtitleLanguages += language
            }
        }
        val titles = disc.list.titles.mapIndexed { index, title ->
            if (index != disc.list.activeIndex) title else title.copy(
                chapterCount = chapterCount,
                audioLanguages = audioLanguages.toList(),
                subtitleLanguages = subtitleLanguages.toList(),
            )
        }
        if (titles != disc.list.titles) {
            discState = disc.copy(list = disc.list.copy(titles = titles))
        }
    }

    override suspend fun getMediaInfo(): PlayerMediaInfo {
        val current = handle.takeIf { it != 0L } ?: return PlayerMediaInfo()
        return mpvMediaInfo { name -> NativePlayerBridge.stringProperty(current, name).takeIf { it.isNotBlank() } }
    }

    override fun getSubtitleTracks(): List<SubtitleTrack> {
        val current = handle.takeIf { it != 0L } ?: return emptyList()
        val rawJson = runCatching { NativePlayerBridge.subtitleTracksJson(current) }
            .getOrElse { return emptyList() }
        val externalVersion = externalSubtitleVersion
        synchronized(trackCacheLock) {
            if (cachedSubtitleTracksHandle == current &&
                cachedSubtitleTracksJson == rawJson &&
                cachedSubtitleTracksExternalVersion == externalVersion
            ) {
                return cachedSubtitleTracks
            }
        }
        val decoded = decodeTracksJson(rawJson) ?: return emptyList()
        // Only paid on a cache miss: 1 + 2-3 JNI property reads per track.
        val externalTrackIds = externalSubtitleTrackIds(current)
        val tracks = decoded
            .filterNot { it.id in externalTrackIds }
            .map { track ->
                SubtitleTrack(
                    index = track.index,
                    id = track.id,
                    label = track.label.takeUnless { it.equals(track.language, ignoreCase = true) }.orEmpty(),
                    language = track.language.takeUnless(String::isBlank),
                    isSelected = track.selected,
                    isForced = track.forced || inferForcedSubtitleTrack(
                        label = track.label,
                        language = track.language,
                        trackId = track.id,
                    ),
                    formatBadge = subtitleFormatBadgeForCodec(track.codec),
                )
            }
        synchronized(trackCacheLock) {
            if (cachedSubtitleTracksHandle == current &&
                cachedSubtitleTracksJson == rawJson &&
                cachedSubtitleTracksExternalVersion == externalVersion
            ) {
                return cachedSubtitleTracks
            }
            cachedSubtitleTracksHandle = current
            cachedSubtitleTracksJson = rawJson
            cachedSubtitleTracksExternalVersion = externalVersion
            cachedSubtitleTracks = tracks
        }
        return tracks
    }

    private fun externalSubtitleTrackIds(current: Long): Set<String> {
        val count = NativePlayerBridge.stringProperty(current, "track-list/count").toIntOrNull() ?: return emptySet()
        return (0 until count)
            .filter { index ->
                NativePlayerBridge.stringProperty(current, "track-list/$index/type") == "sub" &&
                    NativePlayerBridge.stringProperty(current, "track-list/$index/external") == "yes"
            }
            .map { index -> NativePlayerBridge.stringProperty(current, "track-list/$index/id") }
            .toSet()
    }

    override fun applyAudioLanguagePreferences(languages: List<String>) {
        handle.takeIf { it != 0L }?.let { NativePlayerBridge.setAudioLanguages(it, languages.joinToString(",")) }
        val trackIndex = findPreferredAudioTrackIndex(getAudioTracks(), languages)
        if (trackIndex >= 0) selectAudioTrack(trackIndex)
    }

    override fun selectAudioTrack(index: Int) {
        val current = handle.takeIf { it != 0L } ?: return
        // Cached list (native JSON is observe-invalidated): selecting a
        // track no longer pays a fresh JNI track-list rebuild + decode.
        val tracks = getAudioTracks()
        val trackId = resolveTrackId(index, tracks.map { it.index to it.id }) ?: run {
            log.w { "selectAudioTrack missing track index=$index count=${tracks.size} handle=$current" }
            return
        }
        log.d { "selectAudioTrack index=$index trackId=$trackId count=${tracks.size} handle=$current" }
        NativePlayerBridge.selectAudioTrack(current, trackId)
    }

    override fun selectSubtitleTrack(index: Int) {
        // Any explicit track choice (embedded or off) invalidates a pending
        // RTL fixed-copy swap for the previous external subtitle.
        externalSubtitleVersion++
        val current = handle.takeIf { it != 0L } ?: return
        if (index < 0) {
            log.d { "selectSubtitleTrack off handle=$current" }
            NativePlayerBridge.selectSubtitleTrack(current, -1)
            return
        }
        val tracks = getSubtitleTracks()
        val trackId = resolveTrackId(index, tracks.map { it.index to it.id }) ?: run {
            log.w { "selectSubtitleTrack missing track index=$index count=${tracks.size} handle=$current" }
            return
        }
        log.d { "selectSubtitleTrack index=$index trackId=$trackId count=${tracks.size} handle=$current" }
        NativePlayerBridge.selectSubtitleTrack(current, trackId)
        applyPendingEngineSettings()
    }

    override fun setSubtitleUri(url: String) {
        log.d { "setSubtitleUri ${url.toPlaybackLogKey()} handle=$handle" }
        externalSubtitleVersion++
        val version = externalSubtitleVersion
        handle.takeIf { it != 0L }?.let { current ->
            NativePlayerBridge.clearExternalSubtitles(current)
            NativePlayerBridge.addSubtitleUrl(current, url)
            // Legacy Hebrew SRT/VTT: load the original immediately (no added
            // latency for the common case), then swap in a punctuation-fixed
            // local copy if detection fires and this subtitle is still current.
            subtitleRtlScope.launch {
                val fixedPath = prepareRtlFixedSubtitleCopy(url) ?: return@launch
                if (handle != current || externalSubtitleVersion != version) return@launch
                if (!hasSelectedExternalSubtitle(current)) return@launch
                log.d { "setSubtitleUri using RTL-fixed subtitle copy" }
                externalSubtitleVersion++
                NativePlayerBridge.clearExternalSubtitles(current)
                NativePlayerBridge.addSubtitleUrl(current, fixedPath)
                applyPendingEngineSettings()
            }
        }
    }

    private fun hasSelectedExternalSubtitle(current: Long): Boolean {
        val count = NativePlayerBridge.stringProperty(current, "track-list/count")
            .toIntOrNull() ?: return false
        return (0 until count).any { index ->
            NativePlayerBridge.stringProperty(current, "track-list/$index/type") == "sub" &&
                NativePlayerBridge.stringProperty(current, "track-list/$index/external") == "yes" &&
                NativePlayerBridge.stringProperty(current, "track-list/$index/selected") == "yes"
        }
    }

    override fun clearExternalSubtitle() {
        log.d { "clearExternalSubtitle handle=$handle" }
        externalSubtitleVersion++
        handle.takeIf { it != 0L }?.let(NativePlayerBridge::clearExternalSubtitles)
    }

    override fun clearExternalSubtitleAndSelect(trackIndex: Int) {
        val current = handle.takeIf { it != 0L } ?: return
        val trackId = if (trackIndex < 0) {
            -1
        } else {
            val tracks = getSubtitleTracks()
            resolveTrackId(trackIndex, tracks.map { it.index to it.id }) ?: run {
                log.w { "clearExternalSubtitleAndSelect missing track index=$trackIndex count=${tracks.size} handle=$current" }
                return
            }
        }
        log.d { "clearExternalSubtitleAndSelect trackIndex=$trackIndex trackId=$trackId handle=$current" }
        externalSubtitleVersion++
        NativePlayerBridge.clearExternalSubtitlesAndSelect(current, trackId)
        applyPendingEngineSettings()
    }

    override fun setSubtitleVisible(visible: Boolean) {
        handle.takeIf { it != 0L }?.let { NativePlayerBridge.setSubtitleVisible(it, visible) }
    }

    override fun setSubtitleDelayMs(delayMs: Int) {
        val clamped = delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS)
        pendingSubtitleDelayMs = clamped
        handle.takeIf { it != 0L }?.let { current ->
            NativePlayerBridge.setSubtitleDelayMs(current, clamped)
        }
    }

    override val supportsAssStyleCustomization = true

    override val rendersAssNatively = true

    override fun applySubtitleStyle(style: SubtitleStyleState, useLibass: Boolean) {
        pendingSubtitleStyle = style
        pendingUseLibass = !style.appearance.customizeAss
        handle.takeIf { it != 0L }?.let { current ->
            applySubtitleStyle(current, style, !style.appearance.customizeAss)
        }
    }

    override val supportsAudioAmplification: Boolean = true

    override fun setAudioAmplificationDb(db: Int) {
        pendingAudioAmplificationDb = db
        handle.takeIf { it != 0L }?.let(::applyAudioFilterChain)
    }

    override val supportsNightMode: Boolean = true

    override fun setNightMode(mode: NightMode) {
        pendingNightMode = mode
        handle.takeIf { it != 0L }?.let(::applyAudioFilterChain)
    }

    override fun isCenterMixActive(): Boolean {
        val current = handle.takeIf { it != 0L } ?: return false
        // Encoded passthrough is never decoded, so `af` cannot touch it.
        if (pendingAudioPassthroughEnabled) return false
        // State building may ask on every recomposition; one mpv property
        // read per second is plenty for a layout that changes per track.
        val now = System.currentTimeMillis()
        val layout = if (now - cachedAudioLayoutAtMs < 1_000L) {
            cachedAudioLayout
        } else {
            readAudioLayout(current).also {
                cachedAudioLayout = it
                cachedAudioLayoutAtMs = now
            }
        }
        return desktopCenterMixPanFilter(layout, 1) != null
    }

    override fun setCenterMixLevelDb(db: Int) {
        pendingCenterMixLevelDb = db.coerceIn(CENTER_MIX_LEVEL_MIN_DB, CENTER_MIX_LEVEL_MAX_DB)
        handle.takeIf { it != 0L }?.let(::applyAudioFilterChain)
    }

    private fun readAudioLayout(current: Long): String? =
        runCatching { NativePlayerBridge.stringProperty(current, "audio-params/hr-channels") }
            .getOrDefault("")
            .trim()
            .takeIf { it.isNotEmpty() }

    /** Boost + Night Mode + center mix share one mpv `af` chain; see [desktopAudioFilterChain]. */
    private fun applyAudioFilterChain(current: Long) {
        val layout = if (pendingCenterMixLevelDb != 0 && !pendingAudioPassthroughEnabled) {
            readAudioLayout(current)
        } else {
            null
        }
        appliedCenterMixLayout = layout?.takeIf {
            desktopCenterMixPanFilter(it, pendingCenterMixLevelDb) != null
        }
        val chain = desktopAudioFilterChain(
            pendingAudioAmplificationDb,
            pendingNightMode,
            centerMixLevelDb = pendingCenterMixLevelDb,
            centerMixLayout = appliedCenterMixLayout,
        )
        if (!NativePlayerBridge.setStringProperty(current, "af", chain)) {
            log.w { "mpv rejected af chain handle=$current" }
        }
    }

    override fun setAnimePresetIndex(index: Int) {
        pendingAnimePresetIndex = index.coerceIn(0, 3)
        handle.takeIf { it != 0L }?.let { DesktopAnimeShaders.apply(it, pendingAnimePresetIndex) }
    }

    /**
     * Applies the mpv render/cache tier for the current effective
     * performance mode (see [desktopMpvPlaybackOptions]). The native bridge
     * only sees hardware probes at create time, so this is what makes the
     * fast-profile options follow low-end detection / the manual setting
     * instead of unified-memory alone. Deduped per handle+value so the
     * watcher below does not re-apply (and recompile shaders) on attach.
     */
    private fun applyPerformancePlaybackConfig(current: Long) {
        if (handle != current) return
        val performanceEnabled = runCatching { PerformanceSettingsRepository.isEnabled }
            .getOrDefault(false)
        if (appliedPerformanceConfig == current to performanceEnabled) return
        appliedPerformanceConfig = current to performanceEnabled
        val rejected = synchronized(stateReadLock) {
            if (handle != current) {
                emptyList()
            } else {
                applyDesktopMpvPlaybackOptions(
                    handle = current,
                    performanceEnabled = performanceEnabled,
                    hostOs = DesktopHostOs.current,
                    setProperty = NativePlayerBridge::setStringProperty,
                )
            }
        }
        log.i {
            "mpv playback config handle=$current performance=$performanceEnabled " +
                "lowEnd=${runCatching { PerformanceSettingsRepository.isAutoDetectedLowEnd }.getOrDefault(false)} " +
                "options=${desktopMpvPlaybackOptions(performanceEnabled, DesktopHostOs.current).joinToString(",") { (name, value) -> "$name=$value" }}" +
                if (rejected.isEmpty()) "" else " rejected=${rejected.joinToString(",")}"
        }
    }

    /** Manual performance-mode toggles apply to the running player, live. */
    private fun ensurePerformanceConfigWatcher() {
        if (performanceConfigJob?.isActive == true) return
        performanceConfigJob = performanceConfigScope.launch {
            PerformanceSettingsRepository.effectiveEnabled.collect {
                handle.takeIf { it != 0L }?.let(::applyPerformancePlaybackConfig)
            }
        }
    }

    /**
     * In-app debug capture raises the live player's mpv floor to info and
     * restores the native env floor (warn normally) when capture turns off.
     * Only a handle capture itself raised is restored, so an env-requested
     * info floor (NUVIO_DEBUG) is never lowered by toggling capture.
     */
    private fun ensureLogCaptureWatcher() {
        if (logCaptureJob?.isActive == true) return
        logCaptureJob = performanceConfigScope.launch {
            InAppLogger.captureEnabled.collect { enabled ->
                val current = handle
                if (enabled) {
                    if (current != 0L && logCaptureRaisedHandle != current) {
                        logCaptureRaisedHandle = current
                        runCatching { nativeSetLogLevel(current, true) }
                    }
                } else {
                    val raised = logCaptureRaisedHandle
                    if (raised != 0L) {
                        logCaptureRaisedHandle = 0L
                        runCatching { nativeSetLogLevel(raised, false) }
                    }
                }
            }
        }
    }

    /**
     * One-shot hwdec verification per attach. The Windows bridge pins
     * `hwdec=d3d11va` pre-init only for unified-memory/RTX, so an Intel GPU
     * that missed that probe can still negotiate copy-back decode, which a
     * Surface Go 2 cannot afford at 1080p: poll `hwdec-current` until the
     * decoder is up, pin zero-copy d3d11va if it landed on a copy-back/DXVA2
     * path (Windows only), and log the outcome exactly once with codec/VO
     * so a lag report can be diagnosed from the log alone. A confirmed
     * software decode of AV1/Hi10P (no hw path on UHD 615) gets the
     * graceful-degradation fallback even outside performance mode.
     * Software-priority (decoderPriority == 2) is the user's explicit
     * choice: logged, but never pinned or retuned.
     */
    private fun verifyHwdecOnce(created: Long, decoderPriority: Int) {
        Thread({
            fun readProperty(name: String): String = synchronized(stateReadLock) {
                if (handle != created) {
                    ""
                } else {
                    runCatching { NativePlayerBridge.stringProperty(created, name) }
                        .getOrDefault("")
                        .trim()
                }
            }
            fun setProperty(name: String, value: String): Boolean = synchronized(stateReadLock) {
                handle == created &&
                    runCatching { NativePlayerBridge.setStringProperty(created, name, value) }
                        .getOrDefault(false)
            }

            var hwdecCurrent = ""
            var attempts = 0
            while (attempts < HWDEC_VERIFY_ATTEMPTS && hwdecCurrent.isBlank()) {
                if (handle != created || releaseRequested) return@Thread
                hwdecCurrent = readProperty("hwdec-current")
                if (hwdecCurrent.isBlank()) {
                    attempts++
                    runCatching { Thread.sleep(HWDEC_VERIFY_POLL_MS) }
                }
            }
            if (handle != created || releaseRequested) return@Thread
            val pinned = DesktopHostOs.current == DesktopHostOs.WINDOWS &&
                decoderPriority != 2 &&
                desktopMpvHwdecNeedsZeroCopyPin(hwdecCurrent) &&
                setProperty("hwdec", "d3d11va")
            val finalHwdec = if (pinned) {
                runCatching { Thread.sleep(HWDEC_VERIFY_POLL_MS) }
                readProperty("hwdec-current")
            } else {
                hwdecCurrent
            }
            if (handle != created || releaseRequested) return@Thread
            val codec = readProperty("current-tracks/video/codec")
            val softwareFallback = decoderPriority != 2 &&
                desktopMpvNeedsSoftwareFallbackTuning(
                    codec = codec,
                    codecProfile = readProperty("current-tracks/video/codec-profile"),
                    pixelFormat = readProperty("video-params/pixelformat"),
                    hwdecCurrent = finalHwdec,
                ) &&
                setProperty("vd-lavc-skiploopfilter", "nonkey") &&
                setProperty("framedrop", "decoder+vo")
            log.i {
                "hwdec-current=${hwdecCurrent.ifBlank { "unknown" }} handle=$created " +
                    "codec=${codec.ifBlank { "unknown" }} " +
                    "vo=${readProperty("current-vo").ifBlank { "unknown" }} " +
                    "software=${desktopMpvIsSoftwareDecode(finalHwdec)} " +
                    "zeroCopyPin=$pinned final=${finalHwdec.ifBlank { "unknown" }} " +
                    "softwareFallbackTuning=$softwareFallback"
            }
        }, "nuvio-hwdec-verify").apply {
            isDaemon = true
            start()
        }
    }

    private fun applyPendingEngineSettings() {
        val current = handle.takeIf { it != 0L } ?: return
        applyAudioFilterChain(current)
        if (pendingVideoZoomScale != 1f) applyVideoZoom(current)
        if (pendingAudioPassthroughEnabled) applyAudioPassthrough(current)
        applyAudioDelay(current)
        applyAudioDownmix(current)
        // Unconditional: a scope/perf change to 0 must clear a chain a
        // previous item applied on this handle (apply caches, so a repeat
        // of the same chain is a no-op).
        DesktopAnimeShaders.apply(current, pendingAnimePresetIndex)
        pendingSubtitleDelayMs?.let { delayMs ->
            NativePlayerBridge.setSubtitleDelayMs(current, delayMs)
        }
        pendingSubtitleStyle?.let { style ->
            applySubtitleStyle(current, style, pendingUseLibass)
        }
    }

    private fun applySubtitleStyle(handle: Long, style: SubtitleStyleState, useLibass: Boolean) {
        val shadow = style.toMpvSubtitleShadow()
        NativePlayerBridge.applySubtitleStyle(
            handle = handle,
            textColor = style.textColor.toMpvColorString(),
            backgroundColor = style.backgroundColor.toMpvColorString(),
            outlineColor = shadow.outlineColor,
            outlineSize = shadow.outlineSize,
            bold = style.bold,
            fontSize = style.toMpvSubtitleFontSize(),
            subPos = style.toMpvSubtitlePosition(),
            useLibass = useLibass,
            stripSdh = style.stripSdh,
        )
        NativePlayerBridge.setSubtitleAppearance(
            handle = handle,
            font = SubtitleFontResolver.mpvFontName(style.appearance.fontId),
            fontsDir = SubtitleFontResolver.fontsDir(),
            shadowColor = shadow.color,
            shadowOffset = shadow.offset,
            // mpv has one sub-blur for outline+shadow: hand the bridges the
            // single effective value (per-line box excluded, perf-capped,
            // shadow included) so their dedupe cache can never desync from
            // what mpv actually has. No post-hoc sub-blur overwrite below.
            shadowBlur = style.mpvEffectiveSubtitleBlur(shadow.blur),
        )
        // Per-line background: the bridges hardcode background-box and (Windows)
        // cache unchanged style fields, so re-assert border style + outline here
        // on every apply. opaque-box draws the box in the outline slot, hence the
        // background colour and a minimum padding size (Enhanced iOS does the same).
        val borderStyle = style.mpvSubtitleBorderStyle
        val perLineBox = borderStyle == "opaque-box"
        val effectiveOutlineColor =
            if (perLineBox) style.backgroundColor.toMpvColorString() else shadow.outlineColor
        val effectiveOutlineSize =
            if (perLineBox) maxOf(shadow.outlineSize, 1f) else shadow.outlineSize
        NativePlayerBridge.setStringProperty(handle, "sub-border-style", borderStyle)
        NativePlayerBridge.setStringProperty(handle, "sub-outline-color", effectiveOutlineColor)
        // Linux bridge uses the legacy sub-border-* aliases; set both spellings so
        // the outline applies regardless of which the bundled mpv accepts.
        NativePlayerBridge.setStringProperty(handle, "sub-border-color", effectiveOutlineColor)
        NativePlayerBridge.setStringProperty(handle, "sub-outline-size", effectiveOutlineSize.toString())
        NativePlayerBridge.setStringProperty(handle, "sub-border-size", effectiveOutlineSize.toString())
        if (style.backgroundColor.alpha * 255f >= 1f) {
            // Re-assert after setSubtitleAppearance's sub-shadow-color: on mpv builds
            // where shadow/back colour alias one libass slot, the explicit background
            // the user picked must win over a transparent shadow colour.
            NativePlayerBridge.setStringProperty(
                handle,
                "sub-back-color",
                style.backgroundColor.toMpvColorString(),
            )
        }
    }

    /** Null on malformed JSON, so callers do not cache a transient failure. */
    private fun decodeTracksJson(rawJson: String): List<NativeMpvTrack>? =
        runCatching { json.decodeFromString<List<NativeMpvTrack>>(rawJson) }.getOrNull()
}

private fun String.toPlaybackLogKey(): String {
    val scheme = substringBefore(':', missingDelimiterValue = "unknown")
        .takeIf { it.isNotBlank() }
        ?: "unknown"
    return "scheme=$scheme length=$length hash=${hashCode()}"
}

private fun String.shouldLogNativeControlEvent(): Boolean {
    val normalized = lowercase()
    // scrubChange fires at pointer rate during a drag; scrubFinish (once
    // per seek) still logs via the "scrub" match below.
    if (normalized == "scrubchange") return false
    return normalized.contains("audio") ||
        normalized.contains("subtitle") ||
        normalized.contains("speed") ||
        normalized.contains("scrub") ||
        normalized.contains("seek") ||
        normalized.contains("episode") ||
        normalized == "resize" ||
        normalized == "toggle"
}

@Serializable
private data class NativeMpvTrack(
    val index: Int = 0,
    val id: String = "",
    val label: String = "",
    val language: String = "",
    val codec: String = "",
    val selected: Boolean = false,
    val forced: Boolean = false,
)

/** [tracks] are (logical index, mpv track id) pairs from the cached lists. */
private fun resolveTrackId(index: Int, tracks: List<Pair<Int, String>>): Int? =
    tracks.firstNotNullOfOrNull { (trackIndex, trackId) ->
        if (trackIndex == index) {
            trackId.toIntOrNull()
        } else {
            null
        }
    } ?: tracks.getOrNull(index)?.second?.toIntOrNull()

private fun Color.toMpvColorString(): String {
    val alphaInt = (alpha * 255f).toInt().coerceIn(0, 255)
    val redInt = (red * 255f).toInt().coerceIn(0, 255)
    val greenInt = (green * 255f).toInt().coerceIn(0, 255)
    val blueInt = (blue * 255f).toInt().coerceIn(0, 255)
    return buildString {
        append('#')
        append(alphaInt.toHexByte())
        append(redInt.toHexByte())
        append(greenInt.toHexByte())
        append(blueInt.toHexByte())
    }
}

private fun SubtitleStyleState.toMpvSubtitlePosition(): Int =
    (100 - (bottomOffset / 2)).coerceIn(0, 150)

private const val OUTLINED_SHADOW_OPACITY_SCALE = 0.47f

private data class MpvSubtitleShadow(
    val color: String,
    val offset: Float,
    val blur: Float,
    val outlineColor: String,
    val outlineSize: Float,
)

private fun SubtitleStyleState.toMpvSubtitleShadow(): MpvSubtitleShadow {
    val outlineSize = if (outlineEnabled) outlineWidth.toFloat() else 0f
    // Blur spreads the outline ink; scale alpha down with level (Enhanced parity).
    val outlineColor = outlineColor
        .copy(alpha = outlineColor.alpha * subtitleOutlineBlurOpacity(mpvNativeOutlineBlurLevel))
        .toMpvColorString()
    if (!appearance.shadowEnabled) {
        return MpvSubtitleShadow(
            color = "#00000000",
            offset = 0f,
            blur = 0f,
            outlineColor = outlineColor,
            outlineSize = outlineSize,
        )
    }
    val softened = backgroundColor.alpha == 0f
    val needsGlyphGuard = softened && outlineSize == 0f
    val opacityScale = if (softened && !needsGlyphGuard) OUTLINED_SHADOW_OPACITY_SCALE else 1f
    val shadowAlpha = (appearance.shadowOpacity * 255 / 100 * opacityScale).roundToInt().coerceIn(0, 255)
    return MpvSubtitleShadow(
        color = "#" + shadowAlpha.toHexByte() + "000000",
        offset = appearance.shadowSize.toFloat(),
        blur = if (softened) (appearance.shadowSize * 0.5f + 1f).coerceIn(1.5f, 4f) else 0f,
        outlineColor = if (needsGlyphGuard) "#00000000" else outlineColor,
        outlineSize = if (needsGlyphGuard) 1f else outlineSize,
    )
}

private fun SubtitleStyleState.toMpvSubtitleFontSize(): Float =
    (fontSizeSp * 3f).coerceIn(18f, 120f)

private fun Int.toHexByte(): String {
    val digits = "0123456789ABCDEF"
    val value = coerceIn(0, 255)
    return buildString {
        append(digits[value / 16])
        append(digits[value % 16])
    }
}

private data class PendingSource(
    val sourceUrl: String,
    val sourceAudioUrl: String?,
    val headerLines: List<String>,
    val requestedHeaders: Map<String, String>,
    val fallbackFromHostCache: Boolean,
    val userAgentRetried: Boolean,
    val lavfOptions: String,
    val playWhenReady: Boolean,
    val initialPositionMs: Long,
    val initialProgressFraction: Float?,
    val decoderPriority: Int,
    val nvidiaRtxSuperResolutionEnabled: Boolean,
    val nvidiaRtxHdrEnabled: Boolean,
    val disableAudio: Boolean = false,
    val onError: (String?) -> Unit,
)

private fun Map<String, String>.toHeaderLines(): List<String> =
    entries.mapNotNull { (key, value) ->
        val cleanKey = key.trim()
        val cleanValue = value.trim()
        // CRLF/control/framing-header guard (security S6); the Windows
        // bridge re-checks, other desktop paths rely on this.
        if (!isSafePlaybackHeader(cleanKey, cleanValue)) {
            null
        } else {
            "$cleanKey: $cleanValue"
        }
    }

private fun List<String>.toHeaderMap(): Map<String, String> =
    mapNotNull { line ->
        val separator = line.indexOf(':')
        if (separator <= 0) return@mapNotNull null
        line.substring(0, separator).trim() to line.substring(separator + 1).trim()
    }.toMap()

private fun String.toPlayerControlsAction(): PlayerControlsAction? =
    when (this) {
        "toggleChrome" -> PlayerControlsAction.ToggleChrome
        "back" -> PlayerControlsAction.Back
        "toggle" -> PlayerControlsAction.TogglePlayback
        "keyboardToggle" -> PlayerControlsAction.KeyboardTogglePlayback
        "seekBack" -> PlayerControlsAction.SeekBack
        "keyboardSeekBack" -> PlayerControlsAction.KeyboardSeekBack
        "seekForward" -> PlayerControlsAction.SeekForward
        "keyboardSeekForward" -> PlayerControlsAction.KeyboardSeekForward
        "keyboardVolumeDown" -> PlayerControlsAction.KeyboardVolumeDown
        "keyboardVolumeUp" -> PlayerControlsAction.KeyboardVolumeUp
        "pictureInPicture", "pip" -> PlayerControlsAction.PictureInPicture
        "resize" -> PlayerControlsAction.ResizeMode
        "speed" -> PlayerControlsAction.Speed
        "subtitles" -> PlayerControlsAction.Subtitles
        "audio" -> PlayerControlsAction.Audio
        "sources" -> PlayerControlsAction.Sources
        "episodes" -> PlayerControlsAction.Episodes
        "external" -> PlayerControlsAction.OpenExternalPlayer
        "submitIntro" -> PlayerControlsAction.SubmitIntro
        "videoSettings" -> PlayerControlsAction.VideoSettings
        else -> null
    }

private data class NativeControlsStructureKey(
    val state: PlayerControlsState,
    val isFullscreen: Boolean,
    val isInPip: Boolean,
    val performanceMode: Boolean,
)

private fun PlayerControlsState.toControlsJson(isFullscreen: Boolean, performanceMode: Boolean, onImageReady: () -> Unit): String =
    buildString {
        append('{')
        appendJsonField("title", title)
        append(',')
        appendJsonField("episodeText", episodeText)
        append(',')
        appendJsonField("streamTitle", streamTitle)
        append(',')
        appendJsonField("providerName", providerName)
        append(',')
        appendJsonField("pauseOverlayEnabled", pauseOverlayEnabled)
        append(',')
        appendJsonField("pauseOverlayWatchingLabel", pauseOverlayWatchingLabel)
        append(',')
        appendJsonField("pauseOverlayLogo", pauseOverlayLogo.orEmpty())
        append(',')
        appendJsonField("pauseOverlayEpisodeInfo", pauseOverlayEpisodeInfo)
        append(',')
        appendJsonField("pauseOverlayEpisodeTitle", pauseOverlayEpisodeTitle)
        append(',')
        appendJsonField("pauseOverlayDescription", pauseOverlayDescription)
        append(',')
        appendJsonField("resizeModeLabel", resizeModeLabel)
        append(',')
        appendJsonField("playbackSpeedLabel", playbackSpeedLabel)
        append(',')
        appendJsonField("holdToSpeedEnabled", holdToSpeedEnabled)
        append(',')
        appendJsonField("holdToSpeedValue", holdToSpeedValue)
        append(',')
        appendJsonField("skipBackwardSeconds", skipBackwardSeconds)
        append(',')
        appendJsonField("skipForwardSeconds", skipForwardSeconds)
        append(',')
        appendJsonField("isFullscreen", isFullscreen)
        append(',')
        appendJsonField("castAvailable", castAvailable)
        append(',')
        appendJsonField("castDeviceName", castDeviceName.orEmpty())
        append(',')
        appendJsonField("castLabel", castLabel)
        append(',')
        appendJsonField("isLiveTv", isLiveTv)
        append(',')
        appendJsonField("volumeLevel", volumeLevel)
        append(',')
        appendJsonField("subtitlesLabel", subtitlesLabel)
        append(',')
        appendJsonField("audioLabel", audioLabel)
        append(',')
        appendJsonField("sourcesLabel", sourcesLabel)
        append(',')
        appendJsonField("liveChannelsLabel", liveChannelsLabel)
        append(',')
        appendJsonField("episodesLabel", episodesLabel)
        append(',')
        appendJsonField("externalPlayerLabel", externalPlayerLabel)
        append(',')
        appendJsonField("playLabel", playLabel)
        append(',')
        appendJsonField("pauseLabel", pauseLabel)
        append(',')
        appendJsonField("closeLabel", closeLabel)
        append(',')
        appendJsonField("mutedLabel", mutedLabel)
        append(',')
        appendJsonField("muteLabel", muteLabel)
        append(',')
        appendJsonField("unmuteLabel", unmuteLabel)
        append(',')
        appendJsonField("showRemainingTimeLabel", showRemainingTimeLabel)
        append(',')
        appendJsonField("showElapsedTimeLabel", showElapsedTimeLabel)
        append(',')
        appendJsonField("volumeLevelLabelFormat", volumeLevelLabelFormat)
        append(',')
        appendJsonField("submitIntroLabel", submitIntroLabel)
        append(',')
        appendJsonField("videoSettingsLabel", videoSettingsLabel)
        append(',')
        appendJsonField("customizeButtonsLabel", customizeButtonsLabel)
        append(',')
        appendJsonField("playbackErrorTitle", playbackErrorTitle)
        append(',')
        appendJsonField("playbackErrorMessage", playbackErrorMessage)
        append(',')
        appendJsonField("playbackErrorActionLabel", playbackErrorActionLabel)
        append(',')
        appendJsonField("sourcesPanelTitle", sourcesPanelTitle)
        append(',')
        appendJsonField("episodesPanelTitle", episodesPanelTitle)
        append(',')
        appendJsonField("streamsPanelTitle", streamsPanelTitle)
        append(',')
        appendJsonField("allFilterLabel", allFilterLabel)
        append(',')
        appendJsonField("reloadLabel", reloadLabel)
        append(',')
        appendJsonField("backLabel", backLabel)
        append(',')
        appendJsonField("panelCloseLabel", panelCloseLabel)
        append(',')
        appendJsonField("cancelLabel", cancelLabel)
        append(',')
        appendJsonField("playingLabel", playingLabel)
        append(',')
        appendJsonField("noStreamsLabel", noStreamsLabel)
        append(',')
        appendJsonField("noEpisodesLabel", noEpisodesLabel)
        append(',')
        appendJsonField("submitIntroPanelTitle", submitIntroPanelTitle)
        append(',')
        appendJsonField("submitIntroSegmentTypeLabel", submitIntroSegmentTypeLabel)
        append(',')
        appendJsonField("submitIntroSegmentIntroLabel", submitIntroSegmentIntroLabel)
        append(',')
        appendJsonField("submitIntroSegmentRecapLabel", submitIntroSegmentRecapLabel)
        append(',')
        appendJsonField("submitIntroSegmentOutroLabel", submitIntroSegmentOutroLabel)
        append(',')
        appendJsonField("submitIntroStartTimeLabel", submitIntroStartTimeLabel)
        append(',')
        appendJsonField("submitIntroEndTimeLabel", submitIntroEndTimeLabel)
        append(',')
        appendJsonField("submitIntroCaptureLabel", submitIntroCaptureLabel)
        append(',')
        appendJsonField("submitIntroSubmitLabel", submitIntroSubmitLabel)
        append(',')
        appendJsonField("p2pConsentTitle", p2pConsentTitle)
        append(',')
        appendJsonField("p2pConsentBody", p2pConsentBody)
        append(',')
        appendJsonField("p2pConsentEnableLabel", p2pConsentEnableLabel)
        append(',')
        appendJsonField("p2pConsentCancelLabel", p2pConsentCancelLabel)
        append(',')
        appendJsonField("speedPanelTitle", speedPanelTitle)
        append(',')
        appendJsonField("audioTracksPanelTitle", audioTracksPanelTitle)
        append(',')
        appendJsonField("noAudioTracksLabel", noAudioTracksLabel)
        append(',')
        appendJsonField("subtitlesPanelTitle", subtitlesPanelTitle)
        append(',')
        appendJsonField("subtitleLanguagesLabel", subtitleLanguagesLabel)
        append(',')
        appendJsonField("subtitleBuiltInTabLabel", subtitleBuiltInTabLabel)
        append(',')
        appendJsonField("subtitleAddonsTabLabel", subtitleAddonsTabLabel)
        append(',')
        appendJsonField("subtitleStyleTabLabel", subtitleStyleTabLabel)
        append(',')
        appendJsonField("customSubtitleStyleLabel", customSubtitleStyleLabel)
        append(',')
        appendJsonField("forcedLabel", forcedLabel)
        append(',')
        appendJsonField("noneLabel", noneLabel)
        append(',')
        appendJsonField("noSubtitlesLabel", noSubtitlesLabel)
        append(',')
        appendJsonField("subtitleDelayLabel", subtitleDelayLabel)
        append(',')
        appendJsonField("syncByEarLabel", syncByEarLabel)
        append(',')
        appendJsonField("syncByEarHint", syncByEarHint)
        append(',')
        appendJsonField("syncByEarHeardLabel", syncByEarHeardLabel)
        append(',')
        appendJsonField("syncByEarSawLabel", syncByEarSawLabel)
        append(',')
        appendJsonField("syncByEarHeardCaptured", syncByEarHeardCaptured)
        append(',')
        appendJsonField("syncByEarSawCaptured", syncByEarSawCaptured)
        append(',')
        appendJsonField("resetLabel", resetLabel)
        append(',')
        appendJsonField("autoSyncLabel", autoSyncLabel)
        append(',')
        appendJsonField("reloadSmallLabel", reloadSmallLabel)
        append(',')
        appendJsonField("captureLineLabel", captureLineLabel)
        append(',')
        appendJsonField("selectAddonSubtitleFirstLabel", selectAddonSubtitleFirstLabel)
        append(',')
        appendJsonField("loadingSubtitleLinesLabel", loadingSubtitleLinesLabel)
        append(',')
        appendJsonField("fontSizeLabel", fontSizeLabel)
        append(',')
        appendJsonField("outlineLabel", outlineLabel)
        append(',')
        appendJsonField("boldLabel", boldLabel)
        append(',')
        appendJsonField("bottomOffsetLabel", bottomOffsetLabel)
        append(',')
        appendJsonField("colorLabel", colorLabel)
        append(',')
        appendJsonField("textOpacityLabel", textOpacityLabel)
        append(',')
        appendJsonField("outlineColorLabel", outlineColorLabel)
        append(',')
        appendJsonField("fontLabel", fontLabel)
        append(',')
        appendJsonField("backgroundColorLabel", backgroundColorLabel)
        append(',')
        appendJsonField("backgroundOpacityLabel", backgroundOpacityLabel)
        append(',')
        appendJsonField("fontImportLabel", fontImportLabel)
        append(',')
        appendJsonField("fontImportHint", fontImportHint)
        append(',')
        appendJsonField("fontImportError", fontImportError)
        append(',')
        appendJsonField("doneLabel", doneLabel)
        append(',')
        appendJsonField("fontRemoveLabel", fontRemoveLabel)
        append(',')
        appendJsonField("subtitleFontImportFailed", subtitleFontImportFailed)
        append(',')
        appendJsonField("shadowLabel", shadowLabel)
        append(',')
        appendJsonField("outlineBlurLabel", outlineBlurLabel)
        append(',')
        appendJsonField("backgroundPerLineLabel", backgroundPerLineLabel)
        append(',')
        appendJsonField("audioAmplificationLabel", audioAmplificationLabel)
        append(',')
        appendJsonField("showAudioAmplification", showAudioAmplification)
        append(',')
        appendJsonField("audioAmplificationDb", audioAmplificationDb)
        append(',')
        appendJsonField("nightModeLabel", nightModeLabel)
        append(',')
        appendJsonField("showNightMode", showNightMode)
        append(',')
        appendJsonField("nightModeValueLabel", nightModeValueLabel)
        append(',')
        appendJsonField("audioDelayLabel", audioDelayLabel)
        append(',')
        appendJsonField("showAudioDelay", showAudioDelay)
        append(',')
        appendJsonField("audioDelayMs", audioDelayMs)
        append(',')
        appendJsonField("centerMixLabel", centerMixLabel)
        append(',')
        appendJsonField("showCenterMix", showCenterMix)
        append(',')
        appendJsonField("centerMixLevelDb", centerMixLevelDb)
        append(',')
        appendJsonField("shadowOpacityLabel", shadowOpacityLabel)
        append(',')
        appendJsonField("shadowSizeLabel", shadowSizeLabel)
        append(',')
        appendJsonArrayField("subtitleFonts", subtitleFonts) {
            append("{\"id\":").append(it.id.toJsonString())
            append(",\"label\":").append(it.label.toJsonString())
            append('}')
        }
        append(',')
        appendJsonField("noSubtitleLinesFoundLabel", noSubtitleLinesFoundLabel)
        append(',')
        appendJsonField("resetDefaultsLabel", resetDefaultsLabel)
        append(',')
        appendJsonField("onLabel", onLabel)
        append(',')
        appendJsonField("offLabel", offLabel)
        append(',')
        appendJsonField("themeAccentColor", themeAccentColor)
        append(',')
        appendJsonArrayField("themeAccentGradientColors", themeAccentGradientColors) { append(it.toJsonString()) }
        append(',')
        appendJsonField("themeAccentStrongColor", themeAccentStrongColor)
        append(',')
        appendJsonField("themeOnAccentColor", themeOnAccentColor)
        append(',')
        appendJsonField("themeFocusColor", themeFocusColor)
        append(',')
        appendJsonField("themeSelectedSurfaceColor", themeSelectedSurfaceColor)
        append(',')
        appendJsonField("themeSelectedSurfaceHoverColor", themeSelectedSurfaceHoverColor)
        append(',')
        appendJsonField("themeSelectedRingColor", themeSelectedRingColor)
        append(',')
        appendJsonField("themeTimelineFillColor", themeTimelineFillColor)
        append(',')
        appendJsonField("themeTimelineTrackColor", themeTimelineTrackColor)
        append(',')
        appendJsonField("themeBufferingColor", themeBufferingColor)
        append(',')
        appendJsonField("themeBufferingTrackColor", themeBufferingTrackColor)
        append(',')
        appendJsonField("themeControlForegroundColor", themeControlForegroundColor)
        append(',')
        appendJsonField("themeSurfaceElevatedColor", themeSurfaceElevatedColor)
        append(',')
        appendJsonField("themeSurfaceCardColor", themeSurfaceCardColor)
        append(',')
        appendJsonField("themeSurfacePopoverColor", themeSurfacePopoverColor)
        append(',')
        appendJsonField("themeTextPrimaryColor", themeTextPrimaryColor)
        append(',')
        appendJsonField("themeTextSecondaryColor", themeTextSecondaryColor)
        append(',')
        appendJsonField("themeTextMutedColor", themeTextMutedColor)
        append(',')
        appendJsonField("themeBorderDefaultColor", themeBorderDefaultColor)
        append(',')
        appendJsonField("themeDangerColor", themeDangerColor)
        append(',')
        appendJsonField("isPlaying", isPlaying)
        append(',')
        appendJsonField("isLoading", isLoading)
        append(',')
        appendJsonField(
            "pipLabel",
            if (DesktopHostOs.current == DesktopHostOs.WINDOWS ||
                DesktopHostOs.current == DesktopHostOs.MACOS
            ) {
                pipLabel
            } else {
                ""
            },
        )
        append(',')
        appendJsonField("lockLabel", lockLabel)
        append(',')
        appendJsonField("unlockLabel", unlockLabel)
        append(',')
        appendJsonField("isInPip", DesktopPlayerPictureInPicture.isEnabled)
        append(',')
        appendJsonField("controlsVisible", controlsVisible)
        append(',')
        // The Windows bridge hides the controls WebView entirely while the
        // chrome is auto-hidden during playback; it reads these (plus the
        // prompt/overlay fields below) from this JSON to decide when that
        // is safe. Locked controls force controlsVisible=false above, so
        // without these the lock overlay would be hidden with the chrome.
        appendJsonField("isLocked", isLocked)
        append(',')
        appendJsonField("lockedOverlayVisible", lockedOverlayVisible)
        append(',')
        appendJsonArrayField("parentalWarnings", parentalWarnings) { appendParentalWarningJson(it) }
        append(',')
        appendJsonField("showParentalGuide", showParentalGuide)
        append(',')
        appendJsonField("showOpeningOverlay", showOpeningOverlay)
        append(',')
        appendJsonField("openingArtwork", openingArtwork.orEmpty())
        append(',')
        appendJsonField("openingLogo", openingLogo.orEmpty())
        append(',')
        appendJsonField("openingTitle", openingTitle)
        append(',')
        appendJsonField("openingMessage", openingMessage.orEmpty())
        append(',')
        appendJsonField("openingProgress", openingProgress)
        append(',')
        appendJsonField("openingNetworkSpeed", openingNetworkSpeed.orEmpty())
        append(',')
        appendJsonField("titleLogo", titleLogo.orEmpty())
        append(',')
        appendJsonField("playerControlGlassEnabled", playerControlGlassEnabled)
        append(',')
        appendJsonField("performanceMode", performanceMode)
        append(',')
        appendJsonField("showSkipButtons", showSkipButtons)
        append(',')
        appendJsonField("showEndTime", showEndTime)
        append(',')
        // Customizable player buttons config. GAP: controls.js does not
        // consume toolbarButtons/legacy*Buttons yet; JS rendering is a
        // later batch. Ids match the storage/sync ids; placement is
        // "bar" | "overflow" | "hidden", alignment "left"|"center"|"right".
        appendJsonField("toolbarAlignment", toolbarLayout.alignment.storageId)
        append(',')
        appendJsonArrayField("toolbarButtons", toolbarLayout.entries) { entry ->
            append('{')
            appendJsonField("id", entry.button.storageId)
            append(',')
            appendJsonField("placement", entry.placement.name.lowercase())
            append('}')
        }
        append(',')
        appendJsonArrayField("legacyTopButtons", legacyTopButtons.entries) { entry ->
            append('{')
            appendJsonField("id", entry.button.storageId)
            append(',')
            appendJsonField("visible", entry.visible)
            append('}')
        }
        append(',')
        appendJsonArrayField("legacyBottomButtons", legacyBottomButtons.entries) { entry ->
            append('{')
            appendJsonField("id", entry.button.storageId)
            append(',')
            appendJsonField("visible", entry.visible)
            append('}')
        }
        append(',')
        appendJsonField("endsAtLabelFormat", endsAtLabelFormat)
        append(',')
        appendJsonField("bufferingLabel", bufferingLabel)
        append(',')
        appendJsonField("skipPromptVisible", skipPromptVisible)
        append(',')
        appendJsonField("skipPromptLabel", skipPromptLabel)
        append(',')
        appendJsonField("skipPromptStartMs", skipPromptStartMs)
        append(',')
        appendJsonField("skipPromptEndMs", skipPromptEndMs)
        append(',')
        appendJsonField("skipPromptDismissed", skipPromptDismissed)
        append(',')
        appendJsonField("nextEpisodeVisible", nextEpisodeVisible)
        append(',')
        appendJsonField("nextEpisodeHeaderLabel", nextEpisodeHeaderLabel)
        append(',')
        appendJsonField("nextEpisodeTitle", nextEpisodeTitle)
        append(',')
        appendJsonField("nextEpisodeThumbnail", nextEpisodeThumbnail)
        append(',')
        appendJsonField("nextEpisodeThumbnailBlurred", nextEpisodeThumbnailBlurred)
        append(',')
        appendJsonField("seekThumbnailsEnabled", seekThumbnailsEnabled)
        append(',')
        appendJsonField("seekThumbnailImage", seekThumbnailImage)
        append(',')
        appendJsonField("seekThumbnailPositionMs", seekThumbnailPositionMs)
        append(',')
        appendJsonField("nextEpisodeStatus", nextEpisodeStatus)
        append(',')
        appendJsonField("nextEpisodeActionLabel", nextEpisodeActionLabel)
        append(',')
        appendJsonField("nextEpisodePlayable", nextEpisodePlayable)
        append(',')
        appendJsonField("nextEpisodeExitLabel", nextEpisodeExitLabel)
        append(',')
        appendJsonField("movieRecommendationsVisible", movieRecommendationsVisible)
        append(',')
        appendJsonField("movieRecommendationStage", movieRecommendationStage)
        append(',')
        appendJsonField("movieRecommendationsDismissed", movieRecommendationsDismissed)
        append(',')
        appendJsonField("movieRecommendationsHeaderLabel", movieRecommendationsHeaderLabel)
        append(',')
        appendJsonArrayField("movieRecommendationItems", movieRecommendationItems) { item ->
            append('{')
            appendJsonField("id", item.id)
            append(',')
            appendJsonField("type", item.type)
            append(',')
            appendJsonField("title", item.title)
            append(',')
            appendJsonField("poster", item.poster)
            append('}')
        }
        append(',')
        appendJsonField("showSubmitIntro", showSubmitIntro)
        append(',')
        appendJsonField("showVideoSettings", showVideoSettings)
        append(',')
        appendJsonField("showSources", showSources)
        append(',')
        appendJsonField("showEpisodes", showEpisodes)
        append(',')
        appendJsonField("showExternalPlayer", showExternalPlayer)
        append(',')
        appendJsonField("durationMs", durationMs)
        append(',')
        appendJsonField("positionMs", positionMs)
        append(',')
        appendJsonField("bufferedPositionMs", bufferedPositionMs)
        append(',')
        appendJsonField("sourceIsLoading", sourceIsLoading)
        append(',')
        appendJsonArrayField("sourceFilters", sourceFilters) { appendFilterItemJson(it) }
        append(',')
        appendJsonArrayField("sourceItems", sourceItems) { appendSourceItemJson(it) }
        append(',')
        appendJsonArrayField("episodeItems", episodeItems) { appendEpisodeItemJson(it) }
        append(',')
        appendJsonArrayField("episodeSeasons", episodeSeasons) { appendSeasonItemJson(it) }
        append(',')
        appendJsonField("episodeStreamsVisible", episodeStreamsVisible)
        append(',')
        appendJsonField("episodeStreamsIsLoading", episodeStreamsIsLoading)
        append(',')
        appendJsonField("selectedEpisodeLabel", selectedEpisodeLabel)
        append(',')
        appendJsonArrayField("episodeStreamFilters", episodeStreamFilters) { appendFilterItemJson(it) }
        append(',')
        appendJsonArrayField("episodeStreamItems", episodeStreamItems) { appendSourceItemJson(it) }
        append(',')
        appendJsonField("blurUnwatchedEpisodes", blurUnwatchedEpisodes)
        append(',')
        appendJsonField("submitIntroSegmentType", submitIntroSegmentType)
        append(',')
        appendJsonField("submitIntroContentKey", submitIntroContentKey)
        append(',')
        appendJsonField("submitIntroStartTime", submitIntroStartTime)
        append(',')
        appendJsonField("submitIntroEndTime", submitIntroEndTime)
        append(',')
        appendJsonField("isSubmitIntroSubmitting", isSubmitIntroSubmitting)
        append(',')
        appendJsonField("submitIntroStatusMessage", submitIntroStatusMessage)
        append(',')
        appendJsonField("showP2pConsent", showP2pConsent)
        append(',')
        appendJsonField("subtitleActiveTab", subtitleActiveTab)
        append(',')
        appendJsonArrayField("subtitleLanguageItems", subtitleLanguageItems) { appendSubtitleLanguageItemJson(it) }
        append(',')
        appendJsonArrayField("subtitleOptionItems", subtitleOptionItems) { appendSubtitleOptionItemJson(it) }
        append(',')
        appendJsonField("selectedSubtitleLanguageKey", selectedSubtitleLanguageKey)
        append(',')
        appendJsonField("selectedSubtitleOptionId", selectedSubtitleOptionId)
        append(',')
        appendJsonArrayField("addonSubtitleItems", addonSubtitleItems) { appendAddonSubtitleItemJson(it) }
        append(',')
        appendJsonField("isLoadingAddonSubtitles", isLoadingAddonSubtitles)
        append(',')
        appendJsonField("selectedAddonSubtitleId", selectedAddonSubtitleId)
        append(',')
        appendJsonField("useCustomSubtitles", useCustomSubtitles)
        append(',')
        appendJsonField("showCustomSubtitleStyleToggle", showCustomSubtitleStyleToggle)
        append(',')
        appendJsonField("customSubtitleStylingEnabled", customSubtitleStylingEnabled)
        append(',')
        appendJsonField("subtitleDelayMs", subtitleDelayMs)
        append(',')
        appendJsonField("hasSelectedAddonSubtitle", hasSelectedAddonSubtitle)
        append(',')
        appendJsonField("subtitleAutoSyncCapturedPositionMs", subtitleAutoSyncCapturedPositionMs)
        append(',')
        appendJsonArrayField("subtitleAutoSyncCues", subtitleAutoSyncCues) { appendSubtitleCueItemJson(it) }
        append(',')
        appendJsonField("subtitleAutoSyncIsLoading", subtitleAutoSyncIsLoading)
        append(',')
        appendJsonField("subtitleAutoSyncErrorMessage", subtitleAutoSyncErrorMessage)
        append(',')
        appendJsonField("subtitleStyle", subtitleStyle)
        append(',')
        appendJsonArrayField("subtitleColorSwatches", SubtitleColorSwatches.map { it.toStorageHexString() }) { append(it.toJsonString()) }
        append(',')
        appendJsonArrayField("subtitleOutlineColorSwatches", SubtitleOutlineColorSwatches.map { it.toStorageHexString() }) { append(it.toJsonString()) }
        append(',')
        appendJsonField("closeModalsToken", closeModalsToken)
        append(',')
        appendJsonField("submitIntroSuccessToken", submitIntroSuccessToken)
        append(',')
        appendJsonField("notificationMessage", notificationMessage)
        append(',')
        appendJsonField("notificationToken", notificationToken)
        append(',')
        appendJsonArrayField("badges", badges) {
            append("{\"name\":").append(it.name.toJsonString())
            append(",\"imageUrl\":").append(it.imageURL.toJsonString())
            append(",\"tagColor\":").append(it.tagColor.toJsonString())
            append(",\"tagStyle\":").append(it.tagStyle.toJsonString())
            append(",\"borderColor\":").append(it.borderColor.toJsonString())
            append('}')
        }
        append(',')
        appendJsonArrayField("chapters", chapters) {
            append("{\"startMs\":").append(it.startMs)
            append(",\"title\":").append(it.title.toJsonString())
            append('}')
        }
        append(',')
        appendJsonField("chapterTitleEnabled", chapterTitleEnabled)
        append(',')
        appendJsonField("chaptersLabel", chaptersLabel)
        append(',')
        appendJsonField("chaptersPanelTitle", chaptersPanelTitle)
        append(',')
        appendJsonField("chapterRemainingTemplate", chapterRemainingTemplate)
        append(',')
        appendJsonArrayField("discTitles", discTitles) { item ->
            append('{')
            appendJsonField("name", item.name)
            append(',')
            appendJsonField("detail", item.detail)
            append(',')
            appendJsonField("isCurrent", item.isCurrent)
            append('}')
        }
        append(',')
        appendJsonField("discTitlesLabel", discTitlesLabel)
        append(',')
        appendJsonField("discTitlesPanelTitle", discTitlesPanelTitle)
        append(',')
        appendJsonField("autoSyncedLabel", autoSyncedLabel)
        append(',')
        appendJsonField("subtitleSyncState", subtitleSyncState)
        append(',')
        appendJsonField("subtitleSyncStateLabel", subtitleSyncStateLabel)
        append(',')
        appendJsonField("subtitleSyncStatusTitle", subtitleSyncStatusTitle)
        append(',')
        appendJsonField("streamInfoLabel", streamInfoLabel)
        append(',')
        appendJsonField("qualityLabel", qualityLabel)
        append(',')
        appendJsonField("qualityPanelTitle", qualityPanelTitle)
        append(',')
        appendJsonField("showQuality", showQuality)
        append(',')
        appendJsonArrayField("qualityItems", qualityItems) { item ->
            append('{')
            appendJsonField("id", item.id)
            append(',')
            appendJsonField("label", item.label)
            append(',')
            appendJsonField("detail", item.detail)
            append(',')
            appendJsonField("isSelected", item.isSelected)
            append('}')
        }
        append(',')
        appendJsonArrayField("streamInfoSections", streamInfoSections) { section ->
            append("{\"title\":").append(section.title.toJsonString())
            append(",\"logo\":").append((section.logo ?: "").toJsonString())
            append(",\"name\":").append((section.name ?: "").toJsonString())
            append(",\"subtitle\":").append((section.subtitle ?: "").toJsonString())
            append(",\"description\":").append((section.description ?: "").toJsonString())
            append(",\"items\":[")
            section.items.forEachIndexed { index, item ->
                if (index > 0) append(',')
                append("{\"label\":").append(item.label.toJsonString())
                append(",\"value\":").append(item.value.toJsonString())
                append('}')
            }
            append("]}")
        }
        append(",\"party\":")
        append(partyJson.encodeToString(PlayerControlPartyState.serializer(), party.withWebviewImages(onImageReady)))
        append('}')
    }

private val partyJson = Json { encodeDefaults = true }

private fun PlayerControlPartyState.withWebviewImages(onImageReady: () -> Unit): PlayerControlPartyState =
    copy(profile = profile.copy(imageUrl = if (active) "" else WebviewImages.resolve(profile.imageUrl, onImageReady)))

/**
 * Fields stripped before comparing controls structure: changes to these must
 * not re-serialize the full ~300-field controls JSON. Playback position /
 * playing / loading reach the WebView via the native playerUpdate channel;
 * openingNetworkSpeed / openingProgress via the volatile-only push in
 * updateControls; volumeLevel is owned by the WebView after the first push
 * (playerControls discards the Kotlin value) and also rides playerUpdate.
 * Event-like fields (notificationMessage/Token, closeModalsToken, party)
 * stay in the key: excluding them would drop toasts/modal closes.
 */
private fun PlayerControlsState.nativeControlsStructureKey(): PlayerControlsState =
    copy(
        isPlaying = false,
        isLoading = false,
        durationMs = 0L,
        positionMs = 0L,
        bufferedPositionMs = 0L,
        openingMessage = null,
        openingNetworkSpeed = null,
        openingProgress = null,
        volumeLevel = null,
    )

/** Tiny opening speed/progress push; controls.js merges it without render(). */
private fun PlayerControlsState.toVolatileControlsJson(): String =
    buildString {
        append('{')
        appendJsonField("volatileOnly", true)
        append(',')
        appendJsonField("openingMessage", openingMessage.orEmpty())
        append(',')
        appendJsonField("openingNetworkSpeed", openingNetworkSpeed.orEmpty())
        append(',')
        appendJsonField("openingProgress", openingProgress)
        append('}')
    }

private fun StringBuilder.appendJsonField(name: String, value: String) {
    append('"').append(name).append("\":")
    append(value.toJsonString())
}

private fun StringBuilder.appendJsonField(name: String, value: Boolean) {
    append('"').append(name).append("\":").append(value)
}

private fun StringBuilder.appendJsonField(name: String, value: Long) {
    append('"').append(name).append("\":").append(value)
}

private fun StringBuilder.appendJsonField(name: String, value: Float?) {
    append('"').append(name).append("\":")
    if (value == null || value.isNaN() || value.isInfinite()) {
        append("null")
    } else if (name == "holdToSpeedValue") {
        append(value.coerceIn(1f, 4f))
    } else if (name == "volumeLevel") {
        // Volume boost goes to 200%; the generic 0..1 clamp would truncate it.
        append(value.coerceIn(0f, 2f))
    } else {
        append(value.coerceIn(0f, 1f))
    }
}

private fun StringBuilder.appendJsonField(name: String, value: Int) {
    append('"').append(name).append("\":").append(value)
}

private fun StringBuilder.appendJsonField(name: String, value: SubtitleStyleState) {
    append('"').append(name).append("\":")
    appendSubtitleStyleJson(value)
}

private inline fun <T> StringBuilder.appendJsonArrayField(
    name: String,
    values: List<T>,
    appendValue: StringBuilder.(T) -> Unit,
) {
    append('"').append(name).append("\":[")
    values.forEachIndexed { index, value ->
        if (index > 0) append(',')
        appendValue(value)
    }
    append(']')
}

private fun StringBuilder.appendFilterItemJson(item: PlayerControlFilterItem) {
    append('{')
    appendJsonField("id", item.id)
    append(',')
    appendJsonField("label", item.label)
    append(',')
    appendJsonField("isSelected", item.isSelected)
    append(',')
    appendJsonField("isLoading", item.isLoading)
    append(',')
    appendJsonField("hasError", item.hasError)
    append('}')
}

private fun StringBuilder.appendSeasonItemJson(item: PlayerControlSeasonItem) {
    append('{')
    appendJsonField("season", item.season)
    append(',')
    appendJsonField("label", item.label)
    append(',')
    appendJsonField("isSelected", item.isSelected)
    append('}')
}

private fun StringBuilder.appendSourceItemJson(item: PlayerControlSourceItem) {
    append('{')
    appendJsonField("index", item.index)
    append(',')
    appendJsonField("filterId", item.filterId)
    append(',')
    appendJsonField("label", item.label)
    append(',')
    appendJsonField("subtitle", item.subtitle)
    append(',')
    appendJsonField("addonName", item.addonName)
    append(',')
    appendJsonField("addonLogo", item.addonLogo)
    append(',')
    appendJsonField("showAddonLogo", item.showAddonLogo)
    append(',')
    appendJsonField("isCurrent", item.isCurrent)
    append(',')
    appendJsonField("isEnabled", item.isEnabled)
    append(',')
    appendJsonField("formattedSize", item.formattedSize)
    append(',')
    appendJsonField("badgePlacement", item.badgePlacement)
    append(',')
    appendJsonArrayField("badges", item.badges) { badge ->
        append('{')
        appendJsonField("name", badge.name)
        append(',')
        appendJsonField("imageURL", badge.imageURL)
        append(',')
        appendJsonField("tagColor", badge.tagColor)
        append(',')
        appendJsonField("tagStyle", badge.tagStyle)
        append(',')
        appendJsonField("borderColor", badge.borderColor)
        append('}')
    }
    append('}')
}

private fun StringBuilder.appendEpisodeItemJson(item: PlayerControlEpisodeItem) {
    append('{')
    appendJsonField("index", item.index)
    append(',')
    appendJsonField("id", item.id)
    append(',')
    appendJsonField("title", item.title)
    append(',')
    appendJsonField("code", item.code)
    append(',')
    appendJsonField("overview", item.overview)
    append(',')
    appendJsonField("thumbnail", item.thumbnail)
    append(',')
    appendJsonField("released", item.released)
    append(',')
    appendJsonField("season", item.season)
    append(',')
    appendJsonField("episode", item.episode)
    append(',')
    appendJsonField("isCurrent", item.isCurrent)
    append(',')
    appendJsonField("isWatched", item.isWatched)
    append('}')
}

private fun StringBuilder.appendAddonSubtitleItemJson(item: PlayerControlAddonSubtitleItem) {
    append('{')
    appendJsonField("index", item.index)
    append(',')
    appendJsonField("id", item.id)
    append(',')
    appendJsonField("display", item.display)
    append(',')
    appendJsonField("language", item.language)
    append(',')
    appendJsonField("languageLabel", item.languageLabel)
    append(',')
    appendJsonField("addonName", item.addonName)
    append(',')
    appendJsonField("isSelected", item.isSelected)
    append('}')
}

private fun StringBuilder.appendSubtitleLanguageItemJson(item: PlayerControlSubtitleLanguageItem) {
    append('{')
    appendJsonField("key", item.key)
    append(',')
    appendJsonField("label", item.label)
    append(',')
    appendJsonField("count", item.count)
    append(',')
    appendJsonField("isSelected", item.isSelected)
    append('}')
}

private fun StringBuilder.appendSubtitleOptionItemJson(item: PlayerControlSubtitleOptionItem) {
    append('{')
    appendJsonField("id", item.id)
    append(',')
    appendJsonField("languageKey", item.languageKey)
    append(',')
    appendJsonField("kind", item.kind)
    append(',')
    appendJsonField("index", item.index)
    append(',')
    appendJsonField("sourceLabel", item.sourceLabel)
    append(',')
    appendJsonField("title", item.title)
    append(',')
    appendJsonField("metadata", item.metadata)
    append(',')
    appendJsonField("formatBadge", item.formatBadge)
    append(',')
    appendJsonField("isSelected", item.isSelected)
    append(',')
    appendJsonField("isAutoSynced", item.isAutoSynced)
    append('}')
}

private fun StringBuilder.appendSubtitleCueItemJson(item: PlayerControlSubtitleCueItem) {
    append('{')
    appendJsonField("index", item.index)
    append(',')
    appendJsonField("timeMs", item.timeMs)
    append(',')
    appendJsonField("timeLabel", item.timeLabel)
    append(',')
    appendJsonField("text", item.text)
    append('}')
}

private fun StringBuilder.appendParentalWarningJson(item: ParentalWarning) {
    append('{')
    appendJsonField("label", item.label)
    append(',')
    appendJsonField("severity", item.severity)
    append('}')
}

private fun StringBuilder.appendSubtitleStyleJson(style: SubtitleStyleState) {
    append('{')
    appendJsonField("textColor", style.textColor.toStorageHexString())
    append(',')
    appendJsonField("outlineColor", style.outlineColor.toStorageHexString())
    append(',')
    appendJsonField("backgroundColor", style.backgroundColor.toStorageHexString())
    append(',')
    appendJsonField("outlineEnabled", style.outlineEnabled)
    append(',')
    appendJsonField("bold", style.bold)
    append(',')
    appendJsonField("fontSizeSp", style.fontSizeSp)
    append(',')
    appendJsonField("bottomOffset", style.bottomOffset)
    append(',')
    appendJsonField("fontId", style.appearance.fontId)
    append(',')
    appendJsonField("shadowEnabled", style.appearance.shadowEnabled)
    append(',')
    appendJsonField("shadowOpacity", style.appearance.shadowOpacity)
    append(',')
    appendJsonField("shadowSize", style.appearance.shadowSize)
    append(',')
    appendJsonField("outlineBlur", style.appearance.outlineBlur)
    append(',')
    appendJsonField("backgroundPerLine", style.appearance.backgroundPerLine)
    append('}')
}

private fun String.toJsonString(): String =
    buildString(length + 2) {
        append('"')
        for (char in this@toJsonString) {
            when (char) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> {
                    if (char.code < 0x20) {
                        append("\\u")
                        append(char.code.toString(16).padStart(4, '0'))
                    } else {
                        append(char)
                    }
                }
            }
        }
        append('"')
    }
