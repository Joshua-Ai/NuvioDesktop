package com.nuvio.app.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_close
import nuvio.composeapp.generated.resources.desktop_shortcut_help_title
import org.jetbrains.compose.resources.stringResource
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent

private const val ESCAPE_DEBOUNCE_MS = 300L

/** True for the help keys: F1, or `?` (Shift+/ on most layouts). */
internal fun KeyEvent.isShortcutHelpKey(): Boolean =
    keyCode == KeyEvent.VK_F1 ||
        keyChar == '?' ||
        (keyCode == KeyEvent.VK_SLASH && isShiftDown && !isControlDown && !isMetaDown && !isAltDown)

/**
 * Installs the desktop Escape / Alt+Left back shortcuts, the `?` / F1
 * keyboard-shortcut help dialog, and gives keyboard focus an entry point on
 * app start.
 *
 * Without an initial focus target Compose Desktop has nothing to deliver arrow keys to, so the
 * first press would be dropped. Focusing the first available target on start is what makes the
 * screen keyboard-reachable without an extra press.
 */
@Composable
internal fun DesktopKeyboardShortcutHost() {
    val focusManager = LocalFocusManager.current
    val focusManagerState = rememberUpdatedState(focusManager)
    var showShortcutHelp by remember { mutableStateOf(false) }
    val showShortcutHelpState = rememberUpdatedState(showShortcutHelp)

    DisposableEffect(Unit) {
        var lastEscapeAtMs = 0L
        val dispatcher = KeyEventDispatcher { event: KeyEvent ->
            if (event.id != KeyEvent.KEY_PRESSED) return@KeyEventDispatcher false
            val inTextField = event.component?.inputMethodRequests != null

            if (event.isShortcutHelpKey() && !inTextField &&
                !event.isControlDown && !event.isMetaDown && !event.isAltDown
            ) {
                javax.swing.SwingUtilities.invokeLater {
                    showShortcutHelp = !showShortcutHelpState.value
                }
                return@KeyEventDispatcher true
            }

            val isBackKey = event.keyCode == KeyEvent.VK_ESCAPE ||
                (event.keyCode == KeyEvent.VK_LEFT && event.isAltDown &&
                    !event.isControlDown && !event.isMetaDown)
            if (!isBackKey) return@KeyEventDispatcher false
            // Esc closes the help dialog instead of navigating underneath it.
            if (showShortcutHelpState.value) {
                javax.swing.SwingUtilities.invokeLater { showShortcutHelp = false }
                return@KeyEventDispatcher true
            }
            // IR remotes and held gamepad buttons repeat Esc; navigating twice would skip a
            // screen, so swallow presses inside the debounce window.
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastEscapeAtMs < ESCAPE_DEBOUNCE_MS) return@KeyEventDispatcher true
            lastEscapeAtMs = nowMs
            val back = DesktopEscapeShortcut.onBack ?: return@KeyEventDispatcher false
            // Run the handler after the current key dispatch finishes. Acting inside the AWT
            // dispatcher could dispose the focused popup's root while Compose was still handling
            // the key ("RootNodeOwner is already disposed").
            javax.swing.SwingUtilities.invokeLater { back() }
            true
        }
        KeyboardFocusManager.getCurrentKeyboardFocusManager()
            .addKeyEventDispatcher(dispatcher)

        focusManagerState.value.moveFocus(FocusDirection.Next)

        onDispose {
            KeyboardFocusManager.getCurrentKeyboardFocusManager()
                .removeKeyEventDispatcher(dispatcher)
        }
    }

    if (showShortcutHelp) {
        DialogSurface(
            onDismissRequest = { showShortcutHelp = false },
            title = stringResource(Res.string.desktop_shortcut_help_title),
        ) {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DesktopShortcutHelp.sections.forEach { section ->
                    Text(
                        text = stringResource(section.title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    section.rows.forEach { (keys, action) ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Text(
                                text = keys,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.width(220.dp),
                            )
                            Text(
                                text = stringResource(action),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
            DialogButtons {
                DialogButton(
                    text = stringResource(Res.string.action_close),
                    onClick = { showShortcutHelp = false },
                    style = DialogButtonStyle.Primary,
                )
            }
        }
    }
}
