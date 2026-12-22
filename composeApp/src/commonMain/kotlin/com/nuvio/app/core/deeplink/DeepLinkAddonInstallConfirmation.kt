package com.nuvio.app.core.deeplink

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.addons.AddAddonResult
import com.nuvio.app.features.addons.AddonRepository
import io.ktor.http.Url
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.addons_deeplink_install_body
import nuvio.composeapp.generated.resources.addons_deeplink_install_title
import nuvio.composeapp.generated.resources.addons_install_button
import nuvio.composeapp.generated.resources.addons_modal_success_message
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/**
 * Consent gate for externally triggered addon installs (`nuvio://` /
 * `stremio://` links). Any web page or app can fire those schemes, so a
 * deep link must never install silently: the consumer parks the manifest
 * URL here and [DeepLinkAddonInstallConfirmationDialog] asks first.
 *
 * Confirmation happens before the manifest is fetched — fetching first to
 * show the addon name would already send a request to an untrusted (or
 * LAN/localhost) host, and the name is attacker-controlled anyway. The
 * dialog shows the parsed host (the real destination, even if the URL
 * carries userinfo like `trusted.example@evil.example`) plus the full URL.
 * Tracking addons still go through their own consent dialog afterwards.
 */
internal object DeepLinkAddonInstallConfirmation {
    // A queue, not a single slot: a second link arriving while the
    // dialog is open (or an install is running) must neither replace
    // the URL being confirmed nor be cleared by the first install's
    // dismiss. Requests are consumed by identity, in arrival order.
    private val _pendingManifestUrls = MutableStateFlow<List<String>>(emptyList())
    val pendingManifestUrls: StateFlow<List<String>> = _pendingManifestUrls.asStateFlow()

    fun request(manifestUrl: String) {
        val pending = _pendingManifestUrls.value
        // Dedupe (same link re-fired) and keep the earliest requests when
        // flooded: takeLast(16) silently dropped the URL the user was
        // about to confirm in favour of newer, possibly hostile, links.
        if (manifestUrl in pending || pending.size >= 16) return
        _pendingManifestUrls.value = pending + manifestUrl
    }

    fun dismiss(manifestUrl: String) {
        _pendingManifestUrls.value = _pendingManifestUrls.value - manifestUrl
    }
}

@Composable
internal fun DeepLinkAddonInstallConfirmationDialog() {
    val pendingUrls by DeepLinkAddonInstallConfirmation.pendingManifestUrls.collectAsStateWithLifecycle()
    val url = pendingUrls.firstOrNull() ?: return
    val tokens = MaterialTheme.nuvio
    val coroutineScope = rememberCoroutineScope()
    var installing by remember(url) { mutableStateOf(false) }
    val host = remember(url) {
        runCatching { Url(url).host }.getOrNull()?.takeIf(String::isNotBlank) ?: url
    }

    DialogSurface(
        onDismissRequest = {
            if (!installing) DeepLinkAddonInstallConfirmation.dismiss(url)
        },
        title = stringResource(Res.string.addons_deeplink_install_title),
    ) {
        Text(
            text = stringResource(Res.string.addons_deeplink_install_body, host),
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.colors.textSecondary,
        )
        Text(
            text = url,
            style = MaterialTheme.typography.bodySmall,
            color = tokens.colors.textSecondary,
            modifier = Modifier
                .heightIn(max = 120.dp)
                .verticalScroll(rememberScrollState()),
        )
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.action_cancel),
                onClick = { DeepLinkAddonInstallConfirmation.dismiss(url) },
                enabled = !installing,
            )
            DialogButton(
                text = stringResource(Res.string.addons_install_button),
                onClick = {
                    installing = true
                    coroutineScope.launch {
                        AddonRepository.initialize()
                        val result = AddonRepository.addAddon(url)
                        // Reset before dismissing: remember(url) would
                        // otherwise keep installing=true if the same link
                        // is opened again later.
                        installing = false
                        DeepLinkAddonInstallConfirmation.dismiss(url)
                        when (result) {
                            is AddAddonResult.Success -> {
                                NuvioToastController.show(
                                    getString(Res.string.addons_modal_success_message, result.manifest.name),
                                )
                            }

                            is AddAddonResult.TrackingConsentRequired -> {
                                AddonRepository.requestTrackingConsent(result.manifest)
                            }

                            is AddAddonResult.Error -> {
                                NuvioToastController.show(result.message)
                            }
                        }
                    }
                },
                style = DialogButtonStyle.Primary,
                enabled = !installing,
                loading = installing,
            )
        }
    }
}
