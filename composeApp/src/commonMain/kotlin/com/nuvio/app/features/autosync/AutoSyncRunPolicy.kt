package com.nuvio.app.features.autosync

internal enum class AutoSyncCandidateScope {
    STARTUP_SEARCH,
    SELECTED_ONLY,

    /**
     * A selection restored from an earlier episode: check it first and keep it if it fits;
     * only when it does not, search the other same-language subtitles like a startup run.
     */
    SELECTED_THEN_SEARCH,
}

/** Whether a failed check of the selected subtitle should be followed by a full search. */
internal fun AutoSyncCandidateScope.searchAfterSelectedFailed(
    outcome: AutoSyncAnalysisOutcome?,
): Boolean =
    this == AutoSyncCandidateScope.SELECTED_THEN_SEARCH &&
        // Nothing in the video to compare with: other subtitles cannot fit either.
        outcome != AutoSyncAnalysisOutcome.NO_SUBTITLE_TRACKS &&
        outcome != AutoSyncAnalysisOutcome.NO_USABLE_REFERENCE

internal fun decideAutoSyncStart(enabled: Boolean): AutoSyncStartAction =
    if (enabled) AutoSyncStartAction.RUN else AutoSyncStartAction.ATTACH_ORIGINAL

internal enum class AutoSyncStartAction {
    RUN,
    ATTACH_ORIGINAL,
}

internal fun AutoSyncCandidateScope.alternativeCandidates(
    candidates: List<AutoSyncSubtitleCandidate>,
): List<AutoSyncSubtitleCandidate> =
    if (this == AutoSyncCandidateScope.STARTUP_SEARCH) candidates else emptyList()

internal val AutoSyncCandidateScope.usesAlternativeProvider: Boolean
    get() = this == AutoSyncCandidateScope.STARTUP_SEARCH

internal fun shouldRestoreOriginalSubtitle(
    activeSidecarSubtitleKey: String?,
): Boolean = activeSidecarSubtitleKey == null

/**
 * Resource budget for one AutoSync run, resolved once at run start.
 *
 * AutoSync fires seconds after playback starts, range-reads the playing
 * stream's embedded index, downloads alternative subtitles and matches cues
 * on Dispatchers.Default — on a 2-core machine the old defaults (aggressive
 * search, 6 parallel downloads, 2 matching threads) could occupy both cores
 * through the whole buffering window. The original subtitle is already on
 * screen, so leaning on it later / slower is invisible:
 * - performance mode: passive search even if the user enabled aggressive,
 *   2 downloads, 1 parse, 1 matching thread, and the run is staggered out
 *   of the first [STARTUP_DELAY_PERFORMANCE_MS] of playback;
 * - normal mode: the user's aggressive choice, full fan-out, but still
 *   staggered past the first [STARTUP_DELAY_MS] so it does not pile onto
 *   subtitle fetch / skip segments / first progress write.
 *
 * Both modes are hard-capped (candidate pool incl. the selected subtitle,
 * pair-search deadline after which the best-so-far match applies, and the
 * container-index range-fetch budget): addon subtitle lists can run to
 * hundreds, and an uncapped search downloads/parses/matches all of them
 * during playback. Performance mode halves every cap.
 */
internal data class AutoSyncWorkBudget(
    val aggressiveMode: Boolean,
    val maxParallelDownloads: Int,
    val maxParallelParses: Int,
    val maxParallelMatches: Int,
    val cpuParallelism: Int,
    val maxCandidates: Int,
    val searchDeadlineMs: Long,
    val containerMaxBytes: Long,
    val containerMaxRequests: Int,
    val containerTailProbeBytes: Int,
    val containerTimeoutMs: Long,
) {
    companion object {
        const val STARTUP_DELAY_MS = 8_000L
        const val STARTUP_DELAY_PERFORMANCE_MS = 45_000L

        fun resolve(performanceMode: Boolean, aggressiveMode: Boolean): AutoSyncWorkBudget =
            if (performanceMode) {
                AutoSyncWorkBudget(
                    aggressiveMode = false,
                    maxParallelDownloads = 2,
                    maxParallelParses = 1,
                    maxParallelMatches = 1,
                    cpuParallelism = 1,
                    maxCandidates = 6,
                    searchDeadlineMs = 30_000L,
                    containerMaxBytes = 12L * 1024L * 1024L,
                    containerMaxRequests = 8,
                    containerTailProbeBytes = 1 * 1024 * 1024,
                    containerTimeoutMs = 5_000L,
                )
            } else {
                AutoSyncWorkBudget(
                    aggressiveMode = aggressiveMode,
                    maxParallelDownloads = 6,
                    maxParallelParses = 2,
                    maxParallelMatches = 2,
                    cpuParallelism = 2,
                    maxCandidates = 12,
                    searchDeadlineMs = 60_000L,
                    containerMaxBytes = 24L * 1024L * 1024L,
                    containerMaxRequests = 16,
                    containerTailProbeBytes = 4 * 1024 * 1024,
                    containerTimeoutMs = 7_000L,
                )
            }
    }
}
