package com.nuvio.app.core.auth

/**
 * Set before any sign-out / account-deletion cleanup and cleared only once the
 * stored Supabase session is verified gone. While set, the session manager
 * refuses to load or persist a session, so a failed or interrupted sign-out
 * cannot silently resurrect the account on the next launch (swarm3 C2).
 */
internal const val KEY_SIGN_OUT_PENDING = "sign_out_pending"
internal const val KEY_HAD_ACCOUNT_SESSION = "had_account_session"
internal const val KEY_SIGNED_OUT_NOTICE = "signed_out_notice"

/**
 * Every non-session flag key stored in the auth store. Desktop
 * clear-all preserves exactly these (plus the anonymous id) while
 * wiping the whole store, so a new flag MUST be registered here or
 * session clear-all will delete it.
 */
internal val AUTH_FLAG_KEYS = listOf(
    KEY_SIGN_OUT_PENDING,
    KEY_HAD_ACCOUNT_SESSION,
    KEY_SIGNED_OUT_NOTICE,
)

/** Key of the protected session payload inside the platform auth store. */
internal fun supabaseSessionStorageKey(backendUrl: String): String =
    "supabase_session:$backendUrl"

/**
 * Key auth-kt's default `SettingsSessionManager` used in the platform default
 * settings store (JVM `java.util.prefs.Preferences.userRoot()` — the Windows
 * registry / `~/.java/.userPrefs` — Android default SharedPreferences, iOS
 * standard defaults), where the refresh token sat in plaintext (swarm3 C1).
 * The SDK keyed it by the exact `supabaseUrl` passed to the client.
 */
internal fun legacySupabaseSessionKey(backendUrl: String): String = "$backendUrl-session"

internal expect object AuthStorage {
    fun loadAnonymousUserId(): String?
    fun saveAnonymousUserId(userId: String)
    fun clearAnonymousUserId()
    fun loadFlag(key: String): Boolean
    fun saveFlag(key: String, value: Boolean)

    /**
     * Serialized Supabase session for [backendUrl] from protected storage
     * (desktop: `DesktopStorage.secureStore("nuvio_auth")`, AES-GCM under an
     * OS-held key). A payload still in the legacy plaintext location is
     * migrated into protected storage and the legacy entry deleted.
     */
    fun loadSupabaseSession(backendUrl: String): String?

    /** Persists [payload] to protected storage and deletes any legacy copy. */
    fun saveSupabaseSession(backendUrl: String, payload: String)

    /** Deletes the session for [backendUrl] from protected and legacy storage. */
    fun clearSupabaseSession(backendUrl: String)

    /** Deletes every stored Supabase session, protected and legacy, all backends. */
    fun clearAllSupabaseSessions()

    /** True if a session payload exists in protected or legacy storage (no migration). */
    fun hasSupabaseSession(backendUrl: String): Boolean

    /**
     * True if a session payload for ANY backend exists (protected or
     * legacy). Sign-out/switch verification must use this, not the
     * current backend only: after a server switch the active backend
     * is the new one, so checking it alone lets an old-backend payload
     * survive verification and resurrect on switch-back (auth-final2 C3).
     */
    fun hasAnySupabaseSession(): Boolean
}
