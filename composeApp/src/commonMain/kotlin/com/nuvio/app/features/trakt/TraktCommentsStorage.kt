package com.nuvio.app.features.trakt

import kotlinx.serialization.json.JsonObject

internal expect object TraktCommentsStorage {
    fun loadEnabled(): Boolean?
    fun saveEnabled(enabled: Boolean)

    /** Erases [profileId]'s stored flag (profile deletion), active or not. */
    fun removeProfile(profileId: Int)
    fun exportToSyncPayload(): JsonObject
    fun replaceFromSyncPayload(payload: JsonObject)
}
