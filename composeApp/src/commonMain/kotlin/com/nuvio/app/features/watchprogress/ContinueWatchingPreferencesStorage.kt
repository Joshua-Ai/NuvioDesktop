package com.nuvio.app.features.watchprogress

internal expect object ContinueWatchingPreferencesStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)
    fun loadCardDisplayPayload(): String?
    fun saveCardDisplayPayload(payload: String)

    /** Erases both payloads of [profileId] (profile deletion), active or not. */
    fun removeProfile(profileId: Int)
}
