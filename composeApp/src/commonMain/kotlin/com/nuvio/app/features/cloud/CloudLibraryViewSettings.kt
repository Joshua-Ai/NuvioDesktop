package com.nuvio.app.features.cloud

import com.nuvio.app.core.storage.AppFileCache
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.features.profiles.MAX_PROFILES
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object CloudLibraryViewSettings {
    // Per-profile like the rest of the cloud library state.
    private fun path(): String = path(ProfileRepository.activeProfileId)

    private fun path(profileId: Int): String =
        "cloud_library/${ProfileScopedKey.of("view_mode", profileId)}.txt"
    private val _posterMode = MutableStateFlow(true)
    private var loadedProfileId: Int? = null

    val posterMode: StateFlow<Boolean>
        get() {
            ensureLoaded()
            return _posterMode.asStateFlow()
        }

    private fun ensureLoaded() {
        val profileId = ProfileRepository.activeProfileId
        if (loadedProfileId == profileId) return
        loadedProfileId = profileId
        _posterMode.value = runCatching { AppFileCache.read(path())?.trim() }.getOrNull() != "list"
    }

    /** Profile-deletion hook: delete that profile's view mode. */
    fun removeProfile(profileId: Int) {
        if (profileId == loadedProfileId || profileId == ProfileRepository.activeProfileId) {
            loadedProfileId = null
            _posterMode.value = true
        }
        runCatching { AppFileCache.delete(path(profileId)) }
    }

    /** Account-wipe hook: every profile's view mode, not just active. */
    fun clearLocalState() {
        loadedProfileId = null
        _posterMode.value = true
        (1..MAX_PROFILES).forEach { profileId ->
            runCatching { AppFileCache.delete(path(profileId)) }
        }
        runCatching { AppFileCache.delete("cloud_library/view_mode.txt") }
    }

    fun toggle() {
        ensureLoaded()
        val next = !_posterMode.value
        _posterMode.value = next
        runCatching { AppFileCache.write(path(), if (next) "poster" else "list") }
    }
}
