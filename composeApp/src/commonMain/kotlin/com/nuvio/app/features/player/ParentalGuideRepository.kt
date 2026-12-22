package com.nuvio.app.features.player

import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.httpRequestRaw
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val PARENTAL_GUIDE_BASE_URL = "https://api.tiffara.com"
private val imdbIdPattern = Regex("tt\\d+")

data class ParentalGuideResult(
    val nudity: String? = null,
    val violence: String? = null,
    val profanity: String? = null,
    val alcohol: String? = null,
    val frightening: String? = null,
)

data class ParentalWarning(
    val label: String,
    val severity: String,
)

internal data class ParentalGuideLabels(
    val nudity: String,
    val violence: String,
    val profanity: String,
    val alcohol: String,
    val frightening: String,
    val severe: String,
    val moderate: String,
    val mild: String,
)

internal object ParentalGuideRepository {
    private val log = Logger.withTag("ParentalGuide")
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cacheMutex = Mutex()
    // Insertion-ordered; hits are re-inserted so eviction drops the
    // least-recently-used entry. Bounded so a long session cannot grow
    // the map without limit.
    private val cache = mutableMapOf<String, CachedParentalGuide>()
    private val inFlight = mutableMapOf<String, Deferred<ParentalGuideResult?>>()

    private data class CachedParentalGuide(
        val result: ParentalGuideResult?,
        val expiresAtMs: Long,
    )

    suspend fun getParentalGuide(imdbId: String): ParentalGuideResult? {
        val normalizedImdbId = extractParentalGuideImdbId(imdbId) ?: return null
        val nowMs = Clock.System.now().toEpochMilliseconds()

        val deferred = cacheMutex.withLock {
            val cached = cache[normalizedImdbId]
            if (cached != null && cached.expiresAtMs > nowMs) {
                // Refresh recency for LRU eviction.
                cache.remove(normalizedImdbId)
                cache[normalizedImdbId] = cached
                return cached.result
            }
            if (cached != null) cache.remove(normalizedImdbId)
            // Dedupe concurrent lookups for the same title (episode change
            // + retry used to fetch twice).
            inFlight[normalizedImdbId] ?: scope.async {
                fetchAndCache(normalizedImdbId)
            }.also { inFlight[normalizedImdbId] = it }
        }
        return deferred.await()
    }

    /** Drops cached guides (viewing-history adjacent) on sign-out. */
    fun clear() {
        scope.async { cacheMutex.withLock { cache.clear() } }
    }

    private suspend fun fetchAndCache(normalizedImdbId: String): ParentalGuideResult? {
        try {
            val result = runCatching {
                val response = httpRequestRaw(
                    method = "GET",
                    url = "$PARENTAL_GUIDE_BASE_URL/titles/$normalizedImdbId/parentsGuide",
                    headers = mapOf("Accept" to "application/json"),
                    body = "",
                )
                if (response.status !in 200..299 || response.body.isBlank()) {
                    return@runCatching null
                }
                val body = json.decodeFromString<ImdbApiParentsGuideResponse>(response.body)
                val categories = body.parentsGuide
                if (categories.isEmpty()) null else mapParentalGuideCategoriesToResult(categories)
            }.onFailure { error ->
                log.w(error) { "Failed to fetch parental guide for $normalizedImdbId" }
            }.getOrNull()

            cacheMutex.withLock {
                cache[normalizedImdbId] = CachedParentalGuide(
                    result = result,
                    expiresAtMs = Clock.System.now().toEpochMilliseconds() +
                        parentalGuideCacheTtlMs(result),
                )
                while (cache.size > PARENTAL_GUIDE_CACHE_MAX_ENTRIES) {
                    cache.remove(cache.keys.first())
                }
            }
            return result
        } finally {
            cacheMutex.withLock { inFlight.remove(normalizedImdbId) }
        }
    }
}

internal const val PARENTAL_GUIDE_CACHE_MAX_ENTRIES = 256

/**
 * Hits are stable, so they live for a day. Misses (outage, 404, not yet
 * rated) only for an hour, so a transient failure or a new release is
 * retried instead of being negative-cached for the process lifetime.
 */
internal fun parentalGuideCacheTtlMs(result: ParentalGuideResult?): Long =
    if (result == null) 60L * 60L * 1_000L else 24L * 60L * 60L * 1_000L

internal fun mapParentalGuideCategoriesToResult(
    categories: List<ImdbApiParentsGuideCategory>,
): ParentalGuideResult {
    val categoryMap = categories.associateBy { it.category.uppercase() }

    return ParentalGuideResult(
        nudity = resolveParentalGuideSeverity(categoryMap["SEXUAL_CONTENT"]),
        violence = resolveParentalGuideSeverity(categoryMap["VIOLENCE"]),
        profanity = resolveParentalGuideSeverity(categoryMap["PROFANITY"]),
        alcohol = resolveParentalGuideSeverity(categoryMap["ALCOHOL_DRUGS"]),
        frightening = resolveParentalGuideSeverity(categoryMap["FRIGHTENING_INTENSE_SCENES"]),
    )
}

internal fun resolveParentalGuideSeverity(category: ImdbApiParentsGuideCategory?): String? {
    val breakdowns = category?.severityBreakdowns ?: return null
    val dominant = breakdowns
        .filter { it.severityLevel.lowercase() != "none" }
        .maxByOrNull { it.voteCount }
    val noneVotes = breakdowns
        .firstOrNull { it.severityLevel.lowercase() == "none" }
        ?.voteCount ?: 0

    if (dominant == null || dominant.voteCount <= noneVotes) return null
    return dominant.severityLevel.lowercase()
}

internal fun buildParentalWarnings(
    guide: ParentalGuideResult,
    labels: ParentalGuideLabels,
): List<ParentalWarning> {
    val severityOrder = mapOf(
        "severe" to 0,
        "moderate" to 1,
        "mild" to 2,
    )

    return listOfNotNull(
        guide.nudity?.let { "nudity" to it },
        guide.violence?.let { "violence" to it },
        guide.profanity?.let { "profanity" to it },
        guide.alcohol?.let { "alcohol" to it },
        guide.frightening?.let { "frightening" to it },
    )
        .sortedBy { severityOrder[it.second.lowercase()] ?: 3 }
        .map { (category, severity) ->
            ParentalWarning(
                label = when (category) {
                    "nudity" -> labels.nudity
                    "violence" -> labels.violence
                    "profanity" -> labels.profanity
                    "alcohol" -> labels.alcohol
                    "frightening" -> labels.frightening
                    else -> category
                },
                severity = when (severity.lowercase()) {
                    "severe" -> labels.severe
                    "moderate" -> labels.moderate
                    "mild" -> labels.mild
                    else -> severity
                },
            )
        }
        .take(5)
}

internal fun extractParentalGuideImdbId(value: String?): String? =
    value
        ?.let { imdbIdPattern.find(it)?.value }
        ?.takeIf { it.startsWith("tt") }

internal fun extractParentalGuideTmdbId(value: String?): Int? {
    val normalized = value?.trim()?.takeIf(String::isNotBlank) ?: return null
    if (normalized.all(Char::isDigit)) return normalized.toIntOrNull()
    if (normalized.startsWith("tmdb:", ignoreCase = true)) {
        return normalized.substringAfter(':').substringBefore(':').toIntOrNull()
    }

    val tokens = normalized.split(':', '/', '|')
    val tmdbIndex = tokens.indexOfFirst { it.equals("tmdb", ignoreCase = true) }
    return tokens.getOrNull(tmdbIndex + 1)?.toIntOrNull()
}

@Serializable
internal data class ImdbApiParentsGuideResponse(
    @SerialName("parentsGuide") val parentsGuide: List<ImdbApiParentsGuideCategory> = emptyList(),
)

@Serializable
internal data class ImdbApiParentsGuideCategory(
    @SerialName("category") val category: String = "",
    @SerialName("severityBreakdowns") val severityBreakdowns: List<ImdbApiSeverityBreakdown>? = null,
)

@Serializable
internal data class ImdbApiSeverityBreakdown(
    @SerialName("severityLevel") val severityLevel: String = "",
    @SerialName("voteCount") val voteCount: Int = 0,
)
