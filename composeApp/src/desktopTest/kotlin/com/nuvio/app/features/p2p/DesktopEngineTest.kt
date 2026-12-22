package com.nuvio.app.features.p2p

import com.nuvio.app.features.player.desktop.DesktopHostOs
import com.nuvio.engine.NuvioEngineRuntime
import com.nuvio.engine.NuvioStorageMode
import com.nuvio.engine.NuvioTorrentProfile
import com.nuvio.engine.NuvioUploadMode
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopEngineTest {
    @Test
    fun appOwnedRoutesDisableAutomaticInactivityExpiry() {
        val uploading = buildNuvioEngineConfig(
            stateDirectory = File("state"),
            cacheDirectory = File("cache"),
            uploadEnabled = true,
            torrentProfile = P2pTorrentProfile.FAST,
            cacheSize = P2pCacheSize.GB_5,
            memoryStorageCapacityBytes = MinP2pMemoryStorageBytes,
        )
        val downloadOnly = buildNuvioEngineConfig(
            stateDirectory = File("state"),
            cacheDirectory = File("cache"),
            uploadEnabled = false,
            torrentProfile = P2pTorrentProfile.SOFT,
            cacheSize = P2pCacheSize.NONE,
            memoryStorageCapacityBytes = MinP2pMemoryStorageBytes,
        )

        assertEquals(0, uploading.streamInactivityTimeoutMilliseconds)
        // Upload is capped by default, even on the Fast profile: never
        // unlimited while the engine is feeding playback.
        assertEquals(NuvioUploadMode.Limited, uploading.uploadMode)
        assertEquals(DefaultP2pUploadLimitBytesPerSecond, uploading.uploadLimitBytesPerSecond)
        assertEquals(NuvioTorrentProfile.Fast, uploading.torrentProfile)
        assertEquals(P2pCacheSize.GB_5.bytes, uploading.diskCacheCapacityBytes)
        assertEquals(NuvioUploadMode.Disabled, downloadOnly.uploadMode)
        assertEquals(0L, downloadOnly.uploadLimitBytesPerSecond)
        assertEquals(NuvioTorrentProfile.Soft, downloadOnly.torrentProfile)
        assertEquals(0L, downloadOnly.diskCacheCapacityBytes)
        assertEquals(NuvioStorageMode.Disk, uploading.storageMode)
        assertEquals(NuvioStorageMode.Disk, downloadOnly.storageMode)
    }

    @Test
    fun staleEngineConfigRefreshesWithoutKillingDownloadsNeedlessly() {
        // Current config: always reuse.
        assertEquals(
            P2pEngineRefreshAction.Reuse,
            p2pEngineRefreshAction(configMatches = true, hasActiveDownloads = true, forPlayback = true),
        )
        // Stale config, nothing running: recreate.
        assertEquals(
            P2pEngineRefreshAction.Recreate,
            p2pEngineRefreshAction(configMatches = false, hasActiveDownloads = false, forPlayback = false),
        )
        // Stale config + download + playback starting: demote the download
        // (it resumes behind the playback gate) and recreate with the
        // current caps instead of inheriting the download's engine.
        assertEquals(
            P2pEngineRefreshAction.DemoteDownloadsAndRecreate,
            p2pEngineRefreshAction(configMatches = false, hasActiveDownloads = true, forPlayback = true),
        )
        // A settings toggle alone never kills a running download.
        assertEquals(
            P2pEngineRefreshAction.Reuse,
            p2pEngineRefreshAction(configMatches = false, hasActiveDownloads = true, forPlayback = false),
        )
    }

    @Test
    fun performanceModeCapsEngineForLowEndHardware() {
        val config = buildNuvioEngineConfig(
            stateDirectory = File("state"),
            cacheDirectory = File("cache"),
            uploadEnabled = true,
            torrentProfile = P2pTorrentProfile.FAST,
            cacheSize = P2pCacheSize.MEMORY_ONLY,
            memoryStorageCapacityBytes = 1024L * 1024L * 1024L,
            performanceMode = true,
        )

        // Fewest peers, capped (not disabled) upload, smaller caches,
        // and a shorter warm window after the stream stops.
        assertEquals(NuvioTorrentProfile.Soft, config.torrentProfile)
        assertEquals(NuvioUploadMode.Limited, config.uploadMode)
        assertEquals(PerfP2pUploadLimitBytesPerSecond, config.uploadLimitBytesPerSecond)
        assertEquals(PerfP2pMemoryCacheBytes, config.memoryCacheCapacityBytes)
        assertEquals(PerfP2pMaxMemoryStorageBytes, config.memoryStorageCapacityBytes)
        assertEquals(PerfP2pWarmTorrentTimeoutMilliseconds, config.warmTorrentTimeoutMilliseconds)
        assertEquals(0, config.streamInactivityTimeoutMilliseconds)
    }

    @Test
    fun performanceModeKeepsUploadDisabledWhenUserDisabledIt() {
        val config = buildNuvioEngineConfig(
            stateDirectory = File("state"),
            cacheDirectory = File("cache"),
            uploadEnabled = false,
            torrentProfile = P2pTorrentProfile.BALANCED,
            cacheSize = P2pCacheSize.GB_2,
            memoryStorageCapacityBytes = MinP2pMemoryStorageBytes,
            performanceMode = true,
        )

        assertEquals(NuvioUploadMode.Disabled, config.uploadMode)
        assertEquals(0L, config.uploadLimitBytesPerSecond)
        // The user's disk cache choice is a cap, not a preallocation.
        assertEquals(P2pCacheSize.GB_2.bytes, config.diskCacheCapacityBytes)
    }

    @Test
    fun defaultConfigPinsEngineDefaultsExplicitly() {
        val config = buildNuvioEngineConfig(
            stateDirectory = File("state"),
            cacheDirectory = File("cache"),
            uploadEnabled = true,
            torrentProfile = P2pTorrentProfile.BALANCED,
            cacheSize = P2pCacheSize.GB_2,
            memoryStorageCapacityBytes = MinP2pMemoryStorageBytes,
        )

        assertEquals(NuvioTorrentProfile.Balanced, config.torrentProfile)
        assertEquals(NuvioUploadMode.Limited, config.uploadMode)
        assertEquals(DefaultP2pUploadLimitBytesPerSecond, config.uploadLimitBytesPerSecond)
        assertEquals(DefaultP2pMemoryCacheBytes, config.memoryCacheCapacityBytes)
        assertEquals(DefaultP2pWarmTorrentTimeoutMilliseconds, config.warmTorrentTimeoutMilliseconds)
    }

    @Test
    fun memoryOnlyCacheSelectsEngineMemoryStorage() {
        val config = buildNuvioEngineConfig(
            stateDirectory = File("state"),
            cacheDirectory = File("cache"),
            uploadEnabled = true,
            torrentProfile = P2pTorrentProfile.BALANCED,
            cacheSize = P2pCacheSize.MEMORY_ONLY,
            memoryStorageCapacityBytes = 256L * 1024L * 1024L,
        )

        assertEquals(NuvioStorageMode.Memory, config.storageMode)
        assertEquals(256L * 1024L * 1024L, config.memoryStorageCapacityBytes)
        assertEquals(0L, config.diskCacheCapacityBytes)
    }

    @Test
    fun memoryStorageCapacityFollowsSystemMemoryWithinDesktopBounds() {
        // Sized for a Surface Go 2 (4-8 GB), not RAM/8: 128 MiB on the
        // 4 GB model, 256 MiB cap from 8 GB up, 64 MiB floor/unknown.
        val mib = 1024L * 1024L
        val gib = 1024L * mib
        assertEquals(64L * mib, desktopP2pMemoryStorageCapacityBytes(0L))
        assertEquals(64L * mib, desktopP2pMemoryStorageCapacityBytes(512L * mib))
        assertEquals(128L * mib, desktopP2pMemoryStorageCapacityBytes(4L * gib))
        assertEquals(256L * mib, desktopP2pMemoryStorageCapacityBytes(8L * gib))
        assertEquals(MaxDesktopP2pMemoryStorageBytes, desktopP2pMemoryStorageCapacityBytes(64L * gib))
        assertEquals(128L * mib, PerfP2pMaxMemoryStorageBytes)
    }

    @Test
    fun preloadGateIsCappedByFileSizeAndHalvedInPerformanceMode() {
        val mib = 1024L * 1024L
        assertEquals(8L * mib, p2pPreloadGateBytes(performanceMode = false, fileSizeBytes = 2L * 1024L * mib))
        assertEquals(4L * mib, p2pPreloadGateBytes(performanceMode = true, fileSizeBytes = 2L * 1024L * mib))
        assertEquals(2L * mib, p2pPreloadGateBytes(performanceMode = false, fileSizeBytes = 2L * mib))
        assertEquals(8L * mib, p2pPreloadGateBytes(performanceMode = false, fileSizeBytes = 0L))
    }

    @Test
    fun inactiveTorrentPruningKeepsMostRecentAndProtected() {
        val lastUsed = mapOf("old" to 1L, "mid" to 2L, "recent" to 3L, "playing" to 0L)
        assertEquals(
            listOf("old"),
            selectP2pTorrentsToRemove(lastUsed, protectedTorrentIds = setOf("playing"), keepInactive = 2),
        )
        // Performance mode keeps no inactive torrents, but never the
        // playing/downloading ones.
        assertEquals(
            listOf("old", "mid", "recent"),
            selectP2pTorrentsToRemove(lastUsed, protectedTorrentIds = setOf("playing"), keepInactive = 0),
        )
        assertEquals(2, p2pRetainedInactiveTorrents(performanceMode = false))
        assertEquals(0, p2pRetainedInactiveTorrents(performanceMode = true))
    }

    @Test
    fun matchingUnsolicitedStopBecomesTerminalError() {
        assertEquals(
            P2pStreamingState.Error("stream expired after inactivity"),
            unexpectedStreamStopError(0L, "stream", "stream", "stream expired after inactivity", "unknown"),
        )
        assertEquals(
            P2pStreamingState.Error("unknown"),
            unexpectedStreamStopError(0L, "stream", "stream", "  ", "unknown"),
        )
    }

    @Test
    fun explicitAndStaleEventsAreIgnored() {
        assertNull(unexpectedStreamStopError(7L, "stream", "stream", "stopped", "unknown"))
        assertNull(unexpectedStreamStopError(0L, "old-stream", "stream", "stopped", "unknown"))
        assertNull(unexpectedTorrentError(9L, "torrent", "torrent", "failed", "unknown"))
        assertNull(unexpectedTorrentError(0L, "old-torrent", "torrent", "failed", "unknown"))
        assertNull(unexpectedTorrentError(0L, null, "torrent", "disk cache budget exceeded", "unknown"))
        assertEquals(
            P2pStreamingState.Error("file write failed"),
            unexpectedTorrentError(0L, "torrent", "torrent", "file write failed", "unknown"),
        )
    }

    @Test
    fun libraryNamesMatchPackagedFiles() {
        assertEquals("libnuvio_engine.dylib", DesktopEngineLibrary.libraryName(DesktopHostOs.MACOS))
        assertEquals("nuvio_engine.dll", DesktopEngineLibrary.libraryName(DesktopHostOs.WINDOWS))
        assertEquals("libnuvio_engine.so", DesktopEngineLibrary.libraryName(DesktopHostOs.LINUX))
    }

    @Test
    fun bundledEngineServesVerifiedTorrentDownloads() = runBlocking {
        val runtime = NuvioEngineRuntime.load(DesktopEngineLibrary.resolve())
        assertEquals("0.1.9", runtime.version)

        val root = Files.createTempDirectory("nuvio-engine-desktop-").toFile()
        try {
            val payload = "Local video fixture".encodeToByteArray()
            val sha1 = MessageDigest.getInstance("SHA-1")
            val info = "d6:lengthi${payload.size}e4:name9:video.mkv12:piece lengthi16384e6:pieces20:".encodeToByteArray() +
                sha1.digest(payload) + "7:privatei1ee".encodeToByteArray()
            val hash = sha1.digest(info).toHexString()
            val torrent = "d4:info".encodeToByteArray() + info + "e".encodeToByteArray()
            val cache = File(root, "cache")
            val directory = File(cache, "payload/$hash").apply { mkdirs() }
            File(directory, "video.mkv").writeBytes(payload)

            val engine = runtime.create(
                buildNuvioEngineConfig(
                    stateDirectory = File(root, "state").apply { mkdirs() },
                    cacheDirectory = cache,
                    uploadEnabled = false,
                    torrentProfile = P2pTorrentProfile.BALANCED,
                    cacheSize = P2pCacheSize.NONE,
                    memoryStorageCapacityBytes = MinP2pMemoryStorageBytes,
                ),
            )
            engine.use {
                withTimeout(15_000) {
                    assertEquals(hash, engine.addTorrent(torrent))
                    val stream = engine.prepareDownloadStream(
                        P2pStreamRequest(hash, fileIdx = 0),
                        knownTorrentIds = mutableSetOf(hash),
                        defaultTrackers = emptyList(),
                    )
                    try {
                        assertEquals(0, engine.readDownloadStats(stream.id).connectedPeers)
                        val connection = URI(stream.url).toURL().openConnection()
                        connection.connectTimeout = 5_000
                        connection.readTimeout = 5_000
                        assertContentEquals(payload, connection.getInputStream().use { it.readBytes() })
                    } finally {
                        engine.stopStream(stream.id)
                    }
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun nestedPayloadMovesToTheEnginePayloadDirectory() {
        val cacheDirectory = Files.createTempDirectory("nuvio-engine-cache-").toFile()
        try {
            val legacy = File(cacheDirectory, "payload/payload/$TORRENT_ID").apply { mkdirs() }
            File(legacy, "video.mkv").writeText("cached")

            migrateNestedPayloadDirectory(cacheDirectory)

            assertEquals("cached", File(cacheDirectory, "payload/$TORRENT_ID/video.mkv").readText())
            assertFalse(File(cacheDirectory, "payload/payload").exists())
        } finally {
            cacheDirectory.deleteRecursively()
        }
    }

    @Test
    fun nestedPayloadNeverReplacesCurrentPayload() {
        val cacheDirectory = Files.createTempDirectory("nuvio-engine-cache-").toFile()
        try {
            val current = File(cacheDirectory, "payload/$TORRENT_ID").apply { mkdirs() }
            File(current, "video.mkv").writeText("current")
            val legacy = File(cacheDirectory, "payload/payload/$TORRENT_ID").apply { mkdirs() }
            File(legacy, "video.mkv").writeText("stale")

            migrateNestedPayloadDirectory(cacheDirectory)

            assertEquals("current", File(current, "video.mkv").readText())
            assertFalse(File(cacheDirectory, "payload/payload").exists())
        } finally {
            cacheDirectory.deleteRecursively()
        }
    }

    @Test
    fun missingNestedPayloadLeavesCacheUntouched() {
        val cacheDirectory = Files.createTempDirectory("nuvio-engine-cache-").toFile()
        try {
            migrateNestedPayloadDirectory(cacheDirectory)

            assertTrue(cacheDirectory.listFiles().isNullOrEmpty())
        } finally {
            cacheDirectory.deleteRecursively()
        }
    }

    private companion object {
        const val TORRENT_ID = "0123456789abcdef0123456789abcdef01234567"
    }
}
