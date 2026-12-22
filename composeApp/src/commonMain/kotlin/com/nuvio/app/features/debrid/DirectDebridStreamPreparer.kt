package com.nuvio.app.features.debrid

import co.touchlab.kermit.Logger
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.features.player.PlayerSettingsUiState
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamAutoPlayMode
import com.nuvio.app.features.streams.StreamAutoPlaySelector
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.epochMs
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

object DirectDebridStreamPreparer {
    private val log = Logger.withTag("DirectDebridPreparer")
    private val budgetGuard = SynchronizedObject()
    private val minuteStarts = ArrayDeque<Long>()
    private val hourStarts = ArrayDeque<Long>()
    // Streams and Player can both ask at once; serialising runs stops them
    // double-spending the budget on the same candidates (the second run
    // then mostly hits the resolver cache) (debrid-final2 D11).
    private val prepareMutex = Mutex()

    suspend fun prepare(
        streams: List<StreamItem>,
        season: Int?,
        episode: Int?,
        playerSettings: PlayerSettingsUiState,
        installedAddonNames: Set<String>,
        onPrepared: (original: StreamItem, prepared: StreamItem) -> Unit,
    ) {
        prepareMutex.withLock {
            prepareLocked(streams, season, episode, playerSettings, installedAddonNames, onPrepared)
        }
    }

    private suspend fun prepareLocked(
        streams: List<StreamItem>,
        season: Int?,
        episode: Int?,
        playerSettings: PlayerSettingsUiState,
        installedAddonNames: Set<String>,
        onPrepared: (original: StreamItem, prepared: StreamItem) -> Unit,
    ) {
        val settings = DebridSettingsRepository.snapshot()
        val limit = settings.instantPlaybackPreparationLimit
        if (!settings.canResolvePlayableLinks || limit <= 0) return

        val candidates = prioritizeCandidates(
            streams = streams.filter(DirectDebridPlaybackResolver::shouldResolveToPlayableStream),
            limit = limit,
            playerSettings = playerSettings,
            installedAddonNames = installedAddonNames,
        )
        // Cached hits are free: deliver every one, even past the budget.
        val misses = mutableListOf<StreamItem>()
        for (stream in candidates) {
            val cached = DirectDebridPlaybackResolver.cachedPlayableStream(stream, season, episode)
            if (cached != null) onPrepared(stream, cached) else misses += stream
        }
        // Budget is spent in priority order, only on resolves we launch.
        val toResolve = misses.takeWhile {
            consumeBackgroundBudget().also { allowed ->
                if (!allowed) log.d { "Skipping instant playback preparation; local debrid budget reached" }
            }
        }
        if (toResolve.isEmpty()) return
        // Bounded parallelism (D4): sequential resolves could stall for the
        // full prepare deadline per candidate, but speculative work must
        // not contend with playback on low-end hardware, so the permit
        // count drops in performance mode / during playback. Results are
        // funnelled through one consumer so onPrepared stays sequential
        // on the caller's context, as callers update UI state in it.
        val permits = preparerPermits(
            performanceMode = PlaybackWorkGate.isPerformanceMode,
            playbackActive = PlaybackWorkGate.isPlaybackActive,
        )
        coroutineScope {
            val results = Channel<Pair<StreamItem, StreamItem>>(Channel.UNLIMITED)
            val semaphore = Semaphore(permits)
            val jobs = toResolve.map { stream ->
                launch {
                    semaphore.withPermit {
                        try {
                            val result = DirectDebridPlaybackResolver.resolveToPlayableStream(
                                stream, season, episode, timeoutMs = DEBRID_PREPARE_TIMEOUT_MS,
                            )
                            if (result is DirectDebridPlayableResult.Success &&
                                result.stream.playableDirectUrl != null
                            ) {
                                results.trySend(stream to result.stream)
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            log.d(error) { "Instant playback preparation failed" }
                        }
                    }
                }
            }
            launch {
                jobs.forEach { it.join() }
                results.close()
            }
            for ((original, prepared) in results) {
                onPrepared(original, prepared)
            }
        }
    }

    internal fun prioritizeCandidates(
        streams: List<StreamItem>,
        limit: Int,
        playerSettings: PlayerSettingsUiState,
        installedAddonNames: Set<String>,
    ): List<StreamItem> {
        if (limit <= 0) return emptyList()
        val candidates = streams
            .filter { stream ->
                stream.playableDirectUrl == null &&
                    stream.isAddonDebridCandidate &&
                    (stream.isDirectDebridStream || stream.isCachedDebridTorrentStream)
            }
            .distinctBy { it.preparationKey() }
        if (candidates.isEmpty()) return emptyList()

        val prioritized = mutableListOf<StreamItem>()
        val prioritizedKeys = mutableSetOf<String>()
        fun addPrioritized(candidate: StreamItem) {
            if (prioritizedKeys.add(candidate.preparationKey())) prioritized.add(candidate)
        }
        val autoPlaySelection = StreamAutoPlaySelector.selectAutoPlayStream(
            streams = streams,
            mode = playerSettings.streamAutoPlayMode,
            regexPattern = playerSettings.streamAutoPlayRegex,
            source = playerSettings.streamAutoPlaySource,
            installedAddonNames = installedAddonNames,
            selectedAddons = playerSettings.streamAutoPlaySelectedAddons,
            selectedPlugins = playerSettings.streamAutoPlaySelectedPlugins,
        )
        if (autoPlaySelection?.let { it.isAddonDebridCandidate && (it.isDirectDebridStream || it.isCachedDebridTorrentStream) } == true) {
            candidates.firstOrNull { it.preparationKey() == autoPlaySelection.preparationKey() }
                ?.let(::addPrioritized)
        }

        if (playerSettings.streamAutoPlayMode == StreamAutoPlayMode.REGEX_MATCH) {
            val regex = runCatching {
                Regex(playerSettings.streamAutoPlayRegex.trim(), RegexOption.IGNORE_CASE)
            }.getOrNull()
            if (regex != null) {
                candidates
                    .filter { candidate ->
                        candidate.preparationKey() !in prioritizedKeys &&
                            regex.containsMatchIn(candidate.searchableText())
                    }
                    .forEach(::addPrioritized)
            }
        }

        candidates
            .filter { candidate -> candidate.preparationKey() !in prioritizedKeys }
            .forEach(::addPrioritized)

        return prioritized.take(limit)
    }

    fun replacePreparedStream(
        groups: List<AddonStreamGroup>,
        original: StreamItem,
        prepared: StreamItem,
        eligibleGroupIds: Set<String>? = null,
    ): List<AddonStreamGroup> {
        val key = original.preparationKey()
        return groups.map { group ->
            if (eligibleGroupIds != null && group.addonId !in eligibleGroupIds) return@map group
            var changed = false
            val updatedStreams = group.streams.map { stream ->
                if (stream.preparationKey() == key) {
                    changed = true
                    prepared.copy(
                        addonName = stream.addonName,
                        addonId = stream.addonId,
                        sourceName = stream.sourceName,
                    )
                } else {
                    stream
                }
            }
            if (changed) group.copy(streams = updatedStreams) else group
        }
    }

    /**
     * Batch form of [replacePreparedStream]: one pass over groups/streams
     * for every prepared item, instead of remapping the whole UI state per
     * item (D11). Later entries win on a duplicate key.
     */
    fun replacePreparedStreams(
        groups: List<AddonStreamGroup>,
        preparedByOriginal: List<Pair<StreamItem, StreamItem>>,
        eligibleGroupIds: Set<String>? = null,
    ): List<AddonStreamGroup> {
        if (preparedByOriginal.isEmpty()) return groups
        val preparedByKey = preparedByOriginal.associate { (original, prepared) ->
            original.preparationKey() to prepared
        }
        return groups.map { group ->
            if (eligibleGroupIds != null && group.addonId !in eligibleGroupIds) return@map group
            var changed = false
            val updatedStreams = group.streams.map { stream ->
                val prepared = preparedByKey[stream.preparationKey()]
                if (prepared != null) {
                    changed = true
                    prepared.copy(
                        addonName = stream.addonName,
                        addonId = stream.addonId,
                        sourceName = stream.sourceName,
                    )
                } else {
                    stream
                }
            }
            if (changed) group.copy(streams = updatedStreams) else group
        }
    }

    /** Profile switch/wipe: the next profile starts with a fresh budget. */
    fun clearBudget() {
        synchronized(budgetGuard) {
            minuteStarts.clear()
            hourStarts.clear()
        }
    }

    private fun consumeBackgroundBudget(): Boolean {
        val now = epochMs()
        return synchronized(budgetGuard) {
            minuteStarts.removeOlderThan(now - BACKGROUND_PREPARES_PER_MINUTE_WINDOW_MS)
            hourStarts.removeOlderThan(now - BACKGROUND_PREPARES_PER_HOUR_WINDOW_MS)
            if (
                minuteStarts.size >= MAX_BACKGROUND_PREPARES_PER_MINUTE ||
                hourStarts.size >= MAX_BACKGROUND_PREPARES_PER_HOUR
            ) {
                false
            } else {
                minuteStarts.addLast(now)
                hourStarts.addLast(now)
                true
            }
        }
    }
}

/**
 * Concurrent speculative resolves: 3 while browsing, 2 in performance mode
 * or while a title plays, so background preparation never contends with
 * plain-1080p playback on low-end hardware (D4).
 */
internal fun preparerPermits(performanceMode: Boolean, playbackActive: Boolean): Int =
    if (performanceMode || playbackActive) 2 else 3

private const val MAX_BACKGROUND_PREPARES_PER_MINUTE = 6
private const val MAX_BACKGROUND_PREPARES_PER_HOUR = 30
private const val BACKGROUND_PREPARES_PER_MINUTE_WINDOW_MS = 60L * 1000L
private const val BACKGROUND_PREPARES_PER_HOUR_WINDOW_MS = 60L * 60L * 1000L

private fun ArrayDeque<Long>.removeOlderThan(cutoffMs: Long) {
    while (firstOrNull()?.let { it < cutoffMs } == true) {
        removeFirst()
    }
}

private fun StreamItem.preparationKey(): String {
    val resolve = clientResolve
    if (resolve != null) {
        return listOf(
            resolve.service.orEmpty().lowercase(),
            resolve.infoHash.orEmpty().lowercase(),
            resolve.fileIdx?.toString().orEmpty(),
            resolve.filename.orEmpty().lowercase(),
            resolve.torrentName.orEmpty().lowercase(),
            resolve.magnetUri.orEmpty().lowercase(),
        ).joinToString("|")
    }

    return listOf(
        addonId.lowercase(),
        infoHash.orEmpty().lowercase(),
        fileIdx?.toString().orEmpty(),
        behaviorHints.filename.orEmpty().lowercase(),
        playableDirectUrl.orEmpty().lowercase(),
        name.orEmpty().lowercase(),
        title.orEmpty().lowercase(),
    ).joinToString("|")
}

private fun StreamItem.searchableText(): String =
    buildString {
        append(addonName).append(' ')
        append(name.orEmpty()).append(' ')
        append(title.orEmpty()).append(' ')
        append(description.orEmpty()).append(' ')
        append(playableDirectUrl.orEmpty())
    }
