package com.nuvio.app.core.storage

import co.touchlab.kermit.Logger
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.WString
import com.sun.jna.ptr.PointerByReference
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.Struct
import org.freedesktop.dbus.Tuple
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.DBusMemberName
import org.freedesktop.dbus.annotations.Position
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBus
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.Variant
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.path.exists

/**
 * OS-backed protection for desktop credential stores (see [DesktopStorage.secureStore]).
 *
 * Envelope encryption: every value in a secure store is AES-256-GCM encrypted with a random
 * 256-bit data-encryption key (DEK). The DEK itself is held by the operating system, never
 * written next to the ciphertext in plaintext:
 *
 * - Windows: the DEK is wrapped with DPAPI (`CryptProtectData`, current-user scope, UI
 *   forbidden, app-specific optional entropy) via JNA; only the wrapped blob is kept in
 *   `nuvio_credential_key.dpapi` inside the app-data directory. A copied profile/backup is
 *   useless on another machine or user account.
 * - macOS: the DEK is a generic-password Keychain item (service `app.nuvio.desktop`,
 *   `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`, not synchronizable) via JNA against
 *   the Security framework. Nothing key-like is stored in the app-data directory.
 * - Linux: the DEK is a Secret Service item (org.freedesktop.secrets, via the existing
 *   dbus-java dependency; GNOME Keyring, KWallet, KeePassXC, ...), found by the attributes
 *   `application=app.nuvio.desktop`, `purpose=credential-encryption-key-v1`. A locked
 *   keyring raises the provider's own unlock prompt.
 *
 * Fallback: when no OS mechanism exists at all (Linux without a Secret Service provider,
 * unknown OS, missing native framework), the DEK is kept in `nuvio_credential_key.fallback`
 * in the app-data directory with owner-only (0600) POSIX permissions where supported. That
 * only defeats plaintext scanning of the store files themselves; anyone who can read the
 * whole app-data directory can decrypt. If a Secret Service later appears, the fallback key
 * is migrated into it and the file deleted.
 *
 * Failure semantics (fail closed, never silently downgrade):
 * - "Not found" (no DPAPI blob / no Keychain item / no Secret Service item) generates a fresh
 *   DEK. Ciphertext left behind by a manually deleted OS key stays unreadable and reads as
 *   absent; new writes work again.
 * - "Unavailable" (no provider at all) uses the documented fallback file above.
 * - Any other error (locked Keychain, DPAPI failure, dismissed unlock prompt, ...) yields no
 *   key for this process: existing ciphertext is left untouched on disk, reads of encrypted
 *   values return null, and new writes are kept in memory only for the session. Nothing is
 *   ever written back in plaintext, and no replacement key is generated over existing data.
 */
internal object DesktopCredentialKey {
    private val log = Logger.withTag("DesktopCredentialKey")
    private const val KEY_BYTES = 32
    private const val FALLBACK_FILE = "nuvio_credential_key.fallback"

    internal sealed interface LoadResult {
        class Found(val key: ByteArray) : LoadResult
        data object NotFound : LoadResult
        class Unavailable(val reason: String) : LoadResult
        class Failed(val reason: String) : LoadResult
    }

    internal interface Provider {
        val mechanism: String
        fun load(): LoadResult
        /** Returns true when [key] is durably held by the OS. */
        fun store(key: ByteArray): Boolean
        fun delete()
    }

    /** Test hook: replaces the OS provider. */
    @Volatile
    internal var providerOverride: Provider? = null

    private val lock = Any()
    private var resolved = false
    private var cachedKey: ByteArray? = null

    /** The DEK, or null when OS protection failed (see class doc). Resolved once per process. */
    fun key(rootDir: Path): ByteArray? = synchronized(lock) {
        if (!resolved) {
            resolved = true
            cachedKey = runCatching { resolve(rootDir) }
                .onFailure { error -> log.w(error) { "credential key resolution failed" } }
                .getOrNull()
        }
        cachedKey
    }

    /** Removes the OS-held DEK and any key files. Called by account wipe. */
    fun delete(rootDir: Path) = synchronized(lock) {
        runCatching { provider(rootDir).delete() }
            .onFailure { error -> log.w(error) { "could not delete OS credential key" } }
        runCatching { Files.deleteIfExists(rootDir.resolve(FALLBACK_FILE)) }
        cachedKey?.fill(0)
        cachedKey = null
        resolved = false
    }

    internal fun resetForTest() = synchronized(lock) {
        cachedKey = null
        resolved = false
    }

    private fun provider(rootDir: Path): Provider =
        providerOverride ?: when (hostOs()) {
            HostOs.WINDOWS -> WindowsDpapiProvider(rootDir)
            HostOs.MACOS -> MacKeychainProvider()
            HostOs.LINUX -> LinuxSecretServiceProvider()
            HostOs.UNKNOWN -> UnavailableProvider("unknown operating system")
        }

    private fun resolve(rootDir: Path): ByteArray? {
        val provider = provider(rootDir)
        return when (val result = provider.load()) {
            is LoadResult.Found -> {
                log.i { "credential key loaded from ${provider.mechanism}" }
                result.key
            }
            LoadResult.NotFound -> adoptOrCreate(rootDir, provider)
            is LoadResult.Unavailable -> {
                log.w { "OS credential protection unavailable (${result.reason}); using fallback key file" }
                fallbackKey(rootDir)
            }
            is LoadResult.Failed -> {
                log.w { "OS credential protection failed (${result.reason}); credentials are session-only" }
                null
            }
        }
    }

    private fun adoptOrCreate(rootDir: Path, provider: Provider): ByteArray? {
        // A fallback key from an earlier run without OS protection must be adopted, not
        // replaced, or every value encrypted with it would become unreadable.
        val existingFallback = readFallbackKey(rootDir)
        val key = existingFallback ?: ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes)
        if (!provider.store(key)) {
            log.w { "could not store credential key in ${provider.mechanism}; credentials are session-only" }
            return existingFallback
        }
        if (existingFallback != null) {
            runCatching { Files.deleteIfExists(rootDir.resolve(FALLBACK_FILE)) }
            log.i { "credential key migrated from fallback file into ${provider.mechanism}" }
        } else {
            log.i { "credential key created in ${provider.mechanism}" }
        }
        return key
    }

    private fun fallbackKey(rootDir: Path): ByteArray? {
        readFallbackKey(rootDir)?.let { return it }
        val key = ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes)
        val file = rootDir.resolve(FALLBACK_FILE)
        val written = runCatching {
            DesktopCache.writeAtomically(file) { pending ->
                Files.write(pending, Base64.getEncoder().encode(key))
            }
            restrictToOwner(file)
        }.onFailure { error -> log.w(error) { "could not write fallback credential key" } }.isSuccess
        return key.takeIf { written }
    }

    private fun readFallbackKey(rootDir: Path): ByteArray? {
        val file = rootDir.resolve(FALLBACK_FILE)
        if (!file.exists()) return null
        return runCatching {
            Base64.getDecoder().decode(Files.readAllBytes(file)).takeIf { it.size == KEY_BYTES }
        }.getOrNull()
    }

    internal fun restrictToOwner(file: Path) {
        runCatching {
            Files.setPosixFilePermissions(
                file,
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
        }
    }

    private enum class HostOs { WINDOWS, MACOS, LINUX, UNKNOWN }

    private fun hostOs(): HostOs {
        val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        return when {
            osName.contains("win") -> HostOs.WINDOWS
            osName.contains("mac") || osName.contains("darwin") -> HostOs.MACOS
            osName.contains("linux") -> HostOs.LINUX
            else -> HostOs.UNKNOWN
        }
    }

    private class UnavailableProvider(private val reason: String) : Provider {
        override val mechanism: String = "none"
        override fun load(): LoadResult = LoadResult.Unavailable(reason)
        override fun store(key: ByteArray): Boolean = false
        override fun delete() = Unit
    }
}

/** AES-256-GCM value encryption for secure stores; the AAD binds a value to its store+key. */
internal object DesktopCredentialCipher {
    const val PREFIX = "enc:v1:"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private val secureRandom = SecureRandom()

    fun encrypt(key: ByteArray, storeName: String, entryKey: String, plaintext: String): String {
        val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad(storeName, entryKey))
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return PREFIX + Base64.getEncoder().encodeToString(iv + ciphertext)
    }

    /** Null when [stored] is not a well-formed, authentic ciphertext for this store+key. */
    fun decrypt(key: ByteArray, storeName: String, entryKey: String, stored: String): String? {
        if (!stored.startsWith(PREFIX)) return null
        return runCatching {
            val packed = Base64.getDecoder().decode(stored.removePrefix(PREFIX))
            require(packed.size > IV_BYTES)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(TAG_BITS, packed.copyOfRange(0, IV_BYTES)),
            )
            cipher.updateAAD(aad(storeName, entryKey))
            String(cipher.doFinal(packed.copyOfRange(IV_BYTES, packed.size)), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun aad(storeName: String, entryKey: String): ByteArray =
        "nuvio-desktop-credential-v1|$storeName|$entryKey".toByteArray(Charsets.UTF_8)
}

// --------------------------------------------------------------------------- Windows DPAPI

private class WindowsDpapiProvider(private val rootDir: Path) : DesktopCredentialKey.Provider {
    override val mechanism: String = "Windows DPAPI"
    private val blobFile: Path get() = rootDir.resolve("nuvio_credential_key.dpapi")

    override fun load(): DesktopCredentialKey.LoadResult {
        if (!blobFile.exists()) return DesktopCredentialKey.LoadResult.NotFound
        val blob = runCatching { Files.readAllBytes(blobFile) }.getOrNull()
            ?: return DesktopCredentialKey.LoadResult.Failed("could not read DPAPI key blob")
        val key = cryptUnprotect(blob)
            ?: return DesktopCredentialKey.LoadResult.Failed("DPAPI unprotect failed (error ${Native.getLastError()})")
        return DesktopCredentialKey.LoadResult.Found(key)
    }

    override fun store(key: ByteArray): Boolean {
        val blob = cryptProtect(key) ?: return false
        return runCatching {
            DesktopCache.writeAtomically(blobFile) { pending -> Files.write(pending, blob) }
            DesktopCredentialKey.restrictToOwner(blobFile)
        }.isSuccess
    }

    override fun delete() {
        runCatching { Files.deleteIfExists(blobFile) }
    }

    private fun cryptProtect(key: ByteArray): ByteArray? {
        val input = DpapiDataBlob.of(key)
        val entropy = DpapiDataBlob.of(ENTROPY)
        val output = DpapiDataBlob()
        val ok = Crypt32.INSTANCE.CryptProtectData(
            input, WString("Nuvio credential encryption key"), entropy, null, null,
            CRYPTPROTECT_UI_FORBIDDEN, output,
        )
        return if (ok) output.bytesAndFree() else null
    }

    private fun cryptUnprotect(blob: ByteArray): ByteArray? {
        val input = DpapiDataBlob.of(blob)
        val entropy = DpapiDataBlob.of(ENTROPY)
        val output = DpapiDataBlob()
        val ok = Crypt32.INSTANCE.CryptUnprotectData(
            input, null, entropy, null, null, CRYPTPROTECT_UI_FORBIDDEN, output,
        )
        return if (ok) output.bytesAndFree() else null
    }

    private companion object {
        const val CRYPTPROTECT_UI_FORBIDDEN = 0x1
        val ENTROPY: ByteArray = "app.nuvio.desktop.credential-key.v1".toByteArray(Charsets.UTF_8)
    }
}

private interface Crypt32 : Library {
    fun CryptProtectData(
        dataIn: DpapiDataBlob,
        description: WString?,
        optionalEntropy: DpapiDataBlob?,
        reserved: Pointer?,
        promptStruct: Pointer?,
        flags: Int,
        dataOut: DpapiDataBlob,
    ): Boolean

    fun CryptUnprotectData(
        dataIn: DpapiDataBlob,
        description: PointerByReference?,
        optionalEntropy: DpapiDataBlob?,
        reserved: Pointer?,
        promptStruct: Pointer?,
        flags: Int,
        dataOut: DpapiDataBlob,
    ): Boolean

    companion object {
        val INSTANCE: Crypt32 = Native.load("Crypt32", Crypt32::class.java)
    }
}

private interface Kernel32 : Library {
    fun LocalFree(memory: Pointer): Pointer?

    companion object {
        val INSTANCE: Kernel32 = Native.load("Kernel32", Kernel32::class.java)
    }
}

internal class DpapiDataBlob : Structure() {
    @JvmField
    var cbData: Int = 0

    @JvmField
    var pbData: Pointer? = null

    // Keeps the backing Memory alive while native code reads through pbData.
    private var backing: Memory? = null

    override fun getFieldOrder(): List<String> = listOf("cbData", "pbData")

    fun bytesAndFree(): ByteArray? {
        val pointer = pbData ?: return null
        val bytes = pointer.getByteArray(0, cbData)
        Kernel32.INSTANCE.LocalFree(pointer)
        pbData = null
        cbData = 0
        return bytes
    }

    companion object {
        fun of(bytes: ByteArray): DpapiDataBlob {
            val memory = Memory(maxOf(bytes.size, 1).toLong())
            memory.write(0, bytes, 0, bytes.size)
            return DpapiDataBlob().also {
                it.cbData = bytes.size
                it.pbData = memory
                it.backing = memory
            }
        }
    }
}

// --------------------------------------------------------------------------- macOS Keychain

private class MacKeychainProvider : DesktopCredentialKey.Provider {
    override val mechanism: String = "macOS Keychain"

    override fun load(): DesktopCredentialKey.LoadResult {
        val api = api() ?: return DesktopCredentialKey.LoadResult.Unavailable("Security framework not loadable")
        return api.withQuery(returnData = true) { query ->
            val result = PointerByReference()
            when (val status = api.security.SecItemCopyMatching(query, result)) {
                ERR_SEC_SUCCESS -> {
                    val data = result.value
                        ?: return@withQuery DesktopCredentialKey.LoadResult.Failed("Keychain returned no data")
                    try {
                        val length = api.coreFoundation.CFDataGetLength(data).toInt()
                        val bytes = api.coreFoundation.CFDataGetBytePtr(data)
                            ?: return@withQuery DesktopCredentialKey.LoadResult.Failed("Keychain data unreadable")
                        DesktopCredentialKey.LoadResult.Found(bytes.getByteArray(0, length))
                    } finally {
                        api.coreFoundation.CFRelease(data)
                    }
                }
                ERR_SEC_ITEM_NOT_FOUND -> DesktopCredentialKey.LoadResult.NotFound
                else -> DesktopCredentialKey.LoadResult.Failed("SecItemCopyMatching OSStatus $status")
            }
        } ?: DesktopCredentialKey.LoadResult.Failed("could not build Keychain query")
    }

    override fun store(key: ByteArray): Boolean {
        val api = api() ?: return false
        val data = api.coreFoundation.CFDataCreate(null, key, key.size.toLong()) ?: return false
        try {
            val updated = api.withQuery(returnData = false) { query ->
                val attributes = api.dictionary() ?: return@withQuery ERR_SEC_INTERNAL
                try {
                    api.coreFoundation.CFDictionarySetValue(attributes, api.kSecValueData, data)
                    api.security.SecItemUpdate(query, attributes)
                } finally {
                    api.coreFoundation.CFRelease(attributes)
                }
            }
            if (updated == ERR_SEC_SUCCESS) return true
            if (updated != ERR_SEC_ITEM_NOT_FOUND) return false
            val added = api.withQuery(returnData = false) { query ->
                api.coreFoundation.CFDictionarySetValue(query, api.kSecValueData, data)
                api.coreFoundation.CFDictionarySetValue(
                    query, api.kSecAttrAccessible, api.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
                )
                api.coreFoundation.CFDictionarySetValue(query, api.kSecAttrSynchronizable, api.kCFBooleanFalse)
                api.security.SecItemAdd(query, null)
            }
            return added == ERR_SEC_SUCCESS || added == ERR_SEC_DUPLICATE_ITEM
        } finally {
            api.coreFoundation.CFRelease(data)
        }
    }

    override fun delete() {
        val api = api() ?: return
        api.withQuery(returnData = false) { query -> api.security.SecItemDelete(query) }
    }

    private fun api(): MacSecurityApi? = MacSecurityApi.instance

    private companion object {
        const val ERR_SEC_SUCCESS = 0
        const val ERR_SEC_ITEM_NOT_FOUND = -25300
        const val ERR_SEC_DUPLICATE_ITEM = -25299
        const val ERR_SEC_INTERNAL = -2070
    }
}

private interface CoreFoundation : Library {
    fun CFStringCreateWithCString(allocator: Pointer?, cString: String, encoding: Int): Pointer?
    fun CFDataCreate(allocator: Pointer?, bytes: ByteArray, length: Long): Pointer?
    fun CFDataGetLength(data: Pointer): Long
    fun CFDataGetBytePtr(data: Pointer): Pointer?
    fun CFDictionaryCreateMutable(
        allocator: Pointer?,
        capacity: Long,
        keyCallbacks: Pointer?,
        valueCallbacks: Pointer?,
    ): Pointer?

    fun CFDictionarySetValue(dictionary: Pointer, key: Pointer, value: Pointer)
    fun CFRelease(value: Pointer)
}

private interface SecurityFramework : Library {
    fun SecItemCopyMatching(query: Pointer, result: PointerByReference): Int
    fun SecItemAdd(attributes: Pointer, result: PointerByReference?): Int
    fun SecItemUpdate(query: Pointer, attributesToUpdate: Pointer): Int
    fun SecItemDelete(query: Pointer): Int
}

private class MacSecurityApi private constructor(
    val coreFoundation: CoreFoundation,
    val security: SecurityFramework,
    private val cfLibrary: NativeLibrary,
    private val securityLibrary: NativeLibrary,
) {
    val kSecClass: Pointer = global(securityLibrary, "kSecClass")
    val kSecClassGenericPassword: Pointer = global(securityLibrary, "kSecClassGenericPassword")
    val kSecAttrService: Pointer = global(securityLibrary, "kSecAttrService")
    val kSecAttrAccount: Pointer = global(securityLibrary, "kSecAttrAccount")
    val kSecAttrAccessible: Pointer = global(securityLibrary, "kSecAttrAccessible")
    val kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly: Pointer =
        global(securityLibrary, "kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly")
    val kSecAttrSynchronizable: Pointer = global(securityLibrary, "kSecAttrSynchronizable")
    val kSecValueData: Pointer = global(securityLibrary, "kSecValueData")
    val kSecReturnData: Pointer = global(securityLibrary, "kSecReturnData")
    val kSecMatchLimit: Pointer = global(securityLibrary, "kSecMatchLimit")
    val kSecMatchLimitOne: Pointer = global(securityLibrary, "kSecMatchLimitOne")
    val kCFBooleanTrue: Pointer = global(cfLibrary, "kCFBooleanTrue")
    val kCFBooleanFalse: Pointer = global(cfLibrary, "kCFBooleanFalse")

    fun dictionary(): Pointer? = coreFoundation.CFDictionaryCreateMutable(
        null, 0L,
        cfLibrary.getGlobalVariableAddress("kCFTypeDictionaryKeyCallBacks"),
        cfLibrary.getGlobalVariableAddress("kCFTypeDictionaryValueCallBacks"),
    )

    fun <T> withQuery(returnData: Boolean, block: (Pointer) -> T): T? {
        val service = coreFoundation.CFStringCreateWithCString(null, SERVICE, CF_STRING_ENCODING_UTF8)
            ?: return null
        val account = coreFoundation.CFStringCreateWithCString(null, ACCOUNT, CF_STRING_ENCODING_UTF8)
        val query = dictionary()
        if (account == null || query == null) {
            account?.let(coreFoundation::CFRelease)
            query?.let(coreFoundation::CFRelease)
            coreFoundation.CFRelease(service)
            return null
        }
        try {
            coreFoundation.CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
            coreFoundation.CFDictionarySetValue(query, kSecAttrService, service)
            coreFoundation.CFDictionarySetValue(query, kSecAttrAccount, account)
            if (returnData) {
                coreFoundation.CFDictionarySetValue(query, kSecReturnData, kCFBooleanTrue)
                coreFoundation.CFDictionarySetValue(query, kSecMatchLimit, kSecMatchLimitOne)
            }
            return block(query)
        } finally {
            coreFoundation.CFRelease(query)
            coreFoundation.CFRelease(account)
            coreFoundation.CFRelease(service)
        }
    }

    companion object {
        private const val SERVICE = "app.nuvio.desktop"
        private const val ACCOUNT = "credential-encryption-key-v1"
        private const val CF_STRING_ENCODING_UTF8 = 0x08000100

        val instance: MacSecurityApi? by lazy {
            runCatching {
                val cfPath = "/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation"
                val securityPath = "/System/Library/Frameworks/Security.framework/Security"
                MacSecurityApi(
                    coreFoundation = Native.load(cfPath, CoreFoundation::class.java),
                    security = Native.load(securityPath, SecurityFramework::class.java),
                    cfLibrary = NativeLibrary.getInstance(cfPath),
                    securityLibrary = NativeLibrary.getInstance(securityPath),
                )
            }.getOrNull()
        }

        private fun global(library: NativeLibrary, name: String): Pointer =
            library.getGlobalVariableAddress(name).getPointer(0)
    }
}

// --------------------------------------------------------------------------- Linux Secret Service

private class LinuxSecretServiceProvider : DesktopCredentialKey.Provider {
    override val mechanism: String = "Linux Secret Service"

    override fun load(): DesktopCredentialKey.LoadResult {
        val result = runCatching {
            withService { connection, service ->
                val session = openSession(service)
                val found = service.searchItems(ATTRIBUTES)
                val itemPath = (found.unlocked + found.locked).firstOrNull()
                    ?: return@withService DesktopCredentialKey.LoadResult.NotFound
                if (itemPath in found.locked && !unlock(connection, service, listOf(itemPath))) {
                    return@withService DesktopCredentialKey.LoadResult.Failed("Secret Service item is locked")
                }
                val item = connection.getRemoteObject(
                    SECRET_BUS_NAME, itemPath.path, SecretItem::class.java, true,
                )
                val secret = item.getSecret(session)
                DesktopCredentialKey.LoadResult.Found(secret.value.toByteArray())
            }
        }
        return result.getOrElse { error ->
            DesktopCredentialKey.LoadResult.Failed("Secret Service error: ${error.message}")
        } ?: DesktopCredentialKey.LoadResult.Unavailable("no Secret Service provider on the session bus")
    }

    override fun store(key: ByteArray): Boolean = runCatching { withService { connection, service ->
        val session = openSession(service)
        val collectionPath = service.readAlias("default").takeUnless { it.path == "/" }
            ?: createDefaultCollection(connection, service)
            ?: return@withService false
        val collection = connection.getRemoteObject(
            SECRET_BUS_NAME, collectionPath.path, SecretCollection::class.java, true,
        )
        val properties = mapOf<String, Variant<*>>(
            "org.freedesktop.Secret.Item.Label" to Variant("Nuvio credential encryption key"),
            "org.freedesktop.Secret.Item.Attributes" to Variant(ATTRIBUTES, "a{ss}"),
        )
        val secret = SecretStruct(session, emptyArray(), key.toTypedByteArray(), "application/octet-stream")
        val created = collection.createItem(properties, secret, true)
        created.prompt.path == "/" || awaitPrompt(connection, created.prompt)
    } }.getOrDefault(false) ?: false

    override fun delete() {
        runCatching { withService { connection, service ->
            val found = service.searchItems(ATTRIBUTES)
            (found.unlocked + found.locked).forEach { itemPath ->
                runCatching {
                    val item = connection.getRemoteObject(
                        SECRET_BUS_NAME, itemPath.path, SecretItem::class.java, true,
                    )
                    val prompt = item.delete()
                    if (prompt.path != "/") awaitPrompt(connection, prompt)
                }
            }
            Unit
        } }
    }

    /**
     * Runs [block] against org.freedesktop.secrets. Returns null (load: Unavailable) when no
     * provider owns or can activate the name; other D-Bus errors propagate to the caller of
     * [load]/[store] handling below.
     */
    private fun <T> withService(block: (DBusConnection, SecretService) -> T): T? {
        val connection = runCatching {
            DBusConnectionBuilder.forSessionBus().withShared(false).build()
        }.getOrNull() ?: return null
        try {
            val bus = connection.getRemoteObject(
                "org.freedesktop.DBus", "/org/freedesktop/DBus", DBus::class.java, true,
            )
            val present = runCatching {
                bus.NameHasOwner(SECRET_BUS_NAME) ||
                    SECRET_BUS_NAME in bus.ListActivatableNames().orEmpty()
            }.getOrDefault(false)
            if (!present) return null
            val service = connection.getRemoteObject(
                SECRET_BUS_NAME, SECRET_SERVICE_PATH, SecretService::class.java, true,
            )
            return block(connection, service)
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    private fun openSession(service: SecretService): DBusPath =
        service.openSession("plain", Variant("")).result

    private fun unlock(
        connection: DBusConnection,
        service: SecretService,
        items: List<DBusPath>,
    ): Boolean {
        val result = service.unlock(items.toTypedArray())
        if (items.all { it in result.unlocked }) return true
        if (result.prompt.path == "/") return false
        if (!awaitPrompt(connection, result.prompt)) return false
        return service.searchItems(ATTRIBUTES).unlocked.isNotEmpty()
    }

    private fun createDefaultCollection(
        connection: DBusConnection,
        service: SecretService,
    ): DBusPath? {
        val properties = mapOf<String, Variant<*>>(
            "org.freedesktop.Secret.Collection.Label" to Variant("Nuvio"),
        )
        val created = service.createCollection(properties, "default")
        if (created.prompt.path != "/" && !awaitPrompt(connection, created.prompt)) return null
        return created.collection.takeUnless { it.path == "/" }
            ?: service.readAlias("default").takeUnless { it.path == "/" }
    }

    /** Shows the provider's prompt (unlock/create) and waits for the user, up to two minutes. */
    private fun awaitPrompt(connection: DBusConnection, promptPath: DBusPath): Boolean {
        val latch = CountDownLatch(1)
        val dismissed = AtomicReference(true)
        val handler = connection.addSigHandler(
            SecretPromptCompleted::class.java, SECRET_BUS_NAME,
        ) { signal ->
            if (signal.path == promptPath.path) {
                dismissed.set(signal.dismissed)
                latch.countDown()
            }
        }
        try {
            val prompt = connection.getRemoteObject(
                SECRET_BUS_NAME, promptPath.path, SecretPrompt::class.java, true,
            )
            prompt.prompt("")
            return latch.await(2, TimeUnit.MINUTES) && !dismissed.get()
        } finally {
            runCatching { handler.close() }
        }
    }

    private companion object {
        const val SECRET_BUS_NAME = "org.freedesktop.secrets"
        const val SECRET_SERVICE_PATH = "/org/freedesktop/secrets"
        val ATTRIBUTES: Map<String, String> = mapOf(
            "application" to "app.nuvio.desktop",
            "purpose" to "credential-encryption-key-v1",
        )
    }
}

@DBusInterfaceName("org.freedesktop.Secret.Service")
private interface SecretService : DBusInterface {
    @DBusMemberName("OpenSession")
    fun openSession(algorithm: String, input: Variant<*>): OpenSessionResult

    @DBusMemberName("SearchItems")
    fun searchItems(attributes: Map<String, String>): SearchItemsResult

    @DBusMemberName("Unlock")
    fun unlock(objects: Array<DBusPath>): UnlockResult

    @DBusMemberName("ReadAlias")
    fun readAlias(name: String): DBusPath

    @DBusMemberName("CreateCollection")
    fun createCollection(properties: Map<String, Variant<*>>, alias: String): CreateCollectionResult
}

@DBusInterfaceName("org.freedesktop.Secret.Collection")
private interface SecretCollection : DBusInterface {
    @DBusMemberName("CreateItem")
    fun createItem(
        properties: Map<String, Variant<*>>,
        secret: SecretStruct,
        replace: Boolean,
    ): CreateItemResult
}

@DBusInterfaceName("org.freedesktop.Secret.Item")
private interface SecretItem : DBusInterface {
    @DBusMemberName("GetSecret")
    fun getSecret(session: DBusPath): SecretStruct

    @DBusMemberName("Delete")
    fun delete(): DBusPath
}

@DBusInterfaceName("org.freedesktop.Secret.Prompt")
private interface SecretPrompt : DBusInterface {
    @DBusMemberName("Prompt")
    fun prompt(windowId: String)
}

@DBusInterfaceName("org.freedesktop.Secret.Prompt")
@DBusMemberName("Completed")
private class SecretPromptCompleted(
    path: String,
    @Position(0) @JvmField val dismissed: Boolean,
    @Position(1) @JvmField val result: Variant<*>,
) : DBusSignal(path, dismissed, result)

private class OpenSessionResult : Tuple() {
    @Position(0)
    @JvmField
    var output: Variant<*>? = null

    @Position(1)
    @JvmField
    var result: DBusPath = DBusPath("/")
}

private class SearchItemsResult : Tuple() {
    @Position(0)
    @JvmField
    var unlocked: Array<DBusPath> = emptyArray()

    @Position(1)
    @JvmField
    var locked: Array<DBusPath> = emptyArray()
}

private class UnlockResult : Tuple() {
    @Position(0)
    @JvmField
    var unlocked: Array<DBusPath> = emptyArray()

    @Position(1)
    @JvmField
    var prompt: DBusPath = DBusPath("/")
}

private class CreateCollectionResult : Tuple() {
    @Position(0)
    @JvmField
    var collection: DBusPath = DBusPath("/")

    @Position(1)
    @JvmField
    var prompt: DBusPath = DBusPath("/")
}

private class CreateItemResult : Tuple() {
    @Position(0)
    @JvmField
    var item: DBusPath = DBusPath("/")

    @Position(1)
    @JvmField
    var prompt: DBusPath = DBusPath("/")
}

private class SecretStruct(
    @Position(0) @JvmField var session: DBusPath,
    @Position(1) @JvmField var parameters: Array<Byte>,
    @Position(2) @JvmField var value: Array<Byte>,
    @Position(3) @JvmField var contentType: String,
) : Struct() {
    @Suppress("unused")
    constructor() : this(DBusPath("/"), emptyArray(), emptyArray(), "")
}

private fun Array<Byte>.toByteArray(): ByteArray = ByteArray(size) { this[it] }

private fun ByteArray.toTypedByteArray(): Array<Byte> = Array(size) { this[it] }
