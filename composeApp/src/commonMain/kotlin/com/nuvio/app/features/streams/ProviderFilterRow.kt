package com.nuvio.app.features.streams

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvioDesktopDragScroll
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.core.ui.backdropControlColor
import com.nuvio.app.core.ui.nuvioFocusBorder
import com.nuvio.app.core.ui.secondaryClick
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_retry
import nuvio.composeapp.generated.resources.collections_tab_all
import nuvio.composeapp.generated.resources.streams_empty_load_failed_title
import nuvio.composeapp.generated.resources.streams_pin_source
import nuvio.composeapp.generated.resources.streams_pinned_source
import nuvio.composeapp.generated.resources.streams_refresh
import nuvio.composeapp.generated.resources.streams_unpin_source
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ProviderFilterRow(
    groups: List<AddonStreamGroup>,
    selectedFilter: String?,
    onFilterSelected: (String?) -> Unit,
    onRefresh: (() -> Unit)? = null,
    isRefreshing: Boolean = groups.any { it.isLoading },
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    spacing: Dp = 8.dp,
    refreshChip: @Composable (Boolean, () -> Unit) -> Unit = { isLoading, onClick ->
        RefreshChip(isLoading = isLoading, onClick = onClick)
    },
    filterChip: (@Composable (AddonStreamGroup?, Boolean, () -> Unit) -> Unit)? = null,
) {
    // Settled-empty/errored groups keep a chip (error dot below): dropping
    // them hid partial source failures and silently cancelled a preferred
    // or manually selected provider filter when it came back empty.
    // Settled-empty groups keep a muted chip too: dropping them made
    // "returned nothing" indistinguishable from "not installed".
    val addonGroups = groups
    val failedGroupCount = remember(groups) { groups.count { !it.error.isNullOrBlank() } }
    // Pin target per group identity, computed once per group change instead
    // of filtering/distincting every stream per chip per recomposition (C7).
    val solePins = remember(addonGroups) {
        addonGroups.associate { group -> group.addonId to group.soleSourcePin() }
    }
    val pinnedSourceIds by rememberPinnedStreamSourceIds()
    var pinSheetTarget by remember { mutableStateOf<PinTarget?>(null) }
    val chip: @Composable (AddonStreamGroup?, Boolean, () -> Unit) -> Unit =
        filterChip ?: { group, isSelected, onClick ->
            FilterChip(
                label = group?.addonName ?: stringResource(Res.string.collections_tab_all),
                isSelected = isSelected,
                hasError = group != null && !group.error.isNullOrBlank(),
                isMuted = group != null && group.streams.isEmpty() && !group.isLoading,
                isPinned = group != null && solePins[group.addonId]?.key in pinnedSourceIds,
                onClick = onClick,
                // Long-press (touch) and right-click (desktop) both offer pin/unpin.
                onLongClick = group?.let { pinnedGroup -> { pinSheetTarget = solePins[pinnedGroup.addonId] } },
            )
        }
    val allGroupIds = remember(groups) { groups.map { it.addonId } }
    LaunchedEffect(allGroupIds, selectedFilter) {
        if (selectedFilter != null && groups.none { it.addonId == selectedFilter }) {
            onFilterSelected(null)
        }
    }
    if (addonGroups.isEmpty() && onRefresh == null) return

    val scrollState = rememberScrollState()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .nuvioDesktopDragScroll(scrollState)
            .horizontalScroll(scrollState)
            .padding(contentPadding),
        horizontalArrangement = Arrangement.spacedBy(spacing),
    ) {
        if (onRefresh != null) {
            refreshChip(isRefreshing, onRefresh)
        }
        chip(null, selectedFilter == null) { onFilterSelected(null) }
        // Partial failures were previously invisible when another source
        // succeeded; the error chips plus this retry affordance surface
        // them. Retry sits right after All so it is discoverable without
        // scrolling past every provider chip.
        if (failedGroupCount > 0 && onRefresh != null && !isRefreshing) {
            FilterChip(
                label = stringResource(Res.string.action_retry),
                contentDescription = stringResource(Res.string.streams_empty_load_failed_title),
                isSelected = false,
                hasError = true,
                onClick = onRefresh,
            )
        }
        addonGroups.forEach { group ->
            chip(group, selectedFilter == group.addonId) { onFilterSelected(group.addonId) }
        }
    }

    StreamSourcePinSheet(
        target = pinSheetTarget,
        onDismiss = { pinSheetTarget = null },
    )
}

@Composable
internal fun rememberPinnedStreamSourceIds(): State<List<String>> {
    LaunchedEffect(Unit) { PinnedStreamSourcesRepository.ensureLoaded() }
    return PinnedStreamSourcesRepository.pinnedSourceIds.collectAsStateWithLifecycle()
}

/**
 * The pin identity for a group that carries a single source (or none), or null when the
 * group mixes sub-sources — those are pinned from their source header instead.
 */
internal fun AddonStreamGroup.soleSourcePin(): PinTarget? {
    if (addonId.startsWith("debrid:") || addonId == DOWNLOADED_ADDON_ID) return null
    var sourceName: String? = null
    var seenPlayable = false
    var seenSource = false
    for (stream in streams) {
        if (stream.isAddonDebridCandidate && stream.isDirectDebridStream) continue
        seenPlayable = true
        val name = stream.sourceName?.trim()?.takeIf(String::isNotEmpty)
        if (!seenSource) {
            seenSource = true
            sourceName = name
        } else if (name != sourceName) {
            return null
        }
    }
    if (streams.isNotEmpty() && !seenPlayable) return null
    return PinTarget(
        key = PinnedStreamSourcesRepository.sourceKeyFor(addonId = addonId, sourceName = sourceName),
        label = sourceName ?: addonName,
    )
}

internal data class PinTarget(val key: String, val label: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StreamSourcePinSheet(
    target: PinTarget?,
    onDismiss: () -> Unit,
) {
    if (target == null) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()
    val pinnedSourceIds by rememberPinnedStreamSourceIds()
    val isPinned = target.key in pinnedSourceIds

    NuvioModalBottomSheet(
        onDismissRequest = {
            coroutineScope.launch {
                dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
            }
        },
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = nuvioSafeBottomPadding(16.dp)),
        ) {
            Text(
                text = target.label,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            NuvioBottomSheetDivider()
            NuvioBottomSheetActionRow(
                icon = Icons.Rounded.PushPin,
                title = stringResource(
                    if (isPinned) Res.string.streams_unpin_source else Res.string.streams_pin_source,
                ),
                onClick = {
                    PinnedStreamSourcesRepository.setPinned(target.key, !isPinned)
                    coroutineScope.launch {
                        dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
                    }
                },
            )
        }
    }
}

@Composable
internal fun rememberRefreshRotation(isLoading: Boolean): Animatable<Float, AnimationVector1D> {
    val rotation = remember { Animatable(0f) }
    var hasCompletedFullRotation by remember { mutableStateOf(false) }
    LaunchedEffect(isLoading) {
        if (isLoading) {
            delay(100)
            hasCompletedFullRotation = false
            rotation.animateTo(360f, remainingTurn(rotation.value))
            hasCompletedFullRotation = true
            rotation.snapTo(0f)
            rotation.animateTo(360f, infiniteRepeatable(tween(durationMillis = 1000, easing = LinearEasing)))
        } else {
            if (hasCompletedFullRotation && rotation.value > 0f) {
                rotation.animateTo(360f, remainingTurn(rotation.value))
            }
            rotation.snapTo(0f)
            hasCompletedFullRotation = false
        }
    }
    return rotation
}

private fun remainingTurn(rotation: Float) =
    tween<Float>(durationMillis = ((360f - rotation) / 360f * 1000).toInt(), easing = LinearEasing)

@Composable
private fun RefreshChip(
    isLoading: Boolean,
    onClick: () -> Unit,
) {
    val rotation = rememberRefreshRotation(isLoading)
    FilterChip(
        icon = Icons.Rounded.Refresh,
        contentDescription = stringResource(Res.string.streams_refresh),
        iconModifier = Modifier.graphicsLayer { rotationZ = rotation.value },
        isSelected = false,
        onClick = onClick,
    )
}

@Composable
private fun FilterChip(
    label: String? = null,
    icon: ImageVector? = null,
    contentDescription: String? = null,
    iconModifier: Modifier = Modifier,
    isSelected: Boolean,
    isPinned: Boolean = false,
    hasError: Boolean = false,
    isMuted: Boolean = false,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.96f else 1f,
        animationSpec = tween(durationMillis = 140),
        label = "filter_chip_scale",
    )
    val containerColor by animateColorAsState(
        targetValue = if (isSelected) {
            MaterialTheme.colorScheme.primary
        } else {
            backdropControlColor(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
        },
        animationSpec = tween(durationMillis = 180),
        label = "filter_chip_container",
    )
    val contentColor by animateColorAsState(
        targetValue = if (isSelected) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = tween(durationMillis = 180),
        label = "filter_chip_content",
    )
    val chipShape = RoundedCornerShape(16.dp)
    val errorDescription = if (hasError) {
        stringResource(Res.string.streams_empty_load_failed_title)
    } else {
        null
    }
    Box(
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .height(44.dp)
            .clip(chipShape)
            .nuvioFocusBorder(chipShape)
            .background(containerColor)
            .semantics(mergeDescendants = true) {
                selected = isSelected
                role = Role.Tab
                // The retry chip's description used to land on a
                // non-existent icon and be discarded; error state was
                // likewise invisible to screen readers.
                val description = contentDescription
                    ?: label?.takeIf { hasError }?.let { "$it: $errorDescription" }
                if (description != null) this.contentDescription = description
            }
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .secondaryClick(onLongClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = contentColor,
                    modifier = Modifier.size(20.dp).then(iconModifier),
                )
            }
            if (hasError) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.error),
                )
            }
            if (isPinned) {
                Icon(
                    imageVector = Icons.Rounded.PushPin,
                    contentDescription = stringResource(Res.string.streams_pinned_source),
                    tint = contentColor,
                    modifier = Modifier.size(14.dp),
                )
            }
            if (label != null) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 14.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                        letterSpacing = 0.1.sp,
                    ),
                    color = if (isMuted && !isSelected) {
                        contentColor.copy(alpha = 0.55f)
                    } else {
                        contentColor
                    },
                    maxLines = 1,
                )
            }
        }
    }
}
