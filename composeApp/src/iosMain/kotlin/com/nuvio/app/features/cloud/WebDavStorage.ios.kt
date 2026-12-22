package com.nuvio.app.features.cloud

import com.nuvio.app.core.storage.ProfileScopedKey
import platform.Foundation.NSUserDefaults

internal actual object WebDavStorage {
    private const val connectionsKey = "webdav_connections"

    actual fun load(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(connectionsKey))

    actual fun save(payload: String): Boolean = runCatching {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = ProfileScopedKey.of(connectionsKey))
    }.isSuccess

    actual fun delete(profileId: Int) {
        runCatching {
            NSUserDefaults.standardUserDefaults.removeObjectForKey(
                ProfileScopedKey.of(connectionsKey, profileId),
            )
        }
    }
}
