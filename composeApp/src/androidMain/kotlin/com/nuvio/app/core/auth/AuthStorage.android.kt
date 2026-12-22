package com.nuvio.app.core.auth

import android.content.Context
import android.content.SharedPreferences

/**
 * Accepted risk (swarm3 C5): unlike desktop's encrypted secure store, the
 * Android session payload sits in MODE_PRIVATE SharedPreferences, so it is
 * readable with root/backup/forensic access. Migrating to
 * EncryptedSharedPreferences/Keystore needs a new dependency plus a
 * payload migration and on-device verification; do not half-do it here.
 */
actual object AuthStorage {
    private const val PREFS_NAME = "nuvio_auth"
    private const val KEY_ANONYMOUS_USER_ID = "anonymous_user_id"
    private const val SESSION_KEY_PREFIX = "supabase_session:"

    private var appContext: Context? = null
    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
        preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    actual fun loadAnonymousUserId(): String? =
        preferences?.getString(KEY_ANONYMOUS_USER_ID, null)

    actual fun saveAnonymousUserId(userId: String) {
        preferences?.edit()?.putString(KEY_ANONYMOUS_USER_ID, userId)?.commit()
    }

    actual fun clearAnonymousUserId() {
        preferences?.edit()?.remove(KEY_ANONYMOUS_USER_ID)?.commit()
    }

    actual fun loadFlag(key: String): Boolean =
        preferences?.getBoolean(key, false) == true

    actual fun saveFlag(key: String, value: Boolean) {
        // commit(), not apply(): flags gate the sign-out/session-restore
        // paths and must survive an immediate process death.
        preferences?.edit()?.putBoolean(key, value)?.commit()
    }

    actual fun loadSupabaseSession(backendUrl: String): String? {
        preferences?.getString(supabaseSessionStorageKey(backendUrl), null)?.let { return it }
        // Migrate a session left by auth-kt's default SettingsSessionManager
        // in the default SharedPreferences (outside the account wipe's store
        // list), then delete the legacy copy (swarm3 C1).
        val legacy = legacyPreferences()
            ?.getString(legacySupabaseSessionKey(backendUrl), null)
            ?: return null
        saveSupabaseSession(backendUrl, legacy)
        return legacy
    }

    actual fun saveSupabaseSession(backendUrl: String, payload: String) {
        preferences?.edit()
            ?.putString(supabaseSessionStorageKey(backendUrl), payload)
            ?.commit()
        removeLegacySession(backendUrl)
    }

    actual fun clearSupabaseSession(backendUrl: String) {
        preferences?.edit()
            ?.remove(supabaseSessionStorageKey(backendUrl))
            ?.commit()
        removeLegacySession(backendUrl)
    }

    actual fun clearAllSupabaseSessions() {
        preferences?.let { prefs ->
            val editor = prefs.edit()
            prefs.all.keys
                .filter { it.startsWith(SESSION_KEY_PREFIX) }
                .forEach(editor::remove)
            editor.commit()
        }
        legacyPreferences()?.let { prefs ->
            val editor = prefs.edit()
            prefs.all.keys
                .filter { it.endsWith("-session") }
                .forEach(editor::remove)
            editor.commit()
        }
    }

    actual fun hasSupabaseSession(backendUrl: String): Boolean =
        preferences?.contains(supabaseSessionStorageKey(backendUrl)) == true ||
            legacyPreferences()?.contains(legacySupabaseSessionKey(backendUrl)) == true

    actual fun hasAnySupabaseSession(): Boolean =
        preferences?.all?.keys?.any { it.startsWith(SESSION_KEY_PREFIX) } == true ||
            legacyPreferences()?.all?.keys?.any { it.endsWith("-session") } == true

    /**
     * The default SharedPreferences auth-kt's no-arg settings used
     * (`<package>_preferences`), which the account wipe never cleared.
     */
    private fun legacyPreferences(): SharedPreferences? =
        appContext?.let { context ->
            context.getSharedPreferences(
                "${context.packageName}_preferences",
                Context.MODE_PRIVATE,
            )
        }

    private fun removeLegacySession(backendUrl: String) {
        legacyPreferences()?.edit()
            ?.remove(legacySupabaseSessionKey(backendUrl))
            ?.commit()
    }
}
