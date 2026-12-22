package com.nuvio.app.features.collection

import com.nuvio.app.core.storage.ProfileScopedKey
import platform.Foundation.NSUserDefaults

actual object CollectionStorage {
    private const val payloadKey = "collections_payload"
    private const val dirtyKey = "collections_dirty"

    actual fun loadPayload(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(payloadKey))

    actual fun loadPayload(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(payloadKey, profileId))

    actual fun savePayload(payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = ProfileScopedKey.of(payloadKey))
    }

    actual fun savePayload(payload: String, profileId: Int) {
        NSUserDefaults.standardUserDefaults.setObject(
            payload,
            forKey = ProfileScopedKey.of(payloadKey, profileId),
        )
    }

    actual fun removePayload(profileId: Int) {
        NSUserDefaults.standardUserDefaults.removeObjectForKey(
            ProfileScopedKey.of(payloadKey, profileId),
        )
        NSUserDefaults.standardUserDefaults.removeObjectForKey(
            ProfileScopedKey.of(dirtyKey, profileId),
        )
    }

    actual fun loadDirtyFlag(): Boolean =
        NSUserDefaults.standardUserDefaults.boolForKey(ProfileScopedKey.of(dirtyKey))

    actual fun loadDirtyFlag(profileId: Int): Boolean =
        NSUserDefaults.standardUserDefaults.boolForKey(ProfileScopedKey.of(dirtyKey, profileId))

    actual fun saveDirtyFlag(dirty: Boolean) {
        NSUserDefaults.standardUserDefaults.setBool(dirty, forKey = ProfileScopedKey.of(dirtyKey))
    }

    actual fun saveDirtyFlag(dirty: Boolean, profileId: Int) {
        NSUserDefaults.standardUserDefaults.setBool(
            dirty,
            forKey = ProfileScopedKey.of(dirtyKey, profileId),
        )
    }
}
