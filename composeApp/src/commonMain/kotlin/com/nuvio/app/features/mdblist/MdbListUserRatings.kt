package com.nuvio.app.features.mdblist

import com.nuvio.app.features.tracking.TrackingMediaReference
import com.nuvio.app.features.tracking.TrackingMutationResult
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingRatingProvider
import com.nuvio.app.features.tracking.TrackingRatingScope
import com.nuvio.app.features.tracking.TrackingRatingTarget
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Clock

class MdbListUserRatings(
    private val api: MdbListApiClient,
    private val sync: MdbListSyncRepository,
    private val now: () -> String = { Clock.System.now().toString() }
) : TrackingRatingProvider {
    override val providerId = TrackingProviderId.MDBLIST

    // MDBList's Trakt-compatible sync API rates seasons too (Enhanced parity); the
    // default scope set would silently drop season ratings from the fan-out.
    override val supportedRatingScopes: Set<TrackingRatingScope> = TrackingRatingScope.entries.toSet()

    override val changes: Flow<Any?> = sync.state

    override fun supports(media: TrackingMediaReference): Boolean = media.ids.toMdbListIds() != null

    override fun rating(media: TrackingMediaReference): Double? = sync.currentSnapshot()?.userRating(media)

    override fun supportsRatingTarget(target: TrackingRatingTarget): Boolean =
        target.scope in supportedRatingScopes &&
            (target.scope != TrackingRatingScope.SEASON || (target.season != null && target.season >= 0)) &&
            (target.scope != TrackingRatingScope.EPISODE ||
                (target.season != null && target.season >= 0 && target.episode != null && target.episode >= 1)) &&
            supports(target.toMediaReference())

    override fun ratingForTarget(target: TrackingRatingTarget): Double? =
        sync.currentSnapshot()?.userRating(target)

    override suspend fun rate(profileId: Int, media: TrackingMediaReference, rating: Int?): TrackingMutationResult =
        rateResolved(profileId, rating) { snapshot -> snapshot.mutationTarget(media) }

    override suspend fun rateTarget(
        profileId: Int,
        target: TrackingRatingTarget,
        rating: Int?,
    ): TrackingMutationResult {
        if (!supportsRatingTarget(target)) {
            return TrackingMutationResult(attemptedCount = 1, notFoundCount = 1)
        }
        return rateResolved(profileId, rating) { snapshot -> snapshot.mutationTarget(target) }
    }

    private suspend fun rateResolved(
        profileId: Int,
        rating: Int?,
        resolve: (MdbListSyncSnapshot) -> MdbListMutationTarget?,
    ): TrackingMutationResult {
        val scope = sync.currentScope()
        if (scope.profileId != profileId) return TrackingMutationResult(attemptedCount = 1, notFoundCount = 1)
        return sync.write(scope, setOf(MdbListSyncBucket.RATINGS)) { snapshot ->
            val target = resolve(snapshot)
                ?: return@write snapshot to TrackingMutationResult(attemptedCount = 1, notFoundCount = 1)
            val response = api.post(
                if (rating == null) "/sync/ratings/remove" else "/sync/ratings",
                mdbListRatingPayload(target, rating),
                scope
            )
            val failed = mdbListRatingFailures(response.body) > 0
            val ratings = snapshot.ratings
            val next = when {
                failed -> snapshot.copy(invalidatedBuckets = snapshot.invalidatedBuckets + MdbListSyncBucket.RATINGS)
                // Ratings bucket never fetched: invalidate so the write is reflected
                // locally after reconciliation instead of leaving a stale null snapshot.
                ratings == null -> snapshot.copy(
                    invalidatedBuckets = snapshot.invalidatedBuckets + MdbListSyncBucket.RATINGS,
                )
                else -> snapshot.copy(
                    ratings = ratings.filterNot { it.matches(target) } + listOfNotNull(rating?.let { target.rated(it.toDouble(), now()) })
                )
            }
            next to TrackingMutationResult(attemptedCount = 1, notFoundCount = if (failed) 1 else 0)
        }
    }

    override fun onEnabled() {
        sync.refreshAsync(TrackingRefreshIntent.INVALIDATED)
    }
}

internal fun MdbListSyncSnapshot.userRating(reference: TrackingMediaReference): Double? {
    val ratings = ratings ?: return null
    val target = mutationTarget(reference) ?: return null
    return ratings.firstOrNull { it.matches(target) }?.rating
}

internal fun MdbListSyncSnapshot.userRating(target: TrackingRatingTarget): Double? {
    val ratings = ratings ?: return null
    val mutationTarget = mutationTarget(target) ?: return null
    return ratings.firstOrNull { it.matches(mutationTarget) }?.rating
}

/**
 * Season targets have no [TrackingMediaReference] form (a reference is a title or an
 * episode), so resolve the show through the media path and retarget it at the season.
 */
internal fun MdbListSyncSnapshot.mutationTarget(target: TrackingRatingTarget): MdbListMutationTarget? {
    if (target.scope != TrackingRatingScope.SEASON) return mutationTarget(target.toMediaReference())
    val season = target.season?.takeIf { it >= 0 } ?: return null
    val show = mutationTarget(target.toMediaReference()) ?: return null
    if (show.type == MdbListItemType.MOVIE) return null
    return show.copy(type = MdbListItemType.SEASON, season = season, episode = null)
}

internal fun MdbListRatingRecord.matches(target: MdbListMutationTarget): Boolean =
    type == target.type && media.ids.matches(target.media.ids) &&
        (type != MdbListItemType.SEASON || season == target.season) &&
        (type != MdbListItemType.EPISODE ||
            (episodeTmdbId != null && episodeTmdbId == target.episodeTmdbId) ||
            (episodeTvdbId != null && episodeTvdbId == target.episodeTvdbId) ||
            (season == target.season && episode == target.episode))

internal fun mdbListRatingPayload(target: MdbListMutationTarget, rating: Int?): String = buildJsonObject {
    val episodeIds = buildJsonObject {
        target.episodeTmdbId?.let { put("tmdb", it) }
        target.episodeTvdbId?.let { put("tvdb", it) }
    }
    when {
        target.type == MdbListItemType.MOVIE -> put("movies", ratingItems(target.media.ids.requestIds(), rating))
        target.type == MdbListItemType.SEASON -> put("shows", JsonArray(listOf(buildJsonObject {
            put("ids", target.media.ids.requestIds())
            put("seasons", JsonArray(listOf(buildJsonObject {
                put("number", requireNotNull(target.season))
                rating?.let { put("rating", it) }
            })))
        })))
        target.type != MdbListItemType.EPISODE -> put("shows", ratingItems(target.media.ids.requestIds(), rating))
        episodeIds.isNotEmpty() -> put("episodes", ratingItems(episodeIds, rating))
        else -> put("shows", JsonArray(listOf(buildJsonObject {
            put("ids", target.media.ids.requestIds())
            put("seasons", JsonArray(listOf(buildJsonObject {
                put("number", requireNotNull(target.season))
                put("episodes", JsonArray(listOf(buildJsonObject {
                    put("number", requireNotNull(target.episode))
                    rating?.let { put("rating", it) }
                })))
            })))
        })))
    }
}.toString()

private fun ratingItems(ids: JsonObject, rating: Int?): JsonArray = JsonArray(listOf(buildJsonObject {
    put("ids", ids)
    rating?.let { put("rating", it) }
}))

private fun MdbListMutationTarget.rated(rating: Double, at: String) = MdbListRatingRecord(
    type, media, rating, at, season, episode, episodeTmdbId, episodeTvdbId
)
