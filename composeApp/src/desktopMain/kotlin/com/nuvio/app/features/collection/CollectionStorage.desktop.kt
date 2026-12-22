package com.nuvio.app.features.collection

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object CollectionStorage {
    private val store = DesktopStorage.store("nuvio_collections")

    actual fun loadPayload(): String? =
        store.getString(ProfileScopedKey.of("collections"))

    actual fun loadPayload(profileId: Int): String? =
        store.getString(ProfileScopedKey.of("collections", profileId))

    actual fun savePayload(payload: String) {
        store.putString(ProfileScopedKey.of("collections"), payload)
    }

    actual fun savePayload(payload: String, profileId: Int) {
        store.putString(ProfileScopedKey.of("collections", profileId), payload)
    }

    actual fun removePayload(profileId: Int) {
        store.remove(ProfileScopedKey.of("collections", profileId))
        store.remove(ProfileScopedKey.of("collections_dirty", profileId))
    }

    actual fun loadDirtyFlag(): Boolean =
        store.getString(ProfileScopedKey.of("collections_dirty")) == "1"

    actual fun loadDirtyFlag(profileId: Int): Boolean =
        store.getString(ProfileScopedKey.of("collections_dirty", profileId)) == "1"

    actual fun saveDirtyFlag(dirty: Boolean) {
        if (dirty) {
            store.putString(ProfileScopedKey.of("collections_dirty"), "1")
        } else {
            store.remove(ProfileScopedKey.of("collections_dirty"))
        }
    }

    actual fun saveDirtyFlag(dirty: Boolean, profileId: Int) {
        if (dirty) {
            store.putString(ProfileScopedKey.of("collections_dirty", profileId), "1")
        } else {
            store.remove(ProfileScopedKey.of("collections_dirty", profileId))
        }
    }
}
