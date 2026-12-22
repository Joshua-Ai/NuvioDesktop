package com.nuvio.app.core.auth

import platform.Foundation.NSUserDefaults

/**
 * Accepted risk (swarm3 C5): unlike desktop's encrypted secure store, the
 * iOS session payload sits in NSUserDefaults rather than the Keychain, so
 * it is readable with jailbreak/backup/forensic access. Migrating to the
 * Keychain needs a payload migration and on-device verification.
 */
actual object AuthStorage {
    private const val KEY_ANONYMOUS_USER_ID = "anonymous_user_id"
    private const val SESSION_KEY_PREFIX = "supabase_session:"

    actual fun loadAnonymousUserId(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(KEY_ANONYMOUS_USER_ID)

    actual fun saveAnonymousUserId(userId: String) {
        NSUserDefaults.standardUserDefaults.setObject(userId, forKey = KEY_ANONYMOUS_USER_ID)
    }

    actual fun clearAnonymousUserId() {
        NSUserDefaults.standardUserDefaults.removeObjectForKey(KEY_ANONYMOUS_USER_ID)
    }

    actual fun loadFlag(key: String): Boolean =
        NSUserDefaults.standardUserDefaults.boolForKey(key)

    actual fun saveFlag(key: String, value: Boolean) {
        NSUserDefaults.standardUserDefaults.setBool(value, forKey = key)
    }

    actual fun loadSupabaseSession(backendUrl: String): String? {
        val defaults = NSUserDefaults.standardUserDefaults
        defaults.stringForKey(supabaseSessionStorageKey(backendUrl))?.let { return it }
        // Migrate a session left by auth-kt's default SettingsSessionManager
        // under its legacy key, then delete that copy (swarm3 C1).
        val legacy = defaults.stringForKey(legacySupabaseSessionKey(backendUrl))
            ?: return null
        saveSupabaseSession(backendUrl, legacy)
        return legacy
    }

    actual fun saveSupabaseSession(backendUrl: String, payload: String) {
        NSUserDefaults.standardUserDefaults
            .setObject(payload, forKey = supabaseSessionStorageKey(backendUrl))
        removeLegacySession(backendUrl)
    }

    actual fun clearSupabaseSession(backendUrl: String) {
        NSUserDefaults.standardUserDefaults
            .removeObjectForKey(supabaseSessionStorageKey(backendUrl))
        removeLegacySession(backendUrl)
    }

    actual fun clearAllSupabaseSessions() {
        val defaults = NSUserDefaults.standardUserDefaults
        for (key in defaults.dictionaryRepresentation().keys) {
            val keyString = key as? String ?: continue
            if (keyString.startsWith(SESSION_KEY_PREFIX) || keyString.endsWith("-session")) {
                defaults.removeObjectForKey(keyString)
            }
        }
    }

    actual fun hasSupabaseSession(backendUrl: String): Boolean {
        val defaults = NSUserDefaults.standardUserDefaults
        return defaults.objectForKey(supabaseSessionStorageKey(backendUrl)) != null ||
            defaults.objectForKey(legacySupabaseSessionKey(backendUrl)) != null
    }

    actual fun hasAnySupabaseSession(): Boolean {
        val defaults = NSUserDefaults.standardUserDefaults
        return defaults.dictionaryRepresentation().keys.any { key ->
            val keyString = key as? String ?: return@any false
            keyString.startsWith(SESSION_KEY_PREFIX) || keyString.endsWith("-session")
        }
    }

    private fun removeLegacySession(backendUrl: String) {
        NSUserDefaults.standardUserDefaults
            .removeObjectForKey(legacySupabaseSessionKey(backendUrl))
    }
}
