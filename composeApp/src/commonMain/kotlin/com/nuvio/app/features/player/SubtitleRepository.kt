package com.nuvio.app.features.player

import com.nuvio.app.core.concurrent.PlaybackWorkGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.atomicfu.atomic
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_player_no_subtitles_found
import org.jetbrains.compose.resources.getString

object SubtitleRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _addonSubtitles = MutableStateFlow<List<AddonSubtitle>>(emptyList())
    val addonSubtitles: StateFlow<List<AddonSubtitle>> = _addonSubtitles.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _loadingProgress = MutableStateFlow<SubtitleLoadingProgress?>(null)
    internal val loadingProgress: StateFlow<SubtitleLoadingProgress?> = _loadingProgress.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private var activeFetchJob: Job? = null

    /**
     * Fetch generation: cancel-and-replace alone is not enough, because a
     * cancelled job blocked in a non-cancellable call can still resume and
     * write state (or fire onExtrasUpdated into the new item) after a newer
     * fetch started. Every state write/callback checks its generation.
     */
    private val fetchGeneration = atomic(0L)

    fun fetchAddonSubtitles(
        type: String,
        videoId: String,
        extras: SubtitleRequestExtras? = null,
    ) {
        val generation = fetchGeneration.incrementAndGet()
        activeFetchJob?.cancel()
        _loadingProgress.value = null
        activeFetchJob = scope.launch {
            executeSubtitleFetch(type, videoId, extras, generation)
        }
    }

    /**
     * Like [fetchAddonSubtitles], but also computes the OpenSubtitles video
     * hash when the stream extras do not already contain one.
     *
     * The hash must not gate subtitle results: addons are queried immediately
     * with the filename/size extras already known, the hash is computed
     * concurrently under a short total budget, and only if it lands are the
     * addons re-queried with the enriched extras. [isLoading] stays true
     * across both passes so auto-selection does not settle on the unenriched
     * list and then churn when the enriched list replaces it.
     */
    fun fetchAddonSubtitlesWithHashComputation(
        type: String,
        videoId: String,
        extras: SubtitleRequestExtras?,
        sourceUrl: String,
        sourceHeaders: Map<String, String>,
        onExtrasUpdated: (SubtitleRequestExtras) -> Unit,
    ) {
        val generation = fetchGeneration.incrementAndGet()
        activeFetchJob?.cancel()
        _loadingProgress.value = null
        activeFetchJob = scope.launch {
            _isLoading.value = true
            _error.value = null
            _addonSubtitles.value = emptyList()

            // No compatible subtitle addon: hashing (for P2P, a tail range
            // read that forces torrent pieces) would be pure waste.
            if (addonSubtitleRequests(type, videoId, extras).isEmpty()) {
                if (generation == fetchGeneration.value) _isLoading.value = false
                return@launch
            }

            // C12: in performance mode a loopback source is the local
            // torrent engine (or a local server): the hash's tail range
            // read forces EOF torrent pieces beside the buffering window.
            // Filename/size extras still query every addon in one pass.
            if (!shouldComputeSubtitleVideoHash(
                    performanceMode = PlaybackWorkGate.isPerformanceMode,
                    sourceUrl = sourceUrl,
                )
            ) {
                executeSubtitleLoad(type, videoId, extras, generation)
                return@launch
            }

            val hashDeferred = async {
                try {
                    withTimeoutOrNull(VIDEO_HASH_BUDGET_MS) {
                        computeVideoHash(sourceUrl, sourceHeaders)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }

            val firstPass = executeSubtitleLoad(type, videoId, extras, generation, isFinalPass = false)

            val hashResult = hashDeferred.await()
            if (generation != fetchGeneration.value) return@launch
            if (hashResult == null) {
                finishSubtitleLoad(generation)
                return@launch
            }
            val (hash, fileSize) = hashResult
            val enrichedExtras = (extras ?: SubtitleRequestExtras()).copy(
                videoHash = hash,
                videoSize = extras?.videoSize ?: fileSize,
            )
            if (enrichedExtras == extras) {
                finishSubtitleLoad(generation)
                return@launch
            }
            if (generation != fetchGeneration.value) return@launch
            onExtrasUpdated(enrichedExtras)
            if (PlaybackWorkGate.isPerformanceMode) {
                // C12: do not repeat the whole fan-out in performance mode.
                // Only addons that returned nothing get the enriched
                // re-query; results already in hand stay as the base.
                val answeredAddonNames = firstPass.mapTo(mutableSetOf()) { it.addonName }
                val retryRequests = addonSubtitleRequests(type, videoId, enrichedExtras)
                    .filter { it.addonName !in answeredAddonNames }
                if (retryRequests.isEmpty()) {
                    finishSubtitleLoad(generation)
                    return@launch
                }
                executeSubtitleLoad(
                    type,
                    videoId,
                    enrichedExtras,
                    generation,
                    isFinalPass = true,
                    preserveExistingOnEmpty = true,
                    requestsOverride = retryRequests,
                    baseSubtitles = firstPass,
                )
            } else {
                // Keep the unenriched results visible until enriched ones
                // arrive, and keep them if the enriched pass is empty.
                executeSubtitleLoad(
                    type,
                    videoId,
                    enrichedExtras,
                    generation,
                    isFinalPass = true,
                    preserveExistingOnEmpty = true,
                )
            }
        }
    }

    fun clear() {
        fetchGeneration.incrementAndGet()
        activeFetchJob?.cancel()
        _loadingProgress.value = null
        _addonSubtitles.value = emptyList()
        _isLoading.value = false
        _error.value = null
    }

    private suspend fun executeSubtitleFetch(
        type: String,
        videoId: String,
        extras: SubtitleRequestExtras?,
        generation: Long,
    ) {
        if (generation != fetchGeneration.value) return
        _isLoading.value = true
        _error.value = null
        _addonSubtitles.value = emptyList()
        executeSubtitleLoad(type, videoId, extras, generation)
    }

    private suspend fun executeSubtitleLoad(
        type: String,
        videoId: String,
        extras: SubtitleRequestExtras?,
        generation: Long,
        isFinalPass: Boolean = true,
        preserveExistingOnEmpty: Boolean = false,
        requestsOverride: List<SubtitleAddonRequest>? = null,
        baseSubtitles: List<AddonSubtitle> = emptyList(),
    ): List<AddonSubtitle> {
        val requests = requestsOverride ?: addonSubtitleRequests(type, videoId, extras)
        if (requests.isEmpty()) {
            if (isFinalPass) finishSubtitleLoad(generation)
            return baseSubtitles
        }
        if (generation != fetchGeneration.value) return baseSubtitles

        _loadingProgress.value = SubtitleLoadingProgress(total = requests.size)
        val addonOrder = requests.map { it.addonName }.distinct().withIndex().associate { (index, name) -> name to index }
        // Accumulate locally instead of appending to the published list: on
        // an enriched re-fetch the previous pass's results stay visible
        // until the first enriched result replaces them.
        val accumulated = baseSubtitles.toMutableList()
        val accumulatedMutex = Mutex()
        val ordered = loadAddonSubtitles(requests) { request, subtitles ->
            // Per-addon callbacks run concurrently; serialise accumulation.
            accumulatedMutex.withLock {
                accumulated += subtitles
                if (generation != fetchGeneration.value) return@withLock
                if (accumulated.isNotEmpty() || !preserveExistingOnEmpty) {
                    _addonSubtitles.value =
                        accumulated.sortedBy { addonOrder[it.addonName] ?: Int.MAX_VALUE }
                }
            }
            if (generation != fetchGeneration.value) return@loadAddonSubtitles
            _loadingProgress.update { progress ->
                progress?.copy(completed = progress.completed + 1, addonName = request.addonName)
            }
        }

        val merged = (baseSubtitles + ordered).distinctBy { it.url to it.language }
        currentCoroutineContext().ensureActive()
        if (generation != fetchGeneration.value) return merged
        if (merged.isNotEmpty() || !preserveExistingOnEmpty) {
            _addonSubtitles.value = merged
        }
        if (isFinalPass) finishSubtitleLoad(generation)
        return merged
    }

    private suspend fun finishSubtitleLoad(generation: Long) {
        if (generation != fetchGeneration.value) return
        if (_addonSubtitles.value.isEmpty()) {
            _error.value = getString(Res.string.compose_player_no_subtitles_found)
        }
        _isLoading.value = false
    }

    /** Total budget for hash computation; it runs beside the first fetch. */
    private const val VIDEO_HASH_BUDGET_MS = 3_000L
}

internal data class SubtitleLoadingProgress(
    val total: Int,
    val completed: Int = 0,
    val addonName: String? = null,
)

/**
 * Whether the OpenSubtitles hash is worth computing (C12). In performance
 * mode a loopback source — the local torrent engine above all — is
 * skipped: its tail range read forces EOF pieces into the buffering
 * window, and filename/size extras already query every addon.
 */
internal fun shouldComputeSubtitleVideoHash(
    performanceMode: Boolean,
    sourceUrl: String,
): Boolean = !(performanceMode && isLoopbackSourceUrl(sourceUrl))

internal fun isLoopbackSourceUrl(url: String): Boolean {
    val authority = url.substringAfter("://", missingDelimiterValue = "")
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
        .substringAfterLast('@')
    if (authority.isBlank()) return false
    val host = if (authority.startsWith("[")) {
        authority.substringAfter('[').substringBefore(']')
    } else {
        authority.substringBefore(':')
    }.lowercase()
    if (host == "localhost" || host.endsWith(".localhost") ||
        host == "::1" || host == "0.0.0.0"
    ) {
        return true
    }
    // 127.0.0.0/8 only as a real IPv4 literal: a bare "127." prefix also
    // matched remote hostnames like 127.0.0.1.example.test.
    val octets = host.split('.')
    return octets.size == 4 && octets[0] == "127" && octets.all { octet ->
        octet.isNotEmpty() && octet.all { it.isDigit() } &&
            (octet.toIntOrNull() ?: return@all false) in 0..255
    }
}
