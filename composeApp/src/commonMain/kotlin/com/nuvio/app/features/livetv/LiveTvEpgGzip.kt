package com.nuvio.app.features.livetv

internal expect fun liveTvGunzip(bytes: ByteArray, maxOutputBytes: Int): ByteArray

/**
 * Downloads one XMLTV guide and returns its XML text, streaming and bounded
 * end to end: at most [maxDownloadBytes] wire bytes are read, gzip is
 * detected by magic bytes (not the URL suffix) and decompressed as a stream,
 * and at most [maxXmlBytes] decompressed bytes are decoded. Exceeding either
 * cap, or a corrupt/truncated gzip body, throws instead of returning a
 * silently truncated guide.
 *
 * This deliberately does not go through the generic raw-HTTP helper: on
 * desktop that path charset-decodes the body to a String first, which
 * corrupts gzip bytes before they can be decompressed (and materializes
 * compressed + decompressed + decoded copies of a multi-megabyte guide).
 * Desktop/Android stream the response body; iOS retains at most the capped
 * byte array its HTTP client hands back.
 */
internal expect suspend fun liveTvFetchEpgXml(
    url: String,
    headers: Map<String, String>,
    maxDownloadBytes: Int,
    maxXmlBytes: Int,
): String
