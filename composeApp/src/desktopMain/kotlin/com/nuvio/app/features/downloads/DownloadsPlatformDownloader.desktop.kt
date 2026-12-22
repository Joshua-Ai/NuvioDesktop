package com.nuvio.app.features.downloads

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.ui.NuvioToastController
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.downloads_error_cannot_write_location
import nuvio.composeapp.generated.resources.download_failed
import nuvio.composeapp.generated.resources.downloads_error_connection_closed
import nuvio.composeapp.generated.resources.downloads_error_connection_lost
import nuvio.composeapp.generated.resources.downloads_error_http_failed
import nuvio.composeapp.generated.resources.downloads_error_inconsistent_length
import nuvio.composeapp.generated.resources.downloads_error_invalid_file_name
import nuvio.composeapp.generated.resources.downloads_error_more_bytes_than_expected
import nuvio.composeapp.generated.resources.downloads_error_no_total_size
import nuvio.composeapp.generated.resources.downloads_error_not_enough_storage
import nuvio.composeapp.generated.resources.downloads_error_replace_existing_failed
import nuvio.composeapp.generated.resources.downloads_error_source_link_expired
import nuvio.composeapp.generated.resources.downloads_error_source_changed
import nuvio.composeapp.generated.resources.downloads_error_unsupported_format
import nuvio.composeapp.generated.resources.downloads_error_unusable_byte_range
import org.jetbrains.compose.resources.getString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.awt.Desktop
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.time.Duration
import kotlin.io.path.createDirectories

private val desktopDownloadHttpClient: HttpClient = HttpClient.newBuilder()
    .connectTimeout(Duration.ofSeconds(60))
    .followRedirects(HttpClient.Redirect.NORMAL)
    .build()

internal actual object DownloadsPlatformDownloader {
    // Transfers write to a .part file and resume with a Range request, so
    // cancelling and restarting a running transfer keeps its bytes.
    actual val restartKeepsProgress: Boolean = true

    private val defaultDownloadsDir: File
        get() = File(DesktopStorage.rootDir.resolve("downloads").also { it.createDirectories() }.toUri())

    // Live transfers by destination file name. Cancelling a job is
    // asynchronous and the .part file stays open until the coroutine unwinds,
    // so deletion on cancel is deferred to the transfer itself (see
    // removePartialFile) instead of racing the writer.
    private val activeTransfers = mutableMapOf<String, MutableList<ActiveTransfer>>()

    private class ActiveTransfer(parentJob: Job) {
        // The launch job itself, assigned in start(): a bare
        // SupervisorJob never completes, which made job.isCompleted
        // false for finished transfers (removePartialFile then
        // reported a failed .part as gone) and previous?.job?.join()
        // able to hang forever on same-file restart (N-T2).
        @Volatile var job: Job = parentJob
        @Volatile var discardPartial: Boolean = false
        @Volatile var tempFile: File? = null
        @Volatile var destination: File? = null
    }

    /** The user-chosen download directory, stored as a plain absolute path. */
    private fun customDownloadsDir(): File? {
        DownloadsSettingsRepository.ensureLoaded()
        // Verbatim (no trim: a space-padded directory name is legal)
        // and absolute only: a relative stored path would resolve
        // against the process working directory and escape confinement
        // expectations.
        val location = DownloadsSettingsRepository.downloadLocationUri.value
            ?.takeIf { it.isNotBlank() }
            ?: return null
        return location.toLocalFileOrNull()?.takeIf { it.isAbsolute }
    }

    /**
     * Current custom directory, the default, and any previous custom ones.
     * Changing the download location must not strand partials/completed
     * files in the previous directory: cleanup and lookup search all of
     * them, while a running transfer keeps writing to the directory it
     * started in (captured in start()) and queued transfers pick up the
     * new location when they run.
     */
    private fun candidateDownloadsDirs(): List<File> {
        val known = DownloadsStorage.loadKnownDownloadDirs().mapNotNull { it.toLocalFileOrNull() }
        return (listOfNotNull(customDownloadsDir(), defaultDownloadsDir) + known)
            .distinctBy { it.absolutePath }
    }

    /** Candidate dirs across every profile (sign-out cleanup, confinement). */
    internal fun candidateDownloadsDirsAllProfiles(): List<File> {
        val remembered = DownloadsStorage.loadAllRememberedDownloadDirs()
            .mapNotNull { it.toLocalFileOrNull() }
        return (listOf(defaultDownloadsDir) + remembered)
            .distinctBy { it.absolutePath }
    }

    /**
     * Path confinement: a stored file name is only ever a bare name inside
     * a download directory. Names from a tampered/restored payload such as
     * `../../Documents/x` or an absolute path must not turn resume-write
     * or delete into an operation outside the download dirs.
     */
    internal fun confinedFile(directory: File, fileName: String): File? {
        if (!isBareDownloadFileName(fileName)) return null
        return confinedChild(directory, fileName)
    }

    /**
     * The `.part` file for [destinationFileName]. This cannot go through
     * [confinedFile]: a destination name ending in `.part` is rejected
     * there (it would collide with another download's partial), so
     * validating the already-suffixed name rejected every transfer.
     * Validate the destination name, then confine the suffixed child.
     */
    internal fun confinedPartialFile(directory: File, destinationFileName: String): File? {
        if (!isBareDownloadFileName(destinationFileName)) return null
        return confinedChild(directory, "$destinationFileName.part")
    }

    private fun confinedChild(directory: File, fileName: String): File? {
        val candidate = File(directory, fileName)
        val parent = runCatching { candidate.canonicalFile.parentFile }.getOrNull() ?: return null
        val root = runCatching { directory.canonicalFile }.getOrNull() ?: return null
        return candidate.takeIf { parent == root }
    }

    private fun confinedExistingFile(file: File, directories: List<File>): File? {
        if (Files.isSymbolicLink(file.toPath())) return null
        val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return null
        if (!canonical.isFile) return null
        val parent = canonical.parentFile ?: return null
        val roots = directories.mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
        return canonical.takeIf { parent in roots }
    }

    private val downloadsDir: File
        get() = customDownloadsDir()?.takeIf { it.isDirectory } ?: defaultDownloadsDir

    /**
     * Directory a new transfer writes to. A custom location that cannot be
     * created or written to falls back to the default directory and surfaces
     * an error toast, rather than failing every download.
     */
    private fun writableDownloadsDir(): File {
        val custom = customDownloadsDir() ?: return defaultDownloadsDir
        val writable = runCatching {
            // Never silently recreate a missing custom directory: an
            // unplugged drive / deleted folder would reappear empty on
            // the system volume while Settings still shows the custom
            // path. Fall back to default with the toast instead.
            if (!custom.isDirectory || !custom.canWrite()) return@runCatching false
            // canWrite() is unreliable on some filesystems; probe with a
            // uniquely named temp file so a pre-existing user file with a
            // predictable probe name is never truncated or deleted.
            val probe = Files.createTempFile(custom.toPath(), ".nuvio-write-test-", ".tmp").toFile()
            try {
                probe.writeBytes(ByteArray(0))
            } finally {
                probe.delete()
            }
            true
        }.getOrDefault(false)
        if (writable) return custom
        runCatching {
            NuvioToastController.show(
                runBlocking { getString(Res.string.downloads_error_cannot_write_location) },
            )
        }
        return defaultDownloadsDir
    }

    // Downloading items stay Downloading across a restart: the repository's
    // queue policy keeps as many as the concurrency limits allow (resuming
    // from their .part files) and queues the rest.
    actual fun restoreItem(item: DownloadItem): DownloadItem = item

    // No live transfer exists for a restored item on desktop, so there is
    // nothing to pause; its .part file stays for a later resume.
    actual fun pauseRestoredItem(item: DownloadItem) = Unit

    actual fun clearUnfinishedTransfers() {
        val active = synchronized(activeTransfers) { activeTransfers.values.flatten() }
            .filter { !it.job.isCompleted }
        // Running transfers delete their own .part once their streams close;
        // deleting it underneath the writer fails on Windows and unlinks the
        // file being written on POSIX.
        active.forEach { transfer ->
            transfer.discardPartial = true
            transfer.job.cancel()
        }
        val activePartials = active.mapNotNullTo(mutableSetOf()) { it.tempFile?.absolutePath }
        // Only partials belonging to known unfinished records (any profile)
        // are removed. Globbing *.part in a user-chosen shared folder would
        // delete other apps' partials, and completed downloads must survive
        // sign-out, so nothing else here is touched.
        val allItems = DownloadsStorage.loadAllDownloadItems()
        // A name a completed record (any profile) also uses keeps its
        // partial/subtitles: sign-out must not delete completed
        // downloads or their sidecars.
        val completedNames = allItems
            .filter { it.status == DownloadStatus.Completed }
            .mapTo(mutableSetOf()) { it.fileName }
        val unfinishedNames = allItems
            .filter { it.status != DownloadStatus.Completed && it.fileName !in completedNames }
            .map { it.fileName }
            .distinct()
        val directories = candidateDownloadsDirsAllProfiles()
        unfinishedNames.forEach { fileName ->
            directories.forEach { directory ->
                val partial = confinedPartialFile(directory, fileName) ?: return@forEach
                if (partial.absolutePath !in activePartials) {
                    deletePartialAndSidecar(partial)
                    // Prepared subtitles belong to the unfinished record;
                    // leaving <file>.subtitles behind orphans them (C1).
                    removeSubtitleDirectory(directory, fileName)
                }
            }
        }
    }

    actual fun start(
        request: DownloadPlatformRequest,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
        onFailure: (message: String) -> Unit,
        onPaused: () -> Unit,
        onQueued: () -> Unit,
    ): DownloadsTaskHandle {
        // Queuing is handled by DownloadsRepository's queue policy on desktop;
        // a started transfer never reports itself queued, so onQueued is unused.
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        val transfer = ActiveTransfer(job)
        // A previous transfer for the same file may still be unwinding after
        // a pause/cancel; writing to its .part file concurrently would
        // interleave bytes, so this transfer waits for it to stop first.
        val previous = synchronized(activeTransfers) {
            val transfers = activeTransfers.getOrPut(request.destinationFileName) { mutableListOf() }
            val last = transfers.lastOrNull()
            transfers += transfer
            last
        }

        transfer.job = scope.launch {
            try {
                previous?.job?.join()
                // The directory is captured once, here: changing the download
                // location mid-download neither restarts nor moves a running
                // transfer, and its retries keep resuming the same .part file.
                // A queued/paused transfer starting after a change uses the
                // new location, adopting any partial left in the old one.
                val directory = directoryForNewTransfer(request.destinationFileName)
                val destination = confinedFile(directory, request.destinationFileName)
                val tempFile = confinedPartialFile(directory, request.destinationFileName)
                if (destination == null || tempFile == null) {
                    onFailure(getString(Res.string.downloads_error_invalid_file_name))
                    return@launch
                }
                transfer.destination = destination
                transfer.tempFile = tempFile
                currentCoroutineContext().ensureActive()
                // Downloaded subtitles (subtitles-final C1): desktop never
                // called DownloadSubtitles.prepare, so no .subtitles
                // manifest was ever written and downloaded playback had no
                // external subtitles. Fetch beside the transfer (Android/
                // iOS prepare up front; overlapping avoids delaying the
                // video or holding the queue slot on subtitle HTTP) and
                // join before onSuccess so the record only completes once
                // its subtitles are on disk. A subtitle failure must not
                // fail the video; an incomplete manifest is retried on the
                // next prepare instead of being marked complete.
                val subtitlesJob = async {
                    try {
                        DownloadSubtitles.prepare(request.item, destination.toURI().toString())
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Throwable) {
                        // Best-effort: the video download stands on its own.
                    }
                }

                // Dropped connections are retried in place (resuming from the .part file) with backoff.
                // The retry budget resets whenever an attempt makes progress, so long downloads survive
                // periodic disconnects and only fail after repeated attempts that receive nothing.
                var failedAttemptsWithoutProgress = 0
                var unknownTotalAttempts = 0
                while (true) {
                    val bytesBeforeAttempt = tempFile.partialLength()
                    try {
                        val source = request.item.torrentSource
                        val totalBytes = if (source == null) {
                            transferToTempFile(request, tempFile, onProgress)
                        } else {
                            transferFromTorrentStream(request.item, source, tempFile::partialLength) { streamUrl ->
                                val localRequest = DownloadPlatformRequest(
                                    request.item.copy(sourceUrl = streamUrl, sourceHeaders = emptyMap()),
                                )
                                transferToTempFile(localRequest, tempFile, onProgress)
                            }
                        }

                        finalizeDownload(tempFile, destination)
                        subtitlesJob.await()

                        val finalSize = destination.length()
                        onSuccess(destination.toURI().toString(), totalBytes ?: finalSize)
                        return@launch
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: IOException) {
                        // A full disk does not heal by retrying: fail at once
                        // and keep the .part file so the download can resume
                        // once space is freed, instead of burning the retry
                        // budget (and re-requesting bytes) for minutes.
                        if (error.isDiskFull()) {
                            onFailure(getString(Res.string.downloads_error_not_enough_storage))
                            return@launch
                        }
                        if (error is UnknownTotalSizeException) {
                            // A complete-but-unverifiable body: one
                            // Range retry usually reveals the total
                            // (206/416). Beyond that, re-downloading
                            // the whole file per attempt (with the
                            // progress reset below) looped ~forever;
                            // fail terminally and keep the .part.
                            unknownTotalAttempts++
                            if (unknownTotalAttempts > MaxUnknownTotalAttempts) {
                                onFailure(error.message ?: getString(Res.string.download_failed))
                                return@launch
                            }
                            delay(retryDelayMs(unknownTotalAttempts))
                            continue
                        }
                        // Only substantial progress resets the budget: a
                        // server dripping a byte per timeout cycle would
                        // otherwise hold the (perf-mode single) queue slot
                        // forever.
                        if (tempFile.partialLength() - bytesBeforeAttempt >= MinProgressToResetRetriesBytes) {
                            failedAttemptsWithoutProgress = 0
                        }
                        failedAttemptsWithoutProgress++
                        if (failedAttemptsWithoutProgress > MaxTransientRetries) {
                            onFailure(error.message?.takeIf { it.isNotBlank() && it != "closed" } ?: getString(Res.string.downloads_error_connection_lost))
                            return@launch
                        }
                        // Honour Retry-After (429/503) when the server
                        // asks for a longer wait than our backoff.
                        val retryAfterMs = (error as? TransientHttpException)?.retryAfterMs ?: 0L
                        delay(maxOf(retryDelayMs(failedAttemptsWithoutProgress), retryAfterMs))
                    } catch (error: Throwable) {
                        onFailure(error.message ?: getString(Res.string.download_failed))
                        return@launch
                    }
                }
            } finally {
                // Streams are closed by now, so a discarded download (cancel,
                // replace, sign-out wipe) can actually delete its .part file
                // here; deleting it from removePartialFile while the writer
                // still had it open left it behind on Windows. A plain pause
                // does not set discardPartial and keeps the partial for resume.
                // The destination goes too: it may have been finalized just
                // as the cancel landed, after removeFile already ran.
                if (transfer.discardPartial) {
                    transfer.tempFile?.let { deleteWithRetry(it); deleteSidecar(it) }
                    transfer.destination?.let { destination ->
                        deleteWithRetry(destination)
                        destination.parentFile?.let { removeSubtitleDirectory(it, destination.name) }
                    }
                }
            }
        }
        // invokeOnCompletion returns a DisposableHandle, not the Job, so
        // it cannot be chained onto the transfer.job assignment. Register
        // it on the job instead (it still fires immediately if the job
        // already completed).
        transfer.job.invokeOnCompletion { error ->
            synchronized(activeTransfers) {
                val transfers = activeTransfers[request.destinationFileName]
                transfers?.remove(transfer)
                if (transfers.isNullOrEmpty()) activeTransfers.remove(request.destinationFileName)
            }
            if (error is CancellationException) onPaused()
        }

        return DesktopDownloadsTaskHandle(job)
    }

    /**
     * Directory a starting transfer writes to: the current download location,
     * unless a partial from before a location change cannot be moved there,
     * in which case the transfer resumes in place rather than restarting
     * from zero or appending to a truncated copy.
     */
    private fun directoryForNewTransfer(destinationFileName: String): File {
        val chosen = writableDownloadsDir()
        val chosenPartial = confinedPartialFile(chosen, destinationFileName) ?: return chosen
        if (chosenPartial.exists()) return chosen
        val orphanPartial = candidateDownloadsDirs()
            .filter { it.absolutePath != chosen.absolutePath }
            .mapNotNull { confinedPartialFile(it, destinationFileName) }
            .firstOrNull { it.isFile && !Files.isSymbolicLink(it.toPath()) }
            ?: return chosen
        return if (movePartial(orphanPartial, chosenPartial)) {
            chosen
        } else {
            orphanPartial.parentFile ?: chosen
        }
    }

    private fun movePartial(source: File, target: File): Boolean {
        if (runCatching { source.renameTo(target) }.getOrDefault(false)) {
            moveSidecar(source, target)
            return true
        }
        // Cross-volume move: copy, verify, then drop the original. A failed
        // copy (e.g. the new location's disk is full) removes the truncated
        // copy so a later resume never appends to it as if it were the
        // original partial, and the caller resumes from the untouched source.
        val copied = runCatching {
            source.copyTo(target, overwrite = false)
            target.length() == source.length()
        }.getOrDefault(false)
        if (!copied) {
            runCatching { target.delete() }
            return false
        }
        runCatching { source.delete() }
        moveSidecar(source, target)
        return true
    }

    /**
     * Renames the completed .part file into place, copying across volumes if
     * needed. A failed copy deletes the truncated destination and keeps the
     * .part file, so a retry finalizes again instead of re-downloading or
     * leaving a corrupt file that looks completed.
     */
    private fun finalizeDownload(tempFile: File, destination: File) {
        // Atomic replace where the filesystem allows it: the old
        // completed file survives until the new one is in place.
        val sameVolume = runCatching {
            Files.getFileStore(tempFile.absoluteFile.parentFile.toPath()) ==
                Files.getFileStore(destination.absoluteFile.parentFile.toPath())
        }.getOrDefault(false)
        if (sameVolume && runCatching {
                Files.move(
                    tempFile.toPath(), destination.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            }.isSuccess
        ) {
            deleteSidecar(tempFile)
            return
        }
        // Windows cannot replace a locked (e.g. still-playing)
        // destination. Move the old file aside instead of deleting it
        // first: if the rename/copy then fails, restore it so a failed
        // replacement never destroys the previous completed download.
        var backup: File? = null
        if (destination.exists() || Files.isSymbolicLink(destination.toPath())) {
            // Unique backup name: never delete a pre-existing user
            // file that happens to share a predictable suffix.
            val candidate = File(
                destination.parentFile,
                destination.name + ".replaced-" + System.nanoTime(),
            )
            if (!destination.renameTo(candidate)) {
                throw IOException(runBlocking { getString(Res.string.downloads_error_replace_existing_failed) })
            }
            backup = candidate
        }
        try {
            if (!tempFile.renameTo(destination)) {
                tempFile.copyTo(destination, overwrite = false)
                tempFile.delete()
            }
        } catch (error: IOException) {
            runCatching { destination.delete() }
            backup?.let { runCatching { it.renameTo(destination) } }
            throw error
        }
        backup?.let { deleteWithRetry(it) }
        deleteSidecar(tempFile)
    }

    actual fun removeFile(localFileUri: String?): Boolean {
        if (localFileUri.isNullOrBlank()) return false
        val file = localFileUri.toLocalFileOrNull() ?: return false
        // Confinement: only a regular file directly inside a known
        // download directory may be deleted, whatever a stored URI says.
        // A false result therefore means "not deleted" (locked on Windows,
        // or outside the download dirs) and callers keep the record.
        val directories = candidateDownloadsDirsAllProfiles()
        if (Files.isSymbolicLink(file.toPath())) {
            // Delete the link itself (never its target) when it sits
            // directly in a known download directory; otherwise the
            // record was undeletable forever.
            val parent = runCatching { file.absoluteFile.parentFile?.canonicalFile }.getOrNull()
            val roots = directories.mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
            if (parent == null || parent !in roots) return false
            val deleted = deleteWithRetry(file)
            if (deleted) removeSubtitleDirectory(parent, file.name)
            return deleted
        }
        val confined = confinedExistingFile(file, directories)
        if (confined == null) {
            if (file.exists()) return false
            // Video already gone: still drop its orphaned subtitles, but
            // only inside a known download directory.
            val parent = runCatching { file.absoluteFile.parentFile?.canonicalFile }.getOrNull()
            if (parent != null &&
                directories.any { runCatching { it.canonicalFile }.getOrNull() == parent }
            ) {
                removeSubtitleDirectory(parent, file.name)
            }
            return true
        }
        val deleted = deleteWithRetry(confined)
        if (deleted) {
            // The <file>.subtitles manifest/tracks are part of the
            // download; deleting only the video orphaned them (C1).
            confined.parentFile?.let { removeSubtitleDirectory(it, confined.name) }
        }
        return deleted
    }

    /**
     * Removes `<fileName>.subtitles/` inside a known download [directory].
     * Never while the video itself still exists there: a same-named
     * completed download (another profile/directory) keeps its subtitles.
     */
    private fun removeSubtitleDirectory(directory: File, fileName: String) {
        if (!isBareDownloadFileName(fileName)) return
        val video = confinedFile(directory, fileName) ?: return
        if (video.isFile) return
        runCatching { DownloadSubtitleStorage(video.toURI().toString()).remove() }
    }

    actual fun removePartialFile(destinationFileName: String): Boolean =
        removePartialFileFrom(candidateDownloadsDirs(), destinationFileName)

    /** [removePartialFile] against an explicit directory set (per-profile cleanup). */
    internal fun removePartialFileFrom(directories: List<File>, destinationFileName: String): Boolean {
        if (!isBareDownloadFileName(destinationFileName)) return false
        // The partial may live in the current, a previous, or the default
        // directory, depending on where the transfer started.
        val active = synchronized(activeTransfers) {
            activeTransfers[destinationFileName]?.toList().orEmpty()
        }.filter { !it.job.isCompleted }
        if (active.isNotEmpty()) {
            // Still writing (or unwinding after a pause): mark every live
            // transfer for this file to delete its partial once its streams
            // close, and stop it. Deleting the open file here would fail on
            // Windows and unlink the writer's file on POSIX. Partials in
            // other directories are stale and can go now.
            active.forEach { transfer ->
                transfer.discardPartial = true
                transfer.job.cancel()
            }
            val activePartials = active.mapNotNullTo(mutableSetOf()) { it.tempFile?.absolutePath }
            return directories.all { directory ->
                val tempFile = confinedPartialFile(directory, destinationFileName)
                    ?: return@all false
                // The active transfer's own subtitle directory is removed
                // by its discard cleanup once prepare has unwound; stale
                // directories' subtitles can go now.
                if (tempFile.absolutePath !in activePartials) {
                    removeSubtitleDirectory(directory, destinationFileName)
                }
                tempFile.absolutePath in activePartials || deletePartialAndSidecar(tempFile)
            }
        }
        return directories.all { directory ->
            val tempFile = confinedPartialFile(directory, destinationFileName)
                ?: return@all false
            val deleted = deletePartialAndSidecar(tempFile)
            if (deleted) removeSubtitleDirectory(directory, destinationFileName)
            deleted
        }
    }

    actual fun resolveLocalFileUri(localFileUri: String?, destinationFileName: String): String? {
        val directories = candidateDownloadsDirsAllProfiles()
        localFileUri
            ?.toLocalFileOrNull()
            ?.let { confinedExistingFile(it, directories) }
            ?.let { return it.toURI().toString() }

        val fileName = destinationFileName.takeIf { isBareDownloadFileName(it) }
            ?: localFileUri?.toLocalFileOrNull()?.name?.takeIf { isBareDownloadFileName(it) }
            ?: return null
        // Completed files keep their absolute URI, but fall back to every
        // directory downloads have used so a location change does not make
        // an older download unplayable if its URI was lost.
        return directories
            .firstNotNullOfOrNull { directory ->
                confinedFile(directory, fileName)
                    ?.let { confinedExistingFile(it, listOf(directory)) }
                    ?.toURI()?.toString()
            }
    }

    actual fun openDownloadsDirectory(): Boolean {
        val directory = downloadsDir
        val desktop = runCatching { Desktop.getDesktop() }.getOrNull()

        if (desktop != null && Desktop.isDesktopSupported() && desktop.isSupported(Desktop.Action.OPEN)) {
            val opened = runCatching { desktop.open(directory) }.isSuccess
            if (opened) return true
        }

        return openDirectoryWithPlatformCommand(directory)
    }

    /** Downloads into [tempFile], resuming from its current length when possible. Returns the total size if known. */
    private suspend fun transferToTempFile(
        request: DownloadPlatformRequest,
        tempFile: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ): Long? {
        // Never append through a symlink: the link target could be any
        // file on disk. Drop the link itself and start fresh.
        if (Files.isSymbolicLink(tempFile.toPath())) {
            tempFile.delete()
            deleteSidecar(tempFile)
        }
        var resumeFromBytes = tempFile.partialLength()
        // Resume is only safe against the same resource the partial came
        // from. The sidecar written with the first response records its
        // validators; a partial without one (legacy, or copied in) cannot
        // be verified and restarts instead of risking head-of-A + tail-of-B
        // corruption when the URL now serves a different encode.
        var validator = if (resumeFromBytes > 0L) readValidatorSidecar(tempFile) else null
        if (resumeFromBytes > 0L && (validator == null || !validator.matchesIdentity(request))) {
            deletePartialAndSidecar(tempFile)
            resumeFromBytes = 0L
            validator = null
        }
        var response = sendDownloadRequest(
            request,
            resumeFromBytes.takeIf { it > 0L },
            validator?.ifRangeValue(),
        )

        if (resumeFromBytes > 0L && response.statusCode() == 416) {
            // Range not satisfiable. If the partial already holds every byte
            // (the app died after the last write but before the rename), it
            // is complete: finalize it instead of discarding and
            // re-downloading the whole file. Length alone is not proof —
            // the validator must also match this response.
            val total = parseContentRangeTotal(
                response.headers().firstValue("Content-Range").orElse(null),
            )
            val validatorMatches = validator?.matchesResponse(response, total) == true
            response.body().close()
            if (total != null && resumeFromBytes == total && validatorMatches) {
                onProgress(total, total)
                return total
            }
            deletePartialAndSidecar(tempFile)
            resumeFromBytes = 0L
            validator = null
            response = sendDownloadRequest(request, null, null)
        } else if (resumeFromBytes > 0L && response.statusCode() == 206 &&
            (response.contentRange()?.start != resumeFromBytes ||
                validator?.matchesResponse(response, response.contentRange()?.total) != true)
        ) {
            // Wrong range start, or the resource changed under the same URL
            // despite If-Range (servers may ignore it): restart clean.
            response.body().close()
            deletePartialAndSidecar(tempFile)
            resumeFromBytes = 0L
            validator = null
            response = sendDownloadRequest(request, null, null)
        }

        val statusCode = response.statusCode()
        // For any partial-content response the declared range bounds how
        // many bytes may be appended; writing past it would corrupt the
        // file even if the total size is unknown.
        val rangeEndExclusive = if (statusCode == 206) {
            val range = response.contentRange()
            if (range == null || range.start != resumeFromBytes ||
                (resumeFromBytes == 0L && range.total == null)
            ) {
                response.body().close()
                error(getString(Res.string.downloads_error_unusable_byte_range))
            }
            range.end + 1L
        } else {
            null
        }
        if (statusCode !in 200..299) {
            val retryAfterMs = parseRetryAfterMs(
                response.headers().firstValue("Retry-After").orElse(null),
                System.currentTimeMillis(),
            )
            response.body().close()
            when {
                // Signed debrid/CDN URLs expire: terminal here, but
                // the message tells the user a retry fetches a fresh
                // link (DownloadsRepository re-resolves on retry, M8)
                // instead of a bare HTTP code. The .part is kept.
                statusCode == 401 || statusCode == 403 || statusCode == 410 ->
                    error(getString(Res.string.downloads_error_source_link_expired))
                statusCode == 408 || statusCode == 429 || statusCode in 500..599 ->
                    throw TransientHttpException(
                        getString(Res.string.downloads_error_http_failed, statusCode),
                        retryAfterMs,
                    )
                else -> error(getString(Res.string.downloads_error_http_failed, statusCode))
            }
        }
        // A playlist or an HTML login/captcha page must not be saved as a
        // video file just because the URL had no telling suffix.
        val contentType = response.headers().firstValue("Content-Type").orElse("")
            .substringBefore(';').trim().lowercase()
        if (contentType == "text/html" || contentType == "application/vnd.apple.mpegurl" ||
            contentType == "application/x-mpegurl" || contentType == "application/dash+xml"
        ) {
            response.body().close()
            // Keep the .part: a transient login/captcha/playlist page
            // must not destroy resume progress (the validator sidecar
            // still guards the next resume).
            error(getString(Res.string.downloads_error_unsupported_format, contentType))
        }

        val isPartialResume = statusCode == 206 && resumeFromBytes > 0L
        val appendToTemp = isPartialResume
        val startingBytes = if (appendToTemp) resumeFromBytes else 0L
        if (!appendToTemp && tempFile.exists()) {
            // 200 (Range/If-Range not honored) restarts from zero.
            deletePartialAndSidecar(tempFile)
        }

        val contentLength = response.headers().firstValue("Content-Length").orElse(null)?.toLongOrNull()
        val range = if (statusCode == 206) response.contentRange() else null
        if (range != null && contentLength != null && contentLength != range.end - range.start + 1L) {
            response.body().close()
            throw IOException(getString(Res.string.downloads_error_inconsistent_length))
        }
        val totalBytes = resolveTotalBytes(
            startingBytes = startingBytes,
            isPartialResume = isPartialResume,
            contentRangeHeader = response.headers().firstValue("Content-Range").orElse(null),
            contentLength = contentLength,
        ) ?: validator?.totalBytes?.takeIf { appendToTemp }
        if (totalBytes != null && validator?.totalBytes != null && appendToTemp &&
            totalBytes != validator.totalBytes
        ) {
            response.body().close()
            deletePartialAndSidecar(tempFile)
            throw IOException(getString(Res.string.downloads_error_source_changed))
        }
        // Record this resource's validators beside the partial before any
        // bytes land, so a later resume can prove it is the same resource.
        writeValidatorSidecar(
            tempFile,
            DownloadValidator(
                etag = response.headers().firstValue("ETag").orElse(null)?.trim()?.takeIf { it.isNotEmpty() }
                    ?: validator?.etag,
                lastModified = response.headers().firstValue("Last-Modified").orElse(null)?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: validator?.lastModified,
                totalBytes = totalBytes,
                identity = downloadIdentity(request),
            ),
        )
        // Fail before transferring gigabytes that cannot fit. Only the
        // remaining bytes need space; what is already in the .part file is
        // on disk. usableSpace is 0 when it cannot be determined, which is
        // not treated as full here (a write error still fails fast below).
        if (totalBytes != null && totalBytes > startingBytes) {
            val usableBytes = tempFile.absoluteFile.parentFile?.usableSpace ?: 0L
            if (usableBytes in 1 until totalBytes - startingBytes) {
                response.body().close()
                throw DiskFullException(
                    "Not enough storage space: need ${totalBytes - startingBytes} bytes, have $usableBytes",
                )
            }
        }
        var downloadedBytes = startingBytes
        // A resume reports its starting bytes at once. A fresh transfer
        // instead reports its first received bytes (below): an initial
        // 0-byte report followed by the 1s cadence left "has it started"
        // unobservable for a stream that stalls after its first chunk.
        if (startingBytes > 0L) onProgress(downloadedBytes, totalBytes)
        var lastProgressAtNanos = System.nanoTime()
        var reportedFirstChunk = false

        response.body().use { input ->
            // 256 KiB buffered writes (C10): the old 8 KiB unbuffered loop
            // issued a write syscall per network chunk, which on eMMC
            // beside playback is pure contention. The raw stream is kept
            // for the fd sync before finalize.
            val rawOutput = FileOutputStream(tempFile, appendToTemp)
            BufferedOutputStream(rawOutput, DownloadWriteBufferBytes).use { output ->
                val buffer = ByteArray(DownloadReadBufferBytes)
                // Polite rate cap beside playback (C10), re-read per chunk
                // so it engages when playback starts and lifts when it ends
                // without restarting the transfer. Also covers torrent
                // downloads, which read from the local engine stream here.
                var throttleWindowStartNanos = System.nanoTime()
                var throttleWindowBytes = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = runInterruptible { input.read(buffer) }
                    if (read <= 0) break
                    val byteCap = minOf(rangeEndExclusive ?: Long.MAX_VALUE, totalBytes ?: Long.MAX_VALUE)
                    if (read > byteCap - downloadedBytes) {
                        throw IOException(getString(Res.string.downloads_error_more_bytes_than_expected))
                    }
                    output.write(buffer, 0, read)
                    downloadedBytes += read.toLong()
                    // First bytes report immediately (before any throttle
                    // wait); after that, about once per second.
                    val now = System.nanoTime()
                    if (!reportedFirstChunk || now - lastProgressAtNanos >= ProgressIntervalNanos) {
                        reportedFirstChunk = true
                        lastProgressAtNanos = now
                        onProgress(downloadedBytes, totalBytes)
                    }
                    throttleWindowBytes += read.toLong()
                    val rateCap = currentDownloadRateCapBytesPerSecond()
                    if (rateCap == null) {
                        throttleWindowStartNanos = System.nanoTime()
                        throttleWindowBytes = 0L
                    } else {
                        val elapsedMs =
                            (System.nanoTime() - throttleWindowStartNanos) / 1_000_000L
                        val waitMs = downloadThrottleDelayMs(
                            bytesInWindow = throttleWindowBytes,
                            capBytesPerSecond = rateCap,
                            elapsedMs = elapsedMs,
                        )
                        if (waitMs > 0L) {
                            delay(waitMs)
                            throttleWindowStartNanos = System.nanoTime()
                            throttleWindowBytes = 0L
                        } else if (elapsedMs >= 1_000L) {
                            // Slow source: start a fresh window instead of
                            // banking credit for a later burst.
                            throttleWindowStartNanos = System.nanoTime()
                            throttleWindowBytes = 0L
                        }
                    }
                }
                output.flush()
                // Sync before finalize so a crash/power loss cannot leave a
                // torn tail that later looks complete by length alone.
                // Only for a verifiably complete body: syncing every
                // truncated/unknown-total retry attempt stalled eMMC
                // beside playback for bytes resume re-validates anyway.
                val complete = totalBytes != null && downloadedBytes == totalBytes &&
                    (rangeEndExclusive == null || downloadedBytes >= rangeEndExclusive)
                if (complete) runCatching { rawOutput.fd.sync() }
            }
        }
        onProgress(downloadedBytes, totalBytes)

        // A server that ends the stream early would otherwise leave a truncated file marked as completed.
        if (totalBytes != null && downloadedBytes != totalBytes) {
            throw IOException(getString(Res.string.downloads_error_connection_closed, downloadedBytes, totalBytes))
        }
        if (rangeEndExclusive != null && downloadedBytes < rangeEndExclusive) {
            throw IOException(getString(Res.string.downloads_error_connection_closed, downloadedBytes, rangeEndExclusive))
        }
        if (totalBytes == null) {
            // No Content-Length and no range total: completeness cannot be
            // verified, so this must not finalize as Completed. Retrying
            // resumes with Range, which usually reveals the total; if it
            // never does, the download fails instead of corrupting.
            throw UnknownTotalSizeException(getString(Res.string.downloads_error_no_total_size))
        }
        return totalBytes
    }

    private suspend fun sendDownloadRequest(
        request: DownloadPlatformRequest,
        rangeStart: Long?,
        ifRange: String?,
    ): HttpResponse<java.io.InputStream> {
        val builder = HttpRequest.newBuilder()
            .uri(URI(request.sourceUrl))
            .timeout(Duration.ofSeconds(60))
            .GET()
        request.sourceHeaders.forEach { (key, value) ->
            // Defense in depth (repository sanitizes too): framing/
            // hop-by-hop headers and CR/LF never reach the client,
            // where builder.header would throw and fail the download.
            if (key.isNotBlank() && value.isNotBlank() &&
                key.none { it <= ' ' || it == ':' } &&
                value.none { it == '\r' || it == '\n' || it == '\u0000' } &&
                key.lowercase() !in BlockedDownloadRequestHeaders
            ) {
                runCatching { builder.header(key, value) }
            }
        }
        if (rangeStart != null && rangeStart > 0L) {
            builder.header("Range", "bytes=$rangeStart-")
            if (!ifRange.isNullOrBlank()) {
                builder.header("If-Range", ifRange)
            }
        }
        return runInterruptible { desktopDownloadHttpClient.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream()) }
    }
}

private fun openDirectoryWithPlatformCommand(directory: File): Boolean {
    val osName = System.getProperty("os.name").orEmpty().lowercase()
    val command = when {
        osName.contains("mac") -> listOf("open", directory.absolutePath)
        osName.contains("win") -> listOf("explorer", directory.absolutePath)
        else -> listOf("xdg-open", directory.absolutePath)
    }
    return runCatching { ProcessBuilder(command).start() }.isSuccess
}

private class DesktopDownloadsTaskHandle(
    private val job: Job,
) : DownloadsTaskHandle {
    override fun cancel() {
        job.cancel()
    }
}

private const val MaxTransientRetries = 10

private val BlockedDownloadRequestHeaders = setOf(
    "accept-encoding", "range", "if-range", "host", "content-length",
    "connection", "transfer-encoding", "te", "trailer", "upgrade",
    "expect", "keep-alive", "proxy-connection",
)

/** Storage exhaustion: retrying cannot help until the user frees space. */
private class DiskFullException(message: String) : IOException(message)

/** Clean EOF with no verifiable total; bounded separately in start(). */
private class UnknownTotalSizeException(message: String) : IOException(message)

/** Transient HTTP status (408/429/5xx), with the server's Retry-After if sent. */
private class TransientHttpException(
    message: String,
    val retryAfterMs: Long?,
) : IOException(message)

private const val MaxRetryAfterMs = 120_000L

/**
 * Retry-After as delta-seconds or an HTTP-date, bounded so a hostile
 * or broken server cannot park a queue slot for hours. Null when the
 * header is absent/unparseable (caller falls back to its backoff).
 */
internal fun parseRetryAfterMs(value: String?, nowEpochMs: Long): Long? {
    val trimmed = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    trimmed.toLongOrNull()?.let { seconds ->
        return seconds.coerceIn(0L, MaxRetryAfterMs / 1_000L) * 1_000L
    }
    val dateMs = runCatching {
        java.time.ZonedDateTime
            .parse(trimmed, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
            .toInstant()
            .toEpochMilli()
    }.getOrNull() ?: return null
    return (dateMs - nowEpochMs).coerceIn(0L, MaxRetryAfterMs)
}

private const val MaxUnknownTotalAttempts = 2

private fun Throwable.isDiskFull(): Boolean {
    var error: Throwable? = this
    while (error != null) {
        if (error is DiskFullException) return true
        val message = error.message?.lowercase().orEmpty()
        if (DiskFullMarkers.any { it in message }) return true
        error = error.cause
    }
    return false
}

// JVM surfaces OS write errors as plain IOExceptions with platform wording:
// POSIX ENOSPC/EDQUOT, Windows ERROR_DISK_FULL / ERROR_HANDLE_DISK_FULL, and
// EFBIG on size-limited filesystems (e.g. FAT32's 4 GiB cap).
private val DiskFullMarkers = listOf(
    "no space left",
    "not enough space",
    "disk full",
    "insufficient space",
    "insufficient storage",
    "quota exceeded",
    "file too large",
)
private const val ProgressIntervalNanos = 1_000_000_000L
private const val DownloadReadBufferBytes = 64 * 1024
private const val DownloadWriteBufferBytes = 256 * 1024
private const val MaxRetryDelayMs = 30_000L

/** 2s, 4s, 8s, 16s, then capped at 30s. */
private fun retryDelayMs(failedAttempts: Int): Long =
    (1_000L shl failedAttempts.coerceIn(1, 5)).coerceAtMost(MaxRetryDelayMs)

private fun File.partialLength(): Long =
    takeIf { it.exists() }?.length()?.coerceAtLeast(0L) ?: 0L

private fun String.toLocalFileOrNull(): File? =
    runCatching {
        if (startsWith("file:")) {
            // Paths.get handles authority/UNC file URIs
            // (file://server/share/...) that File(URI) rejects, which
            // previously made UNC downloads undeletable/unresolvable.
            java.nio.file.Paths.get(URI(this)).toFile()
        } else {
            File(this)
        }
    }.getOrNull()

private fun resolveTotalBytes(
    startingBytes: Long,
    isPartialResume: Boolean,
    contentRangeHeader: String?,
    contentLength: Long?,
): Long? {
    parseContentRangeTotal(contentRangeHeader)?.let { return it }
    val normalizedLength = contentLength?.takeIf { it > 0L } ?: return null
    return if (isPartialResume && startingBytes > 0L) {
        startingBytes + normalizedLength
    } else {
        normalizedLength
    }
}

private data class ContentRange(val start: Long, val end: Long, val total: Long?)

private val ContentRangePattern = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)

private fun HttpResponse<*>.contentRange(): ContentRange? {
    val header = headers().firstValue("Content-Range").orElse(null)?.trim() ?: return null
    val (firstByte, lastByte, totalBytes) = ContentRangePattern.matchEntire(header)?.destructured ?: return null
    val start = firstByte.toLongOrNull() ?: return null
    val end = lastByte.toLongOrNull() ?: return null
    val total = if (totalBytes == "*") null else totalBytes.toLongOrNull() ?: return null
    if (end < start || (total != null && end >= total)) return null
    return ContentRange(start, end, total)
}

private fun parseContentRangeTotal(headerValue: String?): Long? {
    val value = headerValue?.trim().orEmpty()
    if (value.isBlank()) return null
    val slashIndex = value.lastIndexOf('/')
    if (slashIndex == -1 || slashIndex == value.lastIndex) return null
    val totalPart = value.substring(slashIndex + 1).trim()
    if (totalPart == "*") return null
    return totalPart.toLongOrNull()?.takeIf { it > 0L }
}

private const val MinProgressToResetRetriesBytes = 1024L * 1024L

/**
 * A download file name must be a single path component: no separators
 * (either OS), no `.`/`..`, no drive/UNC prefix, no NUL. Anything else
 * from a stored payload is rejected rather than resolved.
 */
internal fun isBareDownloadFileName(name: String): Boolean =
    name.isNotBlank() &&
        name != "." && name != ".." &&
        '/' !in name && '\\' !in name && ':' !in name && '\u0000' !in name &&
        // Windows aliases trailing dot/space and reserved device
        // names; our own suffixes would collide with partials/sidecars.
        !name.endsWith(".") && !name.endsWith(" ") &&
        !name.endsWith(".part", ignoreCase = true) &&
        !name.endsWith(".part.meta", ignoreCase = true) &&
        name.substringBefore('.').uppercase() !in WindowsReservedDownloadNames

private val WindowsReservedDownloadNames = setOf(
    "CON", "PRN", "AUX", "NUL",
    "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
    "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
)

/**
 * Deletes [file], retrying briefly: on Windows a just-released player or
 * scanner handle can keep the file locked for a moment after playback
 * stops, and a single failed delete would orphan a multi-GB file whose
 * record is already gone. Returns true when the file is gone.
 */
internal fun deleteWithRetry(file: File): Boolean {
    repeat(DeleteRetryAttempts) { attempt ->
        if (!file.exists() && !Files.isSymbolicLink(file.toPath())) return true
        if (runCatching { file.delete() }.getOrDefault(false)) return true
        if (attempt < DeleteRetryAttempts - 1) {
            runCatching { Thread.sleep(DeleteRetryDelayMs) }
        }
    }
    return !file.exists()
}

private const val DeleteRetryAttempts = 6
private const val DeleteRetryDelayMs = 500L

/** Validator sidecar beside a `.part` file: `<name>.part.meta`. */
private fun sidecarFile(tempFile: File): File = File(tempFile.parentFile, tempFile.name + ".meta")

private fun deleteSidecar(tempFile: File) {
    runCatching { sidecarFile(tempFile).delete() }
}

/** Deletes a partial and its validator sidecar; true when both are gone. */
private fun deletePartialAndSidecar(tempFile: File): Boolean {
    val partialGone = deleteWithRetry(tempFile)
    deleteSidecar(tempFile)
    return partialGone
}

private fun moveSidecar(sourceTemp: File, targetTemp: File) {
    val source = sidecarFile(sourceTemp)
    if (!source.isFile) return
    val target = sidecarFile(targetTemp)
    if (!runCatching { source.renameTo(target) }.getOrDefault(false)) {
        runCatching {
            source.copyTo(target, overwrite = true)
            source.delete()
        }
    }
}

/**
 * What the resource behind a `.part` file looked like when its bytes were
 * fetched. Persisted in the sidecar so resume can prove (ETag /
 * Last-Modified via If-Range, plus total size and source identity) that
 * appending is safe; any mismatch restarts instead of corrupting.
 */
private data class DownloadValidator(
    val etag: String?,
    val lastModified: String?,
    val totalBytes: Long?,
    val identity: String,
) {
    fun matchesIdentity(request: DownloadPlatformRequest): Boolean =
        identity == downloadIdentity(request)

    /** Strong ETag preferred; weak ETags are not valid If-Range values. */
    fun ifRangeValue(): String? =
        etag?.takeIf { !it.startsWith("W/") } ?: lastModified

    fun matchesResponse(response: HttpResponse<*>, responseTotal: Long?): Boolean {
        if (totalBytes != null && responseTotal != null && totalBytes != responseTotal) return false
        val responseEtag = response.headers().firstValue("ETag").orElse(null)?.trim()
        if (etag != null && responseEtag != null) return etag == responseEtag
        val responseModified = response.headers().firstValue("Last-Modified").orElse(null)?.trim()
        if (lastModified != null && responseModified != null) return lastModified == responseModified
        // No comparable validator on either side: only a known, matching
        // total (with the identity check done before the request) is
        // enough to append.
        return totalBytes != null && responseTotal != null && totalBytes == responseTotal
    }
}

private fun downloadIdentity(request: DownloadPlatformRequest): String {
    request.item.torrentSource?.let { return "torrent:${it.infoHash.lowercase()}:${it.fileIdx ?: -1}" }
    // Query strings carry expiring tokens for the same file; the path is
    // the identity, the validators decide whether the bytes still match.
    return request.sourceUrl.substringBefore('?').substringBefore('#')
}

private fun readValidatorSidecar(tempFile: File): DownloadValidator? {
    val sidecar = sidecarFile(tempFile)
    if (!sidecar.isFile || Files.isSymbolicLink(sidecar.toPath())) return null
    val fields = runCatching {
        sidecar.readLines().mapNotNull { line ->
            val separator = line.indexOf('=')
            if (separator <= 0) null else line.substring(0, separator) to line.substring(separator + 1)
        }.toMap()
    }.getOrNull() ?: return null
    val identity = fields["identity"]?.takeIf { it.isNotBlank() } ?: return null
    return DownloadValidator(
        etag = fields["etag"]?.takeIf { it.isNotBlank() },
        lastModified = fields["lastModified"]?.takeIf { it.isNotBlank() },
        totalBytes = fields["totalBytes"]?.toLongOrNull()?.takeIf { it > 0L },
        identity = identity,
    )
}

private fun writeValidatorSidecar(tempFile: File, validator: DownloadValidator) {
    val sidecar = sidecarFile(tempFile)
    if (Files.isSymbolicLink(sidecar.toPath())) sidecar.delete()
    runCatching {
        sidecar.writeText(
            buildString {
                appendLine("identity=${validator.identity}")
                validator.etag?.let { appendLine("etag=$it") }
                validator.lastModified?.let { appendLine("lastModified=$it") }
                validator.totalBytes?.let { appendLine("totalBytes=$it") }
            },
        )
    }
}
