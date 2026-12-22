package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.ImeAction
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.nuvio
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.format.formatLocalDateTime
import com.nuvio.app.features.anilist.AniListAuthError
import com.nuvio.app.features.anilist.AniListConfig
import com.nuvio.app.features.anilist.AniListSyncError
import com.nuvio.app.features.anilist.AniListTracker
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import com.nuvio.app.features.watchprogress.WatchProgressSourceCoordinator
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AniListProviderCard(modifier: Modifier = Modifier) {
    val auth by remember { AniListTracker.ensureLoaded(); AniListTracker.authState }.collectAsStateWithLifecycle()
    val sync by AniListTracker.sync.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val syncStatus = sync.takeIf { it.scope == auth.scope }
    var showPasteDialog by rememberSaveable { mutableStateOf(false) }
    Column(modifier = modifier) {
    TrackingProviderCard(
        brand = TrackingBrand.ANILIST,
        mode = when {
            auth.isAuthenticated -> TrackingConnectionCardMode.CONNECTED
            auth.awaitingApproval -> TrackingConnectionCardMode.AWAITING_APPROVAL
            else -> TrackingConnectionCardMode.DISCONNECTED
        },
        credentialsConfigured = AniListTracker.hasRequiredCredentials(),
        isLoading = auth.isBusy,
        connectedLabel = stringResource(
            Res.string.settings_anilist_connected_as,
            auth.viewer?.name ?: stringResource(Res.string.settings_anilist_account_fallback),
        ),
        connectedDescription = stringResource(Res.string.settings_anilist_connected_description),
        signInDescription = stringResource(Res.string.settings_anilist_sign_in_description),
        finishSignInLabel = stringResource(Res.string.settings_anilist_finish_sign_in),
        approvalDescription = stringResource(Res.string.settings_anilist_approval_description),
        connectLabel = stringResource(Res.string.settings_anilist_connect),
        openLoginLabel = stringResource(Res.string.settings_anilist_open_login),
        disconnectLabel = stringResource(Res.string.settings_anilist_disconnect),
        missingCredentialsMessage = stringResource(Res.string.settings_anilist_missing_credentials),
        syncLabel = stringResource(Res.string.settings_anilist_sync_now),
        isSyncing = syncStatus?.isLoading == true,
        statusMessage = when {
            syncStatus?.isLoading == true -> stringResource(Res.string.settings_anilist_syncing)
            auth.isAuthenticated && syncStatus?.snapshot?.checkedAtEpochMs != null -> stringResource(
                Res.string.settings_anilist_last_synced,
                formatLocalDateTime(syncStatus.snapshot.checkedAtEpochMs),
            )
            else -> null
        },
        errorMessage = aniListAccountError(auth.error, syncStatus?.error),
        websiteLabel = stringResource(Res.string.settings_anilist_visit),
        websiteUrl = AniListConfig.WEBSITE_URL,
        onConnectRequested = { AniListTracker.connect() },
        onResumeAuthorization = { AniListTracker.pendingAuthorizationUrl() },
        onCancelAuthorization = { AniListTracker.cancelAuthorization() },
        onDisconnect = { AniListTracker.disconnect() },
        onSyncRequested = {
            scope.launch {
                WatchProgressSourceCoordinator.refreshProviderAndActiveSource(
                    profileId = auth.scope.profileId,
                    providerId = TrackingProviderId.ANILIST,
                    refreshProvider = {
                        AniListTracker.sync.refresh(TrackingRefreshIntent.USER_INITIATED)
                        AniListTracker.sync.state.value.let { it.scope == auth.scope && it.hasLoaded && it.error == null }
                    },
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
    if (!auth.isAuthenticated) {
        // Desktop implicit-OAuth fallback: the browser may not deliver the
        // nuvio:// redirect, so let the user paste the callback URL/token.
        TextButton(onClick = { showPasteDialog = true }) {
            Text(stringResource(Res.string.settings_anilist_paste_link))
        }
    }
    }
    if (showPasteDialog && !auth.isAuthenticated) {
        AniListPasteCallbackDialog(
            isBusy = auth.isBusy,
            onConnect = { input ->
                if (AniListTracker.connectWithPastedCallback(input)) {
                    showPasteDialog = false
                    true
                } else {
                    false
                }
            },
            onDismiss = { showPasteDialog = false },
        )
    }
}

@Composable
private fun AniListPasteCallbackDialog(
    isBusy: Boolean,
    onConnect: suspend (String) -> Boolean,
    onDismiss: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val scope = rememberCoroutineScope()
    var input by rememberSaveable { mutableStateOf("") }
    var showInvalid by rememberSaveable { mutableStateOf(false) }
    // The pasted token is validated against AniList before anything is stored, so
    // connecting is async: keep the dialog open (busy) until it succeeds or fails.
    var submitting by remember { mutableStateOf(false) }
    val busy = isBusy || submitting
    val trimmed = input.trim()
    fun submit() {
        if (trimmed.isEmpty() || busy) return
        submitting = true
        showInvalid = false
        scope.launch {
            try {
                showInvalid = !onConnect(trimmed)
            } finally {
                submitting = false
            }
        }
    }
    DialogSurface(
        onDismissRequest = { if (!busy) onDismiss() },
        title = stringResource(Res.string.settings_anilist_paste_title),
        message = stringResource(Res.string.settings_anilist_paste_description),
    ) {
        SettingsSecretTextField(
            value = input,
            onValueChange = {
                input = it
                showInvalid = false
            },
            label = stringResource(Res.string.settings_anilist_paste_label),
            modifier = Modifier.fillMaxWidth(),
            isError = showInvalid,
            enabled = !busy,
            imeAction = ImeAction.Done,
            keyboardActions = KeyboardActions(onDone = { submit() }),
        )
        if (showInvalid) {
            Text(
                text = stringResource(Res.string.settings_anilist_paste_invalid),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.danger,
            )
        }
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.action_cancel),
                onClick = onDismiss,
                enabled = !busy,
            )
            DialogButton(
                text = stringResource(Res.string.settings_anilist_paste_action),
                onClick = { submit() },
                style = DialogButtonStyle.Primary,
                enabled = trimmed.isNotEmpty() && !busy,
                loading = busy,
            )
        }
    }
}

@Composable
private fun aniListAccountError(auth: AniListAuthError?, sync: AniListSyncError?): String? = when {
    auth == AniListAuthError.ACCESS_DENIED -> stringResource(Res.string.settings_anilist_auth_denied)
    auth == AniListAuthError.INVALID_CALLBACK -> stringResource(Res.string.settings_anilist_auth_invalid)
    auth == AniListAuthError.AUTHORIZATION_REVOKED || auth == AniListAuthError.AUTHORIZATION_EXPIRED ->
        stringResource(Res.string.settings_anilist_auth_revoked)
    sync == AniListSyncError.RATE_LIMIT -> stringResource(Res.string.settings_anilist_rate_limited)
    sync == AniListSyncError.AUTHORIZATION_REVOKED -> stringResource(Res.string.settings_anilist_auth_revoked)
    sync == AniListSyncError.UNAVAILABLE -> stringResource(Res.string.settings_anilist_unavailable)
    else -> null
}
