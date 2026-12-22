package com.nuvio.app.features.library

import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.tracking.ensureTrackingProvidersRegistered
import com.nuvio.app.features.addons.ADDON_LIBRARY_RESOURCE
import com.nuvio.app.features.addons.AddonEventDispatcher
import com.nuvio.app.features.addons.AddonLibraryAction
import com.nuvio.app.features.library.sync.LibrarySyncAdapter
import com.nuvio.app.features.library.sync.SupabaseLibrarySyncAdapter
import com.nuvio.app.features.library.sync.consumeCursorPages
import com.nuvio.app.features.library.sync.libraryDeltaPageSize
import com.nuvio.app.features.library.sync.librarySnapshotPageSize
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.core.poster.CustomPosterUrlRepository
import com.nuvio.app.features.servers.ServerItemRef
import com.nuvio.app.features.tracking.TrackingLibraryProvider
import com.nuvio.app.features.tracking.TrackingLibraryTab
import com.nuvio.app.features.tracking.TrackingListStatus
import com.nuvio.app.features.tracking.TrackingMembershipApplyResult
import com.nuvio.app.features.tracking.TrackingMembershipResolution
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingProviderRegistry
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import com.nuvio.app.features.tracking.TrackingSettingsRepository
import com.nuvio.app.features.tracking.supportsContentType
import com.nuvio.app.features.tracking.effectiveLibrarySourceMode as resolveEffectiveLibrarySourceMode
import com.nuvio.app.features.tracking.providerId
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.library_other
import nuvio.composeapp.generated.resources.library_server_title_unsupported
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString

object LibraryRepository {
    private const val pushDebounceMs = 500L
    private const val MAX_PUSH_RETRY_ATTEMPTS = 3
    private const val PUSH_RETRY_BASE_MS = 5_000L

    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("LibraryRepository")

    private val _uiState = MutableStateFlow(LibraryUiState())
    val uiState: StateFlow<LibraryUiState> = _uiState.asStateFlow()

    private val localState = LibraryLocalState()
    private val _localSnapshots = MutableStateFlow(localState.snapshot())
    internal val localSnapshots: StateFlow<LibraryLocalSnapshot> = _localSnapshots.asStateFlow()
    private val loadLock = SynchronizedObject()
    private val nuvioSyncMutex = Mutex()
    private val persistenceLock = SynchronizedObject()
    private val lastPersistedRevisionByProfile = mutableMapOf<Int, Long>()
    private val persistCoalescer = LibraryPersistCoalescer(syncScope) { snapshot ->
        // Encode off-lock on the writer thread; the returned commit runs
        // under the coalescer lock so deletion/wipe cannot be raced.
        val payload = LibraryStoragePayloadCodec.encode(snapshot)
        val commit: () -> Unit = {
            synchronized(persistenceLock) {
                val profileId = snapshot.token.profileId
                val lastPersistedRevision = lastPersistedRevisionByProfile[profileId] ?: Long.MIN_VALUE
                if (snapshot.revision > lastPersistedRevision) {
                    LibraryStorage.savePayload(profileId, payload)
                    lastPersistedRevisionByProfile[profileId] = snapshot.revision
                }
            }
        }
        commit
    }
    internal var syncAdapter: LibrarySyncAdapter = SupabaseLibrarySyncAdapter

    init {
        ensureTrackingProvidersRegistered()
        syncScope.launch {
            TrackingProviderRegistry.connectedProviderIds.collectLatest {
                TrackingProviderRegistry.connectedLibraryProviders().forEach(TrackingLibraryProvider::prepare)
                activeLibraryProvider()?.let { provider ->
                    refreshLibraryProvider(
                        provider = provider,
                        reason = "connection state change",
                        intent = provider.connectionRefreshIntent,
                    )
                }
                publish()
            }
        }
        syncScope.launch {
            TrackingSettingsRepository.uiState
                .map { it.librarySourceMode }
                .distinctUntilChanged()
                .collectLatest {
                    publish()
                    activeLibraryProvider()?.let { provider ->
                        provider.prepare()
                        refreshLibraryProviderAsync(provider)
                    }
                }
        }
        TrackingProviderRegistry.libraryProviders().forEach { provider ->
            syncScope.launch {
                provider.changes.collectLatest {
                    if (TrackingProviderRegistry.isAuthenticated(provider.providerId)) {
                        publish()
                    }
                }
            }
        }
        syncScope.launch {
            kotlinx.coroutines.flow.combine(
                CustomPosterUrlRepository.pattern,
                CustomPosterUrlRepository.enabledScreens
            ) { _, _ -> Unit }
                .distinctUntilChanged()
                .drop(1)
                .collectLatest { publish() }
        }
        // Anonymous -> registered (or account switch): pending changes
        // queued while push was auth-gated must flush without waiting for
        // the next local mutation (library queue stranding, sync C13).
        // pushToServer re-checks identity, so a stale snapshot is safe.
        syncScope.launch {
            AuthRepository.state
                .map { state ->
                    (state as? AuthState.Authenticated)?.takeUnless { it.isAnonymous }?.userId
                }
                .distinctUntilChanged()
                .drop(1)
                .collectLatest { userId ->
                    if (userId != null) pushToServer(localState.snapshot())
                }
        }
    }

    fun ensureLoaded() {
        LibraryStatusAutomation.ensureStarted()
        ensureTrackingProvidersRegistered()
        TrackingProviderRegistry.ensureLoaded()
        TrackingSettingsRepository.ensureLoaded()
        TrackingProviderRegistry.libraryProviders().forEach(TrackingLibraryProvider::ensureLoaded)
        while (true) {
            val activeProfileId = ProfileRepository.activeProfileId
            val snapshot = localState.snapshot()
            if (snapshot.hasLoaded && snapshot.token.profileId == activeProfileId) break
            loadFromDisk(activeProfileId)
        }
        TrackingProviderRegistry.connectedLibraryProviders().forEach(TrackingLibraryProvider::prepare)
        activeLibraryProvider()?.let(::refreshLibraryProviderAsync)
    }

    /**
     * Non-blocking variant for composition / first Library entry: the
     * file read + full JSON decode + publish happen on [Dispatchers.Default]
     * behind the loading state instead of hitching the main thread in
     * proportion to library size. Synchronous [ensureLoaded] remains for
     * callers that need the data immediately (isSaved, mutations); it
     * serializes on the same load lock if it races this load.
     */
    fun ensureLoadedAsync() {
        LibraryStatusAutomation.ensureStarted()
        ensureTrackingProvidersRegistered()
        TrackingProviderRegistry.ensureLoaded()
        TrackingSettingsRepository.ensureLoaded()
        TrackingProviderRegistry.libraryProviders().forEach(TrackingLibraryProvider::ensureLoaded)
        val profileId = ProfileRepository.activeProfileId
        val snapshot = localState.snapshot()
        if (snapshot.hasLoaded && snapshot.token.profileId == profileId) {
            TrackingProviderRegistry.connectedLibraryProviders().forEach(TrackingLibraryProvider::prepare)
            activeLibraryProvider()?.let(::refreshLibraryProviderAsync)
            return
        }
        syncScope.launch {
            if (!loadFromDisk(profileId)) return@launch
            TrackingProviderRegistry.connectedLibraryProviders().forEach(TrackingLibraryProvider::prepare)
            activeLibraryProvider()?.let(::refreshLibraryProviderAsync)
        }
    }

    fun onProfileChanged(profileId: Int) {
        val current = localState.snapshot()
        if (profileId == current.token.profileId && current.hasLoaded) return

        TrackingProviderRegistry.libraryProviders().forEach(TrackingLibraryProvider::onProfileChanged)
        // Async: profile switch is a UI action; decoding the incoming
        // profile's whole library synchronously hitched it. loadFromDisk
        // publishes the loading state first, so the previous profile's
        // items never linger on screen.
        syncScope.launch {
            if (!loadFromDisk(profileId)) return@launch
            TrackingProviderRegistry.connectedLibraryProviders().forEach(TrackingLibraryProvider::prepare)
            activeLibraryProvider()?.let(::refreshLibraryProviderAsync)
        }
    }

    /** Profile deletion: a recreated index must not inherit items/statuses. */
    fun removeProfileData(profileId: Int) {
        val wasLoadedProfile = localState.snapshot().token.profileId == profileId
        // Invalidate first/atomically: a coalesced persist still pending
        // for this profile must not resurrect the erased payload.
        persistCoalescer.invalidate(profileId) {
            LibraryStorage.removePayload(profileId)
            LibraryDisplaySettingsStorage.removePayload(profileId)
            LibraryReleaseScheduleStorage.removePayload(profileId)
        }
        if (wasLoadedProfile) {
            // Deleting the active profile with none remaining (signed-in
            // path has no selectProfile to follow) must not leave the
            // deleted profile's items/statuses live in memory; with a
            // survivor, the following profile switch reloads anyway.
            clearLocalState()
            LibraryDisplaySettingsRepository.clearLocalState()
        }
    }

    fun clearLocalState() {
        persistCoalescer.invalidateAll {}
        val transition = synchronized(loadLock) { localState.reset() }
        transition.detachedPushJob?.cancel()
        TrackingProviderRegistry.libraryProviders().forEach(TrackingLibraryProvider::clearLocalState)
        _uiState.value = LibraryUiState()
        _localSnapshots.value = localState.snapshot()
    }

    internal fun runAccountStorageWipe(wipeStorage: () -> Unit) {
        synchronized(loadLock) {
            val transition = localState.reset()
            transition.detachedPushJob?.cancel()
            persistCoalescer.invalidateAll {
                synchronized(persistenceLock) {
                    try {
                        wipeStorage()
                    } finally {
                        lastPersistedRevisionByProfile.clear()
                    }
                }
            }
        }
    }

    private fun loadFromDisk(profileId: Int): Boolean {
        var shouldPublish = false
        val loaded = synchronized(loadLock) {
            if (ProfileRepository.activeProfileId != profileId) return@synchronized false
            val current = localState.snapshot()
            if (current.hasLoaded && current.token.profileId == profileId) {
                return@synchronized true
            }

            val transition = localState.beginProfileLoad(profileId)
            transition.detachedPushJob?.cancel()
            // Publish the loading state before the read/decode so an
            // async load never leaves the previous profile's items (or a
            // stale empty state) on screen behind the skeleton.
            _localSnapshots.value = transition.snapshot
            _uiState.value = LibraryUiState(isLoading = true)
            shouldPublish = completeLoadFromDisk(transition.snapshot.token)
            shouldPublish
        }
        if (shouldPublish) {
            publish()
            // Pending changes persisted from a previous session (offline
            // edit -> reopen online) flush on load, not only on the next
            // mutation (sync C13). Auth-gated inside pushToServer.
            pushToServer(localState.snapshot())
        }
        return loaded
    }

    private fun completeLoadFromDisk(token: LibraryProfileToken): Boolean {
        val payload = LibraryStorage.loadPayload(token.profileId).orEmpty().trim()
        val storedPayload = if (payload.isNotEmpty()) {
            LibraryStoragePayloadCodec.decode(payload)
        } else {
            StoredLibraryPayload()
        }

        return localState.completeProfileLoad(
            token = token,
            activeProfileId = ProfileRepository.activeProfileId,
            items = storedPayload.items,
            deltaCursorEventId = storedPayload.deltaCursorEventId,
            deltaInitialized = storedPayload.deltaInitialized,
            pendingUpsertKeys = storedPayload.pendingUpsertKeys,
            pendingDeleteKeys = storedPayload.pendingDeleteKeys,
            snapshotVersion = storedPayload.snapshotVersion,
            healOnlyUpsertKeys = storedPayload.healOnlyUpsertKeys,
        ) != null
    }

    suspend fun pullFromServer(
        profileId: Int,
        refreshIntent: TrackingRefreshIntent = TrackingRefreshIntent.AUTOMATIC,
        // SyncManager passes true so a failed pull is not recorded as
        // sync success/freshness (sync C4); UI callers keep fire-and-forget.
        propagateFailure: Boolean = false,
    ) {
        val operationToken = activeOperationToken(profileId) ?: run {
            log.d { "Skipping library pull for inactive profile $profileId" }
            return
        }

        activeLibraryProvider()?.let { provider ->
            refreshLibraryProvider(
                provider = provider,
                reason = "explicit pull",
                intent = refreshIntent,
            )
            if (!isActiveOperation(operationToken)) return
            publish()
            return
        }

        var pullFailure: Throwable? = null
        nuvioSyncMutex.withLock {
            val serializedToken = activeOperationToken(profileId) ?: return@withLock
            val pullSnapshot = localState.markPullStarted(serializedToken) ?: return@withLock

            try {
                if (pullSnapshot.needsSnapshot) {
                    val cursorBeforeSnapshot = syncAdapter.getDeltaCursor(profileId)
                    val serverItems = syncAdapter.pullSnapshot(
                        profileId = profileId,
                        pageSize = librarySnapshotPageSize,
                    )
                    val applyResult = localState.applyServerItems(
                        pullSnapshot = pullSnapshot,
                        serverItems = serverItems,
                        cursorEventId = cursorBeforeSnapshot,
                    ) ?: return@withLock
                    persist(applyResult.snapshot)
                    publish()
                    // Healed legacy null-status rows (and any preserved
                    // pending changes) must reach the server, or the
                    // next snapshot would find them null again.
                    pushToServer(applyResult.snapshot)
                    if (applyResult.preservedLocalItems) {
                        log.i {
                            "Merged pending local library changes during snapshot bootstrap " +
                                "profile=$profileId items=${applyResult.snapshot.items.size}"
                        }
                    }
                }
                pullLibraryDelta(serializedToken, profileId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                log.e(error) { "Failed to pull library from server" }
                pullFailure = error
            }
        }
        // Flush pending local changes after every pull (delta included,
        // not just snapshot bootstrap) and after a failed pull — the push
        // RPC may succeed where the pull did not, and its own bounded
        // retry covers the offline case (sync C13).
        if (isActiveOperation(operationToken)) {
            pushToServer(localState.snapshot())
        }
        if (propagateFailure) pullFailure?.let { throw it }
    }

    private suspend fun pullLibraryDelta(
        token: LibraryProfileToken,
        profileId: Int,
    ) {
        val initialSnapshot = localState.snapshot()
        if (initialSnapshot.token != token) return
        consumeCursorPages(
            initialCursor = initialSnapshot.deltaCursorEventId,
            pageSize = libraryDeltaPageSize,
            fetchPage = { cursor, limit ->
                if (isActiveOperation(token)) {
                    syncAdapter.pullDelta(
                        profileId = profileId,
                        sinceEventId = cursor,
                        limit = limit,
                    )
                } else {
                    emptyList()
                }
            },
            applyPage = { events, _ ->
                if (!isActiveOperation(token)) {
                    null
                } else {
                    localState.applyDeltaEvents(token, events)?.also { snapshot ->
                        persist(snapshot)
                        publish()
                    }?.deltaCursorEventId
                }
            },
        )
    }

    private fun activeOperationToken(profileId: Int): LibraryProfileToken? {
        if (ProfileRepository.activeProfileId != profileId) return null
        if (!loadFromDisk(profileId)) return null
        return localState.currentTokenIfLoaded(profileId)
            ?.takeIf { ProfileRepository.activeProfileId == profileId }
    }

    private fun isActiveOperation(token: LibraryProfileToken): Boolean =
        localState.isCurrent(token) && ProfileRepository.activeProfileId == token.profileId

    suspend fun toggleSaved(
        item: LibraryItem,
        confirmedRemovalProviders: Set<TrackingProviderId> = emptySet(),
    ): TrackingMembershipApplyResult = withAddonLibraryEvent(item.id, item.type) {
        toggleSavedInternal(item, confirmedRemovalProviders)
    }

    private suspend fun toggleSavedInternal(
        item: LibraryItem,
        confirmedRemovalProviders: Set<TrackingProviderId>,
    ): TrackingMembershipApplyResult {
        ensureLoaded()

        activeLibraryProvider()?.let { provider ->
            if (item.isServerItem) throw IllegalStateException(getString(Res.string.library_server_title_unsupported))
            val providerMembership = provider.membership(item)
            val desiredMembership = provider.toggledDefaultMembership(providerMembership)
            log.i {
                "toggleSaved routed to ${provider.providerId.storageId} library source " +
                    "item=${item.id} type=${item.type} profile=${localState.snapshot().token.profileId}"
            }
            return applyMembershipChanges(
                item = item,
                desiredMembership = desiredMembership,
                confirmedRemovalProviders = confirmedRemovalProviders,
                targetProviderIds = setOf(provider.providerId),
                updateLocal = false,
            )
        }

        return toggleLocalSavedInternal(item)
    }

    fun toggleLocalSaved(item: LibraryItem) {
        ensureLoaded()
        withAddonLibraryEvent(item.id, item.type) {
            toggleLocalSavedInternal(item)
        }
    }

    private fun toggleLocalSavedInternal(item: LibraryItem): TrackingMembershipApplyResult {
        val savedItem = item.copy(savedAtEpochMs = LibraryClock.nowEpochMs(), statusUpdatedAt = 0L)
        // Only compute (and only over this item's history) when adding:
        // removals discarded it after grouping the entire progress/watched
        // history on the caller's (UI) thread.
        val alreadySaved = localState.find(item.id, item.type) != null
        val initialStatus = if (alreadySaved) null else initialStatus(savedItem)
        val result = localState.toggle(
            if (initialStatus == null) savedItem else savedItem.copy(status = initialStatus),
        )
        if (result.isSaved) {
            log.i {
                "Saving local library item item=${item.id} type=${item.type} " +
                    "profile=${result.snapshot.token.profileId}"
            }
        } else {
            log.i {
                "Removing local library item id=${item.id} type=${item.type} " +
                    "profile=${result.snapshot.token.profileId}"
            }
        }
        persist(result.snapshot)
        publish()
        pushToServer(result.snapshot)
        return TrackingMembershipApplyResult(addedStatus = initialStatus?.takeIf { result.isSaved })
    }

    private fun initialStatus(item: LibraryItem): TrackingListStatus =
        LibraryStatusRules.initialStatus(
            item = item,
            progress = WatchProgressRepository.uiState.value.entries.filter { it.parentMetaId == item.id },
            watched = WatchedRepository.uiState.value.items.filter { it.id == item.id },
            fullyWatchedSeriesKeys = WatchedRepository.fullyWatchedSeriesKeys.value,
        )

    fun save(item: LibraryItem) {
        ensureLoaded()
        val snapshot = localState.upsert(item.copy(savedAtEpochMs = LibraryClock.nowEpochMs()))
        log.i {
            "Saving local library item item=${item.id} type=${item.type} profile=${snapshot.token.profileId}"
        }
        persist(snapshot)
        publish()
        pushToServer(snapshot)
    }

    fun remove(id: String) {
        ensureLoaded()
        val removedType = if (AddonEventDispatcher.hasEnabledAddonFor(ADDON_LIBRARY_RESOURCE)) savedItem(id)?.type else null
        val result = localState.removeById(id)
        if (result.affectedCount > 0) {
            removedType?.let { type ->
                AddonEventDispatcher.library(type = type, id = id, action = AddonLibraryAction.LIBRARY_REMOVE)
            }
            log.i {
                "Removing local library item id=$id profile=${result.snapshot.token.profileId} " +
                    "removed=${result.affectedCount}"
            }
            persist(result.snapshot)
            publish()
            pushToServer(result.snapshot)
        }
    }

    private fun remove(id: String, type: String) {
        ensureLoaded()
        val result = localState.remove(id, type)
        if (result.affectedCount > 0) {
            log.i {
                "Removing local library item id=$id type=$type profile=${result.snapshot.token.profileId}"
            }
            persist(result.snapshot)
            publish()
            pushToServer(result.snapshot)
        }
    }

    fun isSaved(id: String, type: String? = null): Boolean {
        ensureLoaded()

        activeLibraryProvider()?.let { provider -> return provider.contains(id, type) }

        return if (type != null) {
            localState.contains(id, type)
        } else {
            localState.containsId(id)
        }
    }

    fun membershipLookup(): LibraryMembershipLookup {
        ensureLoaded()

        activeLibraryProvider()?.let { provider -> return provider.membershipLookup() }

        val keys = localState.keys()
        return LibraryMembershipLookup { itemId, itemType -> libraryItemKey(itemId, itemType) in keys }
    }

    fun savedItem(id: String): LibraryItem? {
        ensureLoaded()

        activeLibraryProvider()?.let { provider -> return provider.find(id) }

        return localState.findById(id)
    }

    fun libraryListTabs(item: LibraryItem? = null): List<TrackingLibraryTab> =
        libraryTabsWithLocal(
            TrackingProviderRegistry.connectedLibraryProviders()
                .flatMap { provider -> provider.snapshot().tabs },
        ).filter { tab ->
            item == null || (tab.supportsContentType(item.type) && (!item.isServerItem || tab.providerId == null))
        }

    internal fun listManagementContext(): LibraryManagementContext? {
        val source = effectiveLibrarySourceMode()
        val provider = activeLibraryProvider(source) ?: return null
        if (provider.listManager == null) return null
        val account = TrackingProviderRegistry.authProvider(provider.providerId) ?: return null
        return LibraryManagementContext(ProfileRepository.activeProfileId, source, account.accountGeneration)
    }

    internal fun listManager(context: LibraryManagementContext): com.nuvio.app.features.tracking.TrackingListManager {
        check(context == listManagementContext()) { "Library account changed" }
        return requireNotNull(activeLibraryProvider(context.source)?.listManager)
    }

    suspend fun getMembershipSnapshot(item: LibraryItem): Map<String, Boolean> {
        ensureLoaded()
        val localStatus = localState.find(item.id, item.type)?.effectiveStatus
        val memberships = linkedMapOf<String, Boolean>()
        if (!item.isServerItem) {
            TrackingProviderRegistry.connectedLibraryProviders().forEach { provider ->
                memberships += provider.membership(item)
            }
        }
        return libraryMembershipWithLocal(localStatus = localStatus, providerMembership = memberships)
    }

    suspend fun applyMembershipChanges(
        item: LibraryItem,
        desiredMembership: Map<String, Boolean>,
        confirmedRemovalProviders: Set<TrackingProviderId> = emptySet(),
    ): TrackingMembershipApplyResult = withAddonLibraryEvent(item.id, item.type) {
        applyMembershipChanges(
            item = item,
            desiredMembership = desiredMembership,
            confirmedRemovalProviders = confirmedRemovalProviders,
            targetProviderIds = null,
            updateLocal = true,
        )
    }

    private inline fun <T> withAddonLibraryEvent(id: String, type: String, mutation: () -> T): T {
        if (!AddonEventDispatcher.hasEnabledAddonFor(ADDON_LIBRARY_RESOURCE)) return mutation()
        val wasSaved = isSaved(id, type)
        val result = mutation()
        val isSavedNow = isSaved(id, type)
        if (wasSaved != isSavedNow) {
            AddonEventDispatcher.library(
                type = type,
                id = id,
                action = if (isSavedNow) AddonLibraryAction.LIBRARY_ADD else AddonLibraryAction.LIBRARY_REMOVE,
            )
        }
        return result
    }

    private suspend fun applyMembershipChanges(
        item: LibraryItem,
        desiredMembership: Map<String, Boolean>,
        confirmedRemovalProviders: Set<TrackingProviderId>,
        targetProviderIds: Set<TrackingProviderId>?,
        updateLocal: Boolean,
    ): TrackingMembershipApplyResult {
        ensureLoaded()
        val localDesired = selectedLocalLibraryStatus(desiredMembership)
        val currentLocalStatus = localState.find(item.id, item.type)?.effectiveStatus
        val profileId = localState.snapshot().token.profileId
        val requestedChanges = TrackingProviderRegistry.connectedLibraryProviders()
            .filter { provider -> targetProviderIds == null || provider.providerId in targetProviderIds }
            .mapNotNull { provider ->
                val providerListKeys = provider.snapshot().tabs.mapTo(mutableSetOf(), TrackingLibraryTab::key)
                val providerMembership = desiredMembership.filterKeys(providerListKeys::contains)
                providerMembership.takeIf { membership -> membership.isNotEmpty() }?.let { membership ->
                    provider to membership
                }
            }
        if (item.isServerItem && requestedChanges.any { (_, membership) -> membership.values.any { it } }) {
            throw IllegalStateException(getString(Res.string.library_server_title_unsupported))
        }
        val providerChanges = if (item.isServerItem) emptyList() else requestedChanges
        val requiredConfirmations = providerChanges.mapNotNull { (provider, providerMembership) ->
            provider.membershipRemovalConfirmation(item, providerMembership)
                ?.takeUnless { confirmation -> confirmation.providerId in confirmedRemovalProviders }
        }
        log.i {
            "Applying library membership item=${item.id} type=${item.type} profile=$profileId " +
                "localDesired=$localDesired currentLocal=$currentLocalStatus " +
                "connectedProviders=${TrackingProviderRegistry.connectedProviderIdsSnapshot()}"
        }
        if (requiredConfirmations.isNotEmpty()) {
            return TrackingMembershipApplyResult(
                requiredRemovalConfirmations = requiredConfirmations,
            )
        }
        // A current status whose row the picker does not offer for this
        // type (e.g. a movie in Watching/On Hold, series-only tabs) is
        // absent from desiredMembership; treating that absence as a
        // deselect would silently remove the item on Save. Only clear
        // when the current status's own key was offered and unchecked,
        // or when a different status was explicitly selected.
        val currentStatusOffered = currentLocalStatus == null ||
            localLibraryStatusKey(currentLocalStatus) in desiredMembership
        val localChangeNeeded = updateLocal &&
            desiredMembership.keys.any(::isLocalLibraryStatusKey) &&
            localDesired != currentLocalStatus &&
            (localDesired != null || currentStatusOffered)

        // Providers first: applying local first left local + earlier
        // providers changed when a later provider failed, with only an
        // error surfaced. Local now applies only on full provider success.
        var firstFailure: Throwable? = null
        val resolutions = mutableListOf<TrackingMembershipResolution>()
        providerChanges.forEach { (provider, providerMembership) ->
            try {
                provider.applyMembership(
                    profileId = profileId,
                    item = item,
                    desiredMembership = providerMembership,
                    destructiveRemovalConfirmed = provider.providerId in confirmedRemovalProviders,
                )?.let(resolutions::add)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (firstFailure == null) firstFailure = error
                log.e(error) { "Failed to update ${provider.providerId.storageId} library membership" }
            }
        }
        if (firstFailure == null && localChangeNeeded) {
            applyLocalStatus(item, localDesired)
        }
        publish()
        firstFailure?.let { throw it }
        return TrackingMembershipApplyResult(resolutions = resolutions)
    }

    private fun applyLocalStatus(item: LibraryItem, status: TrackingListStatus?) {
        val existing = localState.find(item.id, item.type)
        when {
            status == null -> remove(item.id, item.type)
            existing == null -> save(item.copy(status = status, statusUpdatedAt = 0L))
            else -> applyStatusChanges(
                listOf(
                    LibraryStatusChange(
                        contentId = existing.id,
                        contentType = existing.type,
                        status = status,
                        statusUpdatedAt = maxOf(LibraryClock.nowEpochMs(), existing.statusUpdatedAt + 1L),
                    ),
                ),
            )
        }
    }

    internal fun applyAutomaticStatusChanges(token: LibraryProfileToken, changes: Collection<LibraryStatusChange>) {
        applyStatusChanges(changes, token)
    }

    private fun applyStatusChanges(
        changes: Collection<LibraryStatusChange>,
        token: LibraryProfileToken? = null,
    ): Boolean {
        val result = localState.setStatuses(changes, token)
        if (result.affectedCount == 0) return false
        log.i {
            "Updating local library statuses count=${result.affectedCount} profile=${result.snapshot.token.profileId}"
        }
        persist(result.snapshot)
        publish()
        pushToServer(result.snapshot)
        return true
    }

    suspend fun removeFromList(
        item: LibraryItem,
        listKey: String,
        confirmedRemovalProviders: Set<TrackingProviderId> = emptySet(),
    ): TrackingMembershipApplyResult = withAddonLibraryEvent(item.id, item.type) {
        removeFromListInternal(item, listKey, confirmedRemovalProviders)
    }

    private suspend fun removeFromListInternal(
        item: LibraryItem,
        listKey: String,
        confirmedRemovalProviders: Set<TrackingProviderId>,
    ): TrackingMembershipApplyResult {
        ensureLoaded()
        val targetProvider = TrackingProviderRegistry.connectedLibraryProviders()
            .firstOrNull { provider -> provider.snapshot().tabs.any { tab -> tab.key == listKey } }
        val isLocalList = isLocalLibraryStatusKey(listKey)
        val currentMembership = if (isLocalList) {
            localLibraryMembership(localState.find(item.id, item.type)?.effectiveStatus)
        } else {
            targetProvider?.membership(item).orEmpty()
        }
        val desiredMembership = libraryMembershipWithRemovedList(
            currentMembership = currentMembership,
            listKey = listKey,
        )
        return applyMembershipChanges(
            item = item,
            desiredMembership = desiredMembership,
            confirmedRemovalProviders = confirmedRemovalProviders,
            targetProviderIds = targetProvider?.let { provider -> setOf(provider.providerId) }.orEmpty(),
            updateLocal = isLocalList,
        )
    }

    private fun pushToServer(
        snapshot: LibraryLocalSnapshot,
        delayMs: Long = pushDebounceMs,
        attempt: Int = 0,
    ) {
        if (!snapshot.hasPendingPush) return
        val authState = AuthRepository.state.value
        val profileId = snapshot.token.profileId
        if (authState !is AuthState.Authenticated) {
            log.w { "Skipping library push: auth state is ${authState::class.simpleName} profile=$profileId" }
            return
        }
        if (authState.isAnonymous) {
            log.w { "Skipping library push: anonymous auth user=${authState.userId} profile=$profileId" }
            return
        }
        // Identity captured at schedule time: an account switch inside the
        // debounce/mutex wait must not push this snapshot under the new
        // account (sync C14 library half).
        val userIdAtSchedule = authState.userId
        val pushJob = syncScope.launch(start = CoroutineStart.LAZY) {
            delay(delayMs)
            var retrySnapshot: LibraryLocalSnapshot? = null
            nuvioSyncMutex.withLock {
                // Stale revision (a pull/mutation landed since scheduling)
                // is not a reason to strand the queue: push the current
                // snapshot instead. Only a profile/generation change aborts.
                val current = localState.snapshot()
                if (current.token != snapshot.token) {
                    log.d {
                        "Skipping library push for superseded profile token " +
                            "scheduled=${snapshot.token} current=${current.token}"
                    }
                    return@withLock
                }
                if (!current.hasPendingPush) return@withLock
                val currentAuthState = AuthRepository.state.value
                if (currentAuthState !is AuthState.Authenticated ||
                    currentAuthState.isAnonymous ||
                    currentAuthState.userId != userIdAtSchedule
                ) {
                    return@withLock
                }
                try {
                    val itemsByKey = current.items.associateBy { item ->
                        libraryItemKey(item.id, item.type)
                    }
                    val upsertPairs = current.pendingUpsertKeys.mapNotNull { key ->
                        itemsByKey[libraryItemKey(key.contentId, key.contentType)]
                            ?.takeUnless { ServerItemRef.isServerId(it.id) }
                            ?.let { key to it }
                    }
                    // Server-item keys can never be pushed; ack-drop them.
                    // Missing-item upsert keys stay pending (not acked).
                    val unpushableUpsertKeys = current.pendingUpsertKeys.filter { key ->
                        itemsByKey[libraryItemKey(key.contentId, key.contentType)]
                            ?.let { ServerItemRef.isServerId(it.id) } == true
                    }
                    val deleteKeys = current.pendingDeleteKeys
                        .filterNot { ServerItemRef.isServerId(it.contentId) }
                    val unpushableDeleteKeys = current.pendingDeleteKeys
                        .filter { ServerItemRef.isServerId(it.contentId) }
                    syncAdapter.pushItems(profileId, upsertPairs.map { it.second })
                    syncAdapter.deleteItems(profileId, deleteKeys)
                    // Ack only what was actually pushed (plus unpushable
                    // server keys), never the whole pending set (sync C13).
                    localState.markPushCompleted(
                        snapshot = current,
                        pushedUpsertKeys = upsertPairs.map { it.first } + unpushableUpsertKeys,
                        pushedDeleteKeys = deleteKeys + unpushableDeleteKeys,
                    )?.let(::persist)
                    log.i {
                        "Library delta push completed profile=$profileId " +
                            "upserts=${upsertPairs.size} deletes=${deleteKeys.size}"
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    log.e(error) {
                        "Failed to push library delta profile=$profileId attempt=$attempt " +
                            "upserts=${current.pendingUpsertKeys.size} " +
                            "deletes=${current.pendingDeleteKeys.size}"
                    }
                    if (attempt < MAX_PUSH_RETRY_ATTEMPTS) {
                        retrySnapshot = localState.snapshot()
                    }
                }
            }
            // Bounded backoff retry: a failed push no longer strands until
            // the next mutation/pull/load flush.
            retrySnapshot?.let { pending ->
                pushToServer(
                    snapshot = pending,
                    delayMs = PUSH_RETRY_BASE_MS shl attempt,
                    attempt = attempt + 1,
                )
            }
        }
        pushJob.invokeOnCompletion { localState.clearPushJob(pushJob) }

        // Install against the freshest snapshot for this token so a flush
        // scheduled from a pre-pull snapshot still installs.
        val installSnapshot = localState.snapshot()
            .takeIf { it.token == snapshot.token } ?: snapshot
        val installResult = localState.installPushJob(installSnapshot, pushJob)
        if (!installResult.installed) {
            pushJob.cancel()
            return
        }
        installResult.detachedPushJob?.cancel()
        pushJob.start()
    }

    private fun publish() {
        val localSnapshot = localState.snapshot()
        localState.runIfCurrent(localSnapshot) {
            _localSnapshots.value = localSnapshot
        }
        val sourceMode = effectiveLibrarySourceMode()
        activeLibraryProvider(sourceMode)?.let { provider ->
            val providerSnapshot = provider.snapshot()
            val newUiState = LibraryUiState(
                sourceMode = sourceMode,
                items = providerSnapshot.items,
                sections = providerSnapshot.sections,
                isLoaded = providerSnapshot.hasLoaded,
                isLoading = providerSnapshot.isLoading,
                errorMessage = providerSnapshot.errorMessage,
            )
            localState.runIfTokenCurrent(localSnapshot.token) {
                _uiState.value = newUiState
            }
            return
        }

        val items = localSnapshot.items
            .sortedByDescending { it.savedAtEpochMs }
        val sections = localLibraryStatusSections(items)

        val newUiState = LibraryUiState(
            sourceMode = LibrarySourceMode.LOCAL,
            items = items,
            sections = sections,
            isLoaded = localSnapshot.hasLoaded,
            isLoading = localSnapshot.isLoading,
            errorMessage = null,
        )
        localState.runIfCurrent(localSnapshot) {
            _uiState.value = newUiState
        }
    }

    private fun persist(snapshot: LibraryLocalSnapshot) {
        // Off the caller thread, coalesced (see LibraryPersistCoalescer).
        // Token guard: a snapshot from a profile that is no longer loaded
        // (deleted/wiped/switched since the mutation) must not be written
        // back over the erasure; deletion/wipe additionally invalidate
        // anything already queued.
        if (!localState.isCurrent(snapshot.token)) return
        persistCoalescer.schedule(snapshot)
    }

    private fun refreshLibraryProviderAsync(provider: TrackingLibraryProvider) {
        syncScope.launch {
            refreshLibraryProvider(
                provider = provider,
                reason = "background refresh",
                intent = TrackingRefreshIntent.AUTOMATIC,
            )
            publish()
        }
    }

    private suspend fun refreshLibraryProvider(
        provider: TrackingLibraryProvider,
        reason: String,
        intent: TrackingRefreshIntent,
    ) {
        log.i {
            "Tracking library refresh request provider=${provider.providerId.storageId} " +
                "reason=$reason intent=$intent"
        }
        try {
            provider.refresh(intent)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            log.e(error) {
                "Failed to refresh ${provider.providerId.storageId} library during $reason"
            }
        }
    }

    private fun selectedLibrarySourceMode(): LibrarySourceMode {
        TrackingSettingsRepository.ensureLoaded()
        return TrackingSettingsRepository.uiState.value.librarySourceMode
    }

    private fun effectiveLibrarySourceMode(): LibrarySourceMode =
        resolveEffectiveLibrarySourceMode(
            requestedSource = selectedLibrarySourceMode(),
            isProviderAuthenticated = { providerId ->
                TrackingProviderRegistry.libraryProvider(providerId) != null &&
                    TrackingProviderRegistry.isAuthenticated(providerId)
            },
        )

    private fun activeLibraryProvider(
        sourceMode: LibrarySourceMode = effectiveLibrarySourceMode(),
    ): TrackingLibraryProvider? =
        sourceMode.providerId?.let(TrackingProviderRegistry::libraryProvider)
}

private val LibraryItem.isServerItem: Boolean
    get() = ServerItemRef.isServerId(id)

internal fun libraryTabsWithLocal(providerTabs: List<TrackingLibraryTab>): List<TrackingLibraryTab> =
    localLibraryStatusTabs() + providerTabs

internal fun libraryMembershipWithLocal(
    localStatus: TrackingListStatus?,
    providerMembership: Map<String, Boolean> = emptyMap(),
): Map<String, Boolean> =
    LinkedHashMap(localLibraryMembership(localStatus)).apply {
        putAll(providerMembership)
    }

internal fun libraryMembershipWithRemovedList(
    currentMembership: Map<String, Boolean>,
    listKey: String,
): Map<String, Boolean> =
    currentMembership.toMutableMap().apply {
        this[listKey] = false
    }

internal fun String.toLibraryDisplayTitle(): String {
    val normalized = trim()
    if (normalized.isBlank()) return localizedLibraryOtherTitle()

    return normalized
        .split('-', '_', ' ')
        .filter { it.isNotBlank() }
        .joinToString(" ") { token ->
            token.lowercase().replaceFirstChar { char -> char.uppercase() }
        }
        .ifBlank { localizedLibraryOtherTitle() }
}

private fun localizedLibraryOtherTitle(): String =
    localizedStringOrDefault(
        resource = Res.string.library_other,
        fallback = "Other",
    )

internal fun localizedStringOrDefault(resource: StringResource, fallback: String): String =
    runCatching { runBlocking { getString(resource) } }
        .getOrDefault(fallback)
