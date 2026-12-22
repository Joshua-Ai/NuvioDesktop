package com.nuvio.app.features.collection

internal expect object CollectionStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)

    // Explicit-profile variants: the no-arg forms resolve the active
    // profile at call time, so a profile flip between a caller's check
    // and the write could store one profile's payload under another.
    // CollectionRepository captures the profile it loaded and passes it.
    fun loadPayload(profileId: Int): String?
    fun savePayload(payload: String, profileId: Int)

    /** Erase one profile's payload (profile deletion), active or not. */
    fun removePayload(profileId: Int)

    /**
     * Persisted "local edits not yet confirmed pushed" marker for the
     * active profile, so a pull after an offline edit / failed push /
     * close-inside-the-debounce cannot silently overwrite the edit.
     */
    fun loadDirtyFlag(): Boolean
    fun saveDirtyFlag(dirty: Boolean)
    fun loadDirtyFlag(profileId: Int): Boolean
    fun saveDirtyFlag(dirty: Boolean, profileId: Int)
}
