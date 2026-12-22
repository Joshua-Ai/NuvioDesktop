package com.nuvio.app.features.updater

import com.nuvio.app.features.addons.httpRequestRaw
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.updates_github_api_error
import org.jetbrains.compose.resources.getString

@Serializable
internal data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String? = null,
    val name: String? = null,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("html_url") val htmlUrl: String? = null,
    val assets: List<GitHubAssetDto> = emptyList(),
)

@Serializable
internal data class GitHubAssetDto(
    val name: String,
    @SerialName("browser_download_url") val browserDownloadUrl: String,
    val size: Long? = null,
    @SerialName("content_type") val contentType: String? = null,
    /** GitHub-published "sha256:<hex>" digest (newer releases); verified before install. */
    val digest: String? = null,
)

internal class NoChannelReleaseException : IllegalStateException()

internal data class AppUpdateAssetCandidate(
    val name: String,
    val downloadUrl: String,
    val size: Long? = null,
    val contentType: String? = null,
    val digestSha256: String? = null,
)

/**
 * The downloaded file is executed (desktop) or handed to the OS installer,
 * so its origin is allowlisted rather than taken verbatim from the API JSON:
 * HTTPS only, GitHub hosts only, no userinfo, no non-standard port. The
 * platform downloaders re-check this and the final (post-redirect) URL.
 * When [owner]/[repo] are given, github.com URLs are additionally pinned
 * to that repo's release downloads -- any other repo's asset is refused,
 * so a compromised/swapped API response cannot point the installer at an
 * attacker's release. The CDN hosts stay host-only: they serve opaque
 * signed redirect targets whose paths carry no repo identity.
 */
internal object UpdateAssetUrlValidator {
    private val allowedHosts = setOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    fun isTrustedDownloadUrl(url: String, owner: String? = null, repo: String? = null): Boolean {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd <= 0) return false
        if (!url.substring(0, schemeEnd).equals("https", ignoreCase = true)) return false
        val rest = url.substring(schemeEnd + 3)
        // Authority must end at the first '/'; a '?'/'#' before it means
        // there is no path at all (and the "path" would be query text).
        val authority = rest.substringBefore('/')
        if ('?' in authority || '#' in authority) return false
        if (authority.isEmpty() || '@' in authority) return false
        val host = authority.substringBefore(':').lowercase()
        val port = authority.substringAfter(':', missingDelimiterValue = "")
        if (port.isNotEmpty() && port != "443") return false
        if (host !in allowedHosts) return false
        if (host != "github.com" || owner == null || repo == null) return true
        // Pin to /{owner}/{repo}/releases/download/{tag}/{asset}. Reject
        // dot segments / backslashes so the path cannot normalize out of
        // the pinned prefix before the request is made.
        val path = rest.substringAfter('/', missingDelimiterValue = "")
            .substringBefore('?').substringBefore('#')
        if ('\\' in path) return false
        val segments = path.split('/')
        if (segments.size < 6 || segments.any { it.isEmpty() || it == "." || it == ".." }) return false
        // Percent-encoded dot/slash/backslash segments (%2e%2e, .%2e, %2e.,
        // %2f, %5c) pass the literal check above but OkHttp canonicalizes
        // them into real dot segments before the request, escaping the
        // pinned prefix to another repo. The pinned prefix itself must be
        // literal -- no percent-encoding at all in owner/repo/releases/
        // download (encoded unreserved chars normalize too).
        val lowerPath = path.lowercase()
        if ("%2e" in lowerPath || "%2f" in lowerPath || "%5c" in lowerPath) return false
        if (segments.take(4).any { '%' in it }) return false
        return segments[0].equals(owner, ignoreCase = true) &&
            segments[1].equals(repo, ignoreCase = true) &&
            segments[2] == "releases" && segments[3] == "download"
    }

    /** Normalizes a GitHub "sha256:<hex>" digest; null when absent, "" when malformed. */
    fun normalizeSha256Digest(digest: String?): String? {
        if (digest.isNullOrBlank()) return null
        val hex = digest.trim().removePrefix("sha256:").removePrefix("SHA256:").lowercase()
        return if (hex.length == 64 && hex.all { it in '0'..'9' || it in 'a'..'f' }) hex else ""
    }
}

internal fun selectBestUpdateAsset(
    assets: List<AppUpdateAssetCandidate>,
    selector: AppUpdateAssetSelector,
): AppUpdateAssetCandidate? {
    val updateAssets = assets.filter { asset ->
        (selector.fileExtensions.any { extension -> asset.name.endsWith(extension, ignoreCase = true) } ||
            selector.contentTypes.any { it.equals(asset.contentType, ignoreCase = true) }) &&
            selector.excludedNameFragments.none { nameContainsFragment(asset.name, it) } &&
            (selector.excludedArchNameFragments.none { nameContainsFragment(asset.name, it) } ||
                selector.preferredNameFragments.any { preferred ->
                    // "x86" token-matches "x86_64"; that must not make a
                    // 64-bit asset "compatible" with a 32-bit install.
                    nameContainsFragment(asset.name, preferred) &&
                        selector.excludedArchNameFragments.none { excluded ->
                            nameContainsFragment(asset.name, excluded) &&
                                excluded.lowercase().replace('_', '-')
                                    .startsWith(preferred.lowercase().replace('_', '-') + "-")
                        }
                })
    }
    if (updateAssets.isEmpty()) return null
    if (updateAssets.size == 1) return updateAssets.first()

    // Rank by preferred fragment first (architecture), then fallback
    // fragment, then the selector's extension order (.msi before .exe,
    // .dmg before .pkg) instead of raw API order.
    fun fragmentRank(asset: AppUpdateAssetCandidate): Int {
        selector.preferredNameFragments.forEachIndexed { index, fragment ->
            if (nameContainsFragment(asset.name, fragment)) return index
        }
        selector.fallbackNameFragments.forEachIndexed { index, fragment ->
            if (nameContainsFragment(asset.name, fragment)) {
                return selector.preferredNameFragments.size + index
            }
        }
        return Int.MAX_VALUE
    }
    fun extensionRank(asset: AppUpdateAssetCandidate): Int {
        val index = selector.fileExtensions.indexOfFirst { extension ->
            asset.name.endsWith(extension, ignoreCase = true)
        }
        return if (index >= 0) index else selector.fileExtensions.size
    }
    return updateAssets.minWithOrNull(
        compareBy<AppUpdateAssetCandidate> { fragmentRank(it) }.thenBy { extensionRank(it) },
    )
}

/**
 * Token-boundary fragment match: "all" must not match "installer", "win"
 * must not match "darwin", "mac" must not match "machine". Separators are
 * normalized so "arm64-v8a" and "x86_64" still match as whole fragments.
 */
internal fun nameContainsFragment(name: String, fragment: String): Boolean {
    fun normalize(value: String): String =
        value.lowercase().map { if (it.isLetterOrDigit()) it else '-' }.joinToString("")
    val normalizedFragment = normalize(fragment).trim('-')
    if (normalizedFragment.isEmpty()) return false
    return "-${normalize(name)}-".contains("-$normalizedFragment-")
}

private val knownAndroidAbis = listOf("arm64-v8a", "armeabi-v7a", "armeabi", "x86_64", "x86")

internal object AppUpdaterRepository {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    // Release lists (bodies + every asset) outgrow httpRequestRaw's default
    // 1 MiB cap, which truncates the body into invalid JSON and silently
    // kills update checks. Ask for less (per_page below) and cap explicitly.
    private const val maxReleaseListBytes = 8 * 1024 * 1024

    // In-memory ETag cache: re-checks (channel change, manual re-check)
    // send If-None-Match and reuse the body on 304 instead of re-downloading
    // the whole release list and burning unauthenticated GitHub quota.
    private var cachedEtagUrl: String? = null
    private var cachedEtag: String? = null
    private var cachedBody: String? = null

    suspend fun getLatestChannelUpdate(channel: UpdateChannel): Result<AppUpdate> = try {
        fetchLatestChannelUpdate(channel)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Result.failure(error)
    }

    private suspend fun fetchLatestChannelUpdate(channel: UpdateChannel): Result<AppUpdate> {
        val source = AppUpdaterPlatform.releaseSource
        val url = "https://api.github.com/repos/${source.owner}/${source.repo}/${releasePath(channel)}"
        val headers = buildMap {
            put("Accept", "application/vnd.github+json")
            put("User-Agent", source.userAgent)
            val etag = cachedEtag
            if (etag != null && cachedEtagUrl == url && cachedBody != null) {
                put("If-None-Match", etag)
            }
        }
        val response = httpRequestRaw(
            method = "GET",
            url = url,
            headers = headers,
            body = "",
            maxResponseBodyBytes = maxReleaseListBytes,
        )
        currentCoroutineContext().ensureActive()
        val body = when {
            response.status == 304 && cachedEtagUrl == url && cachedBody != null -> cachedBody!!
            response.status == 404 -> throw NoChannelReleaseException()
            response.status !in 200..299 ->
                error(getString(Res.string.updates_github_api_error, response.status))
            response.body.endsWith("[truncated]") ->
                error(getString(Res.string.updates_github_api_error, response.status))
            else -> response.body
        }
        // JSON decode + asset selection of an up-to-8 MiB body is real CPU
        // on a 2-core Go 2; keep it off the caller's (composition) scope.
        val update = withContext(Dispatchers.Default) {
            selectUpdate(
                responseBody = body,
                channel = channel,
                source = source,
                supportedAbis = AppUpdaterPlatform.getSupportedAbis(),
                selector = AppUpdaterPlatform.assetSelector,
            )
        }
        // Cache for ETag reuse only after the body decoded successfully:
        // caching first meant one bad/truncated body was replayed on
        // every 304 for the life of the process.
        if (response.status != 304) {
            cachedEtagUrl = url
            cachedEtag = response.headers["etag"] ?: response.headers["ETag"]
            cachedBody = body
        }
        return Result.success(update ?: throw NoChannelReleaseException())
    }

    internal fun releasePath(channel: UpdateChannel): String = when (channel) {
        UpdateChannel.STABLE -> "releases/latest"
        // Only the newest eligible releases are ever used; per_page=100/20
        // just made the 1 MiB truncation (and quota/parse cost) arrive sooner.
        UpdateChannel.BETA -> "releases?per_page=30"
        UpdateChannel.ALL_RELEASES -> "releases?per_page=5"
    }

    internal fun selectUpdate(
        responseBody: String,
        channel: UpdateChannel,
        supportedAbis: List<String>,
        source: AppUpdateReleaseSource = AppUpdaterPlatform.releaseSource,
        selector: AppUpdateAssetSelector = AppUpdateAssetSelector(
            fileExtensions = listOf(".apk"),
            contentTypes = listOf("application/vnd.android.package-archive"),
            preferredNameFragments = supportedAbis,
            fallbackNameFragments = listOf("universal", "all"),
            excludedArchNameFragments = knownAndroidAbis.filter { abi ->
                supportedAbis.none { it.equals(abi, ignoreCase = true) }
            },
        ),
    ): AppUpdate? {
        val releases = when (channel) {
            UpdateChannel.STABLE -> listOf(json.decodeFromString<GitHubReleaseDto>(responseBody))
            UpdateChannel.BETA, UpdateChannel.ALL_RELEASES ->
                json.decodeFromString<List<GitHubReleaseDto>>(responseBody)
        }
        val eligibleReleases = ReleaseSelector.eligibleReleases(releases, channel)
        // Desktop: scan a few newest releases — if the newest has no asset
        // for this platform, the previous one may still be an update.
        val releasesToCheck = if (channel == UpdateChannel.ALL_RELEASES) {
            eligibleReleases.take(5)
        } else {
            eligibleReleases
        }
        return releasesToCheck.firstNotNullOfOrNull { release ->
            val asset = selectBestUpdateAsset(
                assets = release.assets
                    .filter { UpdateAssetUrlValidator.isTrustedDownloadUrl(it.browserDownloadUrl, source.owner, source.repo) }
                    .map { candidate ->
                        AppUpdateAssetCandidate(
                            name = candidate.name,
                            downloadUrl = candidate.browserDownloadUrl,
                            size = candidate.size,
                            contentType = candidate.contentType,
                            digestSha256 = UpdateAssetUrlValidator.normalizeSha256Digest(candidate.digest),
                        )
                    },
                selector = selector,
            ) ?: return@firstNotNullOfOrNull null
            val tag = if (channel == UpdateChannel.ALL_RELEASES) {
                release.tagName?.takeIf(String::isNotBlank)
                    ?: release.name?.takeIf(String::isNotBlank)
                    ?: return@firstNotNullOfOrNull null
            } else {
                release.tagName?.takeIf { VersionUtils.parse(it) != null }
                    ?: release.name.orEmpty()
            }
            AppUpdate(
                tag = tag,
                title = release.name?.takeIf { it.isNotBlank() } ?: tag,
                notes = release.body.orEmpty(),
                releaseUrl = release.htmlUrl,
                assetName = asset.name,
                assetUrl = asset.downloadUrl,
                assetSizeBytes = asset.size,
                assetDigestSha256 = asset.digestSha256,
            )
        }
    }
}

/** Plausibility ceiling for an installer asset; larger metadata is refused. */
internal const val maxUpdateDownloadBytes: Long = 2L * 1024 * 1024 * 1024

/**
 * Overall download deadline: at least 5 min, scaled at a pessimistic
 * 64 KiB/s (slow link on low-end hardware), capped at 60 min so a
 * slow-drip body cannot hold the updater forever.
 */
internal fun updateDownloadCallTimeoutMs(expectedSizeBytes: Long): Long {
    val scaledMs = expectedSizeBytes / 64L // 64 KiB/s -> bytes/64 = ms approx
    return scaledMs.coerceIn(5L * 60 * 1000, 60L * 60 * 1000)
}
