package com.nuvio.app.features.whatsnew

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.updater.AppUpdaterPlatform
import com.nuvio.app.features.updater.UpdateChannel
import com.nuvio.app.features.updater.UpdatePreferences
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_close
import nuvio.composeapp.generated.resources.compose_settings_page_whats_new
import nuvio.composeapp.generated.resources.whats_new_recent_releases
import nuvio.composeapp.generated.resources.whats_new_release_format
import nuvio.composeapp.generated.resources.whats_new_since_releases
import org.jetbrains.compose.resources.stringResource

/**
 * Once-per-version What's New prompt, shown on the first launch after
 * an update (see [WhatsNewPromptPolicy] for the exact rules; fresh
 * installs are seeded silently and never prompted).
 *
 * Wiring: mount once beside the other global hosts in the main app
 * content, e.g. `WhatsNewPromptHost(onOpenWhatsNew = { openSettings(WhatsNew) })`.
 * [onOpenWhatsNew] is optional; when given, the dialog offers a route
 * to the full release history in Settings.
 *
 * Cost: on a normal launch this is one small cache-file read and no
 * network. Only when an update is detected does it load the release
 * history (cache-first, one bounded request at most) to fill the
 * dialog. If that load fails, or the running version is not in the
 * published history, no dialog is shown: a load failure retries on the
 * next launch, while a successful load without a matching release
 * marks the version seen so it cannot retry forever.
 */
@Composable
internal fun WhatsNewPromptHost(
    onOpenWhatsNew: (() -> Unit)? = null,
) {
    val currentVersion = AppUpdaterPlatform.currentVersionName
    var prompt by remember { mutableStateOf<WhatsNewPromptContent?>(null) }
    var dismissed by remember { mutableStateOf(false) }

    LaunchedEffect(currentVersion) {
        if (WhatsNewSeenStore.decisionForCurrentVersion(currentVersion) !=
            WhatsNewPromptDecision.SHOW
        ) {
            return@LaunchedEffect
        }
        val lastSeenVersion = WhatsNewSeenStore.lastSeenVersion()
        val channel = if (AppUpdaterPlatform.hasSingleUpdateChannel) {
            UpdateChannel.ALL_RELEASES
        } else {
            UpdatePreferences.shared.channel.value
        }
        val content = WhatsNewRepository.load(
            channel = channel,
            currentVersion = currentVersion,
        ).getOrNull() ?: return@LaunchedEffect // offline etc.: retry next launch

        val snapshot = content.snapshot
        val currentRelease = snapshot.currentRelease
            ?: snapshot.releases.firstOrNull {
                WhatsNewSnapshotBuilder.isSameBaseVersion(it.version, currentVersion)
            }
        if (currentRelease == null) {
            // Nothing accurate to show for this build; do not retry forever.
            WhatsNewSeenStore.markSeen(currentVersion)
            return@LaunchedEffect
        }

        // Releases the user skipped over, when the history proves them:
        // everything newer than the last seen version, excluding the
        // running release itself (shown in full).
        val skippedCount = if (lastSeenVersion == null) {
            0
        } else {
            val sinceLastSeen = WhatsNewSnapshotBuilder.build(
                releases = snapshot.releases,
                currentVersion = lastSeenVersion,
            )
            if (sinceLastSeen.hasCompleteSinceVersion) {
                sinceLastSeen.sinceYourVersion.count { it.version != currentRelease.version }
            } else {
                0
            }
        }

        prompt = WhatsNewPromptContent(
            release = currentRelease,
            skippedReleaseCount = skippedCount,
        )
    }

    val visiblePrompt = prompt?.takeUnless { dismissed } ?: return
    WhatsNewPromptDialog(
        content = visiblePrompt,
        onOpenWhatsNew = onOpenWhatsNew?.let { open ->
            {
                WhatsNewSeenStore.markSeen(currentVersion)
                dismissed = true
                open()
            }
        },
        onDismiss = {
            WhatsNewSeenStore.markSeen(currentVersion)
            dismissed = true
        },
    )
}

private data class WhatsNewPromptContent(
    val release: WhatsNewRelease,
    val skippedReleaseCount: Int,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WhatsNewPromptDialog(
    content: WhatsNewPromptContent,
    onOpenWhatsNew: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    DialogSurface(onDismissRequest = onDismiss) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
        ) {
            Icon(
                imageVector = Icons.Rounded.NewReleases,
                contentDescription = null,
                modifier = Modifier.size(NuvioTokens.Icon.md),
                tint = tokens.colors.accent,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(Res.string.compose_settings_page_whats_new),
                    style = MaterialTheme.typography.titleLarge,
                    color = tokens.colors.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(
                        Res.string.whats_new_release_format,
                        content.release.version,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(Res.string.action_close),
                    tint = tokens.colors.textPrimary,
                )
            }
        }

        if (content.skippedReleaseCount > 0) {
            Text(
                // Skipped releases plus the running one.
                text = stringResource(
                    Res.string.whats_new_since_releases,
                    content.skippedReleaseCount + 1,
                ),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.textSecondary,
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            WhatsNewReleaseNotes(
                release = content.release,
                expanded = true,
                onToggle = {},
                allowToggle = false,
                showGithub = true,
            )
        }

        DialogButtons {
            if (onOpenWhatsNew != null) {
                DialogButton(
                    text = stringResource(Res.string.whats_new_recent_releases),
                    onClick = onOpenWhatsNew,
                )
            }
            DialogButton(
                text = stringResource(Res.string.action_close),
                onClick = onDismiss,
                style = DialogButtonStyle.Primary,
            )
        }
        Spacer(modifier = Modifier.size(NuvioTokens.Space.s2))
    }
}
