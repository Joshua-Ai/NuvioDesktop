package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.staticCompositionLocalOf
import com.nuvio.app.features.settings.ThemeSettingsRepository

internal val LocalShowCatalogAccentState = staticCompositionLocalOf<State<Boolean>?> { null }

@Composable
internal fun rememberShowCatalogAccentEnabled(): Boolean {
    val shared = LocalShowCatalogAccentState.current
    if (shared != null) return shared.value
    return ThemeSettingsRepository.showCatalogAccentEnabled.collectAsState().value
}
