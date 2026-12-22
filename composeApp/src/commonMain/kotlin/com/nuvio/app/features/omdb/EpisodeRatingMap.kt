package com.nuvio.app.features.omdb

import com.nuvio.app.features.details.EpisodeRatingsVisibility
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.SPECIALS_SEASON_NUMBER
import com.nuvio.app.features.details.groupedEpisodesForDisplay
import kotlin.math.absoluteValue
import kotlin.math.roundToInt

/**
 * Data layer for the episode rating map (ported from
 * NuvioMobile-Enhanced's `DetailEpisodeRatingMap`).
 *
 * The Compose rendering lives in details/components (outside this
 * package); this file carries the pure logic it needs: tier colours,
 * per-season cells, averages and best/lowest picks. Enhanced read
 * `MetaVideo.imdbRating`/`tmdbRating`, which Desktop's [MetaVideo] does
 * not have, so ratings arrive as maps keyed by video id — OMDb/IMDb
 * first ([OmdbEpisodeRatingsService.ratingsFor]), then any fallback
 * (e.g. TMDB) map, then the addon's own [MetaVideo.rating].
 */

internal enum class RatingMapSource(val label: String) {
    IMDB("IMDb"),
    TMDB("TMDB"),
    OTHER(""),
}

internal data class RatingMapCell(
    val video: MetaVideo,
    val season: Int,
    val episode: Int,
    val rating: Double?,
    val source: RatingMapSource?,
    val isHidden: Boolean,
) {
    val key: String = "$season:$episode:${video.id}"
    val visibleRating: Double? get() = rating.takeUnless { isHidden }
}

internal data class RatingMapSeason(
    val number: Int,
    val cells: List<RatingMapCell>,
) {
    val visibleRated: List<RatingMapCell> = cells.filter { it.visibleRating != null }
    val average: Double? =
        visibleRated.mapNotNull { it.visibleRating }.takeIf { it.isNotEmpty() }?.average()
    val best: RatingMapCell? = visibleRated.maxByOrNull { it.visibleRating ?: 0.0 }
    val lowest: RatingMapCell? =
        visibleRated.minByOrNull { it.visibleRating ?: 0.0 }?.takeIf { it.key != best?.key }
}

/** Colour tier for a rating; [fillArgb]/[contentArgb] as packed ARGB. */
internal data class RatingMapTier(
    val minRating: Double,
    val label: String,
    val fillArgb: Long,
    val contentArgb: Long,
)

internal val ratingMapTiers = listOf(
    RatingMapTier(9.0, "9+", 0xFF1B7F45, 0xFFFFFFFF),
    RatingMapTier(8.0, "8–9", 0xFF3DB46D, 0xFF06331A),
    RatingMapTier(7.0, "7–8", 0xFFF2C94C, 0xFF4A3703),
    RatingMapTier(6.0, "6–7", 0xFFF2994A, 0xFF4A2200),
    RatingMapTier(0.0, "<6", 0xFFE5534B, 0xFFFFFFFF),
)

internal fun ratingMapTierFor(rating: Double): RatingMapTier =
    ratingMapTiers.first { rating >= it.minRating }

internal fun formatRatingMapScore(rating: Double): String {
    val roundedTenths = (rating * 10.0).roundToInt()
    val whole = roundedTenths / 10
    val tenth = (roundedTenths % 10).absoluteValue
    return "$whole.$tenth"
}

private fun MetaVideo.ratingMapScore(
    imdbRatings: Map<String, Double>,
    fallbackRatings: Map<String, Double>,
): Pair<Double, RatingMapSource>? {
    imdbRatings[id]?.takeIf { it > 0.0 }?.let { return it to RatingMapSource.IMDB }
    fallbackRatings[id]?.takeIf { it > 0.0 }?.let { return it to RatingMapSource.TMDB }
    rating?.takeIf { it > 0.0 }?.let { return it to RatingMapSource.OTHER }
    return null
}

/** Enhanced showed the map only once at least two episodes are rated. */
internal fun MetaDetails.hasEpisodeRatingMap(
    imdbRatings: Map<String, Double>,
    fallbackRatings: Map<String, Double> = emptyMap(),
): Boolean {
    if (type == "movie") return false
    val rated = videos.count { video ->
        (video.season ?: SPECIALS_SEASON_NUMBER) > SPECIALS_SEASON_NUMBER &&
            video.episode != null &&
            video.ratingMapScore(imdbRatings, fallbackRatings) != null
    }
    return rated >= 2
}

/**
 * Seasons (specials excluded, as Enhanced) with one cell per episode.
 * [isEpisodeWatched] drives spoiler hiding under
 * [EpisodeRatingsVisibility.HIDE_UNWATCHED_EPISODES].
 */
internal fun MetaDetails.episodeRatingMapSeasons(
    imdbRatings: Map<String, Double>,
    fallbackRatings: Map<String, Double> = emptyMap(),
    episodeRatingsVisibility: EpisodeRatingsVisibility,
    isEpisodeWatched: (MetaVideo) -> Boolean,
): List<RatingMapSeason> =
    groupedEpisodesForDisplay()
        .filterKeys { it > SPECIALS_SEASON_NUMBER }
        .toList()
        .sortedBy { it.first }
        .map { (season, episodes) ->
            RatingMapSeason(
                number = season,
                cells = episodes
                    .filter { it.episode != null }
                    .distinctBy { it.episode }
                    .map { video ->
                        val score = video.ratingMapScore(imdbRatings, fallbackRatings)
                        RatingMapCell(
                            video = video,
                            season = season,
                            episode = video.episode ?: 0,
                            rating = score?.first,
                            source = score?.second,
                            isHidden = score != null &&
                                !episodeRatingsVisibility.showRating(isEpisodeWatched(video)),
                        )
                    },
            )
        }
        .filter { it.cells.isNotEmpty() }
