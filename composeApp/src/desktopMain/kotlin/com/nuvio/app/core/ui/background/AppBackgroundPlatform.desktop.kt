package com.nuvio.app.core.ui.background

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import coil3.request.ImageRequest
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey
import java.awt.FileDialog
import java.awt.Frame
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import javax.swing.SwingUtilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Import cap: decode is capped later, but disk fill / huge first decode are not. */
private const val MaxBackgroundImageBytes = 25L * 1024 * 1024

/**
 * Only names this app generates (`bg-<millis/uuid>.<ext>`) are ever resolved
 * or deleted. The stored config can arrive via settings import/sync, so a
 * value like `../../something` must never reach the filesystem.
 */
private val GeneratedBackgroundName =
    Regex("""bg-[A-Za-z0-9-]+\.(jpg|jpeg|png|webp|gif)""")

/**
 * Desktop app background: config in a [DesktopStorage] store (profile-scoped),
 * picked images validated (size + magic bytes) and copied into the app data
 * dir under a generated name so the background survives the original moving.
 */
internal actual object AppBackgroundStorage {
    private const val configKey = "enhanced_local_app_background"
    private val store get() = DesktopStorage.store("nuvio_app_background")

    private fun directory(): Path =
        DesktopStorage.rootDir.resolve("app_background").also { Files.createDirectories(it) }

    actual fun load(): String? = store.getString(ProfileScopedKey.of(configKey))

    actual fun save(value: String) {
        store.putString(ProfileScopedKey.of(configKey), value)
    }

    actual fun remove(profileId: Int): String? {
        val key = ProfileScopedKey.of(configKey, profileId)
        val previous = store.getString(key)
        store.remove(key)
        return previous
    }

    actual fun localFilePath(fileName: String): String {
        val directory = directory()
        val resolved = resolveGenerated(directory, fileName)
        // Invalid/traversing names resolve to a non-existent file inside the
        // background directory, so the loader simply shows no image.
        return (resolved ?: directory.resolve("invalid-background")).toString()
    }

    actual fun deleteLocalFile(fileName: String) {
        val resolved = resolveGenerated(directory(), fileName) ?: return
        runCatching {
            if (Files.isRegularFile(resolved)) Files.deleteIfExists(resolved)
        }
    }

    /** Defence in depth: generated-name shape plus containment after normalising. */
    private fun resolveGenerated(directory: Path, fileName: String): Path? {
        if (!GeneratedBackgroundName.matches(fileName)) return null
        val resolved = directory.resolve(fileName).normalize()
        return resolved.takeIf { it.parent == directory.normalize() }
    }

    internal fun importImage(source: Path): String {
        require(Files.isRegularFile(source)) { "Image file could not be read" }
        require(Files.size(source) in 1..MaxBackgroundImageBytes) {
            "Background image is larger than 25 MB"
        }
        // Content decides the type, not the filename: the AWT picker filter
        // is ignored by the native Windows dialog, so anything can be picked.
        val extension = requireNotNull(detectImageExtension(source)) {
            "Unsupported image file (use JPG, PNG, WebP or GIF)"
        }
        val directory = directory()
        val name = "bg-${System.currentTimeMillis()}.$extension"
        val target = directory.resolve(name)
        // Copy via a temp file with a running byte count, so a source that
        // grows after the size check still cannot exceed the cap, and a
        // failed import never leaves a partial background behind.
        val pending = Files.createTempFile(directory, "bg-import-", ".part")
        try {
            Files.newInputStream(source).use { input ->
                Files.newOutputStream(pending).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MaxBackgroundImageBytes) {
                            "Background image is larger than 25 MB"
                        }
                        output.write(buffer, 0, count)
                    }
                    require(total > 0) { "Image file could not be read" }
                }
            }
            runCatching {
                Files.move(
                    pending,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }.getOrElse {
                Files.move(pending, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(pending) }
        }
        return name
    }

    /** Magic-byte sniffing for the formats the picker advertises. */
    private fun detectImageExtension(source: Path): String? {
        val header = runCatching {
            Files.newInputStream(source).use { it.readNBytes(12) }
        }.getOrNull() ?: return null
        fun ByteArray.startsWith(vararg bytes: Int): Boolean =
            size >= bytes.size && bytes.indices.all { (this[it].toInt() and 0xFF) == bytes[it] }
        fun ByteArray.asciiAt(offset: Int, text: String): Boolean =
            size >= offset + text.length &&
                text.indices.all { this[offset + it] == text[it].code.toByte() }
        return when {
            header.startsWith(0xFF, 0xD8, 0xFF) -> "jpg"
            header.startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> "png"
            header.asciiAt(0, "GIF87a") || header.asciiAt(0, "GIF89a") -> "gif"
            header.asciiAt(0, "RIFF") && header.asciiAt(8, "WEBP") -> "webp"
            else -> null
        }
    }
}

internal actual fun ImageRequest.Builder.softwareBitmap(): ImageRequest.Builder = this

@Composable
internal actual fun rememberAppBackgroundImagePicker(
    onPicked: (fileName: String) -> Unit,
    onError: (String) -> Unit,
): () -> Unit {
    val scope = rememberCoroutineScope()
    val currentOnPicked = rememberUpdatedState(onPicked)
    val currentOnError = rememberUpdatedState(onError)
    // Single-flight: repeated clicks must not stack native dialogs/imports.
    val picking = remember { mutableStateOf(false) }
    return {
        if (!picking.value) {
            picking.value = true
            scope.launch {
                try {
                    val stored = withContext(Dispatchers.IO) {
                        runCatching {
                            var picked: Path? = null
                            SwingUtilities.invokeAndWait {
                                val dialog = FileDialog(null as Frame?, "Choose background image", FileDialog.LOAD).apply {
                                    setFilenameFilter { _, name ->
                                        name.lowercase().let {
                                            it.endsWith(".jpg") || it.endsWith(".jpeg") ||
                                                it.endsWith(".png") || it.endsWith(".webp") ||
                                                it.endsWith(".gif")
                                        }
                                    }
                                    isVisible = true
                                }
                                picked = dialog.file?.let { Path.of(dialog.directory, it) }
                            }
                            val path = picked ?: return@runCatching null
                            AppBackgroundStorage.importImage(path)
                        }
                    }
                    stored.getOrNull()?.let { currentOnPicked.value(it) }
                        ?: stored.exceptionOrNull()?.let {
                            currentOnError.value(it.message ?: "Failed to load the selected image")
                        }
                } finally {
                    picking.value = false
                }
            }
        }
    }
}
