package com.nuvio.app.features.downloads

import com.nuvio.app.core.storage.DesktopStorage
import java.io.File
import java.net.URI
import java.nio.file.Paths

actual object DownloadsStoragePlatform {
    actual fun getDeviceStorageStats(): DeviceStorageStats {
        DownloadsSettingsRepository.ensureLoaded()
        // Mirror where transfers actually write: the custom directory
        // only when it exists and is writable (verbatim path, no trim;
        // file: URIs incl. UNC parsed via Paths), otherwise the
        // default downloads directory -- not the app-data root, whose
        // volume may differ.
        val customLocation = DownloadsSettingsRepository.downloadLocationUri.value
            ?.takeIf { it.isNotBlank() }
            ?.let { location ->
                runCatching {
                    if (location.startsWith("file:")) {
                        Paths.get(URI(location)).toFile()
                    } else {
                        File(location)
                    }
                }.getOrNull()
            }
            ?.takeIf { it.isAbsolute && it.isDirectory && it.canWrite() }
        val directory = customLocation
            ?: DesktopStorage.rootDir.resolve("downloads").toFile()
                .takeIf { it.isDirectory }
            ?: DesktopStorage.rootDir.toFile()
        return runCatching {
            DeviceStorageStats(
                totalBytes = directory.totalSpace.coerceAtLeast(0L),
                freeBytes = directory.usableSpace.coerceAtLeast(0L),
            )
        }.getOrElse { DeviceStorageStats(totalBytes = 0L, freeBytes = 0L) }
    }
}
