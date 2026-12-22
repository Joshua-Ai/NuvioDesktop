package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.Font
import com.nuvio.app.core.storage.DesktopStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import javax.swing.SwingUtilities
import java.awt.Frame
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

internal actual object SubtitleFontStorage {
    actual fun defaultFamily(): FontFamily = FontFamily.SansSerif

    private fun file(name: String): Path {
        require(name == "fonts.json" || name.matches(Regex("custom-[a-f0-9-]{36}")))
        return DesktopStorage.rootDir.resolve("subtitle-fonts").resolve(name)
    }

    actual fun read(name: String): ByteArray? = file(name).takeIf {
        Files.isRegularFile(it) && Files.size(it) <= MaxSubtitleFontBytes
    }?.let(Files::readAllBytes)

    /** (size, lastModifiedMillis) of a stored font, without reading its bytes. */
    fun stamp(name: String): Pair<Long, Long>? = file(name).takeIf {
        Files.isRegularFile(it) && Files.size(it) <= MaxSubtitleFontBytes
    }?.let { Files.size(it) to Files.getLastModifiedTime(it).toMillis() }

    actual fun write(name: String, bytes: ByteArray) {
        require(bytes.size <= MaxSubtitleFontBytes)
        val target = file(name)
        Files.createDirectories(target.parent)
        val temporary = target.resolveSibling(target.fileName.toString() + ".tmp")
        Files.write(temporary, bytes)
        Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
    }

    actual fun remove(name: String) {
        Files.deleteIfExists(file(name))
        // Also drop the materialised active copy libass reads from, or a
        // removed font keeps resolving by family name forever.
        if (name.startsWith("custom-")) {
            val activeDir = DesktopStorage.cacheDir.resolve("subtitle-font-active")
            runCatching { Files.deleteIfExists(activeDir.resolve("$name.ttf")) }
            runCatching { Files.deleteIfExists(activeDir.resolve("$name.otf")) }
        }
    }

    actual fun lineHeightEm(id: String): Float? =
        if (id.startsWith("custom-")) read(id)?.let(::subtitleFontLineHeightEm) else null

    actual fun fontFamily(id: String): FontFamily? =
        // Bounded read, like read()/stamp(): a planted oversized file in the
        // font store must not be slurped whole into memory.
        read(id)?.let { FontFamily(Font(id, it)) }
}

@Composable
internal actual fun rememberSubtitleFontImporter(onResult: (Result<SubtitleFont>) -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    val latestResult = rememberUpdatedState(onResult)
    return {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    var picked: Path? = null
                    SwingUtilities.invokeAndWait {
                        val dialog = FileDialog(null as Frame?, "Import font", FileDialog.LOAD).apply {
                            setFilenameFilter { _, name -> name.lowercase().let { it.endsWith(".ttf") || it.endsWith(".otf") } }
                            isVisible = true
                        }
                        picked = dialog.file?.let { Path.of(dialog.directory, it) }
                    }
                    val path = picked ?: return@runCatching null
                    val name = path.fileName.toString()
                    require(Files.size(path) <= MaxSubtitleFontBytes)
                    SubtitleFonts.import(name, Files.readAllBytes(path))
                }
            }
            result.getOrNull()?.let { latestResult.value(Result.success(it)) }
                ?: result.exceptionOrNull()?.let { latestResult.value(Result.failure(it)) }
        }
    }
}

internal object SubtitleFontResolver {
    private val activeDir: Path by lazy { DesktopStorage.cacheDir.resolve("subtitle-font-active") }

    /**
     * Last activation, keyed by the stored font's (id, size, mtime). Style applies
     * happen on every controls show/hide (lift-subtitles) and track change, so
     * re-reading/parsing/rewriting a multi-MB font on each one is pure churn
     * during playback; a stat is all a repeat apply needs. A null [family]
     * caches a parse failure the same way.
     */
    private data class CachedActivation(
        val id: String,
        val size: Long,
        val modifiedMillis: Long,
        val family: String?,
        val extension: String = "ttf",
    )

    private var cachedActivation: CachedActivation? = null

    fun mpvFontName(id: String): String = when (id) {
        "serif" -> "serif"
        "mono" -> "monospace"
        "default", "sans" -> "sans-serif"
        else -> activate(id) ?: "sans-serif"
    }

    fun fontsDir(): String = activeDir.takeIf(Files::isDirectory)?.toString().orEmpty()

    @Synchronized
    private fun activate(id: String): String? =
        // Font IO must never propagate into style apply / playback.
        runCatching { activateUnchecked(id) }.getOrNull()

    private fun activateUnchecked(id: String): String? {
        if (!id.matches(Regex("custom-[a-f0-9-]{36}"))) return null
        val stamp = SubtitleFontStorage.stamp(id) ?: run {
            if (cachedActivation?.id == id) cachedActivation = null
            return null
        }
        cachedActivation?.takeIf {
            it.id == id && it.size == stamp.first && it.modifiedMillis == stamp.second
        }?.let { cached ->
            // Family known; only re-materialise if the active copy vanished
            // (cache dir cleared) since activation.
            val cachedFile = activeDir.resolve("$id.${cached.extension}")
            if (cached.family == null || isActiveCopyCurrent(cachedFile, stamp.first)) {
                return cached.family
            }
        }
        val bytes = SubtitleFontStorage.read(id) ?: return null
        val family = familyName(bytes)
        // Preserve the container: an OTF (OTTO/CFF) written as .ttf can be
        // rejected or misread by fontconfig/libass.
        val extension = if (bytes.size >= 4 &&
            String(bytes, 0, 4, Charsets.US_ASCII) == "OTTO"
        ) {
            "otf"
        } else {
            "ttf"
        }
        val activeFile = activeDir.resolve("$id.$extension")
        if (family != null && !isActiveCopyCurrent(activeFile, bytes.size.toLong())) {
            // Stable per-id filename, written once: ids are UUIDs and a font's
            // bytes never change under an id (re-import mints a new id), so an
            // existing same-size copy is the same font. Other fonts' copies are
            // left in place for libass to pick from by family name instead of
            // clearing the directory (and the file sub-fonts-dir points at) on
            // every apply. Temp + move avoids libass seeing a partial file.
            Files.createDirectories(activeDir)
            val temporary = activeDir.resolve("$id.$extension.tmp")
            Files.write(temporary, bytes)
            Files.move(temporary, activeFile, StandardCopyOption.REPLACE_EXISTING)
        }
        cachedActivation = CachedActivation(id, stamp.first, stamp.second, family, extension)
        return family
    }

    private fun isActiveCopyCurrent(activeFile: Path, expectedSize: Long): Boolean =
        Files.isRegularFile(activeFile) && Files.size(activeFile) == expectedSize

    private fun familyName(bytes: ByteArray): String? = runCatching {
        fun u16(offset: Int) = ((bytes[offset].toInt() and 255) shl 8) or (bytes[offset + 1].toInt() and 255)
        fun u32(offset: Int) = (u16(offset) shl 16) or u16(offset + 2)
        val tableCount = u16(4)
        val nameTable = (0 until tableCount)
            .map { 12 + it * 16 }
            .first { String(bytes, it, 4, Charsets.US_ASCII) == "name" }
            .let { u32(it + 8) }
        val count = u16(nameTable + 2)
        val strings = nameTable + u16(nameTable + 4)
        val records = (0 until count).map { nameTable + 6 + it * 12 }
        fun read(nameId: Int): String? = records
            .filter { u16(it + 6) == nameId }
            .sortedBy { if (u16(it) == 3) 0 else 1 }
            .firstNotNullOfOrNull { record ->
                val length = u16(record + 8)
                val offset = strings + u16(record + 10)
                val charset = if (u16(record) == 3 || u16(record) == 0) Charsets.UTF_16BE else Charsets.ISO_8859_1
                String(bytes, offset, length, charset).takeIf { it.isNotBlank() }
            }
        read(16) ?: read(1)
    }.getOrNull()
}
