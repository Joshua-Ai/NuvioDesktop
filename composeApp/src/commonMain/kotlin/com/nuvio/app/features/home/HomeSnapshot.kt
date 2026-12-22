package com.nuvio.app.features.home

/**
 * Instant home snapshot (Enhanced): the last published home rows + hero are
 * persisted through AppFileCache so a cold start / profile switch paints
 * content immediately while catalogs refresh. Caps are smaller in
 * performance mode (Surface Go 2); oversized payloads are not stored.
 */

import com.nuvio.app.core.storage.AppFileCache
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.time.Clock

private val homeSnapshotJson = Json {
    ignoreUnknownKeys = true
}

@Serializable
private data class SnapshotMeta(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val banner: String? = null,
    val logo: String? = null,
    val posterShape: String? = null,
    val description: String? = null,
    val releaseInfo: String? = null,
    val rawReleaseDate: String? = null,
    val popularity: Double? = null,
    val voteCount: Int? = null,
    val imdbRating: String? = null,
    val genres: List<String> = emptyList(),
    val rawPosterUrl: String? = null,
    val landscapePoster: String? = null,
    val rawLandscapePosterUrl: String? = null,
)

@Serializable
internal data class SnapshotTarget(
    val kind: String,
    val contentType: String,
    val supportsPagination: Boolean = false,
    // Legacy fields, decode-only: configured manifest URLs can embed API
    // keys/config and server connection ids identify a private server, so
    // neither is persisted any more (home-final2 C4). Targets are
    // re-resolved from the current catalog definitions on publish; a
    // persisted value from an old snapshot is ignored, never restored.
    val manifestUrl: String? = null,
    val catalogId: String? = null,
    val genre: String? = null,
    val connectionId: String? = null,
    val libraryId: String? = null,
    val collectionId: String? = null,
    val addonId: String? = null,
)

@Serializable
private data class SnapshotSection(
    val cacheKey: String,
    val key: String,
    val title: String,
    val subtitle: String,
    val addonName: String,
    val target: SnapshotTarget,
    val items: List<SnapshotMeta>,
    val availableItemCount: Int,
    val hasMore: Boolean = false,
)

@Serializable
private data class SnapshotPayload(
    val profileKey: String,
    val savedAtMillis: Long,
    val sections: List<SnapshotSection> = emptyList(),
    val heroItems: List<SnapshotMeta> = emptyList(),
)

internal class HomeSnapshot(
    val profileKey: String,
    val sections: List<Pair<String, HomeCatalogSection>>,
    val heroItems: List<MetaPreview>,
)

internal object HomeSnapshotStore {
    private val maxSections: Int
        get() = if (PerformanceSettingsRepository.isEnabled) 12 else 24
    private val maxItemsPerSection: Int
        get() = if (PerformanceSettingsRepository.isEnabled) 15 else 30
    private val maxHeroItems: Int
        get() = if (PerformanceSettingsRepository.isEnabled) 6 else 10

    private const val MaxPayloadChars = 2 * 1024 * 1024

    /** Paint-then-refresh is only useful while the rows are recent. */
    private const val MaxSnapshotAgeMillis = 72L * 60L * 60L * 1000L

    fun currentProfileKey(): String? {
        val profile = ProfileRepository.state.value.activeProfile ?: return null
        return "${profile.userId}|${profile.id}|${profile.profileIndex}"
    }

    private fun pathFor(profileKey: String): String =
        "home/${profileKey.length}_${profileKey.hashCode().toUInt()}.json"

    fun load(profileKey: String): HomeSnapshot? = runCatching {
        // Bounded read: size is checked before the payload is resident,
        // not after (home-final2 C4).
        val payload = AppFileCache.read(pathFor(profileKey), MaxPayloadChars.toLong())
            ?.takeIf { it.isNotBlank() && it.length <= MaxPayloadChars } ?: return null
        val decoded = homeSnapshotJson.decodeFromString<SnapshotPayload>(payload)
        if (decoded.profileKey != profileKey) return null
        // TTL: savedAtMillis was persisted but never checked, so
        // arbitrarily old rows painted on cold start (and forever if
        // refresh kept failing). Expired snapshots are deleted so they
        // cannot resurrect on the next launch.
        val ageMillis = Clock.System.now().toEpochMilliseconds() - decoded.savedAtMillis
        if (decoded.savedAtMillis <= 0L || ageMillis < 0L || ageMillis > MaxSnapshotAgeMillis) {
            AppFileCache.delete(pathFor(profileKey))
            return null
        }
        HomeSnapshot(
            profileKey = profileKey,
            sections = decoded.sections.take(maxSections).mapNotNull { section ->
                val target = section.target.toTarget() ?: return@mapNotNull null
                section.cacheKey to HomeCatalogSection(
                    key = section.key,
                    title = section.title,
                    subtitle = section.subtitle,
                    addonName = section.addonName,
                    target = target,
                    items = section.items.take(maxItemsPerSection).map { it.toMetaPreview() },
                    availableItemCount = section.availableItemCount,
                    hasMore = section.hasMore,
                )
            },
            heroItems = decoded.heroItems.take(maxHeroItems).map { it.toMetaPreview() },
        )
    }.getOrNull()

    fun save(
        profileKey: String,
        savedAtMillis: Long,
        sections: List<Pair<String, HomeCatalogSection>>,
        heroItems: List<MetaPreview>,
    ) {
        runCatching {
            val payload = SnapshotPayload(
                profileKey = profileKey,
                savedAtMillis = savedAtMillis,
                sections = sections.take(maxSections).mapNotNull { (cacheKey, section) ->
                    val target = section.toSnapshotTarget() ?: return@mapNotNull null
                    SnapshotSection(
                        cacheKey = cacheKey,
                        key = section.key,
                        title = section.title,
                        subtitle = section.subtitle,
                        addonName = section.addonName,
                        target = target,
                        items = section.items.take(maxItemsPerSection).map { it.toSnapshotMeta() },
                        availableItemCount = section.availableItemCount,
                        hasMore = section.hasMore,
                    )
                },
                heroItems = heroItems.take(maxHeroItems).map { it.toSnapshotMeta() },
            )
            val encoded = homeSnapshotJson.encodeToString(payload)
            if (encoded.length <= MaxPayloadChars) {
                AppFileCache.write(pathFor(profileKey), encoded)
            }
        }
    }
}

private fun MetaPreview.toSnapshotMeta(): SnapshotMeta = SnapshotMeta(
    id = id,
    type = type,
    name = name,
    poster = poster,
    banner = banner,
    logo = logo,
    posterShape = posterShape.name,
    description = description,
    releaseInfo = releaseInfo,
    rawReleaseDate = rawReleaseDate,
    popularity = popularity,
    voteCount = voteCount,
    imdbRating = imdbRating,
    genres = genres,
    rawPosterUrl = rawPosterUrl,
    landscapePoster = landscapePoster,
    rawLandscapePosterUrl = rawLandscapePosterUrl,
)

private fun SnapshotMeta.toMetaPreview(): MetaPreview = MetaPreview(
    id = id,
    type = type,
    name = name,
    poster = poster,
    banner = banner,
    logo = logo,
    posterShape = PosterShape.entries.firstOrNull { it.name == posterShape } ?: PosterShape.Poster,
    description = description,
    releaseInfo = releaseInfo,
    rawReleaseDate = rawReleaseDate,
    popularity = popularity,
    voteCount = voteCount,
    imdbRating = imdbRating,
    genres = genres,
    rawPosterUrl = rawPosterUrl,
    landscapePoster = landscapePoster,
    rawLandscapePosterUrl = rawLandscapePosterUrl,
)

internal fun HomeCatalogSection.toSnapshotTarget(): SnapshotTarget? = when (val target = target) {
    is CatalogTarget.Addon -> SnapshotTarget(
        kind = "addon",
        contentType = target.contentType,
        supportsPagination = target.supportsPagination,
        catalogId = target.catalogId,
        genre = target.genre,
        // Section key is "<manifestId>:<type>:<catalogId>"; the manifest
        // id identifies the addon without persisting its configured URL.
        addonId = key.removeSuffix(":${target.contentType}:${target.catalogId}"),
    )
    is CatalogTarget.Server -> SnapshotTarget(
        kind = "server",
        contentType = target.contentType,
        libraryId = target.libraryId,
        collectionId = target.collectionId,
    )
    else -> null
}

private fun SnapshotTarget.toTarget(): CatalogTarget? = when (kind) {
    // Blank manifestUrl/connectionId placeholders: HomeRepository
    // re-resolves them from the matching current definition before the
    // row can be opened (see resolveSnapshotTarget). Persisted legacy
    // values are deliberately not read back.
    "addon" -> CatalogTarget.Addon(
        manifestUrl = "",
        contentType = contentType,
        catalogId = catalogId ?: return null,
        genre = genre,
        supportsPagination = supportsPagination,
    )
    "server" -> CatalogTarget.Server(
        connectionId = "",
        libraryId = libraryId,
        contentType = contentType,
        collectionId = collectionId,
    )
    else -> null
}

/**
 * Fills a snapshot section's redacted target from its current catalog
 * definition. Identity when the target is already resolved or no
 * definition matches, so publish memoization/skipping is unaffected.
 */
internal fun HomeCatalogSection.resolveSnapshotTarget(
    definition: HomeCatalogDefinition?,
): HomeCatalogSection {
    if (definition == null) return this
    val resolved = when (val current = target) {
        is CatalogTarget.Addon ->
            if (current.manifestUrl.isBlank() && definition.manifestUrl.isNotBlank()) {
                current.copy(manifestUrl = definition.manifestUrl)
            } else {
                current
            }
        is CatalogTarget.Server ->
            if (current.connectionId.isBlank() && !definition.serverConnectionId.isNullOrBlank()) {
                current.copy(connectionId = definition.serverConnectionId)
            } else {
                current
            }
        else -> current
    }
    return if (resolved === target) this else copy(target = resolved)
}
