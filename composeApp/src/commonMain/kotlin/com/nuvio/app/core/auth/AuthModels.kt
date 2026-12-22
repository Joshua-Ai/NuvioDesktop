package com.nuvio.app.core.auth

sealed interface AuthState {
    data object Loading : AuthState
    data object Unauthenticated : AuthState
    data class Authenticated(
        val userId: String,
        val email: String?,
        val isAnonymous: Boolean,
    ) : AuthState
}

/** Result of an email sign-up that did not throw. */
enum class SignUpOutcome {
    /** A session was issued; the user is signed in. */
    SignedIn,

    /** No session yet: the server requires email confirmation first. */
    ConfirmationPending,
}

val AuthState.isLoggedIn: Boolean
    get() = this is AuthState.Authenticated

val AuthState.userId: String?
    get() = (this as? AuthState.Authenticated)?.userId

val AuthState.isAnonymous: Boolean
    get() = (this as? AuthState.Authenticated)?.isAnonymous == true
