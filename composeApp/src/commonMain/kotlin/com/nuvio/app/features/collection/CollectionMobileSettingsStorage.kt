package com.nuvio.app.features.collection

internal expect object CollectionMobileSettingsStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)

    // Explicit-profile variants (see CollectionStorage): callers that
    // captured a profile must not write under whichever is active now.
    fun loadPayload(profileId: Int): String?
    fun savePayload(payload: String, profileId: Int)

    /** Erase one profile's payload (profile deletion), active or not. */
    fun removePayload(profileId: Int)
}
