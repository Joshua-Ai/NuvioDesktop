package com.nuvio.app.features.ratings

import co.touchlab.kermit.Logger
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.core.tracking.ensureTrackingProvidersRegistered
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TRACKING_RATING_MAX
import com.nuvio.app.features.tracking.TRACKING_RATING_MIN
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingProviderRegistry
import com.nuvio.app.features.tracking.TrackingRatingProvider
import com.nuvio.app.features.tracking.TrackingRatingScope
import com.nuvio.app.features.tracking.TrackingRatingTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.user_rating_no_provider
import nuvio.composeapp.generated.resources.user_rating_removed
import nuvio.composeapp.generated.resources.user_rating_saved
import nuvio.composeapp.generated.resources.user_rating_sync_failed
import org.jetbrains.compose.resources.getString
import kotlin.math.roundToInt
import kotlin.time.Clock

data class UserRatingEntry(
    val byProvider: Map<TrackingProviderId, Int?> = emptyMap(),
    val loadingProviders: Set<TrackingProviderId> = emptySet(),
    val savingProviders: Set<TrackingProviderId> = emptySet(),
    val failedProviders: Set<TrackingProviderId> = emptySet(),
    val revision: Long = 0L,
    val loadedAtMs: Long = 0L,
) {
    val isLoading: Boolean get() = loadingProviders.isNotEmpty()
    val isSaving: Boolean get() = savingProviders.isNotEmpty()

    // Only the preferred (enabled) providers count: falling back to a disabled
    // provider displayed a rating the sheet would not let the user remove.
    fun ratingFor(preferred: List<TrackingProviderId>): Int? =
        preferred.firstNotNullOfOrNull { id -> byProvider[id] }
}

data class UserRatingsUiState(
    val entries: Map<String, UserRatingEntry> = emptyMap(),
    val disabledProviders: Set<TrackingProviderId> = emptySet(),
    val inAppRatingEnabled: Boolean = true,
    val profileId: Int = -1,
)

/**
 * Reads and writes personal 1–10 ratings through every connected tracking service that
 * implements [TrackingRatingProvider] (Trakt, SIMKL, MDBList, AniList, WeTrakr and
 * PublicMetaDB), honoring each provider's declared
 * [TrackingRatingProvider.supportedRatingScopes].
 *
 * [load] reads each provider's current snapshot synchronously, but several providers
 * resolve asynchronously behind that snapshot (e.g. Trakt returns null on a cold cache
 * while refreshing, projection-backed providers may not have loaded yet). A null from
 * such a provider therefore means "unknown", not "unrated": the UI collects each
 * provider's [TrackingRatingProvider.changes] and force-reloads on emission so the real
 * rating replaces the cached null instead of waiting out [CACHE_TTL_MS]. Entries are
 * cached briefly so a screen full of episode cards does not re-read every provider on
 * each recomposition, and the entry map is LRU-capped at [MAX_ENTRIES].
 */
object UserRatingsRepository {
    private val log = Logger.withTag("UserRatings")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _uiState = MutableStateFlow(UserRatingsUiState())
    val uiState: StateFlow<UserRatingsUiState> = _uiState.asStateFlow()

    private var registered = false

    private const val CACHE_TTL_MS = 5 * 60_000L
    private const val MAX_ENTRIES = 200
    const val SHEET_REFRESH_AGE_MS = 30_000L

    fun hasRatingProvider(): Boolean {
        ensureRegistered()
        return connectedRatingProviders().isNotEmpty()
    }

    fun isInAppRatingEnabled(): Boolean {
        syncProfile()
        return _uiState.value.inAppRatingEnabled
    }

    fun setInAppRatingEnabled(enabled: Boolean) {
        syncProfile()
        _uiState.update { it.copy(inAppRatingEnabled = enabled) }
        UserRatingsStorage.saveInAppRatingEnabled(_uiState.value.profileId, enabled)
        if (enabled) {
            // Turning in-app rating back on must kick each enabled
            // provider's refresh, like setProviderEnabled(true) does:
            // MDBList only fetches its ratings bucket when in-app rating
            // (or the legacy source) is on, so without this the sheet
            // would show MDBList unrated until the next sync gate opens.
            ensureRegistered()
            val disabled = _uiState.value.disabledProviders
            connectedRatingProviders()
                .filterNot { it.providerId in disabled }
                .forEach { it.onEnabled() }
        }
    }

    fun providersFor(target: TrackingRatingTarget): List<TrackingProviderId> {
        ensureRegistered()
        syncProfile()
        if (!_uiState.value.inAppRatingEnabled) return emptyList()
        if (!target.isValid) return emptyList()
        return connectedRatingProviders()
            .filter { provider -> provider.supportsRatingTarget(target) }
            .map(TrackingRatingProvider::providerId)
    }

    fun providersFor(scope: TrackingRatingScope): List<TrackingProviderId> {
        ensureRegistered()
        syncProfile()
        if (!_uiState.value.inAppRatingEnabled) return emptyList()
        return connectedRatingProviders()
            .filter { provider -> scope in provider.supportedRatingScopes }
            .map(TrackingRatingProvider::providerId)
    }

    fun enabledProvidersFor(target: TrackingRatingTarget): List<TrackingProviderId> {
        syncProfile()
        val disabled = _uiState.value.disabledProviders
        return providersFor(target).filterNot { it in disabled }
    }

    fun setProviderEnabled(providerId: TrackingProviderId, enabled: Boolean) {
        syncProfile()
        val profileId = _uiState.value.profileId
        val next = _uiState.value.disabledProviders.let { if (enabled) it - providerId else it + providerId }
        _uiState.update { it.copy(disabledProviders = next) }
        UserRatingsStorage.saveDisabledProviders(profileId, next.joinToString(",") { it.storageId })
        // Re-enabling must kick the provider's refresh (e.g. MDBList ratings bucket),
        // like the legacy rating-source picker does via TrackingRatings.setSource.
        if (enabled) TrackingProviderRegistry.ratingProvider(providerId)?.onEnabled()
    }

    fun entryKey(target: TrackingRatingTarget): String = "${ProfileRepository.activeProfileId}|${target.key}"

    fun load(target: TrackingRatingTarget, maxAgeMs: Long = CACHE_TTL_MS) {
        val providers = providersFor(target)
        if (providers.isEmpty()) return
        syncProfile()
        val key = entryKey(target)
        val existing = _uiState.value.entries[key]
        if (existing != null &&
            existing.loadedAtMs > 0L &&
            nowMs() - existing.loadedAtMs <= maxAgeMs &&
            providers.all { it in existing.byProvider }
        ) {
            return
        }
        // Dedupe in-flight reads: stars + sheet + episode sheet for the same
        // target (and provider `changes` emissions) must not re-read a provider
        // that is already loading — Trakt's read has refresh side effects.
        val toLoad = providers.filterNot { it in (existing?.loadingProviders ?: emptySet()) }
        if (toLoad.isEmpty()) return
        val startRevision = existing?.revision ?: 0L
        updateEntry(key) { entry -> entry.copy(loadingProviders = entry.loadingProviders + toLoad) }
        toLoad.forEach { providerId ->
            scope.launch {
                val provider = TrackingProviderRegistry.ratingProvider(providerId)
                if (provider == null) {
                    updateEntry(key) { entry ->
                        entry.copy(loadingProviders = entry.loadingProviders - providerId)
                    }
                    return@launch
                }
                val rating = runCatching {
                    provider.ratingForTarget(target)
                        ?.roundToInt()
                        ?.takeIf { it in TRACKING_RATING_MIN..TRACKING_RATING_MAX }
                }
                rating.exceptionOrNull()?.let { error ->
                    if (error is CancellationException) throw error
                    log.w { "Failed to read ${providerId.storageId} rating: ${InAppLogger.throwableSummary(error)}" }
                }
                updateEntry(key) { entry ->
                    // Never overwrite an optimistic write that is still in
                    // flight with the provider's pre-write value.
                    val applied = rating.isSuccess && entry.revision == startRevision &&
                        providerId !in entry.savingProviders
                    entry.copy(
                        byProvider = if (applied) {
                            entry.byProvider + (providerId to rating.getOrNull())
                        } else {
                            entry.byProvider
                        },
                        loadingProviders = entry.loadingProviders - providerId,
                        // A successful read supersedes a stale write failure.
                        failedProviders = if (applied) {
                            entry.failedProviders - providerId
                        } else {
                            entry.failedProviders
                        },
                        // Only stamp freshness for a value actually applied; a
                        // skipped/failed read must not suppress the next reload.
                        // (A cold-cache null is still stamped, but the UI's
                        // provider-`changes` collector force-reloads past it.)
                        loadedAtMs = if (applied) nowMs() else entry.loadedAtMs,
                    )
                }
            }
        }
    }

    fun rate(target: TrackingRatingTarget, rating: Int) {
        require(rating in TRACKING_RATING_MIN..TRACKING_RATING_MAX) { "Rating must be 1..10" }
        write(target, rating)
    }

    fun remove(target: TrackingRatingTarget) = write(target, null)

    private fun write(target: TrackingRatingTarget, rating: Int?) {
        val providers = enabledProvidersFor(target)
        if (providers.isEmpty()) {
            scope.launch { NuvioToastController.show(getString(Res.string.user_rating_no_provider)) }
            return
        }
        val profileId = _uiState.value.profileId
        val key = entryKey(target)
        val previous = _uiState.value.entries[key]?.byProvider.orEmpty()
        var writeRevision = 0L
        updateEntry(key) { entry ->
            writeRevision = entry.revision + 1
            entry.copy(
                byProvider = entry.byProvider + providers.associateWith { rating },
                savingProviders = entry.savingProviders + providers,
                failedProviders = entry.failedProviders - providers.toSet(),
                revision = writeRevision,
                loadedAtMs = nowMs(),
            )
        }
        scope.launch {
            val outcomes = coroutineScope {
                providers.map { providerId ->
                    async {
                        providerId to try {
                            val provider = TrackingProviderRegistry.ratingProvider(providerId)
                                ?: error("Provider not registered")
                            provider.rateTarget(profileId, target, rating).isComplete
                        } catch (error: CancellationException) {
                            // Providers throw CancellationException from profile-changed
                            // guards (sometimes after the remote write landed). That is a
                            // per-provider failure here, not coroutine cancellation:
                            // rethrowing would cancel sibling writes and skip the
                            // savingProviders cleanup, wedging the sheet mid-save.
                            if (!isActive) throw error
                            log.w { "Failed to write ${providerId.storageId} rating: profile changed" }
                            false
                        } catch (error: Throwable) {
                            log.w { "Failed to write ${providerId.storageId} rating: ${InAppLogger.throwableSummary(error)}" }
                            false
                        }
                    }
                }.awaitAll()
            }
            // A profile switch/wipe mid-write reset the state; completing into it would
            // resurrect the old profile's entry and toast under the new profile.
            if (_uiState.value.profileId != profileId) return@launch
            val succeeded = outcomes.filter { it.second }.map { it.first }
            val failed = outcomes.filterNot { it.second }.map { it.first }
            updateEntry(key) { entry ->
                // A newer write superseded this one: only release the saving flags,
                // never roll its value back over the newer optimistic/saved value.
                if (entry.revision != writeRevision) {
                    entry.copy(savingProviders = entry.savingProviders - providers.toSet())
                } else {
                    entry.copy(
                        byProvider = entry.byProvider + failed.associateWith { previous[it] },
                        savingProviders = entry.savingProviders - providers.toSet(),
                        failedProviders = entry.failedProviders + failed,
                    )
                }
            }
            if (succeeded.isNotEmpty()) {
                val names = succeeded.joinToString(", ") { it.displayName }
                NuvioToastController.show(
                    if (rating == null) {
                        getString(Res.string.user_rating_removed, names)
                    } else {
                        getString(Res.string.user_rating_saved, rating, names)
                    },
                )
            }
            if (failed.isNotEmpty()) {
                NuvioToastController.show(
                    getString(Res.string.user_rating_sync_failed, failed.joinToString(", ") { it.displayName }),
                    durationMillis = 4000L,
                )
            }
        }
    }

    private fun connectedRatingProviders(): List<TrackingRatingProvider> {
        val connected = TrackingProviderRegistry.connectedProviderIdsSnapshot()
        return TrackingProviderRegistry.ratingProviders()
            .filter { it.providerId in connected }
            .sortedBy { it.providerId.ordinal }
    }

    private fun ensureRegistered() {
        if (registered) return
        ensureTrackingProvidersRegistered()
        registered = true
    }

    private fun updateEntry(key: String, transform: (UserRatingEntry) -> UserRatingEntry) {
        _uiState.update { state ->
            // Re-insert at the end so map order is least-recently-used first,
            // then evict down to the cap (never an entry mid-load/save).
            val entries = (state.entries - key) +
                (key to transform(state.entries[key] ?: UserRatingEntry()))
            if (entries.size <= MAX_ENTRIES) {
                state.copy(entries = entries)
            } else {
                val evictable = entries.entries
                    .filter { (entryKey, entry) ->
                        entryKey != key && !entry.isLoading && !entry.isSaving
                    }
                    .map { it.key }
                    .take(entries.size - MAX_ENTRIES)
                state.copy(entries = entries - evictable.toSet())
            }
        }
    }

    /** Profile-switch/account-wipe hook: entries are profile-keyed but must not linger. */
    fun onProfileChanged() {
        _uiState.value = UserRatingsUiState()
    }

    fun clearLocalState() = onProfileChanged()

    private fun syncProfile() {
        val profileId = ProfileRepository.activeProfileId
        if (_uiState.value.profileId == profileId) return
        val disabled = UserRatingsStorage.loadDisabledProviders(profileId)
            .orEmpty()
            .split(',')
            .mapNotNull(TrackingProviderId::fromStorage)
            .toSet()
        val inAppRatingEnabled = UserRatingsStorage.loadInAppRatingEnabled(profileId) ?: true
        _uiState.update {
            it.copy(profileId = profileId, disabledProviders = disabled, inAppRatingEnabled = inAppRatingEnabled)
        }
    }

    private fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()
}
