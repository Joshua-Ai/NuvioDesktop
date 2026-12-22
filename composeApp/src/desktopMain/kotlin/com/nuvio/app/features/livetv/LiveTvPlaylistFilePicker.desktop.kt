package com.nuvio.app.features.livetv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.SwingUtilities

/** Playlists are text; refuse absurd files instead of loading them into memory whole. */
private const val MaxLiveTvPlaylistBytes = 64L * 1024L * 1024L

@Composable
internal actual fun rememberLiveTvPlaylistFilePicker(
    onPlaylistLoaded: (fileName: String?, content: String) -> Unit,
    onError: (String) -> Unit,
): LiveTvPlaylistFilePicker {
    val scope = rememberCoroutineScope()
    val latestLoaded = rememberUpdatedState(onPlaylistLoaded)
    val latestError = rememberUpdatedState(onError)
    return LiveTvPlaylistFilePicker(canPickFiles = true) {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    var picked: Path? = null
                    SwingUtilities.invokeAndWait {
                        val dialog = FileDialog(null as Frame?, "Open M3U playlist", FileDialog.LOAD).apply {
                            setFilenameFilter { _, name ->
                                name.lowercase().let {
                                    it.endsWith(".m3u") || it.endsWith(".m3u8") || it.endsWith(".txt")
                                }
                            }
                            isVisible = true
                        }
                        picked = dialog.file?.let { Path.of(dialog.directory, it) }
                    }
                    val path = picked ?: return@runCatching null
                    require(Files.size(path) <= MaxLiveTvPlaylistBytes) { "Playlist file is too large." }
                    path.fileName.toString() to
                        Files.readString(path).removePrefix("\uFEFF")
                }
            }
            result.getOrNull()?.let { (fileName, content) -> latestLoaded.value(fileName, content) }
                ?: result.exceptionOrNull()?.let { error ->
                    latestError.value(error.message ?: "Failed to read M3U file.")
                }
        }
    }
}
