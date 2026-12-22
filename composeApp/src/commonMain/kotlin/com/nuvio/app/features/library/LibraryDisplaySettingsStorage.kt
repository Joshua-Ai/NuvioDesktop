package com.nuvio.app.features.library

internal expect object LibraryDisplaySettingsStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)
    /** Erases this profile's payload (profile deletion; index reuse must not inherit it). */
    fun removePayload(profileId: Int)
}
