package com.nuvio.app.features.streams

import com.nuvio.app.features.player.PlayerSettingsUiState

object StreamAutoPlayPolicy {
    /**
     * Smart auto-play is on (lazy-load safe). Player next-episode auto-play
     * and source fallback must treat MANUAL + smart as auto-selecting, the
     * same way the initial stream load does; [StreamAutoPlaySelector] then
     * returns candidates in smart-ranked order.
     */
    fun isSmartAutoPlayEnabled(): Boolean =
        SmartStreamSettingsRepository.isSmartAutoPlayEnabled()

    fun isEffectivelyEnabled(settings: PlayerSettingsUiState): Boolean {
        if (SmartStreamSettingsRepository.isSmartAutoPlayEnabled()) return true
        if (settings.streamReuseLastLinkEnabled) return true
        if (settings.streamAutoPlayReuseBingeGroup && settings.streamAutoPlayPreferBingeGroup) return true

        return when (settings.streamAutoPlayMode) {
            StreamAutoPlayMode.MANUAL -> false
            StreamAutoPlayMode.FIRST_STREAM -> true
            StreamAutoPlayMode.REGEX_MATCH -> isRegexSelectionConfigured(settings.streamAutoPlayRegex)
        }
    }

    fun isRegexSelectionConfigured(regexPattern: String): Boolean {
        val pattern = regexPattern.trim()
        if (pattern.isEmpty() || !pattern.any { it.isLetterOrDigit() }) return false
        return runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.isSuccess
    }
}
