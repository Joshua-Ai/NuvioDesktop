package com.nuvio.app.features.library

/** Persists the Library release calendar (episode schedule) per profile across app launches. */
internal expect object LibraryReleaseScheduleStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)
    /** Erases this profile's payload (profile deletion; index reuse must not inherit it). */
    fun removePayload(profileId: Int)
}
