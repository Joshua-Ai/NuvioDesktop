package com.nuvio.app.features.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.profiles.ProfileRepository
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.settings_backup_export
import nuvio.composeapp.generated.resources.settings_backup_export_description_desktop
import nuvio.composeapp.generated.resources.settings_backup_export_done
import nuvio.composeapp.generated.resources.settings_backup_export_failed
import nuvio.composeapp.generated.resources.settings_backup_import
import nuvio.composeapp.generated.resources.settings_backup_import_confirm_action
import nuvio.composeapp.generated.resources.settings_backup_import_confirm_message_desktop
import nuvio.composeapp.generated.resources.settings_backup_import_confirm_title
import nuvio.composeapp.generated.resources.settings_backup_import_description
import nuvio.composeapp.generated.resources.settings_backup_import_failed
import nuvio.composeapp.generated.resources.settings_backup_import_invalid
import nuvio.composeapp.generated.resources.settings_backup_import_confirm_metadata
import nuvio.composeapp.generated.resources.settings_backup_import_confirm_applied_to
import nuvio.composeapp.generated.resources.settings_backup_import_confirm_metadata_unknown
import nuvio.composeapp.generated.resources.settings_backup_import_confirm_profile_fallback
import nuvio.composeapp.generated.resources.settings_backup_import_confirm_unknown
import nuvio.composeapp.generated.resources.settings_backup_import_confirm_unknown_date
import nuvio.composeapp.generated.resources.settings_backup_importing
import nuvio.composeapp.generated.resources.settings_backup_undo_import
import nuvio.composeapp.generated.resources.settings_backup_undo_import_description
import nuvio.composeapp.generated.resources.settings_backup_section
import org.jetbrains.compose.resources.stringResource

/**
 * Export/import settings section. Unlike Enhanced there is no "include
 * sensitive info" toggle: credentials are never exported (see
 * [SettingsConfigTransfer] for the full exclusion list), and importing asks
 * for confirmation before overwriting the current profile's settings.
 */
@Composable
internal fun SettingsConfigBackupSection(isTablet: Boolean) {
    var pendingImport by remember { mutableStateOf<SettingsConfigImport?>(null) }
    val isImporting by SettingsConfigTransfer.isImporting.collectAsStateWithLifecycle()
    val undoAvailable by SettingsConfigTransfer.undoAvailable.collectAsStateWithLifecycle()
    // Recompose on profile switch so the undo row (owned by the importing
    // profile, backup-final C2) hides instead of applying to this profile.
    val profileState by ProfileRepository.state.collectAsStateWithLifecycle()
    // activeProfile is null for anonymous/no-profile state; fall back to
    // the active index so undo still shows for the importing profile.
    val showUndo = undoAvailable && SettingsConfigTransfer.isUndoAvailableForProfile(
        profileState.activeProfile?.profileIndex ?: ProfileRepository.activeProfileId,
    )

    val exportDoneText = stringResource(Res.string.settings_backup_export_done)
    val exportFailedText = stringResource(Res.string.settings_backup_export_failed)
    val importFailedText = stringResource(Res.string.settings_backup_import_failed)
    val importInvalidText = stringResource(Res.string.settings_backup_import_invalid)

    val fileLauncher = rememberSettingsConfigFileLauncher(
        onSaved = { NuvioToastController.show(exportDoneText) },
        onSaveFailed = { NuvioToastController.show(exportFailedText) },
        onLoaded = { content ->
            val config = SettingsConfigTransfer.parse(content)
            if (config == null) {
                NuvioToastController.show(importInvalidText)
            } else {
                pendingImport = config
            }
        },
        onLoadFailed = { NuvioToastController.show(importFailedText) },
    )

    SettingsSection(
        title = stringResource(Res.string.settings_backup_section),
        isTablet = isTablet,
    ) {
        SettingsGroup(isTablet = isTablet) {
            SettingsNavigationRow(
                title = stringResource(Res.string.settings_backup_export),
                description = stringResource(Res.string.settings_backup_export_description_desktop),
                // An export mid-import would capture half-applied state (C5).
                enabled = !isImporting,
                isTablet = isTablet,
                onClick = {
                    val content = runCatching { SettingsConfigTransfer.export() }.getOrNull()
                    if (content == null) {
                        NuvioToastController.show(exportFailedText)
                    } else {
                        fileLauncher.save(SettingsConfigTransfer.exportFileName(), content)
                    }
                },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsNavigationRow(
                title = stringResource(Res.string.settings_backup_import),
                description = stringResource(
                    if (isImporting) Res.string.settings_backup_importing else Res.string.settings_backup_import_description,
                ),
                enabled = !isImporting,
                isTablet = isTablet,
                onClick = fileLauncher::pick,
            )
            if (showUndo) {
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_backup_undo_import),
                    description = stringResource(Res.string.settings_backup_undo_import_description),
                    enabled = !isImporting,
                    isTablet = isTablet,
                    onClick = SettingsConfigTransfer::undoLastImport,
                )
            }
        }
    }

    pendingImport?.let { config ->
        DialogSurface(
            onDismissRequest = { pendingImport = null },
            title = stringResource(Res.string.settings_backup_import_confirm_title),
        ) {
            Text(
                text = stringResource(Res.string.settings_backup_import_confirm_message_desktop),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.nuvio.colors.textMuted,
            )
            // File metadata the export always wrote but nothing read (C3),
            // plus which profile it came from vs the active one (C4).
            val activeProfile = ProfileRepository.state.value.activeProfile
            val activeProfileFallback = stringResource(
                Res.string.settings_backup_import_confirm_profile_fallback,
                ProfileRepository.activeProfileId,
            )
            val activeLabel = activeProfile?.name?.trim()?.takeIf(String::isNotEmpty)
                ?: activeProfileFallback
            // Metadata string already reads "from profile %2$s", so the
            // fallback is the bare index (was "from profile profile 2").
            val exportedLabel = config.profileName
                ?: config.profileIndex?.toString()
            val unknownDate = stringResource(Res.string.settings_backup_import_confirm_unknown_date)
            val unknown = stringResource(Res.string.settings_backup_import_confirm_unknown)
            val appliedTo = stringResource(
                Res.string.settings_backup_import_confirm_applied_to,
                activeLabel,
            )
            Text(
                text = if (config.exportedAt != null || exportedLabel != null) {
                    stringResource(
                        Res.string.settings_backup_import_confirm_metadata,
                        config.exportedAt ?: unknownDate,
                        exportedLabel ?: unknown,
                        config.appVersion ?: unknown,
                    ) + " " + appliedTo
                } else {
                    stringResource(Res.string.settings_backup_import_confirm_metadata_unknown) +
                        " " + appliedTo
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.nuvio.colors.textMuted,
            )
            DialogButtons {
                DialogButton(
                    text = stringResource(Res.string.action_cancel),
                    onClick = { pendingImport = null },
                )
                DialogButton(
                    text = stringResource(Res.string.settings_backup_import_confirm_action),
                    onClick = {
                        pendingImport = null
                        SettingsConfigTransfer.startImport(config.settings)
                    },
                    style = DialogButtonStyle.Primary,
                )
            }
        }
    }
}
