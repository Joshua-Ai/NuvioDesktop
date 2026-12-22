package com.nuvio.app.core.auth

import co.touchlab.kermit.Logger
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.storage.LocalAccountDataCleaner
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.exception.AuthRestException
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.functions.functions
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

object AuthRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("AuthRepository")

    private val _state = MutableStateFlow<AuthState>(AuthState.Loading)
    val state: StateFlow<AuthState> = _state.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Non-error user feedback (confirmation/reset email sent, signed out). */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    private var initialized = false
    private var sessionStatusJob: Job? = null
    private var validatedRemoteUserId: String? = null
    private var refreshFailureJob: Job? = null

    /**
     * Set by a just-completed sign-in/sign-up/device-link: the session was
     * issued seconds ago, so startup-style remote validation (and its wipe
     * risk on a transient 401) is skipped once for it (swarm3 C1).
     */
    private var trustNextSessionWithoutValidation = false
    private val refreshMutex = Mutex()

    internal fun trustFreshSession() {
        trustNextSessionWithoutValidation = true
    }

    /** Clears a [trustFreshSession] whose sign-in then failed/was cancelled,
     *  so a later unrelated session is not validated-skipped (auth-final2 C2). */
    internal fun clearTrustFreshSession() {
        trustNextSessionWithoutValidation = false
    }

    fun initialize() {
        if (initialized) return
        initialized = true

        val savedAnonId = AuthStorage.loadAnonymousUserId()
        if (savedAnonId != null && !AuthStorage.loadFlag(KEY_SIGN_OUT_PENDING)) {
            _state.value = AuthState.Authenticated(
                userId = savedAnonId,
                email = null,
                isAnonymous = true,
            )
        }

        sessionStatusJob = scope.launch {
            // A sign-out/delete that failed or was interrupted after setting
            // the pending flag must be completed before any stored session
            // is honoured, or the account silently resurrects (swarm3 C2).
            if (AuthStorage.loadFlag(KEY_SIGN_OUT_PENDING)) {
                completePendingSignOut()
            }
            if (AuthStorage.loadFlag(KEY_SIGNED_OUT_NOTICE)) {
                _error.value = getString(Res.string.auth_notice_signed_out)
            }
            SupabaseProvider.client.auth.sessionStatus.collect { status ->
                if (AuthStorage.loadFlag(KEY_SIGN_OUT_PENDING)) return@collect
                when (status) {
                    is SessionStatus.Authenticated -> {
                        val user = status.session.user
                        val userId = user?.id.orEmpty()
                        if (userId.isBlank()) {
                            // A session without a user id is not an account;
                            // never publish Authenticated("") (swarm3 C6).
                            log.w { "Ignoring authenticated session with blank user id" }
                            if (AuthStorage.loadAnonymousUserId() == null) {
                                _state.value = AuthState.Unauthenticated
                            }
                            return@collect
                        }
                        if (!validateRemoteSession(userId)) return@collect
                        // A real session supersedes anonymous browsing;
                        // otherwise the anon gate would swallow it (S2).
                        runCatching { AuthStorage.clearAnonymousUserId() }
                        AuthStorage.saveFlag(KEY_HAD_ACCOUNT_SESSION, true)
                        AuthStorage.saveFlag(KEY_SIGNED_OUT_NOTICE, false)
                        _state.value = AuthState.Authenticated(
                            userId = userId,
                            email = user?.email,
                            isAnonymous = false,
                        )
                    }
                    is SessionStatus.NotAuthenticated -> {
                        if (AuthStorage.loadAnonymousUserId() != null) {
                            // Anonymous browsing has no Supabase session by
                            // design; this status says nothing about it.
                        } else if (AuthStorage.loadFlag(KEY_HAD_ACCOUNT_SESSION)) {
                            resetAfterLostSession()
                        } else {
                            _state.value = AuthState.Unauthenticated
                        }
                    }
                    is SessionStatus.Initializing -> {
                        if (AuthStorage.loadAnonymousUserId() == null) {
                            _state.value = AuthState.Loading
                        }
                    }
                    is SessionStatus.RefreshFailure -> {
                        // Network/server refresh failures are transient and
                        // must not wipe anything, but the cached session can
                        // no longer be assumed valid: force revalidation on
                        // the next authenticated status (swarm3 C6).
                        log.w { "Supabase session refresh failed: ${status.cause}" }
                        validatedRemoteUserId = null
                        // Revalidate actively: waiting for the next
                        // Authenticated emission may wait forever on a
                        // dead token (auth-final2 C11). Guarded so a
                        // refresh that itself fails cannot loop.
                        if (refreshFailureJob?.isActive != true) {
                            refreshFailureJob = scope.launch {
                                if (refreshRejected()) {
                                    clearLocalSessionAfterRemoteInvalidation()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun validateRemoteSession(userId: String): Boolean {
        if (userId.isBlank()) return false
        if (validatedRemoteUserId == userId) return true
        if (trustNextSessionWithoutValidation) {
            trustNextSessionWithoutValidation = false
            validatedRemoteUserId = userId
            return true
        }

        return runCatching {
            SupabaseProvider.client.auth.retrieveUserForCurrentSession(false)
            validatedRemoteUserId = userId
            true
        }.getOrElse { e ->
            // Bare 401 / expired JWT: refresh first. Wipe only when the
            // refresh is definitively rejected or the error explicitly
            // says the session/account is gone (swarm3 C1).
            val invalid = when {
                e.isJwtExpiredError() || e.isUnauthorizedError() -> refreshRejected()
                else -> e.isInvalidSessionError()
            }
            if (invalid) {
                log.w(e) { "Stored Supabase session no longer belongs to an active account; clearing local auth" }
                clearLocalSessionAfterRemoteInvalidation()
                false
            } else {
                log.w(e) { "Unable to validate stored Supabase session; keeping cached auth state" }
                true
            }
        }
    }

    /**
     * True once no session payload for any backend remains in protected
     * or legacy storage. Checking only the active backend is wrong
     * after a server switch (active = new backend) and after sign-out
     * from a custom server (auth-final2 C3).
     */
    private fun storedSessionGone(): Boolean =
        !AuthStorage.hasAnySupabaseSession()

    /**
     * Finishes a sign-out/delete that set [KEY_SIGN_OUT_PENDING] but did not
     * confirm local session destruction. The pending flag is cleared only
     * once the stored session is verified gone; while it remains set the
     * session manager refuses to load/persist and the collector above
     * ignores authenticated statuses.
     */
    private suspend fun completePendingSignOut() {
        log.w { "Completing an interrupted sign-out before honouring any stored session" }
        runCatching { SupabaseProvider.client.auth.clearSession() }
            .onFailure { error -> log.w(error) { "Failed to clear Supabase session while completing sign-out" } }
        runCatching { AuthStorage.clearAllSupabaseSessions() }
            .onFailure { error -> log.w(error) { "Failed to delete stored Supabase session while completing sign-out" } }
        runCatching { AuthStorage.clearAnonymousUserId() }
        validatedRemoteUserId = null
        runCatching { LocalAccountDataCleaner.wipe() }
            .onFailure { error -> log.e(error) { "Local account cleanup failed while completing sign-out" } }
        _state.value = AuthState.Unauthenticated
        if (storedSessionGone()) {
            AuthStorage.saveFlag(KEY_SIGN_OUT_PENDING, false)
            AuthStorage.saveFlag(KEY_HAD_ACCOUNT_SESSION, false)
        } else {
            // Re-assert after the wipe, which may have deleted the flag
            // itself while failing to delete the session payload.
            AuthStorage.saveFlag(KEY_SIGN_OUT_PENDING, true)
            log.e { "Stored Supabase session could not be deleted; keeping sign-out pending" }
        }
        _error.value = runCatching { getString(Res.string.auth_notice_signed_out) }.getOrNull()
    }

    /**
     * A fresh sign-in supersedes a pending sign-out: destroy the old stored
     * session first, then clear the flag so the new session can persist.
     * Returns false when a previous session payload could not be deleted:
     * the pending flag then stays set (so the old session can never be
     * honoured) and the caller must not start a new sign-in (S4).
     */
    private fun clearPendingSignOutBeforeSignIn(): Boolean {
        if (!AuthStorage.loadFlag(KEY_SIGN_OUT_PENDING)) return true
        runCatching { AuthStorage.clearAllSupabaseSessions() }
            .onFailure { error -> log.w(error) { "Failed to delete previous session before sign-in" } }
        if (!runCatching { storedSessionGone() }.getOrDefault(false)) {
            log.e { "Previous session could not be deleted; keeping sign-out pending" }
            return false
        }
        AuthStorage.saveFlag(KEY_SIGN_OUT_PENDING, false)
        AuthStorage.saveFlag(KEY_HAD_ACCOUNT_SESSION, false)
        return true
    }

    @OptIn(ExperimentalUuidApi::class)
    fun signInAnonymously() {
        _error.value = null
        _notice.value = null
        if (!clearPendingSignOutBeforeSignIn()) return
        // A stored real session must not coexist with anonymous
        // browsing: it would resurrect next launch and clear the anon
        // identity (auth-final2 C11). Destroy it first; if it cannot
        // be destroyed, keep sign-out pending (so it is never honoured)
        // and refuse anonymous entry rather than layering over it.
        if (runCatching { AuthStorage.hasAnySupabaseSession() }.getOrDefault(true)) {
            runCatching { AuthStorage.clearAllSupabaseSessions() }
            if (runCatching { AuthStorage.hasAnySupabaseSession() }.getOrDefault(true)) {
                log.e { "Stored session could not be deleted; refusing anonymous sign-in" }
                runCatching { AuthStorage.saveFlag(KEY_SIGN_OUT_PENDING, true) }
                return
            }
            AuthStorage.saveFlag(KEY_HAD_ACCOUNT_SESSION, false)
        }
        val userId = Uuid.random().toString()
        AuthStorage.saveAnonymousUserId(userId)
        _state.value = AuthState.Authenticated(
            userId = userId,
            email = null,
            isAnonymous = true,
        )
    }

    suspend fun signUpWithEmail(email: String, password: String): Result<SignUpOutcome> = runCatching {
        _error.value = null
        _notice.value = null
        check(clearPendingSignOutBeforeSignIn()) { "Previous session could not be cleared" }
        trustNextSessionWithoutValidation = true
        SupabaseProvider.client.auth.signUpWith(Email) {
            this.email = email.trim()
            this.password = password
        }
        if (SupabaseProvider.client.auth.currentSessionOrNull() == null) {
            // Email confirmation is required: no session was issued, so
            // this must not look like a silent no-op (swarm3 C2).
            trustNextSessionWithoutValidation = false
            _notice.value = getString(Res.string.auth_sign_up_confirmation_pending)
            SignUpOutcome.ConfirmationPending
        } else {
            SignUpOutcome.SignedIn
        }
    }.onFailure { e ->
        trustNextSessionWithoutValidation = false
        if (e is CancellationException) throw e
        log.e(e) { "Email sign-up failed" }
        _error.value = e.safeAuthErrorDescription()
            ?: getString(Res.string.auth_sign_up_failed)
    }

    suspend fun signInWithEmail(email: String, password: String): Result<Unit> = runCatching {
        _error.value = null
        _notice.value = null
        check(clearPendingSignOutBeforeSignIn()) { "Previous session could not be cleared" }
        trustNextSessionWithoutValidation = true
        SupabaseProvider.client.auth.signInWith(Email) {
            this.email = email.trim()
            this.password = password
        }
    }.onFailure { e ->
        trustNextSessionWithoutValidation = false
        if (e is CancellationException) throw e
        log.e(e) { "Email sign-in failed" }
        _error.value = e.safeAuthErrorDescription()
            ?: getString(Res.string.auth_sign_in_failed)
    }

    /**
     * Sends a password-reset email. The notice is deliberately identical
     * whether or not the account exists, so it cannot be used to probe
     * registered addresses (swarm3 C2).
     */
    suspend fun requestPasswordReset(email: String): Result<Unit> = runCatching {
        _error.value = null
        _notice.value = null
        SupabaseProvider.client.auth.resetPasswordForEmail(email.trim())
        _notice.value = getString(Res.string.auth_password_reset_sent)
    }.onFailure { e ->
        if (e is CancellationException) throw e
        log.e(e) { "Password reset request failed" }
        _error.value = e.safeAuthErrorDescription()
            ?: getString(Res.string.auth_password_reset_failed)
    }

    suspend fun signOut(): Result<Unit> {
        _error.value = null
        _notice.value = null
        trustNextSessionWithoutValidation = false
        // Pending first: until local session destruction is verified, the
        // session manager refuses to load/persist and a restart completes
        // this sign-out instead of resurrecting the account (swarm3 C2).
        val pendingSet = runCatching { AuthStorage.saveFlag(KEY_SIGN_OUT_PENDING, true) }
        val anonymousRead = runCatching { AuthStorage.loadAnonymousUserId() }
        val wasAnonymous = anonymousRead.getOrNull() != null
        val anonymousClear = runCatching { AuthStorage.clearAnonymousUserId() }
        AuthStorage.saveFlag(KEY_SIGNED_OUT_NOTICE, false)
        validatedRemoteUserId = null
        val remoteSignOut = if (wasAnonymous) {
            Result.success(Unit)
        } else {
            runCatching { SupabaseProvider.client.auth.signOut() }
        }

        val fallbackSessionClear = if (remoteSignOut.isFailure) {
            runCatching { SupabaseProvider.client.auth.clearSession() }
                .onFailure { error -> log.w(error) { "Failed to clear Supabase session after sign-out failure" } }
        } else {
            Result.success(Unit)
        }
        // Mandatory local destruction, independent of the SDK: delete the
        // stored session (protected + legacy, every backend) directly.
        val storedSessionClear = runCatching { AuthStorage.clearAllSupabaseSessions() }
            .onFailure { error -> log.w(error) { "Failed to delete stored Supabase session on sign-out" } }
        val localCleanup = runCatching { LocalAccountDataCleaner.wipe() }
        _state.value = AuthState.Unauthenticated

        // Verify after the wipe (which itself deletes the auth store): only
        // then may the pending/had-session flags be cleared. If a payload
        // survived, re-assert pending so it can never be honoured again.
        val sessionStillStored = runCatching { !storedSessionGone() }.getOrDefault(true)
        if (sessionStillStored) {
            runCatching { AuthStorage.saveFlag(KEY_SIGN_OUT_PENDING, true) }
        } else {
            runCatching { AuthStorage.saveFlag(KEY_SIGN_OUT_PENDING, false) }
            runCatching { AuthStorage.saveFlag(KEY_HAD_ACCOUNT_SESSION, false) }
        }

        val failure = pendingSet.exceptionOrNull()
            ?: anonymousRead.exceptionOrNull()
            ?: anonymousClear.exceptionOrNull()
            ?: remoteSignOut.exceptionOrNull()
            ?: fallbackSessionClear.exceptionOrNull()
            ?: storedSessionClear.exceptionOrNull()
            ?: localCleanup.exceptionOrNull()
            ?: if (sessionStillStored) {
                IllegalStateException("Stored Supabase session could not be deleted on sign-out")
            } else {
                null
            }
        val cancellation = remoteSignOut.exceptionOrNull() as? CancellationException
            ?: fallbackSessionClear.exceptionOrNull() as? CancellationException
        if (cancellation != null) throw cancellation
        return if (failure == null) {
            Result.success(Unit)
        } else {
            log.e(failure) { "Sign-out did not complete cleanly; all local cleanup steps were attempted" }
            _error.value = failure.safeAuthErrorDescription() ?: runCatching {
                getString(Res.string.auth_sign_out_failed)
            }.getOrDefault("Sign out failed")
            Result.failure(failure)
        }
    }

    /**
     * Clears the session AND wipes local account data for a server switch:
     * library/tracker credentials from the previous server/account must
     * never sync into an account on the new server (swarm3 C4). Callers
     * must persist the new server configuration first (so a save failure
     * leaves the session intact) and persist it again afterwards, because
     * the wipe also deletes the stored server configuration.
     */
    suspend fun prepareForServerSwitch(): Result<Unit> {
        _error.value = null
        _notice.value = null
        trustNextSessionWithoutValidation = false
        // Same guarantee as sign-out: no stored session for any backend may
        // survive the switch and resurrect on switch-back (swarm3 C2).
        val pendingSet = runCatching { AuthStorage.saveFlag(KEY_SIGN_OUT_PENDING, true) }
        val anonymousClear = runCatching { AuthStorage.clearAnonymousUserId() }
        validatedRemoteUserId = null
        val sessionClear = runCatching { SupabaseProvider.client.auth.clearSession() }
        val storedSessionClear = runCatching { AuthStorage.clearAllSupabaseSessions() }
        val localCleanup = runCatching { LocalAccountDataCleaner.wipe() }
        _state.value = AuthState.Unauthenticated
        val sessionStillStored = runCatching { !storedSessionGone() }.getOrDefault(true)
        if (sessionStillStored) {
            // Re-assert after the wipe, which may have deleted the flag
            // itself while failing to delete the session payload.
            runCatching { AuthStorage.saveFlag(KEY_SIGN_OUT_PENDING, true) }
        } else {
            runCatching { AuthStorage.saveFlag(KEY_SIGN_OUT_PENDING, false) }
            runCatching { AuthStorage.saveFlag(KEY_HAD_ACCOUNT_SESSION, false) }
        }
        val failure = pendingSet.exceptionOrNull()
            ?: anonymousClear.exceptionOrNull()
            ?: sessionClear.exceptionOrNull()
            ?: storedSessionClear.exceptionOrNull()
            ?: localCleanup.exceptionOrNull()
            ?: if (sessionStillStored) {
                IllegalStateException("Stored Supabase session could not be deleted on server switch")
            } else {
                null
            }
        val cancellation = sessionClear.exceptionOrNull() as? CancellationException
        if (cancellation != null) throw cancellation
        return if (failure == null) Result.success(Unit) else Result.failure(failure)
    }

    fun reinitialize() {
        sessionStatusJob?.cancel()
        sessionStatusJob = null
        initialized = false
        validatedRemoteUserId = null
        trustNextSessionWithoutValidation = false
        _state.value = AuthState.Loading
        initialize()
    }

    suspend fun signOutIfSessionInvalid(error: Throwable, source: String): Boolean {
        // Bare 401 refreshes first here too; only a definitively rejected
        // refresh or a deleted account wipes local data (swarm3 C1).
        val invalid = if (error.isJwtExpiredError() || error.isUnauthorizedError()) {
            refreshRejected()
        } else {
            error.isDeletedAccountError()
        }
        if (!invalid) return false

        log.w(error) { "$source failed because the current Supabase account/session is no longer valid; clearing local auth" }
        clearLocalSessionAfterRemoteInvalidation()
        return true
    }

    private suspend fun refreshRejected(): Boolean = refreshMutex.withLock {
        try {
            SupabaseProvider.client.auth.refreshCurrentSession()
            false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.w(e) { "Supabase session refresh failed" }
            e.isInvalidRefreshError()
        }
    }

    private suspend fun clearLocalSessionAfterRemoteInvalidation() {
        runCatching { AuthStorage.saveFlag(KEY_SIGN_OUT_PENDING, true) }
        runCatching {
            SupabaseProvider.client.auth.clearSession()
        }.onFailure { e ->
            log.w(e) { "Failed to clear Supabase session after remote invalidation; continuing local reset" }
        }
        resetAfterLostSession()
    }

    private suspend fun resetAfterLostSession() {
        val notice = runCatching { getString(Res.string.auth_notice_signed_out) }.getOrNull()
        runCatching { AuthStorage.saveFlag(KEY_SIGN_OUT_PENDING, true) }
        AuthStorage.clearAnonymousUserId()
        runCatching { AuthStorage.clearAllSupabaseSessions() }
            .onFailure { error -> log.w(error) { "Failed to delete stored Supabase session after losing it" } }
        validatedRemoteUserId = null
        val localCleanup = runCatching { LocalAccountDataCleaner.wipe() }
        // Flags are (re)saved after the wipe, which deletes the auth store.
        // Pending clears only once the stored session is verified gone.
        val sessionStillStored = runCatching { !storedSessionGone() }.getOrDefault(true)
        AuthStorage.saveFlag(KEY_SIGN_OUT_PENDING, sessionStillStored)
        AuthStorage.saveFlag(KEY_HAD_ACCOUNT_SESSION, false)
        AuthStorage.saveFlag(KEY_SIGNED_OUT_NOTICE, true)
        _error.value = notice
        _state.value = AuthState.Unauthenticated
        localCleanup.onFailure { error ->
            log.e(error) { "Local account cleanup failed after losing the session" }
        }
    }

    suspend fun deleteAccount(): Result<Unit> {
        _error.value = null
        _notice.value = null
        trustNextSessionWithoutValidation = false
        val deletion = runCatching {
            SupabaseProvider.client.functions.invoke("delete-account")
        }
        deletion.exceptionOrNull()?.let { e ->
            if (e is CancellationException) throw e
            log.e(e) { "Account deletion failed" }
            _error.value = e.safeAuthErrorDescription() ?: runCatching {
                getString(Res.string.auth_account_deletion_failed)
            }.getOrDefault("Account deletion failed")
            return Result.failure(e)
        }

        // The account is gone server-side from here on: local session
        // destruction, wipe and state reset are mandatory even if the SDK
        // sign-out throws (swarm3 C2).
        val pendingSet = runCatching { AuthStorage.saveFlag(KEY_SIGN_OUT_PENDING, true) }
        val remoteSignOut = runCatching { SupabaseProvider.client.auth.signOut() }
        val fallbackSessionClear = if (remoteSignOut.isFailure) {
            runCatching { SupabaseProvider.client.auth.clearSession() }
                .onFailure { error -> log.w(error) { "Failed to clear Supabase session after account deletion" } }
        } else {
            Result.success(Unit)
        }
        val anonymousClear = runCatching { AuthStorage.clearAnonymousUserId() }
        val storedSessionClear = runCatching { AuthStorage.clearAllSupabaseSessions() }
        validatedRemoteUserId = null
        val localCleanup = runCatching { LocalAccountDataCleaner.wipe() }
        _state.value = AuthState.Unauthenticated

        val sessionStillStored = runCatching { !storedSessionGone() }.getOrDefault(true)
        if (sessionStillStored) {
            runCatching { AuthStorage.saveFlag(KEY_SIGN_OUT_PENDING, true) }
        } else {
            runCatching { AuthStorage.saveFlag(KEY_SIGN_OUT_PENDING, false) }
            runCatching { AuthStorage.saveFlag(KEY_HAD_ACCOUNT_SESSION, false) }
        }

        val failure = pendingSet.exceptionOrNull()
            ?: remoteSignOut.exceptionOrNull()
            ?: fallbackSessionClear.exceptionOrNull()
            ?: anonymousClear.exceptionOrNull()
            ?: storedSessionClear.exceptionOrNull()
            ?: localCleanup.exceptionOrNull()
            ?: if (sessionStillStored) {
                IllegalStateException("Stored Supabase session could not be deleted after account deletion")
            } else {
                null
            }
        val cancellation = remoteSignOut.exceptionOrNull() as? CancellationException
            ?: fallbackSessionClear.exceptionOrNull() as? CancellationException
        if (cancellation != null) throw cancellation
        return if (failure == null) {
            Result.success(Unit)
        } else {
            log.e(failure) { "Account deleted, but local cleanup did not complete cleanly" }
            _error.value = failure.safeAuthErrorDescription() ?: runCatching {
                getString(Res.string.auth_account_deletion_failed)
            }.getOrDefault("Account deletion failed")
            Result.failure(failure)
        }
    }

    fun clearError() {
        _error.value = null
        _notice.value = null
    }

    private fun Throwable.safeAuthErrorDescription(): String? =
        findCause<AuthRestException>()
            ?.errorDescription
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: findCause<RestException>()
                ?.description
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
}
