package com.nuvio.app.core.auth

import io.github.jan.supabase.auth.SessionManager
import io.github.jan.supabase.auth.user.UserSession
import kotlinx.serialization.json.Json

/**
 * Supabase [SessionManager] backed by [AuthStorage] instead of auth-kt's
 * default `SettingsSessionManager`, which persisted the session (including
 * the refresh token) in plaintext platform-default settings — on desktop the
 * Windows registry / `~/.java/.userPrefs`, outside the app-data dir, so
 * neither sign-out wipe nor uninstall removed it (swarm3 C1). On desktop the
 * payload now lives in the encrypted `nuvio_auth` secure store under the
 * app-data dir, so the account wipe destroys it with everything else.
 *
 * While [KEY_SIGN_OUT_PENDING] is set, loads return null and saves are
 * dropped (and any stored copy deleted): a sign-out that failed or was
 * interrupted mid-cleanup must not let an in-flight token refresh re-persist
 * the session and resurrect the account on next launch (swarm3 C2).
 */
internal class ProtectedSupabaseSessionManager(
    private val backendUrl: String,
) : SessionManager {

    override suspend fun saveSession(session: UserSession) {
        if (AuthStorage.loadFlag(KEY_SIGN_OUT_PENDING)) {
            AuthStorage.clearSupabaseSession(backendUrl)
            return
        }
        AuthStorage.saveSupabaseSession(
            backendUrl,
            sessionJson.encodeToString(UserSession.serializer(), session),
        )
    }

    override suspend fun loadSession(): UserSession? {
        if (AuthStorage.loadFlag(KEY_SIGN_OUT_PENDING)) {
            AuthStorage.clearSupabaseSession(backendUrl)
            return null
        }
        val payload = AuthStorage.loadSupabaseSession(backendUrl) ?: return null
        return runCatching {
            sessionJson.decodeFromString(UserSession.serializer(), payload)
        }.getOrElse {
            // Unreadable payload (corrupt, or a legacy format we cannot parse):
            // delete it rather than leaving token material on disk.
            AuthStorage.clearSupabaseSession(backendUrl)
            null
        }
    }

    override suspend fun deleteSession() {
        AuthStorage.clearSupabaseSession(backendUrl)
    }

    private companion object {
        val sessionJson = Json { ignoreUnknownKeys = true }
    }
}
