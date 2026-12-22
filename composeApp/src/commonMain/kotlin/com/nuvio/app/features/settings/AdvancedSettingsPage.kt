package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.controller.audio.ControllerSoundSettings
import com.nuvio.app.controller.controllerInputEnabled
import com.nuvio.app.isDesktop
import com.nuvio.app.core.ui.Chip
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.network.DnsProvider
import com.nuvio.app.core.network.DnsResolutionState
import com.nuvio.app.core.network.DnsSettingsRepository
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.features.calendar.CalendarRepository
import com.nuvio.app.features.details.ImdbEpisodeRatingsRepository
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.mdblist.MdbListMetadataService
import com.nuvio.app.features.tmdb.TmdbMetadataService
import com.nuvio.app.features.watched.WatchedClock
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watchprogress.ContinueWatchingEnrichmentCache
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.settings_advanced_clear_cw_cache
import nuvio.composeapp.generated.resources.settings_advanced_clear_cw_cache_done
import nuvio.composeapp.generated.resources.settings_advanced_clear_cw_cache_subtitle
import nuvio.composeapp.generated.resources.settings_advanced_clear_metadata_cache
import nuvio.composeapp.generated.resources.settings_advanced_clear_metadata_cache_done
import nuvio.composeapp.generated.resources.settings_advanced_clear_metadata_cache_subtitle
import nuvio.composeapp.generated.resources.discord_rpc_activity_type_title
import nuvio.composeapp.generated.resources.discord_rpc_activity_type_description
import nuvio.composeapp.generated.resources.discord_rpc_activity_watching
import nuvio.composeapp.generated.resources.discord_rpc_activity_playing
import nuvio.composeapp.generated.resources.discord_rpc_activity_listening
import nuvio.composeapp.generated.resources.discord_rpc_activity_competing
import nuvio.composeapp.generated.resources.discord_rpc_show_title_as_name_title
import nuvio.composeapp.generated.resources.discord_rpc_show_title_as_name_description
import nuvio.composeapp.generated.resources.discord_rpc_show_poster_title
import nuvio.composeapp.generated.resources.discord_rpc_show_poster_description
import nuvio.composeapp.generated.resources.discord_rpc_show_playback_state_title
import nuvio.composeapp.generated.resources.discord_rpc_show_playback_state_description
import nuvio.composeapp.generated.resources.discord_rpc_show_timestamps_title
import nuvio.composeapp.generated.resources.discord_rpc_show_timestamps_description
import nuvio.composeapp.generated.resources.discord_rpc_hide_on_pause_title
import nuvio.composeapp.generated.resources.discord_rpc_hide_on_pause_description
import nuvio.composeapp.generated.resources.discord_rpc_show_imdb_button_title
import nuvio.composeapp.generated.resources.discord_rpc_show_imdb_button_description
import nuvio.composeapp.generated.resources.discord_rpc_private_viewing_notice
import nuvio.composeapp.generated.resources.settings_advanced_discord_rich_presence
import nuvio.composeapp.generated.resources.settings_advanced_discord_rich_presence_description
import nuvio.composeapp.generated.resources.settings_advanced_opengl_renderer
import nuvio.composeapp.generated.resources.settings_advanced_opengl_renderer_description
import nuvio.composeapp.generated.resources.settings_advanced_opengl_renderer_external_description
import nuvio.composeapp.generated.resources.settings_advanced_performance_mode
import nuvio.composeapp.generated.resources.settings_advanced_performance_mode_auto
import nuvio.composeapp.generated.resources.settings_advanced_performance_mode_auto_detected
import nuvio.composeapp.generated.resources.settings_advanced_performance_mode_auto_not_detected
import nuvio.composeapp.generated.resources.settings_advanced_performance_mode_description
import nuvio.composeapp.generated.resources.settings_advanced_performance_mode_off
import nuvio.composeapp.generated.resources.settings_advanced_performance_mode_on
import nuvio.composeapp.generated.resources.settings_advanced_section_performance
import nuvio.composeapp.generated.resources.settings_advanced_remember_last_profile
import nuvio.composeapp.generated.resources.settings_advanced_remember_last_profile_description
import nuvio.composeapp.generated.resources.settings_advanced_dns
import nuvio.composeapp.generated.resources.settings_advanced_dns_doh_format
import nuvio.composeapp.generated.resources.settings_advanced_dns_note_android
import nuvio.composeapp.generated.resources.settings_advanced_dns_note_desktop
import nuvio.composeapp.generated.resources.settings_advanced_dns_provider_filtering
import nuvio.composeapp.generated.resources.settings_advanced_dns_status_fallback
import nuvio.composeapp.generated.resources.settings_advanced_dns_status_strict_failed
import nuvio.composeapp.generated.resources.settings_advanced_dns_strict
import nuvio.composeapp.generated.resources.settings_advanced_dns_strict_description
import nuvio.composeapp.generated.resources.settings_advanced_dns_system
import nuvio.composeapp.generated.resources.settings_advanced_section_cache
import nuvio.composeapp.generated.resources.settings_advanced_section_network
import nuvio.composeapp.generated.resources.settings_advanced_section_diagnostics
import nuvio.composeapp.generated.resources.settings_advanced_section_discord
import nuvio.composeapp.generated.resources.settings_advanced_section_controller
import nuvio.composeapp.generated.resources.settings_advanced_section_startup
import nuvio.composeapp.generated.resources.settings_advanced_section_window_behavior
import nuvio.composeapp.generated.resources.settings_advanced_close_to_tray
import nuvio.composeapp.generated.resources.settings_advanced_close_to_tray_description
import nuvio.composeapp.generated.resources.settings_advanced_section_windows_graphics
import nuvio.composeapp.generated.resources.settings_advanced_controller_input
import nuvio.composeapp.generated.resources.settings_advanced_controller_input_description
import nuvio.composeapp.generated.resources.settings_advanced_controller_sounds
import nuvio.composeapp.generated.resources.settings_advanced_controller_sounds_description
import nuvio.composeapp.generated.resources.settings_advanced_sentry_reports
import nuvio.composeapp.generated.resources.settings_advanced_sentry_reports_subtitle
import nuvio.composeapp.generated.resources.settings_advanced_sentry_reports_subtitle_desktop
import nuvio.composeapp.generated.resources.sentry_disable_dialog_subtitle
import nuvio.composeapp.generated.resources.sentry_disable_dialog_subtitle_desktop
import nuvio.composeapp.generated.resources.sentry_disable_dialog_title
import nuvio.composeapp.generated.resources.sentry_enable_dialog_subtitle
import nuvio.composeapp.generated.resources.sentry_enable_dialog_subtitle_desktop
import nuvio.composeapp.generated.resources.sentry_enable_dialog_title
import nuvio.composeapp.generated.resources.sentry_help_body
import nuvio.composeapp.generated.resources.sentry_help_body_desktop
import nuvio.composeapp.generated.resources.sentry_help_title
import nuvio.composeapp.generated.resources.sentry_keep_enabled
import nuvio.composeapp.generated.resources.sentry_not_sent_body
import nuvio.composeapp.generated.resources.sentry_not_sent_title
import nuvio.composeapp.generated.resources.sentry_sent_body
import nuvio.composeapp.generated.resources.sentry_sent_body_desktop
import nuvio.composeapp.generated.resources.sentry_sent_title
import nuvio.composeapp.generated.resources.sentry_turn_off
import nuvio.composeapp.generated.resources.sentry_turn_on
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.advancedSettingsContent(
    isTablet: Boolean,
    rememberLastProfileEnabled: Boolean,
) {
    if (DesktopTraySettings.isSupported) {
        item {
            val closeToTray by remember { DesktopTraySettings.closeToTray }.collectAsStateWithLifecycle()

            SettingsSection(
                title = stringResource(Res.string.settings_advanced_section_window_behavior),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_advanced_close_to_tray),
                        description = stringResource(Res.string.settings_advanced_close_to_tray_description),
                        checked = closeToTray,
                        isTablet = isTablet,
                        onCheckedChange = DesktopTraySettings::setCloseToTray,
                    )
                }
            }
        }
    }
    item {
        SettingsSection(
            title = stringResource(Res.string.settings_advanced_section_startup),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_advanced_remember_last_profile),
                    description = stringResource(Res.string.settings_advanced_remember_last_profile_description),
                    checked = rememberLastProfileEnabled,
                    isTablet = isTablet,
                    onCheckedChange = ProfileRepository::setRememberLastProfileEnabled,
                )
            }
        }
    }
    if (DesktopRendererSettings.isSupported) {
        item {
            val externallyControlled = remember { DesktopRendererSettings.isExternallyControlled }
            var useOpenGl by remember { mutableStateOf(DesktopRendererSettings.useOpenGl) }

            SettingsSection(
                title = stringResource(Res.string.settings_advanced_section_windows_graphics),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_advanced_opengl_renderer),
                        description = stringResource(
                            if (externallyControlled) {
                                Res.string.settings_advanced_opengl_renderer_external_description
                            } else {
                                Res.string.settings_advanced_opengl_renderer_description
                            },
                        ),
                        checked = useOpenGl,
                        enabled = !externallyControlled,
                        isTablet = isTablet,
                        onCheckedChange = { enabled ->
                            DesktopRendererSettings.setUseOpenGl(enabled)
                            useOpenGl = enabled
                        },
                    )
                }
            }
        }
    }
    if (PerformanceSettingsRepository.isSupported) {
        item {
            val performanceModeFlow = remember {
                PerformanceSettingsRepository.ensureLoaded()
                PerformanceSettingsRepository.mode
            }
            val performanceMode by performanceModeFlow.collectAsStateWithLifecycle()
            val autoDetectedLowEnd = remember { PerformanceSettingsRepository.isAutoDetectedLowEnd }

            SettingsSection(
                title = stringResource(Res.string.settings_advanced_section_performance),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsChipRow(
                        title = stringResource(Res.string.settings_advanced_performance_mode),
                        description = stringResource(
                            Res.string.settings_advanced_performance_mode_description,
                        ),
                        isTablet = isTablet,
                        footer = if (performanceMode == PerformanceMode.Auto) {
                            stringResource(
                                if (autoDetectedLowEnd) {
                                    Res.string.settings_advanced_performance_mode_auto_detected
                                } else {
                                    Res.string.settings_advanced_performance_mode_auto_not_detected
                                },
                            )
                        } else {
                            null
                        },
                    ) {
                        PerformanceMode.entries.forEach { mode ->
                            Chip(
                                label = stringResource(
                                    when (mode) {
                                        PerformanceMode.Auto ->
                                            Res.string.settings_advanced_performance_mode_auto
                                        PerformanceMode.On ->
                                            Res.string.settings_advanced_performance_mode_on
                                        PerformanceMode.Off ->
                                            Res.string.settings_advanced_performance_mode_off
                                    },
                                ),
                                selected = performanceMode == mode,
                                onClick = { PerformanceSettingsRepository.setMode(mode) },
                            )
                        }
                    }
                }
            }
        }
    }
    if (SentrySettingsRepository.isSupported) {
        item {
            val sentryEnabledFlow = remember {
                SentrySettingsRepository.ensureLoaded()
                SentrySettingsRepository.enabled
            }
            val sentryEnabled by sentryEnabledFlow.collectAsStateWithLifecycle()
            var showSentryDialog by rememberSaveable { mutableStateOf(false) }

            SettingsSection(
                title = stringResource(Res.string.settings_advanced_section_diagnostics),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_advanced_sentry_reports),
                        description = stringResource(
                            if (SentrySettingsPlatform.usesDesktopCopy) {
                                Res.string.settings_advanced_sentry_reports_subtitle_desktop
                            } else {
                                Res.string.settings_advanced_sentry_reports_subtitle
                            },
                        ),
                        checked = sentryEnabled,
                        isTablet = isTablet,
                        onCheckedChange = { showSentryDialog = true },
                    )
                }
            }

            if (showSentryDialog) {
                SentrySettingsDialog(
                    enabled = sentryEnabled,
                    onConfirm = {
                        SentrySettingsRepository.setEnabled(!sentryEnabled)
                    },
                    onDismiss = {
                        showSentryDialog = false
                    },
                )
            }
        }
    }
    if (DiscordRichPresenceRepository.isSupported) {
        item {
            val discordEnabledFlow = remember {
                DiscordRichPresenceRepository.ensureLoaded()
                DiscordRichPresenceRepository.enabled
            }
            val discordEnabled by discordEnabledFlow.collectAsStateWithLifecycle()
            val discordSettings by DiscordRichPresenceRepository.settings.collectAsStateWithLifecycle()
            var showDiscordActivityTypePicker by rememberSaveable { mutableStateOf(false) }

            SettingsSection(
                title = stringResource(Res.string.settings_advanced_section_discord),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_advanced_discord_rich_presence),
                        description = stringResource(Res.string.settings_advanced_discord_rich_presence_description) +
                            "\n" + stringResource(Res.string.discord_rpc_private_viewing_notice),
                        checked = discordEnabled,
                        isTablet = isTablet,
                        onCheckedChange = DiscordRichPresenceRepository::setEnabled,
                    )
                    if (discordEnabled) {
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsNavigationRow(
                            title = stringResource(Res.string.discord_rpc_activity_type_title),
                            description = stringResource(Res.string.discord_rpc_activity_type_description),
                            isTablet = isTablet,
                            trailingContent = {
                                Text(
                                    text = discordActivityTypeLabel(
                                        DiscordActivityType.fromValue(discordSettings.activityType),
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.nuvio.colors.textMuted,
                                )
                            },
                            onClick = { showDiscordActivityTypePicker = true },
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.discord_rpc_show_title_as_name_title),
                            description = stringResource(Res.string.discord_rpc_show_title_as_name_description),
                            checked = discordSettings.showTitleAsName,
                            isTablet = isTablet,
                            onCheckedChange = DiscordRichPresenceRepository::setShowTitleAsName,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.discord_rpc_show_poster_title),
                            description = stringResource(Res.string.discord_rpc_show_poster_description),
                            checked = discordSettings.showPoster,
                            isTablet = isTablet,
                            onCheckedChange = DiscordRichPresenceRepository::setShowPoster,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.discord_rpc_show_playback_state_title),
                            description = stringResource(Res.string.discord_rpc_show_playback_state_description),
                            checked = discordSettings.showPlaybackState,
                            isTablet = isTablet,
                            onCheckedChange = DiscordRichPresenceRepository::setShowPlaybackState,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.discord_rpc_show_timestamps_title),
                            description = stringResource(Res.string.discord_rpc_show_timestamps_description),
                            checked = discordSettings.showTimestamps,
                            isTablet = isTablet,
                            onCheckedChange = DiscordRichPresenceRepository::setShowTimestamps,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.discord_rpc_show_imdb_button_title),
                            description = stringResource(Res.string.discord_rpc_show_imdb_button_description),
                            checked = discordSettings.showImdbButton,
                            isTablet = isTablet,
                            onCheckedChange = DiscordRichPresenceRepository::setShowImdbButton,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.discord_rpc_hide_on_pause_title),
                            description = stringResource(Res.string.discord_rpc_hide_on_pause_description),
                            checked = discordSettings.hideOnPause,
                            isTablet = isTablet,
                            onCheckedChange = DiscordRichPresenceRepository::setHideOnPause,
                        )
                    }
                }
            }
            if (showDiscordActivityTypePicker) {
                TrackingAdaptivePicker(
                    isTablet = isTablet,
                    title = stringResource(Res.string.discord_rpc_activity_type_title),
                    subtitle = stringResource(Res.string.discord_rpc_activity_type_description),
                    selectedValue = DiscordActivityType.fromValue(discordSettings.activityType),
                    options = DiscordActivityType.entries.map { type ->
                        TrackingPickerOption(value = type, title = discordActivityTypeLabel(type))
                    },
                    onSelected = DiscordRichPresenceRepository::setActivityType,
                    onDismiss = { showDiscordActivityTypePicker = false },
                )
            }
        }
    }
    if (ControllerSoundSettings.isSupported) {
        item {
            val soundsEnabledFlow = remember {
                ControllerSoundSettings.ensureLoaded()
                ControllerSoundSettings.enabled
            }
            val soundsEnabled by soundsEnabledFlow.collectAsStateWithLifecycle()

            SettingsSection(
                title = stringResource(Res.string.settings_advanced_section_controller),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    if (isDesktop) {
                        var inputEnabled by remember { mutableStateOf(controllerInputEnabled) }
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_advanced_controller_input),
                            description = stringResource(Res.string.settings_advanced_controller_input_description),
                            checked = inputEnabled,
                            isTablet = isTablet,
                            onCheckedChange = {
                                controllerInputEnabled = it
                                inputEnabled = it
                            },
                        )
                    }
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_advanced_controller_sounds),
                        description = stringResource(Res.string.settings_advanced_controller_sounds_description),
                        checked = soundsEnabled,
                        isTablet = isTablet,
                        onCheckedChange = ControllerSoundSettings::setEnabled,
                    )
                }
            }
        }
    }
    if (DnsSettingsRepository.isSupported) {
        item {
            val dnsProvider by remember {
                DnsSettingsRepository.ensureLoaded()
                DnsSettingsRepository.provider
            }.collectAsStateWithLifecycle()
            val dnsStrictMode by DnsSettingsRepository.strictMode.collectAsStateWithLifecycle()
            val dnsStatus by DnsSettingsRepository.status.collectAsStateWithLifecycle()
            var showDnsDialog by rememberSaveable { mutableStateOf(false) }
            SettingsSection(
                title = stringResource(Res.string.settings_advanced_section_network),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsNavigationRow(
                        title = stringResource(Res.string.settings_advanced_dns),
                        // Surface fail-open: never claim DoH is in use while
                        // lookups are silently going to the system resolver.
                        description = when (dnsStatus.state) {
                            DnsResolutionState.DOH_FALLBACK_TO_SYSTEM -> stringResource(
                                Res.string.settings_advanced_dns_status_fallback,
                                dnsProvider.displayName,
                                dnsStatus.fallbackCount,
                            )
                            DnsResolutionState.DOH_FAILED_STRICT -> stringResource(
                                Res.string.settings_advanced_dns_status_strict_failed,
                                dnsProvider.displayName,
                                dnsStatus.fallbackCount,
                            )
                            else -> dnsProviderLabel(dnsProvider)
                        },
                        isTablet = isTablet,
                        onClick = { showDnsDialog = true },
                    )
                    if (dnsProvider != DnsProvider.SYSTEM) {
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_advanced_dns_strict),
                            description = stringResource(Res.string.settings_advanced_dns_strict_description),
                            checked = dnsStrictMode,
                            isTablet = isTablet,
                            onCheckedChange = DnsSettingsRepository::setStrictMode,
                        )
                    }
                }
            }
            if (showDnsDialog) {
                DnsProviderDialog(
                    selected = dnsProvider,
                    onSelected = { provider ->
                        DnsSettingsRepository.setProvider(provider)
                        showDnsDialog = false
                    },
                    onDismiss = { showDnsDialog = false },
                )
            }
        }
    }
    item {
        SettingsConfigBackupSection(isTablet = isTablet)
    }
    item {
        SettingsSection(
            title = stringResource(Res.string.settings_advanced_section_cache),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                val scope = rememberCoroutineScope()
                var cleared by rememberSaveable { mutableStateOf(false) }
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_advanced_clear_cw_cache),
                    description = if (cleared) {
                        stringResource(Res.string.settings_advanced_clear_cw_cache_done)
                    } else {
                        stringResource(Res.string.settings_advanced_clear_cw_cache_subtitle)
                    },
                    isTablet = isTablet,
                    onClick = {
                        if (!cleared) {
                            ContinueWatchingEnrichmentCache.clearAll(ProfileRepository.activeProfileId)
                            cleared = true
                            scope.launch {
                                CalendarRepository.expireAll()
                            }
                            scope.launch {
                                WatchProgressRepository.clearLocalAndForceSnapshotRefreshFromServer(
                                    ProfileRepository.activeProfileId,
                                )
                            }
                        }
                    },
                )
                SettingsGroupDivider(isTablet = isTablet)
                var metadataCleared by rememberSaveable {
                    mutableStateOf(MetadataCacheClearer.recentlyCleared())
                }
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_advanced_clear_metadata_cache),
                    description = if (metadataCleared) {
                        stringResource(Res.string.settings_advanced_clear_metadata_cache_done)
                    } else {
                        stringResource(Res.string.settings_advanced_clear_metadata_cache_subtitle)
                    },
                    isTablet = isTablet,
                    onClick = {
                        if (!metadataCleared && !MetadataCacheClearer.recentlyCleared()) {
                            metadataCleared = true
                            MetadataCacheClearer.clear()
                        }
                    },
                )
            }
        }
    }
    item {
        DebugLogsSettingsSection(isTablet = isTablet)
    }
}

/**
 * Clear Metadata Cache action (ported from Enhanced): drops the cached
 * details metadata, TMDB/MDBList/IMDb enrichment caches, profile-insight
 * title facts, and expires the release calendar so genres, runtimes, and
 * schedules are fetched again. Cooldown-guarded like Enhanced so repeated
 * taps cannot thrash the network on low-end hardware.
 */
private object MetadataCacheClearer {
    private const val COOLDOWN_MS = 60L * 60_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var lastClearedAtEpochMs = 0L

    fun recentlyCleared(): Boolean =
        lastClearedAtEpochMs != 0L && WatchedClock.nowEpochMs() - lastClearedAtEpochMs < COOLDOWN_MS

    fun clear() {
        if (recentlyCleared()) return
        lastClearedAtEpochMs = WatchedClock.nowEpochMs()
        runCatching { MetaDetailsRepository.clear() }
        runCatching { TmdbMetadataService.trimCaches() }
        runCatching { MdbListMetadataService.clearCache() }
        runCatching { ImdbEpisodeRatingsRepository.clearCache() }
        scope.launch {
            runCatching { clearProfileInsightTitleFacts() }
            runCatching { CalendarRepository.expireAll() }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun SentrySettingsDialog(
    enabled: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(
                        if (enabled) {
                            Res.string.sentry_disable_dialog_title
                        } else {
                            Res.string.sentry_enable_dialog_title
                        },
                    ),
    ) {
        Text(
            text = stringResource(
                when {
                    enabled && SentrySettingsPlatform.usesDesktopCopy -> {
                        Res.string.sentry_disable_dialog_subtitle_desktop
                    }
                    enabled -> Res.string.sentry_disable_dialog_subtitle
                    SentrySettingsPlatform.usesDesktopCopy -> {
                        Res.string.sentry_enable_dialog_subtitle_desktop
                    }
                    else -> Res.string.sentry_enable_dialog_subtitle
                },
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = tokens.colors.textMuted,
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
        ) {
            SentryInfoSection(
                title = stringResource(Res.string.sentry_help_title),
                body = stringResource(
                    if (SentrySettingsPlatform.usesDesktopCopy) {
                        Res.string.sentry_help_body_desktop
                    } else {
                        Res.string.sentry_help_body
                    },
                ),
            )
            SentryInfoSection(
                title = stringResource(Res.string.sentry_sent_title),
                body = stringResource(
                    if (SentrySettingsPlatform.usesDesktopCopy) {
                        Res.string.sentry_sent_body_desktop
                    } else {
                        Res.string.sentry_sent_body
                    },
                ),
            )
            SentryInfoSection(
                title = stringResource(Res.string.sentry_not_sent_title),
                body = stringResource(Res.string.sentry_not_sent_body),
            )
        }
        DialogButtons {
            DialogButton(
                text = stringResource(
                        if (enabled) {
                            Res.string.sentry_keep_enabled
                        } else {
                            Res.string.action_cancel
                        },
                    ),
                onClick = onDismiss,
            )
            DialogButton(
                text = stringResource(
                        if (enabled) {
                            Res.string.sentry_turn_off
                        } else {
                            Res.string.sentry_turn_on
                        },
                    ),
                onClick = {
                    onConfirm()
                    onDismiss()
                },
                style = DialogButtonStyle.Primary,
            )
        }
    }
}

@Composable
private fun SentryInfoSection(
    title: String,
    body: String,
) {
    val tokens = MaterialTheme.nuvio
    Column(
        verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = tokens.colors.textPrimary,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.colors.textMuted,
        )
    }
}


@androidx.compose.runtime.Composable
private fun discordActivityTypeLabel(type: DiscordActivityType): String = stringResource(
    when (type) {
        DiscordActivityType.Watching -> Res.string.discord_rpc_activity_watching
        DiscordActivityType.Playing -> Res.string.discord_rpc_activity_playing
        DiscordActivityType.Listening -> Res.string.discord_rpc_activity_listening
        DiscordActivityType.Competing -> Res.string.discord_rpc_activity_competing
    },
)

@Composable
private fun dnsProviderLabel(provider: DnsProvider): String =
    if (provider == DnsProvider.SYSTEM) {
        stringResource(Res.string.settings_advanced_dns_system)
    } else {
        stringResource(Res.string.settings_advanced_dns_doh_format, provider.displayName)
    }

@Composable
private fun DnsProviderDialog(
    selected: DnsProvider,
    onSelected: (DnsProvider) -> Unit,
    onDismiss: () -> Unit,
) {
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.settings_advanced_dns),
        // Platform-accurate coverage note: OkHttp clients only; the paths
        // that keep using system DNS differ between desktop and Android.
        message = stringResource(
            if (isDesktop) {
                Res.string.settings_advanced_dns_note_desktop
            } else {
                Res.string.settings_advanced_dns_note_android
            },
        ),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8)) {
            DnsProvider.entries.forEach { provider ->
                DialogOption(
                    text = when {
                        provider == DnsProvider.SYSTEM ->
                            stringResource(Res.string.settings_advanced_dns_system)
                        provider.filtersContent -> stringResource(
                            Res.string.settings_advanced_dns_provider_filtering,
                            provider.displayName,
                        )
                        else -> provider.displayName
                    },
                    selected = provider == selected,
                    onClick = { onSelected(provider) },
                )
            }
        }
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.action_cancel),
                onClick = onDismiss,
            )
        }
    }
}
