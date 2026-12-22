package com.nuvio.app.features.whatsnew

import com.nuvio.app.core.storage.AppFileCache
import com.nuvio.app.features.updater.AppUpdaterPlatform
import com.nuvio.app.features.updater.VersionUtils

/**
 * Show-once-per-version policy for the post-update What's New prompt.
 *
 * Pure decision, separated from storage so it is unit-testable:
 * - No record yet (fresh install): seed silently, never prompt — the
 *   user just installed this version, there is no "since" baseline.
 * - Record equals the running version: already shown (or seeded).
 * - Running version is newer than the record: prompt once; the caller
 *   records the running version when the prompt is dismissed.
 * - Running version is older (downgrade): never prompt, and keep the
 *   higher record so re-upgrading to an already-seen version does not
 *   prompt again.
 * - Unparseable running version (dev builds): never prompt, never seed,
 *   so a later real build is still evaluated against the last record.
 */
internal enum class WhatsNewPromptDecision {
    /** Show the prompt for the running version. */
    SHOW,

    /** Do not show; record the running version as seen. */
    SEED_SILENTLY,

    /** Do not show; leave the stored record untouched. */
    SKIP,
}

internal object WhatsNewPromptPolicy {
    fun decide(lastSeenVersion: String?, currentVersion: String): WhatsNewPromptDecision {
        val current = VersionUtils.parse(currentVersion)
            ?: return WhatsNewPromptDecision.SKIP
        val lastSeen = lastSeenVersion?.takeIf { it.isNotBlank() }
            ?: return WhatsNewPromptDecision.SEED_SILENTLY
        val seen = VersionUtils.parse(lastSeen)
            ?: return WhatsNewPromptDecision.SEED_SILENTLY
        return when {
            current > seen -> WhatsNewPromptDecision.SHOW
            current == seen -> WhatsNewPromptDecision.SKIP
            else -> WhatsNewPromptDecision.SKIP // downgrade: keep the higher record
        }
    }
}

/**
 * Persists the last version whose What's New prompt was shown/seeded.
 *
 * Stored device-wide (not per profile — the version is a property of
 * the install, not the account) in [AppFileCache], which is already
 * initialised on every platform; a dedicated expect/actual storage
 * would need a new `initialize(context)` call in Android's
 * MainActivity, outside this feature's files. Consequence: an account
 * wipe clears the cache, so the prompt may show once more after
 * signing back in on the same version — acceptable, and arguably
 * correct for a different account.
 */
internal object WhatsNewSeenStore {
    private const val SEEN_VERSION_PATH = "whatsnew/last_seen_version.txt"
    private const val MAX_SEEN_BYTES = 256L

    fun lastSeenVersion(): String? = runCatching {
        AppFileCache.read(SEEN_VERSION_PATH, MAX_SEEN_BYTES)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()

    fun markSeen(version: String = AppUpdaterPlatform.currentVersionName) {
        val normalized = VersionUtils.normalize(version)
        if (VersionUtils.parse(normalized) == null) return
        runCatching { AppFileCache.write(SEEN_VERSION_PATH, normalized) }
    }

    /** Decision for the running build, applying the silent seed if needed. */
    fun decisionForCurrentVersion(
        currentVersion: String = AppUpdaterPlatform.currentVersionName,
    ): WhatsNewPromptDecision {
        val decision = WhatsNewPromptPolicy.decide(lastSeenVersion(), currentVersion)
        if (decision == WhatsNewPromptDecision.SEED_SILENTLY) {
            markSeen(currentVersion)
        }
        return decision
    }
}
