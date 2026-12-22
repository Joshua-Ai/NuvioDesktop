package com.nuvio.app.features.notifications

internal expect object EpisodeReleaseNotificationPlatform {
    /**
     * Whether this platform can ever deliver episode-release notifications.
     * Where it cannot (e.g. desktop without a system tray), the repository
     * must not run the calendar machinery at all: it would keep the calendar
     * engine subscribed forever for alerts that can never fire.
     */
    val isSupported: Boolean
    suspend fun notificationsAuthorized(): Boolean
    suspend fun requestAuthorization(): Boolean
    suspend fun scheduleEpisodeReleaseNotifications(requests: List<EpisodeReleaseNotificationRequest>)
    suspend fun clearScheduledEpisodeReleaseNotifications()

    /** Enhanced: show [request] immediately so delivery can be verified. */
    suspend fun showTestNotification(request: EpisodeReleaseNotificationRequest)
}
