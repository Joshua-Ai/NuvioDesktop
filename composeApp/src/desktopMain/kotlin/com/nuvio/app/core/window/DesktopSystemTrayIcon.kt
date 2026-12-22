package com.nuvio.app.core.window

import co.touchlab.kermit.Logger
import java.awt.AWTException
import java.awt.GraphicsEnvironment
import java.awt.Image
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.image.BufferedImage
import javax.swing.SwingUtilities

/**
 * The one Windows tray icon, shared by every reason Nuvio needs one:
 * close-to-tray (Open/Quit menu, click restores the window) and episode
 * release notifications (balloon/toast via [displayMessage], click follows
 * the pending notification's deep link). Each owner acquires its reason and
 * releases it when done; the icon exists while at least one reason is held,
 * so enabling both features never shows two Nuvio icons.
 *
 * Click routing: a click while a notification is pending goes to the
 * notification handler (restore + deep link); any other click is the
 * close-to-tray Open action (or the notification handler when that is the
 * only reason held).
 */
internal object DesktopTrayOwner {
    private val log = Logger.withTag("DesktopSystemTray")
    private val lock = Any()

    private var trayIcon: TrayIcon? = null

    // Close-to-tray reason.
    private var closeImage: Image? = null
    private var openLabel: String? = null
    private var quitLabel: String? = null
    private var onOpen: (() -> Unit)? = null
    private var onQuit: (() -> Unit)? = null

    // Notification reason.
    private var notificationImage: Image? = null
    private var onNotificationActivated: (() -> Unit)? = null
    private var notificationPending: Boolean = false

    /** True while the shared icon is installed for the close-to-tray reason. */
    val isCloseToTrayInstalled: Boolean
        get() = synchronized(lock) { trayIcon != null && onOpen != null }

    val isInstalled: Boolean
        get() = synchronized(lock) { trayIcon != null }

    fun acquireCloseToTray(
        image: Image,
        openLabel: String,
        quitLabel: String,
        onOpen: () -> Unit,
        onQuit: () -> Unit,
    ): Boolean {
        synchronized(lock) {
            closeImage = scaledTrayImage(image)
            this.openLabel = openLabel
            this.quitLabel = quitLabel
            this.onOpen = onOpen
            this.onQuit = onQuit
        }
        if (syncIcon()) return true
        // Install genuinely failed: drop the reason so a later retry (the
        // setting toggle, an icon change) starts clean. The caller keeps
        // the user's setting and surfaces the failure instead of silently
        // flipping the toggle off.
        releaseCloseToTray()
        return false
    }

    fun releaseCloseToTray() {
        synchronized(lock) {
            closeImage = null
            openLabel = null
            quitLabel = null
            onOpen = null
            onQuit = null
        }
        syncIcon()
    }

    fun acquireNotifications(
        image: Image,
        onActivated: () -> Unit,
    ): Boolean {
        synchronized(lock) {
            notificationImage = scaledTrayImage(image)
            onNotificationActivated = onActivated
        }
        if (syncIcon()) return true
        releaseNotifications()
        return false
    }

    fun releaseNotifications() {
        synchronized(lock) {
            notificationImage = null
            onNotificationActivated = null
            notificationPending = false
        }
        syncIcon()
    }

    /** Marks that a balloon is (or is no longer) waiting for its click. */
    fun setNotificationPending(pending: Boolean) {
        synchronized(lock) { notificationPending = pending }
    }

    /**
     * Shows a balloon/toast on the shared icon. The caller must already
     * hold the notification reason. Returns false when no icon is installed.
     */
    fun displayMessage(title: String, body: String): Boolean {
        val icon = synchronized(lock) { trayIcon } ?: return false
        SwingUtilities.invokeLater {
            runCatching {
                icon.displayMessage(title, body, TrayIcon.MessageType.INFO)
            }.onFailure { error ->
                log.w(error) { "Failed to display tray notification" }
            }
        }
        return true
    }

    private fun onIconActivated() {
        val handler = synchronized(lock) {
            when {
                notificationPending && onNotificationActivated != null -> onNotificationActivated
                onOpen != null -> onOpen
                else -> onNotificationActivated
            }
        }
        handler?.invoke()
    }

    /**
     * Installs, updates in place, or removes the single [TrayIcon] so it
     * matches the reasons currently held. Returns whether an icon is
     * installed afterwards (false also when no reason is held).
     */
    private fun syncIcon(): Boolean {
        if (GraphicsEnvironment.isHeadless() || !SystemTray.isSupported()) return false
        var installed = false
        val sync = Runnable {
            installed = synchronized(lock) { syncIconLocked() }
        }
        if (SwingUtilities.isEventDispatchThread()) {
            sync.run()
        } else {
            runCatching { SwingUtilities.invokeAndWait(sync) }
                .onFailure { error -> log.e(error) { "Failed to sync system tray icon" } }
        }
        return installed
    }

    /** Caller must hold [lock] and be on the EDT. */
    private fun syncIconLocked(): Boolean {
        val image = closeImage ?: notificationImage
        if (image == null) {
            trayIcon?.let { icon ->
                runCatching { SystemTray.getSystemTray().remove(icon) }
            }
            trayIcon = null
            return false
        }
        val popupMenu = if (onOpen != null && onQuit != null) {
            PopupMenu().apply {
                add(MenuItem(openLabel ?: "Open Nuvio").apply {
                    addActionListener { synchronized(lock) { onOpen }?.invoke() }
                })
                addSeparator()
                add(MenuItem(quitLabel ?: "Quit Nuvio").apply {
                    addActionListener { synchronized(lock) { onQuit }?.invoke() }
                })
            }
        } else {
            null
        }
        val existing = trayIcon
        if (existing != null) {
            existing.image = image
            existing.popupMenu = popupMenu
            return true
        }
        val icon = TrayIcon(image, "Nuvio", popupMenu).apply {
            isImageAutoSize = true
            addActionListener { onIconActivated() }
        }
        return try {
            SystemTray.getSystemTray().add(icon)
            trayIcon = icon
            true
        } catch (error: AWTException) {
            log.e(error) { "Failed to install Windows system tray icon" }
            false
        }
    }
}

internal fun shouldHideWindowToTray(
    closeToTrayEnabled: Boolean,
    trayIconInstalled: Boolean,
): Boolean = closeToTrayEnabled && trayIconInstalled

/**
 * Hiding to the tray must not leave playback decoding/rendering invisibly
 * (full CPU/GPU cost on low-end hardware for a window nobody can see), so a
 * playing player is paused on hide. Picture-in-picture is exempt: its
 * separate window stays visible, so playback there is intentional.
 */
internal fun shouldPausePlaybackOnHideToTray(
    isPlaying: Boolean,
    isInPictureInPicture: Boolean,
): Boolean = isPlaying && !isInPictureInPicture

/**
 * Bounds the resident tray bitmap: a full-size (256px+) app icon held for
 * a 16-32px tray slot (48px at 150% scaling) wastes memory on low-end
 * hardware and AWT rescales it on every paint. Images already at tray
 * size pass through untouched (identity preserved for in-place updates).
 */
internal fun scaledTrayImage(image: Image, maxSizePx: Int = 64): Image {
    val width = image.getWidth(null)
    val height = image.getHeight(null)
    if (width <= 0 || height <= 0 || (width <= maxSizePx && height <= maxSizePx)) return image
    val scale = maxSizePx.toDouble() / maxOf(width, height)
    val scaledWidth = maxOf(1, (width * scale).toInt())
    val scaledHeight = maxOf(1, (height * scale).toInt())
    val scaled = BufferedImage(scaledWidth, scaledHeight, BufferedImage.TYPE_INT_ARGB)
    val graphics = scaled.createGraphics()
    try {
        graphics.drawImage(image, 0, 0, scaledWidth, scaledHeight, null)
    } finally {
        graphics.dispose()
    }
    return scaled
}
