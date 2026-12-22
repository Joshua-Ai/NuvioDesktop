package com.nuvio.app.features.library

internal expect object LibraryStorage {
    fun loadPayload(profileId: Int): String?
    fun savePayload(profileId: Int, payload: String)
    /** Erases this profile's payload (profile deletion; index reuse must not inherit it). */
    fun removePayload(profileId: Int)
}
