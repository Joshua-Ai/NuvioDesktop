package com.nuvio.app.features.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.controller.audio.ControllerSoundSettings
import com.nuvio.app.core.ui.LocalNuvioListItemSpacing
import com.nuvio.app.core.ui.NuvioSectionLabel
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.manualPictureInPictureSupported
import com.nuvio.app.isDesktop
import com.nuvio.app.isWindows
import com.nuvio.app.features.usenet.UsenetRepository
import com.nuvio.app.isIos
import com.nuvio.app.supportsPosterNavigationMotion
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

internal sealed class SettingsSearchTarget {
    data class Page(val page: SettingsPage) : SettingsSearchTarget()
    object Collections : SettingsSearchTarget()
    object SwitchProfile : SettingsSearchTarget()
    object CheckForUpdates : SettingsSearchTarget()
    object WatchParty : SettingsSearchTarget()
}

internal val SettingsSearchTarget.icon: ImageVector
    get() = when (this) {
        is SettingsSearchTarget.Page -> page.icon
        SettingsSearchTarget.Collections -> Icons.Default.CollectionsBookmark
        SettingsSearchTarget.SwitchProfile -> Icons.Default.People
        SettingsSearchTarget.CheckForUpdates -> Icons.Default.CloudDownload
        SettingsSearchTarget.WatchParty -> Icons.Rounded.Groups
    }

internal data class SettingsSearchEntry(
    val key: String,
    val title: String,
    val description: String,
    val page: String,
    val section: String,
    val category: String,
    val icon: ImageVector,
    val target: SettingsSearchTarget,
) {
    val searchableText: String = listOf(title, description, page, section, category)
        .joinToString(separator = " ")
        .foldForSearch()

    val foldedTitle: String = title.foldForSearch()
    val foldedDescription: String = description.foldForSearch()

    val contextLabel: String = listOf(page, section)
        .filter { it.isNotBlank() }
        .distinct()
        .joinToString(separator = " - ")
}

/**
 * Memoized search index: building it resolves ~588 strings and allocates
 * ~245 entries, so it must not rebuild per keystroke/recomposition. The
 * index is built lazily on first search and cached until any input that
 * shapes it (policy flags, language, visible playback sections) changes.
 * The holder is a plain array, not snapshot state, so filling it during
 * composition doesn't schedule a recomposition; the builder composable
 * simply leaves composition once the cache is warm.
 */
@Composable
internal fun rememberSettingsSearchEntries(
    enabled: Boolean,
    language: AppLanguage,
    isTablet: Boolean,
    pluginsEnabled: Boolean,
    notificationsEnabled: Boolean,
    externalPlayerSupported: Boolean,
    supportersContributorsPageEnabled: Boolean,
    accountDeletionEnabled: Boolean,
    personalMediaAddonCopyEnabled: Boolean,
    liquidGlassNativeTabBarSupported: Boolean,
    switchProfileAvailable: Boolean,
    checkForUpdatesAvailable: Boolean,
    watchPartyAvailable: Boolean = false,
): List<SettingsSearchEntry> {
    val holder = remember(
        language,
        isTablet,
        pluginsEnabled,
        notificationsEnabled,
        externalPlayerSupported,
        supportersContributorsPageEnabled,
        accountDeletionEnabled,
        personalMediaAddonCopyEnabled,
        liquidGlassNativeTabBarSupported,
        switchProfileAvailable,
        checkForUpdatesAvailable,
        watchPartyAvailable,
    ) { arrayOfNulls<Pair<List<PlaybackSection>, List<SettingsSearchEntry>>>(1) }
    if (!enabled) return emptyList()
    val playerSettings by remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val playbackSections = visiblePlaybackSections(
        isIos,
        playerSettings.androidPlaybackEngine,
        P2pSettingsRepository.isVisible,
    )
    holder[0]?.takeIf { it.first == playbackSections }?.let { return it.second }
    val built = settingsSearchEntries(
        isTablet = isTablet,
        pluginsEnabled = pluginsEnabled,
        notificationsEnabled = notificationsEnabled,
        externalPlayerSupported = externalPlayerSupported,
        supportersContributorsPageEnabled = supportersContributorsPageEnabled,
        accountDeletionEnabled = accountDeletionEnabled,
        personalMediaAddonCopyEnabled = personalMediaAddonCopyEnabled,
        liquidGlassNativeTabBarSupported = liquidGlassNativeTabBarSupported,
        switchProfileAvailable = switchProfileAvailable,
        checkForUpdatesAvailable = checkForUpdatesAvailable,
        watchPartyAvailable = watchPartyAvailable,
    )
    holder[0] = playbackSections to built
    return built
}

@Composable
internal fun settingsSearchEntries(
    isTablet: Boolean,
    pluginsEnabled: Boolean,
    notificationsEnabled: Boolean,
    externalPlayerSupported: Boolean,
    supportersContributorsPageEnabled: Boolean,
    accountDeletionEnabled: Boolean,
    personalMediaAddonCopyEnabled: Boolean,
    liquidGlassNativeTabBarSupported: Boolean,
    switchProfileAvailable: Boolean,
    checkForUpdatesAvailable: Boolean,
    watchPartyAvailable: Boolean = false,
): List<SettingsSearchEntry> {
    val accountCategory = stringResource(SettingsCategory.You.labelRes)
    val generalCategory = stringResource(SettingsCategory.Look.labelRes)
    val aboutCategory = stringResource(SettingsCategory.System.labelRes)
    val advancedCategory = stringResource(SettingsCategory.System.labelRes)

    val rootPage = stringResource(Res.string.compose_settings_page_root)
    val aboutPage = stringResource(Res.string.compose_settings_category_about)
    val accountPage = stringResource(Res.string.compose_settings_page_account)
    val trackingPage = stringResource(Res.string.compose_settings_page_tracking)
    val appearancePage = stringResource(Res.string.settings_appearance_title)
    val layoutPage = stringResource(Res.string.compose_settings_page_layout)
    val advancedPage = stringResource(Res.string.compose_settings_page_advanced)
    val contentDiscoveryPage = stringResource(Res.string.compose_settings_page_content_discovery)
    val downloadsPage = stringResource(Res.string.compose_settings_root_downloads_title)
    val playbackPage = stringResource(Res.string.compose_settings_page_playback)
    val streamsPage = stringResource(Res.string.compose_settings_page_streams)
    val integrationsPage = stringResource(Res.string.compose_settings_page_integrations)
    val notificationsPage = stringResource(Res.string.compose_settings_page_notifications)
    val supportersPage = stringResource(Res.string.compose_settings_page_supporters_contributors)
    val licensesPage = stringResource(Res.string.compose_settings_page_licenses_attributions)
    val homeLayoutPage = stringResource(Res.string.compose_settings_page_homescreen)
    val detailPage = stringResource(Res.string.compose_settings_page_meta_screen)
    val continueWatchingPage = stringResource(Res.string.compose_settings_page_continue_watching)
    val posterStylePage = stringResource(Res.string.compose_settings_page_poster_customization)
    val hoverPreviewPage = stringResource(Res.string.compose_settings_page_hover_preview)
    val addonsPage = stringResource(Res.string.compose_settings_page_addons)
    val pluginsPage = stringResource(Res.string.compose_settings_page_plugins)
    val collectionsPage = stringResource(Res.string.collections_header)
    val catalogsPage = stringResource(Res.string.compose_settings_page_catalogs)
    val tmdbPage = stringResource(Res.string.compose_settings_page_tmdb_enrichment)
    val mdbListPage = stringResource(Res.string.compose_settings_page_mdblist_ratings)
    val omdbPage = stringResource(Res.string.compose_settings_page_omdb)
    val liveTvPage = stringResource(Res.string.compose_settings_page_live_tv)

    val categories = SettingsCategory.entries.associateWith { stringResource(it.labelRes) }
    val pageTitles = SettingsPage.entries.associateWith { stringResource(it.titleRes) }
    val playerSettings by remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val playbackSections = visiblePlaybackSections(isIos, playerSettings.androidPlaybackEngine, P2pSettingsRepository.isVisible)
    val entries = mutableListOf<SettingsSearchEntry>()

    fun add(
        key: String,
        title: String,
        description: String = "",
        page: String = title,
        section: String = "",
        category: String = generalCategory,
        target: SettingsSearchTarget,
    ) {
        entries += SettingsSearchEntry(
            key = key,
            title = title,
            description = description,
            page = page,
            section = section,
            category = (target as? SettingsSearchTarget.Page)?.page?.category?.let(categories::getValue) ?: category,
            icon = target.icon,
            target = target,
        )
    }

    fun addPage(
        page: SettingsPage,
        key: String,
        title: String,
        description: String,
        category: String = generalCategory,
    ) {
        add(
            key = key,
            title = title,
            description = description,
            page = title,
            category = category,
            target = SettingsSearchTarget.Page(page),
        )
    }

    fun addRow(
        page: SettingsPage,
        key: String,
        title: String,
        description: String = "",
        pageLabel: String,
        section: String,
        category: String = generalCategory,
    ) {
        if (page.parentPage == SettingsPage.Playback && playbackSections.none { it.page == page }) return
        add(
            key = key,
            title = title,
            description = description,
            page = if (page.parentPage == SettingsPage.Playback) playbackPage else pageLabel,
            section = if (page.parentPage == SettingsPage.Playback) pageTitles.getValue(page) else section,
            category = category,
            target = SettingsSearchTarget.Page(page),
        )
    }

    if (switchProfileAvailable) {
        add(
            key = "switch-profile",
            title = stringResource(Res.string.compose_settings_root_switch_profile_title),
            description = stringResource(Res.string.compose_settings_root_switch_profile_description),
            page = rootPage,
            section = stringResource(Res.string.compose_settings_root_account_section),
            category = accountCategory,
            target = SettingsSearchTarget.SwitchProfile,
        )
    }
    if (watchPartyAvailable) {
        add(
            key = "watch-party",
            title = stringResource(Res.string.party_title),
            description = stringResource(Res.string.party_settings_description),
            page = rootPage,
            section = stringResource(Res.string.compose_settings_root_account_section),
            category = accountCategory,
            target = SettingsSearchTarget.WatchParty,
        )
    }
    addPage(
        page = SettingsPage.Account,
        key = "account",
        title = accountPage,
        description = stringResource(Res.string.compose_settings_root_account_description),
        category = accountCategory,
    )
    addPage(
        page = SettingsPage.Profile,
        key = "profile-insights",
        title = stringResource(Res.string.compose_settings_page_profile),
        description = stringResource(Res.string.compose_settings_root_profile_description),
        category = accountCategory,
    )
    addPage(
        page = SettingsPage.TraktAuthentication,
        key = "tracking",
        title = trackingPage,
        description = stringResource(Res.string.compose_settings_root_tracking_description),
        category = accountCategory,
    )
    addPage(
        page = SettingsPage.Appearance,
        key = "appearance",
        title = appearancePage,
        description = stringResource(Res.string.settings_appearance_description),
    )
    addPage(
        page = SettingsPage.Layout,
        key = "layout",
        title = layoutPage,
        description = stringResource(Res.string.compose_settings_root_layout_description),
    )
    addPage(
        page = SettingsPage.About,
        key = "about",
        title = pageTitles.getValue(SettingsPage.About),
        description = stringResource(Res.string.compose_settings_root_about_description),
    )
    playbackSections.forEach { section ->
        addRow(
            page = section.page,
            key = "playback-page-${section.name}",
            title = pageTitles.getValue(section.page),
            description = stringResource(section.descriptionRes),
            pageLabel = playbackPage,
            section = pageTitles.getValue(section.page),
        )
    }
    addPage(
        page = SettingsPage.Advanced,
        key = "advanced",
        title = advancedPage,
        description = stringResource(Res.string.compose_settings_root_advanced_description),
        category = advancedCategory,
    )
    addPage(
        page = SettingsPage.ContentDiscovery,
        key = "content-discovery",
        title = contentDiscoveryPage,
        description = stringResource(Res.string.compose_settings_root_content_discovery_description),
    )
    addRow(
        page = SettingsPage.ContentDiscovery,
        key = "recent-searches",
        title = stringResource(Res.string.settings_content_discovery_recent_searches),
        description = stringResource(Res.string.settings_content_discovery_recent_searches_description),
        pageLabel = contentDiscoveryPage,
        section = stringResource(Res.string.settings_content_discovery_section_search),
    )
    addPage(
        page = SettingsPage.Downloads,
        key = "downloads",
        title = downloadsPage,
        description = stringResource(Res.string.compose_settings_root_downloads_description),
    )
    addRow(
        page = SettingsPage.Downloads,
        key = "smart-downloads",
        title = stringResource(Res.string.smart_downloads_title),
        description = stringResource(Res.string.smart_downloads_description),
        pageLabel = downloadsPage,
        section = downloadsPage,
    )
    addRow(
        page = SettingsPage.Downloads,
        key = "download-location",
        title = stringResource(Res.string.settings_downloads_location_title),
        description = stringResource(Res.string.compose_settings_root_downloads_description),
        pageLabel = downloadsPage,
        section = downloadsPage,
    )
    addRow(
        page = SettingsPage.Downloads,
        key = "preferred-resolution",
        title = stringResource(Res.string.downloads_preferred_resolution_title),
        description = stringResource(Res.string.downloads_preferred_resolution_description),
        pageLabel = downloadsPage,
        section = downloadsPage,
    )
    addRow(
        page = SettingsPage.Downloads,
        key = "max-concurrent-downloads",
        title = stringResource(Res.string.downloads_max_concurrent_title),
        description = stringResource(Res.string.downloads_max_concurrent_description),
        pageLabel = downloadsPage,
        section = downloadsPage,
    )
    addRow(
        page = SettingsPage.Downloads,
        key = "max-episodes-per-show",
        title = stringResource(Res.string.downloads_max_series_episode_concurrent_title),
        description = stringResource(Res.string.downloads_max_series_episode_concurrent_description),
        pageLabel = downloadsPage,
        section = downloadsPage,
    )
    addRow(
        page = SettingsPage.Downloads,
        key = "max-concurrent-shows",
        title = stringResource(Res.string.downloads_max_concurrent_shows_title),
        description = stringResource(Res.string.downloads_max_concurrent_shows_description),
        pageLabel = downloadsPage,
        section = downloadsPage,
    )
    addRow(
        page = SettingsPage.Downloads,
        key = "show-download-button",
        title = stringResource(Res.string.downloads_show_download_button_title),
        description = stringResource(Res.string.downloads_show_download_button_description),
        pageLabel = downloadsPage,
        section = downloadsPage,
    )
    addRow(
        page = SettingsPage.Downloads,
        key = "smart-downloads-auto-next",
        title = stringResource(Res.string.smart_downloads_auto_next_title),
        description = stringResource(Res.string.smart_downloads_auto_next_description),
        pageLabel = downloadsPage,
        section = stringResource(Res.string.smart_downloads_title),
    )
    addRow(
        page = SettingsPage.Downloads,
        key = "smart-downloads-trigger",
        title = stringResource(Res.string.smart_downloads_trigger_title),
        pageLabel = downloadsPage,
        section = stringResource(Res.string.smart_downloads_title),
    )
    addRow(
        page = SettingsPage.Downloads,
        key = "smart-downloads-source-scope",
        title = stringResource(Res.string.smart_downloads_source_scope_title),
        pageLabel = downloadsPage,
        section = stringResource(Res.string.smart_downloads_title),
    )
    addRow(
        page = SettingsPage.Downloads,
        key = "smart-downloads-auto-delete",
        title = stringResource(Res.string.smart_downloads_auto_delete_title),
        description = stringResource(Res.string.smart_downloads_auto_delete_description),
        pageLabel = downloadsPage,
        section = stringResource(Res.string.smart_downloads_title),
    )
    if (!isDesktop) {
        addRow(
            page = SettingsPage.Downloads,
            key = "allow-mobile-data-downloads",
            title = stringResource(Res.string.downloads_allow_mobile_data_title),
            description = stringResource(Res.string.downloads_allow_mobile_data_description),
            pageLabel = downloadsPage,
            section = downloadsPage,
        )
    }
    if (isIos) {
        addRow(
            page = SettingsPage.Downloads,
            key = "background-downloads",
            title = stringResource(Res.string.downloads_background_mode_title),
            description = stringResource(Res.string.downloads_background_mode_description),
            pageLabel = downloadsPage,
            section = downloadsPage,
        )
    }
    addRow(
        page = SettingsPage.Downloads,
        key = "download-location-reset",
        title = stringResource(Res.string.settings_downloads_location_reset),
        pageLabel = downloadsPage,
        section = downloadsPage,
    )
    addPage(
        page = SettingsPage.Playback,
        key = "playback",
        title = playbackPage,
        description = stringResource(Res.string.settings_playback_subtitle),
    )
    addPage(
        page = SettingsPage.Streams,
        key = "streams",
        title = streamsPage,
        description = stringResource(Res.string.compose_settings_root_streams_description),
    )
    addPage(
        page = SettingsPage.Integrations,
        key = "integrations",
        title = integrationsPage,
        description = stringResource(Res.string.compose_settings_root_integrations_description),
    )
    if (notificationsEnabled) {
        addPage(
            page = SettingsPage.Notifications,
            key = "notifications",
            title = notificationsPage,
            description = stringResource(Res.string.compose_settings_root_notifications_description),
        )
        addRow(
            page = SettingsPage.Notifications,
            key = "notification-test",
            title = stringResource(Res.string.settings_notifications_test_title),
            description = stringResource(Res.string.settings_notifications_send_test),
            pageLabel = notificationsPage,
            section = stringResource(Res.string.settings_notifications_section_test),
        )
    }
    addRow(
        page = SettingsPage.About,
        key = "privacy-policy",
        title = stringResource(Res.string.compose_settings_page_privacy_policy),
        description = stringResource(Res.string.compose_settings_root_privacy_policy_description),
        pageLabel = aboutPage,
        section = stringResource(Res.string.compose_settings_root_about_section),
        category = aboutCategory,
    )
    if (checkForUpdatesAvailable &&
        !com.nuvio.app.features.updater.AppUpdaterPlatform.hasSingleUpdateChannel
    ) {
        addRow(
            page = SettingsPage.About,
            key = "update-channel",
            title = stringResource(Res.string.updates_channel_title),
            description = stringResource(Res.string.updates_channel_description),
            pageLabel = aboutPage,
            section = stringResource(Res.string.compose_settings_root_about_section),
            category = aboutCategory,
        )
    }
    if (supportersContributorsPageEnabled) {
        addPage(
            page = SettingsPage.SupportersContributors,
            key = "supporters",
            title = supportersPage,
            description = stringResource(Res.string.about_supporters_contributors_subtitle),
            category = aboutCategory,
        )
    }
    addPage(
        page = SettingsPage.WhatsNew,
        key = "whats-new",
        title = pageTitles.getValue(SettingsPage.WhatsNew),
        description = stringResource(Res.string.whats_new_root_description),
        category = aboutCategory,
    )
    addPage(
        page = SettingsPage.LicensesAttributions,
        key = "licenses-attributions",
        title = licensesPage,
        description = stringResource(Res.string.about_licenses_attributions_subtitle),
        category = aboutCategory,
    )
    listOf(
        PlaybackSearchRow("nuvio-license", stringResource(Res.string.settings_licenses_attributions_nuvio_title), stringResource(Res.string.settings_licenses_attributions_nuvio_license)),
        PlaybackSearchRow("tmdb-attribution", stringResource(Res.string.settings_licenses_attributions_tmdb_title), stringResource(Res.string.settings_licenses_attributions_tmdb_body)),
        PlaybackSearchRow("trakt-attribution", stringResource(Res.string.settings_licenses_attributions_trakt_title), stringResource(Res.string.settings_licenses_attributions_trakt_body)),
        PlaybackSearchRow("simkl-attribution", stringResource(Res.string.settings_licenses_attributions_simkl_title), stringResource(Res.string.settings_licenses_attributions_simkl_body)),
        PlaybackSearchRow("premiumize-attribution", stringResource(Res.string.settings_licenses_attributions_premiumize_title), stringResource(Res.string.settings_licenses_attributions_premiumize_body)),
        PlaybackSearchRow("torbox-attribution", stringResource(Res.string.settings_licenses_attributions_torbox_title), stringResource(Res.string.settings_licenses_attributions_torbox_body)),
        PlaybackSearchRow("mdblist-attribution", stringResource(Res.string.settings_licenses_attributions_mdblist_title), stringResource(Res.string.settings_licenses_attributions_mdblist_body)),
        PlaybackSearchRow("introdb-attribution", stringResource(Res.string.settings_licenses_attributions_introdb_title), stringResource(Res.string.settings_licenses_attributions_introdb_body)),
        PlaybackSearchRow("imdb-datasets", stringResource(Res.string.settings_licenses_attributions_imdb_title), stringResource(Res.string.settings_licenses_attributions_imdb_body)),
        PlaybackSearchRow(
            if (isIos) "mpvkit-license" else "exoplayer-license",
            if (isIos) {
                stringResource(Res.string.settings_licenses_attributions_mpvkit_title)
            } else {
                stringResource(Res.string.settings_licenses_attributions_exoplayer_title)
            },
            if (isIos) {
                stringResource(Res.string.settings_licenses_attributions_mpvkit_license)
            } else {
                stringResource(Res.string.settings_licenses_attributions_exoplayer_license)
            },
        ),
    ).forEach { row ->
        addRow(
            page = SettingsPage.LicensesAttributions,
            key = row.key,
            title = row.title,
            description = row.description,
            pageLabel = licensesPage,
            section = stringResource(Res.string.compose_settings_root_about_section),
            category = aboutCategory,
        )
    }
    if (checkForUpdatesAvailable) {
        add(
            key = "check-updates",
            title = stringResource(Res.string.compose_settings_root_check_updates_title),
            description = stringResource(Res.string.compose_settings_root_check_updates_description),
            page = aboutPage,
            section = stringResource(Res.string.compose_settings_root_about_section),
            category = aboutCategory,
            target = SettingsSearchTarget.CheckForUpdates,
        )
    }

    addRow(
        page = SettingsPage.Account,
        key = "account-status",
        title = stringResource(Res.string.settings_account_status),
        pageLabel = accountPage,
        section = accountPage,
        category = accountCategory,
    )
    addRow(
        page = SettingsPage.Account,
        key = "account-sign-out",
        title = stringResource(Res.string.settings_account_sign_out),
        pageLabel = accountPage,
        section = accountPage,
        category = accountCategory,
    )
    if (accountDeletionEnabled) {
        addRow(
            page = SettingsPage.Account,
            key = "account-delete",
            title = stringResource(Res.string.settings_account_delete_account),
            description = stringResource(Res.string.settings_account_delete_account_description),
            pageLabel = accountPage,
            section = accountPage,
            category = accountCategory,
        )
    }

    addRow(
        page = SettingsPage.Appearance,
        key = "theme",
        title = stringResource(Res.string.settings_appearance_section_theme),
        pageLabel = appearancePage,
        section = stringResource(Res.string.settings_appearance_section_theme),
    )
    addRow(
        page = SettingsPage.Appearance,
        key = "custom-theme-editor",
        title = stringResource(Res.string.custom_theme_edit),
        description = stringResource(Res.string.custom_theme_subtitle),
        pageLabel = appearancePage,
        section = stringResource(Res.string.settings_appearance_section_theme),
    )
    addRow(
        page = SettingsPage.Appearance,
        key = "amoled",
        title = stringResource(Res.string.settings_appearance_amoled_black),
        description = stringResource(Res.string.settings_appearance_amoled_description),
        pageLabel = appearancePage,
        section = stringResource(Res.string.settings_appearance_section_display),
    )
    addRow(
        page = SettingsPage.Layout,
        key = "dynamic-artwork-background",
        title = stringResource(Res.string.settings_appearance_dynamic_artwork_background),
        description = stringResource(
            Res.string.settings_appearance_dynamic_artwork_background_description,
        ),
        pageLabel = layoutPage,
        section = stringResource(Res.string.settings_appearance_section_home),
    )
    addRow(
        page = SettingsPage.Homescreen,
        key = "hero-style",
        title = stringResource(Res.string.settings_homescreen_hero_style),
        description = stringResource(Res.string.settings_homescreen_hero_style_description),
        pageLabel = homeLayoutPage,
        section = stringResource(Res.string.settings_homescreen_section_hero),
    )
    addRow(
        page = SettingsPage.Appearance,
        key = "custom-interface-font",
        title = stringResource(Res.string.settings_appearance_custom_font),
        description = stringResource(Res.string.settings_appearance_custom_font_hint),
        pageLabel = appearancePage,
        section = stringResource(Res.string.settings_appearance_section_display),
    )
    addRow(
        page = SettingsPage.Appearance,
        key = "app-background",
        title = stringResource(Res.string.settings_app_background),
        description = stringResource(Res.string.settings_glass_ui_description),
        pageLabel = appearancePage,
        section = stringResource(Res.string.settings_glass_ui_section),
    )
    addRow(
        page = SettingsPage.Appearance,
        key = "glass-ui",
        title = stringResource(Res.string.settings_glass_ui),
        description = stringResource(Res.string.settings_glass_ui_description),
        pageLabel = appearancePage,
        section = stringResource(Res.string.settings_glass_ui_section),
    )
    addRow(
        page = SettingsPage.Appearance,
        key = "glass-ui-style",
        title = stringResource(Res.string.settings_glass_ui_style),
        description = listOf(
            stringResource(Res.string.settings_glass_ui_style_dark),
            stringResource(Res.string.settings_glass_ui_style_balanced),
            stringResource(Res.string.settings_glass_ui_style_vivid),
        ).joinToString(" · "),
        pageLabel = appearancePage,
        section = stringResource(Res.string.settings_glass_ui_section),
    )
    addRow(
        page = SettingsPage.Layout,
        key = "catalog-accent",
        title = stringResource(Res.string.settings_appearance_catalog_accent),
        description = stringResource(Res.string.settings_appearance_catalog_accent_description),
        pageLabel = layoutPage,
        section = layoutPage,
    )
    if (liquidGlassNativeTabBarSupported) {
        addRow(
            page = SettingsPage.Layout,
            key = "liquid-glass",
            title = stringResource(Res.string.settings_appearance_liquid_glass),
            description = stringResource(Res.string.settings_appearance_liquid_glass_description),
            pageLabel = layoutPage,
            section = stringResource(Res.string.settings_appearance_nav_bar_style),
        )
    }
    addRow(
        page = SettingsPage.Appearance,
        key = "app-icon",
        title = stringResource(Res.string.settings_appearance_app_icon),
        pageLabel = appearancePage,
        section = stringResource(Res.string.settings_appearance_section_display),
    )
    if (isDesktop) {
        addRow(
            page = SettingsPage.Layout,
            key = "desktop-navigation",
            title = stringResource(Res.string.settings_appearance_desktop_navigation),
            description = stringResource(Res.string.settings_appearance_sidebar_style),
            pageLabel = layoutPage,
            section = stringResource(Res.string.settings_appearance_nav_bar_style),
        )
        addRow(
            page = SettingsPage.Layout,
            key = "nav-bar-default-icon-color",
            title = stringResource(Res.string.settings_nav_bar_default_icon_color),
            description = stringResource(Res.string.settings_nav_bar_default_icon_color_description),
            pageLabel = layoutPage,
            section = stringResource(Res.string.settings_appearance_nav_bar_style),
        )
        addRow(
            page = SettingsPage.Layout,
            key = "nav-bar-glow",
            title = stringResource(Res.string.settings_nav_bar_glow),
            description = stringResource(Res.string.settings_nav_bar_glow_description),
            pageLabel = layoutPage,
            section = stringResource(Res.string.settings_appearance_nav_bar_style),
        )
    }
    if (!isIos) {
        addRow(
            page = SettingsPage.Layout,
            key = "navigation-bar",
            title = stringResource(Res.string.settings_appearance_nav_bar_style),
            pageLabel = layoutPage,
            section = stringResource(Res.string.settings_appearance_nav_bar_style),
        )
    }
    addRow(
        page = SettingsPage.Appearance,
        key = "app-language",
        title = stringResource(Res.string.settings_appearance_app_language),
        pageLabel = appearancePage,
        section = stringResource(Res.string.settings_appearance_section_display),
    )
    addRow(
        page = SettingsPage.Advanced,
        key = "remember-last-profile",
        title = stringResource(Res.string.settings_advanced_remember_last_profile),
        description = stringResource(Res.string.settings_advanced_remember_last_profile_description),
        pageLabel = advancedPage,
        section = stringResource(Res.string.settings_advanced_section_startup),
        category = advancedCategory,
    )
    if (PerformanceSettingsRepository.isSupported) {
        addRow(
            page = SettingsPage.Advanced,
            key = "performance-mode",
            title = stringResource(Res.string.settings_advanced_performance_mode),
            description = stringResource(Res.string.settings_advanced_performance_mode_description),
            pageLabel = advancedPage,
            section = stringResource(Res.string.settings_advanced_section_performance),
            category = advancedCategory,
        )
    }
    addRow(
        page = SettingsPage.TmdbEnrichment,
        key = "tmdb-original-artwork",
        title = stringResource(Res.string.settings_tmdb_original_artwork),
        description = stringResource(Res.string.settings_tmdb_original_artwork_description),
        pageLabel = tmdbPage,
        section = stringResource(Res.string.settings_tmdb_section_modules),
    )
    if (DesktopTraySettings.isSupported) {
        addRow(
            page = SettingsPage.Advanced,
            key = "desktop-close-to-tray",
            title = stringResource(Res.string.settings_advanced_close_to_tray),
            description = stringResource(Res.string.settings_advanced_close_to_tray_description),
            pageLabel = advancedPage,
            section = stringResource(Res.string.settings_advanced_section_window_behavior),
            category = advancedCategory,
        )
    }
    if (DesktopRendererSettings.isSupported) {
        addRow(
            page = SettingsPage.Advanced,
            key = "desktop-opengl-renderer",
            title = stringResource(Res.string.settings_advanced_opengl_renderer),
            description = stringResource(Res.string.settings_advanced_opengl_renderer_description),
            pageLabel = advancedPage,
            section = stringResource(Res.string.settings_advanced_section_windows_graphics),
            category = advancedCategory,
        )
    }
    if (SentrySettingsRepository.isSupported) {
        addRow(
            page = SettingsPage.Advanced,
            key = "sentry-crash-reports",
            title = stringResource(Res.string.settings_advanced_sentry_reports),
            description = stringResource(Res.string.settings_advanced_sentry_reports_subtitle),
            pageLabel = advancedPage,
            section = stringResource(Res.string.settings_advanced_section_diagnostics),
            category = advancedCategory,
        )
    }
    if (isDesktop) {
        addRow(
            page = SettingsPage.Advanced,
            key = "controller-input",
            title = stringResource(Res.string.settings_advanced_controller_input),
            description = stringResource(Res.string.settings_advanced_controller_input_description),
            pageLabel = advancedPage,
            section = stringResource(Res.string.settings_advanced_section_controller),
            category = advancedCategory,
        )
    }
    if (ControllerSoundSettings.isSupported) {
        addRow(
            page = SettingsPage.Advanced,
            key = "controller-sounds",
            title = stringResource(Res.string.settings_advanced_controller_sounds),
            description = stringResource(Res.string.settings_advanced_controller_sounds_description),
            pageLabel = advancedPage,
            section = stringResource(Res.string.settings_advanced_section_controller),
            category = advancedCategory,
        )
    }
    if (DiscordRichPresenceRepository.isSupported) {
        val discordSection = stringResource(Res.string.settings_advanced_section_discord)
        listOf(
            PlaybackSearchRow("discord-rich-presence", stringResource(Res.string.settings_advanced_discord_rich_presence), stringResource(Res.string.settings_advanced_discord_rich_presence_description)),
            PlaybackSearchRow("discord-activity-type", stringResource(Res.string.discord_rpc_activity_type_title), stringResource(Res.string.discord_rpc_activity_type_description)),
            PlaybackSearchRow("discord-show-title-as-name", stringResource(Res.string.discord_rpc_show_title_as_name_title), stringResource(Res.string.discord_rpc_show_title_as_name_description)),
            PlaybackSearchRow("discord-show-poster", stringResource(Res.string.discord_rpc_show_poster_title), stringResource(Res.string.discord_rpc_show_poster_description)),
            PlaybackSearchRow("discord-show-playback-state", stringResource(Res.string.discord_rpc_show_playback_state_title), stringResource(Res.string.discord_rpc_show_playback_state_description)),
            PlaybackSearchRow("discord-show-timestamps", stringResource(Res.string.discord_rpc_show_timestamps_title), stringResource(Res.string.discord_rpc_show_timestamps_description)),
            PlaybackSearchRow("discord-show-imdb-button", stringResource(Res.string.discord_rpc_show_imdb_button_title), stringResource(Res.string.discord_rpc_show_imdb_button_description)),
            PlaybackSearchRow("discord-hide-on-pause", stringResource(Res.string.discord_rpc_hide_on_pause_title), stringResource(Res.string.discord_rpc_hide_on_pause_description)),
        ).forEach { row ->
            addRow(
                page = SettingsPage.Advanced,
                key = row.key,
                title = row.title,
                description = row.description,
                pageLabel = advancedPage,
                section = discordSection,
                category = advancedCategory,
            )
        }
    }
    addRow(
        page = SettingsPage.Advanced,
        key = "clear-cw-cache",
        title = stringResource(Res.string.settings_advanced_clear_cw_cache),
        description = stringResource(Res.string.settings_advanced_clear_cw_cache_subtitle),
        pageLabel = advancedPage,
        section = stringResource(Res.string.settings_advanced_section_cache),
        category = advancedCategory,
    )
    addRow(
        page = SettingsPage.Advanced,
        key = "clear-metadata-cache",
        title = stringResource(Res.string.settings_advanced_clear_metadata_cache),
        description = stringResource(Res.string.settings_advanced_clear_metadata_cache_subtitle),
        pageLabel = advancedPage,
        section = stringResource(Res.string.settings_advanced_section_cache),
        category = advancedCategory,
    )
    addRow(
        page = SettingsPage.Advanced,
        key = "debug-logs",
        title = stringResource(Res.string.settings_advanced_debug_logs),
        description = stringResource(Res.string.settings_advanced_debug_logs_description),
        pageLabel = advancedPage,
        section = stringResource(Res.string.settings_advanced_section_debugging),
        category = advancedCategory,
    )
    if (com.nuvio.app.core.network.DnsSettingsRepository.isSupported) {
        addRow(
            page = SettingsPage.Advanced,
            key = "dns-provider",
            title = stringResource(Res.string.settings_advanced_dns),
            description = stringResource(Res.string.settings_advanced_dns_note_desktop),
            pageLabel = advancedPage,
            section = stringResource(Res.string.settings_advanced_section_network),
            category = advancedCategory,
        )
    }
    addRow(
        page = SettingsPage.Advanced,
        key = "settings-backup-export",
        title = stringResource(Res.string.settings_backup_export),
        description = stringResource(Res.string.settings_backup_export_description_desktop),
        pageLabel = advancedPage,
        section = stringResource(Res.string.settings_backup_section),
        category = advancedCategory,
    )
    addRow(
        page = SettingsPage.Advanced,
        key = "settings-backup-import",
        title = stringResource(Res.string.settings_backup_import),
        description = stringResource(Res.string.settings_backup_import_description),
        pageLabel = advancedPage,
        section = stringResource(Res.string.settings_backup_section),
        category = advancedCategory,
    )
    addPage(
        page = SettingsPage.ContinueWatching,
        key = "continue-watching",
        title = continueWatchingPage,
        description = stringResource(Res.string.settings_appearance_continue_watching_description),
    )
    addPage(
        page = SettingsPage.PosterCustomization,
        key = "poster-card-style",
        title = posterStylePage,
        description = stringResource(Res.string.settings_appearance_poster_customization_description),
    )
    if (isDesktop) {
        addPage(
            page = SettingsPage.HoverPreview,
            key = "hover-preview",
            title = hoverPreviewPage,
            description = stringResource(Res.string.settings_appearance_hover_preview_description),
        )
        listOf(
            PlaybackSearchRow("hover-preview-enabled", stringResource(Res.string.settings_hover_preview_enabled), stringResource(Res.string.settings_hover_preview_enabled_description)),
            PlaybackSearchRow("hover-preview-trailer", stringResource(Res.string.settings_hover_preview_trailer_enabled), stringResource(Res.string.settings_hover_preview_trailer_enabled_description)),
            PlaybackSearchRow("hover-preview-trailer-sound", stringResource(Res.string.settings_hover_preview_trailer_sound_enabled)),
            PlaybackSearchRow("home-hero-trailer", stringResource(Res.string.settings_home_hero_trailer_enabled), stringResource(Res.string.settings_home_hero_trailer_enabled_description)),
            PlaybackSearchRow("hover-preview-delay", stringResource(Res.string.settings_hover_preview_delay), stringResource(Res.string.settings_hover_preview_delay_description)),
        ).forEach { row ->
            addRow(
                page = SettingsPage.HoverPreview,
                key = row.key,
                title = row.title,
                description = row.description,
                pageLabel = hoverPreviewPage,
                section = hoverPreviewPage,
            )
        }
    }

    addPage(
        page = SettingsPage.Addons,
        key = "addons",
        title = addonsPage,
        description = stringResource(
            if (personalMediaAddonCopyEnabled) {
                Res.string.settings_content_discovery_addons_description_appstore
            } else {
                Res.string.settings_content_discovery_addons_description
            },
        ),
    )
    addPage(
        page = SettingsPage.MediaServers,
        key = "media-servers",
        title = stringResource(Res.string.compose_settings_page_media_servers),
        description = stringResource(Res.string.settings_content_discovery_media_servers_description),
    )
    if (pluginsEnabled) {
        addPage(
            page = SettingsPage.Plugins,
            key = "plugins",
            title = pluginsPage,
            description = stringResource(Res.string.settings_content_discovery_plugins_description),
        )
        addRow(
            page = SettingsPage.Plugins,
            key = "plugin-provider-test",
            title = stringResource(Res.string.plugin_test_title),
            description = stringResource(Res.string.plugin_test_open_desc),
            pageLabel = pluginsPage,
            section = pluginsPage,
        )
    }
    addPage(
        page = SettingsPage.Homescreen,
        key = "home-layout",
        title = homeLayoutPage,
        description = stringResource(Res.string.settings_content_discovery_homescreen_description),
    )
    addPage(
        page = SettingsPage.MetaScreen,
        key = "detail-page",
        title = detailPage,
        description = stringResource(Res.string.settings_content_discovery_meta_screen_description),
    )
    addPage(
        page = SettingsPage.Catalogs,
        key = "catalogs",
        title = catalogsPage,
        description = stringResource(Res.string.settings_content_discovery_catalogs_description),
    )
    add(
        key = "collections",
        title = collectionsPage,
        description = stringResource(Res.string.settings_content_discovery_collections_description),
        page = contentDiscoveryPage,
        section = stringResource(Res.string.settings_content_discovery_section_home),
        category = stringResource(SettingsPage.ContentDiscovery.category.labelRes),
        target = SettingsSearchTarget.Collections,
    )

    val playbackPlayer = stringResource(Res.string.settings_playback_section_player)
    val playbackSubtitleAudio = stringResource(Res.string.settings_playback_section_subtitle_audio)
    val playbackStreamSelection = stringResource(Res.string.settings_playback_section_stream_selection)
    val playbackStreamAutoPlay = stringResource(Res.string.settings_playback_section_stream_auto_play)
    val playbackDecoder = stringResource(Res.string.settings_playback_section_decoder)
    val playbackSubtitleRendering = stringResource(Res.string.settings_playback_section_subtitle_rendering)
    val playbackSkipSegments = stringResource(Res.string.settings_playback_section_skip_segments)
    val playbackNextEpisode = stringResource(Res.string.settings_playback_section_next_episode)
    addRow(
        page = SettingsPage.Streams,
        key = "smart-sorting",
        title = stringResource(Res.string.settings_smart_sorting_title),
        description = stringResource(Res.string.settings_smart_sorting_description),
        pageLabel = streamsPage,
        section = stringResource(Res.string.smart_streams_settings_section),
    )
    addRow(
        page = SettingsPage.Streams,
        key = "smart-streams-preferences",
        title = stringResource(Res.string.smart_streams_preferences_title),
        description = stringResource(Res.string.smart_streams_preferences_description),
        pageLabel = streamsPage,
        section = stringResource(Res.string.smart_streams_settings_section),
    )
    addRow(
        page = SettingsPage.Streams,
        key = "stream-addon-logo",
        title = stringResource(Res.string.settings_stream_addon_logo_title),
        description = stringResource(Res.string.settings_stream_addon_logo_description),
        pageLabel = streamsPage,
        section = stringResource(Res.string.settings_stream_display_section),
    )
    addRow(
        page = SettingsPage.Streams,
        key = "stream-search-bar",
        title = stringResource(Res.string.settings_stream_search_title),
        description = stringResource(Res.string.settings_stream_search_description),
        pageLabel = streamsPage,
        section = stringResource(Res.string.settings_stream_display_section),
    )
    if (!isTablet) {
        addRow(
            page = SettingsPage.Streams,
            key = "stream-background",
            title = stringResource(Res.string.settings_stream_background_title),
            description = stringResource(Res.string.settings_stream_background_description),
            pageLabel = streamsPage,
            section = stringResource(Res.string.settings_stream_display_section),
        )
    }
    addRow(
        page = SettingsPage.Streams,
        key = "stream-size-badges",
        title = stringResource(Res.string.settings_stream_size_badges_title),
        description = stringResource(Res.string.settings_stream_size_badges_description),
        pageLabel = streamsPage,
        section = stringResource(Res.string.settings_stream_badges_section),
    )
    addRow(
        page = SettingsPage.Streams,
        key = "stream-badge-position",
        title = stringResource(Res.string.settings_stream_badge_position_title),
        description = stringResource(Res.string.settings_stream_badge_position_description),
        pageLabel = streamsPage,
        section = stringResource(Res.string.settings_stream_badges_section),
    )
    addRow(
        page = SettingsPage.Streams,
        key = "stream-badge-urls",
        title = stringResource(Res.string.settings_stream_badge_urls_title),
        description = stringResource(Res.string.settings_stream_badge_urls_search_description),
        pageLabel = streamsPage,
        section = stringResource(Res.string.settings_stream_badges_section),
    )
    addPlaybackRows(
        addRow = ::addRow,
        pageLabel = playbackPage,
        section = playbackPlayer,
        page = SettingsPage.PlaybackInterface,
        rows = listOfNotNull(
            if (!isDesktop) PlaybackSearchRow(
                "legacy-player-layout",
                stringResource(Res.string.settings_playback_legacy_layout),
                stringResource(Res.string.settings_playback_legacy_layout_description),
            ) else null,
            PlaybackSearchRow(
                "loading-overlay",
                stringResource(Res.string.settings_playback_show_loading_overlay),
                stringResource(Res.string.settings_playback_show_loading_overlay_description),
            ),
            PlaybackSearchRow(
                "loading-status",
                stringResource(Res.string.playback_show_loading_status),
                stringResource(Res.string.playback_show_loading_status_sub),
            ),
            PlaybackSearchRow(
                "parental-guide",
                stringResource(Res.string.settings_playback_parental_guide),
                stringResource(Res.string.settings_playback_parental_guide_description),
            ),
            PlaybackSearchRow(
                "toolbar-layout",
                stringResource(Res.string.settings_playback_toolbar_layout),
                stringResource(Res.string.settings_playback_toolbar_layout_description),
            ),
            PlaybackSearchRow(
                "swipe-to-seek",
                stringResource(Res.string.settings_playback_swipe_to_seek),
                stringResource(Res.string.settings_playback_swipe_to_seek_description),
            ),
            PlaybackSearchRow(
                "pause-overlay",
                stringResource(Res.string.settings_playback_pause_overlay),
                stringResource(Res.string.settings_playback_pause_overlay_description),
            ),
            if (externalPlayerSupported) PlaybackSearchRow(
                "external-player",
                stringResource(Res.string.settings_playback_external_player),
                stringResource(
                    when {
                        isDesktop -> Res.string.settings_playback_external_player_description_desktop
                        isIos -> Res.string.settings_playback_external_player_description_ios
                        else -> Res.string.settings_playback_external_player_description_android
                    },
                ),
                page = SettingsPage.PlaybackPlayer,
            ) else null,
            if (externalPlayerSupported && (isIos || isDesktop)) PlaybackSearchRow(
                "external-player-app",
                stringResource(Res.string.settings_playback_external_player_app),
                page = SettingsPage.PlaybackPlayer,
            ) else null,
            if (!isDesktop) PlaybackSearchRow(
                "hold-to-speed",
                stringResource(Res.string.settings_playback_hold_to_speed),
                stringResource(Res.string.settings_playback_hold_to_speed_description),
            ) else null,
            if (!isDesktop) PlaybackSearchRow(
                "touch-gestures",
                stringResource(Res.string.settings_playback_touch_gestures),
                stringResource(Res.string.settings_playback_touch_gestures_description),
            ) else null,
            if (!isDesktop) PlaybackSearchRow("hold-speed", stringResource(Res.string.settings_playback_hold_speed)) else null,
            PlaybackSearchRow(
                "skip-backward",
                stringResource(Res.string.settings_playback_skip_backward),
                stringResource(Res.string.settings_playback_skip_description),
            ),
            PlaybackSearchRow(
                "skip-forward",
                stringResource(Res.string.settings_playback_skip_forward),
                stringResource(Res.string.settings_playback_skip_description),
            ),
            PlaybackSearchRow("exo-chapters", stringResource(Res.string.settings_playback_exo_chapters), stringResource(if (isDesktop) Res.string.settings_playback_chapters_description else Res.string.settings_playback_exo_chapters_description)),
            PlaybackSearchRow("chapter-title", stringResource(Res.string.settings_playback_chapter_title), stringResource(Res.string.settings_playback_chapter_title_description)),
            PlaybackSearchRow("show-title-logo", stringResource(Res.string.settings_playback_show_title_logo), stringResource(Res.string.settings_playback_show_title_logo_description)),
            PlaybackSearchRow("control-glass", stringResource(Res.string.settings_playback_control_glass), stringResource(Res.string.settings_playback_control_glass_description)),
            PlaybackSearchRow("show-skip-buttons", stringResource(Res.string.settings_playback_show_skip_buttons), stringResource(Res.string.settings_playback_show_skip_buttons_description)),
            PlaybackSearchRow("show-end-time", stringResource(Res.string.settings_playback_show_end_time), stringResource(Res.string.settings_playback_show_end_time_description)),
            PlaybackSearchRow("movie-recommendations", stringResource(Res.string.settings_playback_movie_recommendations), stringResource(Res.string.settings_playback_movie_recommendations_description)),
            if (isDesktop) PlaybackSearchRow(
                "seek-preview",
                stringResource(Res.string.settings_playback_seek_preview),
                stringResource(Res.string.settings_playback_seek_preview_description),
            ) else null,
        ),
    )
    addPlaybackRows(
        addRow = ::addRow,
        pageLabel = playbackPage,
        section = playbackSubtitleAudio,
        page = SettingsPage.PlaybackSubtitles,
        rows = listOf(
            PlaybackSearchRow("preferred-audio", stringResource(Res.string.settings_playback_preferred_audio_language), page = SettingsPage.PlaybackAudio),
            PlaybackSearchRow("secondary-audio", stringResource(Res.string.settings_playback_secondary_audio_language), page = SettingsPage.PlaybackAudio),
            PlaybackSearchRow("subtitle-font", stringResource(Res.string.subtitle_font), stringResource(Res.string.subtitle_font_import_hint)),
            PlaybackSearchRow("subtitle-background-opacity", stringResource(Res.string.subtitle_background_opacity)),
            PlaybackSearchRow("subtitle-background-roundness", stringResource(Res.string.subtitle_background_roundness)),
            PlaybackSearchRow("subtitle-shadow", stringResource(Res.string.subtitle_shadow), stringResource(Res.string.subtitle_shadow_description)),
            PlaybackSearchRow("preferred-subtitles", stringResource(Res.string.settings_playback_preferred_subtitle_language)),
            PlaybackSearchRow("secondary-subtitles", stringResource(Res.string.settings_playback_secondary_subtitle_language)),
            PlaybackSearchRow("subtitle-auto-sync", stringResource(Res.string.settings_playback_subtitle_auto_sync), stringResource(Res.string.settings_playback_subtitle_auto_sync_description)),
            PlaybackSearchRow("audio-sync", stringResource(Res.string.audio_sync_setting_title), stringResource(Res.string.audio_sync_setting_description)),
            PlaybackSearchRow("audio-sampling", stringResource(Res.string.audio_sync_sampling_title), stringResource(Res.string.audio_sync_sampling_description)),
        ),
    )
    addPlaybackRows(
        addRow = ::addRow,
        pageLabel = playbackPage,
        section = playbackStreamSelection,
        page = SettingsPage.PlaybackStreamSelection,
        rows = listOf(
            PlaybackSearchRow(
                "reuse-last-link",
                stringResource(Res.string.settings_playback_reuse_last_link),
                stringResource(Res.string.settings_playback_reuse_last_link_description),
            ),
            PlaybackSearchRow("last-link-cache", stringResource(Res.string.settings_playback_last_link_cache_duration)),
        ),
    )
    addPlaybackRows(
        addRow = ::addRow,
        pageLabel = playbackPage,
        section = playbackStreamAutoPlay,
        page = SettingsPage.PlaybackStreamSelection,
        rows = buildList {
            add(PlaybackSearchRow("stream-mode", stringResource(Res.string.settings_playback_stream_selection_mode)))
            add(PlaybackSearchRow("smart-auto-play", stringResource(Res.string.smart_streams_autoplay_mode), stringResource(Res.string.smart_streams_autoplay_mode_description)))
            add(PlaybackSearchRow("regex-pattern", stringResource(Res.string.settings_playback_regex_pattern)))
            add(PlaybackSearchRow("fallback-next-source", stringResource(Res.string.settings_playback_fallback_next_source), stringResource(Res.string.settings_playback_fallback_next_source_description)))
            add(PlaybackSearchRow("fallback-max-sources", stringResource(Res.string.settings_playback_fallback_max_sources)))
            add(PlaybackSearchRow("fallback-startup-timeout", stringResource(Res.string.settings_playback_fallback_startup_timeout)))
            add(PlaybackSearchRow("stream-timeout", stringResource(Res.string.settings_playback_stream_timeout), stringResource(Res.string.settings_playback_stream_timeout_description)))
            add(PlaybackSearchRow("source-scope", stringResource(Res.string.settings_playback_source_scope)))
            add(PlaybackSearchRow("allowed-addons", stringResource(Res.string.settings_playback_allowed_addons)))
            if (pluginsEnabled) add(PlaybackSearchRow("allowed-plugins", stringResource(Res.string.settings_playback_allowed_plugins)))
        },
    )
    if (!isIos) {
        addPlaybackRows(
            addRow = ::addRow,
            pageLabel = playbackPage,
            section = playbackDecoder,
            page = SettingsPage.PlaybackVideo,
            rows = buildList {
                if (!isDesktop) {
                    add(PlaybackSearchRow("auto-switch-engine", stringResource(Res.string.settings_playback_auto_switch_engine_on_error), stringResource(Res.string.settings_playback_auto_switch_engine_on_error_description), page = SettingsPage.PlaybackPlayer))
                }
                add(PlaybackSearchRow("decoder-priority", stringResource(Res.string.settings_playback_decoder_priority)))
                if (!isDesktop) {
                    add(PlaybackSearchRow("dv7-hevc", stringResource(Res.string.settings_playback_map_dv7_to_hevc), stringResource(Res.string.settings_playback_map_dv7_to_hevc_description)))
                    add(PlaybackSearchRow("tunneled-playback", stringResource(Res.string.settings_playback_tunneled_playback), stringResource(Res.string.settings_playback_tunneled_playback_description)))
                    add(PlaybackSearchRow("exo-native-memory", stringResource(Res.string.settings_playback_exo_native_memory), stringResource(Res.string.settings_playback_exo_native_memory_description), page = SettingsPage.PlaybackBuffer))
                    add(PlaybackSearchRow("custom-buffers", stringResource(Res.string.settings_playback_buffer_custom), stringResource(Res.string.settings_playback_buffer_custom_description), page = SettingsPage.PlaybackBuffer))
                    add(PlaybackSearchRow("vod-cache", stringResource(Res.string.settings_playback_vod_cache), stringResource(Res.string.settings_playback_vod_cache_description), page = SettingsPage.PlaybackBuffer))
                }
                add(PlaybackSearchRow("night-mode", stringResource(Res.string.settings_playback_night_mode), stringResource(Res.string.settings_playback_night_mode_description), page = SettingsPage.PlaybackAudio))
                if (isWindows) {
                    add(PlaybackSearchRow("nvidia-rtx-super-resolution", stringResource(Res.string.settings_playback_nvidia_rtx_super_resolution), stringResource(Res.string.settings_playback_nvidia_rtx_super_resolution_desc)))
                    add(PlaybackSearchRow("nvidia-rtx-hdr", stringResource(Res.string.settings_playback_nvidia_rtx_hdr), stringResource(Res.string.settings_playback_nvidia_rtx_hdr_desc)))
                }
                add(PlaybackSearchRow("remember-audio-delay", stringResource(Res.string.settings_playback_remember_audio_delay), stringResource(Res.string.settings_playback_remember_audio_delay_description), page = SettingsPage.PlaybackAudio))
                add(PlaybackSearchRow("audio-passthrough", stringResource(Res.string.settings_playback_audio_passthrough), stringResource(Res.string.settings_playback_audio_passthrough_description), page = SettingsPage.PlaybackAudio))
                add(PlaybackSearchRow("downmix", stringResource(Res.string.settings_playback_downmix), stringResource(if (isDesktop) Res.string.settings_playback_downmix_description_desktop else Res.string.settings_playback_downmix_description), page = SettingsPage.PlaybackAudio))
                if (isDesktop) {
                    add(PlaybackSearchRow("anime-upscaler", stringResource(Res.string.player_anime_preset_title), stringResource(Res.string.settings_playback_section_anime_enhancement)))
                    add(PlaybackSearchRow("anime-all-media", stringResource(Res.string.player_anime_scope_all_media), stringResource(Res.string.player_anime_scope_all_media_desc)))
                    if (manualPictureInPictureSupported) {
                        add(PlaybackSearchRow("mini-player", stringResource(Res.string.settings_playback_desktop_mini_player), stringResource(Res.string.settings_playback_desktop_mini_player_description)))
                    }
                }
            },
        )
        addPlaybackRows(
            addRow = ::addRow,
            pageLabel = playbackPage,
            section = playbackSubtitleRendering,
            page = SettingsPage.PlaybackSubtitles,
            rows = buildList {
                if (!isDesktop) {
                    add(PlaybackSearchRow("libass", stringResource(Res.string.settings_playback_enable_libass), stringResource(Res.string.settings_playback_enable_libass_description)))
                    add(PlaybackSearchRow("libass-render-mode", stringResource(Res.string.settings_playback_render_mode), stringResource(Res.string.settings_playback_render_mode_description)))
                    add(PlaybackSearchRow("libass-render", stringResource(Res.string.settings_playback_render_scale)))
                }
            },
        )
    }
    addPlaybackRows(
        addRow = ::addRow,
        pageLabel = playbackPage,
        section = playbackSkipSegments,
        page = SettingsPage.PlaybackSkipSegments,
        rows = listOf(
            PlaybackSearchRow("skip-intro", stringResource(Res.string.settings_playback_skip_intro_outro_recap), stringResource(Res.string.settings_playback_skip_intro_outro_recap_description)),
            PlaybackSearchRow("skip-intro-offset", stringResource(Res.string.settings_playback_skip_intro_offset), stringResource(Res.string.settings_playback_skip_intro_offset_description)),
            PlaybackSearchRow("anime-skip", stringResource(Res.string.settings_playback_anime_skip), stringResource(Res.string.settings_playback_anime_skip_description)),
            PlaybackSearchRow("anime-skip-client", stringResource(Res.string.settings_playback_anime_skip_client_id), stringResource(Res.string.settings_playback_anime_skip_client_id_description)),
            PlaybackSearchRow("intro-submit", stringResource(Res.string.settings_playback_intro_submit_enabled), stringResource(Res.string.settings_playback_intro_submit_enabled_description)),
            PlaybackSearchRow("introdb-key", stringResource(Res.string.settings_playback_introdb_api_key), stringResource(Res.string.settings_playback_introdb_api_key_description)),
        ),
    )
    addPlaybackRows(
        addRow = ::addRow,
        pageLabel = playbackPage,
        section = playbackNextEpisode,
        page = SettingsPage.PlaybackUpNext,
        rows = listOf(
            PlaybackSearchRow("auto-play-next", stringResource(Res.string.settings_playback_auto_play_next_episode), stringResource(Res.string.settings_playback_auto_play_next_episode_description)),
            PlaybackSearchRow("still-watching", stringResource(Res.string.settings_playback_still_watching), stringResource(Res.string.settings_playback_still_watching_description)),
            PlaybackSearchRow("still-watching-threshold", stringResource(Res.string.settings_playback_still_watching_threshold)),
            PlaybackSearchRow("prefer-binge", stringResource(Res.string.settings_playback_prefer_binge_group), stringResource(Res.string.settings_playback_prefer_binge_group_description)),
            PlaybackSearchRow("threshold-mode", stringResource(Res.string.settings_playback_threshold_mode)),
            PlaybackSearchRow("threshold-percent", stringResource(Res.string.settings_playback_threshold_percentage), stringResource(Res.string.settings_playback_threshold_percentage_description)),
            PlaybackSearchRow("threshold-minutes", stringResource(Res.string.settings_playback_minutes_before_end), stringResource(Res.string.settings_playback_minutes_before_end_description)),
            PlaybackSearchRow("watched-threshold", stringResource(Res.string.settings_watched_threshold_title), stringResource(Res.string.settings_watched_threshold_description, 90)),
        ),
    )

    addPlaybackRows(
        addRow = ::addRow,
        pageLabel = playbackPage,
        section = pageTitles.getValue(SettingsPage.PlaybackP2p),
        page = SettingsPage.PlaybackP2p,
        rows = listOf(
            PlaybackSearchRow("p2p-enable", stringResource(Res.string.settings_p2p_title), stringResource(Res.string.settings_p2p_subtitle)),
            PlaybackSearchRow("p2p-upload", stringResource(Res.string.settings_p2p_upload_title), stringResource(if (isDesktop) Res.string.settings_p2p_upload_subtitle_desktop else Res.string.settings_p2p_upload_subtitle)),
            PlaybackSearchRow("p2p-hide-stats", stringResource(Res.string.settings_p2p_hide_stats_title), stringResource(Res.string.settings_p2p_hide_stats_subtitle)),
            PlaybackSearchRow("p2p-profile", stringResource(Res.string.settings_p2p_profile_title)),
            PlaybackSearchRow("p2p-cache-size", stringResource(Res.string.settings_p2p_cache_size_title)),
            PlaybackSearchRow("p2p-clear-cache", stringResource(Res.string.settings_p2p_clear_cache_title)),
        ),
    )
    addContinueWatchingRows(
        addRow = ::addRow,
        pageLabel = continueWatchingPage,
        section = stringResource(Res.string.settings_continue_watching_section_visibility),
        rows = listOf(
            PlaybackSearchRow(
                "show-continue-watching",
                stringResource(Res.string.settings_continue_watching_show_title),
                stringResource(Res.string.settings_continue_watching_show_description),
            ),
        ),
    )
    addContinueWatchingRows(
        addRow = ::addRow,
        pageLabel = continueWatchingPage,
        section = stringResource(Res.string.settings_continue_watching_section_up_next_behavior),
        rows = listOf(
            PlaybackSearchRow("episode-thumbnails", stringResource(Res.string.settings_continue_watching_use_episode_thumbnails_title), stringResource(Res.string.settings_continue_watching_use_episode_thumbnails_description)),
            PlaybackSearchRow("up-next", stringResource(Res.string.settings_continue_watching_up_next_title), stringResource(Res.string.settings_continue_watching_up_next_description)),
            PlaybackSearchRow("unaired-next-up", stringResource(Res.string.settings_continue_watching_show_unaired_next_up_title), stringResource(Res.string.settings_continue_watching_show_unaired_next_up_description)),
            PlaybackSearchRow("blur-next-up", stringResource(Res.string.settings_continue_watching_blur_next_up_title), stringResource(Res.string.settings_continue_watching_blur_next_up_description)),
            PlaybackSearchRow("click-action", stringResource(Res.string.settings_continue_watching_click_action_title), stringResource(Res.string.settings_continue_watching_click_action_description)),
        ),
    )
    addContinueWatchingRows(
        addRow = ::addRow,
        pageLabel = continueWatchingPage,
        section = stringResource(Res.string.settings_continue_watching_section_on_launch),
        rows = listOf(
            PlaybackSearchRow("resume-prompt", stringResource(Res.string.settings_continue_watching_resume_prompt_title), stringResource(Res.string.settings_continue_watching_resume_prompt_description)),
        ),
    )
    addContinueWatchingRows(
        addRow = ::addRow,
        pageLabel = continueWatchingPage,
        section = stringResource(Res.string.settings_continue_watching_section_card_style),
        rows = listOf(
            PlaybackSearchRow("card-show-title", stringResource(Res.string.settings_continue_watching_card_show_title_title), stringResource(Res.string.settings_continue_watching_card_show_title_description)),
            PlaybackSearchRow("card-show-badge", stringResource(Res.string.settings_continue_watching_card_show_badge_title), stringResource(Res.string.settings_continue_watching_card_show_badge_description)),
        ),
    )

    val posterSection = stringResource(Res.string.settings_poster_card_style)
    listOf(
        PlaybackSearchRow("poster-width", stringResource(Res.string.settings_poster_card_width)),
        PlaybackSearchRow("poster-radius", stringResource(Res.string.settings_poster_card_radius)),
        PlaybackSearchRow("poster-landscape", stringResource(Res.string.settings_poster_landscape_mode)),
        PlaybackSearchRow("poster-hide-labels", stringResource(Res.string.settings_poster_hide_labels)),
        PlaybackSearchRow("poster-clearlogo", stringResource(Res.string.settings_poster_always_show_landscape_clearlogo)),
        PlaybackSearchRow("poster-animated-artwork", stringResource(Res.string.settings_poster_animated_artwork)),
        PlaybackSearchRow("poster-library-badge", stringResource(Res.string.settings_poster_show_library_badge)),
        PlaybackSearchRow(
            "custom-poster-source",
            stringResource(Res.string.settings_custom_poster_title),
            stringResource(Res.string.settings_custom_poster_description),
        ),
        PlaybackSearchRow("custom-poster-screens", stringResource(Res.string.settings_custom_poster_apply_to)),
    ).forEach { row ->
        addRow(
            page = SettingsPage.PosterCustomization,
            key = "poster-${row.key}",
            title = row.title,
            description = row.description,
            pageLabel = posterStylePage,
            section = posterSection,
        )
    }

    val cardDepthSection = stringResource(Res.string.settings_card_depth_title)
    listOf(
        PlaybackSearchRow("card-depth-effect", cardDepthSection, stringResource(Res.string.settings_card_depth_description)),
        PlaybackSearchRow("card-depth-edge", stringResource(Res.string.settings_card_depth_edge)),
        PlaybackSearchRow("card-depth-sheen", stringResource(Res.string.settings_card_depth_sheen)),
        PlaybackSearchRow("card-depth-enabled", stringResource(Res.string.settings_card_depth_enabled)),
        PlaybackSearchRow("card-depth-fine-tune", stringResource(Res.string.settings_card_depth_fine_tune)),
        PlaybackSearchRow("card-depth-apply-to", stringResource(Res.string.settings_card_depth_apply_to)),
    ).forEach { row ->
        addRow(
            page = SettingsPage.PosterCustomization,
            key = "poster-${row.key}",
            title = row.title,
            description = row.description,
            pageLabel = posterStylePage,
            section = cardDepthSection,
        )
    }

    val homeLayoutSection = stringResource(Res.string.settings_homescreen_section_hero)
    listOfNotNull(
        PlaybackSearchRow("home-hero", stringResource(Res.string.settings_homescreen_show_hero), stringResource(Res.string.settings_homescreen_show_hero_description)),
        if (isDesktop) PlaybackSearchRow(
            "home-background-mode",
            stringResource(Res.string.settings_meta_background_mode),
            listOf(
                stringResource(Res.string.settings_meta_background_mode_normal),
                stringResource(Res.string.settings_meta_background_mode_cinematic),
                stringResource(Res.string.settings_meta_background_mode_dominant),
            ).joinToString(" · "),
        ) else null,
        PlaybackSearchRow("home-catalog-type", stringResource(Res.string.layout_catalog_type), stringResource(Res.string.layout_catalog_type_sub)),
        PlaybackSearchRow("home-hide-unreleased", stringResource(Res.string.layout_hide_unreleased), stringResource(Res.string.layout_hide_unreleased_sub)),
        PlaybackSearchRow("home-hero-sources", stringResource(Res.string.settings_homescreen_section_hero_sources)),
        PlaybackSearchRow("home-hero-trailer-unmuted", stringResource(Res.string.settings_hero_trailer_start_unmuted), stringResource(Res.string.settings_hero_trailer_start_unmuted_description)),
        PlaybackSearchRow("home-hero-trailer-delay", stringResource(Res.string.settings_hero_trailer_start_delay), stringResource(Res.string.settings_hero_trailer_start_delay_description)),
    ).forEach { row ->
        addRow(
            page = SettingsPage.Homescreen,
            key = row.key,
            title = row.title,
            description = row.description,
            pageLabel = homeLayoutPage,
            section = homeLayoutSection,
        )
    }

    addRow(
        page = SettingsPage.Catalogs,
        key = "catalogs-follow-addons-order",
        title = stringResource(Res.string.settings_homescreen_follow_addons_order),
        description = stringResource(Res.string.settings_homescreen_follow_addons_order_description),
        pageLabel = catalogsPage,
        section = stringResource(Res.string.settings_homescreen_section_catalogs),
    )

    val detailAppearanceSection = stringResource(Res.string.settings_meta_section_appearance)
    if (supportsPosterNavigationMotion) {
        addRow(
            page = SettingsPage.MetaScreen,
            key = "meta-poster-transition",
            title = stringResource(Res.string.settings_meta_poster_transition),
            description = stringResource(Res.string.settings_meta_poster_transition_description),
            pageLabel = detailPage,
            section = detailAppearanceSection,
        )
    }
    listOf(
        PlaybackSearchRow("meta-background-mode", stringResource(Res.string.settings_meta_background_mode), stringResource(Res.string.settings_meta_background_mode_description)),
        PlaybackSearchRow("meta-tabs", stringResource(Res.string.settings_meta_tab_layout), stringResource(Res.string.settings_meta_tab_layout_description)),
        PlaybackSearchRow(
            "meta-overall-ratings",
            stringResource(Res.string.layout_overall_ratings),
            stringResource(Res.string.layout_overall_ratings_sub_on) + " " +
                stringResource(Res.string.layout_overall_ratings_sub_off),
        ),
        PlaybackSearchRow(
            "meta-episode-ratings",
            stringResource(Res.string.layout_episode_ratings),
            listOf(
                stringResource(Res.string.layout_episode_ratings_sub),
                stringResource(Res.string.layout_ratings_show),
                stringResource(Res.string.layout_ratings_hide),
                stringResource(Res.string.layout_ratings_hide_unwatched),
            ).joinToString(" "),
        ),
        PlaybackSearchRow("meta-episode-cards", stringResource(Res.string.settings_meta_episode_cards), stringResource(Res.string.settings_meta_episode_cards_description)),
        PlaybackSearchRow("meta-shuffle", stringResource(Res.string.random_episode_title), stringResource(Res.string.layout_random_episode_sub)),
        PlaybackSearchRow("meta-blur-episodes", stringResource(Res.string.settings_meta_blur_unwatched_episodes), stringResource(Res.string.settings_meta_blur_unwatched_episodes_description)),
        PlaybackSearchRow("meta-icon-action-row", stringResource(Res.string.settings_meta_icon_action_row), stringResource(Res.string.settings_meta_icon_action_row_description)),
        PlaybackSearchRow("meta-hero-trailer-unmuted", stringResource(Res.string.settings_hero_trailer_start_unmuted), stringResource(Res.string.settings_hero_trailer_start_unmuted_description)),
        PlaybackSearchRow("meta-hero-trailer-delay", stringResource(Res.string.settings_hero_trailer_start_delay), stringResource(Res.string.settings_hero_trailer_start_delay_description)),
    ).forEach { row ->
        addRow(
            page = SettingsPage.MetaScreen,
            key = row.key,
            title = row.title,
            description = row.description,
            pageLabel = detailPage,
            section = detailAppearanceSection,
        )
    }
    val detailSectionsSection = stringResource(Res.string.settings_meta_section_sections)
    listOf(
        PlaybackSearchRow("meta-overview", stringResource(Res.string.settings_meta_overview), stringResource(Res.string.settings_meta_overview_description)),
        PlaybackSearchRow("meta-actions", stringResource(Res.string.settings_meta_actions), stringResource(Res.string.settings_meta_actions_description)),
        PlaybackSearchRow("meta-details", stringResource(Res.string.settings_meta_details), stringResource(Res.string.settings_meta_details_description)),
        PlaybackSearchRow("meta-trailers", stringResource(Res.string.settings_meta_trailers), stringResource(Res.string.settings_meta_trailers_description)),
        PlaybackSearchRow("meta-cast", stringResource(Res.string.settings_meta_cast), stringResource(Res.string.settings_meta_cast_description)),
        PlaybackSearchRow("meta-episodes", stringResource(Res.string.settings_meta_episodes), stringResource(Res.string.settings_meta_episodes_description)),
        PlaybackSearchRow("meta-production", stringResource(Res.string.settings_meta_production), stringResource(Res.string.settings_meta_production_description)),
        PlaybackSearchRow("meta-more-like-this", stringResource(Res.string.settings_meta_more_like_this), stringResource(Res.string.settings_meta_more_like_this_description)),
        PlaybackSearchRow("meta-collection", stringResource(Res.string.settings_meta_collection), stringResource(Res.string.settings_meta_collection_description)),
        PlaybackSearchRow("meta-comments", stringResource(Res.string.settings_meta_comments), stringResource(Res.string.settings_meta_comments_description)),
    ).forEach { row ->
        addRow(
            page = SettingsPage.MetaScreen,
            key = row.key,
            title = row.title,
            description = row.description,
            pageLabel = detailPage,
            section = detailSectionsSection,
        )
    }

    addPage(
        page = SettingsPage.TmdbEnrichment,
        key = "tmdb",
        title = tmdbPage,
        description = stringResource(Res.string.settings_integrations_tmdb_description),
    )
    addPage(
        page = SettingsPage.MdbListRatings,
        key = "mdblist",
        title = mdbListPage,
        description = stringResource(Res.string.settings_integrations_mdblist_description),
    )
    addPage(
        page = SettingsPage.Omdb,
        key = "omdb",
        title = omdbPage,
        description = stringResource(Res.string.settings_integrations_omdb_description),
    )
    addPage(
        page = SettingsPage.LiveTv,
        key = "live-tv",
        title = liveTvPage,
        description = stringResource(Res.string.settings_integrations_live_tv_description),
    )
    listOf(
        PlaybackSearchRow(
            "live-tv-playlist",
            stringResource(Res.string.live_tv_settings_section_playlist),
            stringResource(Res.string.live_tv_settings_description),
        ),
        PlaybackSearchRow(
            "live-tv-xtream",
            stringResource(Res.string.live_tv_xtream_title),
            stringResource(Res.string.live_tv_xtream_description),
        ),
        PlaybackSearchRow(
            "live-tv-stalker",
            stringResource(Res.string.live_tv_stalker_title),
            stringResource(Res.string.live_tv_stalker_description),
        ),
        PlaybackSearchRow(
            "live-tv-epg",
            stringResource(Res.string.live_tv_settings_section_epg),
            stringResource(Res.string.live_tv_settings_epg_description),
        ),
        PlaybackSearchRow(
            "live-tv-navigation",
            stringResource(Res.string.live_tv_settings_navigation_title),
            stringResource(Res.string.live_tv_settings_navigation_description),
        ),
        PlaybackSearchRow(
            "live-tv-reload",
            stringResource(Res.string.live_tv_settings_section_reload),
            stringResource(Res.string.live_tv_settings_reload_description),
        ),
        PlaybackSearchRow(
            "live-tv-sports-sources",
            stringResource(Res.string.live_tv_settings_section_sports_sources),
            stringResource(Res.string.live_tv_sports_sources_description),
        ),
    ).forEach { row ->
        addRow(
            page = SettingsPage.LiveTv,
            key = row.key,
            title = row.title,
            description = row.description,
            pageLabel = liveTvPage,
            section = integrationsPage,
        )
    }
    addPage(
        page = SettingsPage.Debrid,
        key = "debrid",
        title = stringResource(Res.string.compose_settings_page_debrid),
        description = stringResource(Res.string.settings_integrations_debrid_description),
    )
    listOf(
        PlaybackSearchRow("debrid-enable", stringResource(Res.string.settings_debrid_enable), stringResource(Res.string.settings_debrid_enable_description)),
        PlaybackSearchRow("debrid-cloud-library", stringResource(Res.string.settings_debrid_cloud_library), stringResource(Res.string.settings_debrid_cloud_library_description)),
        PlaybackSearchRow("debrid-resolve-with", stringResource(Res.string.settings_debrid_resolve_with), stringResource(Res.string.settings_debrid_resolve_with_description)),
        PlaybackSearchRow("debrid-formatter-detailed", stringResource(Res.string.settings_debrid_formatter_detailed_title), stringResource(Res.string.settings_debrid_formatter_detailed_subtitle)),
    ).forEach { row ->
        addRow(
            page = SettingsPage.Debrid,
            key = row.key,
            title = row.title,
            description = row.description,
            pageLabel = stringResource(Res.string.compose_settings_page_debrid),
            section = integrationsPage,
        )
    }
    // No singular MediaServer entry: that detail page needs a selected
    // connection and bounces straight back otherwise (C12); the
    // "media-servers" list entry above is the searchable target.
    addPage(
        page = SettingsPage.WebDav,
        key = "webdav",
        title = stringResource(Res.string.compose_settings_page_webdav),
        description = stringResource(Res.string.settings_integrations_webdav_description),
    )
    if (UsenetRepository.isSupported) {
        addPage(
            page = SettingsPage.Usenet,
            key = "usenet",
            title = stringResource(Res.string.compose_settings_page_usenet),
            description = stringResource(Res.string.settings_integrations_usenet_description),
        )
    }
    if (UsenetRepository.isSupported) {
        addRow(
            page = SettingsPage.Usenet,
            key = "usenet-stream-formatter",
            title = stringResource(Res.string.usenet_stream_formatter),
            description = stringResource(Res.string.usenet_stream_formatter_description),
            pageLabel = stringResource(Res.string.compose_settings_page_usenet),
            section = integrationsPage,
        )
        addPage(
            page = SettingsPage.UsenetSorting,
            key = "usenet-sorting",
            title = pageTitles.getValue(SettingsPage.UsenetSorting),
            description = stringResource(Res.string.usenet_ranking_customize_desc),
        )
        addPage(
            page = SettingsPage.UsenetDiagnostics,
            key = "usenet-diagnostics",
            title = pageTitles.getValue(SettingsPage.UsenetDiagnostics),
            description = stringResource(Res.string.usenet_diag_empty),
        )
        addPage(
            page = SettingsPage.UsenetStats,
            key = "usenet-stats",
            title = pageTitles.getValue(SettingsPage.UsenetStats),
            description = stringResource(Res.string.usenet_stats_row_desc),
        )
    }
    addRow(
        page = SettingsPage.WebDav,
        key = "webdav-add",
        title = stringResource(Res.string.webdav_add),
        description = stringResource(Res.string.webdav_add_description),
        pageLabel = stringResource(Res.string.compose_settings_page_webdav),
        section = integrationsPage,
    )
    val tmdbModulesSection = stringResource(Res.string.settings_tmdb_section_modules)
    listOf(
        PlaybackSearchRow("tmdb-enable", stringResource(Res.string.settings_tmdb_enable_enrichment), stringResource(Res.string.settings_tmdb_enable_enrichment_description), stringResource(Res.string.settings_tmdb_section_title)),
        PlaybackSearchRow("tmdb-api-key", stringResource(Res.string.settings_tmdb_personal_api_key), stringResource(Res.string.settings_tmdb_api_key_override_description), stringResource(Res.string.settings_tmdb_section_title)),
        PlaybackSearchRow("tmdb-language", stringResource(Res.string.settings_tmdb_preferred_language), stringResource(Res.string.settings_tmdb_preferred_language_description), stringResource(Res.string.settings_tmdb_section_localization)),
        PlaybackSearchRow("tmdb-trailers", stringResource(Res.string.settings_tmdb_module_trailers), stringResource(Res.string.settings_tmdb_module_trailers_description), tmdbModulesSection),
        PlaybackSearchRow("tmdb-artwork", stringResource(Res.string.settings_tmdb_module_artwork), stringResource(Res.string.settings_tmdb_module_artwork_description), tmdbModulesSection),
        PlaybackSearchRow("tmdb-basic-info", stringResource(Res.string.settings_tmdb_module_basic_info), stringResource(Res.string.settings_tmdb_module_basic_info_description), tmdbModulesSection),
        PlaybackSearchRow("tmdb-details", stringResource(Res.string.settings_tmdb_module_details), stringResource(Res.string.settings_tmdb_module_details_description), tmdbModulesSection),
        PlaybackSearchRow("tmdb-credits", stringResource(Res.string.settings_tmdb_module_credits), stringResource(Res.string.settings_tmdb_module_credits_description), tmdbModulesSection),
        PlaybackSearchRow("tmdb-companies", stringResource(Res.string.settings_tmdb_module_production_companies), stringResource(Res.string.settings_tmdb_module_production_companies_description), tmdbModulesSection),
        PlaybackSearchRow("tmdb-networks", stringResource(Res.string.settings_tmdb_module_networks), stringResource(Res.string.settings_tmdb_module_networks_description), tmdbModulesSection),
        PlaybackSearchRow("tmdb-episodes", stringResource(Res.string.settings_tmdb_module_episodes), stringResource(Res.string.settings_tmdb_module_episodes_description), tmdbModulesSection),
        PlaybackSearchRow("tmdb-season-posters", stringResource(Res.string.settings_tmdb_module_season_posters), stringResource(Res.string.settings_tmdb_module_season_posters_description), tmdbModulesSection),
        PlaybackSearchRow("tmdb-more-like-this", stringResource(Res.string.settings_tmdb_module_more_like_this), stringResource(Res.string.settings_tmdb_module_more_like_this_description), tmdbModulesSection),
        PlaybackSearchRow("tmdb-collections", stringResource(Res.string.settings_tmdb_module_collections), stringResource(Res.string.settings_tmdb_module_collections_description), tmdbModulesSection),
    ).forEach { row ->
        addRow(
            page = SettingsPage.TmdbEnrichment,
            key = row.key,
            title = row.title,
            description = row.description,
            pageLabel = tmdbPage,
            section = row.sectionOverride ?: tmdbModulesSection,
        )
    }

    listOf(
        PlaybackSearchRow("mdb-enable", stringResource(Res.string.settings_mdb_enable_ratings), stringResource(Res.string.settings_mdb_enable_ratings_description), stringResource(Res.string.settings_mdb_section_title)),
        PlaybackSearchRow("mdb-show-on-hero", stringResource(Res.string.settings_mdb_show_on_hero), stringResource(Res.string.settings_mdb_show_on_hero_description), stringResource(Res.string.settings_mdb_section_title)),
        PlaybackSearchRow("mdb-api-key", stringResource(Res.string.settings_mdb_api_key_title), stringResource(Res.string.settings_mdb_api_key_description), stringResource(Res.string.settings_mdb_section_api_key)),
        PlaybackSearchRow("mdb-imdb", stringResource(Res.string.source_imdb), "", stringResource(Res.string.settings_mdb_section_rating_providers)),
        PlaybackSearchRow("mdb-tmdb", stringResource(Res.string.source_tmdb), "", stringResource(Res.string.settings_mdb_section_rating_providers)),
        PlaybackSearchRow("mdb-tomatoes", stringResource(Res.string.source_rotten_tomatoes), "", stringResource(Res.string.settings_mdb_section_rating_providers)),
        PlaybackSearchRow("mdb-metacritic", stringResource(Res.string.source_metacritic), "", stringResource(Res.string.settings_mdb_section_rating_providers)),
        PlaybackSearchRow("mdb-trakt", stringResource(Res.string.source_trakt), "", stringResource(Res.string.settings_mdb_section_rating_providers)),
        PlaybackSearchRow("mdb-letterboxd", stringResource(Res.string.source_letterboxd), "", stringResource(Res.string.settings_mdb_section_rating_providers)),
        PlaybackSearchRow("mdb-audience", stringResource(Res.string.source_audience_score), "", stringResource(Res.string.settings_mdb_section_rating_providers)),
    ).forEach { row ->
        addRow(
            page = SettingsPage.MdbListRatings,
            key = row.key,
            title = row.title,
            description = row.description,
            pageLabel = mdbListPage,
            section = row.sectionOverride ?: stringResource(Res.string.settings_mdb_section_title),
        )
    }

    listOf(
        PlaybackSearchRow("omdb-api-key", stringResource(Res.string.settings_omdb_personal_api_key), stringResource(Res.string.settings_omdb_enter_api_key), stringResource(Res.string.settings_omdb_section_title)),
        PlaybackSearchRow("omdb-episode-ratings", stringResource(Res.string.settings_tmdb_module_episode_ratings), stringResource(Res.string.settings_tmdb_module_episode_ratings_description), stringResource(Res.string.settings_omdb_section_title)),
        PlaybackSearchRow("omdb-rating-map", stringResource(Res.string.layout_rating_map), stringResource(Res.string.layout_rating_map_sub), stringResource(Res.string.settings_omdb_section_title)),
    ).forEach { row ->
        addRow(
            page = SettingsPage.Omdb,
            key = row.key,
            title = row.title,
            description = row.description,
            pageLabel = omdbPage,
            section = row.sectionOverride ?: stringResource(Res.string.settings_omdb_section_title),
        )
    }

    if (notificationsEnabled) {
        val notificationsAlerts = stringResource(Res.string.settings_notifications_section_alerts)
        addRow(
            page = SettingsPage.Notifications,
            key = "episode-release-alerts",
            title = stringResource(Res.string.settings_notifications_episode_release_alerts),
            description = stringResource(Res.string.settings_notifications_episode_release_alerts_description),
            pageLabel = notificationsPage,
            section = notificationsAlerts,
        )
    }

    addRow(
        page = SettingsPage.TraktAuthentication,
        key = "private-viewing",
        title = stringResource(Res.string.settings_playback_private_viewing),
        description = stringResource(Res.string.settings_playback_private_viewing_description),
        pageLabel = trackingPage,
        section = stringResource(Res.string.settings_tracking_privacy_section),
        category = accountCategory,
    )
    addRow(
        page = SettingsPage.TraktAuthentication,
        key = "trakt-authentication",
        title = stringResource(Res.string.trakt_library_source_trakt),
        description = stringResource(Res.string.settings_trakt_intro_description),
        pageLabel = trackingPage,
        section = stringResource(Res.string.settings_tracking_services),
        category = accountCategory,
    )
    addRow(
        page = SettingsPage.TraktAuthentication,
        key = "simkl-authentication",
        title = stringResource(Res.string.tracking_source_simkl),
        description = stringResource(Res.string.settings_simkl_sign_in_description),
        pageLabel = trackingPage,
        section = stringResource(Res.string.settings_tracking_services),
        category = accountCategory,
    )
    addRow(
        page = SettingsPage.TraktAuthentication,
        key = "mdblist-authentication",
        title = stringResource(Res.string.tracking_source_mdblist),
        description = stringResource(Res.string.settings_mdblist_sign_in_description),
        pageLabel = trackingPage,
        section = stringResource(Res.string.settings_tracking_services),
        category = accountCategory,
    )
    addRow(
        page = SettingsPage.TraktAuthentication,
        key = "anilist-authentication",
        title = stringResource(Res.string.tracking_source_anilist),
        description = stringResource(Res.string.settings_anilist_sign_in_description),
        pageLabel = trackingPage,
        section = stringResource(Res.string.settings_tracking_services),
        category = accountCategory,
    )
    addRow(
        page = SettingsPage.TraktAuthentication,
        key = "wetrakr-authentication",
        title = stringResource(Res.string.tracking_source_wetrakr),
        description = stringResource(Res.string.settings_wetrakr_sign_in_description),
        pageLabel = trackingPage,
        section = stringResource(Res.string.settings_tracking_services),
        category = accountCategory,
    )
    addRow(
        page = SettingsPage.TraktAuthentication,
        key = "publicmetadb-authentication",
        title = stringResource(Res.string.tracking_source_publicmetadb),
        description = stringResource(Res.string.settings_publicmetadb_sign_in_description),
        pageLabel = trackingPage,
        section = stringResource(Res.string.settings_tracking_services),
        category = accountCategory,
    )
    listOf(
        PlaybackSearchRow("trakt-library-source", stringResource(Res.string.trakt_library_source_title), stringResource(Res.string.trakt_library_source_subtitle)),
        PlaybackSearchRow("trakt-watch-progress", stringResource(Res.string.trakt_watch_progress_title), stringResource(Res.string.trakt_watch_progress_subtitle)),
        PlaybackSearchRow("trakt-continue-watching-window", stringResource(Res.string.trakt_continue_watching_window), stringResource(Res.string.trakt_continue_watching_subtitle)),
        PlaybackSearchRow("trakt-comments", stringResource(Res.string.settings_trakt_comments), stringResource(Res.string.settings_trakt_comments_description)),
        PlaybackSearchRow("trakt-more-like-this-source", stringResource(Res.string.trakt_more_like_this_source_title), stringResource(Res.string.trakt_more_like_this_source_subtitle)),
        PlaybackSearchRow("tracking-in-app-rating", stringResource(Res.string.settings_tracking_in_app_rating), stringResource(Res.string.settings_tracking_in_app_rating_description)),
        PlaybackSearchRow("tracking-rewatch", stringResource(Res.string.settings_tracking_rewatch_title), stringResource(Res.string.settings_tracking_rewatch_subtitle)),
        PlaybackSearchRow("tracking-completion-threshold", stringResource(Res.string.settings_tracking_completion_title), stringResource(Res.string.settings_tracking_completion_subtitle)),
    ).forEach { row ->
        addRow(
            page = SettingsPage.TraktAuthentication,
            key = row.key,
            title = row.title,
            description = row.description,
            pageLabel = trackingPage,
            section = stringResource(Res.string.settings_tracking_features),
            category = accountCategory,
        )
    }

    return entries
}

private data class PlaybackSearchRow(
    val key: String,
    val title: String,
    val description: String = "",
    val sectionOverride: String? = null,
    val page: SettingsPage? = null,
)

private fun addPlaybackRows(
    addRow: (
        page: SettingsPage,
        key: String,
        title: String,
        description: String,
        pageLabel: String,
        section: String,
        category: String,
    ) -> Unit,
    page: SettingsPage,
    pageLabel: String,
    section: String,
    rows: List<PlaybackSearchRow>,
) {
    rows.forEach { row ->
        addRow(
            row.page ?: page,
            "playback-${row.key}",
            row.title,
            row.description,
            pageLabel,
            section,
            "",
        )
    }
}

private fun addContinueWatchingRows(
    addRow: (
        page: SettingsPage,
        key: String,
        title: String,
        description: String,
        pageLabel: String,
        section: String,
        category: String,
    ) -> Unit,
    pageLabel: String,
    section: String,
    rows: List<PlaybackSearchRow>,
) {
    rows.forEach { row ->
        addRow(
            SettingsPage.ContinueWatching,
            "continue-watching-${row.key}",
            row.title,
            row.description,
            pageLabel,
            section,
            "",
        )
    }
}

internal fun LazyListScope.settingsSearchRootContent(
    query: String,
    entries: List<SettingsSearchEntry>,
    isTablet: Boolean,
    showSearchField: Boolean,
    animateSearchField: Boolean,
    onQueryChange: (String) -> Unit,
    onTargetClick: (SettingsSearchTarget) -> Unit,
) {
    if (showSearchField || query.isNotBlank()) {
        item(key = "settings-search-field") {
            SettingsSearchRevealItem(animate = animateSearchField) {
                SettingsSearchField(
                    query = query,
                    onQueryChange = onQueryChange,
                )
            }
        }
    }

    if (query.isBlank()) return

    // Results are real lazy items (one per row) instead of one giant item
    // composing every match: a broad query matches ~245 entries, and only
    // the visible rows should compose/measure. settingsCardSegment keeps
    // the joined group-card look across items.
    val results = settingsSearchResults(
        query = query,
        entries = entries,
    )
    if (results.isEmpty()) {
        item(key = "settings-search-results-empty") {
            SettingsSearchEmptyState(isTablet = isTablet)
        }
        return
    }
    item(key = "settings-search-results-header") {
        SettingsSearchResultsHeader(isTablet = isTablet)
    }
    results.forEachIndexed { index, entry ->
        item(key = "settings-search-result-${entry.key}") {
            Column(
                modifier = Modifier.settingsCardSegment(
                    isFirst = index == 0,
                    isLast = index == results.lastIndex,
                ),
            ) {
                if (index > 0) {
                    SettingsGroupDivider(isTablet = isTablet)
                }
                SettingsNavigationRow(
                    title = entry.title,
                    description = entry.resultDescription(),
                    icon = entry.icon,
                    isTablet = isTablet,
                    onClick = { onTargetClick(entry.target) },
                )
            }
        }
    }
}

@Composable
private fun SettingsSearchResultsHeader(isTablet: Boolean) {
    val tokens = MaterialTheme.nuvio
    // Match SettingsSection's label + gap, minus the lazy item spacing the
    // list already adds between this header and the first result row.
    val sectionGap = if (isTablet) tokens.spacing.listGap else NuvioTokens.Space.s10
    val itemSpacing = LocalNuvioListItemSpacing.current ?: tokens.spacing.listGap
    Column {
        NuvioSectionLabel(
            text = stringResource(Res.string.settings_search_results_section),
            modifier = Modifier.padding(horizontal = NuvioTokens.Radius.card),
        )
        val remainingGap = sectionGap - itemSpacing
        if (remainingGap > 0.dp) {
            Spacer(modifier = Modifier.height(remainingGap))
        }
    }
}

@Composable
private fun SettingsSearchRevealItem(
    animate: Boolean,
    content: @Composable () -> Unit,
) {
    if (!animate) {
        content()
        return
    }

    val visibleState = remember {
        MutableTransitionState(false).apply {
            targetState = true
        }
    }
    AnimatedVisibility(
        visibleState = visibleState,
        enter = expandVertically(
            animationSpec = tween(durationMillis = NuvioTokens.Motion.normalMillis),
            expandFrom = Alignment.Top,
        ) + fadeIn(
            animationSpec = tween(durationMillis = NuvioTokens.Motion.fastMillis),
        ) + slideInVertically(
            animationSpec = tween(durationMillis = NuvioTokens.Motion.normalMillis),
            initialOffsetY = { -it / 4 },
        ),
    ) {
        content()
    }
}

@Composable
private fun SettingsSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        shape = RoundedCornerShape(NuvioTokens.Radius.xl),
        leadingIcon = {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = tokens.colors.textMuted,
            )
        },
        trailingIcon = if (query.isNotBlank()) {
            {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(Res.string.compose_search_clear),
                        tint = tokens.colors.textMuted,
                    )
                }
            }
        } else {
            null
        },
        placeholder = {
            Text(
                text = stringResource(Res.string.settings_search_placeholder),
                color = tokens.colors.textMuted,
                style = MaterialTheme.typography.bodyLarge,
            )
        },
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = tokens.colors.textPrimary),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = tokens.colors.borderFocus,
            unfocusedBorderColor = tokens.colors.borderDefault,
            focusedContainerColor = tokens.colors.surfaceCard,
            unfocusedContainerColor = tokens.colors.surfaceCard,
            cursorColor = tokens.colors.accent,
        ),
    )
}

@Composable
private fun SettingsSearchEmptyState(isTablet: Boolean) {
    val tokens = MaterialTheme.nuvio
    SettingsSection(
        title = stringResource(Res.string.settings_search_results_section),
        isTablet = isTablet,
    ) {
        SettingsGroup(isTablet = isTablet) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = 18.dp),
            ) {
                Text(
                    text = stringResource(Res.string.settings_search_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    color = tokens.colors.textPrimary,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

private val SearchTermSeparator = Regex("\\s+")

private fun settingsSearchResults(
    query: String,
    entries: List<SettingsSearchEntry>,
): List<SettingsSearchEntry> {
    val terms = query
        .trim()
        .foldForSearch()
        .split(SearchTermSeparator)
        .filter { it.isNotBlank() }

    if (terms.isEmpty()) return emptyList()

    // Rank title-prefix > title-contains > description > context so broad
    // queries surface the obvious setting first. sortedBy is stable, so
    // declaration order is kept within a rank.
    return entries
        .filter { entry -> terms.all { term -> entry.searchableText.contains(term) } }
        .sortedBy { entry ->
            when {
                terms.all { entry.foldedTitle.startsWith(it) } -> 0
                terms.all { entry.foldedTitle.contains(it) } -> 1
                terms.all { entry.foldedDescription.contains(it) } -> 2
                else -> 3
            }
        }
}

/**
 * Lowercase + strip Latin diacritics so "resume" matches "Résumé" and
 * accented queries match unaccented text. Common code has no Normalizer,
 * so the common Latin-1 / Latin Extended letters are folded by table;
 * other scripts pass through lowercased.
 */
internal fun String.foldForSearch(): String {
    val lowered = lowercase()
    if (lowered.all { it.code < 128 }) return lowered
    return buildString(lowered.length) {
        for (char in lowered) {
            when (char) {
                in 'à'..'å', 'ā', 'ă', 'ą', 'ǎ', 'ȁ', 'ȃ', 'ạ', 'ả', 'ấ', 'ầ', 'ẩ', 'ẫ', 'ậ', 'ắ', 'ằ', 'ẳ', 'ẵ', 'ặ' -> append('a')
                'æ', 'ǽ' -> append("ae")
                'ç', 'ć', 'ĉ', 'ċ', 'č' -> append('c')
                'ď', 'đ', 'ð' -> append('d')
                in 'è'..'ë', 'ē', 'ĕ', 'ė', 'ę', 'ě', 'ȅ', 'ȇ', 'ẹ', 'ẻ', 'ẽ', 'ế', 'ề', 'ể', 'ễ', 'ệ' -> append('e')
                'ĝ', 'ğ', 'ġ', 'ģ' -> append('g')
                'ĥ', 'ħ' -> append('h')
                in 'ì'..'ï', 'ĩ', 'ī', 'ĭ', 'į', 'ı', 'ǐ', 'ȉ', 'ȋ', 'ị', 'ỉ' -> append('i')
                'ĵ' -> append('j')
                'ķ' -> append('k')
                'ĺ', 'ļ', 'ľ', 'ŀ', 'ł' -> append('l')
                'ñ', 'ń', 'ņ', 'ň' -> append('n')
                in 'ò'..'ö', 'ø', 'ō', 'ŏ', 'ő', 'ǒ', 'ȍ', 'ȏ', 'ọ', 'ỏ', 'ố', 'ồ', 'ổ', 'ỗ', 'ộ', 'ớ', 'ờ', 'ở', 'ỡ', 'ợ' -> append('o')
                'œ' -> append("oe")
                'ŕ', 'ŗ', 'ř', 'ȑ', 'ȓ' -> append('r')
                'ś', 'ŝ', 'ş', 'š', 'ș' -> append('s')
                'ß' -> append("ss")
                'ţ', 'ť', 'ŧ', 'ț' -> append('t')
                'þ' -> append("th")
                in 'ù'..'ü', 'ũ', 'ū', 'ŭ', 'ů', 'ű', 'ų', 'ǔ', 'ȕ', 'ȗ', 'ụ', 'ủ', 'ứ', 'ừ', 'ử', 'ữ', 'ự' -> append('u')
                'ý', 'ÿ', 'ŷ' -> append('y')
                'ź', 'ż', 'ž' -> append('z')
                else -> append(char)
            }
        }
    }
}

private fun SettingsSearchEntry.resultDescription(): String {
    return description.ifBlank { contextLabel }
}
