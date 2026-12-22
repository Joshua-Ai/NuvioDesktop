package com.nuvio.app.core.auth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AuthStorageKeysTest {
    @Test
    fun flagKeysCoverEveryNonSessionFlag() {
        // Desktop clear-all wipes the whole auth store and restores only
        // AUTH_FLAG_KEYS (+ anonymous id); a flag missing here would be
        // silently deleted by session clear-all.
        assertTrue(KEY_SIGN_OUT_PENDING in AUTH_FLAG_KEYS)
        assertTrue(KEY_HAD_ACCOUNT_SESSION in AUTH_FLAG_KEYS)
        assertTrue(KEY_SIGNED_OUT_NOTICE in AUTH_FLAG_KEYS)
        assertEquals(AUTH_FLAG_KEYS.size, AUTH_FLAG_KEYS.toSet().size)
    }

    @Test
    fun flagKeysNeverCollideWithSessionKeys() {
        val sessionKey = supabaseSessionStorageKey("https://example.supabase.co")
        assertFalse(sessionKey in AUTH_FLAG_KEYS)
        assertTrue(AUTH_FLAG_KEYS.none { it.startsWith("supabase_session:") })
        assertTrue(AUTH_FLAG_KEYS.none { it.endsWith("-session") })
    }

    @Test
    fun legacySessionKeyMatchesAuthKtDefault() {
        assertEquals(
            "https://example.supabase.co-session",
            legacySupabaseSessionKey("https://example.supabase.co"),
        )
    }
}
