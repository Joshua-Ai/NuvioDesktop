package com.nuvio.app.features.omdb

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.details.MetaScreenSettingsRepository
import com.nuvio.app.features.settings.SettingsGroup
import com.nuvio.app.features.settings.SettingsGroupDivider
import com.nuvio.app.features.settings.SettingsSecretTextField
import com.nuvio.app.features.settings.SettingsSection
import com.nuvio.app.features.settings.SettingsSwitchRow
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_save
import nuvio.composeapp.generated.resources.layout_rating_map
import nuvio.composeapp.generated.resources.layout_rating_map_sub
import nuvio.composeapp.generated.resources.settings_omdb_api_key_label
import nuvio.composeapp.generated.resources.settings_omdb_enter_api_key
import nuvio.composeapp.generated.resources.settings_omdb_personal_api_key
import nuvio.composeapp.generated.resources.settings_omdb_section_title
import nuvio.composeapp.generated.resources.settings_tmdb_module_episode_ratings
import nuvio.composeapp.generated.resources.settings_tmdb_module_episode_ratings_description
import org.jetbrains.compose.resources.stringResource

/**
 * OMDb settings page content (ported from NuvioMobile-Enhanced's
 * `OmdbSettingsPage`, plus the episode-ratings / rating-map toggles so
 * the whole feature is controllable from one place; the same toggles
 * also appear under meta-screen ratings settings).
 *
 * Self-contained like other Desktop settings content: collects the API
 * key and meta-screen settings itself, so wiring is a single
 * `SettingsPage.Omdb -> omdbSettingsContent(isTablet)` branch.
 *
 * The key is a credential: it is stored profile-scoped on-device only
 * and never exported in config transfer or profile sync.
 */
internal fun LazyListScope.omdbSettingsContent(isTablet: Boolean) {
    item {
        val apiKey by remember {
            OmdbSettingsRepository.ensureLoaded()
            OmdbSettingsRepository.apiKey
        }.collectAsStateWithLifecycle()
        val metaSettings by remember {
            MetaScreenSettingsRepository.ensureLoaded()
            MetaScreenSettingsRepository.uiState
        }.collectAsStateWithLifecycle()

        SettingsSection(
            title = stringResource(Res.string.settings_omdb_section_title),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                OmdbApiKeyRow(
                    isTablet = isTablet,
                    value = apiKey,
                    onApiKeyCommitted = OmdbSettingsRepository::setApiKey,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_tmdb_module_episode_ratings),
                    description = stringResource(
                        Res.string.settings_tmdb_module_episode_ratings_description,
                    ),
                    checked = metaSettings.useEpisodeRatings,
                    isTablet = isTablet,
                    onCheckedChange = MetaScreenSettingsRepository::setUseEpisodeRatings,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.layout_rating_map),
                    description = stringResource(Res.string.layout_rating_map_sub),
                    checked = metaSettings.showRatingMap,
                    isTablet = isTablet,
                    onCheckedChange = MetaScreenSettingsRepository::setShowRatingMap,
                )
            }
        }
    }
}

@Composable
private fun OmdbApiKeyRow(
    isTablet: Boolean,
    value: String,
    onApiKeyCommitted: (String) -> Unit,
) {
    val horizontalPadding = if (isTablet) 20.dp else 16.dp
    val verticalPadding = if (isTablet) 16.dp else 14.dp
    var draft by rememberSaveable(value) { mutableStateOf(value) }
    val normalizedDraft = draft.trim()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(Res.string.settings_omdb_personal_api_key),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = stringResource(Res.string.settings_omdb_enter_api_key),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SettingsSecretTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth(),
            label = stringResource(Res.string.settings_omdb_api_key_label),
        )

        Row(modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = {
                    draft = normalizedDraft
                    onApiKeyCommitted(normalizedDraft)
                },
                enabled = normalizedDraft != value,
            ) {
                Text(stringResource(Res.string.action_save))
            }
        }
    }
}
