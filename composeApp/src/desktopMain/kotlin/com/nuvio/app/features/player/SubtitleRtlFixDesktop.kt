package com.nuvio.app.features.player

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.features.addons.desktopHttpClient
import okhttp3.Request
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit

private const val RTL_FIX_MAX_SUBTITLE_BYTES = 8L * 1024 * 1024
private const val RTL_FIX_TIMEOUT_SECONDS = 15L

private val rtlFixClient by lazy {
    desktopHttpClient.newBuilder()
        .callTimeout(RTL_FIX_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()
}

/**
 * Downloads an external subtitle and, when [SubtitleRtlFix] detects legacy-ordered
 * Hebrew, writes a corrected UTF-8 copy to the cache and returns its path.
 * Returns null to keep using the original URL. Blocking: call on an IO dispatcher.
 * No per-subtitle headers are available at this layer, so header-gated URLs simply
 * fall back to the original (mpv loads it with its own request headers).
 */
/**
 * Bounded URL -> fixed-copy cache (null = checked, no fix needed). Selecting
 * the same external subtitle again must not re-download it just to re-run
 * detection; mpv already downloaded it once itself. Entries whose file was
 * purged fall through to a fresh check.
 */
private val rtlFixCache = object : LinkedHashMap<String, String?>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: Map.Entry<String, String?>): Boolean = size > 8
}

internal fun prepareRtlFixedSubtitleCopy(url: String): String? {
    val scheme = url.substringBefore("://", missingDelimiterValue = "").lowercase()
    if (scheme != "http" && scheme != "https") return null
    // ASS/SSA are never rewritten (author styling/ordering is explicit), so
    // do not spend a second download on them at all.
    val extension = subtitleFileExtension(url)
    val rawExtension = url.substringBefore('?').substringBefore('#')
        .substringAfterLast('.', missingDelimiterValue = "").lowercase()
    if (rawExtension == "ass" || rawExtension == "ssa") return null
    synchronized(rtlFixCache) {
        if (rtlFixCache.containsKey(url)) {
            val cached = rtlFixCache[url]
            if (cached == null || Files.isRegularFile(Path.of(cached))) return cached
            rtlFixCache.remove(url)
        }
    }
    var checked = false
    val result = runCatching {
        val request = Request.Builder().url(url).build()
        val bytes = rtlFixClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@runCatching null
            val body = response.body ?: return@runCatching null
            if (body.source().request(RTL_FIX_MAX_SUBTITLE_BYTES + 1)) return@runCatching null
            body.source().readByteArray()
        }
        checked = true
        val text = decodeSubtitleBytes(bytes) ?: return@runCatching null
        val fixed = SubtitleRtlFix.fix(text) ?: return@runCatching null
        writeFixedCopy(fixed.text, extension).toString()
    }.getOrNull()
    // Only cache a completed check; a transient download failure retries.
    if (checked) synchronized(rtlFixCache) { rtlFixCache[url] = result }
    return result
}

/** Decodes downloaded subtitle bytes; null for binary/compressed payloads. */
internal fun decodeSubtitleBytes(bytes: ByteArray): String? {
    if (bytes.isEmpty()) return null
    // gzip / zip payloads: let mpv handle them as before.
    if (bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) return null
    if (bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() &&
        bytes[2] == 3.toByte() && bytes[3] == 4.toByte()
    ) {
        return null
    }
    if (bytes.size >= 2 &&
        ((bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) ||
            (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()))
    ) {
        return String(bytes, StandardCharsets.UTF_16)
    }
    val offset = if (bytes.size >= 3 &&
        bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
    ) {
        3
    } else {
        0
    }
    decodeStrict(bytes, offset, StandardCharsets.UTF_8)?.let { return it }
    // Legacy Hebrew files are commonly windows-1255, but blindly transcoding
    // every non-UTF-8 file through it garbles e.g. windows-1252 Spanish into
    // parse-valid nonsense (and the external-player cache then writes the
    // garbled copy). Only use 1255 when the bytes actually look Hebrew:
    // a meaningful share of the high bytes in the 0xC0..0xFA letter range.
    var highBytes = 0
    var hebrewRangeBytes = 0
    for (i in offset until bytes.size) {
        val value = bytes[i].toInt() and 0xFF
        if (value >= 0x80) {
            highBytes++
            if (value in 0xC0..0xFA) hebrewRangeBytes++
        }
    }
    if (hebrewRangeBytes < 16 || hebrewRangeBytes * 2 < highBytes) return null
    return runCatching {
        String(bytes, offset, bytes.size - offset, Charset.forName("windows-1255"))
    }.getOrNull()
}

private fun decodeStrict(bytes: ByteArray, offset: Int, charset: Charset): String? =
    try {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

private fun subtitleFileExtension(url: String): String {
    val path = url.substringBefore('?').substringBefore('#')
    val extension = path.substringAfterLast('.', missingDelimiterValue = "").lowercase()
    return if (extension == "srt" || extension == "vtt") extension else "srt"
}

private fun writeFixedCopy(text: String, extension: String): Path {
    val directory = Files.createDirectories(DesktopStorage.cacheDir.resolve("rtl-subtitles"))
    purgeOldFiles(directory)
    val file = directory.resolve("${UUID.randomUUID()}.$extension")
    Files.writeString(file, text, StandardCharsets.UTF_8)
    return file
}

private fun purgeOldFiles(directory: Path) {
    val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
    runCatching {
        Files.list(directory).use { stream ->
            stream.forEach { path ->
                runCatching {
                    if (Files.getLastModifiedTime(path).toMillis() < cutoff) {
                        Files.deleteIfExists(path)
                    }
                }
            }
        }
    }
}
