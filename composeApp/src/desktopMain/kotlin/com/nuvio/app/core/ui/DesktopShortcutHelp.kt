package com.nuvio.app.core.ui

import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_back
import nuvio.composeapp.generated.resources.compose_player_episodes
import nuvio.composeapp.generated.resources.compose_player_sources
import nuvio.composeapp.generated.resources.compose_player_speed
import nuvio.composeapp.generated.resources.compose_player_subtitles
import nuvio.composeapp.generated.resources.compose_player_volume
import nuvio.composeapp.generated.resources.desktop_shortcut_action_audio_tracks
import nuvio.composeapp.generated.resources.desktop_shortcut_action_back_close
import nuvio.composeapp.generated.resources.desktop_shortcut_action_fine_seek
import nuvio.composeapp.generated.resources.desktop_shortcut_action_fullscreen
import nuvio.composeapp.generated.resources.desktop_shortcut_action_fullscreen_macos
import nuvio.composeapp.generated.resources.desktop_shortcut_action_help
import nuvio.composeapp.generated.resources.desktop_shortcut_action_live_channels
import nuvio.composeapp.generated.resources.desktop_shortcut_action_mini_player
import nuvio.composeapp.generated.resources.desktop_shortcut_action_move_focus
import nuvio.composeapp.generated.resources.desktop_shortcut_action_mute
import nuvio.composeapp.generated.resources.desktop_shortcut_action_next_audio_track
import nuvio.composeapp.generated.resources.desktop_shortcut_action_next_episode
import nuvio.composeapp.generated.resources.desktop_shortcut_action_next_previous_channel
import nuvio.composeapp.generated.resources.desktop_shortcut_action_next_previous_tab
import nuvio.composeapp.generated.resources.desktop_shortcut_action_open_focused
import nuvio.composeapp.generated.resources.desktop_shortcut_action_options_focused
import nuvio.composeapp.generated.resources.desktop_shortcut_action_play_pause
import nuvio.composeapp.generated.resources.desktop_shortcut_action_quality
import nuvio.composeapp.generated.resources.desktop_shortcut_action_search
import nuvio.composeapp.generated.resources.desktop_shortcut_action_seek_skip
import nuvio.composeapp.generated.resources.desktop_shortcut_action_skip_intro_or_play_pause
import nuvio.composeapp.generated.resources.desktop_shortcut_action_speed_reset
import nuvio.composeapp.generated.resources.desktop_shortcut_action_speed_step
import nuvio.composeapp.generated.resources.desktop_shortcut_action_subtitle_delay
import nuvio.composeapp.generated.resources.desktop_shortcut_action_subtitle_opacity_down
import nuvio.composeapp.generated.resources.desktop_shortcut_action_subtitle_opacity_toggle
import nuvio.composeapp.generated.resources.desktop_shortcut_action_toggle_navigation
import nuvio.composeapp.generated.resources.desktop_shortcut_action_toggle_subtitles
import nuvio.composeapp.generated.resources.desktop_shortcut_section_anywhere
import nuvio.composeapp.generated.resources.desktop_shortcut_section_browsing
import nuvio.composeapp.generated.resources.settings_playback_page_player
import org.jetbrains.compose.resources.StringResource

/**
 * The desktop keyboard shortcut table shown by the `?` / F1 help dialog.
 *
 * This is the single source the Compose help dialog renders; the native
 * player overlay (controls.html) carries the same rows for its own `?` / F1
 * modal, and DesktopShortcutTest asserts the two stay in sync (against the
 * English defaults of these resources). Bindings are implemented in
 * PlatformKeyboardNavigation.desktop.kt (Compose focus),
 * DesktopKeyboardShortcutHost.kt (Esc / Alt+Left / help),
 * DesktopAppFullscreen.kt (F11 / Ctrl+Cmd+F) and controls.js (overlay
 * focus) — the player rows apply in both player layers unless a row says
 * otherwise.
 *
 * Section titles and action descriptions are string resources
 * (values/strings_desktop_shortcuts.xml, reusing existing keys where the
 * label already exists); only the key chords are literals, as they name
 * physical keys. Repeated actions share one resource.
 */
internal data class DesktopShortcutHelpSection(
    val title: StringResource,
    val rows: List<Pair<String, StringResource>>,
)

internal object DesktopShortcutHelp {
    val sections: List<DesktopShortcutHelpSection> = listOf(
        DesktopShortcutHelpSection(
            title = Res.string.desktop_shortcut_section_anywhere,
            rows = listOf(
                "?" to Res.string.desktop_shortcut_action_help,
                "F1" to Res.string.desktop_shortcut_action_help,
                "Esc" to Res.string.desktop_shortcut_action_back_close,
                "Alt+Left" to Res.string.action_back,
                "F11" to Res.string.desktop_shortcut_action_fullscreen,
                "Ctrl+Cmd+F" to Res.string.desktop_shortcut_action_fullscreen_macos,
            ),
        ),
        DesktopShortcutHelpSection(
            title = Res.string.desktop_shortcut_section_browsing,
            rows = listOf(
                "Arrow keys" to Res.string.desktop_shortcut_action_move_focus,
                "Enter" to Res.string.desktop_shortcut_action_open_focused,
                "Tab / Shift+Tab" to Res.string.desktop_shortcut_action_move_focus,
                "Ctrl+K / Ctrl+F" to Res.string.desktop_shortcut_action_search,
                "Ctrl+B" to Res.string.desktop_shortcut_action_toggle_navigation,
                "Ctrl+Tab / Ctrl+Shift+Tab" to Res.string.desktop_shortcut_action_next_previous_tab,
                "ContextMenu / Shift+F10" to Res.string.desktop_shortcut_action_options_focused,
            ),
        ),
        DesktopShortcutHelpSection(
            title = Res.string.settings_playback_page_player,
            rows = listOf(
                "Space / K" to Res.string.desktop_shortcut_action_play_pause,
                "Enter" to Res.string.desktop_shortcut_action_skip_intro_or_play_pause,
                "Left / Right, J / L" to Res.string.desktop_shortcut_action_seek_skip,
                "Shift+Left / Right, Shift+J / L" to Res.string.desktop_shortcut_action_fine_seek,
                "Up / Down" to Res.string.compose_player_volume,
                "M" to Res.string.desktop_shortcut_action_mute,
                "F" to Res.string.desktop_shortcut_action_fullscreen,
                "P" to Res.string.desktop_shortcut_action_mini_player,
                "A / T" to Res.string.desktop_shortcut_action_audio_tracks,
                "B" to Res.string.desktop_shortcut_action_next_audio_track,
                "S" to Res.string.compose_player_subtitles,
                "V" to Res.string.desktop_shortcut_action_toggle_subtitles,
                "G / H" to Res.string.desktop_shortcut_action_subtitle_delay,
                "O" to Res.string.desktop_shortcut_action_subtitle_opacity_toggle,
                "I" to Res.string.desktop_shortcut_action_subtitle_opacity_down,
                "E" to Res.string.compose_player_episodes,
                "Q" to Res.string.compose_player_sources,
                "C" to Res.string.desktop_shortcut_action_live_channels,
                "R" to Res.string.desktop_shortcut_action_quality,
                "PageUp / PageDown" to Res.string.desktop_shortcut_action_next_previous_channel,
                "Shift+N" to Res.string.desktop_shortcut_action_next_episode,
                "`" to Res.string.compose_player_speed,
                "Shift+, / Shift+." to Res.string.desktop_shortcut_action_speed_step,
                "/" to Res.string.desktop_shortcut_action_speed_reset,
            ),
        ),
    )

    /** Flat "keys to action resource" lines, used by the parity test against controls.html. */
    val flatRows: List<Pair<String, StringResource>>
        get() = sections.flatMap { it.rows }
}
