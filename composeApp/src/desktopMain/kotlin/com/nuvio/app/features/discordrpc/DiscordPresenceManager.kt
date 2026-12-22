package com.nuvio.app.features.discordrpc

import co.touchlab.kermit.Logger
import com.nuvio.app.core.ui.AppPresenceState
import com.nuvio.app.core.ui.PresenceSnapshot
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.settings.DiscordRichPresenceRepository
import com.nuvio.app.features.settings.DiscordRichPresenceSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.discord_rpc_button_imdb
import org.jetbrains.compose.resources.getString
import kotlinx.coroutines.withTimeoutOrNull

internal class DiscordDisconnected : Exception()

// Publishes each distinct presence update. Throws DiscordDisconnected when the connection drops.
internal suspend fun DiscordIpcClient.publishPresence(
    snapshots: Flow<PresenceSnapshot?>,
    onPublished: (DiscordActivity) -> Unit,
    onResult: (SetActivityResult) -> Unit = {},
    onDesiredChanged: (DiscordActivity?) -> Unit = {},
) {
    var last: DiscordActivity? = null
    var hasPublished = false
    // Existing localized label (was a hardcoded literal, localization C5);
    // resolved once per publish session, so a live language switch applies
    // on the next Discord reconnect.
    val imdbButtonLabel = runCatching { getString(Res.string.discord_rpc_button_imdb) }
        .getOrDefault("View on IMDb")
    // Re-map when display settings change so toggles apply to the live presence.
    // Private viewing suppresses presence entirely (UI promise), including
    // details-page titles and the idle activity: clear, don't substitute.
    val privateViewing = PlayerSettingsRepository.uiState
        .map { it.privateViewingEnabled }
        .distinctUntilChanged()
    combine(snapshots, DiscordRichPresenceRepository.settings, privateViewing) {
            snapshot, settings, isPrivate ->
        when {
            isPrivate -> null
            // Hide when paused (Enhanced parity): clear, don't fall back to
            // idle -- pausing must not leak "Browsing Nuvio" churn either.
            settings.hideOnPause &&
                snapshot is PresenceSnapshot.Player && !snapshot.isPlaying -> null
            else -> snapshot?.toDiscordActivity(settings, imdbButtonLabel) ?: idleActivity(settings)
        }
    }.collect { activity ->
        // Desired state incl. clears (private viewing / hide-on-pause),
        // so test-presence restore cannot resurrect a cleared presence.
        onDesiredChanged(activity)
        if (hasPublished && activity == last) return@collect
        val result = if (activity == null) {
            setActivity(null)
        } else {
            publishActivity(activity)
        }
        onResult(result)
        if (result == SetActivityResult.Disconnected) throw DiscordDisconnected()
        // Remember it even when refused, so the same payload is not re-sent on every update.
        last = activity
        hasPublished = true
        if (activity != null) onPublished(activity)
    }
}

private const val ReconnectDelayMs = 15_000L
private const val MaxReconnectDelayMs = 5L * 60_000L

/**
 * Exponential reconnect backoff (15s -> 30s -> ... -> 5min cap): Discord
 * absent with presence enabled must not wake the app every 15s forever
 * during playback on low-end hardware. Reset on a successful connect.
 */
internal fun discordReconnectDelayMs(consecutiveFailures: Int): Long {
    var delayMs = ReconnectDelayMs
    repeat(consecutiveFailures.coerceIn(0, 10)) {
        delayMs = minOf(delayMs * 2, MaxReconnectDelayMs)
    }
    return delayMs
}
private const val TestPresenceDurationMs = 60_000L

// Shutdown/disable must never hang exit on a wedged Discord pipe: the
// clear-activity round-trip gets a short deadline and shutdown as a whole
// is capped, after which the process exits regardless.
private const val ClearActivityTimeoutMs = 800L
private const val ShutdownTimeoutMs = 1_500L

// Discord activity type: 0 = Playing, 2 = Listening, 3 = Watching, 5 = Competing.
// Nuvio is a media app, so every presence it publishes is a Watching one -- including the menus,
// where Discord renders "Watching Nuvio" instead of the default "Playing Nuvio" (a game).

internal enum class DiscordConnectionStatus {
    Disabled,
    Connecting,
    Connected,
    /** Discord refused the activity payload (after the stripped retry). */
    Rejected,
}

internal object DiscordPresenceManager {
    private val log = Logger.withTag("DiscordPresenceManager")

    // For the settings UI (swarm3/discord.md C6): enabling presence was a
    // black box -- Discord closed, pipe wedged and payload rejected all
    // looked identical (nothing on the profile, debug log only).
    private val _status = MutableStateFlow(DiscordConnectionStatus.Disabled)
    val status: StateFlow<DiscordConnectionStatus> = _status.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = DiscordIpcClient(DiscordConfig.CLIENT_ID)
    private var syncJob: Job? = null
    private var testJob: Job? = null
    private var lastActivity: DiscordActivity? = null
    @Volatile private var desiredActivity: DiscordActivity? = null

    @Volatile
    private var started = false

    fun start() {
        if (DiscordConfig.CLIENT_ID.isBlank()) return
        if (started) return
        started = true
        DiscordRichPresenceRepository.ensureLoaded()
        scope.launch {
            DiscordRichPresenceRepository.enabled.collectLatest { enabled ->
                if (enabled) startSync() else stopSync()
            }
        }
    }

    fun shutdown() {
        runBlocking { withTimeoutOrNull(ShutdownTimeoutMs) { stopSync() } }
    }

    private suspend fun startSync() {
        syncJob?.cancel()
        syncJob = scope.launch {
            var consecutiveFailures = 0
            while (isActive) {
                _status.value = DiscordConnectionStatus.Connecting
                val connected = client.connect()
                if (connected) {
                    consecutiveFailures = 0
                    _status.value = DiscordConnectionStatus.Connected
                    lastActivity = null
                    try {
                        client.publishPresence(
                            AppPresenceState.current,
                            onPublished = { lastActivity = it },
                            onDesiredChanged = { desiredActivity = it },
                            onResult = { result ->
                                _status.value = if (result == SetActivityResult.Rejected) {
                                    DiscordConnectionStatus.Rejected
                                } else {
                                    DiscordConnectionStatus.Connected
                                }
                            },
                        )
                    } catch (e: DiscordDisconnected) {
                        log.d { "Discord IPC disconnected, retrying" }
                        _status.value = DiscordConnectionStatus.Connecting
                    }
                } else {
                    consecutiveFailures += 1
                }
                delay(discordReconnectDelayMs(consecutiveFailures))
            }
        }
    }

    /**
     * Publishes a canned activity through the same pipe for ~60s, then
     * restores whatever presence was showing (C6). Returns false when
     * presence is disabled or Discord is not connected, so the settings UI
     * can say so instead of silently doing nothing.
     */
    fun sendTestPresence(): Boolean {
        if (!DiscordRichPresenceRepository.enabled.value) return false
        // Same private-viewing promise publishPresence enforces: a test
        // send must not publish while private viewing is on.
        if (PlayerSettingsRepository.uiState.value.privateViewingEnabled) return false
        if (_status.value != DiscordConnectionStatus.Connected &&
            _status.value != DiscordConnectionStatus.Rejected
        ) {
            return false
        }
        testJob?.cancel()
        testJob = scope.launch {
            val result = client.publishActivity(
                DiscordActivity(
                    type = DiscordRichPresenceRepository.settings.value.activityType,
                    details = "Nuvio",
                    state = "Rich Presence test",
                ),
            )
            _status.value = if (result == SetActivityResult.Rejected) {
                DiscordConnectionStatus.Rejected
            } else {
                DiscordConnectionStatus.Connected
            }
            delay(TestPresenceDurationMs)
            // Restore the collector's *current* desired activity, not the
            // pre-test one: pausing (hide-on-pause), entering private
            // viewing, or a clear during the minute must not be undone.
            if (DiscordRichPresenceRepository.enabled.value &&
                !PlayerSettingsRepository.uiState.value.privateViewingEnabled
            ) {
                val restore = desiredActivity
                if (restore != null) client.publishActivity(restore)
                else client.setActivity(null)
            } else {
                client.setActivity(null)
            }
        }
        return true
    }

    private suspend fun stopSync() {
        testJob?.cancel()
        testJob = null
        syncJob?.cancel()
        syncJob = null
        _status.value = DiscordConnectionStatus.Disabled
        // Bounded clear: setActivity's own IO timeout closes a wedged pipe,
        // and the outer cap keeps a publish still holding the pipe mutex
        // from delaying disable/shutdown. No fixed flush delay: the
        // SET_ACTIVITY response is read before returning, so a successful
        // clear is already acknowledged.
        if (lastActivity != null) {
            withTimeoutOrNull(ClearActivityTimeoutMs) {
                client.setActivity(null, timeoutMs = ClearActivityTimeoutMs)
            }
        }
        lastActivity = null
        client.disconnect()
    }
}

// Shown when nothing has been published yet, so the profile still reads "Watching Nuvio".
private fun idleActivity(settings: DiscordRichPresenceSettings) = DiscordActivity(
    type = settings.activityType,
    details = "Browsing Nuvio",
)

private fun String.toDiscordEpisodeLabel(): String {
    val match = Regex("""S(\d+)E(\d+)(?:\s*-\s*(.*))?""").matchEntire(trim())
        ?: return this
    val season = match.groupValues[1]
    val episode = match.groupValues[2]
    val title = match.groupValues.getOrNull(3).orEmpty().trim()
    return if (title.isBlank()) "S$season, E$episode" else "S$season, E$episode: $title"
}


// Discord refuses the whole activity (evt=ERROR) when a text field is outside 2..128 characters
// or an image key/URL is longer than 300 characters (SET_ACTIVITY schema of discord/embedded-app-sdk).
private const val MaxActivityTextLength = 128
private const val MaxActivityImageLength = 300
private const val PausedSuffix = " • Paused"

internal fun String?.toDiscordActivityText(maxLength: Int = MaxActivityTextLength): String? {
    val text = this?.trim().orEmpty()
    if (text.isEmpty()) return null
    val clamped = if (text.length > maxLength) {
        // Cut on a code point boundary: a split surrogate pair would be sent as "?".
        val cut = text.take(maxLength - 1).let { if (it.last().isHighSurrogate()) it.dropLast(1) else it }
        cut.trimEnd() + "…"
    } else {
        text
    }
    return clamped.padEnd(2)
}

internal fun String?.toDiscordActivityImage(): String? =
    this?.trim()?.takeIf { url ->
        url.length <= MaxActivityImageLength &&
            (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true))
    }

// Fallback for an activity Discord refused: drops the fields clients disagree on (custom name, artwork).
private fun DiscordActivity.withoutOptionalFields(): DiscordActivity =
    copy(name = null, assets = null, buttons = null)

// Keeps the presence in step with the app: when Discord refuses the activity, retry once with only the plain text fields.
internal suspend fun DiscordIpcClient.publishActivity(activity: DiscordActivity): SetActivityResult {
    val result = setActivity(activity)
    if (result != SetActivityResult.Rejected) return result
    return setActivity(activity.withoutOptionalFields())
}

internal fun PresenceSnapshot.toDiscordActivity(
    settings: DiscordRichPresenceSettings = DiscordRichPresenceSettings(),
    imdbButtonLabel: String = "View on IMDb",
): DiscordActivity = when (this) {
    is PresenceSnapshot.Tab -> DiscordActivity(
        type = settings.activityType,
        // Raw enum name rendered "Browsing LiveTv" (C7).
        details = "Browsing ${if (tab.name == "LiveTv") "Live TV" else tab.name}",
    )
    is PresenceSnapshot.Details -> DiscordActivity(
        type = settings.activityType,
        name = if (settings.showTitleAsName) title.toDiscordActivityText() else null,
        details = "Viewing $title".toDiscordActivityText(),
    )
    is PresenceSnapshot.Player -> {
        val episode = episodeLabel?.toDiscordEpisodeLabel()
        val displayTitle = title.toDiscordActivityText()
        // Discord expects Unix timestamps in seconds, not milliseconds.
        val startSecs = (System.currentTimeMillis() - positionMs) / 1_000L
        DiscordActivity(
            type = settings.activityType,
            // Show the media title under the pseudo when the client honors it.
            name = displayTitle.takeIf { settings.showTitleAsName },
            details = displayTitle, // Always keep the title here as a fallback for clients that ignore `name`.
            state = when {
                isPlaying -> episode.toDiscordActivityText()
                // Show-playback-state ON is the case that must say Paused
                // (this was inverted, C2): desktop has no play/pause
                // small-image asset, so the state line carries it. OFF
                // means the user asked not to show playback state at all.
                settings.showPlaybackState ->
                    // Shorten the episode first so a long label cannot cut the suffix and look like playback.
                    episode.toDiscordActivityText(MaxActivityTextLength - PausedSuffix.length)
                        ?.let { "${it.trimEnd()}$PausedSuffix" } ?: "Paused"
                else -> episode.toDiscordActivityText()
            },
            timestamps = if (settings.showTimestamps && isPlaying) {
                // start + end -> Discord renders a live progress bar with time remaining.
                DiscordActivityTimestamps(
                    start = startSecs,
                    end = if (durationMs > 0L) startSecs + durationMs / 1_000L else null,
                )
            } else {
                null
            },
            assets = run {
                val largeImage = posterUrl.toDiscordActivityImage().takeIf { settings.showPoster }
                // No small_text: it is the hover text *for* a small_image,
                // and desktop has no play/pause artwork registered under its
                // client id (that art belongs to Enhanced's application id).
                // An assets object whose only field was small_text rendered
                // nothing and risked outright rejection (C3); playback state
                // is carried by the state line instead.
                largeImage?.let {
                    DiscordActivityAssets(largeImage = it, largeText = displayTitle)
                }
            },
            buttons = imdbId
                ?.trim()
                ?.takeIf { settings.showImdbButton && it.startsWith("tt", ignoreCase = true) }
                ?.let { id ->
                    listOf(DiscordActivityButton(label = imdbButtonLabel, url = "https://www.imdb.com/title/$id/"))
                },
        )
    }
}
