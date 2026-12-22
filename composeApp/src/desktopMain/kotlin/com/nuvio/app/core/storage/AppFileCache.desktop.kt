package com.nuvio.app.core.storage

import co.touchlab.kermit.Logger
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Comparator
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile

/**
 * Desktop [AppFileCache] over [DesktopStorage.cacheDir] (the OS cache
 * location, so the OS may purge it; callers must treat a miss as normal).
 *
 * Size-capped: after each write the oldest files are evicted until the
 * cache fits the cap, which is smaller in performance mode (low-end
 * hardware such as a Surface Go 2). A single payload larger than the cap
 * is not stored at all rather than evicting everything else; [write]
 * reports that instead of failing silently. Eviction prefers large old
 * files (LiveTV EPG, home snapshots) over small ones (view-mode
 * preference, manual fix-match metadata), so bulk caches cannot evict
 * small critical state first.
 *
 * Writes use unique temp files under a per-path striped lock, so
 * concurrent writers to the same path cannot race on one `.tmp` file.
 * The tracked total size avoids walking the whole cache tree on every
 * write (only the first write / an over-cap total walks).
 */
internal actual object AppFileCache {
    private const val DirectoryName = "nuvio_file_cache"
    private const val NormalCapBytes = 64L * 1024 * 1024
    private const val PerformanceCapBytes = 16L * 1024 * 1024

    /** Files at or below this size are evicted only after larger files. */
    private const val SmallFileBytes = 1024L * 1024

    private val log = Logger.withTag("AppFileCache")

    // Striped locks: same path always maps to the same stripe.
    // ReentrantLock so eviction can tryLock other stripes instead of
    // deadlocking against a concurrent writer holding one of them.
    private val locks = Array(16) { ReentrantLock() }
    private fun lockFor(path: String): ReentrantLock =
        locks[(path.hashCode() and Int.MAX_VALUE) % locks.size]

    private inline fun <T> withPathLock(path: String, block: () -> T): T {
        val lock = lockFor(path)
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    private val root: Path
        get() = DesktopStorage.cacheDir.resolve(DirectoryName)

    // Approximate total size, -1 = unknown (walk on next write). Guarded
    // by totalLock; kept in sync by write/delete/clear/eviction.
    private val totalLock = Any()
    private var trackedTotalBytes = -1L

    private fun capBytes(): Long =
        if (runCatching { PerformanceSettingsRepository.isEnabled }.getOrDefault(false)) {
            PerformanceCapBytes
        } else {
            NormalCapBytes
        }

    /** Resolves [path] inside the cache root, rejecting `..` escapes. */
    private fun resolve(path: String): Path? {
        val rootPath = root.toAbsolutePath().normalize()
        val target = rootPath.resolve(path).normalize()
        return target.takeIf { it.startsWith(rootPath) && it != rootPath }
    }

    actual fun read(path: String): String? = read(path, capBytes())

    actual fun read(path: String, maxBytes: Long): String? = runCatching {
        val target = resolve(path) ?: return null
        if (!target.isRegularFile()) return null
        // Size checked from file metadata before any bytes are read.
        val size = target.fileSize()
        if (size <= 0L || size > minOf(capBytes(), maxBytes)) return null
        Files.readString(target)
    }.getOrNull()

    actual fun write(path: String, payload: String): Boolean = withPathLock(path) {
        runCatching {
            val target = resolve(path) ?: return@runCatching false
            val bytes = payload.encodeToByteArray()
            if (bytes.size.toLong() > capBytes()) {
                log.w { "not caching $path: ${bytes.size} bytes exceeds the cache cap" }
                return@runCatching false
            }
            val directory = target.parent ?: return@runCatching false
            Files.createDirectories(directory)
            val previousSize = if (target.isRegularFile()) {
                runCatching { target.fileSize() }.getOrDefault(0L)
            } else {
                0L
            }
            val temporary = directory.resolve(".${target.fileName}.${UUID.randomUUID()}.tmp")
            try {
                Files.write(temporary, bytes)
                try {
                    Files.move(
                        temporary,
                        target,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                runCatching { Files.deleteIfExists(temporary) }
            }
            adjustTrackedTotal(bytes.size.toLong() - previousSize)
            evictOverCap(keep = target)
            true
        }.getOrDefault(false)
    }

    actual fun delete(path: String): Boolean = withPathLock(path) {
        runCatching {
            val target = resolve(path) ?: return@runCatching false
            val size = if (target.isRegularFile()) {
                runCatching { target.fileSize() }.getOrDefault(0L)
            } else {
                0L
            }
            val deleted = Files.deleteIfExists(target)
            if (deleted) adjustTrackedTotal(-size)
            deleted
        }.getOrDefault(false)
    }

    /** Deletes the whole cache directory (account wipe). */
    actual fun clear() {
        // Take every stripe so no write is in flight while deleting.
        synchronizedAllLocks {
            runCatching {
                val rootPath = root.toAbsolutePath().normalize()
                if (Files.isDirectory(rootPath)) {
                    Files.walk(rootPath).use { stream ->
                        stream.sorted(Comparator.reverseOrder())
                            .forEach { path -> runCatching { Files.deleteIfExists(path) } }
                    }
                }
            }
            synchronized(totalLock) { trackedTotalBytes = 0L }
        }
    }

    private fun synchronizedAllLocks(block: () -> Unit) {
        fun acquire(index: Int) {
            if (index >= locks.size) {
                block()
            } else {
                locks[index].lock()
                try {
                    acquire(index + 1)
                } finally {
                    locks[index].unlock()
                }
            }
        }
        acquire(0)
    }

    private fun adjustTrackedTotal(delta: Long) {
        synchronized(totalLock) {
            if (trackedTotalBytes >= 0) {
                trackedTotalBytes = (trackedTotalBytes + delta).coerceAtLeast(0L)
            }
        }
    }

    private fun evictOverCap(keep: Path) {
        val cap = capBytes()
        synchronized(totalLock) {
            if (trackedTotalBytes in 0..cap) return
        }
        val rootPath = root.toAbsolutePath().normalize()
        if (!Files.isDirectory(rootPath)) {
            synchronized(totalLock) { trackedTotalBytes = 0L }
            return
        }
        val files = Files.walk(rootPath).use { stream ->
            stream.filter { it.isRegularFile() }.toList()
        }
        var total = files.sumOf { runCatching { it.fileSize() }.getOrDefault(0L) }
        if (total > cap) {
            // Large files first (oldest among them), then small files
            // (oldest first); never evict the file just written.
            val candidates = files
                .filter { it != keep }
                .map { file ->
                    Triple(
                        file,
                        runCatching { file.fileSize() }.getOrDefault(0L),
                        runCatching { Files.getLastModifiedTime(file).toMillis() }.getOrDefault(0L),
                    )
                }
                .sortedWith(
                    compareBy<Triple<Path, Long, Long>> { if (it.second > SmallFileBytes) 0 else 1 }
                        .thenBy { it.third },
                )
            for ((file, size, _) in candidates) {
                if (total <= cap) break
                // Serialize with a concurrent writer to the same path.
                val relative = rootPath.relativize(file).toString()
                val lock = lockFor(relative)
                // Skip files a concurrent writer holds; the next write
                // re-checks the cap. tryLock also avoids stripe-order
                // deadlock between two evicting writers.
                val deleted = if (lock.tryLock()) {
                    try {
                        runCatching { Files.deleteIfExists(file) }.getOrDefault(false)
                    } finally {
                        lock.unlock()
                    }
                } else {
                    false
                }
                if (deleted) total -= size
            }
        }
        synchronized(totalLock) { trackedTotalBytes = total }
    }
}
