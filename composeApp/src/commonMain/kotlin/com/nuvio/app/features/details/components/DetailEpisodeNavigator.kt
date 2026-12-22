package com.nuvio.app.features.details.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioFocusBorder
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.core.ui.withDuplicateSafeLazyKeys
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.buildPlaybackVideoId
import com.nuvio.app.features.watching.application.WatchingState
import com.nuvio.app.isDesktop
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.episode_navigator_clear_search
import nuvio.composeapp.generated.resources.episode_navigator_count
import nuvio.composeapp.generated.resources.episode_navigator_episode_number
import nuvio.composeapp.generated.resources.episode_navigator_go
import nuvio.composeapp.generated.resources.episode_navigator_go_to
import nuvio.composeapp.generated.resources.episode_navigator_go_to_help
import nuvio.composeapp.generated.resources.episode_navigator_go_to_title
import nuvio.composeapp.generated.resources.episode_navigator_no_match
import nuvio.composeapp.generated.resources.episode_navigator_out_of_range
import nuvio.composeapp.generated.resources.episode_navigator_search_hint
import nuvio.composeapp.generated.resources.episode_navigator_sort
import nuvio.composeapp.generated.resources.episode_navigator_sort_first_to_last
import nuvio.composeapp.generated.resources.episode_navigator_sort_highest_rated
import nuvio.composeapp.generated.resources.episode_navigator_sort_last_to_first
import nuvio.composeapp.generated.resources.episode_navigator_sort_newest_aired
import nuvio.composeapp.generated.resources.episode_navigator_sort_title
import nuvio.composeapp.generated.resources.episode_navigator_sort_unwatched_first
import org.jetbrains.compose.resources.stringResource

internal enum class EpisodeSortOrder {
    FirstToLast,
    LastToFirst,
    HighestRated,
    NewestAired,
    UnwatchedFirst,
}

@Stable
internal class EpisodeNavigatorState {
    var selectedSeason by mutableStateOf<Int?>(null)
    var query by mutableStateOf("")

    /**
     * [query] after a short debounce (see EpisodeNavigatorBar): filtering a
     * long season re-scans every title/overview, so it must not run per
     * keystroke on low-end hardware. Clearing is immediate.
     */
    var debouncedQuery by mutableStateOf("")
    var sort by mutableStateOf(EpisodeSortOrder.FirstToLast)
    var highlightedEpisodeKey by mutableStateOf<String?>(null)
    var goToSheetVisible by mutableStateOf(false)
    var sortSheetVisible by mutableStateOf(false)

    /** Measured height of the sticky navigator bar; jump scrolling lands below it. */
    var stickyBarHeightPx by mutableStateOf(0)

    fun selectSeason(season: Int) {
        if (selectedSeason == season) return
        selectedSeason = season
        query = ""
        debouncedQuery = ""
        highlightedEpisodeKey = null
    }

    fun clearQuery() {
        query = ""
        debouncedQuery = ""
    }

    // Single-entry memo for shownEpisodes(): the lazy-list DSL and the
    // season AnimatedContent re-run on every recomposition (progress,
    // watched, ratings emissions), and re-filtering/sorting a long season
    // each time is main-thread waste. Identity keys: callers pass the
    // exact progress/watched/ratings objects the closures capture, so a
    // new emission (new object) invalidates and an unchanged one hits.
    private var cachedEpisodes: List<MetaVideo>? = null
    private var cachedQuery: String? = null
    private var cachedSort: EpisodeSortOrder? = null
    private var cachedProgressRef: Any? = null
    private var cachedWatchedRef: Any? = null
    private var cachedRatingsRef: Any? = null
    private var cachedShown: List<MetaVideo>? = null

    internal fun shownEpisodes(
        episodes: List<MetaVideo>,
        progressRef: Any?,
        watchedRef: Any?,
        ratingsRef: Any?,
        isWatched: (MetaVideo) -> Boolean,
        ratingFor: (MetaVideo) -> Double? = { it.rating },
    ): List<MetaVideo> {
        val hit = cachedShown
        if (hit != null &&
            cachedEpisodes === episodes &&
            cachedQuery == debouncedQuery &&
            cachedSort == sort &&
            cachedProgressRef === progressRef &&
            cachedWatchedRef === watchedRef &&
            cachedRatingsRef === ratingsRef
        ) {
            return hit
        }
        val shown = episodes.filteredAndSortedForNavigator(
            query = debouncedQuery,
            sort = sort,
            isWatched = isWatched,
            ratingFor = ratingFor,
        )
        cachedEpisodes = episodes
        cachedQuery = debouncedQuery
        cachedSort = sort
        cachedProgressRef = progressRef
        cachedWatchedRef = watchedRef
        cachedRatingsRef = ratingsRef
        cachedShown = shown
        return shown
    }
}

@Composable
internal fun rememberEpisodeNavigatorState(metaId: String): EpisodeNavigatorState =
    rememberSaveable(metaId, saver = episodeNavigatorStateSaver) { EpisodeNavigatorState() }

/** Keeps the selected season across configuration changes; the rest is transient UI state. */
private val episodeNavigatorStateSaver = Saver<EpisodeNavigatorState, List<Int?>>(
    save = { listOf(it.selectedSeason) },
    restore = { saved -> EpisodeNavigatorState().apply { selectedSeason = saved.firstOrNull() } },
)

internal fun MetaVideo.navigatorKey(): String = "$season:$episode:$id"

/**
 * Desktop [MetaVideo] only carries a single [MetaVideo.rating]; the details screen also has an
 * IMDb episode-rating map, so [ratingFor] lets callers prefer that for HighestRated.
 */
internal fun List<MetaVideo>.filteredAndSortedForNavigator(
    query: String,
    sort: EpisodeSortOrder,
    isWatched: (MetaVideo) -> Boolean,
    ratingFor: (MetaVideo) -> Double? = { it.rating },
): List<MetaVideo> {
    val trimmed = query.trim()
    val filtered = if (trimmed.isEmpty()) this else filter { it.matchesEpisodeQuery(trimmed) }
    return when (sort) {
        EpisodeSortOrder.FirstToLast -> filtered
        EpisodeSortOrder.LastToFirst -> filtered.asReversed()
        EpisodeSortOrder.HighestRated -> filtered.sortedByDescending { ratingFor(it) ?: -1.0 }
        EpisodeSortOrder.NewestAired -> filtered.sortedByDescending { it.released.orEmpty() }
        EpisodeSortOrder.UnwatchedFirst -> filtered.sortedBy { isWatched(it) }
    }
}

private fun MetaVideo.matchesEpisodeQuery(query: String): Boolean {
    // A purely numeric query means "episode N" (matching the highlight
    // no-op and the go-to sheet); it must not also match every title or
    // overview that happens to contain those digits.
    query.toIntOrNull()?.let { number -> return episode == number }
    val foldedQuery = foldForEpisodeSearch(query)
    return foldForEpisodeSearch(title).contains(foldedQuery) ||
        overview?.let { foldForEpisodeSearch(it).contains(foldedQuery) } == true
}

/**
 * Lowercases and folds common Latin diacritics so "cafe" finds "Café"
 * (commonMain has no Normalizer). Only the frequent precomposed letters
 * are mapped; anything else passes through lowercased.
 */
internal fun foldForEpisodeSearch(text: String): String {
    val builder = StringBuilder(text.length)
    for (char in text.lowercase()) {
        builder.append(
            when (char) {
                'à', 'á', 'â', 'ã', 'ä', 'å', 'ā', 'ă', 'ą' -> "a"
                'æ' -> "ae"
                'ç', 'ć', 'č' -> "c"
                'ď', 'đ', 'ð' -> "d"
                'è', 'é', 'ê', 'ë', 'ē', 'ĕ', 'ė', 'ę', 'ě' -> "e"
                'ğ' -> "g"
                'ì', 'í', 'î', 'ï', 'ī', 'ı' -> "i"
                'ł' -> "l"
                'ñ', 'ń', 'ň' -> "n"
                'ò', 'ó', 'ô', 'õ', 'ö', 'ø', 'ō', 'ő' -> "o"
                'œ' -> "oe"
                'ŕ', 'ř' -> "r"
                'ś', 'ş', 'š', 'ș' -> "s"
                'ß' -> "ss"
                'ť', 'ţ', 'ț' -> "t"
                'ù', 'ú', 'û', 'ü', 'ū', 'ű', 'ų' -> "u"
                'ý', 'ÿ' -> "y"
                'ź', 'ż', 'ž' -> "z"
                'þ' -> "th"
                else -> char.toString()
            },
        )
    }
    return builder.toString()
}

internal fun highlightEpisodeMatches(text: String, query: String?, highlight: SpanStyle): AnnotatedString {
    val needle = query?.trim().orEmpty()
    if (needle.isEmpty() || needle.toIntOrNull() != null) return AnnotatedString(text)
    return buildAnnotatedString {
        var start = 0
        while (start < text.length) {
            val match = text.indexOf(needle, startIndex = start, ignoreCase = true)
            if (match < 0) {
                append(text.substring(start))
                break
            }
            append(text.substring(start, match))
            pushStyle(highlight)
            append(text.substring(match, match + needle.length))
            pop()
            start = match + needle.length
        }
    }
}

internal fun EpisodeSortOrder.labelRes() = when (this) {
    EpisodeSortOrder.FirstToLast -> Res.string.episode_navigator_sort_first_to_last
    EpisodeSortOrder.LastToFirst -> Res.string.episode_navigator_sort_last_to_first
    EpisodeSortOrder.HighestRated -> Res.string.episode_navigator_sort_highest_rated
    EpisodeSortOrder.NewestAired -> Res.string.episode_navigator_sort_newest_aired
    EpisodeSortOrder.UnwatchedFirst -> Res.string.episode_navigator_sort_unwatched_first
}

internal suspend fun EpisodeNavigatorState.flashHighlight(key: String) {
    highlightedEpisodeKey = key
    delay(EPISODE_HIGHLIGHT_MS)
    if (highlightedEpisodeKey == key) highlightedEpisodeKey = null
}

private const val EPISODE_HIGHLIGHT_MS = 1_600L
private const val EPISODE_QUERY_DEBOUNCE_MS = 120L

internal fun MetaDetails.isEpisodeWatchedForNavigator(
    episode: MetaVideo,
    progressByVideoId: Map<String, WatchProgressEntry>,
    watchedKeys: Set<String>,
): Boolean {
    val episodeVideoId = buildPlaybackVideoId(
        parentMetaId = id,
        seasonNumber = episode.season,
        episodeNumber = episode.episode,
        fallbackVideoId = episode.id,
    )
    return progressByVideoId[episodeVideoId]?.isEffectivelyCompleted == true ||
        WatchingState.isEpisodeWatched(
            watchedKeys = watchedKeys,
            metaType = type,
            metaId = id,
            episode = episode,
        )
}

@Composable
internal fun EpisodeNavigatorBar(
    state: EpisodeNavigatorState,
    shownCount: Int,
    totalCount: Int,
    onSubmitNumber: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    val fieldShape = RoundedCornerShape(14.dp)
    // Debounce filtering (~120 ms); clearing applies immediately so the
    // full list comes back without a perceptible lag.
    LaunchedEffect(state.query) {
        if (state.query.isEmpty()) {
            state.debouncedQuery = ""
        } else {
            delay(EPISODE_QUERY_DEBOUNCE_MS)
            state.debouncedQuery = state.query
        }
    }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(fieldShape)
                    .background(tokens.colors.surfaceSheet.copy(alpha = 0.6f))
                    .border(1.dp, tokens.colors.borderDefault, fieldShape)
                    .nuvioFocusBorder(fieldShape)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = tokens.colors.textMuted,
                    modifier = Modifier.size(18.dp),
                )
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (state.query.isEmpty()) {
                        Text(
                            text = stringResource(Res.string.episode_navigator_search_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.colors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = state.query,
                        onValueChange = { state.query = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = tokens.colors.textPrimary),
                        cursorBrush = SolidColor(tokens.colors.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = { state.query.trim().toIntOrNull()?.let(onSubmitNumber) },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (state.query.isNotEmpty()) {
                    // 48dp touch target around the 18dp glyph.
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clickable(role = Role.Button) { state.clearQuery() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(Res.string.episode_navigator_clear_search),
                            tint = tokens.colors.textMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            EpisodeNavigatorChip(
                text = stringResource(Res.string.episode_navigator_go_to),
                onClick = { state.goToSheetVisible = true },
            )
            EpisodeNavigatorChip(
                text = stringResource(Res.string.episode_navigator_sort),
                onClick = { state.sortSheetVisible = true },
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(Res.string.episode_navigator_count, shownCount, totalCount),
                style = MaterialTheme.typography.labelMedium,
                color = tokens.colors.textMuted,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(state.sort.labelRes()),
                style = MaterialTheme.typography.labelMedium,
                color = tokens.colors.textMuted,
            )
        }
    }
}

@Composable
private fun EpisodeNavigatorChip(text: String, onClick: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .border(1.dp, tokens.colors.borderDefault, shape)
            .nuvioFocusBorder(shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = tokens.colors.textPrimary,
            maxLines = 1,
        )
    }
}

@Composable
internal fun EpisodeNavigatorEmptyState(query: String, onClear: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = MaterialTheme.nuvio
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(Res.string.episode_navigator_no_match, query.trim()),
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.colors.textMuted,
            textAlign = TextAlign.Center,
        )
        EpisodeNavigatorChip(text = stringResource(Res.string.episode_navigator_clear_search), onClick = onClear)
    }
}

@Composable
internal fun Modifier.episodeJumpHighlight(active: Boolean, shape: Shape = RoundedCornerShape(16.dp)): Modifier {
    if (!active) return this
    val accent = MaterialTheme.nuvio.colors.accent
    return this.border(2.dp, accent, shape)
}

@Composable
internal fun episodeMatchStyle(): SpanStyle =
    SpanStyle(color = MaterialTheme.nuvio.colors.accent, fontWeight = FontWeight.SemiBold, background = Color.Transparent)

/** Hosts the go-to / sort sheets for [state]; [onJump] scrolls to and flashes the picked episode. */
@Composable
internal fun EpisodeNavigatorSheets(
    state: EpisodeNavigatorState,
    seasonLabel: String,
    seasonEpisodes: List<MetaVideo>,
    isWatched: (MetaVideo) -> Boolean,
    onJump: (MetaVideo) -> Unit,
) {
    if (state.goToSheetVisible) {
        EpisodeGoToSheet(
            seasonLabel = seasonLabel,
            episodes = seasonEpisodes,
            isWatched = isWatched,
            onPick = onJump,
            onDismiss = { state.goToSheetVisible = false },
        )
    }
    if (state.sortSheetVisible) {
        EpisodeSortSheet(
            current = state.sort,
            onSelect = { state.sort = it },
            onDismiss = { state.sortSheetVisible = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EpisodeGoToSheet(
    seasonLabel: String,
    episodes: List<MetaVideo>,
    isWatched: (MetaVideo) -> Boolean,
    onPick: (MetaVideo) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val tokens = MaterialTheme.nuvio
    var input by remember { mutableStateOf("") }
    var outOfRange by remember { mutableStateOf(false) }
    val numbered = remember(episodes) { episodes.filter { it.episode != null } }
    val firstNumber = numbered.minOfOrNull { it.episode ?: 0 } ?: 0
    val lastNumber = numbered.maxOfOrNull { it.episode ?: 0 } ?: 0
    val upNextKey = remember(numbered, isWatched) {
        val lastWatched = numbered.indexOfLast(isWatched)
        numbered.drop(lastWatched + 1).firstOrNull { !isWatched(it) }?.navigatorKey()
    }

    fun close(then: () -> Unit = {}) {
        if (isDesktop) {
            onDismiss()
            then()
        } else {
            scope.launch {
                dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
                then()
            }
        }
    }

    fun submit() {
        val number = input.trim().toIntOrNull() ?: return
        val target = numbered.firstOrNull { it.episode == number }
        if (target == null) {
            outOfRange = true
        } else {
            close { onPick(target) }
        }
    }

    val content: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = if (isDesktop) 0.dp else 20.dp)
                .padding(bottom = if (isDesktop) 0.dp else nuvioSafeBottomPadding(16.dp)),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(Res.string.episode_navigator_go_to_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = tokens.colors.textPrimary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                val fieldShape = RoundedCornerShape(14.dp)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(fieldShape)
                        .border(1.dp, tokens.colors.accent, fieldShape)
                        .nuvioFocusBorder(fieldShape)
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (input.isEmpty()) {
                        Text(
                            text = stringResource(Res.string.episode_navigator_episode_number),
                            style = MaterialTheme.typography.bodyLarge,
                            color = tokens.colors.textMuted,
                        )
                    }
                    BasicTextField(
                        value = input,
                        onValueChange = { value ->
                            input = value.filter(Char::isDigit).take(5)
                            outOfRange = false
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = tokens.colors.textPrimary),
                        cursorBrush = SolidColor(tokens.colors.accent),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { submit() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(tokens.colors.accent)
                        .nuvioFocusBorder(RoundedCornerShape(14.dp))
                        .clickable(role = Role.Button) { submit() }
                        .padding(horizontal = 20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(Res.string.episode_navigator_go),
                        style = MaterialTheme.typography.labelLarge,
                        color = tokens.colors.onAccent,
                    )
                }
            }
            Text(
                text = if (outOfRange) {
                    stringResource(Res.string.episode_navigator_out_of_range, seasonLabel, firstNumber, lastNumber)
                } else {
                    stringResource(Res.string.episode_navigator_go_to_help)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (outOfRange) tokens.colors.danger else tokens.colors.textMuted,
            )
            // Lazy grid: a 1,000-episode season must not compose 1,000
            // chips up front in a FlowRow.
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 52.dp),
                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(
                    numbered.withDuplicateSafeLazyKeys { it.navigatorKey() },
                    key = { it.lazyKey },
                ) { entry ->
                    val episode = entry.value
                    val watched = isWatched(episode)
                    val upNext = episode.navigatorKey() == upNextKey
                    val shape = RoundedCornerShape(12.dp)
                    Box(
                        modifier = Modifier
                            .width(52.dp)
                            .height(48.dp)
                            .clip(shape)
                            .border(
                                width = if (upNext) 2.dp else 1.dp,
                                color = if (upNext) tokens.colors.accent else tokens.colors.borderDefault,
                                shape = shape,
                            )
                            .nuvioFocusBorder(shape)
                            .clickable(role = Role.Button) { close { onPick(episode) } }
                            .drawBehind {
                                if (watched) {
                                    val y = size.height - 8.dp.toPx()
                                    drawLine(
                                        color = tokens.colors.accent,
                                        start = Offset(size.width * 0.3f, y),
                                        end = Offset(size.width * 0.7f, y),
                                        strokeWidth = 2.dp.toPx(),
                                    )
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = episode.episode.toString(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (watched) tokens.colors.textMuted else tokens.colors.textPrimary,
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
        }
    }

    if (isDesktop) {
        DialogSurface(onDismissRequest = { close() }) { content() }
    } else {
        NuvioModalBottomSheet(onDismissRequest = { close() }, sheetState = sheetState) { content() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EpisodeSortSheet(
    current: EpisodeSortOrder,
    onSelect: (EpisodeSortOrder) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val tokens = MaterialTheme.nuvio

    fun close() {
        if (isDesktop) {
            onDismiss()
        } else {
            scope.launch { dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss) }
        }
    }

    val content: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = if (isDesktop) 0.dp else nuvioSafeBottomPadding(16.dp)),
        ) {
            Text(
                text = stringResource(Res.string.episode_navigator_sort_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = tokens.colors.textPrimary,
                modifier = Modifier.padding(horizontal = if (isDesktop) 0.dp else 20.dp, vertical = 8.dp),
            )
            EpisodeSortOrder.entries.forEach { order ->
                NuvioBottomSheetActionRow(
                    title = stringResource(order.labelRes()),
                    selected = order == current,
                    onClick = {
                        onSelect(order)
                        close()
                    },
                    trailingContent = if (order == current) {
                        {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = tokens.colors.accent,
                            )
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }

    if (isDesktop) {
        DialogSurface(onDismissRequest = { close() }) { content() }
    } else {
        NuvioModalBottomSheet(onDismissRequest = { close() }, sheetState = sheetState) { content() }
    }
}
