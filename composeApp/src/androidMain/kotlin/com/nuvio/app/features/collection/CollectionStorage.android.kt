package com.nuvio.app.features.collection

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.storage.ProfileScopedKey

actual object CollectionStorage {
    private const val preferencesName = "nuvio_collections"
    private const val payloadKey = "collections_payload"
    private const val dirtyKey = "collections_dirty"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadPayload(): String? =
        preferences?.getString(ProfileScopedKey.of(payloadKey), null)

    actual fun loadPayload(profileId: Int): String? =
        preferences?.getString(ProfileScopedKey.of(payloadKey, profileId), null)

    actual fun savePayload(payload: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(payloadKey), payload)
            ?.apply()
    }

    actual fun savePayload(payload: String, profileId: Int) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(payloadKey, profileId), payload)
            ?.apply()
    }

    actual fun removePayload(profileId: Int) {
        preferences
            ?.edit()
            ?.remove(ProfileScopedKey.of(payloadKey, profileId))
            ?.remove(ProfileScopedKey.of(dirtyKey, profileId))
            ?.apply()
    }

    actual fun loadDirtyFlag(): Boolean =
        preferences?.getBoolean(ProfileScopedKey.of(dirtyKey), false) ?: false

    actual fun loadDirtyFlag(profileId: Int): Boolean =
        preferences?.getBoolean(ProfileScopedKey.of(dirtyKey, profileId), false) ?: false

    actual fun saveDirtyFlag(dirty: Boolean) {
        preferences
            ?.edit()
            ?.putBoolean(ProfileScopedKey.of(dirtyKey), dirty)
            ?.apply()
    }

    actual fun saveDirtyFlag(dirty: Boolean, profileId: Int) {
        preferences
            ?.edit()
            ?.putBoolean(ProfileScopedKey.of(dirtyKey, profileId), dirty)
            ?.apply()
    }
}
