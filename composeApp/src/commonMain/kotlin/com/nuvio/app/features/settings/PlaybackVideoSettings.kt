package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.player.AndroidLibmpvVideoOutput
import com.nuvio.app.features.player.AndroidPlaybackEngine
import com.nuvio.app.features.player.IosHardwareDecoderMode
import com.nuvio.app.features.player.localizedLabel
import com.nuvio.app.features.player.localizedDescription
import com.nuvio.app.features.player.IosTargetPrimaries
import com.nuvio.app.features.player.IosTargetTransfer
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.manualPictureInPictureSupported
import com.nuvio.app.isDesktop
import com.nuvio.app.isIos
import com.nuvio.app.isWindows
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import com.nuvio.app.features.player.PlayerSettingsUiState

@Composable
internal fun PlaybackVideoSettings(
    isTablet: Boolean,
    settings: PlayerSettingsUiState,
) {
    var showLibmpvVideoOutputDialog by remember { mutableStateOf(false) }
    var showDecoderPriorityDialog by remember { mutableStateOf(false) }
    var showIosHardwareDecoderDialog by remember { mutableStateOf(false) }
    var showIosTargetPrimariesDialog by remember { mutableStateOf(false) }
    var showIosTargetTransferDialog by remember { mutableStateOf(false) }
    var showAnimePresetDialog by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(if (isTablet) 18.dp else 12.dp)) {
        if (!isIos) {
            val decoderEnabled = !settings.externalPlayerEnabled
            val exoOptionsEnabled = decoderEnabled && (isDesktop || settings.androidPlaybackEngine != AndroidPlaybackEngine.Libmpv)
            val libmpvOptionsVisible = !isDesktop && settings.androidPlaybackEngine != AndroidPlaybackEngine.ExoPlayer
            val libmpvOptionsEnabled = decoderEnabled && libmpvOptionsVisible
            SettingsSection(
                title = stringResource(Res.string.settings_playback_section_decoder),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    if (libmpvOptionsVisible) {
                        SettingsNavigationRow(
                            title = stringResource(Res.string.settings_playback_libmpv_video_output),
                            description = settings.androidLibmpvVideoOutput.localizedLabel(),
                            enabled = libmpvOptionsEnabled,
                            isTablet = isTablet,
                            onClick = { showLibmpvVideoOutputDialog = true },
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_playback_libmpv_hardware_decoding),
                            description = stringResource(Res.string.settings_playback_libmpv_hardware_decoding_description),
                            checked = settings.androidLibmpvHardwareDecodingEnabled,
                            enabled = libmpvOptionsEnabled,
                            isTablet = isTablet,
                            onCheckedChange = PlayerSettingsRepository::setAndroidLibmpvHardwareDecodingEnabled,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_playback_libmpv_yuv420p),
                            description = stringResource(Res.string.settings_playback_libmpv_yuv420p_description),
                            checked = settings.androidLibmpvYuv420pEnabled,
                            enabled = libmpvOptionsEnabled,
                            isTablet = isTablet,
                            onCheckedChange = PlayerSettingsRepository::setAndroidLibmpvYuv420pEnabled,
                        )
                    }
                    if (libmpvOptionsVisible) SettingsGroupDivider(isTablet = isTablet)
                    SettingsNavigationRow(
                        title = stringResource(Res.string.settings_playback_decoder_priority),
                        description = decoderPriorityLabel(settings.decoderPriority),
                        enabled = exoOptionsEnabled,
                        isTablet = isTablet,
                        onClick = { showDecoderPriorityDialog = true },
                    )
                    if (!isDesktop) {
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_playback_map_dv7_to_hevc),
                            description = stringResource(Res.string.settings_playback_map_dv7_to_hevc_description),
                            checked = settings.mapDV7ToHevc,
                            enabled = exoOptionsEnabled,
                            isTablet = isTablet,
                            onCheckedChange = PlayerSettingsRepository::setMapDV7ToHevc,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_playback_tunneled_playback),
                            description = stringResource(Res.string.settings_playback_tunneled_playback_description),
                            checked = settings.tunnelingEnabled,
                            enabled = exoOptionsEnabled,
                            isTablet = isTablet,
                            onCheckedChange = PlayerSettingsRepository::setTunnelingEnabled,
                        )
                    }
                }
            }
            if (isWindows) {
                // RTX Video needs an NVIDIA GPU (enforced again in the Windows
                // bridge, which probes DXGI adapters), D3D11VA frames (so not
                // with software decoding, decoderPriority 2), and is forced
                // off in performance mode / with an external player. The
                // stored preference is kept; it just cannot be toggled or
                // take effect while gated.
                val performanceModeEnabled by PerformanceSettingsRepository.effectiveEnabled.collectAsState()
                val rtxEnabled = decoderEnabled && !performanceModeEnabled && settings.decoderPriority != 2
                SettingsSection(
                    title = stringResource(Res.string.settings_playback_nvidia_rtx_video_section),
                    isTablet = isTablet,
                ) {
                    SettingsGroup(isTablet = isTablet) {
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_playback_nvidia_rtx_super_resolution),
                            description = stringResource(Res.string.settings_playback_nvidia_rtx_super_resolution_desc),
                            checked = settings.nvidiaRtxSuperResolutionEnabled,
                            enabled = rtxEnabled,
                            isTablet = isTablet,
                            onCheckedChange = PlayerSettingsRepository::setNvidiaRtxSuperResolutionEnabled,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_playback_nvidia_rtx_hdr),
                            description = stringResource(Res.string.settings_playback_nvidia_rtx_hdr_desc),
                            checked = settings.nvidiaRtxHdrEnabled,
                            enabled = rtxEnabled,
                            isTablet = isTablet,
                            onCheckedChange = PlayerSettingsRepository::setNvidiaRtxHdrEnabled,
                        )
                    }
                }
            }
        } else {
            SettingsSection(
                title = stringResource(Res.string.settings_playback_ios_video_output),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsNavigationRow(
                        title = stringResource(Res.string.settings_playback_ios_hardware_decoder),
                        description = settings.iosHardwareDecoderMode.localizedLabel(),
                        isTablet = isTablet,
                        onClick = { showIosHardwareDecoderDialog = true },
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_playback_ios_extended_dynamic_range),
                        description = stringResource(Res.string.settings_playback_ios_extended_dynamic_range_desc),
                        checked = settings.iosExtendedDynamicRangeEnabled,
                        isTablet = isTablet,
                        onCheckedChange = PlayerSettingsRepository::setIosExtendedDynamicRangeEnabled,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_playback_ios_display_color_hint),
                        description = stringResource(Res.string.settings_playback_ios_display_color_hint_desc),
                        checked = settings.iosTargetColorspaceHintEnabled,
                        isTablet = isTablet,
                        onCheckedChange = PlayerSettingsRepository::setIosTargetColorspaceHintEnabled,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsNavigationRow(
                        title = stringResource(Res.string.settings_playback_ios_target_primaries),
                        description = settings.iosTargetPrimaries.label,
                        isTablet = isTablet,
                        onClick = { showIosTargetPrimariesDialog = true },
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsNavigationRow(
                        title = stringResource(Res.string.settings_playback_ios_target_transfer),
                        description = settings.iosTargetTransfer.label,
                        isTablet = isTablet,
                        onClick = { showIosTargetTransferDialog = true },
                    )
                }
            }
        }
        if (isDesktop) {
            SettingsSection(
                title = stringResource(Res.string.settings_playback_section_anime_enhancement),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsNavigationRow(
                        title = stringResource(Res.string.player_anime_preset_title),
                        description = stringResource(
                            Res.string.player_anime_preset_with_heavy_gpu_note,
                            stringResource(
                                when (settings.animePresetIndex) {
                                    1 -> Res.string.player_anime_preset_fast
                                    2 -> Res.string.player_anime_preset_soft
                                    3 -> Res.string.player_anime_preset_sharp
                                    else -> Res.string.player_anime_preset_off
                                },
                            ),
                        ),
                        isTablet = isTablet,
                        onClick = { showAnimePresetDialog = true },
                    )
                    // Anime4K scope (settings-final3 C24): storage/setter/
                    // consumer existed but the only UI was an unmounted
                    // in-player panel, so "all media" was unreachable.
                    if (settings.animePresetIndex > 0) {
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.player_anime_scope_all_media),
                            description = stringResource(
                                if (settings.animeAllMedia) {
                                    Res.string.player_anime_scope_all_media_desc
                                } else {
                                    Res.string.player_anime_scope_anime_only_desc
                                },
                            ),
                            checked = settings.animeAllMedia,
                            isTablet = isTablet,
                            onCheckedChange = PlayerSettingsRepository::setAnimeAllMedia,
                        )
                    }
                    // No PiP on Linux desktop: don't offer a dead toggle.
                    if (manualPictureInPictureSupported) {
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_playback_desktop_mini_player),
                            description = stringResource(Res.string.settings_playback_desktop_mini_player_description),
                            checked = settings.miniPlayerEnabled,
                            isTablet = isTablet,
                            onCheckedChange = PlayerSettingsRepository::setMiniPlayerEnabled,
                        )
                    }
                }
            }
        }
    }

    if (showAnimePresetDialog) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.player_anime_preset_title),
            options = listOf(0, 1, 2, 3),
            selected = settings.animePresetIndex,
            label = { index ->
                stringResource(
                    when (index) {
                        1 -> Res.string.player_anime_preset_fast
                        2 -> Res.string.player_anime_preset_soft
                        3 -> Res.string.player_anime_preset_sharp
                        else -> Res.string.player_anime_preset_off
                    },
                )
            },
            description = { index ->
                stringResource(
                    when (index) {
                        1 -> Res.string.player_anime_preset_fast_desc
                        2 -> Res.string.player_anime_preset_soft_desc
                        3 -> Res.string.player_anime_preset_sharp_desc
                        else -> Res.string.player_anime_preset_off_desc
                    },
                )
            },
            onSelect = {
                PlayerSettingsRepository.setAnimePresetIndex(it)
                showAnimePresetDialog = false
            },
            onDismiss = { showAnimePresetDialog = false },
        )
    }

    if (showDecoderPriorityDialog) {
        DecoderPriorityDialog(
            selectedPriority = settings.decoderPriority,
            onPrioritySelected = { priority ->
                PlayerSettingsRepository.setDecoderPriority(priority)
                showDecoderPriorityDialog = false
            },
            onDismiss = { showDecoderPriorityDialog = false },
        )
    }

    if (showLibmpvVideoOutputDialog) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.settings_playback_libmpv_video_output_dialog),
            options = AndroidLibmpvVideoOutput.entries,
            selected = settings.androidLibmpvVideoOutput,
            label = { it.localizedLabel() },
            description = { it.localizedDescription() },
            onSelect = {
                PlayerSettingsRepository.setAndroidLibmpvVideoOutput(it)
                showLibmpvVideoOutputDialog = false
            },
            onDismiss = { showLibmpvVideoOutputDialog = false },
        )
    }

    if (showIosHardwareDecoderDialog) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.settings_playback_ios_hw_decoder_dialog),
            options = IosHardwareDecoderMode.entries,
            selected = settings.iosHardwareDecoderMode,
            label = { it.localizedLabel() },
            onSelect = {
                PlayerSettingsRepository.setIosHardwareDecoderMode(it)
                showIosHardwareDecoderDialog = false
            },
            onDismiss = { showIosHardwareDecoderDialog = false },
        )
    }

    if (showIosTargetPrimariesDialog) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.settings_playback_ios_target_primaries_dialog),
            options = IosTargetPrimaries.entries,
            selected = settings.iosTargetPrimaries,
            label = { it.label },
            onSelect = {
                PlayerSettingsRepository.setIosTargetPrimaries(it)
                showIosTargetPrimariesDialog = false
            },
            onDismiss = { showIosTargetPrimariesDialog = false },
        )
    }

    if (showIosTargetTransferDialog) {
        SettingsChoiceDialog(
            title = stringResource(Res.string.settings_playback_ios_target_transfer_dialog),
            options = IosTargetTransfer.entries,
            selected = settings.iosTargetTransfer,
            label = { it.label },
            onSelect = {
                PlayerSettingsRepository.setIosTargetTransfer(it)
                showIosTargetTransferDialog = false
            },
            onDismiss = { showIosTargetTransferDialog = false },
        )
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun DecoderPriorityDialog(
    selectedPriority: Int,
    onPrioritySelected: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    // Desktop mpv semantics differ from Android ExoPlayer: 0 disables the
    // software fallback (unsupported codecs fail), 2 is hwdec=no (full
    // software decode). Label what each value actually does there.
    val options = if (isDesktop) {
        listOf(
            0 to Res.string.settings_playback_decoder_hardware_only_desktop,
            1 to Res.string.settings_playback_decoder_hardware_fallback_desktop,
            2 to Res.string.settings_playback_decoder_software_only_desktop,
        )
    } else {
        listOf(
            0 to Res.string.settings_playback_decoder_device_only,
            1 to Res.string.settings_playback_decoder_prefer_device,
            2 to Res.string.settings_playback_decoder_prefer_app,
        )
    }

    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.settings_playback_decoder_priority),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (priority, labelRes) ->
                val isSelected = priority == selectedPriority
                DialogOption(
                    text = stringResource(labelRes),
                    selected = isSelected,
                    onClick = { onPrioritySelected(priority) },
                )
            }
        }

        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.action_done),
                onClick = onDismiss,
            )
        }
    }
}

private fun decoderPriorityRes(priority: Int): StringResource = when {
    isDesktop && priority == 0 -> Res.string.settings_playback_decoder_hardware_only_desktop
    isDesktop && priority == 2 -> Res.string.settings_playback_decoder_software_only_desktop
    isDesktop -> Res.string.settings_playback_decoder_hardware_fallback_desktop
    priority == 0 -> Res.string.settings_playback_decoder_device_only
    priority == 2 -> Res.string.settings_playback_decoder_prefer_app
    else -> Res.string.settings_playback_decoder_prefer_device
}

@Composable
private fun decoderPriorityLabel(priority: Int): String = stringResource(decoderPriorityRes(priority))
