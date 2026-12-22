package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

/**
 * Night mode is a saved setting, not a per-session level: the engine follows it whether it is
 * changed in the player's audio panel or in Settings.
 */
@Composable
internal fun PlayerScreenRuntime.BindNightModeEffects() {
    val nightMode = playerSettingsUiState.nightMode
    LaunchedEffect(playerController, nightMode) {
        playerController?.setNightMode(nightMode)
    }
}

internal fun PlayerScreenRuntime.setNightMode(mode: NightMode) {
    PlayerSettingsRepository.setNightMode(mode)
    playerController?.setNightMode(mode)
}

/**
 * Anime4K follows the saved preset, except performance mode forces it off
 * (Surface Go 2-class GPUs cannot run the CNN chain at video rate) and,
 * like Enhanced, it only runs for anime content unless the device-local
 * all-media scope is on. Detection is re-evaluated for the current item
 * (video id + parent meta), so switching to non-anime clears the chain
 * instead of latching it on.
 */
@Composable
internal fun PlayerScreenRuntime.BindAnimeEnhancementEffects() {
    val presetIndex = playerSettingsUiState.animePresetIndex
    val allMedia = playerSettingsUiState.animeAllMedia
    val performanceEnabled by com.nuvio.app.features.settings.PerformanceSettingsRepository
        .effectiveEnabled.collectAsState()
    val meta = metaUiState.meta?.takeIf { it.id == parentMetaId } ?: playerMeta
    val genres = meta?.genres.orEmpty()
    val country = meta?.country
    val animeContent = parentMetaType.equals("anime", ignoreCase = true) ||
        isAnimeContent(activeVideoId, genres, country) ||
        isAnimeContent(parentMetaId, genres, country)
    LaunchedEffect(
        playerController,
        presetIndex,
        allMedia,
        performanceEnabled,
        animeContent,
        activeVideoId,
    ) {
        val effective = if (performanceEnabled || !(animeContent || allMedia)) 0 else presetIndex
        playerController?.setAnimePresetIndex(effective)
    }
}
