package com.nuvio.app.core.storage

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSNumber
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

@OptIn(ExperimentalForeignApi::class)
internal actual object AppFileCache {
    private val root = "${NSHomeDirectory()}/Library/Caches/NuvioFileCache"

    /** Resolves [path] inside the cache root, rejecting `..` escapes. */
    private fun resolve(path: String): String? {
        if (path.isBlank() || path.startsWith("/")) return null
        val segments = mutableListOf<String>()
        for (segment in path.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (segments.isEmpty()) return null else segments.removeAt(segments.lastIndex)
                else -> segments += segment
            }
        }
        if (segments.isEmpty()) return null
        return root + "/" + segments.joinToString("/")
    }

    actual fun read(path: String): String? = read(path, Long.MAX_VALUE)

    actual fun read(path: String, maxBytes: Long): String? {
        val target = resolve(path) ?: return null
        // Size checked from file attributes before contents are loaded,
        // so an oversized cache file never becomes resident.
        val attributes = NSFileManager.defaultManager.attributesOfItemAtPath(target, null)
            ?: return null
        val size = (attributes[NSFileSize] as? NSNumber)?.longLongValue ?: return null
        if (size <= 0L || size > maxBytes) return null
        return NSString.stringWithContentsOfFile(target, NSUTF8StringEncoding, null)
    }

    actual fun write(path: String, payload: String): Boolean {
        val target = resolve(path) ?: return false
        NSFileManager.defaultManager.createDirectoryAtPath(target.substringBeforeLast('/'), true, null, null)
        return NSString.create(string = payload).writeToFile(target, true, NSUTF8StringEncoding, null)
    }

    actual fun delete(path: String): Boolean {
        val target = resolve(path) ?: return false
        return NSFileManager.defaultManager.removeItemAtPath(target, null)
    }

    actual fun clear() {
        NSFileManager.defaultManager.removeItemAtPath(root, null)
    }
}
