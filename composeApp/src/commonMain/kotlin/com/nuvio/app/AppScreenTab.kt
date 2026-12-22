package com.nuvio.app

import com.nuvio.app.core.ui.NativeNavigationTab

enum class AppScreenTab {
    Home,
    Search,
    Library,
    LiveTv,
    Settings,
    ;

    companion object {
        fun fromName(name: String): AppScreenTab =
            when (name.trim().lowercase()) {
                // Names used by the controller focus ids / deep links and by
                // the native tab bar (which calls Settings "Profile").
                "live_tv", "live-tv", "livetv" -> LiveTv
                "profile" -> Settings
                else -> entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) } ?: Home
            }

        /** Tabs actually present in navigation; Live TV only exists when configured. */
        fun visibleTabs(showLiveTv: Boolean): List<AppScreenTab> =
            if (showLiveTv) entries else entries.filter { it != LiveTv }
    }
}

/**
 * Tab reached by cycling [offset] steps (controller bumpers) through the
 * visible tabs. A selected-but-hidden tab (Live TV just turned off, before
 * the redirect to Home runs) cycles from Home instead of from index -1.
 */
internal fun AppScreenTab.cycledTab(showLiveTv: Boolean, offset: Int): AppScreenTab {
    val tabs = AppScreenTab.visibleTabs(showLiveTv)
    val index = tabs.indexOf(this).takeIf { it >= 0 } ?: tabs.indexOf(AppScreenTab.Home)
    return tabs[(index + offset).mod(tabs.size)]
}

/** Suffix of the controller focus ids: `top_nav_<name>` / `sidebar_<name>`. */
internal val AppScreenTab.controllerFocusName: String
    get() = when (this) {
        AppScreenTab.Home -> "home"
        AppScreenTab.Search -> "search"
        AppScreenTab.Library -> "library"
        AppScreenTab.LiveTv -> "live_tv"
        AppScreenTab.Settings -> "settings"
    }

internal fun AppScreenTab.toNativeNavigationTab(): NativeNavigationTab = when (this) {
    AppScreenTab.Home -> NativeNavigationTab.Home
    AppScreenTab.Search -> NativeNavigationTab.Search
    AppScreenTab.Library -> NativeNavigationTab.Library
    AppScreenTab.LiveTv -> NativeNavigationTab.LiveTv
    AppScreenTab.Settings -> NativeNavigationTab.Settings
}

internal fun NativeNavigationTab.toAppScreenTab(): AppScreenTab = when (this) {
    NativeNavigationTab.Home -> AppScreenTab.Home
    NativeNavigationTab.Search -> AppScreenTab.Search
    NativeNavigationTab.Library -> AppScreenTab.Library
    NativeNavigationTab.LiveTv -> AppScreenTab.LiveTv
    NativeNavigationTab.Settings -> AppScreenTab.Settings
}
