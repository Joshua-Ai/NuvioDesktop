package com.nuvio.app.features.cloud

import com.nuvio.app.features.debrid.DebridProvider
import com.nuvio.app.features.debrid.DebridProviderCapability
import com.nuvio.app.features.debrid.DebridServiceCredential
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.webdav_partial_cross_origin
import nuvio.composeapp.generated.resources.webdav_partial_depth_limit
import nuvio.composeapp.generated.resources.webdav_partial_depth_limit_performance
import nuvio.composeapp.generated.resources.webdav_partial_file_limit
import nuvio.composeapp.generated.resources.webdav_partial_folder_too_large
import nuvio.composeapp.generated.resources.webdav_partial_folders_unreadable
import nuvio.composeapp.generated.resources.webdav_partial_item_limit
import nuvio.composeapp.generated.resources.webdav_partial_request_limit
import org.jetbrains.compose.resources.getString

internal class WebDavCloudLibraryProviderApi : CloudLibraryProviderApi {
    override val provider: DebridProvider = DebridProvider(
        id = "webdav",
        displayName = "WebDAV",
        shortName = "WebDAV",
        visibleInUi = false,
        capabilities = setOf(DebridProviderCapability.CloudLibrary),
    )

    override fun handles(providerId: String): Boolean = isWebDavProviderId(providerId)

    override suspend fun listItems(apiKey: String): Result<List<CloudLibraryItem>> =
        Result.failure(IllegalStateException("WebDAV needs its connection"))

    override suspend fun listItems(credential: DebridServiceCredential): Result<List<CloudLibraryItem>> =
        listItemsResult(credential).map { it.items }

    override suspend fun listItemsResult(
        credential: DebridServiceCredential,
    ): Result<CloudLibraryListResult> {
        val connection = WebDavRepository.connection(credential.provider.id)
            ?: return Result.failure(IllegalStateException("WebDAV connection not found"))
        return runCatching { crawl(connection) }
    }

    override suspend fun resolvePlayback(
        apiKey: String,
        item: CloudLibraryItem,
        file: CloudLibraryFile,
    ): CloudLibraryPlaybackResult {
        val connection = WebDavRepository.connection(item.providerId)
            ?: return CloudLibraryPlaybackResult.MissingCredentials
        val url = file.id?.takeIf { it.isNotBlank() } ?: return CloudLibraryPlaybackResult.NotPlayable
        // file.id is a URL restored from the on-disk cache: never attach
        // credentials to (or even play) a URL outside the configured
        // origin. A poisoned cache must not harvest Basic credentials.
        if (!connection.isTrustedUrl(url)) return CloudLibraryPlaybackResult.NotPlayable
        return CloudLibraryPlaybackResult.Success(
            url = url,
            filename = file.name,
            videoSizeBytes = file.sizeBytes,
            headers = connection.authorizationHeaderFor(url),
        )
    }

    private suspend fun crawl(connection: WebDavConnection): CloudLibraryListResult = coroutineScope {
        // Crawl caps keep a huge server from saturating low-end hardware:
        // performance mode crawls shallower, slower and stops sooner. The
        // 12h cache in CloudLibraryRepository means this rarely re-runs.
        val performanceMode = PerformanceSettingsRepository.isEnabled
        val maxDepth = if (performanceMode) PerformanceMaxDepth else MaxDepth
        val maxRequests = if (performanceMode) PerformanceMaxRequests else MaxRequests
        val maxItems = if (performanceMode) PerformanceMaxItems else MaxItems
        val permits = Semaphore(if (performanceMode) PerformanceMaxConcurrentRequests else MaxConcurrentRequests)
        val items = mutableListOf<CloudLibraryItem>()
        // Identity is the normalized URL: distinct files that share a
        // name+size in different folders are distinct library entries.
        val seenVideos = mutableSetOf<String>()
        // Visited folders break symlink/alias/`../` cycles instead of
        // re-crawling them until the request cap.
        val visitedFolders = mutableSetOf(folderKey(connection.url))
        var fileCount = 0
        // Warning bodies are user-facing and persisted in the cache:
        // resolve them localized up front (markPartial is not suspend)
        // and never embed raw exception text.
        val requestLimitWarning = getString(Res.string.webdav_partial_request_limit, maxRequests)
        val foldersUnreadableWarning = getString(Res.string.webdav_partial_folders_unreadable)
        val crossOriginWarning = getString(Res.string.webdav_partial_cross_origin)
        val folderTooLargeWarning = getString(Res.string.webdav_partial_folder_too_large)
        val fileLimitWarning = getString(Res.string.webdav_partial_file_limit, maxItems)
        val itemLimitWarning = getString(Res.string.webdav_partial_item_limit, maxItems)
        val depthLimitWarning = if (performanceMode) {
            getString(Res.string.webdav_partial_depth_limit_performance, maxDepth)
        } else {
            getString(Res.string.webdav_partial_depth_limit, maxDepth)
        }
        var partialReason: String? = null
        // Every cap that ends the crawl with work remaining must flag the
        // result partial: otherwise a silently incomplete library is
        // cached as fresh for 12h and the user never learns why titles
        // are missing. First reason wins.
        fun markPartial(reason: String) {
            if (partialReason == null) partialReason = reason
        }
        var level = listOf(connection.url to 0)
        var requests = 0
        while (level.isNotEmpty() && requests < maxRequests && items.size < maxItems && fileCount < maxItems) {
            val batch = level.take(maxRequests - requests)
            if (batch.size < level.size) {
                markPartial(requestLimitWarning)
            }
            requests += batch.size
            // Bounded fan-out: at most a few asyncs per permit exist at
            // once instead of one per folder in the level (up to 400),
            // which matters on Surface Go 2-class hardware. The
            // semaphore still caps concurrent requests.
            val maxConcurrent = if (performanceMode) {
                PerformanceMaxConcurrentRequests
            } else {
                MaxConcurrentRequests
            }
            val listed = batch.chunked(maxConcurrent * 2).flatMap { chunk ->
                chunk.map { (folderUrl, depth) ->
                    async {
                        permits.withPermit {
                            val result = runCatching { WebDavClient.list(connection, folderUrl) }
                            if (depth == 0) result.getOrThrow()
                            Triple(folderUrl, depth, result)
                        }
                    }
                }.awaitAll()
            }
            val next = mutableListOf<Pair<String, Int>>()
            for ((folderUrl, depth, result) in listed) {
                val listing = result.getOrElse {
                    // A failed subfolder means a partial library: keep
                    // what we have, but flag it so it is not cached as
                    // a complete, fresh crawl. No raw exception text:
                    // the warning is persisted in the on-disk cache and
                    // re-shown after restart.
                    markPartial(foldersUnreadableWarning)
                    WebDavListing(emptyList())
                }
                if (listing.droppedCrossOrigin > 0) {
                    markPartial(crossOriginWarning)
                }
                val entries = listing.entries
                // Bound a single huge folder, not just the BFS levels.
                val boundedEntries = if (entries.size > maxItems) {
                    markPartial(folderTooLargeWarning)
                    entries.take(maxItems)
                } else {
                    entries
                }
                val unseenVideos = boundedEntries
                    .filter { !it.isCollection && it.isVideo() }
                    .filter { seenVideos.add(folderKey(it.url)) }
                val videos = unseenVideos.take((maxItems - fileCount).coerceAtLeast(0))
                if (videos.size < unseenVideos.size) {
                    markPartial(fileLimitWarning)
                }
                if (videos.isNotEmpty()) {
                    fileCount += videos.size
                    if (depth == 0) {
                        videos.forEach { video ->
                            if (items.size < maxItems) {
                                items += singleFileItem(connection, video)
                            } else {
                                markPartial(itemLimitWarning)
                            }
                        }
                    } else if (items.size < maxItems) {
                        items += folderItem(connection, folderUrl, videos)
                    } else {
                        markPartial(itemLimitWarning)
                    }
                }
                val collections = boundedEntries.filter { it.isCollection }
                if (depth < maxDepth) {
                    collections.forEach { entry ->
                        when {
                            folderKey(entry.url) in visitedFolders -> Unit
                            next.size >= maxRequests -> markPartial(requestLimitWarning)
                            visitedFolders.add(folderKey(entry.url)) ->
                                next += entry.url to depth + 1
                        }
                    }
                } else if (collections.any { folderKey(it.url) !in visitedFolders }) {
                    // The common silent-truncation case: media nested
                    // deeper than the crawl depth (3 in performance mode).
                    markPartial(depthLimitWarning)
                }
            }
            level = next
        }
        if (level.isNotEmpty()) {
            // Loop exited on a cap with unexplored folders remaining
            // (next only ever holds unvisited folders).
            markPartial(
                when {
                    requests >= maxRequests -> requestLimitWarning
                    fileCount >= maxItems -> fileLimitWarning
                    else -> itemLimitWarning
                },
            )
        }
        CloudLibraryListResult(items = items, warningMessage = partialReason)
    }

    /** Canonical folder/file identity: lowercase origin + normalized path. */
    private fun folderKey(url: String): String {
        val origin = parseWebDavOrigin(url)
        val prefix = if (origin == null) {
            url.substringBefore("://").lowercase()
        } else {
            "${origin.scheme}://${origin.host}:${origin.effectivePort}"
        }
        return prefix + WebDavClient.normalizedPathKey(url)
    }

    private fun stableId(url: String): String =
        CloudHash.sha256Hex(folderKey(url)).take(24)

    private fun singleFileItem(connection: WebDavConnection, video: WebDavEntry): CloudLibraryItem =
        CloudLibraryItem(
            providerId = connection.providerId,
            providerName = connection.name,
            id = stableId(video.url),
            type = CloudLibraryItemType.File,
            name = video.name,
            sizeBytes = video.sizeBytes,
            files = listOf(video.toFile()),
        )

    private fun folderItem(connection: WebDavConnection, folderUrl: String, videos: List<WebDavEntry>): CloudLibraryItem =
        CloudLibraryItem(
            providerId = connection.providerId,
            providerName = connection.name,
            id = stableId(folderUrl),
            type = CloudLibraryItemType.File,
            name = WebDavClient.percentDecode(folderUrl.trimEnd('/').substringAfterLast('/'))
                .takeUnless { folderName -> videos.size == 1 && folderName.all(Char::isDigit) }
                ?: videos.first().name,
            sizeBytes = videos.mapNotNull { it.sizeBytes }.takeIf { it.isNotEmpty() }?.sum(),
            files = videos.sortedBy { it.name.lowercase() }.map { it.toFile() },
        )

    private fun WebDavEntry.toFile(): CloudLibraryFile =
        CloudLibraryFile(
            id = url,
            name = name,
            sizeBytes = sizeBytes,
            mimeType = contentType,
            playable = true,
        )

    private fun WebDavEntry.isVideo(): Boolean {
        if (contentType?.startsWith("video/", ignoreCase = true) == true) return true
        return name.substringAfterLast('.', "").lowercase() in VideoExtensions
    }

    private companion object {
        const val MaxDepth = 4
        const val MaxRequests = 400
        const val MaxConcurrentRequests = 6
        const val MaxItems = 10_000
        const val PerformanceMaxDepth = 3
        const val PerformanceMaxRequests = 150
        const val PerformanceMaxConcurrentRequests = 3
        const val PerformanceMaxItems = 2_000
        val VideoExtensions = setOf(
            "mkv", "mp4", "m4v", "avi", "mov", "wmv", "webm", "ts", "m2ts", "mts", "mpg", "mpeg", "flv", "ogv", "3gp", "iso",
        )
    }
}
