package com.nuvio.app.features.downloads

import java.io.File
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption

/**
 * Desktop offline-subtitle storage: a `<video>.subtitles` directory beside
 * the downloaded file.
 *
 * Safety (this runs on playback entry and during download completion):
 * - Malformed or authority/UNC `file:` URIs resolve via [Paths.get] inside
 *   runCatching instead of `File(URI(...))` throwing out of the
 *   constructor; an unresolvable URI degrades to no local subtitles.
 * - A planted symlink at the directory or at a track/manifest file is
 *   refused: writes never follow it into its target, and [remove]
 *   deletes the link itself, never the target tree.
 * - Writes are atomic (temp file in the same directory + rename), so a
 *   crash mid-write cannot corrupt the manifest.
 * - Invalid/tampered manifest file names return null instead of throwing.
 */
internal actual class DownloadSubtitleStorage actual constructor(localVideoUri: String) {
    private val directory: Path? = runCatching {
        val videoPath = Paths.get(URI(localVideoUri))
        videoPath.resolveSibling(videoPath.fileName.toString() + ".subtitles")
    }.getOrNull()

    actual fun read(fileName: String): String? = runCatching {
        val file = confinedFile(fileName) ?: return null
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null
        Files.readString(file, Charsets.UTF_8)
    }.getOrNull()

    actual fun write(fileName: String, text: String) {
        val dir = directory ?: error("Cannot resolve subtitle directory")
        check(!Files.isSymbolicLink(dir)) { "Refusing symlinked subtitle directory" }
        Files.createDirectories(dir)
        check(!Files.isSymbolicLink(dir)) { "Refusing symlinked subtitle directory" }
        val target = confinedFile(fileName) ?: error("Invalid subtitle file name")
        check(!Files.isSymbolicLink(target)) { "Refusing symlinked subtitle file" }
        val temp = Files.createTempFile(dir, ".subtitle-", ".tmp")
        try {
            Files.writeString(temp, text, Charsets.UTF_8)
            try {
                Files.move(
                    temp,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (error: AtomicMoveNotSupportedException) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(temp) }
        }
    }

    actual fun localFileUri(fileName: String): String? = runCatching {
        val file = confinedFile(fileName) ?: return null
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null
        file.toUri().toString()
    }.getOrNull()

    actual fun remove() {
        val dir = directory ?: return
        runCatching {
            if (Files.isSymbolicLink(dir) || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                // Link (or stray file): delete only the entry itself,
                // never follow it into a target tree.
                Files.deleteIfExists(dir)
                return
            }
            // Delete the tree without following symlinks: a planted
            // link inside is unlinked, its target untouched. Nested
            // directories (tampered manifest) go too, deepest first.
            Files.walk(dir).use { stream ->
                stream.sorted(Comparator.reverseOrder()).forEach { entry ->
                    runCatching { Files.deleteIfExists(entry) }
                }
            }
        }
    }

    /** Bare file name directly inside [directory], or null if invalid. */
    private fun confinedFile(fileName: String): Path? {
        val dir = directory ?: return null
        if (fileName.isBlank() || fileName == "." || fileName == "..") return null
        // Both separators and drive/UNC colon on every OS: File.name
        // alone lets a backslash name through on POSIX, which becomes
        // a traversal when the folder is later used on Windows.
        if ('/' in fileName || '\\' in fileName || ':' in fileName ||
            '\u0000' in fileName
        ) {
            return null
        }
        if (File(fileName).name != fileName) return null
        val resolved = dir.resolve(fileName).normalize()
        return resolved.takeIf { it.parent == dir.normalize() }
    }
}
