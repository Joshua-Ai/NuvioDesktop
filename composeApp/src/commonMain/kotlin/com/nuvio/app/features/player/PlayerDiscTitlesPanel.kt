package com.nuvio.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/**
 * The disc's titles (feature + extras), from the right edge like the chapters
 * panel. The list opens scrolled to the title playing; tapping a title plays
 * it, and an extra returns to the feature at the saved position when it ends.
 */
@Composable
internal fun PlayerDiscTitlesPanel(
    visible: Boolean,
    titles: List<PlayerDiscTitle>,
    activeIndex: Int,
    onTitleSelected: (Int) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()

    LaunchedEffect(visible) {
        if (visible && titles.isNotEmpty()) {
            listState.scrollToItem((activeIndex - 1).coerceIn(0, titles.lastIndex))
        }
    }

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
                title = stringResource(Res.string.player_disc_titles_count, titles.size),
            ) {
                PlayerDialogButton(
                    label = stringResource(Res.string.action_close),
                    onClick = onDismiss,
                )
            }

            Spacer(Modifier.height(16.dp))

            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxHeight(),
            ) {
                itemsIndexed(
                    titles,
                    key = { index, title -> "$index-${title.playlistName ?: title.name}" },
                ) { index, title ->
                    DiscTitleRow(
                        title = title,
                        isCurrent = index == activeIndex,
                        onClick = { onTitleSelected(index) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DiscTitleRow(
    title: PlayerDiscTitle,
    isCurrent: Boolean,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val accent = MaterialTheme.colorScheme.primary
    val shape = RoundedCornerShape(12.dp)
    val length = formatPlaybackTime(title.durationMs)
    val kind = stringResource(
        if (title.isFeature) Res.string.player_disc_title_feature else Res.string.player_disc_title_extra,
        length,
    )
    val clips = title.clipCount.takeIf { it > 0 }?.let { count ->
        stringResource(
            if (count == 1) Res.string.player_disc_title_clip else Res.string.player_disc_title_clips,
            count,
        )
    }
    val chapters = title.chapterCount.takeIf { it > 0 }?.let { count ->
        stringResource(
            if (count == 1) Res.string.player_disc_title_chapter else Res.string.player_disc_title_chapters,
            count,
        )
    }
    val audio = title.audioLanguages.takeIf { it.isNotEmpty() }
        ?.let { stringResource(Res.string.player_disc_title_audio, it.joinToString(", ") { lang -> lang.uppercase() }) }
    val subtitles = title.subtitleLanguages.takeIf { it.isNotEmpty() }
        ?.let { stringResource(Res.string.player_disc_title_subtitles, it.joinToString(", ") { lang -> lang.uppercase() }) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(tokens.colors.surfaceCard)
            .then(if (isCurrent) Modifier.border(2.dp, tokens.colors.focusRing, shape) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(modifier = Modifier.width(28.dp), contentAlignment = Alignment.Center) {
            if (isCurrent) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title.name.substringBeforeLast('.'),
                style = MaterialTheme.typography.titleMedium,
                color = if (isCurrent) accent else tokens.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(kind, clips, chapters, title.playlistName).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            listOfNotNull(audio, subtitles).forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
