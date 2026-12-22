package com.nuvio.app.features.cloud

import com.nuvio.app.features.debrid.DebridProvider
import com.nuvio.app.features.debrid.DebridProviderCapability
import com.nuvio.app.features.debrid.DebridServiceCredential
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.profiles.MAX_PROFILES
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.webdav_error_save_failed
import org.jetbrains.compose.resources.getString
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.time.Clock

internal expect object WebDavStorage {
    fun load(): String?

    /** Returns false when the payload could not be persisted. */
    fun save(payload: String): Boolean

    /**
     * Deletes a specific profile's stored connections (incl. passwords),
     * whether or not it is the active profile. Profile deletion must not
     * leave credentials behind for a recreated profile reusing the index.
     */
    fun delete(profileId: Int)
}

@Serializable
data class WebDavConnection(
    val id: String,
    val name: String,
    val url: String,
    val username: String = "",
    val password: String = "",
) {
    val providerId: String
        get() = "$WebDavProviderPrefix$id"

    /**
     * Raw Basic header. Never attach this to a request directly: a URL
     * coming from a PROPFIND href, a redirect, or the on-disk cache may
     * point at a different host, and Basic credentials are reusable.
     * Use [authorizationHeaderFor], which is origin-checked.
     */
    internal val authorizationHeader: Map<String, String>
        get() = if (username.isBlank() && password.isBlank()) {
            emptyMap()
        } else {
            mapOf("Authorization" to "Basic ${Base64.encode("$username:$password".encodeToByteArray())}")
        }

    /** True when [targetUrl] may receive this connection's credentials. */
    fun isTrustedUrl(targetUrl: String): Boolean {
        val configured = parseWebDavOrigin(url) ?: return false
        val target = parseWebDavOrigin(targetUrl) ?: return false
        if (configured.host != target.host) return false
        if (configured.scheme == target.scheme) {
            return configured.effectivePort == target.effectivePort
        }
        // Only an http -> https upgrade on the same host is trusted
        // (same explicit port, or both scheme defaults). An https ->
        // http downgrade would resend Basic credentials in cleartext.
        return configured.scheme == "http" && target.scheme == "https" &&
            (configured.effectivePort == target.effectivePort ||
                (configured.port == null && target.port == null))
    }

    /** Authorization header for [targetUrl], empty unless origin-trusted. */
    fun authorizationHeaderFor(targetUrl: String): Map<String, String> =
        if (isTrustedUrl(targetUrl)) authorizationHeader else emptyMap()

    /** True when credentials would be sent over cleartext http. */
    val usesCleartextHttp: Boolean
        get() = parseWebDavOrigin(url)?.scheme == "http" &&
            (username.isNotBlank() || password.isNotBlank())
}

internal const val WebDavProviderPrefix = "webdav-"

internal fun isWebDavProviderId(providerId: String?): Boolean =
    providerId?.startsWith(WebDavProviderPrefix, ignoreCase = true) == true

/** Parsed http(s) origin: lowercase scheme/host, explicit port if present. */
internal data class WebDavOrigin(
    val scheme: String,
    val host: String,
    val port: Int?,
) {
    val effectivePort: Int
        get() = port ?: if (scheme == "https") 443 else 80
}

/**
 * Parses the origin of an http(s) URL, rejecting userinfo, whitespace /
 * control characters, backslashes, and invalid ports. Returns null for
 * anything that is not a plain http(s) URL with a host.
 */
internal fun parseWebDavOrigin(url: String): WebDavOrigin? {
    val trimmed = url.trim()
    if (trimmed.isEmpty() || trimmed.any { it <= ' ' || it == '\u007f' || it == '\\' }) return null
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd <= 0) return null
    val scheme = trimmed.substring(0, schemeEnd).lowercase()
    if (scheme != "http" && scheme != "https") return null
    val authority = trimmed.substring(schemeEnd + 3)
        .substringBefore('/').substringBefore('?').substringBefore('#')
    if (authority.isEmpty() || '@' in authority) return null

    val host: String
    val port: Int?
    if (authority.startsWith("[")) {
        val close = authority.indexOf(']')
        if (close < 0) return null
        host = authority.substring(0, close + 1).lowercase()
        val inner = host.substring(1, host.length - 1)
        if (inner.isEmpty() || inner.any { it !in "0123456789abcdef:." }) return null
        val rest = authority.substring(close + 1)
        port = when {
            rest.isEmpty() -> null
            rest.startsWith(":") -> rest.substring(1).toWebDavPort() ?: return null
            else -> return null
        }
    } else {
        val colon = authority.lastIndexOf(':')
        if (colon >= 0) {
            host = authority.substring(0, colon).lowercase().removeSuffix(".")
            port = authority.substring(colon + 1).toWebDavPort() ?: return null
        } else {
            host = authority.lowercase().removeSuffix(".")
            port = null
        }
        // Hostnames / IPv4 / IDN. Reject empty labels and URL punctuation
        // that could smuggle a different authority past a string check.
        if (host.isEmpty() || host.startsWith(".") || ".." in host) return null
        if (host.any { !(it.isLetterOrDigit() || it == '-' || it == '.' || it == '_') }) return null
    }
    return WebDavOrigin(scheme = scheme, host = host, port = port)
}

private fun String.toWebDavPort(): Int? =
    takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        ?.toIntOrNull()
        ?.takeIf { it in 1..65535 }

/**
 * Normalizes a user-entered WebDAV base URL: adds https when no scheme is
 * given, lowercases scheme/host, drops the default port, and strips any
 * query/fragment (a base URL carrying `?x=1` would otherwise corrupt
 * every crawl request). Credentials in the URL are rejected; they belong
 * in the username/password fields.
 */
internal fun normalizeWebDavUrl(raw: String): String? {
    val trimmed = raw.trim().replace(" ", "%20").trimEnd('/')
    if (trimmed.isBlank()) return null
    val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
    val origin = parseWebDavOrigin(withScheme) ?: return null
    val afterAuthority = withScheme.substringAfter("://")
    val path = afterAuthority.substring(afterAuthority.indexOfFirst { it == '/' || it == '?' || it == '#' }
        .let { if (it < 0) afterAuthority.length else it })
        .substringBefore('?').substringBefore('#').trimEnd('/')
    if (path.any { it <= ' ' || it == '\u007f' || it == '\\' }) return null
    val defaultPort = if (origin.scheme == "https") 443 else 80
    val portSuffix = origin.port?.takeIf { it != defaultPort }?.let { ":$it" }.orEmpty()
    return "${origin.scheme}://${origin.host}$portSuffix$path"
}

object WebDavRepository {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(WebDavConnection.serializer())
    private val _connections = MutableStateFlow<List<WebDavConnection>>(emptyList())
    val connections: StateFlow<List<WebDavConnection>> = _connections.asStateFlow()
    private var idCounter = 0L

    /** Profile-switch/account-wipe hook: forget cached connections (incl. passwords). */
    fun clearLocalState() {
        _connections.value = emptyList()
    }

    fun reload(): List<WebDavConnection> {
        val loaded = WebDavStorage.load()
            ?.let { raw -> runCatching { json.decodeFromString(serializer, raw) }.getOrNull() }
            .orEmpty()
        // Storage is profile-scoped, so re-reading also picks up profile
        // switches. StateFlow conflates equal lists, so no spurious emits.
        if (_connections.value != loaded) _connections.value = loaded
        return loaded
    }

    fun connection(providerId: String): WebDavConnection? =
        reload().firstOrNull { it.providerId.equals(providerId, ignoreCase = true) }

    internal fun credentials(): List<DebridServiceCredential> =
        reload().map { connection ->
            DebridServiceCredential(
                provider = DebridProvider(
                    id = connection.providerId,
                    displayName = connection.name,
                    shortName = connection.name,
                    visibleInUi = false,
                    capabilities = setOf(DebridProviderCapability.CloudLibrary),
                ),
                // Opaque change-detection token only (never sent anywhere):
                // a domain-separated SHA-256, not the password or its
                // 32-bit hashCode.
                apiKey = CloudHash.sha256Hex(
                    "webdav-v1\n${connection.url}\n${connection.username}\n${connection.password}",
                ),
            )
        }

    fun newId(): String {
        val existing = reload().mapTo(mutableSetOf()) { it.id }
        while (true) {
            idCounter += 1
            val candidate = CloudHash.sha256Hex(
                "webdav-id\n${Clock.System.now().toEpochMilliseconds()}\n$idCounter\n${Random.nextLong()}",
            ).take(16)
            if (candidate !in existing) return candidate
        }
    }

    fun save(connection: WebDavConnection) {
        val current = reload()
        val updated = if (current.any { it.id == connection.id }) {
            current.map { if (it.id == connection.id) connection else it }
        } else {
            current + connection
        }
        // Persist first: only enable the cloud library / refresh once the
        // server is actually stored, so a storage failure cannot leave a
        // phantom saved server that vanishes on restart.
        persist(updated)
        DebridSettingsRepository.ensureLoaded()
        DebridSettingsRepository.setCloudLibraryEnabled(true)
        CloudLibraryRepository.refresh()
    }

    /** Profile-deletion hook for the active profile: forget all stored connections. */
    fun removeAllForActiveProfile() {
        runCatching { persist(emptyList()) }
    }

    /**
     * Profile-deletion hook for any profile: erase its stored connections
     * (incl. passwords) even when it is not active, so a recreated profile
     * reusing the index inherits no WebDAV credentials.
     */
    fun removeProfile(profileId: Int) {
        runCatching { WebDavStorage.delete(profileId) }
        if (profileId == ProfileRepository.activeProfileId) {
            _connections.value = emptyList()
        }
    }

    /** Account-wipe hook: erase every profile's stored connections. */
    fun deleteAllProfiles() {
        (1..MAX_PROFILES).forEach { profileId ->
            runCatching { WebDavStorage.delete(profileId) }
        }
        _connections.value = emptyList()
    }

    fun remove(id: String) {
        // A storage failure here must not crash the settings sheet click
        // handler; refresh still runs so the removed server disappears
        // from the library for this session.
        runCatching { persist(reload().filterNot { it.id == id }) }
        CloudLibraryRepository.refresh()
    }

    private fun persist(connections: List<WebDavConnection>) {
        if (!WebDavStorage.save(json.encodeToString(serializer, connections))) {
            throw IllegalStateException(runBlocking { getString(Res.string.webdav_error_save_failed) })
        }
        _connections.value = connections
    }

    suspend fun test(connection: WebDavConnection): Result<Int> =
        runCatching { WebDavClient.list(connection, connection.url).entries.size }
}
