package com.nuvio.app.features.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.nuvio.app.features.downloads.DownloadsSettingsRepository
import java.io.File
import javax.swing.JFileChooser
import javax.swing.SwingUtilities

@Composable
internal actual fun DownloadLocationPicker(
    onLocationSelected: (uri: String) -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(Unit) {
        // JFileChooser must run on the AWT event dispatch thread; it blocks
        // that thread (not the Compose UI thread) until the user chooses.
        SwingUtilities.invokeLater {
            val chooser = JFileChooser().apply {
                fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                isAcceptAllFileFilterUsed = false
                DownloadsSettingsRepository.downloadLocationUri.value
                    ?.let(::File)
                    ?.takeIf { it.isDirectory }
                    ?.let { currentDirectory = it }
            }
            val result = runCatching { chooser.showOpenDialog(null) }
                .getOrDefault(JFileChooser.CANCEL_OPTION)
            val selected = chooser.selectedFile
            if (result == JFileChooser.APPROVE_OPTION && selected != null && selected.isDirectory) {
                // Desktop stores the plain absolute path as the location "uri".
                onLocationSelected(selected.absolutePath)
            } else {
                onDismiss()
            }
        }
    }
}

internal actual fun formatUriForDisplay(uri: String): String = uri
