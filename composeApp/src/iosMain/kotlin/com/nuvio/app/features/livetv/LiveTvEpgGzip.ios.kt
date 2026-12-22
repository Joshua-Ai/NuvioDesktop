package com.nuvio.app.features.livetv

import com.nuvio.app.features.addons.httpRequestRaw
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.memset
import platform.zlib.MAX_WBITS
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2_
import platform.zlib.z_stream
import platform.zlib.zlibVersion

@OptIn(ExperimentalForeignApi::class)
internal actual fun liveTvGunzip(bytes: ByteArray, maxOutputBytes: Int): ByteArray {
    // Match desktop/Android: empty or corrupt input is an error, never a
    // silently partial guide.
    require(bytes.isNotEmpty()) { "Unable to decompress guide data." }
    val chunks = mutableListOf<ByteArray>()
    var total = 0
    memScoped {
        val stream = alloc<z_stream>()
        memset(stream.ptr, 0, sizeOf<z_stream>().convert())
        val initResult = inflateInit2_(
            stream.ptr,
            16 + MAX_WBITS,
            zlibVersion()?.toKString(),
            sizeOf<z_stream>().toInt(),
        )
        check(initResult == Z_OK) { "Unable to decompress guide data." }
        try {
            val chunk = ByteArray(64 * 1024)
            bytes.usePinned { input ->
                chunk.usePinned { output ->
                    stream.next_in = input.addressOf(0).reinterpret()
                    stream.avail_in = bytes.size.convert()
                    var streamEnded = false
                    while (total < maxOutputBytes) {
                        stream.next_out = output.addressOf(0).reinterpret()
                        stream.avail_out = chunk.size.convert()
                        val result = inflate(stream.ptr, Z_NO_FLUSH)
                        val produced = chunk.size - stream.avail_out.toInt()
                        if (produced > 0) {
                            val allowed = minOf(produced, maxOutputBytes - total)
                            chunks += chunk.copyOf(allowed)
                            total += allowed
                        }
                        if (result == Z_STREAM_END) {
                            streamEnded = true
                            break
                        }
                        // Any other non-OK result (corrupt data, truncated
                        // input exhausting avail_in -> Z_BUF_ERROR, ...) is a
                        // hard failure. Reaching maxOutputBytes without
                        // stream end is the caller's oversize sentinel and
                        // returns the capped bytes for it to reject.
                        check(result == Z_OK) { "Unable to decompress guide data." }
                        check(produced > 0 || stream.avail_in.toInt() > 0) {
                            "Unable to decompress guide data."
                        }
                    }
                    check(streamEnded || total >= maxOutputBytes) {
                        "Unable to decompress guide data."
                    }
                }
            }
        } finally {
            inflateEnd(stream.ptr)
        }
    }
    val result = ByteArray(total)
    var offset = 0
    chunks.forEach { chunk ->
        chunk.copyInto(result, offset)
        offset += chunk.size
    }
    return result
}

/**
 * iOS raw HTTP already returns the undecoded [com.nuvio.app.features.addons.RawHttpResponse.bodyBytes]
 * (unlike desktop), so this path is correct; it is bounded-retained rather
 * than streamed, as the Ktor Darwin client hands back a whole byte array.
 * Caps are still enforced: one byte past either cap fails the guide.
 */
internal actual suspend fun liveTvFetchEpgXml(
    url: String,
    headers: Map<String, String>,
    maxDownloadBytes: Int,
    maxXmlBytes: Int,
): String {
    val response = httpRequestRaw(
        method = "GET",
        url = url,
        headers = headers + ("Accept-Encoding" to "identity"),
        body = "",
        maxResponseBodyBytes = maxDownloadBytes + 1,
    )
    require(response.status in 200..299) { "Request failed with HTTP ${response.status}" }
    val bytes = response.bodyBytes
    require(bytes.size <= maxDownloadBytes) { "Guide download larger than $maxDownloadBytes bytes" }
    val isGzip = bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()
    // One byte past the cap distinguishes "exactly at cap" from truncated.
    val xmlBytes = if (isGzip) liveTvGunzip(bytes, maxXmlBytes + 1) else bytes
    require(xmlBytes.size <= maxXmlBytes) { "Guide XML larger than $maxXmlBytes bytes" }
    return xmlBytes.decodeToString()
}
