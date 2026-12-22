package com.nuvio.app.features.watching.domain

import com.nuvio.app.core.storage.DesktopStorage

internal actual object WatchedThresholdStorage {
    private const val percentKey = "watched_threshold_percent"

    private val store by lazy { DesktopStorage.store("nuvio_watched_threshold") }

    actual val isReady: Boolean = true

    actual fun load(): Int? = runCatching { store.getInt(percentKey) }.getOrNull()

    actual fun save(value: Int) {
        runCatching { store.putInt(percentKey, value) }
    }
}
