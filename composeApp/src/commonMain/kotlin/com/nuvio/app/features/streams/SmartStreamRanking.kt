package com.nuvio.app.features.streams

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlin.math.log2
import kotlin.math.min

internal data class SmartRankedStream(
    val stream: StreamItem,
    val info: SmartStreamInfo,
    val score: Double,
    val index: Int,
)

internal data class SmartAutoPlayRanking(
    val ranked: List<SmartRankedStream>,
    val goodEnough: Boolean,
)

internal sealed interface SmartReason {
    data object Instant : SmartReason
    data object NotInstant : SmartReason
    data class SharpestForScreen(val resolution: String, val lines: Int) : SmartReason
    data class SharpestWithinLimit(val resolution: String) : SmartReason
    data class DecodedByChip(val codec: String) : SmartReason
    data object H264Smooth : SmartReason
    data class HdrShown(val format: String) : SmartReason
    data class EnoughMemory(val memory: String) : SmartReason
    data object KeptTo1080 : SmartReason
    data class PreferredLanguage(val code: String) : SmartReason
    data class SensibleSize(val size: String) : SmartReason
}

internal data class SmartPick(
    val stream: StreamItem,
    val info: SmartStreamInfo,
    val reasons: List<SmartReason>,
)

internal data class SmartStreamsResult(
    val listState: StreamsUiState,
    val sortedStreams: List<StreamItem>?,
    val best: SmartPick?,
    val shownCount: Int,
    val totalCount: Int,
    val emptyBecauseOfFilters: Boolean,
)

internal data class SmartTarget(
    val lines: Int,
    val explicitLimit: Int?,
    val sweetLowMbps: Double,
    val sweetHighMbps: Double,
    val languages: List<String> = emptyList(),
)

internal object SmartStreamRanking {
    private const val BINGE_GROUP_BONUS = 25.0
    private const val HEAVY_4K_MBPS = 40.0

    /** A downloaded copy needs no network and no waiting: it always leads. */
    private const val LOCAL_DOWNLOAD_BONUS = 1_000.0

    val dispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)

    fun runtimeSeconds(isEpisode: Boolean): Int = if (isEpisode) 45 * 60 else 120 * 60

    internal fun target(device: SmartDeviceProfile, settings: SmartStreamSettings): SmartTarget {
        // Desktop: AUTO follows the monitor, capped at 1080p in performance
        // mode (Surface Go 2) or on limited-memory machines. An explicit
        // 1080p/4K limit is the user's override and is honoured as-is.
        val lines = when (settings.resolutionLimit) {
            SmartResolutionLimit.AUTO -> {
                val capable = if (device.performanceMode || device.memoryTier != SmartMemoryTier.AMPLE) {
                    1080
                } else {
                    device.maxComfortableLines
                }
                min(device.videoLines, capable)
            }
            SmartResolutionLimit.P1080 -> 1080
            SmartResolutionLimit.P4K -> 2160
        }
        val explicitLimit = if (settings.resolutionLimit == SmartResolutionLimit.P1080) 1080 else null
        var low: Double
        var high: Double
        when {
            lines <= 800 -> { low = 1.5; high = 5.0 }
            lines <= 1300 -> { low = 4.0; high = 12.0 }
            lines <= 1700 -> { low = 6.0; high = 25.0 }
            else -> { low = 12.0; high = 40.0 }
        }
        return SmartTarget(
            lines = lines,
            explicitLimit = explicitLimit,
            sweetLowMbps = low,
            sweetHighMbps = high,
            languages = runCatching { SmartLanguageReader.preferredLanguages() }.getOrDefault(emptyList()),
        )
    }

    internal fun score(
        info: SmartStreamInfo,
        device: SmartDeviceProfile,
        target: SmartTarget,
        runtimeSeconds: Int,
    ): Double {
        var score = 0.0

        score += when (info.instant) {
            SmartInstant.YES -> 40.0
            SmartInstant.UNKNOWN -> 15.0
            SmartInstant.NO -> 0.0
        }

        val lines = info.resolution?.lines
        score += if (lines == null) {
            15.0
        } else {
            30.0 * min(lines, target.lines).toDouble() / target.lines
        }
        if (target.explicitLimit != null && lines != null && lines > target.explicitLimit) score -= 25.0
        if (lines != null && lines > device.maxComfortableLines && lines > target.lines) score -= 60.0

        val mbps = info.sizeBytes?.let { it * 8.0 / runtimeSeconds / 1_000_000.0 }
        score += when {
            mbps == null -> 4.0
            mbps < target.sweetLowMbps -> 10.0 * mbps / target.sweetLowMbps
            mbps <= target.sweetHighMbps -> 10.0
            else -> {
                10.0 - min(40.0, 10.0 * log2(mbps / target.sweetHighMbps))
            }
        }

        score += when (info.codec) {
            SmartCodec.AV1 -> when {
                device.screen.av1Hardware -> 6.0
                lines != null && lines >= 2160 -> -50.0
                else -> -30.0
            }
            SmartCodec.HEVC -> if (device.screen.hevcHardware) 6.0 else -30.0
            SmartCodec.H264 -> 4.0
            SmartCodec.OTHER -> -5.0
            null -> 0.0
        }

        if (info.hdr != null) {
            when {
                info.hdr in device.screen.hdrFormats -> score += 10.0 + 4.0 * info.hdr.rank
                // Desktop reports SDR (no HDR/DV claim): Dolby Vision falls back
                // to a software/tone-mapped path, so prefer the SDR/HDR10 copy.
                info.hdr == SmartHdr.DOLBY_VISION -> score -= if (device.performanceMode) 25.0 else 18.0
                device.screen.hdr -> score += 4.0
                else -> score -= 6.0
            }
        }

        if (device.memoryTier != SmartMemoryTier.AMPLE && lines != null && lines >= 2160) {
            val heavy = info.source == SmartSource.REMUX || (mbps != null && mbps > HEAVY_4K_MBPS)
            if (heavy) score -= 20.0
        }

        score += when (info.source) {
            SmartSource.REMUX, SmartSource.BLURAY, SmartSource.WEBDL -> 6.0
            SmartSource.WEBRIP -> 3.0
            SmartSource.HDTV -> 1.0
            null -> 2.0
        }
        score += when {
            SmartAudio.ATMOS in info.audio || SmartAudio.DOLBY_DIGITAL in info.audio -> 3.0
            info.audio.isNotEmpty() -> 1.0
            else -> 0.0
        }

        score += languageScore(info.languages, target.languages)

        if (info.isLowQuality) score -= 100.0
        return score
    }

    internal fun matches(info: SmartStreamInfo, filters: SmartStreamFilters): Boolean {
        if (filters.hideLowQuality && info.isLowQuality) return false
        if (filters.instantOnly && info.instant != SmartInstant.YES) return false
        if (filters.resolutions.isNotEmpty() && info.resolution !in filters.resolutions) return false
        if (filters.hdr.isNotEmpty()) {
            val kind = when (info.hdr) {
                SmartHdr.DOLBY_VISION -> SmartHdrFilter.DOLBY_VISION
                SmartHdr.HDR10, SmartHdr.HDR10_PLUS -> SmartHdrFilter.HDR10
                null -> SmartHdrFilter.SDR
            }
            if (kind !in filters.hdr) return false
        }
        if (filters.codecs.isNotEmpty() && info.codec !in filters.codecs) return false
        if (filters.audio.isNotEmpty() && filters.audio.none { it in info.audio }) return false
        if (filters.sources.isNotEmpty() && info.source !in filters.sources) return false
        val maxGb = filters.maxSizeGb
        if (maxGb != null) {
            val size = info.sizeBytes ?: return false
            if (size > maxGb * 1_000_000_000L) return false
        }
        return true
    }

    private fun sorted(ranked: List<SmartRankedStream>, mode: SmartSortMode): List<SmartRankedStream> = when (mode) {
        SmartSortMode.BEST_MATCH, SmartSortMode.ADDON_ORDER ->
            ranked.sortedWith(compareByDescending<SmartRankedStream> { it.score }.thenBy { it.index })
        SmartSortMode.HIGHEST_QUALITY -> ranked.sortedWith(
            compareByDescending<SmartRankedStream> { it.info.resolution?.lines ?: 0 }
                .thenByDescending { it.info.hdr?.rank ?: 0 }
                .thenByDescending { it.info.source?.rank ?: 0 }
                .thenByDescending { it.info.sizeBytes ?: 0L }
                .thenBy { it.index },
        )
        SmartSortMode.SMALLEST_FILE -> ranked.sortedWith(
            compareBy<SmartRankedStream> { it.info.sizeBytes ?: Long.MAX_VALUE }
                .thenByDescending { it.score }
                .thenBy { it.index },
        )
        SmartSortMode.LARGEST_FILE -> ranked.sortedWith(
            compareByDescending<SmartRankedStream> { it.info.sizeBytes ?: -1L }
                .thenByDescending { it.score }
                .thenBy { it.index },
        )
    }

    internal fun languageScore(languages: SmartStreamLanguages, preferred: List<String>): Double {
        val primary = preferred.firstOrNull() ?: return 0.0
        val secondary = preferred.drop(1).toSet()
        val codes = if (primary == "en" && languages.codes.isEmpty() && !languages.multiAudio) setOf("en") else languages.codes
        return when {
            primary in codes -> 30.0
            codes.any { it in secondary } -> 20.0
            languages.multiAudio && codes.isEmpty() -> 8.0
            codes.isNotEmpty() -> -25.0
            else -> 0.0
        }
    }

    private fun preferredMatch(languages: SmartStreamLanguages, preferred: List<String>): String? =
        preferred.firstOrNull { it in languages.codes }

    private fun reasons(info: SmartStreamInfo, device: SmartDeviceProfile, target: SmartTarget): List<SmartReason> = buildList {
        preferredMatch(info.languages, target.languages)?.let { add(SmartReason.PreferredLanguage(it)) }
        when (info.instant) {
            SmartInstant.YES -> add(SmartReason.Instant)
            SmartInstant.NO -> add(SmartReason.NotInstant)
            SmartInstant.UNKNOWN -> Unit
        }
        info.resolution?.let { resolution ->
            if (resolution.lines > target.lines) {
                add(SmartReason.SharpestForScreen(resolution.label, device.videoLines))
            } else {
                add(SmartReason.SharpestWithinLimit(resolution.label))
            }
        }
        when (info.codec) {
            SmartCodec.HEVC -> if (device.screen.hevcHardware) add(SmartReason.DecodedByChip("HEVC"))
            SmartCodec.H264 -> add(SmartReason.H264Smooth)
            SmartCodec.AV1 -> if (device.screen.av1Hardware) add(SmartReason.DecodedByChip("AV1"))
            else -> Unit
        }
        if (info.hdr != null && info.hdr in device.screen.hdrFormats) add(SmartReason.HdrShown(info.hdr.label))
        if (info.resolution != null && info.resolution.lines >= 2160 && device.memoryTier == SmartMemoryTier.AMPLE) {
            add(SmartReason.EnoughMemory(device.memoryLabel))
        }
        if (device.maxComfortableLines < 2160 || device.memoryTier != SmartMemoryTier.AMPLE) {
            if (info.resolution != null && info.resolution.lines <= 1080) add(SmartReason.KeptTo1080)
        }
        info.sizeBytes?.let { size ->
            add(SmartReason.SensibleSize(formatSmartSize(size)))
        }
    }

    /**
     * Pin rank per source key (lower = pinned earlier), or empty when nothing
     * is pinned. Pinned sources always lead the smart list / auto-play order
     * (after downloaded copies), in pin order, keeping the smart order inside
     * each pinned source and among unpinned streams.
     */
    private fun pinnedRankBySourceKey(pinnedSourceIds: List<String>): Map<String, Int> {
        if (pinnedSourceIds.isEmpty()) return emptyMap()
        val ranks = HashMap<String, Int>(pinnedSourceIds.size)
        pinnedSourceIds.forEachIndexed { index, key ->
            if (key !in ranks) ranks[key] = index
        }
        return ranks
    }

    private fun pinRankOf(stream: StreamItem, pinnedRanks: Map<String, Int>): Int {
        if (pinnedRanks.isEmpty()) return Int.MAX_VALUE
        // Mirrors splitPinnedSources: debrid groups / direct-debrid streams
        // are never pinnable, so a stale pin must not lift them.
        if (stream.addonId.startsWith("debrid:")) return Int.MAX_VALUE
        if (stream.isAddonDebridCandidate && stream.isDirectDebridStream) return Int.MAX_VALUE
        return pinnedRanks[PinnedStreamSourcesRepository.sourceKeyFor(stream)] ?: Int.MAX_VALUE
    }

    /** Downloaded first, then pinned (pin order), then the rest; stable. */
    private fun <T> List<T>.pinnedFirst(
        pinnedRanks: Map<String, Int>,
        streamOf: (T) -> StreamItem,
    ): List<T> {
        val (downloaded, rest) = partition { streamOf(it).isLocalDownload }
        if (pinnedRanks.isEmpty()) return downloaded + rest
        return downloaded + rest.sortedWith(compareBy { pinRankOf(streamOf(it), pinnedRanks) })
    }

    fun rankForAutoPlay(
        streams: List<StreamItem>,
        settings: SmartStreamSettings,
        device: SmartDeviceProfile,
        debridEnabled: Boolean,
        isEpisode: Boolean,
        preferredBingeGroup: String? = null,
        pinnedSourceIds: List<String> = emptyList(),
    ): SmartAutoPlayRanking {
        val bingeGroup = preferredBingeGroup?.trim()?.takeIf { it.isNotEmpty() }
        val runtime = runtimeSeconds(isEpisode)
        val target = target(device, settings)
        val pinnedRanks = pinnedRankBySourceKey(pinnedSourceIds)
        val ranked = streams
            .filter { it.isSelectableForPlayback(debridEnabled) }
            .mapIndexed { index, stream ->
                val info = SmartStreamQuality.cached(stream)
                val bingeBonus = if (bingeGroup != null && stream.behaviorHints.bingeGroup == bingeGroup) BINGE_GROUP_BONUS else 0.0
                val localBonus = if (stream.isLocalDownload) LOCAL_DOWNLOAD_BONUS else 0.0
                SmartRankedStream(stream, info, score(info, device, target, runtime) + bingeBonus + localBonus, index)
            }
            .filter { matches(it.info, settings.filters.copy(hideLowQuality = true)) }
            .sortedWith(compareByDescending<SmartRankedStream> { it.score }.thenBy { it.index })
            .let { all -> all.filter { it.info.instant != SmartInstant.NO }.ifEmpty { all } }
            .pinnedFirst(pinnedRanks) { it.stream }
        val best = ranked.firstOrNull()
        val goodEnough = best != null &&
            best.info.instant == SmartInstant.YES &&
            (best.info.resolution?.lines ?: 0) >= minOf(target.lines, device.maxComfortableLines)
        return SmartAutoPlayRanking(ranked = ranked, goodEnough = goodEnough)
    }

    fun compute(
        listState: StreamsUiState,
        // Kept for call-site compatibility; "Play best" now respects the
        // active provider/search/smart filters, so it is computed from
        // listState (already search-filtered, selectedFilter applied via
        // filteredGroups) instead of every loaded source.
        @Suppress("UNUSED_PARAMETER") allState: StreamsUiState,
        settings: SmartStreamSettings,
        device: SmartDeviceProfile,
        debridEnabled: Boolean,
        isEpisode: Boolean,
        pinnedSourceIds: List<String> = emptyList(),
    ): SmartStreamsResult {
        val runtime = runtimeSeconds(isEpisode)
        val target = target(device, settings)
        val pinnedRanks = pinnedRankBySourceKey(pinnedSourceIds)
        fun infoOf(stream: StreamItem): SmartStreamInfo = SmartStreamQuality.cached(stream)

        val filters = settings.filters
        // Single pass (streams-perf C3): info + score are computed once per
        // stream and shared by the filtered groups, the "Play best" pick and
        // the sorted list, instead of 2-3 scoring passes plus a full sort
        // just to find the best.
        val selectedFilter = listState.selectedFilter
        val filteredGroups = ArrayList<AddonStreamGroup>(listState.groups.size)
        val ranked = ArrayList<SmartRankedStream>()
        var total = 0
        var shown = 0
        var index = 0
        for (group in listState.groups) {
            val visibleGroup = selectedFilter == null || group.addonId == selectedFilter
            if (visibleGroup) total += group.streams.size
            val kept = ArrayList<StreamItem>(group.streams.size)
            for (stream in group.streams) {
                val info = infoOf(stream)
                if (!matches(info, filters)) continue
                kept += stream
                if (visibleGroup) {
                    shown += 1
                    ranked += SmartRankedStream(
                        stream = stream,
                        info = info,
                        score = score(info, device, target, runtime),
                        index = index,
                    )
                }
                index += 1
            }
            filteredGroups += if (kept.size == group.streams.size) group else group.copy(streams = kept)
        }
        val filteredState = listState.copy(groups = filteredGroups)

        // "Play best" must never play a stream the user has filtered out:
        // candidates are the visible (provider + search + smart-filtered)
        // streams only. Pinned sources lead, then score; ties go to the
        // earliest stream, matching rankForAutoPlay.
        val candidates = ranked.filter { it.stream.isSelectableForPlayback(debridEnabled) }
        val decent = candidates.filterNot { it.info.isLowQuality }.ifEmpty { candidates }
        // Mirror rankForAutoPlay: external/YouTube (instant == NO) must not
        // win Play best on score alone while an instant alternative exists.
        // An explicit user pin is exempt: pinning is a deliberate choice.
        val instantDecent = decent.filter {
            it.info.instant != SmartInstant.NO || it.stream.isLocalDownload ||
                pinRankOf(it.stream, pinnedRanks) != Int.MAX_VALUE
        }.ifEmpty { decent }
        val top = instantDecent.minWithOrNull(
            compareBy<SmartRankedStream> { if (it.stream.isLocalDownload) 0 else 1 }
                .thenBy { pinRankOf(it.stream, pinnedRanks) }
                .thenByDescending {
                    it.score + if (it.stream.isLocalDownload) LOCAL_DOWNLOAD_BONUS else 0.0
                }
                .thenBy { it.index },
        )
        val best = top?.let { SmartPick(it.stream, it.info, reasons(it.info, device, target)) }

        val sortedStreams = if (settings.sortMode == SmartSortMode.ADDON_ORDER) {
            null
        } else {
            // Downloaded copies group first whatever the sort mode, then
            // pinned sources in pin order; the rest keep the smart order.
            // (Addon-order mode keeps pin-splitting, which already lifts both.)
            sorted(ranked, settings.sortMode).map { it.stream }
                .pinnedFirst(pinnedRanks) { it }
        }

        return SmartStreamsResult(
            listState = filteredState,
            sortedStreams = sortedStreams,
            best = best,
            shownCount = shown,
            totalCount = total,
            emptyBecauseOfFilters = total > 0 && shown == 0,
        )
    }
}
