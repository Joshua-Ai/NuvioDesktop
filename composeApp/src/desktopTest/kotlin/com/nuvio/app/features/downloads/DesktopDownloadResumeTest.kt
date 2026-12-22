package com.nuvio.app.features.downloads

import com.nuvio.app.core.storage.DesktopStorage
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopDownloadResumeTest {
    @Test
    fun dropped_connections_resume_from_the_partial_file_instead_of_failing() {
        val payload = Random(42).nextBytes(3 * 1024 * 1024)
        val dropAfterBytes = 512 * 1024
        val droppedResponses = 2
        val requestCount = AtomicInteger(0)
        val rangeHeaders = mutableListOf<String?>()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/video.mkv") { exchange ->
            val requestIndex = requestCount.getAndIncrement()
            val range = exchange.requestHeaders.getFirst("Range")
            synchronized(rangeHeaders) { rangeHeaders += range }
            val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
            val body = payload.copyOfRange(start, payload.size)
            if (start > 0) {
                exchange.responseHeaders.add("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
            }
            exchange.sendResponseHeaders(if (start > 0) 206 else 200, body.size.toLong())
            exchange.responseBody.use { output ->
                if (requestIndex < droppedResponses) {
                    output.write(body, 0, dropAfterBytes)
                    output.flush()
                    // Close the socket mid-body, like a CDN or flaky network dropping the connection.
                    exchange.close()
                } else {
                    output.write(body)
                }
            }
        }
        server.start()

        val fileName = "nuvio-resume-test-${System.nanoTime()}.mkv"
        val downloadsDir = DesktopStorage.rootDir.resolve("downloads").toFile()
        val completed = CountDownLatch(1)
        var successUri: String? = null
        var failureMessage: String? = null

        try {
            DownloadsPlatformDownloader.start(
                request = DownloadPlatformRequest(
                    testItem(
                        sourceUrl = "http://127.0.0.1:${server.address.port}/video.mkv",
                        fileName = fileName,
                    ),
                ),
                onProgress = { _, _ -> },
                onSuccess = { uri, _ ->
                    successUri = uri
                    completed.countDown()
                },
                onFailure = { message ->
                    failureMessage = message
                    completed.countDown()
                },
                onPaused = { completed.countDown() },
                onQueued = {},
            )

            assertTrue(completed.await(60, TimeUnit.SECONDS), "download did not finish")
            assertNull(failureMessage, "download failed instead of resuming")
            val downloaded = File(URI(successUri!!))
            assertContentEquals(payload, downloaded.readBytes())
            assertEquals(droppedResponses + 1, requestCount.get())
            synchronized(rangeHeaders) {
                assertNull(rangeHeaders.first())
                assertTrue(rangeHeaders.drop(1).all { it != null && it.startsWith("bytes=") && it != "bytes=0-" })
            }
        } finally {
            server.stop(0)
            File(downloadsDir, fileName).delete()
            File(downloadsDir, "$fileName.part").delete()
        }
    }

    @Test
    fun pausingReleasesAStalledResponse() {
        val headersReceived = CountDownLatch(1)
        val paused = CountDownLatch(1)
        val release = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/video.mkv") { exchange ->
            exchange.sendResponseHeaders(200, 2)
            exchange.responseBody.write(1)
            exchange.responseBody.flush()
            release.await(15, TimeUnit.SECONDS)
            exchange.close()
        }
        server.start()

        val fileName = "pause-test-${System.nanoTime()}.mkv"
        try {
            val handle = DownloadsPlatformDownloader.start(
                request = DownloadPlatformRequest(
                    testItem("http://127.0.0.1:${server.address.port}/video.mkv", fileName),
                ),
                onProgress = { _, _ -> headersReceived.countDown() },
                onSuccess = { _, _ -> },
                onFailure = {},
                onPaused = { paused.countDown() },
                onQueued = {},
            )
            assertTrue(headersReceived.await(5, TimeUnit.SECONDS))
            handle.cancel()
            assertTrue(paused.await(5, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            server.stop(0)
            DownloadsPlatformDownloader.removePartialFile(fileName)
        }
    }

    @Test
    fun resumesOnlyWhenTheResponseStartsAtTheRequestedByte() {
        val payload = "complete video".encodeToByteArray()
        val rangeHeaders = mutableListOf<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/video.mkv") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            synchronized(rangeHeaders) { rangeHeaders += range }
            if (range != null) {
                exchange.responseHeaders.add("Content-Range", "bytes 0-${payload.size - 1}/${payload.size}")
            }
            exchange.sendResponseHeaders(if (range != null) 206 else 200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()

        val fileName = "nuvio-range-test-${System.nanoTime()}.mkv"
        val downloadsDir = DesktopStorage.rootDir.resolve("downloads").toFile().apply { mkdirs() }
        val partial = File(downloadsDir, "$fileName.part")
        val destination = File(downloadsDir, fileName)
        val completed = CountDownLatch(1)
        var failureMessage: String? = null

        try {
            partial.writeBytes(payload.copyOfRange(0, 4))
            writeValidatorSidecar(
                partial,
                sourceUrl = "http://127.0.0.1:${server.address.port}/video.mkv",
                totalBytes = payload.size.toLong(),
            )
            DownloadsPlatformDownloader.start(
                request = DownloadPlatformRequest(
                    testItem("http://127.0.0.1:${server.address.port}/video.mkv", fileName),
                ),
                onProgress = { _, _ -> },
                onSuccess = { _, _ -> completed.countDown() },
                onFailure = { message ->
                    failureMessage = message
                    completed.countDown()
                },
                onPaused = { completed.countDown() },
                onQueued = {},
            )

            assertTrue(completed.await(10, TimeUnit.SECONDS), "download did not finish")
            assertNull(failureMessage)
            assertContentEquals(payload, destination.readBytes())
            synchronized(rangeHeaders) { assertEquals(listOf("bytes=4-", null), rangeHeaders) }
        } finally {
            server.stop(0)
            destination.delete()
            partial.delete()
        }
    }

    @Test
    fun completeZeroBasedPartialResponseCanSatisfyAFullRequest() =
        downloadFromZeroBasedPartialResponse(firstResponseLimit = Int.MAX_VALUE)

    @Test
    fun shortZeroBasedPartialResponseResumesAtTheNextByte() =
        downloadFromZeroBasedPartialResponse(firstResponseLimit = 4)

    private fun downloadFromZeroBasedPartialResponse(firstResponseLimit: Int) {
        val payload = "complete video".encodeToByteArray()
        val firstResponseEnd = minOf(firstResponseLimit, payload.size)
        val requestedRanges = mutableListOf<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/video.mkv") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            synchronized(requestedRanges) { requestedRanges += range }
            val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
            val end = if (range == null) firstResponseEnd else payload.size
            val body = payload.copyOfRange(start, end)
            exchange.responseHeaders.add("Content-Range", "bytes $start-${end - 1}/${payload.size}")
            exchange.sendResponseHeaders(206, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        val fileName = "nuvio-full-range-test-${System.nanoTime()}.mkv"
        val downloadsDir = DesktopStorage.rootDir.resolve("downloads").toFile()
        val destination = File(downloadsDir, fileName)
        val completed = CountDownLatch(1)
        var failureMessage: String? = null
        try {
            DownloadsPlatformDownloader.start(
                request = DownloadPlatformRequest(
                    testItem("http://127.0.0.1:${server.address.port}/video.mkv", fileName),
                ),
                onProgress = { _, _ -> },
                onSuccess = { _, _ -> completed.countDown() },
                onFailure = { message ->
                    failureMessage = message
                    completed.countDown()
                },
                onPaused = { completed.countDown() },
                onQueued = {},
            )

            assertTrue(completed.await(10, TimeUnit.SECONDS), "download did not finish")
            assertNull(failureMessage)
            assertContentEquals(payload, destination.readBytes())
            val expectedRanges: List<String?> = if (firstResponseEnd == payload.size) {
                listOf(null)
            } else {
                listOf(null, "bytes=$firstResponseEnd-")
            }
            synchronized(requestedRanges) { assertEquals(expectedRanges, requestedRanges) }
        } finally {
            server.stop(0)
            destination.delete()
            File(downloadsDir, "$fileName.part").delete()
        }
    }

    @Test
    fun completePartialIsFinalizedOn416InsteadOfRedownloading() {
        val payload = "complete video".encodeToByteArray()
        val requestCount = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/video.mkv") { exchange ->
            requestCount.incrementAndGet()
            // Partial already holds every byte: range start == total size.
            exchange.responseHeaders.add("Content-Range", "bytes */${payload.size}")
            exchange.sendResponseHeaders(416, -1)
            exchange.close()
        }
        server.start()

        val fileName = "nuvio-complete-partial-test-${System.nanoTime()}.mkv"
        val downloadsDir = DesktopStorage.rootDir.resolve("downloads").toFile().apply { mkdirs() }
        val partial = File(downloadsDir, "$fileName.part")
        val destination = File(downloadsDir, fileName)
        val completed = CountDownLatch(1)
        var failureMessage: String? = null
        try {
            partial.writeBytes(payload)
            writeValidatorSidecar(
                partial,
                sourceUrl = "http://127.0.0.1:${server.address.port}/video.mkv",
                totalBytes = payload.size.toLong(),
            )
            DownloadsPlatformDownloader.start(
                request = DownloadPlatformRequest(
                    testItem("http://127.0.0.1:${server.address.port}/video.mkv", fileName),
                ),
                onProgress = { _, _ -> },
                onSuccess = { _, _ -> completed.countDown() },
                onFailure = { message ->
                    failureMessage = message
                    completed.countDown()
                },
                onPaused = { completed.countDown() },
                onQueued = {},
            )

            assertTrue(completed.await(10, TimeUnit.SECONDS), "download did not finish")
            assertNull(failureMessage)
            assertContentEquals(payload, destination.readBytes())
            assertFalse(partial.exists(), "partial should be renamed into place")
            assertEquals(1, requestCount.get(), "complete partial must not re-download")
        } finally {
            server.stop(0)
            destination.delete()
            partial.delete()
        }
    }

    @Test
    fun cancellingARunningDownloadDeletesItsPartialFile() {
        val payload = ByteArray(1024 * 1024) { 7 }
        val release = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/video.mkv") { exchange ->
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.write(payload, 0, 4096)
            exchange.responseBody.flush()
            release.await(15, TimeUnit.SECONDS)
            exchange.close()
        }
        server.start()

        val fileName = "nuvio-cancel-test-${System.nanoTime()}.mkv"
        val downloadsDir = DesktopStorage.rootDir.resolve("downloads").toFile()
        val partial = File(downloadsDir, "$fileName.part")
        val started = CountDownLatch(1)
        val paused = CountDownLatch(1)
        try {
            val handle = DownloadsPlatformDownloader.start(
                request = DownloadPlatformRequest(
                    testItem("http://127.0.0.1:${server.address.port}/video.mkv", fileName),
                ),
                onProgress = { downloaded, _ -> if (downloaded > 0) started.countDown() },
                onSuccess = { _, _ -> },
                onFailure = {},
                onPaused = { paused.countDown() },
                onQueued = {},
            )
            assertTrue(started.await(10, TimeUnit.SECONDS), "download did not start")
            // Same order as DownloadsRepository.cancelDownloads.
            handle.cancel()
            DownloadsPlatformDownloader.removePartialFile(fileName)
            assertTrue(paused.await(10, TimeUnit.SECONDS), "download did not stop")
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (partial.exists() && System.nanoTime() < deadline) Thread.sleep(25)
            assertFalse(partial.exists(), "cancelled download left its .part file behind")
        } finally {
            release.countDown()
            server.stop(0)
            partial.delete()
            File(downloadsDir, fileName).delete()
        }
    }

    @Test
    fun queuedPartialIsAdoptedIntoTheNewDownloadLocation() {
        val payload = "complete video".encodeToByteArray()
        val rangeHeaders = mutableListOf<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/video.mkv") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            synchronized(rangeHeaders) { rangeHeaders += range }
            val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
            val body = payload.copyOfRange(start, payload.size)
            if (start > 0) {
                exchange.responseHeaders.add("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
            }
            exchange.sendResponseHeaders(if (start > 0) 206 else 200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        val fileName = "nuvio-location-test-${System.nanoTime()}.mkv"
        val oldDir = Files.createTempDirectory("nuvio-old-location").toFile()
        val newDir = Files.createTempDirectory("nuvio-new-location").toFile()
        DownloadsSettingsRepository.ensureLoaded()
        val originalLocation = DownloadsSettingsRepository.downloadLocationUri.value
        val completed = CountDownLatch(1)
        var failureMessage: String? = null
        try {
            // Partial downloaded under the old location, then location changes
            // before the queued/paused transfer resumes.
            File(oldDir, "$fileName.part").writeBytes(payload.copyOfRange(0, 4))
            writeValidatorSidecar(
                File(oldDir, "$fileName.part"),
                sourceUrl = "http://127.0.0.1:${server.address.port}/video.mkv",
                totalBytes = payload.size.toLong(),
            )
            DownloadsSettingsRepository.setDownloadLocationUri(oldDir.absolutePath)
            DownloadsSettingsRepository.setDownloadLocationUri(newDir.absolutePath)
            DownloadsPlatformDownloader.start(
                request = DownloadPlatformRequest(
                    testItem("http://127.0.0.1:${server.address.port}/video.mkv", fileName),
                ),
                onProgress = { _, _ -> },
                onSuccess = { _, _ -> completed.countDown() },
                onFailure = { message ->
                    failureMessage = message
                    completed.countDown()
                },
                onPaused = { completed.countDown() },
                onQueued = {},
            )

            assertTrue(completed.await(10, TimeUnit.SECONDS), "download did not finish")
            assertNull(failureMessage)
            assertContentEquals(payload, File(newDir, fileName).readBytes())
            assertFalse(File(oldDir, "$fileName.part").exists(), "partial should move to the new location")
            assertFalse(File(newDir, "$fileName.part").exists())
            synchronized(rangeHeaders) { assertEquals<List<String?>>(listOf("bytes=4-"), rangeHeaders) }
        } finally {
            server.stop(0)
            DownloadsSettingsRepository.setDownloadLocationUri(originalLocation)
            oldDir.deleteRecursively()
            newDir.deleteRecursively()
        }
    }

    @Test
    fun validatorMismatchRestartsInsteadOfAppendingToAChangedResource() {
        val payloadA = "aaaaaaaaaaaaaa".encodeToByteArray()
        val payloadB = "BBBBBBBBBBBBBB".encodeToByteArray()
        val rangeHeaders = mutableListOf<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/video.mkv") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            synchronized(rangeHeaders) { rangeHeaders += range }
            val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
            val body = payloadB.copyOfRange(start, payloadB.size)
            exchange.responseHeaders.add("ETag", "\"encode-b\"")
            if (start > 0) {
                exchange.responseHeaders.add(
                    "Content-Range",
                    "bytes $start-${payloadB.size - 1}/${payloadB.size}",
                )
            }
            exchange.sendResponseHeaders(if (start > 0) 206 else 200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        val fileName = "nuvio-validator-test-${System.nanoTime()}.mkv"
        val downloadsDir = DesktopStorage.rootDir.resolve("downloads").toFile().apply { mkdirs() }
        val partial = File(downloadsDir, "$fileName.part")
        val destination = File(downloadsDir, fileName)
        val completed = CountDownLatch(1)
        var failureMessage: String? = null
        try {
            // Partial holds the head of encode A; the URL now serves B.
            partial.writeBytes(payloadA.copyOfRange(0, 4))
            writeValidatorSidecar(
                partial,
                sourceUrl = "http://127.0.0.1:${server.address.port}/video.mkv",
                totalBytes = payloadA.size.toLong(),
                etag = "\"encode-a\"",
            )
            DownloadsPlatformDownloader.start(
                request = DownloadPlatformRequest(
                    testItem("http://127.0.0.1:${server.address.port}/video.mkv", fileName),
                ),
                onProgress = { _, _ -> },
                onSuccess = { _, _ -> completed.countDown() },
                onFailure = { message ->
                    failureMessage = message
                    completed.countDown()
                },
                onPaused = { completed.countDown() },
                onQueued = {},
            )

            assertTrue(completed.await(10, TimeUnit.SECONDS), "download did not finish")
            assertNull(failureMessage)
            // Whole file is encode B, not head-of-A + tail-of-B.
            assertContentEquals(payloadB, destination.readBytes())
            synchronized(rangeHeaders) { assertEquals(listOf("bytes=4-", null), rangeHeaders) }
        } finally {
            server.stop(0)
            destination.delete()
            partial.delete()
            File(downloadsDir, "$fileName.part.meta").delete()
        }
    }

    @Test
    fun storedPathsOutsideDownloadDirsAreNotDeletedOrResolved() {
        val outside = Files.createTempFile("nuvio-outside-downloads", ".mkv").toFile()
        try {
            outside.writeBytes(byteArrayOf(1, 2, 3))
            assertFalse(
                DownloadsPlatformDownloader.removeFile(outside.toURI().toString()),
                "removeFile must refuse paths outside the download directories",
            )
            assertTrue(outside.exists(), "outside file must survive")
            assertNull(
                DownloadsPlatformDownloader.resolveLocalFileUri(
                    outside.toURI().toString(),
                    "../${outside.name}",
                ),
            )
            assertFalse(DownloadsPlatformDownloader.removePartialFile("../../etc/passwd"))
        } finally {
            outside.delete()
        }
    }

    private fun writeValidatorSidecar(
        partial: File,
        sourceUrl: String,
        totalBytes: Long,
        etag: String? = null,
    ) {
        File(partial.parentFile, partial.name + ".meta").writeText(
            buildString {
                appendLine("identity=$sourceUrl")
                etag?.let { appendLine("etag=$it") }
                appendLine("totalBytes=$totalBytes")
            },
        )
    }

    private fun testItem(sourceUrl: String, fileName: String) = DownloadItem(
        id = "resume-test",
        contentType = "movie",
        parentMetaId = "tt0000000",
        parentMetaType = "movie",
        videoId = "tt0000000",
        title = "Resume test",
        streamTitle = "Resume test",
        providerName = "test",
        sourceUrl = sourceUrl,
        fileName = fileName,
        status = DownloadStatus.Downloading,
        createdAtEpochMs = 0L,
        updatedAtEpochMs = 0L,
    )
}
