package com.nuvio.app.core.storage

/**
 * Small on-disk file cache (OS cache location; a miss is always normal).
 *
 * [write] returns false when the payload was not stored (e.g. larger
 * than the cache cap) so callers are not silently left re-creating the
 * data on every launch. [delete] removes one entry and [clear] removes
 * the whole cache — account wipe must call [clear] (directly or via
 * `CloudLibraryRepository.clearLocalState`) so cloud library / metadata
 * files do not survive logout in the cache directory.
 */
internal expect object AppFileCache {
    fun read(path: String): String?

    /**
     * Like [read], but returns null without loading the file into memory
     * when it is larger than [maxBytes]: the size is checked before/during
     * the read, never after the whole payload is already resident.
     */
    fun read(path: String, maxBytes: Long): String?
    fun write(path: String, payload: String): Boolean
    fun delete(path: String): Boolean
    fun clear()
}
