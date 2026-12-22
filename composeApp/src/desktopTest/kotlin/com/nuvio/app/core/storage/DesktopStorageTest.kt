package com.nuvio.app.core.storage

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopStorageTest {
    @AfterTest
    fun resetCredentialKey() {
        DesktopCredentialKey.providerOverride = null
        DesktopCredentialKey.resetForTest()
    }

    @Test
    fun unchanged_operations_do_not_rewrite_the_store() {
        val directory = Files.createTempDirectory("desktop-storage-test")
        val file = directory.resolve("preferences.properties")
        try {
            val store = DesktopStorage.Store(file)
            store.putString("key", "value")
            val sentinel = FileTime.fromMillis(1_000L)
            Files.setLastModifiedTime(file, sentinel)

            store.putString("key", "value")
            store.remove("missing")
            store.removeAll(listOf("also-missing"))

            assertEquals(sentinel, Files.getLastModifiedTime(file))

            store.putString("key", "updated")

            assertNotEquals(sentinel, Files.getLastModifiedTime(file))
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(directory)
        }
    }

    @Test
    fun secure_store_migrates_legacy_plaintext_and_round_trips() {
        val directory = Files.createTempDirectory("desktop-secure-storage-test")
        val file = directory.resolve("nuvio_wetrakr_auth.properties")
        try {
            Files.writeString(file, "wetrakr_auth_payload_1=secret-refresh-token\n")
            DesktopCredentialKey.providerOverride = FakeKeyProvider()

            val store = secureStore(file)
            assertEquals("secret-refresh-token", store.getString("wetrakr_auth_payload_1"))

            val onDisk = Files.readString(file)
            assertFalse(onDisk.contains("secret-refresh-token"))
            assertTrue(onDisk.contains("enc\\:v1\\:") || onDisk.contains("enc:v1:"))

            // A fresh instance (next launch) reads the migrated ciphertext.
            assertEquals(
                "secret-refresh-token",
                secureStore(file).getString("wetrakr_auth_payload_1"),
            )

            // Unchanged secure writes do not rewrite the file.
            val sentinel = FileTime.fromMillis(1_000L)
            Files.setLastModifiedTime(file, sentinel)
            store.putString("wetrakr_auth_payload_1", "secret-refresh-token")
            assertEquals(sentinel, Files.getLastModifiedTime(file))

            store.putString("wetrakr_auth_payload_1", "rotated-token")
            assertEquals("rotated-token", secureStore(file).getString("wetrakr_auth_payload_1"))
            assertFalse(Files.readString(file).contains("rotated-token"))
        } finally {
            deleteRecursively(directory)
        }
    }

    @Test
    fun secure_store_without_os_key_preserves_ciphertext_and_keeps_writes_in_memory() {
        val directory = Files.createTempDirectory("desktop-secure-storage-test")
        val file = directory.resolve("nuvio_publicmetadb_auth.properties")
        try {
            DesktopCredentialKey.providerOverride = FakeKeyProvider()
            secureStore(file).putString("publicmetadb_auth_payload_1", "api-key")
            val ciphertextOnDisk = Files.readString(file)

            // OS key becomes unavailable (locked keyring): fail closed, never plaintext.
            DesktopCredentialKey.providerOverride = FailingKeyProvider
            DesktopCredentialKey.resetForTest()

            val store = secureStore(file)
            assertNull(store.getString("publicmetadb_auth_payload_1"))

            store.putString("publicmetadb_auth_payload_1", "session-only-key")
            assertEquals("session-only-key", store.getString("publicmetadb_auth_payload_1"))
            assertEquals(ciphertextOnDisk, Files.readString(file))
            assertFalse(Files.readString(file).contains("session-only-key"))
        } finally {
            deleteRecursively(directory)
        }
    }

    @Test
    fun wipe_exclusion_keeps_completed_downloads_and_deletes_the_rest() {
        // downloads-final H1: sign-out wipe must not delete completed
        // downloads in the default location (rootDir/downloads).
        val root = Files.createTempDirectory("desktop-storage-wipe-test")
        try {
            val downloads = Files.createDirectories(
                root.resolve(DesktopStorage.DEFAULT_DOWNLOADS_DIR_NAME),
            )
            val completed = downloads.resolve("movie.mkv")
            Files.writeString(completed, "completed")
            val nested = Files.createDirectories(downloads.resolve("subtitles"))
            val sidecar = nested.resolve("movie.srt")
            Files.writeString(sidecar, "sidecar")
            // Sibling whose name merely starts with the preserved name is
            // not inside the preserved subtree and must still be wiped.
            val lookalike = Files.createDirectories(root.resolve("downloads-old"))
            val lookalikeFile = lookalike.resolve("stale.mkv")
            Files.writeString(lookalikeFile, "stale")
            val storeFile = root.resolve("nuvio_downloads.properties")
            Files.writeString(storeFile, "records")
            val cacheDir = Files.createDirectories(root.resolve("cache"))
            val cacheFile = cacheDir.resolve("blob")
            Files.writeString(cacheFile, "blob")

            DesktopStorage.deleteContentsExcept(
                root,
                listOf(root.resolve(DesktopStorage.DEFAULT_DOWNLOADS_DIR_NAME)),
            )

            assertTrue(Files.exists(root))
            assertEquals("completed", Files.readString(completed))
            assertEquals("sidecar", Files.readString(sidecar))
            assertFalse(Files.exists(lookalikeFile))
            assertFalse(Files.exists(lookalike))
            assertFalse(Files.exists(storeFile))
            assertFalse(Files.exists(cacheFile))
            assertFalse(Files.exists(cacheDir))
        } finally {
            deleteRecursively(root)
        }
    }

    private fun secureStore(file: Path): DesktopStorage.Store =
        DesktopStorage.Store(file).also(DesktopStorage.Store::markSensitive)

    private fun deleteRecursively(directory: Path) {
        Files.walk(directory).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }

    private class FakeKeyProvider : DesktopCredentialKey.Provider {
        override val mechanism: String = "test"
        private var stored: ByteArray? = null

        override fun load(): DesktopCredentialKey.LoadResult =
            stored?.let(DesktopCredentialKey.LoadResult::Found)
                ?: DesktopCredentialKey.LoadResult.NotFound

        override fun store(key: ByteArray): Boolean {
            stored = key
            return true
        }

        override fun delete() {
            stored = null
        }
    }

    private object FailingKeyProvider : DesktopCredentialKey.Provider {
        override val mechanism: String = "test-failing"
        override fun load(): DesktopCredentialKey.LoadResult =
            DesktopCredentialKey.LoadResult.Failed("locked")

        override fun store(key: ByteArray): Boolean = false
        override fun delete() = Unit
    }
}
