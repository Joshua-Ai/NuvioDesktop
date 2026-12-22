package com.nuvio.app.features.omdb

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.i18n.localizedSeasonEpisodeCode
import com.nuvio.app.features.details.EpisodeRatingsVisibility
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaScreenSettingsRepository
import com.nuvio.app.features.details.MetaVideo
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.details_rating_map
import nuvio.composeapp.generated.resources.details_rating_map_best
import nuvio.composeapp.generated.resources.details_rating_map_hidden
import nuvio.composeapp.generated.resources.details_rating_map_hint
import nuvio.composeapp.generated.resources.details_rating_map_lowest
import nuvio.composeapp.generated.resources.details_rating_map_rated
import nuvio.composeapp.generated.resources.details_rating_map_season_rated
import nuvio.composeapp.generated.resources.details_rating_map_summary
import nuvio.composeapp.generated.resources.details_rating_map_unrated
import nuvio.composeapp.generated.resources.details_show_more
import nuvio.composeapp.generated.resources.episodes_season
import org.jetbrains.compose.resources.stringResource

/**
 * Details-screen wiring for OMDb episode ratings + the rating map.
 *
 * This lives in `features/omdb` so the details screen only needs two
 * calls: [fetchEpisodeRatingsWithOmdb] inside its existing deferred-meta
 * LaunchedEffect (replacing the direct SeriesGraph fetch), and
 * [EpisodeRatingMapSection] where the map should render, gated by
 * `metaScreenSettingsUiState.showRatingMap`.
 */

/** OMDb ratings win per episode; [fallback] (SeriesGraph) fills the gaps. */
internal fun mergeEpisodeRatings(
    fallback: Map<Pair<Int, Int>, Double>,
    omdb: Map<Pair<Int, Int>, Double>,
): Map<Pair<Int, Int>, Double> = if (omdb.isEmpty()) fallback else fallback + omdb

/**
 * Episode ratings for [meta] keyed by (season, episode), honouring the
 * meta-screen episode-ratings toggle for BOTH sources (previously the
 * toggle gated nothing that ran): toggle off = no fetch at all. With a
 * personal OMDb key, OMDb ratings override/fill from [fallback]
 * (SeriesGraph); without a key the fallback is used unchanged, so
 * keyless users keep today's behaviour. OMDb HTTP is semaphore-capped
 * and disk-cached inside [OmdbEpisodeRatingsService].
 */
internal suspend fun fetchEpisodeRatingsWithOmdb(
    meta: MetaDetails,
    fallbackItemId: String,
    fallback: suspend () -> Map<Pair<Int, Int>, Double>,
): Map<Pair<Int, Int>, Double> {
    MetaScreenSettingsRepository.ensureLoaded()
    if (!MetaScreenSettingsRepository.uiState.value.useEpisodeRatings) return emptyMap()
    val omdb = OmdbEpisodeRatingsService.ratingsBySeasonEpisode(meta, fallbackItemId)
    return mergeEpisodeRatings(fallback = fallback(), omdb = omdb)
}

/** Re-keys (season, episode) ratings by video id, the rating map's shape. */
internal fun episodeRatingsByVideoId(
    meta: MetaDetails,
    bySeasonEpisode: Map<Pair<Int, Int>, Double>,
): Map<String, Double> {
    if (bySeasonEpisode.isEmpty()) return emptyMap()
    return buildMap {
        meta.videos.forEach { video ->
            val season = video.season ?: return@forEach
            val episode = video.episode ?: return@forEach
            bySeasonEpisode[season to episode]?.let { rating -> put(video.id, rating) }
        }
    }
}

/** Seasons rendered before "Show More" — a long-running show must not
 *  compose hundreds of cells up front on low-end hardware (Go 2). */
private const val RatingMapInitialSeasons = 4

/**
 * Colour-coded episode rating map (adapted from Enhanced's
 * `DetailEpisodeRatingMap` to Desktop's map-keyed ratings and wider
 * layout). Renders nothing until at least two episodes are rated.
 * Caller gates on `showRatingMap`; spoiler hiding follows
 * [episodeRatingsVisibility] + [isEpisodeWatched].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EpisodeRatingMapSection(
    meta: MetaDetails,
    imdbRatingsByVideoId: Map<String, Double>,
    episodeRatingsVisibility: EpisodeRatingsVisibility,
    isEpisodeWatched: (MetaVideo) -> Boolean,
    modifier: Modifier = Modifier,
    fallbackRatingsByVideoId: Map<String, Double> = emptyMap(),
    // Changes whenever watched state does, so spoiler hiding recomputes
    // (the isEpisodeWatched lambda identity alone is not a stable key).
    watchedStateKey: Any? = null,
) {
    val seasons = remember(
        meta,
        imdbRatingsByVideoId,
        fallbackRatingsByVideoId,
        episodeRatingsVisibility,
        watchedStateKey,
    ) {
        if (!meta.hasEpisodeRatingMap(imdbRatingsByVideoId, fallbackRatingsByVideoId)) {
            emptyList()
        } else {
            meta.episodeRatingMapSeasons(
                imdbRatings = imdbRatingsByVideoId,
                fallbackRatings = fallbackRatingsByVideoId,
                episodeRatingsVisibility = episodeRatingsVisibility,
                isEpisodeWatched = isEpisodeWatched,
            )
        }
    }
    if (seasons.isEmpty()) return

    var expanded by rememberSaveable(meta.id) { mutableStateOf(false) }
    var selectedKey by rememberSaveable(meta.id) { mutableStateOf<String?>(null) }
    val visibleSeasons = if (expanded) seasons else seasons.take(RatingMapInitialSeasons)
    val allRated = remember(seasons) { seasons.flatMap { it.visibleRated } }
    val selected = remember(seasons, selectedKey) {
        seasons.firstNotNullOfOrNull { season ->
            season.cells.firstOrNull { cell -> cell.key == selectedKey }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(Res.string.details_rating_map),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (allRated.isNotEmpty()) {
            Text(
                text = stringResource(
                    Res.string.details_rating_map_summary,
                    formatRatingMapScore(allRated.mapNotNull { it.visibleRating }.average()),
                    allRated.size,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ratingMapTiers.forEach { tier ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(tier.fillArgb))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = tier.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(tier.contentArgb),
                    )
                }
            }
        }

        visibleSeasons.forEach { season ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.episodes_season, season.number),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    season.average?.let { average ->
                        Text(
                            text = formatRatingMapScore(average),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = stringResource(
                            Res.string.details_rating_map_season_rated,
                            season.visibleRated.size,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    season.best?.visibleRating?.let { best ->
                        Text(
                            text = stringResource(
                                Res.string.details_rating_map_best,
                                formatRatingMapScore(best),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    season.lowest?.visibleRating?.let { lowest ->
                        Text(
                            text = stringResource(
                                Res.string.details_rating_map_lowest,
                                formatRatingMapScore(lowest),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    season.cells.forEach { cell ->
                        RatingMapCellBox(
                            cell = cell,
                            selected = cell.key == selectedKey,
                            onClick = { selectedKey = cell.key },
                        )
                    }
                }
            }
        }

        if (!expanded && seasons.size > RatingMapInitialSeasons) {
            TextButton(onClick = { expanded = true }) {
                Text(stringResource(Res.string.details_show_more))
            }
        }

        Text(
            text = when {
                selected == null -> stringResource(Res.string.details_rating_map_hint)
                selected.isHidden -> stringResource(Res.string.details_rating_map_hidden)
                selected.visibleRating != null -> stringResource(
                    Res.string.details_rating_map_rated,
                    formatRatingMapScore(selected.visibleRating ?: 0.0),
                    selected.source?.label.orEmpty(),
                )
                else -> stringResource(Res.string.details_rating_map_unrated)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RatingMapCellBox(
    cell: RatingMapCell,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val rating = cell.visibleRating
    val tier = rating?.let(::ratingMapTierFor)
    val episodeCode = localizedSeasonEpisodeCode(cell.season, cell.episode).orEmpty()
    val description = when {
        cell.isHidden -> stringResource(Res.string.details_rating_map_hidden)
        rating != null -> stringResource(
            Res.string.details_rating_map_rated,
            formatRatingMapScore(rating),
            cell.source?.label.orEmpty(),
        )
        else -> stringResource(Res.string.details_rating_map_unrated)
    }
    Box(
        modifier = Modifier
            .size(width = 52.dp, height = 40.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(
                tier?.let { Color(it.fillArgb) }
                    ?: MaterialTheme.colorScheme.surfaceVariant,
            )
            .clickable(onClick = onClick)
            .semantics { contentDescription = "$episodeCode $description" }
            .padding(2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = cell.episode.toString(),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                color = tier?.let { Color(it.contentArgb) }
                    ?: MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Text(
                text = when {
                    cell.isHidden -> "?"
                    rating != null -> formatRatingMapScore(rating)
                    else -> "–"
                },
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = tier?.let { Color(it.contentArgb) }
                    ?: MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
