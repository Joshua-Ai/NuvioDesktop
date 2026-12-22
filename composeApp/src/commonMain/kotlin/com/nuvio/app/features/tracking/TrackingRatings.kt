package com.nuvio.app.features.tracking

import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

const val TRACKING_RATING_MIN = 1
const val TRACKING_RATING_MAX = 10

enum class TrackingRatingScope {
    MOVIE,
    SHOW,
    SEASON,
    EPISODE,
}

/**
 * What a personal rating applies to. [TrackingMediaReference] alone cannot express a season
 * rating (it is either a title or an episode), so the in-app ratings layer passes this around
 * and providers that can rate seasons override [TrackingRatingProvider.rateTarget] /
 * [TrackingRatingProvider.ratingForTarget] and declare [TrackingRatingScope.SEASON] in
 * [TrackingRatingProvider.supportedRatingScopes] (MDBList/Trakt/WeTrakr do; SIMKL is
 * title-only and declares just MOVIE/SHOW).
 */
data class TrackingRatingTarget(
    val scope: TrackingRatingScope,
    val kind: TrackingMediaKind,
    val ids: TrackingExternalIds = TrackingExternalIds(),
    val title: String? = null,
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val catalog: TrackingCatalogReference? = null,
) {
    val isValid: Boolean
        get() = ids.hasAny || !title.isNullOrBlank()

    val key: String
        get() = buildString {
            append(scope.name.lowercase())
            append(':')
            append(
                ids.simkl?.let { "simkl:$it" }
                    ?: ids.imdb?.let { "imdb:$it" }
                    ?: ids.tmdb?.let { "tmdb:$it" }
                    ?: ids.tvdb?.let { "tvdb:$it" }
                    ?: ids.trakt?.let { "trakt:$it" }
                    ?: ids.mal?.let { "mal:$it" }
                    ?: ids.anidb?.let { "anidb:$it" }
                    ?: ids.anilist?.let { "anilist:$it" }
                    ?: ids.kitsu?.let { "kitsu:$it" }
                    ?: ids.mdblist?.let { "mdblist:$it" }
                    ?: "title:${title.orEmpty().trim().lowercase()}:${year ?: 0}",
            )
            season?.let { append(":s").append(it) }
            episode?.let { append(":e").append(it) }
        }

    fun toMediaReference(): TrackingMediaReference = TrackingMediaReference(
        kind = kind,
        title = title,
        year = year,
        ids = ids,
        episode = if (scope == TrackingRatingScope.EPISODE && episode != null) {
            TrackingEpisode(season = season, number = episode, title = episodeTitle)
        } else {
            null
        },
        catalog = catalog,
    )
}

interface TrackingRatingProvider {
    val providerId: TrackingProviderId
    val changes: Flow<Any?>

    /**
     * Rating scopes this provider can write. Defaults to the scopes the media-based methods
     * below can express; season-capable providers (Trakt, MDBList, WeTrakr) add
     * [TrackingRatingScope.SEASON] and override the target-based methods, and title-only
     * providers (SIMKL, AniList) narrow the set.
     */
    val supportedRatingScopes: Set<TrackingRatingScope>
        get() = setOf(
            TrackingRatingScope.MOVIE,
            TrackingRatingScope.SHOW,
            TrackingRatingScope.EPISODE,
        )

    fun supports(media: TrackingMediaReference): Boolean

    fun rating(media: TrackingMediaReference): Double?

    suspend fun rate(profileId: Int, media: TrackingMediaReference, rating: Int?): TrackingMutationResult

    fun supportsRatingTarget(target: TrackingRatingTarget): Boolean =
        target.scope in supportedRatingScopes && supports(target.toMediaReference())

    fun ratingForTarget(target: TrackingRatingTarget): Double? =
        rating(target.toMediaReference())

    suspend fun rateTarget(
        profileId: Int,
        target: TrackingRatingTarget,
        rating: Int?,
    ): TrackingMutationResult = rate(profileId, target.toMediaReference(), rating)

    fun onEnabled() = Unit
}

data class TrackingRatingState(
    val provider: TrackingProviderId? = null,
    val rating: Double? = null,
) {
    val isAvailable: Boolean
        get() = provider != null
}

object TrackingRatings {
    const val MAX = 10

    private val recent = MutableStateFlow<Map<String, Double?>>(emptyMap())

    fun observe(media: TrackingMediaReference): Flow<TrackingRatingState> =
        combine(
            listOf(TrackingSettingsRepository.uiState, TrackingProviderRegistry.connectedProviderIds, recent) +
                TrackingProviderRegistry.ratingProviders().map(TrackingRatingProvider::changes),
        ) { current(media) }.distinctUntilChanged()

    fun current(media: TrackingMediaReference): TrackingRatingState {
        val provider = provider(media) ?: return TrackingRatingState()
        val key = media.ratingKey(provider.providerId)
        val stored = provider.rating(media)
        val overrides = recent.value
        val rating = if (key in overrides) {
            if (overrides[key] == stored) recent.update { it - key }
            overrides[key]
        } else {
            stored
        }
        return TrackingRatingState(provider.providerId, rating)
    }

    suspend fun rate(media: TrackingMediaReference, rating: Int?): Boolean = withContext(NonCancellable) {
        require(rating == null || rating in 1..MAX)
        val provider = provider(media) ?: return@withContext false
        val saved = try {
            provider.rate(ProfileRepository.activeProfileId, media, rating).isComplete
        } catch (_: CancellationException) {
            // NonCancellable: this can only be a provider's profile-changed guard, not
            // real cancellation. Report failure instead of wedging the caller's launch.
            false
        } catch (_: Exception) {
            false
        }
        if (saved) recent.update { it + (media.ratingKey(provider.providerId) to rating?.toDouble()) }
        saved
    }

    fun setSource(source: TrackingProviderId?) {
        TrackingSettingsRepository.setRatingSource(source)
        source?.let(TrackingProviderRegistry::ratingProvider)?.onEnabled()
    }

    private fun provider(media: TrackingMediaReference): TrackingRatingProvider? {
        val source = TrackingSettingsRepository.uiState.value.ratingSource ?: return null
        if (source !in TrackingProviderRegistry.connectedProviderIds.value) return null
        return TrackingProviderRegistry.ratingProvider(source)?.takeIf { it.supports(media) }
    }

    private fun TrackingMediaReference.ratingKey(provider: TrackingProviderId): String = buildString {
        append(ProfileRepository.activeProfileId)
        append(':')
        append(provider.storageId)
        append(':')
        append(stableKey)
        episode?.let {
            append(':')
            append(it.season ?: -1)
            append(':')
            append(it.number)
        }
    }
}
