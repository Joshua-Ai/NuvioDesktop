package com.nuvio.app.features.livetv

import com.nuvio.app.features.addons.AddonHttpClientProvider
import com.nuvio.app.features.addons.encodeUnsafeHttpUrlCharacters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.PushbackInputStream
import java.util.zip.GZIPInputStream

internal actual fun liveTvGunzip(bytes: ByteArray, maxOutputBytes: Int): ByteArray {
    // No EOF swallowing: a truncated gzip body is a failed guide, not a
    // partial one that parses as if complete.
    val output = ByteArrayOutputStream(minOf(maxOf(bytes.size * 4, 64 * 1024), maxOutputBytes))
    GZIPInputStream(ByteArrayInputStream(bytes), 64 * 1024).use { input ->
        val buffer = ByteArray(64 * 1024)
        var total = 0
        while (total < maxOutputBytes) {
            val read = input.read(buffer, 0, minOf(buffer.size, maxOutputBytes - total))
            if (read <= 0) break
            output.write(buffer, 0, read)
            total += read
        }
    }
    return output.toByteArray()
}

/** Counts bytes as they are read and fails the moment [maxBytes] is exceeded. */
private class BoundedInputStream(
    delegate: InputStream,
    private val maxBytes: Int,
    private val label: String,
) : FilterInputStream(delegate) {
    private var total = 0L

    override fun read(): Int {
        val result = super.read()
        if (result != -1) count(1)
        return result
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val result = super.read(buffer, offset, length)
        if (result > 0) count(result)
        return result
    }

    private fun count(read: Int) {
        total += read
        require(total <= maxBytes) { "Guide $label larger than $maxBytes bytes" }
    }
}

internal actual suspend fun liveTvFetchEpgXml(
    url: String,
    headers: Map<String, String>,
    maxDownloadBytes: Int,
    maxXmlBytes: Int,
): String {
    val builder = Request.Builder().url(url.encodeUnsafeHttpUrlCharacters())
    headers.forEach { (name, value) ->
        if (name.isNotBlank() && value.isNotBlank() && !name.equals("Accept-Encoding", ignoreCase = true)) {
            builder.header(name, value)
        }
    }
    // Identity encoding: the wire bytes are what the download cap counts,
    // and gzip (whether a .gz file or a server compressing anyway) is
    // detected by magic bytes below instead of OkHttp transparently
    // decompressing it past the wire cap.
    builder.header("Accept-Encoding", "identity")
    val call = AddonHttpClientProvider.get().newCall(builder.build())
    // Blocking execute() does not observe coroutine cancellation on its own;
    // cancelling the call is what stops a superseded refresh's download.
    val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
        if (cause is CancellationException) call.cancel()
    }
    try {
        return withContext(Dispatchers.IO) {
            call.execute().use { response ->
                require(response.isSuccessful) { "Request failed with HTTP ${response.code}" }
                val body = response.body ?: return@use ""
                val wire = PushbackInputStream(
                    BoundedInputStream(body.byteStream(), maxDownloadBytes, "download"),
                    2,
                )
                val magic = ByteArray(2)
                var magicRead = 0
                while (magicRead < magic.size) {
                    val read = wire.read(magic, magicRead, magic.size - magicRead)
                    if (read <= 0) break
                    magicRead += read
                }
                if (magicRead > 0) wire.unread(magic, 0, magicRead)
                val isGzip = magicRead == 2 &&
                    magic[0] == 0x1F.toByte() && magic[1] == 0x8B.toByte()
                val xmlStream = BoundedInputStream(
                    if (isGzip) GZIPInputStream(wire, 64 * 1024) else wire,
                    maxXmlBytes,
                    "XML",
                )
                // Decode as a stream into the one retained String: no
                // compressed or decompressed byte-array copy of the guide.
                val text = StringBuilder(minOf(maxXmlBytes, 1024 * 1024))
                InputStreamReader(xmlStream, Charsets.UTF_8).use { reader ->
                    val buffer = CharArray(16 * 1024)
                    while (true) {
                        val read = reader.read(buffer)
                        if (read <= 0) break
                        text.append(buffer, 0, read)
                    }
                }
                text.toString()
            }
        }
    } catch (error: IOException) {
        if (call.isCanceled()) throw CancellationException("Cancelled EPG fetch")
        throw error
    } finally {
        cancelHandle?.dispose()
    }
}
