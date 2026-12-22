package com.nuvio.app.core.network

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.concurrent.Volatile

/**
 * DNS provider choice. [SYSTEM] (the default) leaves name resolution exactly
 * as the operating system provides it; the others resolve through DNS over
 * HTTPS (see the JVM `NuvioDns` resolver) for the OkHttp clients that use it.
 *
 * [filtersContent] providers (AdGuard, Quad9 secured) deliberately return
 * NXDOMAIN for known ad/malware domains, so some hosts will fail to resolve
 * with them that resolve fine elsewhere. The settings UI discloses this.
 */
enum class DnsProvider(
    val storageId: String,
    val displayName: String,
    val filtersContent: Boolean = false,
) {
    SYSTEM("system", "System"),
    CLOUDFLARE("cloudflare", "Cloudflare"),
    GOOGLE("google", "Google"),
    ADGUARD("adguard", "AdGuard", filtersContent = true),
    QUAD9("quad9", "Quad9", filtersContent = true),
    ;

    companion object {
        fun fromStorage(id: String?): DnsProvider = entries.firstOrNull { it.storageId == id } ?: SYSTEM
    }
}

/** What the resolver is actually doing right now, for display in settings. */
enum class DnsResolutionState {
    /** System resolver (DoH off, or not yet used). */
    SYSTEM,

    /** Last DoH lookup succeeded. */
    DOH_OK,

    /**
     * DoH failed and lookups are falling back to the system resolver.
     * This used to be silent; it is now surfaced in Advanced settings.
     */
    DOH_FALLBACK_TO_SYSTEM,

    /** Strict mode: DoH failed and the lookup was refused instead of leaking to system DNS. */
    DOH_FAILED_STRICT,
}

data class DnsStatus(
    val provider: DnsProvider = DnsProvider.SYSTEM,
    val state: DnsResolutionState = DnsResolutionState.SYSTEM,
    /** Lookups that fell back to (or were refused instead of) system DNS since the provider was chosen. */
    val fallbackCount: Int = 0,
    val lastFailureMessage: String? = null,
)

internal expect object DnsPlatform {
    val isSupported: Boolean

    /** May throw if platform storage is not ready yet; callers retry later instead of latching SYSTEM. */
    fun load(): String?
    fun save(storageId: String)
    fun apply(provider: DnsProvider)
    fun loadStrictMode(): Boolean
    fun saveStrictMode(strict: Boolean)
    fun applyStrictMode(strict: Boolean)
}

/**
 * Per-device (not profile-scoped, not synced): DNS describes this machine's
 * network, like performance mode. Default is [DnsProvider.SYSTEM] (off).
 *
 * Failure policy: by default a failed DoH lookup falls back to the system
 * resolver, but that is no longer silent — [status] records it and Advanced
 * settings shows it. With [strictMode] on, a failed DoH lookup fails closed
 * (UnknownHostException) rather than sending the query to the system/ISP
 * resolver the user enabled DoH to avoid.
 */
object DnsSettingsRepository {
    val isSupported: Boolean get() = DnsPlatform.isSupported

    private val _provider = MutableStateFlow(DnsProvider.SYSTEM)
    val provider: StateFlow<DnsProvider> = _provider.asStateFlow()

    private val _strictMode = MutableStateFlow(false)
    val strictMode: StateFlow<Boolean> = _strictMode.asStateFlow()

    private val _status = MutableStateFlow(DnsStatus())
    val status: StateFlow<DnsStatus> = _status.asStateFlow()

    // Guards ensureLoaded/setProvider/setStrictMode against each other:
    // concurrent first lookups + a UI change could otherwise interleave so
    // the load path re-applies the stored provider after the user's change.
    private val lock = SynchronizedObject()

    @Volatile
    private var loaded = false
    val isLoaded: Boolean get() = loaded

    fun ensureLoaded() {
        if (loaded) return
        synchronized(lock) { ensureLoadedLocked() }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        // Do not latch on failure: on Android, storage is unavailable until
        // DnsPlatform.initialize() runs, and an early lookup (e.g. Coil)
        // must not pin the process to SYSTEM for its whole lifetime.
        val stored = runCatching { DnsPlatform.load() }.getOrElse { return }
        val strict = runCatching { DnsPlatform.loadStrictMode() }.getOrElse { return }
        loaded = true
        _provider.value = DnsProvider.fromStorage(stored)
        _strictMode.value = strict
        _status.value = DnsStatus(provider = _provider.value)
        // Apply on load too: OkHttp clients may already exist by the time the
        // settings UI first reads this, and they read the resolver live.
        runCatching { DnsPlatform.apply(_provider.value) }
        runCatching { DnsPlatform.applyStrictMode(strict) }
    }

    fun setProvider(provider: DnsProvider) {
        synchronized(lock) {
            ensureLoadedLocked()
            if (_provider.value == provider && loaded) return
            _provider.value = provider
            _status.value = DnsStatus(provider = provider)
            runCatching { DnsPlatform.save(provider.storageId) }
            runCatching { DnsPlatform.apply(provider) }
        }
    }

    fun setStrictMode(strict: Boolean) {
        synchronized(lock) {
            ensureLoadedLocked()
            if (_strictMode.value == strict && loaded) return
            _strictMode.value = strict
            // A strict-failure/fallback banner must not survive toggling
            // strict mode: the next lookup re-derives the real state.
            _status.update { current ->
                current.copy(
                    // SYSTEM here = "not yet used since the toggle";
                    // claiming DOH_OK before a lookup succeeds would lie.
                    state = DnsResolutionState.SYSTEM,
                    lastFailureMessage = null,
                )
            }
            runCatching { DnsPlatform.saveStrictMode(strict) }
            runCatching { DnsPlatform.applyStrictMode(strict) }
        }
    }

    /** Called by the JVM resolver; cheap no-op when nothing changed. */
    internal fun reportDohSuccess(provider: DnsProvider) {
        _status.update { current ->
            if (current.provider == provider && current.state == DnsResolutionState.DOH_OK) {
                current
            } else {
                current.copy(
                    provider = provider,
                    state = DnsResolutionState.DOH_OK,
                    lastFailureMessage = null,
                )
            }
        }
    }

    /** Called by the JVM resolver on every DoH failure that reaches the fallback decision. */
    internal fun reportDohFailure(provider: DnsProvider, strict: Boolean, message: String?) {
        _status.update { current ->
            current.copy(
                provider = provider,
                state = if (strict) {
                    DnsResolutionState.DOH_FAILED_STRICT
                } else {
                    DnsResolutionState.DOH_FALLBACK_TO_SYSTEM
                },
                fallbackCount = if (current.provider == provider) current.fallbackCount + 1 else 1,
                lastFailureMessage = message,
            )
        }
    }
}
