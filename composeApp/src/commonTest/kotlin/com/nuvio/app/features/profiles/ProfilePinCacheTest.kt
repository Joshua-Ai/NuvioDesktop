package com.nuvio.app.features.profiles

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull

class ProfilePinCacheTest {

    @Test
    fun `offline lockout backs off exponentially to a cap`() {
        assertEquals(0L, profilePinLockSeconds(0))
        assertEquals(0L, profilePinLockSeconds(2))
        assertEquals(30L, profilePinLockSeconds(3))
        assertEquals(60L, profilePinLockSeconds(4))
        assertEquals(480L, profilePinLockSeconds(7))
        assertEquals(900L, profilePinLockSeconds(8))
        assertEquals(900L, profilePinLockSeconds(100))
    }

    @Test
    fun `digest comparison requires exact match`() {
        assertTrue(profilePinDigestsEqual("abc123", "abc123"))
        assertFalse(profilePinDigestsEqual("abc123", "abc124"))
        assertFalse(profilePinDigestsEqual("abc123", "abc12"))
    }

    @Test
    fun `salt is 16 random bytes hex encoded`() {
        val first = generateProfilePinSalt()
        val second = generateProfilePinSalt()
        assertEquals(32, first.length)
        assertTrue(first.all { it in '0'..'9' || it in 'a'..'f' })
        assertFalse(first == second)
    }

    @Test
    fun `pin rpc rejection payload is parsed, success payloads are not rejections`() {
        // Void/empty and unlocked=true payloads mean the RPC succeeded.
        assertNull(parsePinRpcRejection(""))
        assertNull(parsePinRpcRejection("null"))
        assertNull(parsePinRpcRejection("""{"unlocked":true}"""))
        assertNull(parsePinRpcRejection("""[{"unlocked":true,"retry_after_seconds":0}]"""))
        // Payload-reported rejection must not be read as success.
        assertEquals(false, parsePinRpcRejection("false")?.unlocked)
        val rejected = parsePinRpcRejection(
            """{"unlocked":false,"retry_after_seconds":30,"message":"locked"}""",
        )
        assertEquals(false, rejected?.unlocked)
        assertEquals(30, rejected?.retryAfterSeconds)
        assertEquals("locked", rejected?.message)
        assertEquals(
            false,
            parsePinRpcRejection("""[{"unlocked":false}]""")?.unlocked,
        )
        // Unparseable payload mentioning unlocked fails closed.
        assertEquals(false, parsePinRpcRejection("""{"unlocked":}""")?.unlocked)
    }

    @Test
    fun `edit verification expires after the ttl`() {
        val verifiedAt = 1_000_000L
        assertFalse(isPinEditVerificationFresh(null, verifiedAt))
        assertTrue(isPinEditVerificationFresh(verifiedAt, verifiedAt))
        assertTrue(
            isPinEditVerificationFresh(
                verifiedAt,
                verifiedAt + PIN_EDIT_VERIFICATION_TTL_MS,
            ),
        )
        assertFalse(
            isPinEditVerificationFresh(
                verifiedAt,
                verifiedAt + PIN_EDIT_VERIFICATION_TTL_MS + 1,
            ),
        )
        // Clock skew backwards does not count as fresh.
        assertFalse(isPinEditVerificationFresh(verifiedAt, verifiedAt - 1))
    }
}
