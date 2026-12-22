package com.nuvio.app.features.updater

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.core.i18n.localizedByteUnit
import com.nuvio.app.core.ui.AppPresenceState
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.PresenceSnapshot
import io.ktor.util.date.GMTDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

data class AppUpdate(
    val tag: String,
    val title: String,
    val notes: String,
    val releaseUrl: String?,
    val assetName: String,
    val assetUrl: String,
    val assetSizeBytes: Long?,
    /** Normalized SHA-256 hex from the GitHub asset digest; "" = malformed (refuse), null = not published. */
    val assetDigestSha256: String? = null,
)

data class AppUpdaterUiState(
    val updateChannel: UpdateChannel = UpdateChannel.STABLE,
    val isChecking: Boolean = false,
    val update: AppUpdate? = null,
    val isUpdateAvailable: Boolean = false,
    val isDownloading: Boolean = false,
    val isInstalling: Boolean = false,
    val downloadProgress: Float? = null,
    val downloadedUpdatePath: String? = null,
    val showDialog: Boolean = false,
    val showInstallPermissionDialog: Boolean = false,
    val errorMessage: String? = null,
    val isDebugTest: Boolean = false,
)

class AppUpdaterController internal constructor(
    private val scope: CoroutineScope,
    private val preferences: UpdatePreferences = UpdatePreferences.shared,
    private val fetchUpdate: suspend (UpdateChannel) -> Result<AppUpdate> = AppUpdaterRepository::getLatestChannelUpdate,
) {
    private val _uiState = MutableStateFlow(AppUpdaterUiState(updateChannel = preferences.channel.value))
    val uiState: StateFlow<AppUpdaterUiState> = _uiState.asStateFlow()

    private var autoCheckStarted = false
    private var autoCheckJob: Job? = null
    private var updateCheckJob: Job? = null
    private var downloadJob: Job? = null

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            preferences.channel.collect { channel ->
                if (channel != _uiState.value.updateChannel) {
                    updateCheckJob?.cancel()
                    downloadJob?.cancel()
                    _uiState.value.downloadedUpdatePath?.let(AppUpdaterPlatform::deleteDownloadedUpdate)
                    _uiState.value = AppUpdaterUiState(updateChannel = channel)
                    if (!AppUpdaterPlatform.isDebugBuild) {
                        checkForUpdates(force = true, showNoUpdateFeedback = false)
                    }
                }
            }
        }
    }

    fun ensureAutoCheckStarted() {
        if (autoCheckStarted || !AppFeaturePolicy.inAppUpdaterEnabled ||
            !AppUpdaterPlatform.isSupported || AppUpdaterPlatform.isDebugBuild
        ) {
            return
        }
        autoCheckStarted = true
        // Perf (Surface Go 2): don't compete with home hydration on the
        // first frame, don't burn unauthenticated GitHub quota
        // (60 req/hr/IP) on every launch, and never check during
        // playback. The loop re-arms itself, so a tray-resident app
        // still re-checks when the throttle expires instead of only
        // ever checking once per launch. Manual checks stay immediate
        // and simply push the next auto-check out via the timestamp.
        autoCheckJob = scope.launch {
            var first = true
            while (isActive) {
                val lastCheck = runCatching {
                    AppUpdaterPlatform.getLastUpdateCheckEpochMs()
                }.getOrNull()
                val remainingMs = if (lastCheck == null) {
                    0L
                } else {
                    autoCheckThrottleMs - (GMTDate().timestamp - lastCheck)
                }
                delay(
                    maxOf(
                        if (first) autoCheckDelayMs else autoCheckRecheckPollMs,
                        remainingMs,
                    ),
                )
                first = false
                // Defer while a player session is open (private viewing
                // included via the session hook, presence as fallback).
                combine(
                    PlaybackWorkGate.playbackActive,
                    AppPresenceState.current,
                ) { sessionActive, presence ->
                    sessionActive ||
                        (presence as? PresenceSnapshot.Player)?.isPlaying == true
                }.first { playbackActive -> !playbackActive }
                val lastAfterWait = runCatching {
                    AppUpdaterPlatform.getLastUpdateCheckEpochMs()
                }.getOrNull()
                if (lastAfterWait != null &&
                    GMTDate().timestamp - lastAfterWait < autoCheckThrottleMs
                ) {
                    continue
                }
                if (_uiState.value.isChecking || _uiState.value.isDownloading) continue
                checkForUpdates(force = false, showNoUpdateFeedback = false)
            }
        }
    }

    fun checkForUpdates(force: Boolean, showNoUpdateFeedback: Boolean) {
        if (!AppFeaturePolicy.inAppUpdaterEnabled || !AppUpdaterPlatform.isSupported) {
            if (showNoUpdateFeedback) {
                scope.launch {
                    NuvioToastController.show(getString(Res.string.updates_not_available))
                }
            }
            return
        }

        if (_uiState.value.isDownloading) return
        // Note: the auto-check scheduler is deliberately not cancelled;
        // it re-reads the last-check timestamp and defers itself.
        updateCheckJob?.cancel()
        val channel = preferences.channel.value
        updateCheckJob = scope.launch {
            _uiState.update { state ->
                state.copy(
                    isChecking = true,
                    errorMessage = null,
                    showInstallPermissionDialog = false,
                    isDebugTest = false,
                )
            }

            val ignoredTag = AppUpdaterPlatform.getIgnoredTag()
            val result = fetchUpdate(channel)
            currentCoroutineContext().ensureActive()
            if (channel != preferences.channel.value) return@launch

            result.onSuccess { update ->
                runCatching { AppUpdaterPlatform.setLastUpdateCheckEpochMs(GMTDate().timestamp) }
                val remoteNewer = if (channel == UpdateChannel.ALL_RELEASES) {
                    VersionUtils.isRemoteNewerLegacy(update.tag, AppUpdaterPlatform.currentVersionName)
                } else {
                    VersionUtils.isRemoteNewer(update.tag, AppUpdaterPlatform.currentVersionName)
                }
                val ignored = ignoredTag != null && ignoredTag == update.tag
                val shouldShowDialog = remoteNewer && (force || !ignored)

                _uiState.update { state ->
                    state.copy(
                        isChecking = false,
                        update = update.takeIf { remoteNewer },
                        isUpdateAvailable = remoteNewer,
                        isDownloading = false,
                        downloadProgress = null,
                        // Bind the downloaded file to the exact asset it
                        // was verified against: same tag but a swapped
                        // URL/digest/size under it invalidates the path.
                        downloadedUpdatePath = state.downloadedUpdatePath.takeIf {
                            remoteNewer &&
                                state.update?.tag == update.tag &&
                                state.update?.assetUrl == update.assetUrl &&
                                state.update?.assetDigestSha256 == update.assetDigestSha256 &&
                                state.update?.assetSizeBytes == update.assetSizeBytes
                        },
                        showDialog = shouldShowDialog,
                        showInstallPermissionDialog = false,
                        errorMessage = null,
                    )
                }

                if (showNoUpdateFeedback && !remoteNewer) {
                    NuvioToastController.show(noUpdateMessage(channel))
                }
            }.onFailure { error ->
                // Record the attempt (backed off, not the full throttle)
                // so an offline/rate-limited launch does not retry the
                // auto-check on every start, while still retrying soon.
                if (error !is NoChannelReleaseException) {
                    runCatching {
                        AppUpdaterPlatform.setLastUpdateCheckEpochMs(
                            GMTDate().timestamp - autoCheckThrottleMs + autoCheckFailureBackoffMs,
                        )
                    }
                } else {
                    runCatching {
                        AppUpdaterPlatform.setLastUpdateCheckEpochMs(GMTDate().timestamp)
                    }
                }
                _uiState.update { state ->
                    state.copy(
                        isChecking = false,
                        isDownloading = false,
                        downloadProgress = null,
                        downloadedUpdatePath = null,
                        update = null,
                        isUpdateAvailable = false,
                        showDialog = force && error !is NoChannelReleaseException,
                        showInstallPermissionDialog = false,
                        errorMessage = if (force && error !is NoChannelReleaseException) {
                            error.message ?: getString(Res.string.updates_check_failed)
                        } else {
                            null
                        },
                    )
                }

                if (showNoUpdateFeedback) {
                    NuvioToastController.show(
                        if (error is NoChannelReleaseException) noUpdateMessage(channel)
                        else error.message ?: getString(Res.string.updates_check_failed),
                    )
                }
            }
        }
    }

    private suspend fun noUpdateMessage(channel: UpdateChannel): String = getString(
        if (channel == UpdateChannel.STABLE && VersionUtils.isPrerelease(AppUpdaterPlatform.currentVersionName)) {
            Res.string.updates_waiting_for_stable
        } else {
            Res.string.updates_latest_version
        },
    )

    fun dismissDialog() {
        _uiState.update { state ->
            state.copy(
                showDialog = false,
                showInstallPermissionDialog = false,
                errorMessage = null,
            )
        }
    }

    fun ignoreThisVersion() {
        val tag = _uiState.value.update?.tag ?: return
        AppUpdaterPlatform.setIgnoredTag(tag)
        dismissDialog()
    }

    fun downloadUpdate() {
        if (_uiState.value.isDownloading) return
        val update = _uiState.value.update ?: return
        if (_uiState.value.isDebugTest) {
            runDebugDownloadTest()
            return
        }

        val previousDownload = downloadJob
        previousDownload?.cancel()
        val channel = preferences.channel.value
        downloadJob = scope.launch {
            previousDownload?.join()
            val downloadContext = currentCoroutineContext()
            _uiState.update { state ->
                state.copy(
                    isDownloading = true,
                    downloadProgress = 0f,
                    errorMessage = null,
                )
            }

            var lastReportedProgress = -1f
            val result = AppUpdaterPlatform.downloadUpdateAsset(
                assetUrl = update.assetUrl,
                assetName = update.assetName,
                expectedSizeBytes = update.assetSizeBytes,
                expectedDigestSha256 = update.assetDigestSha256,
            ) { downloadedBytes, totalBytes ->
                downloadContext.ensureActive()
                val progress = if (totalBytes != null && totalBytes > 0L) {
                    (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                } else {
                    null
                }
                // Coalesce: a StateFlow copy + recomposition per chunk is
                // ~19k updates for a 150 MB installer on low-end hardware.
                if (progress == null || progress >= 1f ||
                    kotlin.math.abs(progress - lastReportedProgress) >= 0.005f
                ) {
                    lastReportedProgress = progress ?: lastReportedProgress
                    _uiState.update { state ->
                        if (state.updateChannel == channel) state.copy(downloadProgress = progress) else state
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            if (channel != preferences.channel.value) return@launch
            result.onSuccess { path ->
                _uiState.update { state ->
                    state.copy(
                        isDownloading = false,
                        downloadProgress = 1f,
                        downloadedUpdatePath = path,
                        errorMessage = null,
                    )
                }
                installDownloadedUpdate()
            }.onFailure { error ->
                _uiState.update { state ->
                    state.copy(
                        isDownloading = false,
                        downloadProgress = null,
                        downloadedUpdatePath = null,
                        errorMessage = error.message ?: getString(Res.string.updates_download_failed),
                        showDialog = true,
                    )
                }
            }
        }
    }

    /** Cancels an in-flight download; the partial file is discarded. */
    fun cancelDownload() {
        if (!_uiState.value.isDownloading) return
        downloadJob?.cancel()
        _uiState.update { state ->
            state.copy(isDownloading = false, downloadProgress = null)
        }
    }

    fun installDownloadedUpdate() {
        // Re-entrancy guard: a double-tap must not launch two installers.
        if (_uiState.value.isInstalling) return
        val updatePath = _uiState.value.downloadedUpdatePath ?: return
        if (!AppUpdaterPlatform.canInstallDownloadedUpdate()) {
            _uiState.update { state -> state.copy(showInstallPermissionDialog = true, showDialog = true) }
            return
        }

        _uiState.update { state -> state.copy(isInstalling = true) }
        AppUpdaterPlatform.installDownloadedUpdate(updatePath).onSuccess {
            _uiState.update { state ->
                state.copy(showInstallPermissionDialog = false, isInstalling = false)
            }
        }.onFailure { error ->
            scope.launch {
                val fallbackMessage = error.message ?: getString(Res.string.updates_install_failed)
                _uiState.update { state ->
                    state.copy(
                        errorMessage = fallbackMessage,
                        showDialog = true,
                        isInstalling = false,
                    )
                }
            }
        }
    }

    fun resumeInstallation() {
        if (AppUpdaterPlatform.canInstallDownloadedUpdate()) {
            installDownloadedUpdate()
        } else {
            AppUpdaterPlatform.openInstallPermissionSettings()
        }
    }

    fun showDebugTestUpdate() {
        if (!AppUpdaterPlatform.isDebugBuild || !AppUpdaterPlatform.isSupported) return

        updateCheckJob?.cancel()
        downloadJob?.cancel()
        _uiState.value = AppUpdaterUiState(
            updateChannel = preferences.channel.value,
            update = AppUpdate(
                tag = "9.9.9",
                title = "Nuvio 9.9.9",
                notes = """
                    A local preview of the new update experience.

                    - The banner pushes the app content down.
                    - Download progress fills the banner with the primary accent.
                    - Release notes live behind the info button.
                """.trimIndent(),
                releaseUrl = null,
        assetName = "Nuvio-debug-preview.apk",
                assetUrl = "debug://update-preview",
                assetSizeBytes = 185L * 1024L * 1024L,
            ),
            isUpdateAvailable = true,
            showDialog = true,
            isDebugTest = true,
        )
    }

    private fun runDebugDownloadTest() {
        downloadJob = scope.launch {
            _uiState.update { state ->
                state.copy(
                    isDownloading = true,
                    downloadProgress = 0f,
                    errorMessage = null,
                )
            }

            for (step in 1..100) {
                delay(35)
                _uiState.update { state -> state.copy(downloadProgress = step / 100f) }
            }

            _uiState.update { state ->
                state.copy(
                    isDownloading = false,
                    isUpdateAvailable = false,
                    downloadProgress = 1f,
                )
            }
        }
    }
}

private const val autoCheckDelayMs = 45_000L
private const val autoCheckThrottleMs = 12L * 60L * 60L * 1000L
private const val autoCheckFailureBackoffMs = 60L * 60L * 1000L
private const val autoCheckRecheckPollMs = 60_000L

@Composable
fun rememberAppUpdaterController(): AppUpdaterController {
    val scope = rememberCoroutineScope()
    return remember(scope) { AppUpdaterController(scope) }
}

internal fun formatFileSize(sizeBytes: Long): String {
    if (sizeBytes <= 0L) return "0 ${localizedByteUnit("B")}"
    val units = listOf("B", "KB", "MB", "GB")
    var value = sizeBytes.toDouble()
    var unitIndex = 0
    while (value >= 1024.0 && unitIndex < units.lastIndex) {
        value /= 1024.0
        unitIndex += 1
    }
    val roundedValue = if (value >= 10 || unitIndex == 0) {
        value.toInt().toString()
    } else {
        ((value * 10).toInt() / 10.0).toString()
    }
    return "$roundedValue ${localizedByteUnit(units[unitIndex])}"
}
