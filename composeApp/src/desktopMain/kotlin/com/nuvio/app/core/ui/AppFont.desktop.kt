package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.Font
import com.nuvio.app.core.storage.DesktopCache
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.features.player.isSupportedSubtitleFont
import java.awt.FileDialog
import java.awt.Frame
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.SwingUtilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Data
import org.jetbrains.skia.FontMgr

/**
 * Desktop interface font: picked bytes are copied into app storage under a
 * fixed name (like Android/iOS), never referenced by their original path,
 * so moving/deleting/replacing the picked file cannot change or lose the
 * installed font. Install is transactional: the new font is validated and
 * parse-tested with Skia before anything is touched, swapped in atomically,
 * re-verified from disk, and rolled back to the previous font on any
 * failure. A stored font that no longer validates/parses at load time is
 * quarantined (file + preferences cleared once) instead of being retried
 * on every launch; the app falls back to the bundled font.
 *
 * Legacy installs stored the picked file's path in [pathKey]; the first
 * load migrates those bytes into app storage (the user's original file is
 * never modified or deleted).
 */
internal actual object AppFontStorage {
    private const val pathKey = "interface_font_path"
    private const val nameKey = "interface_font_name"
    private const val fileName = "app-font"
    private val store get() = DesktopStorage.store("nuvio_interface_font")

    private fun fontFile(): Path =
        DesktopStorage.rootDir.resolve("interface-font").resolve(fileName)

    @Synchronized
    actual fun installedName(): String? {
        if (Files.isRegularFile(fontFile())) {
            return store.getString(nameKey)?.takeIf { it.isNotBlank() } ?: "Custom"
        }
        // Pre-migration legacy install: report it while its file exists;
        // loadFamily() migrates or quarantines it.
        val legacy = legacyPath() ?: return null
        if (!Files.isRegularFile(legacy)) return null
        return store.getString(nameKey)?.takeIf { it.isNotBlank() }
            ?: legacy.fileName?.toString()?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
            ?: "Custom"
    }

    @Synchronized
    actual fun loadFamily(): FontFamily? {
        val file = fontFile()
        if (Files.isRegularFile(file)) {
            val bytes = readBounded(file)
            if (bytes == null || !isValidFont(bytes) || !parseTest(bytes)) {
                quarantine()
                return null
            }
            return FontFamily(Font("app-font", bytes))
        }
        val legacy = legacyPath()
        if (legacy == null) {
            // Stale name preference with no font behind it.
            if (store.getString(nameKey) != null) store.remove(nameKey)
            return null
        }
        return migrateLegacy(legacy)
    }

    @Synchronized
    actual fun install(name: String, bytes: ByteArray, path: String?) {
        // [path] is deliberately ignored: bytes are authoritative and are
        // copied into app storage, so the source file is never re-read.
        require(isSupportedSubtitleFont(name, bytes)) { "Unsupported font file" }
        require(parseTest(bytes)) { "Font could not be parsed" }

        val file = fontFile()
        val previousBytes = if (Files.isRegularFile(file)) readBounded(file) else null
        val previousName = store.getString(nameKey)
        val previousPath = store.getString(pathKey)
        try {
            DesktopCache.writeAtomically(file) { pending -> Files.write(pending, bytes) }
            store.putString(nameKey, name.substringBeforeLast('.').take(80))
            store.remove(pathKey)
            // Verify what actually landed on disk before committing.
            val installed = readBounded(file)
            check(
                installed != null && installed.contentEquals(bytes) &&
                    isValidFont(installed) && parseTest(installed),
            ) { "Font could not be loaded" }
        } catch (error: Exception) {
            // Roll back to the previous font (or to no font).
            runCatching {
                if (previousBytes != null) {
                    DesktopCache.writeAtomically(file) { pending -> Files.write(pending, previousBytes) }
                } else {
                    Files.deleteIfExists(file)
                }
                if (previousName != null) store.putString(nameKey, previousName) else store.remove(nameKey)
                if (previousPath != null) store.putString(pathKey, previousPath) else store.remove(pathKey)
            }
            throw error
        }
    }

    @Synchronized
    actual fun remove() {
        runCatching { Files.deleteIfExists(fontFile()) }
        store.remove(pathKey)
        store.remove(nameKey)
    }

    private fun legacyPath(): Path? =
        store.getString(pathKey)?.takeIf { it.isNotBlank() }
            ?.let { runCatching { Path.of(it) }.getOrNull() }

    /** Copies a legacy path-referenced font into app storage, or quarantines the preference. */
    private fun migrateLegacy(legacy: Path): FontFamily? {
        val bytes = if (Files.isRegularFile(legacy)) readBounded(legacy) else null
        val legacyName = legacy.fileName?.toString().orEmpty()
        if (bytes == null || !isSupportedSubtitleFont(legacyName, bytes) || !parseTest(bytes)) {
            // Quarantine the preference only; the file is the user's, not ours.
            store.remove(pathKey)
            store.remove(nameKey)
            return null
        }
        return runCatching {
            DesktopCache.writeAtomically(fontFile()) { pending -> Files.write(pending, bytes) }
            if (store.getString(nameKey).isNullOrBlank()) {
                store.putString(nameKey, legacyName.substringBeforeLast('.').take(80))
            }
            store.remove(pathKey)
            FontFamily(Font("app-font", bytes))
        }.getOrNull()
    }

    /** Clears a stored font that failed validation so it is not retried every launch. */
    private fun quarantine() {
        runCatching { Files.deleteIfExists(fontFile()) }
        store.remove(pathKey)
        store.remove(nameKey)
    }

    /** Stored name has no extension; validate against synthetic ones (as on iOS/Android). */
    private fun isValidFont(bytes: ByteArray): Boolean {
        val name = store.getString(nameKey).orEmpty()
        return isSupportedSubtitleFont("$name.ttf", bytes) ||
            isSupportedSubtitleFont("$name.otf", bytes)
    }

    /** Real Skia parse test: FontFamily(Font(...)) alone is lazy and proves nothing. */
    private fun parseTest(bytes: ByteArray): Boolean = runCatching {
        val data = Data.makeFromBytes(bytes)
        try {
            val typeface = FontMgr.default.makeFromData(data)
                ?: return@runCatching false
            typeface.close()
            true
        } finally {
            data.close()
        }
    }.getOrDefault(false)
}

/** Reads at most [MaxAppFontBytes]; null when oversized/unreadable (no size-then-read TOCTOU). */
private fun readBounded(path: Path): ByteArray? = runCatching {
    Files.newInputStream(path).use { input ->
        input.readNBytes(MaxAppFontBytes + 1).takeIf { it.size <= MaxAppFontBytes }
    }
}.getOrNull()

@Composable
internal actual fun rememberAppFontFilePicker(onResult: (Result<PickedFontFile>) -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    val latestResult = rememberUpdatedState(onResult)
    // Single-flight: repeated clicks must not stack native dialogs.
    val picking = remember { mutableStateOf(false) }
    return {
        if (!picking.value) {
            picking.value = true
            scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            var picked: Path? = null
                            SwingUtilities.invokeAndWait {
                                val dialog = FileDialog(null as Frame?, "Choose interface font", FileDialog.LOAD).apply {
                                    setFilenameFilter { _, name ->
                                        name.lowercase().let { it.endsWith(".ttf") || it.endsWith(".otf") }
                                    }
                                    isVisible = true
                                }
                                picked = dialog.file?.let { Path.of(dialog.directory, it) }
                            }
                            val path = picked ?: return@runCatching null
                            require(Files.isRegularFile(path)) { "Font file could not be read" }
                            // Bounded read (the AWT filter is ignored on Windows,
                            // so validate content here, not just the name).
                            val bytes = requireNotNull(readBounded(path)) {
                                "Font is larger than 10 MB"
                            }
                            val name = path.fileName.toString()
                            require(isSupportedSubtitleFont(name, bytes)) { "Unsupported font file" }
                            PickedFontFile(name = name, bytes = bytes)
                        }
                    }
                    result.getOrNull()?.let { latestResult.value(Result.success(it)) }
                        ?: result.exceptionOrNull()?.let { latestResult.value(Result.failure(it)) }
                } finally {
                    picking.value = false
                }
            }
        }
    }
}
