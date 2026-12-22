package com.nuvio.app.features.trakt

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.core.sync.decodeSyncBoolean
import com.nuvio.app.core.sync.encodeSyncBoolean
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal actual object TraktCommentsStorage {
    private const val enabledKey = "trakt_comments_enabled"
    private val store = DesktopStorage.store("nuvio_trakt_comments")

    actual fun loadEnabled(): Boolean? =
        store.getBoolean(ProfileScopedKey.of(enabledKey))

    actual fun saveEnabled(enabled: Boolean) {
        store.putBoolean(ProfileScopedKey.of(enabledKey), enabled)
    }

    actual fun removeProfile(profileId: Int) {
        store.remove(ProfileScopedKey.of(enabledKey, profileId))
    }

    actual fun exportToSyncPayload(): JsonObject = buildJsonObject {
        // Desktop historically used "trakt_comments_enabled" as the payload
        // key, mobile "comments_enabled"; emit both so either client (and
        // config transfer between them) can read it.
        loadEnabled()?.let {
            put(enabledKey, encodeSyncBoolean(it))
            put("trakt_comments_enabled", encodeSyncBoolean(it))
            put("comments_enabled", encodeSyncBoolean(it))
        }
    }

    actual fun replaceFromSyncPayload(payload: JsonObject) {
        store.remove(ProfileScopedKey.of(enabledKey))
        (payload.decodeSyncBoolean(enabledKey)
            ?: payload.decodeSyncBoolean("trakt_comments_enabled")
            ?: payload.decodeSyncBoolean("comments_enabled"))?.let(::saveEnabled)
    }
}
