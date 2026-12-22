package com.nuvio.app.core.auth

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Classification that decides whether a failed Supabase call wipes the
 * local session (AuthRepository.signOutIfSessionInvalid /
 * validateRemoteSession). The safety property under test: only definitive
 * invalid-session / deleted-account signals classify as invalid — a
 * transient or unrelated failure must never trigger a wipe.
 */
class AuthSessionErrorsTest {

    @Test
    fun jwtExpiredIsDetectedThroughTheCauseChainAndCase() {
        assertTrue(RuntimeException("JWT expired").isJwtExpiredError())
        assertTrue(
            RuntimeException("request failed", IllegalStateException("jwt expired at 123"))
                .isJwtExpiredError(),
        )
        assertFalse(RuntimeException("jwt malformed").isJwtExpiredError())
        assertFalse(RuntimeException("network timeout").isJwtExpiredError())
    }

    @Test
    fun invalidSessionMarkersClassifyAsInvalid() {
        listOf(
            "Session not found",
            "session_not_found",
            "Invalid session",
            "invalid token",
            "Invalid JWT",
            "User not found",
            "user does not exist",
        ).forEach { message ->
            assertTrue(RuntimeException(message).isInvalidSessionError(), message)
        }
        // Markers in a wrapped cause count too.
        assertTrue(
            RuntimeException("sync failed", RuntimeException("session not found"))
                .isInvalidSessionError(),
        )
    }

    @Test
    fun transientAndUnrelatedFailuresDoNotClassifyAsInvalidSession() {
        listOf(
            "network timeout",
            "connection reset",
            "500 Internal Server Error",
            "rate limit exceeded",
            // A bare 401 in a message, without a RestException carrying the
            // status code, is not by itself a definitive invalid session.
            "401 Unauthorized",
            "",
        ).forEach { message ->
            assertFalse(RuntimeException(message).isInvalidSessionError(), message)
            assertFalse(RuntimeException(message).isDeletedAccountError(), message)
        }
        assertFalse(RuntimeException().isInvalidSessionError())
    }

    @Test
    fun deletedAccountSignalsClassifyAsDeleted() {
        assertTrue(RuntimeException("User does not exist").isDeletedAccountError())
        assertTrue(RuntimeException("user was deleted").isDeletedAccountError())
        assertTrue(
            RuntimeException("insert failed: foreign key constraint on auth.users")
                .isDeletedAccountError(),
        )
        assertTrue(
            RuntimeException("foreign key violation for user_id").isDeletedAccountError(),
        )
        // Deleted-account is also an invalid session (validateRemoteSession path).
        assertTrue(RuntimeException("user was deleted").isInvalidSessionError())
        // A foreign-key error unrelated to the auth user is not.
        assertFalse(
            RuntimeException("foreign key violation on profile_id").isDeletedAccountError(),
        )
    }

    @Test
    fun bareUnauthorizedIsNotADefinitiveInvalidSession() {
        // swarm3 C1: a bare 401 (clock skew, proxy, key rotation, custom
        // server misconfig) must go through refresh-first, never straight
        // to a local wipe. Only explicit markers classify as invalid.
        assertFalse(invalidSessionSignal("401 Unauthorized"))
        assertFalse(invalidSessionSignal("unauthorized"))
        assertFalse(invalidSessionSignal(""))
        assertTrue(invalidSessionSignal("401 session not found"))
        assertTrue(invalidSessionSignal("user was deleted"))
    }

    @Test
    fun refreshRejectionRequiresAnHttpStatusFromRestException() {
        // Without a RestException status code there is no definitive
        // rejection, even if the message mentions a refresh token: a
        // network-layer failure must not be read as "session revoked".
        assertFalse(RuntimeException("invalid refresh token").isInvalidRefreshError())
        assertFalse(RuntimeException("invalid_grant").isInvalidRefreshError())
        assertFalse(RuntimeException("network timeout").isInvalidRefreshError())
    }

    @Test
    fun findCauseWalksTheChainAndReturnsNullWhenAbsent() {
        val target = IllegalArgumentException("boom")
        val wrapped = RuntimeException("outer", IllegalStateException("mid", target))
        assertSame(target, wrapped.findCause<IllegalArgumentException>())
        assertSame(wrapped, wrapped.findCause<RuntimeException>())
        assertNull(wrapped.findCause<NoSuchElementException>())
    }
}
