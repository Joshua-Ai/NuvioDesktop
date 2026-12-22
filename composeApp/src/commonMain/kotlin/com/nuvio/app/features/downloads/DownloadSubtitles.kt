package com.nuvio.app.features.downloads

import com.nuvio.app.features.addons.httpGetTextWithHeaders
import com.nuvio.app.features.player.PlayerSubtitleCueParser
import com.nuvio.app.features.player.loadAddonSubtitlesResult
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal object DownloadSubtitles {
    private val json = Json { ignoreUnknownKeys = true }

    // Offline preparation is awaited before the download completes, so it
    // must be bounded: source + every addon's tracks (<=200/addon) at
    // <=16 MiB each could stall completion for minutes and fill the disk
    // with languages nobody selected. Source tracks come first, then
    // addon tracks in request order; the cap is generous for real use.
    private const val MAX_PREPARED_TRACKS = 24
    private const val MAX_PREPARED_TOTAL_CHARS = 24 * 1024 * 1024

    suspend fun prepare(item: DownloadItem, localVideoUri: String): Unit = withContext(Dispatchers.Default) {
        val storage = DownloadSubtitleStorage(localVideoUri)
        val manifest = readManifest(storage)
        val saved = manifest.tracks.filter { storage.localFileUri(it.fileName) != null }.toMutableList()
        if (manifest.complete && saved.size == manifest.tracks.size) return@withContext
        var nextFileIndex = (saved.maxOfOrNull { it.fileName.substringBefore('.').toIntOrNull() ?: -1 } ?: -1) + 1
        val addonResult = loadAddonSubtitlesResult(item.subtitleRequests)
        val addonSubtitles = addonResult.subtitles.map {
            StreamSubtitle(url = it.url, language = it.language, name = it.display)
        }
        val pending = (item.sourceSubtitles + addonSubtitles)
            .distinctBy { it.url }
            .filter { subtitle ->
                (subtitle.url.startsWith("https://", true) || subtitle.url.startsWith("http://", true)) &&
                    saved.none { it.sourceUrl == subtitle.url }
            }
            .take((MAX_PREPARED_TRACKS - saved.size).coerceAtLeast(0))
        // A manifest marked complete is never retried, so it may only be
        // written when every pending subtitle actually landed; otherwise a
        // transient failure (offline, 5xx, signed URL not yet valid) would
        // permanently strand the download without subtitles.
        // A discovery failure is not "no subtitles exist": it must keep
        // the manifest incomplete so preparation retries next time.
        var failures = addonResult.failedRequests
        var preparedChars = 0
        for (batch in pending.chunked(4)) {
            val fetched = coroutineScope {
                batch.map { subtitle ->
                    async {
                        val body = try {
                            withTimeoutOrNull(15_000L) {
                                httpGetTextWithHeaders(subtitle.url, subtitle.headers.orEmpty())
                            }?.takeIf { it.isNotBlank() && PlayerSubtitleCueParser.parse(it, subtitle.url).isNotEmpty() }
                        } catch (error: Exception) {
                            if (error is CancellationException) throw error
                            null
                        }
                        subtitle to body
                    }
                }.awaitAll()
            }
            for ((subtitle, body) in fetched) {
                currentCoroutineContext().ensureActive()
                if (body == null) {
                    failures++
                    continue
                }
                if (preparedChars + body.length > MAX_PREPARED_TOTAL_CHARS) {
                    // Intentional bound, not a failure: retrying would
                    // fetch the same oversized set again.
                    continue
                }
                preparedChars += body.length
                val extension = PlayerSubtitleCueParser.fileExtension(body, subtitle.url)
                val fileName = "${nextFileIndex++}.$extension"
                try {
                    storage.write(fileName, body)
                    saved += DownloadedSubtitle(subtitle.url, fileName, subtitle.language, subtitle.name)
                    storage.write("manifest.json", json.encodeToString(SubtitleManifest(tracks = saved.toList())))
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    failures++
                }
            }
        }
        currentCoroutineContext().ensureActive()
        runCatching {
            storage.write(
                "manifest.json",
                json.encodeToString(SubtitleManifest(complete = failures == 0, tracks = saved)),
            )
        }
        Unit
    }

    fun localSubtitles(localVideoUri: String): List<StreamSubtitle> {
        if (!localVideoUri.startsWith("file:")) return emptyList()
        // Playback-entry path: a malformed/UNC URI or a tampered manifest
        // must degrade to "no local subtitles", never crash playback.
        return runCatching {
            val storage = DownloadSubtitleStorage(localVideoUri)
            readManifest(storage).tracks.mapNotNull { track ->
                val uri = runCatching { storage.localFileUri(track.fileName) }.getOrNull()
                    ?: return@mapNotNull null
                StreamSubtitle(url = uri, language = track.language, name = track.name)
            }
        }.getOrDefault(emptyList())
    }

    private fun readManifest(storage: DownloadSubtitleStorage): SubtitleManifest =
        runCatching {
            storage.read("manifest.json")?.let { json.decodeFromString<SubtitleManifest>(it) }
        }.getOrNull() ?: SubtitleManifest()
}

@Serializable
private data class SubtitleManifest(
    val complete: Boolean = false,
    val tracks: List<DownloadedSubtitle> = emptyList(),
)

@Serializable
private data class DownloadedSubtitle(
    val sourceUrl: String,
    val fileName: String,
    val language: String,
    val name: String? = null,
)

internal expect class DownloadSubtitleStorage(localVideoUri: String) {
    fun read(fileName: String): String?
    fun write(fileName: String, text: String)
    fun localFileUri(fileName: String): String?
    fun remove()
}
