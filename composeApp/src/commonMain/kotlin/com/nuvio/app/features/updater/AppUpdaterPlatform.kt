package com.nuvio.app.features.updater

data class AppUpdateReleaseSource(
    val owner: String,
    val repo: String,
    val channelBranch: String? = null,
    val includePrereleases: Boolean = false,
    val userAgent: String,
)

data class AppUpdateAssetSelector(
    val fileExtensions: List<String>,
    val contentTypes: List<String> = emptyList(),
    val preferredNameFragments: List<String> = emptyList(),
    val fallbackNameFragments: List<String> = emptyList(),
    /**
     * Tokens that make an asset unusable on this platform (another OS):
     * excluded outright, even as the sole candidate -- offering a
     * linux-x64 installer to Windows because "x64" ranked first, or a
     * sole wrong-OS asset, is worse than offering no update.
     */
    val excludedNameFragments: List<String> = emptyList(),
    /**
     * Wrong-architecture tokens: excluded unless the name also carries a
     * preferred (compatible) token, so a fat/universal binary naming
     * several arches stays eligible while a sole arm64 build is never
     * offered to x64 (and vice versa).
     */
    val excludedArchNameFragments: List<String> = emptyList(),
)

expect object AppUpdaterPlatform {
    val isSupported: Boolean
    val isDebugBuild: Boolean
    val hasSingleUpdateChannel: Boolean

    fun getSupportedAbis(): List<String>

    val releaseSource: AppUpdateReleaseSource

    val assetSelector: AppUpdateAssetSelector

    val currentVersionName: String

    fun getIgnoredTag(): String?

    fun setIgnoredTag(tag: String?)

    fun getUpdateChannel(): String?

    fun setUpdateChannel(channel: String)

    /** Epoch ms of the last successful update check, for auto-check throttling. */
    fun getLastUpdateCheckEpochMs(): Long?

    fun setLastUpdateCheckEpochMs(epochMs: Long)

    fun deleteDownloadedUpdate(path: String)

    /**
     * Downloads an update asset. Implementations must refuse non-HTTPS or
     * non-GitHub URLs and fail closed when [expectedSizeBytes] or
     * [expectedDigestSha256] is absent/malformed: both are verified
     * before returning the path, and re-verified at install time — the
     * returned file is executed/handed to an installer, so unverifiable
     * metadata means no install, not a best-effort one.
     */
    suspend fun downloadUpdateAsset(
        assetUrl: String,
        assetName: String,
        expectedSizeBytes: Long?,
        expectedDigestSha256: String?,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ): Result<String>

    fun canInstallDownloadedUpdate(): Boolean

    fun openInstallPermissionSettings()

    fun installDownloadedUpdate(path: String): Result<Unit>
}
