package com.nuvio.app.features.notifications

import co.touchlab.kermit.Logger
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.core.deeplink.AppDeepLinkRepository
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.window.DesktopTrayOwner
import com.nuvio.app.core.ui.AppPresenceState
import com.nuvio.app.core.ui.PresenceSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.awt.Color
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.Image
import java.awt.SystemTray
import java.awt.image.BufferedImage
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import javax.imageio.ImageIO
import javax.swing.SwingUtilities

/**
 * Desktop episode-release alerts via an AWT tray icon + balloon/toast
 * (`TrayIcon.displayMessage`, which Windows renders as a toast).
 *
 * There is no OS scheduler behind this (unlike Android WorkManager / iOS
 * UNUserNotification), so alerts only fire while the app is running —
 * including hidden to tray. To cover the common missed cases, the armed
 * request list and delivered ids are persisted: a restart re-arms, and a
 * request whose 09:00 trigger passed while the app was closed or the
 * machine asleep still fires as a same-day catch-up, once (deduped by
 * requestId). Requests from earlier days are dropped, never spammed late.
 *
 * Windows only, matching the existing close-to-tray support: AWT tray
 * balloons are not a reliable notification surface on macOS/Linux, so
 * those report unsupported honestly instead of silently no-oping.
 *
 * The icon is the shared [DesktopTrayOwner] icon: while alerts are armed
 * this holds the notification reason on it, so close-to-tray and alerts
 * together still show a single Nuvio tray icon (with the Open/Quit menu;
 * a click while a balloon is pending follows the notification instead).
 *
 * Perf: one timer coroutine while requests are armed, sleeping in
 * <=10-minute chunks (recomputed against the wall clock, so sleep/resume
 * and timezone changes are caught) — no polling. Delivery itself is
 * deferred until playback ends so a toast never lands over video and the
 * calendar/notification machinery stays out of the playback window.
 */
internal actual object EpisodeReleaseNotificationPlatform {
    private const val armedStoreKey = "desktop_armed_episode_release_notifications"
    private const val maxTimerSleepMs = 10 * 60_000L
    private const val deliveryStaggerMs = 1_500L
    private const val testIconLingerMs = 30_000L
    private const val trayIconSizePx = 32
    // Windows balloon limits; longer text is truncated by the OS anyway.
    private const val maxTitleChars = 63
    private const val maxBodyChars = 255

    private val log = Logger.withTag("EpisodeReleaseNotificationsDesktop")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val store by lazy { DesktopStorage.store("nuvio_episode_release_notifications_platform") }

    private val lock = Any()
    private var trayReasonHeld: Boolean = false
    private var armedRequests: List<EpisodeReleaseNotificationRequest> = emptyList()
    private var deliveredRequestIds: Set<String> = emptySet()
    private var pendingDeepLinkUrl: String? = null
    private var timerJob: Job? = null
    private var testIconRemovalJob: Job? = null
    private var hasLoadedPersisted = false

    actual val isSupported: Boolean by lazy {
        val isWindows = System.getProperty("os.name")
            ?.startsWith("Windows", ignoreCase = true) == true
        isWindows && runCatching {
            !GraphicsEnvironment.isHeadless() && SystemTray.isSupported()
        }.getOrDefault(false)
    }

    actual suspend fun notificationsAuthorized(): Boolean {
        if (!isSupported) return false
        // No OS permission concept for tray balloons; support is the gate.
        // Re-arm anything persisted by a previous session so a 09:00 alert
        // is not missed while the repository rebuilds the schedule.
        loadPersistedAndArmOnce()
        return true
    }

    actual suspend fun requestAuthorization(): Boolean =
        isSupported && ensureTrayIconInstalled()

    actual suspend fun scheduleEpisodeReleaseNotifications(
        requests: List<EpisodeReleaseNotificationRequest>,
    ) {
        if (!isSupported) return
        loadPersistedAndArmOnce()
        val deduped = requests
            .distinctBy(EpisodeReleaseNotificationRequest::requestId)
            .sortedBy(EpisodeReleaseNotificationRequest::releaseDateIso)
        synchronized(lock) {
            // Replace, never accumulate: the list is for the active profile
            // only (requestId embeds profileId), so a profile switch swaps
            // the armed set instead of stacking both profiles' timers.
            armedRequests = deduped
            deliveredRequestIds = pruneDelivered(deliveredRequestIds)
            testIconRemovalJob?.cancel()
            testIconRemovalJob = null
        }
        persist()
        if (deduped.isEmpty()) {
            restartTimer()
            removeTrayIcon()
            return
        }
        restartTimer()
        check(ensureTrayIconInstalled()) { "System tray icon could not be installed" }
    }

    actual suspend fun clearScheduledEpisodeReleaseNotifications() {
        synchronized(lock) {
            armedRequests = emptyList()
            // Delivered ids survive a disable so re-enabling later the same
            // day does not re-fire alerts already shown.
            deliveredRequestIds = pruneDelivered(deliveredRequestIds)
            pendingDeepLinkUrl = null
            DesktopTrayOwner.setNotificationPending(false)
            testIconRemovalJob?.cancel()
            testIconRemovalJob = null
            hasLoadedPersisted = true
        }
        persist()
        restartTimer()
        removeTrayIcon()
    }

    actual suspend fun showTestNotification(request: EpisodeReleaseNotificationRequest) {
        check(isSupported) { "Tray notifications are not supported on this platform" }
        check(ensureTrayIconInstalled()) { "System tray icon could not be installed" }
        display(request)
        // A test with alerts disabled should not leave an icon behind
        // forever; give the balloon time to be seen/clicked, then remove.
        val shouldLinger = synchronized(lock) { armedRequests.isEmpty() }
        if (shouldLinger) {
            synchronized(lock) {
                testIconRemovalJob?.cancel()
                testIconRemovalJob = scope.launch {
                    delay(testIconLingerMs)
                    val stillUnarmed = synchronized(lock) { armedRequests.isEmpty() }
                    if (stillUnarmed) removeTrayIcon()
                }
            }
        }
    }

    private fun restartTimer() {
        synchronized(lock) {
            timerJob?.cancel()
            timerJob = if (armedRequests.isEmpty()) {
                null
            } else {
                scope.launch { runTimerLoop() }
            }
        }
    }

    private suspend fun runTimerLoop() {
        while (true) {
            val now = LocalDateTime.now()
            val today = now.toLocalDate()
            val (due, nextTrigger, hasArmed) = synchronized(lock) {
                val before = armedRequests
                armedRequests = before.filter { request ->
                    parseReleaseDate(request)?.let { it >= today } ?: false
                }
                if (armedRequests.size != before.size) persistLocked()
                val pending = armedRequests.filter { it.requestId !in deliveredRequestIds }
                val dueNow = pending.filter { request ->
                    val date = parseReleaseDate(request)
                    date == today && triggerAt(request) <= now
                }
                val next = pending
                    .map(::triggerAt)
                    .filter { it > now }
                    .minOrNull()
                Triple(dueNow, next, armedRequests.isNotEmpty())
            }
            if (!hasArmed) {
                removeTrayIcon()
                return
            }
            if (due.isEmpty()) {
                val sleepMs = nextTrigger
                    ?.let { ChronoUnit.MILLIS.between(now, it).coerceAtLeast(1L) }
                    ?: maxTimerSleepMs
                delay(minOf(sleepMs, maxTimerSleepMs))
                continue
            }
            // Never toast over playback; the same-day catch-up above still
            // delivers once the player closes.
            awaitPlaybackEnded()
            var deliveredAny = false
            for (request in due) {
                if (LocalDate.now() != today) break
                val alreadyDelivered = synchronized(lock) { request.requestId in deliveredRequestIds }
                if (alreadyDelivered) continue
                if (!runCatching { display(request) }.isSuccess) break
                synchronized(lock) {
                    deliveredRequestIds = deliveredRequestIds + request.requestId
                    persistLocked()
                }
                deliveredAny = true
                delay(deliveryStaggerMs)
            }
            if (!deliveredAny) {
                // Tray unavailable right now (e.g. explorer restart); retry
                // on the chunk cadence instead of spinning.
                delay(maxTimerSleepMs)
            }
        }
    }

    private suspend fun awaitPlaybackEnded() {
        if (!PlaybackWorkGate.isPlaybackActive) return
        combine(
            PlaybackWorkGate.playbackActive,
            AppPresenceState.current,
        ) { playerSessionActive, presence ->
            playerSessionActive ||
                (presence as? PresenceSnapshot.Player)?.isPlaying == true
        }.first { playbackActive -> !playbackActive }
    }

    private fun display(request: EpisodeReleaseNotificationRequest) {
        check(ensureTrayIconInstalled()) { "System tray icon could not be installed" }
        synchronized(lock) { pendingDeepLinkUrl = request.deepLinkUrl }
        DesktopTrayOwner.setNotificationPending(true)
        check(
            DesktopTrayOwner.displayMessage(
                request.notificationTitle.truncated(maxTitleChars),
                request.notificationBody.truncated(maxBodyChars),
            ),
        ) { "System tray icon could not be installed" }
    }

    private fun ensureTrayIconInstalled(): Boolean {
        if (!isSupported) return false
        synchronized(lock) { if (trayReasonHeld) return true }
        val installed = DesktopTrayOwner.acquireNotifications(
            image = loadTrayImage(),
            onActivated = ::onTrayIconActivated,
        )
        synchronized(lock) { trayReasonHeld = installed }
        return installed
    }

    private fun removeTrayIcon() {
        val held = synchronized(lock) {
            val current = trayReasonHeld
            trayReasonHeld = false
            current
        }
        if (held) DesktopTrayOwner.releaseNotifications()
    }

    private fun onTrayIconActivated() {
        // Balloon click and tray-icon activation both land here.
        val deepLinkUrl = synchronized(lock) {
            val pending = pendingDeepLinkUrl
            pendingDeepLinkUrl = null
            pending
        }
        DesktopTrayOwner.setNotificationPending(false)
        SwingUtilities.invokeLater {
            val frame = Frame.getFrames().firstOrNull { it.title.startsWith("Nuvio") }
                ?: Frame.getFrames().firstOrNull()
            frame?.let {
                it.extendedState = it.extendedState and Frame.ICONIFIED.inv()
                it.isVisible = true
                it.toFront()
                it.requestFocus()
            }
            deepLinkUrl?.let(AppDeepLinkRepository::handleUrl)
        }
    }

    private fun loadTrayImage(): Image {
        val decoded = runCatching {
            val stream = Thread.currentThread().contextClassLoader
                ?.getResourceAsStream("icons/nuvio-app-icon-transparent.png")
                ?: javaClass.classLoader?.getResourceAsStream("icons/nuvio-app-icon-transparent.png")
            stream?.use(ImageIO::read)
        }.getOrNull()
        // Pre-scale once to tray size; the source PNG is far larger than the
        // 16-32px slot and AWT would otherwise keep/scale the full bitmap.
        val scaled = BufferedImage(trayIconSizePx, trayIconSizePx, BufferedImage.TYPE_INT_ARGB)
        val graphics = scaled.createGraphics()
        try {
            if (decoded != null && decoded.width > 0 && decoded.height > 0) {
                graphics.drawImage(decoded, 0, 0, trayIconSizePx, trayIconSizePx, null)
            } else {
                graphics.color = Color(0x2B, 0x2B, 0x2B)
                graphics.fillOval(2, 2, trayIconSizePx - 4, trayIconSizePx - 4)
            }
        } finally {
            graphics.dispose()
        }
        return scaled
    }

    private fun loadPersistedAndArmOnce() {
        val shouldLoad = synchronized(lock) {
            if (hasLoadedPersisted) {
                false
            } else {
                hasLoadedPersisted = true
                true
            }
        }
        if (!shouldLoad) return
        val payload = runCatching { store.getString(armedStoreKey) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: return
        val stored = runCatching {
            json.decodeFromString<StoredDesktopArmedNotifications>(payload)
        }.onFailure { error ->
            log.w { "Failed to decode persisted desktop notifications: ${error.message}" }
        }.getOrNull() ?: return
        synchronized(lock) {
            if (armedRequests.isEmpty()) {
                armedRequests = stored.requests
                    .distinctBy(EpisodeReleaseNotificationRequest::requestId)
            }
            deliveredRequestIds = pruneDelivered(stored.deliveredRequestIds.toSet())
        }
        restartTimer()
    }

    private fun persist() = synchronized(lock) { persistLocked() }

    /** Caller must hold [lock]. */
    private fun persistLocked() {
        runCatching {
            store.putString(
                armedStoreKey,
                json.encodeToString(
                    StoredDesktopArmedNotifications(
                        requests = armedRequests,
                        deliveredRequestIds = deliveredRequestIds.sorted(),
                    ),
                ),
            )
        }.onFailure { error ->
            log.w(error) { "Failed to persist desktop notification schedule" }
        }
    }

    private fun pruneDelivered(delivered: Set<String>): Set<String> {
        val cutoff = LocalDate.now().minusDays(2)
        return delivered.filterTo(mutableSetOf()) { requestId ->
            // requestId ends with the release ISO date.
            runCatching { LocalDate.parse(requestId.takeLast(10)) }
                .getOrNull()
                ?.let { it >= cutoff }
                ?: false
        }
    }

    private fun parseReleaseDate(request: EpisodeReleaseNotificationRequest): LocalDate? =
        runCatching { LocalDate.parse(request.releaseDateIso) }.getOrNull()

    private fun triggerAt(request: EpisodeReleaseNotificationRequest): LocalDateTime =
        parseReleaseDate(request)
            ?.atTime(EpisodeReleaseNotificationHour, EpisodeReleaseNotificationMinute)
            ?: LocalDateTime.MAX

    private fun String.truncated(maxChars: Int): String =
        if (length <= maxChars) this else take(maxChars - 1).trimEnd() + "…"
}

@Serializable
private data class StoredDesktopArmedNotifications(
    val requests: List<EpisodeReleaseNotificationRequest> = emptyList(),
    val deliveredRequestIds: List<String> = emptyList(),
)
