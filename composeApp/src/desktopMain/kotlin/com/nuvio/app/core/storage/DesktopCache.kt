package com.nuvio.app.core.storage

import java.net.JarURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal object DesktopCache {
    fun installVersionedFiles(namespace: String, files: Map<String, ByteArray>): Path {
        require(files.isNotEmpty())
        val directory = versionedDirectory(namespace, files)
        files.forEach { (relativePath, bytes) ->
            writeIfChanged(resolveTarget(directory, relativePath), bytes)
        }
        pruneOtherVersions(namespace, directory)
        return directory
    }

    fun installVersionedResources(namespace: String, resources: Map<String, URL>): Path {
        require(resources.isNotEmpty())
        val stamps = resources.mapValues { (_, url) -> resourceStamp(url) }
        val directory = versionedDirectory(
            namespace,
            stamps.mapValues { (_, stamp) -> stamp.toByteArray(Charsets.UTF_8) },
        )
        resources.forEach { (relativePath, url) ->
            val target = resolveTarget(directory, relativePath)
            // Verify size before skipping: a truncated/corrupted extraction
            // (disk-full, AV interference) previously persisted forever for
            // this content-hash directory. Size only, not CRC: re-reading
            // the ~110 MB libmpv payload every launch to checksum it would
            // punish low-end storage for a case size already catches.
            val expectedSize = stamps.getValue(relativePath).substringBefore(':').toLongOrNull()
            val intact = Files.isRegularFile(target) &&
                (expectedSize == null || expectedSize < 0 || Files.size(target) == expectedSize)
            if (!intact) {
                // Best effort when repairing in place: another running
                // instance may hold the DLL open, and failing startup is
                // worse than keeping the (already broken) copy this launch.
                runCatching {
                    url.openStream().use { input ->
                        writeAtomically(target) { pending -> Files.copy(input, pending, StandardCopyOption.REPLACE_EXISTING) }
                    }
                }.onFailure { if (!Files.exists(target)) throw it }
            }
        }
        pruneOtherVersions(namespace, directory)
        return directory
    }

    /**
     * Version directories are content addressed, so every desktop update installs a
     * new one. Without this the previous native player payload (~110 MB) and player
     * UI copies stayed on disk forever. Best effort: files still held open by another
     * instance are skipped, and the leftover directory is retried on the next launch.
     *
     * Pruning runs on a delayed, low-priority daemon thread, never on the caller's
     * thread: several installers run before the window exists (JNA, QuickJS), and
     * recursively deleting the previous ~110 MB payload there made the first launch
     * after an update take seconds on low-end storage (Surface Go 2). The delay
     * also keeps the delete from competing with first-frame rendering; if the app
     * exits first, the next launch retries, as before.
     */
    private fun pruneOtherVersions(namespace: String, keep: Path) {
        val cacheDir = DesktopStorage.cacheDir
        val root = cacheDir.resolve(namespace).normalize()
        if (!root.startsWith(cacheDir) || keep.parent != root) return
        Thread {
            runCatching { Thread.sleep(PRUNE_DELAY_MS) }
            pruneVersionDirectories(root, keep)
        }.apply {
            name = "nuvio-cache-prune"
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    private const val PRUNE_DELAY_MS = 10_000L

    private fun versionedDirectory(namespace: String, versionInputs: Map<String, ByteArray>): Path {
        require(namespace.isNotBlank())
        val digest = MessageDigest.getInstance("SHA-256")
        versionInputs.toSortedMap().forEach { (path, bytes) ->
            digest.update(path.toByteArray(Charsets.UTF_8))
            digest.update(0)
            digest.update(bytes)
        }
        val version = digest.digest().joinToString("") { byte -> "%02x".format(byte) }.take(24)
        val directory = DesktopStorage.cacheDir.resolve(namespace).resolve(version).normalize()
        require(directory.startsWith(DesktopStorage.cacheDir))
        return directory
    }

    private fun resolveTarget(directory: Path, relativePath: String): Path {
        val target = directory.resolve(relativePath).normalize()
        require(target.startsWith(directory))
        return target
    }

    private fun resourceStamp(url: URL): String =
        when (val connection = url.openConnection()) {
            is JarURLConnection -> connection.jarEntry.let { entry -> "${entry.size}:${entry.crc}" }
            else -> "${connection.contentLengthLong}:${connection.lastModified}"
        }

    private fun writeIfChanged(target: Path, bytes: ByteArray) {
        // The parent directory is content-addressed (its name is a hash of these
        // exact bytes) and installs are atomic, so an existing file of the right
        // size already holds these bytes. Reading it back to compare re-read the
        // whole payload (QuickJS library, player-UI fonts) on every launch.
        if (Files.isRegularFile(target) && Files.size(target) == bytes.size.toLong()) return
        writeAtomically(target) { pending -> Files.write(pending, bytes) }
    }

    internal fun writeAtomically(target: Path, write: (Path) -> Unit) {
        Files.createDirectories(target.parent)
        val pending = Files.createTempFile(target.parent, target.fileName.toString(), ".part")
        try {
            write(pending)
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
    }
}

internal fun pruneVersionDirectories(root: Path, keep: Path) {
    if (!Files.isDirectory(root)) return
    if (keep.parent != root) return
    val keepName = keep.fileName?.toString() ?: return
    runCatching {
        Files.newDirectoryStream(root).use { entries ->
            for (entry in entries) {
                if (entry.fileName.toString() == keepName) continue
                if (!Files.isDirectory(entry)) continue
                runCatching { entry.toFile().deleteRecursively() }
            }
        }
    }
}
