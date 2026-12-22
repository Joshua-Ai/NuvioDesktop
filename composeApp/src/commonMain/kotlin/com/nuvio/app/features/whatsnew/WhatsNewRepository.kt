package com.nuvio.app.features.whatsnew

import com.nuvio.app.core.storage.AppFileCache
import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.updater.AppUpdateReleaseSource
import com.nuvio.app.features.updater.AppUpdaterPlatform
import com.nuvio.app.features.updater.UpdateChannel
import com.nuvio.app.features.updater.UpdatePreferences
import com.nuvio.app.features.updater.VersionUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.time.Clock

private const val RELEASE_PAGE_SIZE = 100
private const val CACHE_TTL_MILLIS = 24L * 60L * 60L * 1000L
private const val FAILED_REFRESH_RETRY_MILLIS = 6L * 60L * 60L * 1000L
private const val MAX_RESPONSE_BODY_BYTES = 2 * 1024 * 1024
private const val MAX_CACHE_BYTES = 4L * 1024L * 1024L
private const val GITHUB_API_BASE = "https://api.github.com"

@Serializable
private data class WhatsNewCacheEnvelope(
    val owner: String,
    val repo: String,
    val channel: String,
    val fetchedAtMillis: Long,
    val lastFailedAttemptAtMillis: Long = 0L,
    val etag: String? = null,
    val body: String,
)

/**
 * Release-history DTO local to this feature: Desktop's updater
 * `GitHubReleaseDto` has no `published_at`, and this port is confined
 * to `features/whatsnew/`, so the field is carried here instead of
 * editing the updater package. Assets are deliberately not modelled —
 * What's New never downloads anything, and dropping them keeps the
 * cached body small.
 */
@Serializable
internal data class WhatsNewReleaseDto(
    @SerialName("tag_name") val tagName: String? = null,
    val name: String? = null,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("html_url") val htmlUrl: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
)

/**
 * Loads the running build's own release history.
 *
 * Adaptation from Enhanced: nothing is hardcoded to a repo. The owner,
 * repo and User-Agent all come from [AppUpdaterPlatform.releaseSource]
 * (desktop: NuvioMedia/NuvioDesktop with UA `NuvioDesktop`; the mobile
 * builds of this codebase read their own mobile repo), the current
 * version defaults to [AppUpdaterPlatform.currentVersionName] (the
 * desktop version name on desktop), and the channel defaults to the
 * updater's selected channel — [UpdateChannel.ALL_RELEASES] on desktop,
 * which has a single channel that includes prereleases.
 *
 * Cache: [AppFileCache] (already initialised on every platform), keyed
 * by owner/repo/channel so histories from different release sources can
 * never be served for one another. 24h TTL, ETag revalidation, stale
 * cache on refresh failure, 6h back-off after a failed refresh — same
 * policy as Enhanced. Fetching only happens when a caller asks (the
 * settings page opening, or the once-per-version prompt after an
 * update); nothing here runs at startup on its own.
 */
internal object WhatsNewRepository {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun load(
        channel: UpdateChannel = UpdatePreferences.shared.channel.value,
        currentVersion: String = AppUpdaterPlatform.currentVersionName,
        source: AppUpdateReleaseSource = AppUpdaterPlatform.releaseSource,
        forceRefresh: Boolean = false,
        matchBaseVersion: Boolean = false,
    ): Result<WhatsNewContent> {
        return try {
            // Cache file IO + parsing up to 100 release bodies must not
            // run on the UI thread (Surface Go 2).
            Result.success(
                withContext(Dispatchers.Default) {
                    loadInternal(
                        channel = channel,
                        currentVersion = currentVersion,
                        source = source,
                        matchBaseVersion = matchBaseVersion,
                        forceRefresh = forceRefresh,
                    )
                },
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Result.failure(error)
        }
    }

    private suspend fun loadInternal(
        channel: UpdateChannel,
        currentVersion: String,
        source: AppUpdateReleaseSource,
        forceRefresh: Boolean,
        matchBaseVersion: Boolean,
    ): WhatsNewContent {
        val now = Clock.System.now().toEpochMilliseconds()
        val cached = readCache(source, channel)
        val cachedContent = cached?.let {
            decodeContent(
                body = it.body,
                channel = channel,
                currentVersion = currentVersion,
                source = source,
                matchBaseVersion = matchBaseVersion,
                fromCache = true,
                isStale = false,
                fetchedAtMillis = it.fetchedAtMillis,
            )
        }
        if (
            !forceRefresh &&
            cachedContent != null &&
            now - cached.fetchedAtMillis < CACHE_TTL_MILLIS
        ) {
            return cachedContent
        }

        if (
            !forceRefresh &&
            cachedContent != null &&
            cached.lastFailedAttemptAtMillis > 0L &&
            now - cached.lastFailedAttemptAtMillis < FAILED_REFRESH_RETRY_MILLIS
        ) {
            return cachedContent.copy(isStale = true)
        }

        val response = try {
            httpRequestRaw(
                method = "GET",
                url = "$GITHUB_API_BASE/repos/${source.owner}/${source.repo}" +
                    "/releases?per_page=$RELEASE_PAGE_SIZE&page=1",
                headers = buildMap {
                    put("Accept", "application/vnd.github+json")
                    put("User-Agent", source.userAgent)
                    cachedContent?.let {
                        cached?.etag?.takeIf { it.isNotBlank() }?.let { put("If-None-Match", it) }
                    }
                },
                body = "",
                maxResponseBodyBytes = MAX_RESPONSE_BODY_BYTES,
            ).also { response ->
                check(response.status == 304 || response.status in 200..299) {
                    "GitHub release history request failed: " + response.status
                }
                check(isTrustedApiResponseUrl(response.url, source)) {
                    "GitHub release history response came from an unexpected URL"
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            cached?.let {
                persistCache(source, it.copy(lastFailedAttemptAtMillis = now))
            }
            if (cachedContent != null) {
                return cachedContent.copy(isStale = true)
            }
            throw error
        }

        return when (response.status) {
            304 -> {
                val existing = cached ?: error("GitHub returned 304 without cached release history")
                val updated = existing.copy(
                    fetchedAtMillis = now,
                    lastFailedAttemptAtMillis = 0L,
                )
                persistCache(source, updated)
                cachedContent?.copy(
                    fromCache = true,
                    isStale = false,
                    fetchedAtMillis = now,
                ) ?: error("Cached release history is invalid")
            }

            else -> {
                val content = decodeContent(
                    body = response.body,
                    channel = channel,
                    currentVersion = currentVersion,
                    source = source,
                    matchBaseVersion = matchBaseVersion,
                    fromCache = false,
                    isStale = false,
                    fetchedAtMillis = now,
                ) ?: error("GitHub returned release history without a valid release")
                // Never cache an empty history: it would suppress the
                // next real load for a whole TTL.
                if (content.snapshot.releases.isNotEmpty()) {
                    val etag = response.headers.entries
                        .firstOrNull { it.key.equals("ETag", ignoreCase = true) }
                        ?.value
                    persistCache(
                        source,
                        WhatsNewCacheEnvelope(
                            owner = source.owner,
                            repo = source.repo,
                            channel = channel.name,
                            fetchedAtMillis = now,
                            lastFailedAttemptAtMillis = 0L,
                            etag = etag,
                            body = compactReleaseBody(response.body) ?: response.body,
                        ),
                    )
                }
                content
            }
        }
    }

    private fun cachePath(source: AppUpdateReleaseSource, channel: UpdateChannel): String {
        fun sanitize(value: String): String =
            value.lowercase().map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }
                .joinToString("")
        return "whatsnew/${sanitize(source.owner)}_${sanitize(source.repo)}" +
            "_${channel.name.lowercase()}.json"
    }

    private fun readCache(
        source: AppUpdateReleaseSource,
        channel: UpdateChannel,
    ): WhatsNewCacheEnvelope? {
        val raw = runCatching {
            AppFileCache.read(cachePath(source, channel), MAX_CACHE_BYTES)
        }.getOrNull() ?: return null
        return runCatching {
            json.decodeFromString<WhatsNewCacheEnvelope>(raw)
                .takeIf {
                    it.owner == source.owner &&
                        it.repo == source.repo &&
                        it.channel == channel.name &&
                        it.body.isNotBlank()
                }
        }.getOrNull()
    }

    private fun compactReleaseBody(body: String): String? = runCatching {
        val releases = json.decodeFromString<List<WhatsNewReleaseDto>>(body)
            .filterNot(WhatsNewReleaseDto::draft)
        json.encodeToString(releases)
    }.getOrNull()

    private fun persistCache(source: AppUpdateReleaseSource, cache: WhatsNewCacheEnvelope) {
        runCatching {
            AppFileCache.write(
                cachePath(source, UpdateChannel.valueOf(cache.channel)),
                json.encodeToString(cache),
            )
        }
    }

    internal fun decodeContent(
        body: String,
        channel: UpdateChannel,
        currentVersion: String,
        source: AppUpdateReleaseSource,
        matchBaseVersion: Boolean,
        fromCache: Boolean,
        isStale: Boolean,
        fetchedAtMillis: Long,
    ): WhatsNewContent? {
        val releases = runCatching {
            json.decodeFromString<List<WhatsNewReleaseDto>>(body)
        }.getOrNull() ?: return null

        val mapped = eligibleReleases(releases, channel).mapNotNull { release ->
            val rawVersion = release.tagName?.takeIf { VersionUtils.parse(it) != null }
                ?: release.name?.takeIf { VersionUtils.parse(it) != null }
                ?: return@mapNotNull null
            val version = VersionUtils.normalize(rawVersion)
            WhatsNewRelease(
                version = version,
                title = release.name?.takeIf { it.isNotBlank() } ?: version,
                notes = WhatsNewSnapshotBuilder.cleanReleaseNotes(release.body.orEmpty()),
                publishedAt = release.publishedAt,
                releaseUrl = release.htmlUrl?.takeIf { isTrustedReleaseUrl(it, source) },
                isPrerelease = release.prerelease || VersionUtils.isPrerelease(version),
            )
        }
        return WhatsNewContent(
            snapshot = WhatsNewSnapshotBuilder.build(mapped, currentVersion, matchBaseVersion),
            fromCache = fromCache,
            isStale = isStale,
            fetchedAtMillis = fetchedAtMillis,
        )
    }

    /**
     * Mirrors the updater's `ReleaseSelector` eligibility (which operates
     * on the updater DTO that lacks `published_at`): drafts never show;
     * [UpdateChannel.ALL_RELEASES] — the desktop channel — shows every
     * published release including prereleases; stable hides prereleases.
     * Final ordering/dedup happens in [WhatsNewSnapshotBuilder.build].
     */
    internal fun eligibleReleases(
        releases: List<WhatsNewReleaseDto>,
        channel: UpdateChannel,
    ): List<WhatsNewReleaseDto> {
        val published = releases.filterNot(WhatsNewReleaseDto::draft)
        if (channel == UpdateChannel.ALL_RELEASES) return published
        return published.filter { release ->
            val version = release.tagName?.takeIf { VersionUtils.parse(it) != null }
                ?: release.name?.takeIf { VersionUtils.parse(it) != null }
                ?: return@filter false
            channel == UpdateChannel.BETA ||
                !(release.prerelease ||
                    VersionUtils.isPrerelease(version) ||
                    prereleaseNamePattern.containsMatchIn(release.name.orEmpty()))
        }
    }

    private val prereleaseNamePattern = Regex(
        """(?:^|[\s._-])(alpha|beta|rc|preview)(?:[\s._-]|$)""",
        RegexOption.IGNORE_CASE,
    )

    internal fun isTrustedApiResponseUrl(url: String, source: AppUpdateReleaseSource): Boolean {
        val normalized = url.trim()
        val expectedPath =
            "$GITHUB_API_BASE/repos/${source.owner}/${source.repo}/releases"
        return (
            normalized == expectedPath ||
                normalized.startsWith("$expectedPath?") ||
                normalized.startsWith("$expectedPath/")
            ) &&
            !normalized.any(Char::isWhitespace) &&
            !normalized.any(Char::isISOControl)
    }

    internal fun isTrustedReleaseUrl(url: String, source: AppUpdateReleaseSource): Boolean {
        val normalized = url.trim()
        val expectedPrefix =
            "https://github.com/" + source.owner + "/" + source.repo + "/"
        return normalized.startsWith(expectedPrefix, ignoreCase = true) &&
            !normalized.any(Char::isWhitespace) &&
            !normalized.any(Char::isISOControl)
    }
}
