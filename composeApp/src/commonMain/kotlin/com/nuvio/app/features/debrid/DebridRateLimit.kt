package com.nuvio.app.features.debrid

import com.nuvio.app.features.streams.epochMs
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Per-provider, per-key 429 cooldown for debrid API calls (debrid-final2 N2).
 * Without it an availability 429 read as UNKNOWN and the next addon group
 * retried immediately, and a resolve 429 made autoplay fallback hammer the
 * next candidate against the same rate limit. While cooling down, callers
 * get a synthetic 429 without a network request, so those paths settle at
 * once instead of spending more of the provider's budget. Retry-After is
 * honoured, capped so a bogus huge value cannot block the provider for the
 * process lifetime; the key itself is never stored, only its fingerprint.
 */
internal object DebridRateLimit {
    private val guard = SynchronizedObject()
    private val cooldownUntilMs = mutableMapOf<String, Long>()

    fun isCoolingDown(providerId: String, apiKey: String, nowMs: Long = epochMs()): Boolean =
        synchronized(guard) {
            val until = cooldownUntilMs[key(providerId, apiKey)] ?: return@synchronized false
            if (nowMs >= until) {
                cooldownUntilMs.remove(key(providerId, apiKey))
                false
            } else {
                true
            }
        }

    fun recordRateLimited(
        providerId: String,
        apiKey: String,
        retryAfterHeader: String?,
        nowMs: Long = epochMs(),
    ) {
        val waitMs = retryAfterMs(retryAfterHeader) ?: DEFAULT_COOLDOWN_MS
        synchronized(guard) {
            val k = key(providerId, apiKey)
            val until = nowMs + waitMs
            if (until > (cooldownUntilMs[k] ?: Long.MIN_VALUE)) {
                cooldownUntilMs[k] = until
            }
            // Keys are few (one per provider in practice); drop expired
            // entries so rotated keys cannot accumulate.
            cooldownUntilMs.entries.removeAll { nowMs >= it.value && it.key != k }
        }
    }

    /** Test hook / account wipe hygiene. */
    fun clear() {
        synchronized(guard) { cooldownUntilMs.clear() }
    }

    private fun key(providerId: String, apiKey: String): String =
        "$providerId:${apiKey.trim().stableFingerprint()}"
}

/** Retry-After in delta-seconds, capped; null when absent/unparsable (HTTP-date form included). */
internal fun retryAfterMs(value: String?): Long? {
    val seconds = value?.trim()?.toLongOrNull() ?: return null
    if (seconds <= 0L) return null
    // Cap before multiplying: seconds * 1000 on a hostile value overflows.
    return seconds.coerceAtMost(MAX_COOLDOWN_MS / 1_000L) * 1_000L
}

internal const val DEBRID_RATE_LIMITED_STATUS = 429
private const val DEFAULT_COOLDOWN_MS = 60 * 1_000L
private const val MAX_COOLDOWN_MS = 15 * 60 * 1_000L
