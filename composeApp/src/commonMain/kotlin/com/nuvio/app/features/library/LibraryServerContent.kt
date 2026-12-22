package com.nuvio.app.features.library

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.concurrent.PlaybackConcurrencyLimiter
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.HomeCatalogRowSection
import com.nuvio.app.features.home.components.HomeEmptyStateCard
import com.nuvio.app.features.home.components.HomeSkeletonRow
import com.nuvio.app.features.servers.ServerCatalog
import com.nuvio.app.features.servers.ServerFailure
import com.nuvio.app.features.servers.ServerLibraryRef
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.servers.message
import com.nuvio.app.features.servers.serverFailure
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_retry
import nuvio.composeapp.generated.resources.library_server_load_failed
import nuvio.composeapp.generated.resources.library_servers_empty_message
import nuvio.composeapp.generated.resources.library_servers_empty_title
import org.jetbrains.compose.resources.stringResource

internal data class LibraryServerShelf(
    val ref: ServerLibraryRef,
    val section: HomeCatalogSection? = null,
    val failure: ServerFailure? = null,
)

private var serverShelvesCache: Triple<Int, String, Pair<Long, List<LibraryServerShelf>>>? = null

internal suspend fun loadServerShelves(
    onPartialShelves: (List<LibraryServerShelf>) -> Unit = {},
): List<LibraryServerShelf> {
    val refs = ServerCatalog.libraries()
    val profileId = ProfileRepository.activeProfileId
    // Revision in the key: editing/removing a server must not serve
    // shelves cached for the previous configuration within the TTL.
    val cacheKey = ServerRepository.uiState.value.revision.toString() + "|" +
        refs.joinToString("|") { "${it.connection.id}:${it.library.id}" }
    val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
    serverShelvesCache?.let { (cachedProfile, cachedKey, cached) ->
        if (cachedProfile == profileId && cachedKey == cacheKey &&
            now - cached.first < SERVER_SHELVES_TTL_MS
        ) {
            return cached.second
        }
    }
    // Capped fan-out: one async per server library was unbounded.
    val limiter = PlaybackConcurrencyLimiter {
        PlaybackWorkGate.cappedConcurrency(normal = 4, duringPlayback = 2, duringPlaybackPerformance = 2)
    }
    // Publish shelves incrementally (in ref order) as each library
    // lands: awaitAll alone made one slow library block every shelf.
    // Partials with nothing renderable are withheld so the all-empty
    // state cannot flash while other libraries are still loading.
    val completed = arrayOfNulls<LibraryServerShelf>(refs.size)
    val completedLock = SynchronizedObject()
    val shelves = coroutineScope {
        refs.mapIndexed { index, ref ->
            async {
                val shelf = limiter.withPermit {
                    try {
                        LibraryServerShelf(ref, section = ServerCatalog.librarySection(ref, SERVER_SHELF_LIMIT))
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        LibraryServerShelf(ref, failure = error.serverFailure())
                    }
                }
                val partial = synchronized(completedLock) {
                    completed[index] = shelf
                    completed.filterNotNull()
                }
                if (partial.any { it.failure != null || !it.section?.items.isNullOrEmpty() }) {
                    onPartialShelves(partial)
                }
                shelf
            }
        }.awaitAll()
    }
    // Never cache failures: the retry action must actually retry.
    if (shelves.none { it.failure != null }) {
        serverShelvesCache = Triple(profileId, cacheKey, now to shelves)
    }
    return shelves
}

internal fun LazyListScope.serverLibraryContent(
    shelves: List<LibraryServerShelf>?,
    watchedKeys: Set<String>,
    fullyWatchedSeriesKeys: Set<String>,
    onCatalogClick: ((HomeCatalogSection) -> Unit)?,
    onPosterClick: ((MetaPreview) -> Unit)?,
    onPosterLongClick: ((MetaPreview) -> Unit)?,
    onRetry: () -> Unit,
) {
    when {
        shelves == null -> items(3) { HomeSkeletonRow(horizontalPadding = 16.dp) }

        shelves.isEmpty() -> item {
            HomeEmptyStateCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                title = stringResource(Res.string.library_servers_empty_title),
                message = stringResource(Res.string.library_servers_empty_message),
            )
        }

        shelves.all { it.failure == null && it.section?.items.isNullOrEmpty() } -> item {
            HomeEmptyStateCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                title = stringResource(Res.string.library_servers_empty_title),
                message = stringResource(Res.string.library_servers_empty_message),
            )
        }

        else -> shelves.forEach { shelf ->
            val section = shelf.section
            if (section != null && section.items.isNotEmpty()) {
                item(key = "server-shelf:${section.key}") {
                    HomeCatalogRowSection(
                        section = section,
                        watchedKeys = watchedKeys,
                        fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                        onViewAllClick = onCatalogClick?.takeIf { section.hasMore }?.let { open -> { open(section) } },
                        onPosterClick = onPosterClick,
                        onPosterLongClick = onPosterLongClick,
                    )
                }
            } else if (shelf.failure != null) {
                item(key = "server-shelf-error:${shelf.ref.connection.id}:${shelf.ref.library.id}") {
                    HomeEmptyStateCard(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        title = stringResource(Res.string.library_server_load_failed, shelf.ref.title),
                        message = stringResource(shelf.failure.message()),
                        actionLabel = stringResource(Res.string.action_retry),
                        onActionClick = onRetry,
                    )
                }
            }
        }
    }
}

private const val SERVER_SHELF_LIMIT = 18
private const val SERVER_SHELVES_TTL_MS = 60_000L
