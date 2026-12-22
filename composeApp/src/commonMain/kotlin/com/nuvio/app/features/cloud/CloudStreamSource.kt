package com.nuvio.app.features.cloud

import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamProxyHeaders
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

const val CLOUD_ADDON_ID = "nuvio-cloud"

object CloudStreamSource {
    private val lock = SynchronizedObject()
    private val targets = mutableMapOf<String, Pair<String, String>>()

    private var focusedContentId: String? = null

    // Last computed group, keyed by the exact providers/metas snapshots
    // it was built from: every streams load previously rescanned all
    // items x files (plus metaFor per file) even when nothing changed.
    private var cachedGroupKey: String? = null
    private var cachedProviders: List<CloudLibraryProviderState>? = null
    private var cachedMetas: Map<String, CloudTitleMeta>? = null
    private var cachedGroup: AddonStreamGroup? = null

    fun isCloudStream(stream: StreamItem): Boolean = stream.addonId == CLOUD_ADDON_ID

    /** Account-wipe / profile-switch hook: forget remembered targets. */
    fun clearLocalState() {
        synchronized(lock) {
            targets.clear()
            cachedGroupKey = null
            cachedProviders = null
            cachedMetas = null
            cachedGroup = null
        }
        focusedContentId = null
    }

    fun focus(contentId: String) {
        focusedContentId = contentId
    }

    fun isFocused(videoId: String, parentMetaId: String?): Boolean {
        val focused = focusedContentId ?: return false
        if (focused.equals(contentIdOf(videoId, parentMetaId), ignoreCase = true)) return true
        focusedContentId = null
        return false
    }

    private fun contentIdOf(videoId: String, parentMetaId: String?): String {
        val raw = parentMetaId ?: videoId
        val head = raw.substringBefore(':')
        // Namespaced ids keep their id segment (dropping trailing
        // season/episode): "kitsu:123" must not collapse to "kitsu", which
        // made every Kitsu/MAL/AniDB title share one identity. Bare ids
        // (IMDb "tt123", possibly with ":season:episode" appended) keep
        // only the head segment.
        return if (head.lowercase() in NamespacedIdPrefixes) {
            head.lowercase() + ":" + raw.split(':').getOrNull(1).orEmpty()
        } else {
            head
        }
    }

    /**
     * Synchronous group for the streams request. Triggers the lazy load via
     * [CloudLibraryRepository.ensureLoaded], which synchronously restores the
     * bounded on-disk cache, so a returning user's cloud files match even if
     * the cloud library was never opened this session. A first-ever load (or
     * a cache too large for the sync restore) still completes async; use
     * [groupAwaitingLoad] from a suspend caller to wait for it, bounded.
     * Deliberately no isLoading placeholder group: StreamsRepository cannot
     * update it later, and a stuck loading group stalls smart/all-sources
     * auto-play until its timeout.
     */
    fun group(
        type: String,
        videoId: String,
        parentMetaId: String?,
        season: Int?,
        episode: Int?,
        label: String,
    ): AddonStreamGroup? {
        CloudLibraryRepository.ensureLoaded()
        return groupFromCurrentState(type, videoId, parentMetaId, season, episode, label)
    }

    /**
     * [group] after a bounded lazy-load wait: library first, then — only if
     * nothing matched yet — poster/title metadata lookups, each capped by
     * [timeoutMs] so stream search is never held up indefinitely by a slow
     * WebDAV crawl or a large uncached library.
     */
    suspend fun groupAwaitingLoad(
        type: String,
        videoId: String,
        parentMetaId: String?,
        season: Int?,
        episode: Int?,
        label: String,
        timeoutMs: Long = 8_000L,
    ): AddonStreamGroup? {
        val state = CloudLibraryRepository.ensureLoadedAndAwait(timeoutMs)
        groupFromCurrentState(type, videoId, parentMetaId, season, episode, label)?.let { return it }
        val current = CloudLibraryRepository.uiState.value
        if (!current.isEnabled || current.items.isEmpty()) return null
        CloudMetadataRepository.requestAndAwait(current.items, timeoutMs)
        return groupFromCurrentState(type, videoId, parentMetaId, season, episode, label)
    }

    private fun groupFromCurrentState(
        type: String,
        videoId: String,
        parentMetaId: String?,
        season: Int?,
        episode: Int?,
        label: String,
    ): AddonStreamGroup? {
        val state = CloudLibraryRepository.uiState.value
        if (!state.isEnabled || state.items.isEmpty()) return null
        val contentId = contentIdOf(videoId, parentMetaId)
        val isSeries = !type.equals("movie", ignoreCase = true)
        val cacheKey = "$type|$contentId|$season|$episode|$label"
        val metasSnapshot = CloudMetadataRepository.metas.value
        synchronized(lock) {
            if (cacheKey == cachedGroupKey &&
                cachedProviders === state.providers &&
                cachedMetas === metasSnapshot
            ) {
                return cachedGroup
            }
        }
        CloudMetadataRepository.request(state.items)
        val streams = state.items.asSequence()
            .flatMap { it.cloudTitleFiles().asSequence() }
            .filter { titleFile ->
                val parsed = titleFile.parsed ?: return@filter false
                val meta = CloudMetadataRepository.metaFor(parsed) ?: return@filter false
                val sameTitle = meta.imdbId.equals(contentId, ignoreCase = true) || meta.contentId.equals(contentId, ignoreCase = true) ||
                    "tmdb:${meta.tmdbId}".equals(contentId, ignoreCase = true)
                if (!sameTitle) return@filter false
                // A movie match must not serve a series request (or
                // vice versa) just because the ids collide.
                if (isSeries != (meta.type == "series")) return@filter false
                if (!isSeries) return@filter true
                parsed.coversEpisode(season, episode)
            }
            .distinctBy { it.item.stableKey to it.file.stableKey }
            .map { titleFile -> titleFile.toStream(label) }
            .toList()
        val group = if (streams.isEmpty()) {
            null
        } else {
            AddonStreamGroup(
                addonName = label,
                addonId = CLOUD_ADDON_ID,
                streams = streams,
                isLoading = false,
            )
        }
        synchronized(lock) {
            cachedGroupKey = cacheKey
            cachedProviders = state.providers
            cachedMetas = metasSnapshot
            cachedGroup = group
        }
        return group
    }

    private fun CloudTitleFile.toStream(label: String): StreamItem {
        // Description carries the containing item/folder as well as the file
        // name: two same-named, same-size files in different folders (or on
        // different connections with the same provider label) previously
        // produced identical stream keys, so resolve() could play the wrong
        // file. The binge group scopes next-episode picks to this item.
        val description = if (item.name.isNotBlank() && item.name != file.name) {
            "${item.name} · ${file.name}"
        } else {
            file.name
        }
        var stream = StreamItem(
            name = "$label · ${item.providerName}",
            description = description,
            addonName = label,
            addonId = CLOUD_ADDON_ID,
            behaviorHints = StreamBehaviorHints(
                bingeGroup = "$CLOUD_ADDON_ID|${item.stableKey}",
                videoSize = file.sizeBytes,
                filename = file.name,
            ),
        )
        val target = item.stableKey to file.stableKey
        synchronized(lock) {
            if (targets.size >= MaxRememberedTargets) targets.clear()
            // Residual collision (same item, same file name+size,
            // different file id): disambiguate deterministically with
            // a strong hash of item+file identity so this stream's key
            // stays unique and travels with it; loop in case the
            // suffixed key also collides with a different target.
            var attempt = 0
            while (true) {
                val existing = targets[stream.key()]
                if (existing == null || existing == target) break
                attempt++
                val suffix = CloudHash.sha256Hex(
                    item.stableKey + "|" + file.stableKey + "|" + attempt,
                ).take(12)
                stream = stream.copy(description = "$description · $suffix")
            }
            targets[stream.key()] = target
        }
        return stream
    }

    suspend fun resolve(stream: StreamItem): StreamItem? {
        val (itemKey, fileKey) = synchronized(lock) { targets[stream.key()] } ?: return null
        val item = CloudLibraryRepository.uiState.value.items.firstOrNull { it.stableKey == itemKey } ?: return null
        val file = item.files.firstOrNull { it.stableKey == fileKey } ?: return null
        val resolved = CloudLibraryRepository.resolvePlayback(item, file) as? CloudLibraryPlaybackResult.Success ?: return null
        return stream.copy(
            url = resolved.url,
            behaviorHints = stream.behaviorHints.copy(
                proxyHeaders = resolved.headers.takeIf { it.isNotEmpty() }?.let { StreamProxyHeaders(request = it) },
            ),
        )
    }

    private fun StreamItem.key(): String =
        "$name|$description|${behaviorHints.filename}|${behaviorHints.videoSize}|${behaviorHints.bingeGroup}"

    private val NamespacedIdPrefixes = setOf("tmdb", "kitsu", "mal", "anidb", "anilist")

    private const val MaxRememberedTargets = 512
}
