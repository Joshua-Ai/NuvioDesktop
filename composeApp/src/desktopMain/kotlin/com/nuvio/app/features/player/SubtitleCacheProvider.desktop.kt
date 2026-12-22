package com.nuvio.app.features.player

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.features.addons.desktopHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.nio.file.Files
import java.util.concurrent.TimeUnit

actual object SubtitleCacheProvider {
    private val client by lazy { desktopHttpClient.newBuilder().callTimeout(5, TimeUnit.SECONDS).build() }

    actual suspend fun cacheForExternalPlayer(subtitles: List<SubtitleInput>): List<SubtitleInput>? =
        withContext(Dispatchers.IO) {
            subtitles.distinctBy { it.url }.take(3).map { subtitle ->
                async { cache(subtitle) }
            }.awaitAll().filterNotNull().ifEmpty { null }
        }

    private fun cache(subtitle: SubtitleInput): SubtitleInput? {
        if (subtitle.url.startsWith("file:", ignoreCase = true)) return subtitle
        return runCatching {
            val request = Request.Builder().url(subtitle.url).build()
            val bytes = client.newCall(request).execute().use { response ->
                val body = response.body ?: return null
                if (!response.isSuccessful || body.source().request(4L * 1024 * 1024)) return null
                body.source().readByteArray()
            }
            val directory = Files.createDirectories(DesktopStorage.cacheDir.resolve("external-subtitles"))
            // Decode UTF-8/UTF-16/confident-windows-1255 explicitly and apply
            // the legacy Hebrew punctuation fix, same as in-player subtitles.
            // When the charset is not confident, copy the bytes verbatim:
            // transcoding through a guessed charset garbles the file, and
            // dropping it loses the track; the external player can decode
            // its own legacy encoding.
            val decoded = decodeSubtitleBytes(bytes)
            if (decoded == null) {
                val rawExtension = subtitle.url.substringBefore('?').substringBefore('#')
                    .substringAfterLast('.', missingDelimiterValue = "").lowercase()
                    .takeIf { it in setOf("srt", "vtt", "ass", "ssa", "sub") } ?: "srt"
                val rawFile = Files.createTempFile(directory, "track-", ".$rawExtension")
                rawFile.toFile().deleteOnExit()
                Files.write(rawFile, bytes)
                return subtitle.copy(url = rawFile.toUri().toASCIIString())
            }
            val text = SubtitleRtlFix.fix(decoded)?.text ?: decoded
            if (PlayerSubtitleCueParser.parse(text, subtitle.url).isEmpty()) return null
            val extension = PlayerSubtitleCueParser.fileExtension(text, subtitle.url)
            val file = Files.createTempFile(directory, "track-", ".$extension")
            file.toFile().deleteOnExit()
            Files.writeString(file, text)
            subtitle.copy(url = file.toUri().toASCIIString())
        }.getOrNull()
    }
}
