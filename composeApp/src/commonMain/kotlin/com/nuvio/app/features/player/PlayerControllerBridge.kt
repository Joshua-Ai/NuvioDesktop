package com.nuvio.app.features.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Commands the player understands from non-pointer input (keyboard arrows, gamepad).
 *
 * The desktop key dispatcher and the spatial focus engine both live outside the player composable,
 * so the active player registers itself here while it is on screen. Keyboard and controller input
 * then drive playback instead of moving focus around the invisible app shell behind the player.
 */
internal enum class PlayerCommand {
    SeekBack,
    SeekForward,
    VolumeUp,
    VolumeDown,
    TogglePlayback,
    ToggleChrome,
    Back,
    Subtitles,
    Audio,
    Episodes,
    Sources,

    /** HLS quality panel; falls back to the live-channels panel when no quality is selectable. */
    Quality,

    /** Live TV channel list (no-op outside live playback). */
    LiveChannels,

    /** Zap to the next/previous live channel, wrapping around (no-op outside live playback). */
    ChannelNext,
    ChannelPrevious,

    /** Nudge the manual subtitle delay by one step earlier/later (subtitle sync). */
    SubtitleDelayEarlier,
    SubtitleDelayLater,

    /** Toggle the mini-player (picture-in-picture) window. */
    PictureInPicture,

    // Overlay-parity commands (controls.js bindings mirrored in the Compose
    // keyboard path, and vice versa; see DesktopShortcutHelp for the table).
    ToggleMute,
    NextEpisode,
    FineSeekBack,
    FineSeekForward,
    SpeedUp,
    SpeedDown,
    SpeedReset,

    /** Backquote: cycle speed in Compose (the overlay opens its speed modal). */
    CycleSpeed,

    /** V: hide/show subtitles without opening the subtitle panel. */
    ToggleSubtitles,

    /** B: next audio track without opening the audio panel. */
    CycleAudioTrack,

    /** O / I: subtitle text opacity toggle / step down. */
    SubtitleOpacityToggle,
    SubtitleOpacityDown,

    /** Enter while the skip prompt is visible. */
    SkipPrompt,
}

internal object PlayerControllerBridge {
    @Volatile
    private var scope: CoroutineScope? = null

    @Volatile
    private var handler: ((PlayerCommand) -> Boolean)? = null

    @Volatile
    private var panelOpen: (() -> Boolean)? = null

    @Volatile
    private var skipPromptVisible: (() -> Boolean)? = null

    fun register(
        scope: CoroutineScope?,
        handler: ((PlayerCommand) -> Boolean)?,
        panelOpen: (() -> Boolean)? = null,
        skipPromptVisible: (() -> Boolean)? = null,
    ) {
        this.scope = scope
        this.handler = handler
        this.panelOpen = panelOpen
        this.skipPromptVisible = skipPromptVisible
    }

    /**
     * Synchronous skip-prompt check for Enter: [dispatch] is async when a scope
     * is registered, so its result cannot decide skip-vs-play/pause.
     */
    fun isSkipPromptVisible(): Boolean = skipPromptVisible?.invoke() ?: false

    /**
     * Whether a player panel/modal/chat is open. While one is, arrows/Space/Enter and the
     * gamepad D-pad/A belong to panel focus, not seek/volume/play-pause.
     */
    fun isPanelOpen(): Boolean = panelOpen?.invoke() ?: false

    /**
     * Dispatches a command to the player. Gamepad input arrives on the polling thread, so the
     * command is always executed on the composition's dispatcher; the caller only needs to know
     * that an active player took it.
     */
    fun dispatch(command: PlayerCommand): Boolean {
        val current = handler ?: return false
        val currentScope = scope
        if (currentScope == null) {
            return runCatching { current(command) }.getOrDefault(false)
        }
        currentScope.launch { current(command) }
        return true
    }
}
