package com.nuvio.app.core.ui

import com.nuvio.app.controller.XboxButton
import com.nuvio.app.features.player.PlayerCommand
import java.awt.Component
import java.awt.event.KeyEvent
import javax.swing.JPanel
import javax.swing.JTextField
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.io.File
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString

class DesktopShortcutTest {
    private fun Component.key(code: Int, modifiers: Int = 0) =
        KeyEvent(this, KeyEvent.KEY_PRESSED, 0, modifiers, code, KeyEvent.CHAR_UNDEFINED)

    @Test
    fun editorContextMenuDoesNotRunTheControllerAction() {
        val editor = JTextField()
        assertNull(editor.key(KeyEvent.VK_CONTEXT_MENU).navigationShortcut(mac = false))
        assertNull(editor.key(KeyEvent.VK_F10, KeyEvent.SHIFT_DOWN_MASK).navigationShortcut(mac = false))
        assertEquals(XboxButton.X, JPanel().key(KeyEvent.VK_CONTEXT_MENU).navigationShortcut(mac = false))
    }

    @Test
    fun searchAndNavigationAcceptCommandOnMacAndKeepControlShortcuts() {
        val target = JPanel()
        val commandK = target.key(KeyEvent.VK_K, KeyEvent.META_DOWN_MASK)
        assertEquals(XboxButton.Y, commandK.navigationShortcut(mac = true))
        assertNull(commandK.navigationShortcut(mac = false))
        assertEquals(XboxButton.Menu, target.key(KeyEvent.VK_B, KeyEvent.META_DOWN_MASK).navigationShortcut(mac = true))
        assertEquals(XboxButton.Y, target.key(KeyEvent.VK_K, KeyEvent.CTRL_DOWN_MASK).navigationShortcut(mac = false))
        assertNull(target.key(KeyEvent.VK_K, KeyEvent.ALT_DOWN_MASK or KeyEvent.CTRL_DOWN_MASK).navigationShortcut(mac = false))
        assertEquals(XboxButton.LB, target.key(KeyEvent.VK_TAB, KeyEvent.SHIFT_DOWN_MASK or KeyEvent.CTRL_DOWN_MASK).navigationShortcut(mac = true))
    }

    @Test
    fun playerShortcutsCoverNewFeaturePanelsAndSync() {
        val target = JPanel()
        assertEquals(PlayerCommand.Quality, target.key(KeyEvent.VK_R).playerShortcut())
        assertEquals(PlayerCommand.LiveChannels, target.key(KeyEvent.VK_C).playerShortcut())
        assertEquals(PlayerCommand.ChannelNext, target.key(KeyEvent.VK_PAGE_UP).playerShortcut())
        assertEquals(PlayerCommand.ChannelPrevious, target.key(KeyEvent.VK_PAGE_DOWN).playerShortcut())
        assertEquals(PlayerCommand.SubtitleDelayEarlier, target.key(KeyEvent.VK_G).playerShortcut())
        assertEquals(PlayerCommand.SubtitleDelayLater, target.key(KeyEvent.VK_H).playerShortcut())
        assertEquals(PlayerCommand.PictureInPicture, target.key(KeyEvent.VK_P).playerShortcut())
        // Mirrors of the controls-overlay bindings.
        assertEquals(PlayerCommand.SeekBack, target.key(KeyEvent.VK_J).playerShortcut())
        assertEquals(PlayerCommand.SeekForward, target.key(KeyEvent.VK_L).playerShortcut())
        assertEquals(PlayerCommand.Sources, target.key(KeyEvent.VK_Q).playerShortcut())
    }

    @Test
    fun playerShortcutsDoNotStealTypingOrModifiedKeys() {
        val editor = JTextField()
        assertNull(editor.key(KeyEvent.VK_R).playerShortcut())
        assertNull(editor.key(KeyEvent.VK_C).playerShortcut())
        val target = JPanel()
        assertNull(target.key(KeyEvent.VK_P, KeyEvent.CTRL_DOWN_MASK).playerShortcut())
        assertNull(target.key(KeyEvent.VK_G, KeyEvent.META_DOWN_MASK).playerShortcut())
        // Shift+J/L is fine-seek in both layers, not a full skip.
        assertEquals(
            PlayerCommand.FineSeekBack,
            target.key(KeyEvent.VK_J, KeyEvent.SHIFT_DOWN_MASK).playerShortcut(),
        )
    }

    @Test
    fun playerShortcutsMirrorOverlayBindings() {
        val target = JPanel()
        assertEquals(PlayerCommand.Audio, target.key(KeyEvent.VK_T).playerShortcut())
        assertEquals(PlayerCommand.ToggleMute, target.key(KeyEvent.VK_M).playerShortcut())
        assertEquals(PlayerCommand.CycleAudioTrack, target.key(KeyEvent.VK_B).playerShortcut())
        assertEquals(PlayerCommand.ToggleSubtitles, target.key(KeyEvent.VK_V).playerShortcut())
        assertEquals(PlayerCommand.SubtitleOpacityToggle, target.key(KeyEvent.VK_O).playerShortcut())
        assertEquals(PlayerCommand.SubtitleOpacityDown, target.key(KeyEvent.VK_I).playerShortcut())
        assertEquals(PlayerCommand.CycleSpeed, target.key(KeyEvent.VK_BACK_QUOTE).playerShortcut())
        assertEquals(PlayerCommand.SpeedReset, target.key(KeyEvent.VK_SLASH).playerShortcut())
        assertEquals(
            PlayerCommand.NextEpisode,
            target.key(KeyEvent.VK_N, KeyEvent.SHIFT_DOWN_MASK).playerShortcut(),
        )
        assertEquals(
            PlayerCommand.SpeedDown,
            target.key(KeyEvent.VK_COMMA, KeyEvent.SHIFT_DOWN_MASK).playerShortcut(),
        )
        assertEquals(
            PlayerCommand.SpeedUp,
            target.key(KeyEvent.VK_PERIOD, KeyEvent.SHIFT_DOWN_MASK).playerShortcut(),
        )
        assertEquals(
            PlayerCommand.FineSeekForward,
            target.key(KeyEvent.VK_L, KeyEvent.SHIFT_DOWN_MASK).playerShortcut(),
        )
        // Plain letters require no Shift; Shift+/ is help, not speed reset.
        assertNull(target.key(KeyEvent.VK_A, KeyEvent.SHIFT_DOWN_MASK).playerShortcut())
        assertNull(target.key(KeyEvent.VK_K, KeyEvent.SHIFT_DOWN_MASK).playerShortcut())
        assertNull(target.key(KeyEvent.VK_SLASH, KeyEvent.SHIFT_DOWN_MASK).playerShortcut())
        assertTrue(target.key(KeyEvent.VK_SLASH, KeyEvent.SHIFT_DOWN_MASK).isShortcutHelpKey())
        assertTrue(target.key(KeyEvent.VK_F1).isShortcutHelpKey())
    }

    @Test
    fun navigationShortcutsDoNotStealTypingExceptSearch() {
        val editor = JTextField()
        assertNull(editor.key(KeyEvent.VK_B, KeyEvent.CTRL_DOWN_MASK).navigationShortcut(mac = false))
        assertNull(editor.key(KeyEvent.VK_TAB, KeyEvent.CTRL_DOWN_MASK).navigationShortcut(mac = false))
        assertEquals(
            XboxButton.Y,
            editor.key(KeyEvent.VK_F, KeyEvent.CTRL_DOWN_MASK).navigationShortcut(mac = false),
        )
        assertEquals(
            XboxButton.Y,
            JPanel().key(KeyEvent.VK_F, KeyEvent.META_DOWN_MASK).navigationShortcut(mac = true),
        )
    }

    @Test
    fun repeatableKeysAreOnlyTheSteppingOnes() {
        val target = JPanel()
        assertTrue(target.key(KeyEvent.VK_LEFT).isRepeatableShortcutKey())
        assertTrue(target.key(KeyEvent.VK_J).isRepeatableShortcutKey())
        assertTrue(target.key(KeyEvent.VK_PAGE_UP).isRepeatableShortcutKey())
        assertTrue(!target.key(KeyEvent.VK_A).isRepeatableShortcutKey())
        assertTrue(!target.key(KeyEvent.VK_SPACE).isRepeatableShortcutKey())
        assertTrue(!target.key(KeyEvent.VK_M).isRepeatableShortcutKey())
    }

    @Test
    fun panelToggleCommandsAreOnlyThePanelOnes() {
        // Panel-open keyboard path: only these may run (to close their panel).
        assertTrue(PlayerCommand.Audio.isPanelToggle)
        assertTrue(PlayerCommand.Subtitles.isPanelToggle)
        assertTrue(PlayerCommand.Episodes.isPanelToggle)
        assertTrue(PlayerCommand.Sources.isPanelToggle)
        assertTrue(PlayerCommand.Quality.isPanelToggle)
        assertTrue(PlayerCommand.LiveChannels.isPanelToggle)
        assertTrue(!PlayerCommand.SeekBack.isPanelToggle)
        assertTrue(!PlayerCommand.TogglePlayback.isPanelToggle)
        assertTrue(!PlayerCommand.ChannelNext.isPanelToggle)
    }

    @Test
    fun shortcutHelpMatchesOverlayHelpAndBindings() {
        val html = locateRepoFile("composeApp/src/desktopMain/resources/player-ui/controls.html")
            .readText()
        val js = locateRepoFile("composeApp/src/desktopMain/resources/player-ui/controls.js")
            .readText()
        // Every help row appears verbatim in the overlay help modal. The
        // Compose dialog renders string resources, so compare against their
        // English defaults (the overlay rows are English until it is fed
        // localized labels).
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            DesktopShortcutHelp.flatRows.forEach { (keys, actionRes) ->
                val action = runBlocking { getString(actionRes) }
                assertTrue(html.contains(keys), "controls.html help is missing keys: $keys")
                assertTrue(html.contains(action), "controls.html help is missing action: $action")
            }
        } finally {
            Locale.setDefault(previousLocale)
        }
        // Overlay implements the parity keys the help advertises.
        listOf(
            "KeyT", "KeyC", "KeyR", "PageUp", "PageDown",
            "keyboardLiveChannelsOrSources", "keyboardQuality",
            "keyboardChannelNext", "keyboardChannelPrevious",
            "shortcutHelp", "event.repeat",
        ).forEach { token ->
            assertTrue(js.contains(token), "controls.js is missing $token")
        }
        // The dead overlay helpers from the audit stay deleted.
        assertTrue(!js.contains("actionShortcutCommandForEvent"))
        assertTrue(!js.contains("performActionCommand"))
    }

    @Test
    fun heldPlainSkipRepeatsCoalesceToFourPerSecond() {
        val coalescer = PlainSkipCoalescer()
        // First press is immediate; OS auto-repeats inside the window drop.
        assertTrue(coalescer.shouldDispatch(PlayerCommand.SeekBack, isRepeat = false, nowMs = 1_000L))
        assertTrue(!coalescer.shouldDispatch(PlayerCommand.SeekBack, isRepeat = true, nowMs = 1_100L))
        assertTrue(!coalescer.shouldDispatch(PlayerCommand.SeekBack, isRepeat = true, nowMs = 1_249L))
        assertTrue(coalescer.shouldDispatch(PlayerCommand.SeekBack, isRepeat = true, nowMs = 1_250L))
        assertTrue(!coalescer.shouldDispatch(PlayerCommand.SeekForward, isRepeat = true, nowMs = 1_300L))
        // A deliberate re-press (released in between) is never coalesced.
        assertTrue(coalescer.shouldDispatch(PlayerCommand.SeekBack, isRepeat = false, nowMs = 1_310L))
        // Fine seek coalesces the same way; volume repeats pass through.
        assertTrue(!coalescer.shouldDispatch(PlayerCommand.FineSeekForward, isRepeat = true, nowMs = 1_400L))
        assertTrue(coalescer.shouldDispatch(PlayerCommand.VolumeUp, isRepeat = true, nowMs = 1_400L))
    }

    private fun locateRepoFile(relative: String): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, relative)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("Could not locate $relative from ${System.getProperty("user.dir")}")
    }
}
