package com.nuvio.app.core.storage

import android.content.Context
import java.io.File
import java.util.UUID

internal actual object AppFileCache {
    private const val directoryName = "nuvio_file_cache"
    private const val MaxPayloadBytes = 64L * 1024 * 1024

    @Volatile
    private var root: File? = null

    fun initialize(context: Context) {
        root = context.cacheDir.resolve(directoryName)
    }

    /** Resolves [path] inside the cache root, rejecting `..` escapes. */
    private fun resolve(path: String): File? {
        val rootFile = root ?: return null
        val rootPath = rootFile.canonicalFile
        val target = File(rootPath, path).canonicalFile
        return target.takeIf { it.path.startsWith(rootPath.path + File.separator) }
    }

    actual fun read(path: String): String? = read(path, MaxPayloadBytes)

    actual fun read(path: String, maxBytes: Long): String? =
        resolve(path)
            // Length checked before reading: an oversized file is never
            // loaded into memory just to be rejected afterwards.
            ?.takeIf { it.isFile && it.length() in 1..minOf(MaxPayloadBytes, maxBytes) }
            ?.let { runCatching { it.readText() }.getOrNull() }

    actual fun write(path: String, payload: String): Boolean {
        val target = resolve(path) ?: return false
        if (payload.encodeToByteArray().size.toLong() > MaxPayloadBytes) return false
        return runCatching {
            val directory = target.parentFile ?: return@runCatching false
            directory.mkdirs()
            // Unique temp name: concurrent writes to the same path must
            // not race on one shared `.tmp` file.
            val temporary = directory.resolve(".${target.name}.${UUID.randomUUID()}.tmp")
            try {
                temporary.writeText(payload)
                if (!temporary.renameTo(target)) {
                    temporary.copyTo(target, overwrite = true)
                }
            } finally {
                temporary.delete()
            }
            true
        }.getOrDefault(false)
    }

    actual fun delete(path: String): Boolean =
        resolve(path)?.let { runCatching { it.delete() }.getOrDefault(false) } ?: false

    actual fun clear() {
        root?.let { runCatching { it.deleteRecursively() } }
    }
}
