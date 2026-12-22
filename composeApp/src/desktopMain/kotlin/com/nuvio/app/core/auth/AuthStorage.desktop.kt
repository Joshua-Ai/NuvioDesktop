package com.nuvio.app.core.auth

import com.nuvio.app.core.storage.DesktopStorage
import java.util.prefs.Preferences

internal actual object AuthStorage {
    private val store = DesktopStorage.secureStore("nuvio_auth")

    /** Index of backends with a stored session, so clear-all can find them. */
    private const val KEY_SESSION_BACKENDS = "supabase_session_backends"

    actual fun loadAnonymousUserId(): String? =
        store.getString("anonymous_user_id")

    actual fun saveAnonymousUserId(userId: String) {
        store.putString("anonymous_user_id", userId)
    }

    actual fun clearAnonymousUserId() {
        store.remove("anonymous_user_id")
    }

    actual fun loadFlag(key: String): Boolean =
        store.getBoolean(key) == true

    actual fun saveFlag(key: String, value: Boolean) {
        store.putBoolean(key, value)
    }

    actual fun loadSupabaseSession(backendUrl: String): String? {
        store.getString(supabaseSessionStorageKey(backendUrl))?.let { return it }
        // Migrate a session left by auth-kt's default SettingsSessionManager
        // in java.util.prefs (Windows registry / ~/.java/.userPrefs), then
        // delete the plaintext copy (swarm3 C1).
        val legacy = legacyPreferences().get(legacySupabaseSessionKey(backendUrl), null)
            ?: return null
        saveSupabaseSession(backendUrl, legacy)
        return legacy
    }

    actual fun saveSupabaseSession(backendUrl: String, payload: String) {
        store.putString(supabaseSessionStorageKey(backendUrl), payload)
        val backends = store.getStringSet(KEY_SESSION_BACKENDS).orEmpty()
        if (backendUrl !in backends) {
            store.putStringSet(KEY_SESSION_BACKENDS, backends + backendUrl)
        }
        removeLegacySession(backendUrl)
    }

    actual fun clearSupabaseSession(backendUrl: String) {
        store.remove(supabaseSessionStorageKey(backendUrl))
        store.getStringSet(KEY_SESSION_BACKENDS)?.let { backends ->
            if (backendUrl in backends) {
                store.putStringSet(KEY_SESSION_BACKENDS, backends - backendUrl)
            }
        }
        removeLegacySession(backendUrl)
    }

    actual fun clearAllSupabaseSessions() {
        // Do not trust the backend index: if it was lost/corrupt,
        // index-based deletion leaves other-backend payloads behind
        // (auth-final2 C4) and DesktopStorage.Store has no key
        // enumeration. The auth store holds only the anonymous id,
        // AUTH_FLAG_KEYS and session payloads, so snapshot the
        // non-session entries, wipe the whole store, and restore them.
        val anonymousUserId = loadAnonymousUserId()
        val flags = AUTH_FLAG_KEYS.associateWith { loadFlag(it) }
        store.clear()
        anonymousUserId?.let { saveAnonymousUserId(it) }
        flags.forEach { (key, value) -> if (value) saveFlag(key, true) }
        // Any legacy plaintext session, for any backend ever used.
        runCatching {
            val preferences = legacyPreferences()
            val legacyKeys = preferences.keys().filter { it.endsWith("-session") }
            if (legacyKeys.isNotEmpty()) {
                legacyKeys.forEach(preferences::remove)
                preferences.flush()
            }
        }
    }

    actual fun hasSupabaseSession(backendUrl: String): Boolean =
        // contains(), not getString(): an undecryptable payload (OS key
        // unavailable) is still token material on disk and must not
        // read as "gone" (auth-final2 C4).
        store.contains(supabaseSessionStorageKey(backendUrl)) ||
            runCatching {
                legacyPreferences().get(legacySupabaseSessionKey(backendUrl), null) != null
            }.getOrDefault(false)

    actual fun hasAnySupabaseSession(): Boolean =
        store.getStringSet(KEY_SESSION_BACKENDS).orEmpty()
            .any { store.contains(supabaseSessionStorageKey(it)) } ||
            runCatching {
                legacyPreferences().keys().any { it.endsWith("-session") }
            }.getOrDefault(false)

    private fun legacyPreferences(): Preferences = Preferences.userRoot()

    private fun removeLegacySession(backendUrl: String) {
        runCatching {
            val preferences = legacyPreferences()
            if (preferences.get(legacySupabaseSessionKey(backendUrl), null) != null) {
                preferences.remove(legacySupabaseSessionKey(backendUrl))
                preferences.flush()
            }
        }
    }
}
