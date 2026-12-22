package com.nuvio.app.features.library

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.cloud.CloudLibraryItem
import com.nuvio.app.features.cloud.CloudStreamSource
import com.nuvio.app.features.cloud.CloudTitleMeta
import com.nuvio.app.features.cloud.cloudMetaFor
import com.nuvio.app.features.cloud.cloudTitleFiles
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.HomePosterCard
import com.nuvio.app.isDesktop
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.cloud_fix_match_title
import org.jetbrains.compose.resources.stringResource

internal data class CloudPosterEntry(
    val key: String,
    val meta: CloudTitleMeta?,
    val items: List<CloudLibraryItem>,
    /**
     * Lookup keys of this entry's own parsed title only (current +
     * pre-normalization form). Fix-match must operate on these, never on
     * every title in [items]: a folder item can hold several movies.
     */
    val lookupKeys: List<String> = emptyList(),
    /** Parsed filename title for this entry, for fix-match search seeding. */
    val parsedTitle: String? = null,
    val parsedIsSeries: Boolean = false,
)

/**
 * One poster entry per (item x distinct parsed title): a folder holding
 * several movies shows a poster for each instead of collapsing to the
 * first title found. Entries for the same matched title merge across
 * items; unmatched series merge across season years. An item with no
 * parseable title keeps a single filename entry.
 */
internal fun buildCloudPosterEntries(
    items: List<CloudLibraryItem>,
    metas: Map<String, CloudTitleMeta>,
): List<CloudPosterEntry> {
    class Builder(val meta: CloudTitleMeta?, val parsedTitle: String?, val parsedIsSeries: Boolean) {
        val items = linkedMapOf<String, CloudLibraryItem>()
        val lookupKeys = linkedSetOf<String>()
    }
    val entries = linkedMapOf<String, Builder>()
    items.forEach { item ->
        val parsedTitles = item.cloudTitleFiles().mapNotNull { it.parsed }.distinctBy { it.lookupKey }
        if (parsedTitles.isEmpty()) {
            val builder = entries.getOrPut(item.stableKey) { Builder(null, null, false) }
            builder.items[item.stableKey] = item
            return@forEach
        }
        parsedTitles.forEach { parsed ->
            val meta = metas.cloudMetaFor(parsed)
            val key = meta?.let { "${it.type}:${it.tmdbId}" }
                ?: if (parsed.isSeries) {
                    // Season years differ per file; one entry per show.
                    "${item.stableKey}|tv|${parsed.normalizedTitle}"
                } else {
                    "${item.stableKey}|${parsed.lookupKey}"
                }
            val builder = entries.getOrPut(key) { Builder(meta, parsed.title, parsed.isSeries) }
            builder.items[item.stableKey] = item
            builder.lookupKeys += parsed.lookupKey
            // Pre-normalization key form, so fix-match overwrites/clears
            // a stale entry cached under the old spelling too. No-year
            // legacy forms are added by override/reset themselves.
            builder.lookupKeys += parsed.legacyLookupKeys.filter {
                parsed.year == null || it.substringAfterLast('|').isNotEmpty()
            }
        }
    }
    return entries.map { (key, builder) ->
        CloudPosterEntry(
            key = key,
            meta = builder.meta,
            items = builder.items.values.toList(),
            lookupKeys = builder.lookupKeys.toList(),
            parsedTitle = builder.parsedTitle,
            parsedIsSeries = builder.parsedIsSeries,
        )
    }
}

internal fun LazyListScope.cloudPosterGrid(
    // Prebuilt + memoized by the caller: building entries here re-ran on
    // every recomposition (LazyListScope cannot remember).
    rows: List<List<CloudPosterEntry>>,
    columns: Int,
    onOpenTitle: (MetaPreview) -> Unit,
    onOpenItem: (CloudLibraryItem) -> Unit,
) {
    items(rows, key = { row -> "cloud-poster-row-" + row.first().key }) { row ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            row.forEach { entry ->
                CloudPosterEntryBox(
                    entry = entry,
                    modifier = Modifier.weight(1f),
                ) {
                    val meta = entry.meta
                    if (meta != null) {
                        val preview = MetaPreview(
                            id = meta.contentId,
                            type = meta.type,
                            name = meta.name,
                            poster = meta.poster,
                            banner = meta.background,
                            releaseInfo = meta.year?.toString(),
                        )
                        HomePosterCard(
                            item = preview,
                            onClick = {
                                CloudStreamSource.focus(meta.contentId)
                                onOpenTitle(preview)
                            },
                            onLongClick = { CloudFixMatch.entry = entry },
                        )
                    } else {
                        CloudFilenameCard(
                            item = entry.items.first(),
                            title = entry.parsedTitle,
                            onClick = { onOpenItem(entry.items.first()) },
                            onLongClick = { CloudFixMatch.entry = entry },
                        )
                    }
                }
            }
            repeat(columns - row.size) { Spacer(modifier = Modifier.weight(1f)) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CloudFilenameCard(item: CloudLibraryItem, title: String? = null, onClick: () -> Unit, onLongClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Column(modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(shape)
                .background(
                    Brush.verticalGradient(
                        listOf(colors.surfaceVariant, colors.surfaceVariant.copy(alpha = 0.55f)),
                    ),
                ),
        ) {
            Icon(
                imageVector = Icons.Rounded.Movie,
                contentDescription = null,
                tint = colors.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 18.dp).size(28.dp),
            )
            Text(
                text = title ?: item.name,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurface,
                maxLines = 6,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
            )
        }
        Text(
            text = item.providerName,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/**
 * Desktop fix-match affordances: Enhanced opens the sheet on long-press,
 * which is undiscoverable with a mouse. On desktop a right-click anywhere
 * on the card, or the edit button shown while hovering, opens it too.
 * Long-press stays wired on the cards themselves for touch.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun CloudPosterEntryBox(
    entry: CloudPosterEntry,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val hoverSource = remember(entry.key) { MutableInteractionSource() }
    val hovered by hoverSource.collectIsHoveredAsState()
    Box(
        modifier = modifier
            .hoverable(hoverSource)
            .pointerInput(entry.key) {
                awaitPointerEventScope {
                    while (true) {
                        // Initial pass so the secondary press is seen before
                        // the card's own click handling consumes it.
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.type == PointerEventType.Press && event.button == PointerButton.Secondary) {
                            event.changes.forEach { it.consume() }
                            CloudFixMatch.entry = entry
                        }
                    }
                }
            },
    ) {
        content()
        if (isDesktop && hovered) {
            IconButton(
                onClick = { CloudFixMatch.entry = entry },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = stringResource(Res.string.cloud_fix_match_title),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}
