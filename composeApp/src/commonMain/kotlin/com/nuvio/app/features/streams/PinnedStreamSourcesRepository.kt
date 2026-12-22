package com.nuvio.app.features.streams

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex

object PinnedStreamSourcesRepository {
    private const val SEPARATOR = "\n"

    private val _pinnedSourceIds = MutableStateFlow<List<String>>(emptyList())
    val pinnedSourceIds: StateFlow<List<String>> = _pinnedSourceIds.asStateFlow()

    @Volatile
    private var hasLoaded = false

    // Same first-load race guard as SmartStreamSettingsRepository.
    private val loadMutex = Mutex()

    fun ensureLoaded() {
        if (hasLoaded) return
        if (!loadMutex.tryLock()) return
        try {
            if (!hasLoaded) loadFromDisk()
        } finally {
            loadMutex.unlock()
        }
    }

    fun onProfileChanged() {
        if (!loadMutex.tryLock()) {
            // A load is in flight for the previous profile; force a reload
            // on the next ensureLoaded instead of racing it.
            hasLoaded = false
            return
        }
        try {
            loadFromDisk()
        } finally {
            loadMutex.unlock()
        }
    }

    fun clearLocalState() {
        hasLoaded = false
        _pinnedSourceIds.value = emptyList()
    }

    /** Profile-deletion hook for the active profile: erase stored pins. */
    fun removeStoredForActiveProfile() {
        ensureLoaded()
        persist(emptyList())
        _pinnedSourceIds.value = emptyList()
    }

    /**
     * Erase one profile's stored pins by index (profile deletion of a
     * non-active profile), so a recreated profile reusing the index
     * does not inherit them. Call from
     * ProfileRepository.removeLocalProfileData unconditionally.
     */
    fun removeStored(profileId: Int) {
        runCatching { StreamBadgeSettingsStorage.removePinnedStreamSources(profileId) }
    }

    fun sourceKeyFor(addonId: String, sourceName: String?): String {
        val source = sourceName?.trim()?.takeIf { it.isNotEmpty() }
        return if (source == null) addonId else "$addonId|$source"
    }

    fun sourceKeyFor(stream: StreamItem): String =
        sourceKeyFor(addonId = stream.addonId, sourceName = stream.sourceName)

    fun isPinned(sourceKey: String): Boolean = sourceKey in _pinnedSourceIds.value

    fun setPinned(sourceKey: String, pinned: Boolean) {
        val normalized = sourceKey.trim()
        if (normalized.isEmpty()) return
        ensureLoaded()
        val current = _pinnedSourceIds.value
        val updated = when {
            pinned && normalized in current -> return
            pinned -> current + normalized
            else -> current.filterNot { it == normalized }
        }
        if (updated == current) return
        persist(updated)
        _pinnedSourceIds.value = updated
    }

    fun toggle(sourceKey: String) {
        setPinned(sourceKey, !isPinned(sourceKey))
    }

    private fun loadFromDisk() {
        // Mark loaded only after a successful read so a storage failure
        // retries on the next ensureLoaded instead of sticking empty.
        val stored = runCatching { StreamBadgeSettingsStorage.loadPinnedStreamSources() }
        if (stored.isFailure) {
            hasLoaded = false
            return
        }
        _pinnedSourceIds.value = stored.getOrNull()
            ?.split(SEPARATOR)
            ?.map(String::trim)
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            .orEmpty()
        hasLoaded = true
    }

    private fun persist(ids: List<String>) {
        StreamBadgeSettingsStorage.savePinnedStreamSources(ids.joinToString(SEPARATOR))
    }
}
