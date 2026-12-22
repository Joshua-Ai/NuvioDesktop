package com.nuvio.app.features.player.seekpreview

import co.touchlab.kermit.Logger
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.features.player.isAllowedMpvPlaybackSource
import com.nuvio.app.features.player.mpvDemuxerLavfOptions
import com.nuvio.app.features.player.sanitizePlaybackHeaders
import com.nuvio.app.features.player.desktop.DesktopHostOs
import com.nuvio.app.features.player.desktop.NativePlayerBridge
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlin.concurrent.Volatile

/**
 * Desktop seek-thumbnail frame source: a short-lived headless instance of
 * the bundled libmpv (the same JNA route LibmpvSpotReader uses for audio),
 * one frame per request via `vo=image`. Desktop bundles libmpv (Windows
 * libmpv-2.dll, macOS libmpv.2.dylib + libav*) but no ffmpeg CLI, and
 * Linux relies on a system libmpv.so.2, exactly like the spot reader.
 * Screenshotting the playing instance is not an option: it would need a
 * seek of the live playback (and no screenshot bridge exists).
 *
 * Cost controls for low-end hardware: software decode capped at 2 threads
 * with loop filter skipped, keyframe seek (`hr-seek=no`, the bucket is
 * approximate anyway), 320px-wide JPEG, no audio/subs, small demuxer
 * buffers, 20s timeout, and the controller's global concurrency-1 permit.
 * HDR frames are not tone-mapped and may look washed out. Streams that
 * need ClearKey/DRM keys fail (the second instance has none) and the
 * controller disables thumbnails for that stream after repeated failures.
 */
@Suppress("FunctionName")
private interface SeekThumbnailLibMpv : Library {
    fun mpv_create(): Pointer?
    fun mpv_initialize(ctx: Pointer): Int
    fun mpv_set_option_string(ctx: Pointer, name: String, data: String): Int
    fun mpv_command(ctx: Pointer, args: Array<String?>): Int
    fun mpv_wait_event(ctx: Pointer, timeout: Double): Pointer
    fun mpv_get_property_string(ctx: Pointer, name: String): Pointer?
    fun mpv_free(data: Pointer)
    fun mpv_terminate_destroy(ctx: Pointer)
}

private val log = Logger.withTag("SeekThumbnails")

private val seekThumbnailMpv: SeekThumbnailLibMpv? by lazy {
    val candidates = runCatching {
        NativePlayerBridge.ensureLoaded()
        val directory = NativePlayerBridge.nativeLibraryDirectory
        when (DesktopHostOs.current) {
            DesktopHostOs.WINDOWS ->
                listOfNotNull(directory?.resolve("libmpv-2.dll")?.absolutePath, "libmpv-2.dll")
            DesktopHostOs.MACOS ->
                listOfNotNull(directory?.resolve("libmpv.2.dylib")?.absolutePath, "libmpv.2.dylib")
            DesktopHostOs.LINUX -> listOf("libmpv.so.2", "libmpv.so")
            DesktopHostOs.UNKNOWN -> emptyList()
        }
    }.getOrDefault(emptyList())
    candidates.firstNotNullOfOrNull { path ->
        runCatching {
            Native.load(path, SeekThumbnailLibMpv::class.java, mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"))
        }.getOrNull()
    }.also { if (it == null) log.w { "libmpv unavailable; seek thumbnails off" } }
}

internal actual fun openSeekThumbnailGenerator(
    url: String,
    headers: Map<String, String>,
    persistToDisk: Boolean,
): SeekThumbnailGenerator? {
    val scheme = url.substringBefore("://", missingDelimiterValue = "").lowercase(Locale.ROOT)
    if (scheme !in setOf("http", "https", "file")) return null
    if (seekThumbnailMpv == null) return null
    return LibmpvSeekThumbnailGenerator(url, headers, persistToDisk)
}

private class LibmpvSeekThumbnailGenerator(
    private val url: String,
    private val headers: Map<String, String>,
    persistToDisk: Boolean,
) : SeekThumbnailGenerator {

    // Disk cache: one folder per stream URL (SHA-256 of the URL, so signed
    // URLs/tokens are never written to disk), one JPEG per bucket. Capped
    // per title and globally; oldest files evicted first. Private viewing
    // passes persistToDisk=false and nothing is read or written.
    private val cacheDir: File? = if (persistToDisk) {
        DesktopStorage.cacheDir.resolve("seek-thumbnails").resolve(urlHash(url)).toFile()
            .also { dir ->
                runCatching {
                    dir.mkdirs()
                    pruneDiskCache(dir.parentFile)
                }
            }
    } else {
        null
    }

    @Volatile
    private var cancelled = false

    @Volatile
    private var closed = false

    override fun generateJpeg(positionMs: Long): ByteArray? {
        if (closed) return null
        cancelled = false
        readDiskCache(positionMs)?.let { return it }
        val library = seekThumbnailMpv ?: return null
        val outDir = createTempDir() ?: return null
        try {
            val jpeg = extractFrame(library, positionMs, outDir) ?: return null
            if (!isJpeg(jpeg) || jpeg.size > SeekThumbnailMaxFrameBytes) return null
            writeDiskCache(positionMs, jpeg)
            return jpeg
        } finally {
            outDir.deleteRecursively()
        }
    }

    override fun cancel() {
        cancelled = true
    }

    override fun wasCancelled(): Boolean = cancelled

    override fun close() {
        closed = true
        cancelled = true
    }

    private fun extractFrame(library: SeekThumbnailLibMpv, positionMs: Long, outDir: File): ByteArray? {
        val handle = library.mpv_create() ?: return null
        try {
            val options = buildList {
                add("config" to "no")
                add("terminal" to "no")
                add("idle" to "no")
                add("ytdl" to "no")
                add("load-scripts" to "no")
                add("input-default-bindings" to "no")
                add("aid" to "no")
                add("sid" to "no")
                add("ao" to "null")
                add("vo" to "image")
                add("vo-image-format" to "jpg")
                add("vo-image-jpeg-quality" to "70")
                add("vo-image-outdir" to outDir.absolutePath)
                add("frames" to "1")
                add("start" to seconds(positionMs))
                add("hr-seek" to "no")
                add("hwdec" to "no")
                add("vd-lavc-threads" to "2")
                add("vd-lavc-skiploopfilter" to "all")
                add("vf" to "scale=320:-2:flags=fast_bilinear")
                add("cache" to "no")
                add("demuxer-readahead-secs" to "1")
                add("demuxer-max-bytes" to "16MiB")
                add("demuxer-max-back-bytes" to "0")
                add("network-timeout" to "15")
                add("untimed" to "yes")
                add("demuxer-lavf-o" to mpvDemuxerLavfOptions(null, url))
                sanitizePlaybackHeaders(headers).forEach { (name, value) ->
                    when {
                        name.equals("User-Agent", ignoreCase = true) -> add("user-agent" to value)
                        name.equals("Referer", ignoreCase = true) -> add("referrer" to value)
                        else -> add("http-header-fields-append" to "$name: $value")
                    }
                }
            }
            options.forEach { (name, value) -> library.mpv_set_option_string(handle, name, value) }
            if (library.mpv_initialize(handle) < 0) return null
            if (!isAllowedMpvPlaybackSource(url)) return null
            library.mpv_command(handle, arrayOf("loadfile", url, null))

            val deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000L
            var lastSize = -1L
            var stablePolls = 0
            while (true) {
                if (cancelled || closed) return null
                if (System.nanoTime() > deadline) {
                    log.w { "thumbnail at ${positionMs}ms timed out" }
                    return null
                }
                val event = library.mpv_wait_event(handle, WAIT_SECONDS).getInt(0)
                when (event) {
                    EVENT_FILE_LOADED -> {
                        if (property(library, handle, "seekable") == "no") return null
                    }
                    EVENT_END_FILE, EVENT_SHUTDOWN -> return readFrameFile(outDir)
                }
                // vo=image writes the frame, then frames=1 ends playback;
                // also accept a size-stable file in case end-file lags.
                val file = frameFile(outDir)
                if (file != null) {
                    val size = file.length()
                    if (size > 0L && size == lastSize) {
                        if (++stablePolls >= 2) return readFrameFile(outDir)
                    } else {
                        stablePolls = 0
                        lastSize = size
                    }
                }
            }
        } finally {
            library.mpv_terminate_destroy(handle)
        }
    }

    private fun frameFile(outDir: File): File? =
        outDir.listFiles()?.firstOrNull { it.isFile && it.extension.equals("jpg", ignoreCase = true) }

    private fun readFrameFile(outDir: File): ByteArray? =
        frameFile(outDir)?.takeIf { it.length() in 1..SeekThumbnailMaxFrameBytes.toLong() }
            ?.let { runCatching { it.readBytes() }.getOrNull() }

    private fun property(library: SeekThumbnailLibMpv, handle: Pointer, name: String): String? {
        val value = library.mpv_get_property_string(handle, name) ?: return null
        return try {
            value.getString(0, "UTF-8")
        } finally {
            library.mpv_free(value)
        }
    }

    private fun readDiskCache(positionMs: Long): ByteArray? {
        val file = cacheDir?.resolve("$positionMs.jpg") ?: return null
        if (!file.isFile || file.length() !in 1..SeekThumbnailMaxFrameBytes.toLong()) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (!isJpeg(bytes)) {
            runCatching { file.delete() }
            return null
        }
        runCatching { file.setLastModified(System.currentTimeMillis()) }
        return bytes
    }

    private fun writeDiskCache(positionMs: Long, jpeg: ByteArray) {
        val dir = cacheDir ?: return
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "$positionMs.jpg.tmp")
            tmp.writeBytes(jpeg)
            val target = File(dir, "$positionMs.jpg")
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            pruneTitleCache(dir)
        }
    }

    private fun createTempDir(): File? = runCatching {
        val base = DesktopStorage.cacheDir.resolve("seek-thumbnails-tmp").toFile().also { it.mkdirs() }
        File.createTempFile("thumb", "", base).also {
            it.delete()
            it.mkdirs()
        }
    }.getOrNull()

    private fun urlHash(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(32)

    private fun isJpeg(bytes: ByteArray): Boolean =
        bytes.size > 3 &&
            bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() &&
            bytes[bytes.size - 2] == 0xFF.toByte() && bytes[bytes.size - 1] == 0xD9.toByte()

    private fun seconds(ms: Long): String = String.format(Locale.ROOT, "%.3f", ms / 1_000.0)

    private companion object {
        const val TIMEOUT_MS = 20_000L
        const val WAIT_SECONDS = 0.1
        const val EVENT_SHUTDOWN = 1
        const val EVENT_END_FILE = 7
        const val EVENT_FILE_LOADED = 8
    }
}

private const val MaxDiskFramesPerTitle = 160
private const val MaxDiskBytesPerTitle = 32L * 1024 * 1024
private const val MaxDiskBytesTotal = 256L * 1024 * 1024

private fun pruneTitleCache(dir: File) {
    val files = dir.listFiles()?.filter { it.isFile && it.extension == "jpg" }
        ?.sortedBy { it.lastModified() } ?: return
    var count = files.size
    var bytes = files.sumOf { it.length() }
    for (file in files) {
        if (count <= MaxDiskFramesPerTitle && bytes <= MaxDiskBytesPerTitle) break
        bytes -= file.length()
        count--
        runCatching { file.delete() }
    }
}

private fun pruneDiskCache(root: File?) {
    if (root == null || !root.isDirectory) return
    val files = root.listFiles()?.filter { it.isDirectory }
        ?.flatMap { dir -> dir.listFiles()?.filter { it.isFile && it.extension == "jpg" } ?: emptyList() }
        ?.sortedBy { it.lastModified() } ?: return
    var bytes = files.sumOf { it.length() }
    for (file in files) {
        if (bytes <= MaxDiskBytesTotal) break
        bytes -= file.length()
        runCatching { file.delete() }
    }
    // Drop now-empty title folders.
    root.listFiles()?.filter { it.isDirectory && it.listFiles().isNullOrEmpty() }
        ?.forEach { runCatching { it.delete() } }
}
