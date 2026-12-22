package com.nuvio.app.features.settings

import com.nuvio.app.core.storage.DesktopStorage
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Desktop actual for the Profile Insights title-facts disk cache.
 * Public catalog metadata shared across profiles, kept in the platform cache
 * directory (see [DesktopStorage.cacheDir]) so it can be evicted freely.
 * Blocking I/O: call off the main thread (the store already does).
 */
internal actual object ProfileTitleFactsStorage {
    private val file by lazy {
        DesktopStorage.cacheDir.resolve("profile_insight").resolve("title_facts.json")
    }

    actual fun load(): String? = runCatching {
        val target = file
        if (!Files.isRegularFile(target) || Files.size(target) == 0L) {
            null
        } else {
            Files.readString(target)
        }
    }.getOrNull()

    actual fun save(payload: String) {
        runCatching {
            val target = file
            val directory = target.parent ?: return
            Files.createDirectories(directory)
            val temporary = directory.resolve(".${target.fileName}.tmp")
            Files.writeString(temporary, payload)
            runCatching {
                Files.move(
                    temporary,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }.getOrElse {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }
}
