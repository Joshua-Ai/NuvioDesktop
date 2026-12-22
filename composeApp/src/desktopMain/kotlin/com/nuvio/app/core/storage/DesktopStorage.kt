package com.nuvio.app.core.storage

import co.touchlab.kermit.Logger
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Comparator
import java.util.Locale
import java.util.Properties
import kotlin.io.path.exists

/**
 * Desktop key/value stores, one `.properties` file per store in the app-data directory.
 *
 * Plain [store]s hold preferences as-is. Credential-bearing stores must use [secureStore]:
 * every value is AES-256-GCM encrypted at rest with a data key held by the OS (Windows DPAPI /
 * macOS Keychain / Linux Secret Service, documented fallback file otherwise — see
 * [DesktopCredentialKey]). The API is identical either way, so callers never see ciphertext.
 *
 * Migration: a secure store whose file still holds legacy plaintext (written before this
 * existed, or by an older build) is re-encrypted in place on first load once the OS key is
 * available; values stay readable throughout. If the OS key is unavailable (locked keyring,
 * DPAPI failure), existing ciphertext is preserved untouched, encrypted reads return null,
 * and new writes live in memory for the session only — plaintext is never written back.
 */
internal object DesktopStorage {
    /** Default download directory under [rootDir]; must match DownloadsPlatformDownloader. */
    internal const val DEFAULT_DOWNLOADS_DIR_NAME = "downloads"

    private val json = Json { ignoreUnknownKeys = true }
    private val log = Logger.withTag("DesktopStorage")
    private val stores = mutableMapOf<String, Store>()

    val rootDir: Path by lazy {
        resolveAppDataDir().also { Files.createDirectories(it) }
    }

    val cacheDir: Path by lazy {
        runCatching { resolveCacheDir().also { Files.createDirectories(it) } }
            .getOrElse {
                Paths.get(System.getProperty("java.io.tmpdir")).resolve("nuvio-cache")
                    .also { Files.createDirectories(it) }
            }
    }

    fun store(name: String): Store = synchronized(stores) {
        stores.getOrPut(name) { Store(name, rootDir.resolve("$name.properties")) }
    }

    /**
     * A store whose values are encrypted at rest under OS key protection. Use for anything
     * holding tokens, API keys, passwords or PINs. If the same store was already opened via
     * [store], it is upgraded in place (and its plaintext migrated) so mixed callers stay safe.
     */
    fun secureStore(name: String): Store = synchronized(stores) {
        stores.getOrPut(name) { Store(name, rootDir.resolve("$name.properties")) }
            .also(Store::markSensitive)
    }

    fun wipe() {
        synchronized(stores) {
            stores.values.forEach(Store::clearInMemory)
            stores.clear()
        }
        try {
            // Completed downloads in the default location survive sign-out
            // (Android/iOS parity, downloads-final H1): they live under
            // rootDir/downloads (DownloadsPlatformDownloader's
            // defaultDownloadsDir), so that subtree is excluded here.
            // Unfinished partials are removed before this wipe by the
            // desktop account cleaner; download records do not survive
            // (the encrypted store and its key are wiped below, as records
            // carry source URLs/headers), so kept files are orphans the
            // user still owns on disk, exactly like custom-location files.
            deleteContentsExcept(rootDir, listOf(rootDir.resolve(DEFAULT_DOWNLOADS_DIR_NAME)))
        } finally {
            // The DEK lives outside the app-data directory on macOS/Linux; deleting it also
            // renders any ciphertext that survived file deletion permanently unreadable.
            DesktopCredentialKey.delete(rootDir)
        }
    }

    /**
     * Deletes everything under [root] except [root] itself and the
     * [preserved] subtrees (a preserved path and everything under it).
     * Symlinks are deleted, not followed: [Files.walk] does not follow
     * them, so a preserved symlink is kept as a link and its target is
     * never walked. Best-effort per path, like the wipe it serves.
     * Extracted from [wipe] so the exclusion is testable without touching
     * the real app-data directory.
     */
    internal fun deleteContentsExcept(root: Path, preserved: List<Path>) {
        if (!root.exists()) return
        val preservedRoots = preserved.map { it.toAbsolutePath().normalize() }
        Files.walk(root).use { stream ->
            stream
                .sorted(Comparator.reverseOrder())
                .filter { it != root }
                .filter { path ->
                    val normalized = path.toAbsolutePath().normalize()
                    preservedRoots.none { normalized == it || normalized.startsWith(it) }
                }
                .forEach { path -> runCatching { Files.deleteIfExists(path) } }
        }
    }

    private fun resolveAppDataDir(): Path {
        val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        val userHome = Paths.get(System.getProperty("user.home").orEmpty())
        return when {
            osName.contains("mac") -> userHome.resolve("Library/Application Support/Nuvio")
            osName.contains("win") -> {
                val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
                (appData?.let(Paths::get) ?: userHome.resolve("AppData/Roaming")).resolve("Nuvio")
            }
            else -> {
                val xdgConfig = System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }
                (xdgConfig?.let(Paths::get) ?: userHome.resolve(".config")).resolve("nuvio")
            }
        }
    }

    private fun resolveCacheDir(): Path {
        val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        val userHome = Paths.get(System.getProperty("user.home").orEmpty())
        return when {
            osName.contains("mac") -> userHome.resolve("Library/Caches/Nuvio")
            osName.contains("win") -> {
                val localAppData = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
                (localAppData?.let(Paths::get) ?: userHome.resolve("AppData/Local")).resolve("Nuvio/Cache")
            }
            else -> {
                val xdgCache = System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() }
                (xdgCache?.let(Paths::get) ?: userHome.resolve(".cache")).resolve("nuvio")
            }
        }
    }

    internal class Store(
        private val name: String,
        private val file: Path,
    ) {
        constructor(file: Path) : this(
            file.fileName.toString().removeSuffix(".properties"),
            file,
        )

        private val lock = Any()

        /** On-disk representation: ciphertext values for secure stores, plaintext otherwise. */
        private val properties = Properties()

        /** Session-only plaintext shadow used while the OS key is unavailable. */
        private val overlay = mutableMapOf<String, String?>()
        private var loaded = false
        private var sensitive = false
        private var encryptedFormat = false

        fun markSensitive(): Unit = synchronized(lock) {
            if (sensitive) return
            sensitive = true
            if (loaded) migratePlaintextLocked()
        }

        fun contains(key: String): Boolean = synchronized(lock) {
            ensureLoaded()
            if (key == FORMAT_MARKER_KEY) return false
            overlay.containsKey(key) && overlay[key] != null || properties.containsKey(key)
        }

        fun getString(key: String): String? = synchronized(lock) {
            ensureLoaded()
            if (key == FORMAT_MARKER_KEY) return null
            if (overlay.containsKey(key)) return overlay[key]
            val raw = properties.getProperty(key) ?: return null
            if (!sensitive || !raw.startsWith(DesktopCredentialCipher.PREFIX)) return raw
            val dek = DesktopCredentialKey.key(keyDirectory()) ?: return null
            DesktopCredentialCipher.decrypt(dek, name, key, raw)
        }

        fun putString(key: String, value: String?): Unit = synchronized(lock) {
            ensureLoaded()
            if (value == null) {
                overlay.remove(key)
                if (properties.remove(key) != null) persist()
                return
            }
            if (!sensitive) {
                overlay.remove(key)
                if (properties.setProperty(key, value) != value) persist()
                return
            }
            val dek = DesktopCredentialKey.key(keyDirectory())
            if (dek == null) {
                // OS key unavailable: keep the value for this session only, never on disk
                // in plaintext. Any older ciphertext stays untouched.
                overlay[key] = value
                return
            }
            overlay.remove(key)
            val existing = properties.getProperty(key)
            if (existing != null &&
                DesktopCredentialCipher.decrypt(dek, name, key, existing) == value
            ) {
                return
            }
            properties.setProperty(key, DesktopCredentialCipher.encrypt(dek, name, key, value))
            encryptedFormat = true
            persist()
        }

        /**
         * Batch write with a single [persist]: one geometry save during a
         * window drag must not rewrite the whole file once per key, and the
         * set must not tear (new x with old y/width/height) on a crash.
         * Null values remove their keys. No-op when nothing changed.
         */
        fun putAll(values: Map<String, String?>): Unit = synchronized(lock) {
            ensureLoaded()
            if (values.isEmpty()) return
            if (!sensitive) {
                var changed = false
                values.forEach { (key, value) ->
                    overlay.remove(key)
                    if (value == null) {
                        if (properties.remove(key) != null) changed = true
                    } else if (properties.setProperty(key, value) != value) {
                        changed = true
                    }
                }
                if (changed) persist()
                return
            }
            val dek = DesktopCredentialKey.key(keyDirectory())
            if (dek == null) {
                values.forEach { (key, value) -> overlay[key] = value }
                return
            }
            var changed = false
            values.forEach { (key, value) ->
                overlay.remove(key)
                if (value == null) {
                    if (properties.remove(key) != null) changed = true
                } else {
                    val existing = properties.getProperty(key)
                    if (existing == null ||
                        DesktopCredentialCipher.decrypt(dek, name, key, existing) != value
                    ) {
                        properties.setProperty(
                            key,
                            DesktopCredentialCipher.encrypt(dek, name, key, value),
                        )
                        encryptedFormat = true
                        changed = true
                    }
                }
            }
            if (changed) persist()
        }

        fun getBoolean(key: String): Boolean? =
            getString(key)?.toBooleanStrictOrNull()

        fun putBoolean(key: String, value: Boolean) {
            putString(key, value.toString())
        }

        fun getInt(key: String): Int? =
            getString(key)?.toIntOrNull()

        fun putInt(key: String, value: Int) {
            putString(key, value.toString())
        }

        fun getFloat(key: String): Float? =
            getString(key)?.toFloatOrNull()

        fun putFloat(key: String, value: Float) {
            putString(key, value.toString())
        }

        fun getStringSet(key: String): Set<String>? =
            getString(key)?.let { payload ->
                runCatching { json.decodeFromString<List<String>>(payload).toSet() }.getOrNull()
            }

        fun putStringSet(key: String, values: Set<String>) {
            putString(key, json.encodeToString(values.toList()))
        }

        fun remove(key: String) = synchronized(lock) {
            ensureLoaded()
            overlay.remove(key)
            if (properties.remove(key) != null) persist()
        }

        /** Removes every key of this store. */
        fun clear() = synchronized(lock) {
            ensureLoaded()
            overlay.clear()
            if (properties.isNotEmpty()) {
                properties.clear()
                persist()
            }
        }

        /** Removes every key starting with [prefix] (per-profile cache sweeps). */
        fun removeByPrefix(prefix: String) = synchronized(lock) {
            ensureLoaded()
            val keys = (properties.stringPropertyNames() + overlay.keys)
                .filter { it.startsWith(prefix) }
            var changed = false
            keys.forEach { key ->
                overlay.remove(key)
                if (properties.remove(key) != null) changed = true
            }
            if (changed) persist()
        }

        fun removeAll(keys: Iterable<String>) = synchronized(lock) {
            ensureLoaded()
            var changed = false
            keys.forEach { key ->
                overlay.remove(key)
                if (properties.remove(key) != null) changed = true
            }
            if (changed) persist()
        }

        fun clearInMemory() = synchronized(lock) {
            properties.clear()
            overlay.clear()
            loaded = false
            encryptedFormat = false
        }

        private fun keyDirectory(): Path = file.parent ?: rootDir

        private fun ensureLoaded() {
            if (loaded) return
            loaded = true
            properties.clear()
            overlay.clear()
            encryptedFormat = false
            if (file.exists()) {
                runCatching {
                    Files.newInputStream(file).use { input ->
                        properties.load(input)
                    }
                }
                encryptedFormat = properties.remove(FORMAT_MARKER_KEY) != null
            }
            if (sensitive) migratePlaintextLocked()
        }

        /**
         * Re-encrypts any plaintext values in place (legacy files, or stragglers written by
         * an older build into an already-migrated file). No-op while the OS key is
         * unavailable; plaintext then stays readable and migration retries next launch.
         */
        private fun migratePlaintextLocked() {
            val plaintextKeys = properties.stringPropertyNames()
                .filter { key ->
                    !properties.getProperty(key).startsWith(DesktopCredentialCipher.PREFIX) ||
                        !encryptedFormat
                }
            if (plaintextKeys.isEmpty()) return
            val dek = DesktopCredentialKey.key(keyDirectory()) ?: return
            plaintextKeys.forEach { key ->
                val plaintext = properties.getProperty(key)
                properties.setProperty(
                    key,
                    DesktopCredentialCipher.encrypt(dek, name, key, plaintext),
                )
            }
            encryptedFormat = true
            persist()
            log.i { "migrated ${plaintextKeys.size} plaintext value(s) in secure store $name" }
        }

        private fun persist() {
            runCatching {
                val snapshot = Properties()
                snapshot.putAll(properties)
                if (sensitive && encryptedFormat) {
                    snapshot.setProperty(FORMAT_MARKER_KEY, "1")
                }
                DesktopCache.writeAtomically(file) { pending ->
                    Files.newOutputStream(pending).use { output ->
                        snapshot.store(output, "Nuvio desktop preferences")
                    }
                }
                if (sensitive) DesktopCredentialKey.restrictToOwner(file)
            }.onFailure { error -> log.w(error) { "could not save ${file.fileName}" } }
        }

        private companion object {
            const val FORMAT_MARKER_KEY = "__nuvio_encrypted_v1"
        }
    }
}
