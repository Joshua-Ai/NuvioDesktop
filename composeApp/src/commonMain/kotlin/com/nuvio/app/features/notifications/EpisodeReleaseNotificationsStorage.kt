package com.nuvio.app.features.notifications

internal expect object EpisodeReleaseNotificationsStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)
    /** Erases this profile's payload (profile deletion; index reuse must not inherit it). */
    fun removePayload(profileId: Int)
}
