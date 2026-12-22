package com.nuvio.app.features.plugins

import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal expect object PluginScrapingStorage {
    fun loadConcurrency(): Int?
    fun saveConcurrency(value: Int)
}

/**
 * How many plugin scrapers may run at once during a source search
 * (ported from NuvioMobile-Enhanced). The stored value is the user's
 * choice; [effectiveConcurrency] is what admission code must use, since
 * performance mode caps it at [PERFORMANCE_CONCURRENCY_CAP] without
 * overwriting the preference, so turning performance mode off restores
 * the chosen value exactly. Playback narrows further at the search
 * layer (2, or 1 in performance mode).
 */
object PluginScrapingSettings {
    const val UNLIMITED = 0
    const val DEFAULT_CONCURRENCY = 3

    /** Performance-mode ceiling: 2 scrapers idle, 1 during playback. */
    const val PERFORMANCE_CONCURRENCY_CAP = 2

    val concurrencyOptions: List<Int> = listOf(1, 2, 3, 5, 10, UNLIMITED)

    private val _concurrency = MutableStateFlow(DEFAULT_CONCURRENCY)

    @Volatile
    private var loaded = false

    val concurrencyState: StateFlow<Int>
        get() {
            ensureLoaded()
            return _concurrency.asStateFlow()
        }

    fun concurrency(): Int {
        ensureLoaded()
        return _concurrency.value
    }

    fun setConcurrency(value: Int) {
        ensureLoaded()
        val sanitized = value.coerceAtLeast(UNLIMITED)
        _concurrency.value = sanitized
        PluginScrapingStorage.saveConcurrency(sanitized)
    }

    /**
     * Finite admission cap for one search/run: the user's choice bounded
     * by [ceiling] (the caller's own session cap, so 10/Unlimited cannot
     * admit more scrapers than the desktop session layer allows) and, in
     * performance mode, by [PERFORMANCE_CONCURRENCY_CAP]. Always >= 1.
     */
    fun effectiveConcurrency(ceiling: Int = Int.MAX_VALUE): Int {
        val chosen = concurrency()
        val bounded = if (chosen == UNLIMITED) ceiling else minOf(chosen, ceiling)
        val capped = if (PerformanceSettingsRepository.isEnabled) {
            minOf(bounded, PERFORMANCE_CONCURRENCY_CAP)
        } else {
            bounded
        }
        return capped.coerceAtLeast(1)
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        PluginScrapingStorage.loadConcurrency()
            ?.takeIf { it >= UNLIMITED }
            ?.let { _concurrency.value = it }
    }
}

/**
 * Admission slots for one batch of scrapers: at most [limit] run at
 * once, the rest queue in launch order (semaphore waiters are FIFO).
 * A non-positive limit means unlimited and runs [block] directly.
 */
internal class PluginScraperSlots(limit: Int) {
    private val semaphore = if (limit > PluginScrapingSettings.UNLIMITED) Semaphore(limit) else null

    suspend fun <T> withSlot(block: suspend () -> T): T {
        val permits = semaphore ?: return block()
        return permits.withPermit { block() }
    }
}
