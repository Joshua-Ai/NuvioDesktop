package com.nuvio.app.features.trakt

import com.nuvio.app.core.sync.decodeSyncBoolean
import com.nuvio.app.core.sync.encodeSyncBoolean
import com.nuvio.app.core.storage.ProfileScopedKey
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import platform.Foundation.NSUserDefaults

internal actual object TraktCommentsStorage {
    private const val enabledKey = "comments_enabled"
    private val syncKeys = listOf(enabledKey)

    actual fun loadEnabled(): Boolean? {
        val defaults = NSUserDefaults.standardUserDefaults
        val key = ProfileScopedKey.of(enabledKey)
        return if (defaults.objectForKey(key) != null) {
            defaults.boolForKey(key)
        } else {
            null
        }
    }

    actual fun saveEnabled(enabled: Boolean) {
        NSUserDefaults.standardUserDefaults.setBool(enabled, forKey = ProfileScopedKey.of(enabledKey))
    }

    actual fun removeProfile(profileId: Int) {
        NSUserDefaults.standardUserDefaults.removeObjectForKey(
            ProfileScopedKey.of(enabledKey, profileId),
        )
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
        syncKeys.forEach { key ->
            NSUserDefaults.standardUserDefaults.removeObjectForKey(ProfileScopedKey.of(key))
        }

        (payload.decodeSyncBoolean(enabledKey)
            ?: payload.decodeSyncBoolean("trakt_comments_enabled")
            ?: payload.decodeSyncBoolean("comments_enabled"))?.let(::saveEnabled)
    }
}
