package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.text.font.FontFamily
import com.nuvio.app.features.player.MaxSubtitleFontBytes
import com.nuvio.app.features.player.isSupportedSubtitleFont
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal val LocalCustomAppFontFamily = compositionLocalOf<FontFamily?> { null }

internal const val MaxAppFontBytes = MaxSubtitleFontBytes

/**
 * A font chosen in a platform picker. All platforms copy [bytes] into app
 * storage on install; [path] is legacy/unused (desktop used to store the
 * picked file's path, and migrates such installs on first load).
 */
internal class PickedFontFile(
    val name: String,
    val bytes: ByteArray,
    val path: String? = null,
)

/**
 * Platform storage for the custom interface font. Unlike Enhanced, this does
 * not reuse SubtitleFontStorage: the desktop/Android/iOS actuals of that
 * store only accept `fonts.json` / `custom-<uuid>` names, so an `app-font`
 * entry would throw. Each actual keeps its own file/preference instead.
 */
internal expect object AppFontStorage {
    fun installedName(): String?
    fun loadFamily(): FontFamily?
    fun install(name: String, bytes: ByteArray, path: String?)
    fun remove()
}

internal object AppFont {
    private val revisionState = MutableStateFlow(0)

    val revision: StateFlow<Int> = revisionState

    fun installedName(): String? = runCatching { AppFontStorage.installedName() }.getOrNull()

    /** Null when no custom font is installed or it can no longer be read. */
    fun loadFamily(): FontFamily? = runCatching { AppFontStorage.loadFamily() }.getOrNull()

    fun install(file: PickedFontFile) {
        require(isSupportedSubtitleFont(file.name, file.bytes)) { "Unsupported font file" }
        // Platform install must validate/parse before replacing any existing
        // font and roll back on failure, so a bad pick keeps the old font.
        AppFontStorage.install(file.name, file.bytes, file.path)
        requireNotNull(loadFamily()) { "Font could not be loaded" }
        revisionState.value += 1
    }

    fun remove() {
        runCatching { AppFontStorage.remove() }
        revisionState.value += 1
    }
}

@Composable
internal expect fun rememberAppFontFilePicker(onResult: (Result<PickedFontFile>) -> Unit): () -> Unit
