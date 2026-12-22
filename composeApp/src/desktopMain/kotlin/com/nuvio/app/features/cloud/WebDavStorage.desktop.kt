package com.nuvio.app.features.cloud

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey

/**
 * Desktop WebDAV connection store.
 *
 * The connections JSON (including the password) lives in a DesktopStorage
 * secure store: encrypted at rest with an OS-held key (DPAPI / Keychain /
 * Secret Service; see DesktopCredentialKey), unlike the plaintext mobile
 * stores. It is not synced. Do not add the password to logs or diagnostics.
 */
internal actual object WebDavStorage {
    private const val connectionsKey = "webdav_connections"

    private val store by lazy { DesktopStorage.secureStore("nuvio_webdav") }

    actual fun load(): String? =
        runCatching { store.getString(ProfileScopedKey.of(connectionsKey)) }.getOrNull()

    actual fun save(payload: String): Boolean =
        runCatching { store.putString(ProfileScopedKey.of(connectionsKey), payload) }.isSuccess

    actual fun delete(profileId: Int) {
        runCatching { store.remove(ProfileScopedKey.of(connectionsKey, profileId)) }
    }
}
