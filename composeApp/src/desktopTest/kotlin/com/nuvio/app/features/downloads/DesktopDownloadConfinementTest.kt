package com.nuvio.app.features.downloads

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopDownloadConfinementTest {
    @Test
    fun bareFileNameRejectsTraversalReservedAndPartialNames() {
        assertTrue(isBareDownloadFileName("Show S01E01_abc.mkv"))
        assertFalse(isBareDownloadFileName("../../etc/passwd"))
        assertFalse(isBareDownloadFileName("..\\..\\windows\\x.mkv"))
        assertFalse(isBareDownloadFileName("C:x.mkv"))
        assertFalse(isBareDownloadFileName("CON.mkv"))
        assertFalse(isBareDownloadFileName("nul"))
        assertFalse(isBareDownloadFileName("movie.mkv."))
        assertFalse(isBareDownloadFileName("movie.mkv "))
        assertFalse(isBareDownloadFileName("movie.mkv.part"))
        assertFalse(isBareDownloadFileName("movie.mkv.part.meta"))
    }

    @Test
    fun confinedFileStaysInsideDownloadDirectory() {
        val dir = Files.createTempDirectory("nuvio-confine").toFile()
        try {
            assertNotNull(DownloadsPlatformDownloader.confinedFile(dir, "movie.mkv"))
            assertNull(DownloadsPlatformDownloader.confinedFile(dir, "../movie.mkv"))
            assertNull(DownloadsPlatformDownloader.confinedFile(dir, "CON.mkv"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun subtitleStorageRejectsTraversalNamesAndRemovesNestedTree() {
        val dir = Files.createTempDirectory("nuvio-subs").toFile()
        try {
            val video = File(dir, "movie.mkv").apply { writeBytes(byteArrayOf(1)) }
            val storage = DownloadSubtitleStorage(video.toURI().toString())
            assertNull(storage.read("../movie.mkv"))
            assertNull(storage.read("..\\movie.mkv"))
            storage.write("manifest.json", "{}")
            val nested = File(dir, "movie.mkv.subtitles/nested/deep")
            nested.mkdirs()
            File(nested, "track.srt").writeText("x")
            storage.remove()
            assertFalse(File(dir, "movie.mkv.subtitles").exists())
            assertTrue(video.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
