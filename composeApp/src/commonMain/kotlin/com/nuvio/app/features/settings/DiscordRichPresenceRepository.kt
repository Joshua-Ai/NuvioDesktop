package com.nuvio.app.features.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Discord activity types supported by the desktop IPC SET_ACTIVITY payload. */
internal enum class DiscordActivityType(val value: Int) {
    Watching(3),
    Playing(0),
    Listening(2),
    Competing(5),
    ;

    companion object {
        fun fromValue(value: Int): DiscordActivityType =
            entries.firstOrNull { it.value == value } ?: Watching
    }
}

/**
 * Display granularity for Discord Rich Presence, mirroring the NuvioMobile-Enhanced
 * options that the desktop IPC transport can honor. The mobile gateway-only options
 * (account status, token login, custom application id) are intentionally not ported:
 * desktop presence goes through the local Discord IPC pipe. Presence is also never
 * published while Private viewing is on (enforced where the player publishes its
 * presence snapshot).
 */
@Serializable
internal data class DiscordRichPresenceSettings(
    @SerialName("activity_type")
    val activityType: Int = DiscordActivityType.Watching.value,
    // Desktop historically always put the media title in the activity name; keep that
    // as the default instead of Enhanced's opt-in.
    @SerialName("show_title_as_name")
    val showTitleAsName: Boolean = true,
    @SerialName("show_poster")
    val showPoster: Boolean = true,
    @SerialName("show_playback_state")
    val showPlaybackState: Boolean = true,
    @SerialName("show_timestamps")
    val showTimestamps: Boolean = true,
    @SerialName("show_imdb_button")
    val showImdbButton: Boolean = true,
    // Enhanced parity (swarm3/discord.md C1): clear presence while paused
    // instead of showing the paused title.
    @SerialName("hide_on_pause")
    val hideOnPause: Boolean = false,
)

internal object DiscordRichPresenceRepository {
    val isSupported: Boolean
        get() = DiscordRichPresencePlatform.isSupported

    private val json = Json { ignoreUnknownKeys = true }

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _settings = MutableStateFlow(DiscordRichPresenceSettings())
    val settings: StateFlow<DiscordRichPresenceSettings> = _settings.asStateFlow()

    private var hasLoaded = false

    fun ensureLoaded() {
        if (hasLoaded) return
        hasLoaded = true
        _enabled.value = DiscordRichPresenceStorage.loadEnabled() ?: false
        _settings.value = DiscordRichPresenceStorage.loadSettings()
            ?.let { payload ->
                runCatching { json.decodeFromString<DiscordRichPresenceSettings>(payload) }.getOrNull()
            }
            ?: DiscordRichPresenceSettings()
    }

    fun setEnabled(enabled: Boolean) {
        ensureLoaded()
        if (_enabled.value == enabled) return
        _enabled.value = enabled
        DiscordRichPresenceStorage.saveEnabled(enabled)
    }

    fun setActivityType(type: DiscordActivityType) = updateSettings { it.copy(activityType = type.value) }

    fun setShowTitleAsName(enabled: Boolean) = updateSettings { it.copy(showTitleAsName = enabled) }

    fun setShowPoster(enabled: Boolean) = updateSettings { it.copy(showPoster = enabled) }

    fun setShowPlaybackState(enabled: Boolean) = updateSettings { it.copy(showPlaybackState = enabled) }

    fun setShowTimestamps(enabled: Boolean) = updateSettings { it.copy(showTimestamps = enabled) }

    fun setShowImdbButton(enabled: Boolean) = updateSettings { it.copy(showImdbButton = enabled) }

    fun setHideOnPause(enabled: Boolean) = updateSettings { it.copy(hideOnPause = enabled) }

    private fun updateSettings(transform: (DiscordRichPresenceSettings) -> DiscordRichPresenceSettings) {
        ensureLoaded()
        val updated = transform(_settings.value)
        if (updated == _settings.value) return
        _settings.value = updated
        DiscordRichPresenceStorage.saveSettings(json.encodeToString(updated))
    }
}
