package com.nuvio.app.features.trakt

import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object TraktCommentsSettings {
    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private var hasLoaded = false

    fun ensureLoaded() {
        if (hasLoaded) return
        loadFromDisk()
    }

    fun onProfileChanged() {
        loadFromDisk()
    }

    /**
     * Profile deletion: erase [profileId]'s stored flag whether or not it
     * is active, so a recreated index does not inherit it.
     */
    fun removeProfileData(profileId: Int) {
        TraktCommentsStorage.removeProfile(profileId)
        if (ProfileRepository.activeProfileId == profileId) {
            clearLocalState()
        }
    }

    /** Account wipe: drop the in-memory latch/value for the next account. */
    fun clearLocalState() {
        hasLoaded = false
        _enabled.value = true
    }

    fun setEnabled(value: Boolean) {
        ensureLoaded()
        if (_enabled.value == value) return
        _enabled.value = value
        TraktCommentsStorage.saveEnabled(value)
    }

    private fun loadFromDisk() {
        hasLoaded = true
        _enabled.value = TraktCommentsStorage.loadEnabled() ?: true
    }
}
