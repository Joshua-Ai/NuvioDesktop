package com.nuvio.app.features.updater

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.nuvio.app.core.network.NuvioDns
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.updates_download_failed_http
import nuvio.composeapp.generated.resources.updates_downloaded_file_missing
import nuvio.composeapp.generated.resources.updates_empty_download_body
import nuvio.composeapp.generated.resources.updates_integrity_failed
import nuvio.composeapp.generated.resources.updates_untrusted_url
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jetbrains.compose.resources.getString
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

object AndroidAppUpdaterPlatform {
    private const val preferencesName = "nuvio_updater"
    private const val ignoredTagKey = "ignored_release_tag"
    private const val updateChannelKey = "update_channel"
    private const val lastUpdateCheckKey = "last_update_check_epoch_ms"

    private val httpClient = OkHttpClient.Builder()
        // System DNS by default; DNS-over-HTTPS when enabled (Enhanced parity).
        .dns(NuvioDns)
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        // Block https->http downgrade redirects for the installer download.
        .followSslRedirects(false)
        .build()

    private var appContext: Context? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    fun getSupportedAbis(): List<String> = Build.SUPPORTED_ABIS?.toList().orEmpty()

    fun isDebugBuild(): Boolean {
        val context = appContext ?: return false
        return context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    }

    fun getIgnoredTag(): String? =
        preferences().getString(ignoredTagKey, null)

    fun setIgnoredTag(tag: String?) {
        preferences().edit().apply {
            if (tag == null) remove(ignoredTagKey) else putString(ignoredTagKey, tag)
        }.apply()
    }

    fun getUpdateChannel(): String? = preferences().getString(updateChannelKey, null)

    fun setUpdateChannel(channel: String) {
        preferences().edit().putString(updateChannelKey, channel).apply()
    }

    fun getLastUpdateCheckEpochMs(): Long? =
        preferences().getLong(lastUpdateCheckKey, -1L).takeIf { it >= 0L }

    fun setLastUpdateCheckEpochMs(epochMs: Long) {
        preferences().edit().putLong(lastUpdateCheckKey, epochMs).apply()
    }

    fun deleteDownloadedUpdate(path: String) {
        // Defense in depth: only ever delete inside cacheDir/updates.
        val file = confinedUpdateFile(path) ?: return
        if (verifiedUpdatePath == file.canonicalPath) {
            verifiedUpdatePath = null
            verifiedUpdateDigestSha256 = null
        }
        file.delete()
    }

    private fun updatesDir(): File = File(requireContext().cacheDir, "updates")

    /** Canonical .apk file directly under updatesDir(), or null. */
    private fun confinedUpdateFile(path: String): File? {
        val dir = updatesDir().canonicalFile
        val file = File(path).canonicalFile
        if (file.parentFile != dir) return null
        if (!file.extension.equals("apk", ignoreCase = true)) return null
        return file
    }

    // See desktop actual: verified size+digest bound to the downloaded
    // file, re-checked at install (TOCTOU / never-verified path).
    @Volatile
    private var verifiedUpdatePath: String? = null
    @Volatile
    private var verifiedUpdateSizeBytes: Long = -1L
    @Volatile
    private var verifiedUpdateDigestSha256: String? = null

    suspend fun downloadUpdateAsset(
        assetUrl: String,
        assetName: String,
        expectedSizeBytes: Long?,
        expectedDigestSha256: String?,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ): Result<String> = withContext(Dispatchers.IO) {
        // Integrity gate, fail closed: the returned file is executed /
        // handed to an installer, so anything unverifiable is refused --
        // non-HTTPS/non-GitHub URL, absent or malformed published SHA-256
        // digest, or absent/implausible size. GitHub publishes size and
        // digest for release assets; a response without them is not a
        // release this updater will install (no HTTPS-only fallback).
        val source = AppUpdaterPlatform.releaseSource
        if (!UpdateAssetUrlValidator.isTrustedDownloadUrl(assetUrl, source.owner, source.repo) ||
            expectedDigestSha256.isNullOrBlank() ||
            expectedSizeBytes == null || expectedSizeBytes <= 0L ||
            expectedSizeBytes > maxUpdateDownloadBytes
        ) {
            return@withContext Result.failure(
                IllegalStateException(runBlocking { getString(Res.string.updates_untrusted_url) }),
            )
        }
        verifiedUpdatePath = null
        verifiedUpdateDigestSha256 = null
        // Gate above guarantees both; bind non-null locals for the rest.
        val requiredSizeBytes = expectedSizeBytes!!
        val requiredDigestSha256 = expectedDigestSha256!!
        val sanitized = assetName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val safeName = if (sanitized.endsWith(".apk", ignoreCase = true)) sanitized else "$sanitized.apk"
        val destination = File(updatesDir(), safeName)
        val tempFile = File(updatesDir(), "$safeName.part")
        destination.parentFile?.mkdirs()
        tempFile.delete()

        val request = Request.Builder().url(assetUrl).build()
        val call = httpClient.newCall(request)
        // Overall deadline scaled to size: the per-read timeout alone lets
        // a slow-drip body (a chunk just under every read timeout) hold
        // the download -- and the banner -- indefinitely.
        call.timeout().timeout(
            updateDownloadCallTimeoutMs(requiredSizeBytes),
            TimeUnit.MILLISECONDS,
        )
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) call.cancel()
        }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    error(runBlocking { getString(Res.string.updates_download_failed_http, response.code) })
                }
                if (!UpdateAssetUrlValidator.isTrustedDownloadUrl(response.request.url.toString(), source.owner, source.repo)) {
                    error(runBlocking { getString(Res.string.updates_untrusted_url) })
                }
                val body = response.body
                    ?: error(runBlocking { getString(Res.string.updates_empty_download_body) })
                val contentLength = body.contentLength().takeIf { it > 0L }
                // Size is required metadata (gate above), so the ceiling
                // is exact, not an unknown-size allowance.
                val totalBytes = requiredSizeBytes
                // Hard ceiling enforced *during* the read: a chunked or
                // lying-length body must not fill the disk before the
                // post-download size check gets a chance to fire.
                val maxDownloadBytes = requiredSizeBytes
                val digest = MessageDigest.getInstance("SHA-256")
                var downloadedBytes = 0L
                var lastProgressAtMs = 0L
                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            if (downloadedBytes + read > maxDownloadBytes) {
                                error(runBlocking { getString(Res.string.updates_integrity_failed) })
                            }
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloadedBytes += read.toLong()
                            val nowMs = System.nanoTime() / 1_000_000L
                            if (nowMs - lastProgressAtMs >= 100L ||
                                downloadedBytes >= totalBytes
                            ) {
                                lastProgressAtMs = nowMs
                                onProgress(downloadedBytes, totalBytes)
                            }
                        }
                        output.flush()
                        output.fd.sync()
                    }
                }
                val sizeMismatch = (contentLength != null && downloadedBytes != contentLength) ||
                    downloadedBytes != requiredSizeBytes
                val actualDigest = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
                val digestMismatch =
                    !actualDigest.equals(requiredDigestSha256, ignoreCase = true)
                if (sizeMismatch || digestMismatch) {
                    error(runBlocking { getString(Res.string.updates_integrity_failed) })
                }
            }
            destination.delete()
            if (!tempFile.renameTo(destination)) {
                tempFile.copyTo(destination, overwrite = true)
                tempFile.delete()
            }
            verifiedUpdatePath = destination.canonicalPath
            verifiedUpdateSizeBytes = requiredSizeBytes
            verifiedUpdateDigestSha256 = requiredDigestSha256
            Result.success(destination.absolutePath)
        } catch (error: CancellationException) {
            tempFile.delete()
            throw error
        } catch (error: Exception) {
            tempFile.delete()
            if (call.isCanceled()) throw CancellationException("Update download cancelled")
            Result.failure(error)
        } finally {
            cancelHandle?.dispose()
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        val context = appContext ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                context.packageManager.canRequestPackageInstalls()
            } catch (_: SecurityException) {
            
                true
            }
        } else {
            true
        }
    }

    fun openUnknownSourcesSettings() {
        val context = appContext ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun installDownloadedUpdate(path: String): Result<Unit> = runCatching {
        val context = requireContext()
        val apkFile = confinedUpdateFile(path)
            ?: error(runBlocking { getString(Res.string.updates_downloaded_file_missing) })
        check(apkFile.exists()) { runBlocking { getString(Res.string.updates_downloaded_file_missing) } }
        if (!isVerifiedUpdateFile(apkFile)) {
            error(runBlocking { getString(Res.string.updates_integrity_failed) })
        }

        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )

        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(apkUri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        context.startActivity(intent)
    }

    private fun isVerifiedUpdateFile(file: File): Boolean {
        val expectedDigest = verifiedUpdateDigestSha256 ?: return false
        if (verifiedUpdatePath != file.canonicalPath) return false
        if (file.length() != verifiedUpdateSizeBytes) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
        return actual.equals(expectedDigest, ignoreCase = true)
    }

    private fun preferences() = requireContext().getSharedPreferences(preferencesName, Context.MODE_PRIVATE)

    private fun requireContext(): Context =
        requireNotNull(appContext) { "AndroidAppUpdaterPlatform.initialize must be called before use." }
}
