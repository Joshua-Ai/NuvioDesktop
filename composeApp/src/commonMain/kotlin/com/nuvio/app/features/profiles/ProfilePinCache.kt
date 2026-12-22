package com.nuvio.app.features.profiles

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

@Serializable
internal data class CachedProfilePinPayload(
    val salt: String,
    val digest: String,
    val profileUpdatedAt: String = "",
    // Offline attempt limiting: persisted with the digest so restarting
    // the app does not reset the backoff. Defaults keep payloads written
    // by older builds decodable.
    val failedAttempts: Int = 0,
    val lockedUntilEpochMs: Long = 0L,
)

internal fun generateProfilePinSalt(): String =
    ProfilePinCrypto.secureRandomHex(16)

internal fun hashProfilePin(profileIndex: Int, salt: String, pin: String): String =
    ProfilePinCrypto.sha256Hex("profile:$profileIndex:$salt:$pin")

/**
 * Lockout after [failedAttempts] consecutive failed offline attempts:
 * the first two are free (typos), then 30s doubling to a 15-minute cap.
 * A 4-digit PIN has only 10,000 combinations, so without this the
 * offline check could be brute-forced at UI speed.
 */
internal fun profilePinLockSeconds(failedAttempts: Int): Long {
    if (failedAttempts < 3) return 0L
    val doublings = (failedAttempts - 3).coerceAtMost(5)
    return (30L shl doublings).coerceAtMost(15L * 60L)
}

/** Constant-time comparison for PIN digests. */
internal fun profilePinDigestsEqual(a: String, b: String): Boolean {
    if (a.length != b.length) return false
    var diff = 0
    for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
    return diff == 0
}

/**
 * How long a verified PIN authorizes editing/deleting its profile.
 * Entering (switching into) a profile keeps the session verification,
 * but destructive actions re-prompt after this window — and switching
 * away from the profile clears the verification entirely — so a PIN
 * verified at startup does not leave edit/delete unlocked for the life
 * of the process on a shared PC.
 */
internal const val PIN_EDIT_VERIFICATION_TTL_MS: Long = 15L * 60L * 1_000L

internal fun isPinEditVerificationFresh(verifiedAtEpochMs: Long?, nowEpochMs: Long): Boolean =
    verifiedAtEpochMs != null &&
        nowEpochMs - verifiedAtEpochMs in 0..PIN_EDIT_VERIFICATION_TTL_MS

private val pinRpcJson = Json { ignoreUnknownKeys = true }

/**
 * PIN RPCs may report rejection (wrong current PIN, lockout) as a
 * [PinVerifyResult] payload — the convention `verify_profile_pin` uses —
 * instead of a PostgREST error, while a void/empty payload means success.
 * Returns the reported rejection, or null when the payload does not
 * report one. A payload that mentions `unlocked` but cannot be parsed
 * fails closed as a rejection rather than being read as success.
 */
internal fun parsePinRpcRejection(data: String): PinVerifyResult? {
    val payload = data.trim()
    return when {
        payload == "false" -> PinVerifyResult(unlocked = false)
        payload.contains("\"unlocked\"") -> {
            val reported = runCatching {
                if (payload.startsWith("[")) {
                    pinRpcJson.decodeFromString<List<PinVerifyResult>>(payload).firstOrNull()
                } else {
                    pinRpcJson.decodeFromString<PinVerifyResult>(payload)
                }
            }.getOrNull()
            when {
                reported == null -> PinVerifyResult(unlocked = false)
                reported.unlocked -> null
                else -> reported
            }
        }
        else -> null
    }
}
