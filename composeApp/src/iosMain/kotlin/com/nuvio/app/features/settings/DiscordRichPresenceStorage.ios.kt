package com.nuvio.app.features.settings

internal actual object DiscordRichPresencePlatform {
    actual val isSupported: Boolean = false
}

internal actual object DiscordRichPresenceStorage {
    actual fun loadEnabled(): Boolean? = null
    actual fun saveEnabled(enabled: Boolean) = Unit
    actual fun loadSettings(): String? = null
    actual fun saveSettings(payload: String) = Unit
}
