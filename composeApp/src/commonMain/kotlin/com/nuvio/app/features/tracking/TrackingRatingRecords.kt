package com.nuvio.app.features.tracking

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Rating record/exception types from NuvioMobile-Enhanced, kept in their own file because
 * Desktop's [TrackingRatingProvider] interface (in TrackingRatings.kt, extended by the
 * in-app ratings layer) differs from Enhanced's: providers here implement the Desktop
 * interface and keep the Enhanced fetch/set/remove operations as internal helpers.
 */

/** One rating as reported by a provider's "list my ratings" endpoint. */
data class TrackingRatingRecord(
    val scope: TrackingRatingScope,
    val ids: TrackingExternalIds,
    val rating: Int,
    val season: Int? = null,
    val episode: Int? = null,
) {
    fun matches(target: TrackingRatingTarget): Boolean =
        scope == target.scope &&
            season == target.season &&
            episode == target.episode &&
            ids.sharesIdentityWith(target.ids)
}

class TrackingRatingException(message: String) : Exception(message)

fun TrackingExternalIds.sharesIdentityWith(other: TrackingExternalIds): Boolean {
    fun String?.norm() = this?.trim()?.lowercase()?.takeIf(String::isNotEmpty)
    return (imdb.norm() != null && imdb.norm() == other.imdb.norm()) ||
        (tmdb != null && tmdb == other.tmdb) ||
        (tvdb.norm() != null && tvdb.norm() == other.tvdb.norm()) ||
        (trakt != null && trakt == other.trakt) ||
        (simkl != null && simkl == other.simkl) ||
        (mal != null && mal == other.mal) ||
        (anidb != null && anidb == other.anidb) ||
        (anilist != null && anilist == other.anilist) ||
        (kitsu != null && kitsu == other.kitsu) ||
        (mdblist.norm() != null && mdblist.norm() == other.mdblist.norm())
}

/** Counts entries in a `{"movies": [...], "shows": [...]}` not-found object. */
internal fun JsonElement?.notFoundTotal(): Int =
    (this as? JsonObject)?.values?.sumOf { value ->
        when (value) {
            is JsonArray -> value.size
            is JsonPrimitive -> value.content.toIntOrNull() ?: 0
            else -> 0
        }
    } ?: 0

/** Reads a provider `ids` object whose values may be JSON strings or numbers. */
fun JsonElement?.toTrackingExternalIds(): TrackingExternalIds {
    val obj = this as? JsonObject ?: return TrackingExternalIds()
    fun raw(key: String): String? = (obj[key] as? JsonPrimitive)
        ?.takeUnless { it is JsonNull }
        ?.content
        ?.trim()
        ?.takeIf { it.isNotEmpty() && it != "null" }
    fun long(key: String): Long? = raw(key)?.toLongOrNull()?.takeIf { it > 0L }
    return TrackingExternalIds(
        imdb = raw("imdb")?.takeIf { it.startsWith("tt", ignoreCase = true) },
        tmdb = long("tmdb"),
        tvdb = raw("tvdb")?.takeIf { it.toLongOrNull()?.let { value -> value > 0L } ?: true },
        trakt = long("trakt"),
        simkl = long("simkl") ?: long("simkl_id"),
        mal = long("mal"),
        anidb = long("anidb"),
        anilist = long("anilist"),
        kitsu = long("kitsu"),
        mdblist = raw("mdblist"),
    )
}

internal fun JsonElement?.objectOrNull(): JsonObject? = this as? JsonObject

internal fun JsonElement?.arrayOrEmpty(): List<JsonElement> = (this as? JsonArray).orEmpty()

internal fun JsonObject.intOrNull(key: String): Int? =
    (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.toDoubleOrNull()?.toInt()

/** Sums the numeric counters of a `{"movies": 1, "shows": 0, ...}` receipt object. */
internal fun JsonElement?.countersTotal(): Int =
    (this as? JsonObject)?.values?.sumOf { value ->
        (value as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
    } ?: 0

/** Desktop-interface target for a media reference (episode when the reference carries one). */
internal fun TrackingMediaReference.toRatingTarget(): TrackingRatingTarget = TrackingRatingTarget(
    scope = when {
        episode != null -> TrackingRatingScope.EPISODE
        kind == TrackingMediaKind.MOVIE -> TrackingRatingScope.MOVIE
        else -> TrackingRatingScope.SHOW
    },
    kind = kind,
    ids = ids,
    title = title,
    year = year,
    season = episode?.season,
    episode = episode?.number,
    episodeTitle = episode?.title,
    catalog = catalog,
)
