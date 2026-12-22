package com.nuvio.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_close
import nuvio.composeapp.generated.resources.player_anime4k_status_inactive
import nuvio.composeapp.generated.resources.player_anime4k_status_off
import nuvio.composeapp.generated.resources.player_anime4k_title
import nuvio.composeapp.generated.resources.player_anime_preset_fast
import nuvio.composeapp.generated.resources.player_anime_preset_fast_desc
import nuvio.composeapp.generated.resources.player_anime_preset_off
import nuvio.composeapp.generated.resources.player_anime_preset_off_desc
import nuvio.composeapp.generated.resources.player_anime_preset_sharp
import nuvio.composeapp.generated.resources.player_anime_preset_sharp_desc
import nuvio.composeapp.generated.resources.player_anime_preset_soft
import nuvio.composeapp.generated.resources.player_anime_preset_soft_desc
import nuvio.composeapp.generated.resources.player_anime_preset_title
import nuvio.composeapp.generated.resources.player_anime_preset_with_heavy_gpu_note
import nuvio.composeapp.generated.resources.player_anime_scope_all_media
import nuvio.composeapp.generated.resources.player_anime_scope_all_media_desc
import nuvio.composeapp.generated.resources.player_anime_scope_anime_only
import nuvio.composeapp.generated.resources.player_anime_scope_anime_only_desc
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * In-player Anime4K controls (Enhanced `AnimeEnhancementControls.kt`, G6).
 *
 * Desktop adaptation: Enhanced exposes separate upscale / line-sharpen
 * toggles plus a sharpen mode, backed by `androidAnime*` settings that do
 * not exist here. Desktop's model is a single preset index (0=off..3) plus
 * an all-media scope flag, applied to mpv by `BindAnimeEnhancementEffects`
 * (which also forces the preset off in performance mode and for non-anime
 * content unless all-media is on). Writing through
 * [PlayerSettingsRepository] therefore takes effect live in the player,
 * exactly like the Settings-page preset dialog.
 *
 * There is no `AnimeEnhancementStatus` snapshot on Desktop (the native
 * overlay reports no shader status), so the badge/panel derive their status
 * line from the saved preset + performance gating instead of Enhanced's
 * source/output dimensions. Callers that know whether the current item is
 * anime can pass [animeContent] so the status line can say the preset is
 * inactive for this video; null means unknown and is treated as active.
 */

private fun animePresetLabelRes(presetIndex: Int): StringResource = when (presetIndex) {
    1 -> Res.string.player_anime_preset_fast
    2 -> Res.string.player_anime_preset_soft
    3 -> Res.string.player_anime_preset_sharp
    else -> Res.string.player_anime_preset_off
}

private fun animePresetDescriptionRes(presetIndex: Int): StringResource = when (presetIndex) {
    1 -> Res.string.player_anime_preset_fast_desc
    2 -> Res.string.player_anime_preset_soft_desc
    3 -> Res.string.player_anime_preset_sharp_desc
    else -> Res.string.player_anime_preset_off_desc
}

/**
 * Status badge kept for Compose-controls parity but deliberately not
 * mounted on Desktop: the native overlay (the controls desktop users
 * actually see) has no badge slot, and showing the saved preset in the
 * Compose metadata row would claim Anime4K is active even when
 * performance mode / non-anime gating forces it off. The panel below is
 * the wired in-player entry (video-settings button in both layers);
 * mount this only with the gated effective preset, not the saved one.
 */
@Composable
internal fun AnimeEnhancementBadge(
    presetIndex: Int,
    modifier: Modifier = Modifier,
) {
    if (presetIndex <= 0) return
    Text(
        text = "${stringResource(Res.string.player_anime4k_title)} · " +
            stringResource(animePresetLabelRes(presetIndex)),
        color = Color.White.copy(alpha = 0.92f),
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .background(Color.White.copy(alpha = 0.16f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
internal fun AnimeEnhancementPanel(
    visible: Boolean,
    settings: PlayerSettingsUiState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    animeContent: Boolean? = null,
) {
    val performanceEnabled by PerformanceSettingsRepository.effectiveEnabled.collectAsState()
    val presetIndex = settings.animePresetIndex.coerceIn(0, 3)
    // Mirrors the gating in BindAnimeEnhancementEffects.
    val activeForThisVideo = presetIndex > 0 && !performanceEnabled &&
        (settings.animeAllMedia || animeContent != false)

    PlayerSidePanel(
        visible = visible,
        onDismiss = onDismiss,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
        ) {
            PlayerPanelHeader(
                title = stringResource(Res.string.player_anime4k_title),
            ) {
                PlayerDialogButton(
                    label = stringResource(Res.string.action_close),
                    onClick = onDismiss,
                )
            }

            Spacer(Modifier.height(8.dp))

            Text(
                text = when {
                    presetIndex == 0 -> stringResource(Res.string.player_anime4k_status_off)
                    activeForThisVideo -> stringResource(
                        Res.string.player_anime_preset_with_heavy_gpu_note,
                        stringResource(animePresetLabelRes(presetIndex)),
                    )
                    else -> stringResource(Res.string.player_anime4k_status_inactive)
                },
                color = if (activeForThisVideo) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                fontSize = 13.sp,
            )

            Spacer(Modifier.height(16.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(Res.string.player_anime_preset_title),
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        (0..3).forEach { index ->
                            FilterChip(
                                selected = presetIndex == index,
                                onClick = { PlayerSettingsRepository.setAnimePresetIndex(index) },
                                label = { Text(stringResource(animePresetLabelRes(index))) },
                            )
                        }
                    }
                    Text(
                        text = stringResource(animePresetDescriptionRes(presetIndex)),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                    )
                }

                if (presetIndex > 0) {
                    AnimeEnhancementToggleRow(
                        title = stringResource(Res.string.player_anime_scope_all_media),
                        description = stringResource(
                            if (settings.animeAllMedia) {
                                Res.string.player_anime_scope_all_media_desc
                            } else {
                                Res.string.player_anime_scope_anime_only_desc
                            },
                        ),
                        checked = settings.animeAllMedia,
                        onCheckedChange = PlayerSettingsRepository::setAnimeAllMedia,
                    )
                    if (!settings.animeAllMedia) {
                        Text(
                            text = stringResource(Res.string.player_anime_scope_anime_only),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AnimeEnhancementToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            Text(text = description, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
