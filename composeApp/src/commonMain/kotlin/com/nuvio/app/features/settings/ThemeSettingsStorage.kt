package com.nuvio.app.features.settings

import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.serialization.json.JsonObject

internal expect object ThemeSettingsStorage {
    fun loadSelectedTheme(profileId: Int = ProfileRepository.activeProfileId): String?
    fun saveSelectedTheme(themeName: String)
    fun loadCustomThemeColors(profileId: Int = ProfileRepository.activeProfileId): String?
    fun saveCustomThemeColors(colors: String)
    fun loadAmoledEnabled(): Boolean?
    fun saveAmoledEnabled(enabled: Boolean)
    fun loadLiquidGlassNativeTabBarEnabled(): Boolean?
    fun saveLiquidGlassNativeTabBarEnabled(enabled: Boolean)
    fun loadShowCatalogAccentEnabled(): Boolean?
    fun saveShowCatalogAccentEnabled(enabled: Boolean)
    fun loadDynamicArtworkBackgroundEnabled(): Boolean?
    fun saveDynamicArtworkBackgroundEnabled(enabled: Boolean)
    fun loadDesktopNavigationLayout(): String?
    fun saveDesktopNavigationLayout(layoutName: String)
    fun loadSelectedAppLanguage(): String?
    fun saveSelectedAppLanguage(languageCode: String)
    fun applySelectedAppLanguage(languageCode: String)
    fun loadNavBarStyle(): String?
    fun saveNavBarStyle(styleKey: String)
    fun loadNavBarGlowEnabled(): Boolean?
    fun saveNavBarGlowEnabled(enabled: Boolean)
    // Enhanced nav default icon colour: device-local (not in sync payload).
    fun loadNavBarDefaultIconColorEnabled(): Boolean?
    fun saveNavBarDefaultIconColorEnabled(enabled: Boolean)
    fun loadNavBarDefaultIconColor(): String?
    fun saveNavBarDefaultIconColor(color: String)
    fun exportToSyncPayload(): JsonObject
    fun replaceFromSyncPayload(payload: JsonObject)
}
