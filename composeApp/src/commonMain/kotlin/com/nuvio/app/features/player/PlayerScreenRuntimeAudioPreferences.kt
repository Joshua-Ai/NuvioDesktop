package com.nuvio.app.features.player

import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

internal val PlayerScreenRuntime.contentLanguage: String?
    get() {
        val metadata = listOfNotNull(metaUiState.meta, playerMeta).filter {
            it.id == parentMetaId && it.type == parentMetaType
        }
        return metadata.firstNotNullOfOrNull { normalizeLanguageCode(it.language) }
            ?: normalizeLanguageCode(args.contentLanguage)
            ?: metadata.firstNotNullOfOrNull { countryToLanguageCode(it.country) }
    }

internal val PlayerScreenRuntime.preferredAudioLanguageTargets: List<String>
    get() = resolvePreferredAudioLanguageTargets(
        preferredAudioLanguage = playerSettingsUiState.preferredAudioLanguage,
        secondaryPreferredAudioLanguage = playerSettingsUiState.secondaryPreferredAudioLanguage,
        deviceLanguages = DeviceLanguagePreferences.preferredLanguageCodes(),
        contentOriginalLanguage = contentLanguage,
    )

internal data class AppliedAudioPreferences(
    val controller: PlayerEngineController,
    val languages: List<String>,
    val tracks: List<AudioTrack>,
)

internal fun PlayerScreenRuntime.applyPreferredAudioTrack(targets: List<String>) {
    if (isUserExplicitAudioSelection) return
    val controller = playerController ?: return
    val preferences = AppliedAudioPreferences(
        controller = controller,
        languages = targets,
        tracks = audioTracks.map { it.copy(isSelected = false) },
    )
    if (appliedAudioPreferences != preferences) {
        controller.applyAudioLanguagePreferences(targets)
        appliedAudioPreferences = preferences
        preferredAudioSelectionApplied = false
    } else {
        preferredAudioSelectionApplied = true
    }
}

internal fun PlayerScreenRuntime.restorePersistedAudioPreference(preference: PersistedPlayerTrackPreference) {
    if (audioTracks.isEmpty()) return
    val restoredIndex = findPersistedAudioTrackIndex(audioTracks, preference)
    if (restoredIndex < 0) return
    playerController?.selectAudioTrack(restoredIndex)
    selectedAudioIndex = restoredIndex
    isUserExplicitAudioSelection = true
    preferredAudioSelectionApplied = true
}

/**
 * Rate-limits the snapshot-driven track-list poll.
 *
 * The engine publishes a playback snapshot every 250 ms, and polling the
 * track lists on each one re-serializes and re-parses both lists four times
 * per second for the whole film (on desktop: native JSON rebuild + JNI +
 * decode, partly on the main thread), even though track lists only change on
 * file load, track selection, or a late-appearing track. Steady-state polls
 * therefore run at most every STEADY_STATE_INTERVAL_MS; [urgent] polls
 * (initial selection still pending, first track scan) and controller changes
 * go through immediately, and an open audio/subtitle modal polls at
 * MODAL_INTERVAL_MS so the visible list stays fresh. Explicit user actions
 * (opening a modal, selecting a track) call `refreshTracks()` directly and
 * are unaffected.
 */
internal class TrackListPollGate {
    private var lastPollMark: TimeSource.Monotonic.ValueTimeMark? = null
    private var lastPollController: PlayerEngineController? = null

    fun shouldPoll(
        controller: PlayerEngineController?,
        urgent: Boolean,
        modalOpen: Boolean,
        now: TimeSource.Monotonic.ValueTimeMark = TimeSource.Monotonic.markNow(),
    ): Boolean {
        val intervalMs = if (modalOpen) MODAL_INTERVAL_MS else STEADY_STATE_INTERVAL_MS
        val due = urgent ||
            controller !== lastPollController ||
            lastPollMark?.let { now - it >= intervalMs.milliseconds } != false
        if (due) {
            lastPollMark = now
            lastPollController = controller
        }
        return due
    }

    private companion object {
        // 5 s steady-state: track lists change on load/selection (urgent and
        // modal paths below stay fast), and each poll costs native JSON
        // builds + decode on the main thread until the bridge caches by raw
        // JSON. A late-appearing track is picked up within 5 s, or at once
        // when a track modal opens.
        const val STEADY_STATE_INTERVAL_MS = 5_000L
        const val MODAL_INTERVAL_MS = 500L
    }
}

internal fun PlayerScreenRuntime.refreshAudioTracksIfChanged() {
    if (playbackSnapshot.isLoading) return
    val controller = playerController ?: return
    if (!preferredAudioSelectionApplied) {
        refreshTracks()
        return
    }
    val tracks = controller.getAudioTracks()
    val subTracks = controller.getSubtitleTracks()
    // Unchanged lists are the steady state for a whole film. Identity hits
    // when the engine caches by raw native JSON; the equality fallback (a
    // handful of tracks) covers engines that decode fresh lists per fetch.
    // Either way this returns without building structure-key strings or
    // touching state, so no recomposition or builder rebuild follows.
    if (tracks === audioTracks && subTracks === subtitleTracks) return
    if (tracks == audioTracks && subTracks == subtitleTracks) return
    val audioChanged = tracks != audioTracks
    // With a custom (addon) subtitle active, a selection-only change in the
    // built-in list must not trigger a refresh that could fight it; only a
    // structural change (tracks added/removed/relabeled) does.
    val subsChanged = if (useCustomSubtitles) {
        subtitleTracksStructureKey(subTracks) != subtitleTracksStructureKey(subtitleTracks)
    } else {
        subTracks != subtitleTracks
    }
    if (audioChanged || subsChanged) {
        refreshTracks()
    }
}
