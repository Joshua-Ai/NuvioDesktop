package com.nuvio.app.features.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import java.awt.FileDialog
import java.awt.Frame
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import javax.swing.SwingUtilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings exports are small JSON; refuse absurd files instead of loading them whole. */
private const val MaxSettingsConfigBytes = 4L * 1024L * 1024L

/**
 * Desktop actual: native save/open file dialogs (same AWT pattern as the
 * Live TV playlist picker). Cancelling either dialog is a silent no-op.
 */
@Composable
internal actual fun rememberSettingsConfigFileLauncher(
    onSaved: () -> Unit,
    onSaveFailed: () -> Unit,
    onLoaded: (content: String) -> Unit,
    onLoadFailed: () -> Unit,
): SettingsConfigFileLauncher {
    val scope = rememberCoroutineScope()
    val latestSaved = rememberUpdatedState(onSaved)
    val latestSaveFailed = rememberUpdatedState(onSaveFailed)
    val latestLoaded = rememberUpdatedState(onLoaded)
    val latestLoadFailed = rememberUpdatedState(onLoadFailed)

    return SettingsConfigFileLauncher(
        launchSaver = { fileName, content ->
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        var picked: Path? = null
                        SwingUtilities.invokeAndWait {
                            val dialog = FileDialog(null as Frame?, "Export settings", FileDialog.SAVE).apply {
                                file = fileName
                                isVisible = true
                            }
                            picked = dialog.file?.let { Path.of(dialog.directory, it) }
                        }
                        val path = picked ?: return@runCatching false
                        // Atomic replace (audit C5): a crash mid-save must
                        // not truncate the user's only backup file.
                        val directory = path.toAbsolutePath().parent
                        val temp = Files.createTempFile(directory, ".nuvio-settings-", ".tmp")
                        try {
                            Files.writeString(temp, content)
                            try {
                                Files.move(
                                    temp, path,
                                    StandardCopyOption.ATOMIC_MOVE,
                                    StandardCopyOption.REPLACE_EXISTING,
                                )
                            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING)
                            }
                        } finally {
                            runCatching { Files.deleteIfExists(temp) }
                        }
                        true
                    }
                }
                when {
                    result.getOrNull() == true -> latestSaved.value()
                    result.isFailure -> latestSaveFailed.value()
                    // Cancelled: stay silent.
                }
            }
        },
        launchPicker = {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        var picked: Path? = null
                        SwingUtilities.invokeAndWait {
                            val dialog = FileDialog(null as Frame?, "Import settings", FileDialog.LOAD).apply {
                                setFilenameFilter { _, name ->
                                    name.lowercase().let { it.endsWith(".json") || it.endsWith(".txt") }
                                }
                                isVisible = true
                            }
                            picked = dialog.file?.let { Path.of(dialog.directory, it) }
                        }
                        val path = picked ?: return@runCatching null
                        require(Files.size(path) <= MaxSettingsConfigBytes) { "Settings file is too large." }
                        Files.readString(path).removePrefix("\uFEFF")
                    }
                }
                val content = result.getOrNull()
                when {
                    !content.isNullOrBlank() -> latestLoaded.value(content)
                    result.isFailure -> latestLoadFailed.value()
                    // Cancelled (or empty file): stay silent on cancel,
                    // matching the Android/iOS launchers.
                    content != null -> latestLoadFailed.value()
                }
            }
        },
    )
}
