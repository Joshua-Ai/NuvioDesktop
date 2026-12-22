package com.nuvio.app.features.anilist

import com.nuvio.app.features.tracking.TRACKING_RATING_MAX
import com.nuvio.app.features.tracking.TRACKING_RATING_MIN
import com.nuvio.app.features.tracking.TrackingExternalIds
import com.nuvio.app.features.tracking.TrackingMediaKind
import com.nuvio.app.features.tracking.TrackingMediaReference
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingRatingException
import com.nuvio.app.features.tracking.TrackingRatingProvider
import com.nuvio.app.features.tracking.TrackingRatingRecord
import com.nuvio.app.features.tracking.TrackingRatingScope
import com.nuvio.app.features.tracking.TrackingMutationResult
import com.nuvio.app.features.tracking.TrackingRatingTarget
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import com.nuvio.app.features.tracking.toRatingTarget
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.CancellationException
import kotlin.math.roundToInt

internal class AniListRatingsProvider(
    private val sync: AniListSyncRepository,
    private val writes: AniListTrackingWrites,
) : TrackingRatingProvider {
    override val providerId = TrackingProviderId.ANILIST
    val supportedScopes = setOf(TrackingRatingScope.MOVIE, TrackingRatingScope.SHOW)

    fun canRate(target: TrackingRatingTarget): Boolean {
        if (target.scope !in supportedScopes) return false
        val ids = target.ids
        if (ids.anilist != null || ids.mal != null || ids.kitsu != null || ids.anidb != null) return true
        val projection = sync.currentProjection()
        return listOfNotNull(target.catalog?.contentId, ids.imdb).any { projection.mediaIdFor(it) != null }
    }

    suspend fun normalize(target: TrackingRatingTarget): TrackingRatingTarget {
        if (target.scope != TrackingRatingScope.SHOW) return target
        val catalogType = target.catalog?.contentType?.trim()?.lowercase()
        if (catalogType == "movie" || catalogType == "film") return target.copy(scope = TrackingRatingScope.MOVIE)
        val projection = sync.currentProjection()
        val mediaId = projection.mediaIdForTarget(target) ?: return target
        val media = projection.entryByMediaId[mediaId]?.media ?: return target
        return if (media.isMovie) target.copy(scope = TrackingRatingScope.MOVIE) else target
    }

    suspend fun fetchRatings(profileId: Int, scope: TrackingRatingScope): List<TrackingRatingRecord> {
        scope(profileId)
        if (scope !in supportedScopes) return emptyList()
        val projection = sync.currentProjection()
        return projection.entryByMediaId.values.mapNotNull { entry ->
            val media = entry.media ?: return@mapNotNull null
            if (entry.score <= 0.0) return@mapNotNull null
            val entryScope = if (media.isMovie) TrackingRatingScope.MOVIE else TrackingRatingScope.SHOW
            if (entryScope != scope) return@mapNotNull null
            val mapping = projection.mapping(entry.mediaId)
            TrackingRatingRecord(
                scope = entryScope,
                ids = TrackingExternalIds(
                    imdb = mapping?.imdb,
                    mal = mapping?.mal ?: media.idMal,
                    anidb = mapping?.anidb,
                    anilist = media.id,
                    kitsu = mapping?.kitsu,
                ),
                rating = (entry.score / 10.0).roundToInt().coerceIn(TRACKING_RATING_MIN, TRACKING_RATING_MAX),
            )
        }
    }

    suspend fun setRating(profileId: Int, target: TrackingRatingTarget, rating: Int) {
        val authScope = scope(profileId)
        val mediaId = resolve(target) ?: throw TrackingRatingException("This title could not be found on AniList")
        writes.setScore(authScope, mediaId, rating.coerceIn(TRACKING_RATING_MIN, TRACKING_RATING_MAX) * 10)
    }

    suspend fun removeRating(profileId: Int, target: TrackingRatingTarget) {
        val authScope = scope(profileId)
        // resolve() also returns null on network failure; reporting "removed" then
        // would silently keep the server rating. Fail so the sheet can retry.
        val mediaId = resolve(target)
            ?: throw TrackingRatingException("This title could not be found on AniList")
        writes.setScore(authScope, mediaId, 0)
    }

    // Desktop TrackingRatingProvider interface (Enhanced uses canRate/fetchRatings/setRating above).
    override val supportedRatingScopes: Set<TrackingRatingScope> get() = supportedScopes
    override val changes: Flow<Any?> get() = sync.projectionState

    override fun supports(media: TrackingMediaReference): Boolean = canRate(media.toRatingTarget())

    override fun rating(media: TrackingMediaReference): Double? = ratingForTarget(media.toRatingTarget())

    override fun supportsRatingTarget(target: TrackingRatingTarget): Boolean = canRate(target)

    override fun ratingForTarget(target: TrackingRatingTarget): Double? {
        // Title-only provider: never surface the show score for season/episode targets.
        if (target.scope !in supportedScopes) return null
        val projection = sync.currentProjection()
        val mediaId = projection.mediaIdForTarget(target) ?: return null
        val score = projection.entryByMediaId[mediaId]?.score ?: return null
        return (score / 10.0).takeIf { it > 0.0 }
    }

    override suspend fun rate(
        profileId: Int,
        media: TrackingMediaReference,
        rating: Int?,
    ): TrackingMutationResult = rateTarget(profileId, media.toRatingTarget(), rating)

    override suspend fun rateTarget(
        profileId: Int,
        target: TrackingRatingTarget,
        rating: Int?,
    ): TrackingMutationResult = try {
        val normalized = normalize(target)
        if (rating == null) removeRating(profileId, normalized) else setRating(profileId, normalized, rating)
        TrackingMutationResult(attemptedCount = 1)
    } catch (error: TrackingRatingException) {
        TrackingMutationResult(attemptedCount = 1, notFoundCount = 1)
    }

    override fun onEnabled() {
        sync.refreshAsync(TrackingRefreshIntent.INVALIDATED)
    }

    /**
     * Projection lookup for every identity a target can carry. Writes already resolve
     * MAL/Kitsu/AniDB ids (via ARM), so display/normalize must match them too or an
     * existing score shows as unrated and gets overwritten blindly. The projection's
     * alias index carries `mal:`/`kitsu:`/`anidb:`/`anilist:` keys from each mapping;
     * the scan additionally covers a target MAL id that only appears as `media.idMal`
     * when the stored mapping's MAL id differs.
     */
    private fun AniListProjection.mediaIdForTarget(target: TrackingRatingTarget): Long? {
        val ids = target.ids
        val aliases = listOfNotNull(
            ids.anilist?.let { "anilist:$it" },
            target.catalog?.contentId,
            ids.imdb,
            ids.mal?.let { "mal:$it" },
            ids.kitsu?.let { "kitsu:$it" },
            ids.anidb?.let { "anidb:$it" },
        )
        aliases.mapNotNull { mediaIdFor(it) }
            .firstOrNull { it in entryByMediaId }
            ?.let { return it }
        if (ids.mal == null && ids.kitsu == null && ids.anidb == null) return ids.anilist
        return entryByMediaId.values.firstOrNull { entry ->
            val mapping = mapping(entry.mediaId)
            (ids.mal != null && (mapping?.mal == ids.mal || entry.media?.idMal == ids.mal)) ||
                (ids.kitsu != null && mapping?.kitsu == ids.kitsu) ||
                (ids.anidb != null && mapping?.anidb == ids.anidb)
        }?.mediaId ?: ids.anilist
    }

    private suspend fun resolve(target: TrackingRatingTarget): Long? {
        val projection = sync.currentProjection()
        projection.mediaIdForTarget(target)
            ?.takeIf { it in projection.entryByMediaId }
            ?.let { return it }
        return try {
            writes.resolve(
                TrackingMediaReference(
                    kind = if (target.scope == TrackingRatingScope.MOVIE) TrackingMediaKind.MOVIE else target.kind,
                    title = target.title,
                    year = target.year,
                    ids = target.ids,
                    catalog = target.catalog,
                ),
            )?.mediaId
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    private fun scope(profileId: Int) = sync.currentScope().also {
        if (it.profileId != profileId) throw CancellationException("AniList profile changed")
    }
}
