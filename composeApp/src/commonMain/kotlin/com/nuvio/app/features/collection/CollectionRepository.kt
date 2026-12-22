package com.nuvio.app.features.collection

import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.collections_import_error_collection_blank_id
import nuvio.composeapp.generated.resources.collections_import_error_collection_blank_title
import nuvio.composeapp.generated.resources.collections_import_error_collection_duplicate_id
import nuvio.composeapp.generated.resources.collections_import_error_empty_json
import nuvio.composeapp.generated.resources.collections_import_error_folder_blank_id
import nuvio.composeapp.generated.resources.collections_import_error_folder_blank_title
import nuvio.composeapp.generated.resources.collections_import_error_folder_duplicate_id
import nuvio.composeapp.generated.resources.collections_import_error_invalid_json
import nuvio.composeapp.generated.resources.collections_import_error_source_blank_fields
import nuvio.composeapp.generated.resources.collections_import_error_trakt_list_id
import org.jetbrains.compose.resources.getString
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** Identity of the local state a change/snapshot belongs to. */
internal data class CollectionStateStamp(
    val profileId: Int,
    val generation: Long,
    val sequence: Long,
)

internal data class CollectionSnapshot(
    val stamp: CollectionStateStamp,
    val json: String,
    val dirty: Boolean,
)

object CollectionRepository {
    private val log = Logger.withTag("CollectionRepository")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    // All mutable state below is guarded by this lock. Collections are
    // touched from the UI, Dispatchers.Default sync, and profile switch;
    // unsynchronized read-modify-write let a switch expose (and persist /
    // push) the previous profile's collections under the new profile.
    private val lock = Any()

    private val _collections = MutableStateFlow<List<Collection>>(emptyList())
    val collections: StateFlow<List<Collection>> = _collections.asStateFlow()
    private val _localChangeEvents = MutableSharedFlow<CollectionStateStamp>(extraBufferCapacity = 16)
    internal val localChangeEvents: SharedFlow<CollectionStateStamp> = _localChangeEvents.asSharedFlow()
    private var rawCollectionsJson: JsonElement = JsonArray(emptyList())

    private var hasLoaded = false
    private var loadFailed = false
    private var loadedProfileId: Int? = null

    // Bumped on every profile/account reset; snapshots and change events
    // carry it so sync can refuse work captured before the reset.
    private var generation = 0L

    // Bumped on every local mutation; a push only clears the dirty flag
    // when no newer edit landed while it was in flight.
    private var editSequence = 0L
    private var dirty = false

    fun initialize() {
        synchronized(lock) { initializeLocked() }
    }

    private fun initializeLocked() {
        val profileId = ProfileRepository.activeProfileId
        if (hasLoaded && loadedProfileId == profileId) return
        if (loadedProfileId != null && loadedProfileId != profileId) {
            // Profile flipped without onProfileChanged reaching us yet:
            // never serve the previous profile's state under the new id.
            resetLocked()
        }
        // Explicit profile id: storage must not resolve whichever
        // profile is active at read/write time (flip race). A payload
        // far beyond the import cap is corrupt/hostile; refuse to parse
        // it into memory (loadFailed keeps persist from overwriting it).
        val payload = runCatching { CollectionStorage.loadPayload(profileId) }
            .onFailure { e -> log.e(e) { "Failed to read collections from storage" } }
            .getOrNull()
        dirty = runCatching { CollectionStorage.loadDirtyFlag(profileId) }.getOrDefault(false)
        if (ProfileRepository.activeProfileId != profileId) {
            // Flipped while loading: reload for the now-active profile
            // instead of serving the previous profile's collections.
            resetLocked()
            initializeLocked()
            return
        }
        if (payload != null && payload.length > MAX_IMPORT_CHARS) {
            log.e { "Stored collections payload too large (${payload.length} chars); refusing to load" }
            hasLoaded = false
            loadFailed = true
            loadedProfileId = profileId
            return
        }
        if (payload.isNullOrBlank()) {
            _collections.value = emptyList()
            rawCollectionsJson = JsonArray(emptyList())
            hasLoaded = true
            loadFailed = false
            loadedProfileId = profileId
            return
        }

        runCatching {
            val parsed = json.parseToJsonElement(payload)
            val decoded = json.decodeFromJsonElement<List<Collection>>(parsed)
            val normalized = normalizeCollections(decoded, source = "local storage")
            rawCollectionsJson = parsed
            _collections.value = CollectionMobileSettingsRepository.applyToCollections(normalized)
            hasLoaded = true
            loadFailed = false
            loadedProfileId = profileId
            if (normalized.size != decoded.size) {
                persistLocked(sync = false, clearDirty = false)
            }
        }.onFailure { e ->
            // Do not mark loaded and do not let a later persist overwrite
            // a possibly-recoverable payload we could not parse.
            log.e(e) { "Failed to load collections from storage" }
            hasLoaded = false
            loadFailed = true
            loadedProfileId = profileId
        }
    }

    fun onProfileChanged() {
        synchronized(lock) { resetLocked() }
    }

    fun clearLocalState() {
        synchronized(lock) { resetLocked() }
        CollectionSyncService.cancelAccountWork()
    }

    private fun resetLocked() {
        generation++
        hasLoaded = false
        loadFailed = false
        loadedProfileId = null
        dirty = false
        _collections.value = emptyList()
        rawCollectionsJson = JsonArray(emptyList())
    }

    /**
     * Erase one profile's stored collections + GIF overrides.
     * Removal happens under [lock] so a concurrent persist cannot
     * recreate the payload after it was erased (a recreated profile
     * reusing this index would inherit the deleted collections), and
     * in-memory state for that profile is dropped even when no
     * surviving profile triggers a switch afterwards.
     */
    fun removeProfileData(profileId: Int) {
        synchronized(lock) {
            runCatching { CollectionStorage.removePayload(profileId) }
            runCatching { CollectionMobileSettingsStorage.removePayload(profileId) }
            if (loadedProfileId == profileId ||
                ProfileRepository.activeProfileId == profileId
            ) {
                resetLocked()
            }
        }
        CollectionMobileSettingsRepository.onProfileDataRemoved(profileId)
    }

    fun getCollection(id: String): Collection? {
        initialize()
        return _collections.value.find { it.id == id }
    }

    fun addCollection(collection: Collection) {
        synchronized(lock) {
            ensureLoadedLocked()
            if (loadFailed) return
            val decorated = CollectionMobileSettingsRepository.applyToCollection(collection)
            _collections.value = _collections.value.upsertCollectionById(decorated)
            persistLocked()
        }
    }

    fun updateCollection(collection: Collection) {
        synchronized(lock) {
            ensureLoadedLocked()
            if (loadFailed) return
            val decorated = CollectionMobileSettingsRepository.applyToCollection(collection)
            _collections.value = _collections.value.deduplicatedById().map {
                if (it.id == collection.id) decorated else it
            }
            persistLocked()
        }
    }

    fun removeCollection(collectionId: String) {
        synchronized(lock) {
            ensureLoadedLocked()
            if (loadFailed) return
            _collections.value = _collections.value.filter { it.id != collectionId }
            persistLocked()
            // Prune GIF overrides so they do not accumulate, sync
            // forever, or resurrect if the id is re-imported. Inside
            // the lock (prune never calls back): a profile switch in
            // between would otherwise prune the same id in the new
            // profile.
            CollectionMobileSettingsRepository.pruneCollection(collectionId)
        }
    }

    fun setCollections(collections: List<Collection>) {
        synchronized(lock) {
            ensureLoadedLocked()
            if (loadFailed) return
            val normalized = normalizeCollections(collections, source = "setCollections")
            val removedIds = _collections.value.map { it.id }.toSet() -
                normalized.map { it.id }.toSet()
            _collections.value = CollectionMobileSettingsRepository.applyToCollections(normalized)
            persistLocked()
            CollectionMobileSettingsRepository.pruneCollections(removedIds)
        }
    }

    fun moveUp(index: Int) {
        moveByIndex(index, index - 1)
    }

    fun moveDown(index: Int) {
        moveByIndex(index, index + 1)
    }

    fun moveByIndex(fromIndex: Int, toIndex: Int) {
        synchronized(lock) {
            ensureLoadedLocked()
            if (loadFailed) return
            val list = _collections.value.toMutableList()
            if (fromIndex == toIndex) return
            if (fromIndex !in list.indices || toIndex !in list.indices) return
            val item = list.removeAt(fromIndex)
            list.add(toIndex, item)
            _collections.value = list
            persistLocked()
        }
    }

    fun exportToJson(): String = snapshot().json

    /**
     * Atomic export with the identity it belongs to. Sync must push only
     * when the stamp still matches the active profile/generation.
     */
    internal fun snapshot(): CollectionSnapshot = synchronized(lock) {
        ensureLoadedLocked()
        if (loadFailed) {
            // Never let a corrupt local payload be pushed/exported as
            // an empty collection list over the remote blob.
            return@synchronized CollectionSnapshot(
                stamp = stampLocked(),
                json = JsonArray(emptyList()).toString(),
                dirty = false,
            )
        }
        CollectionSnapshot(
            stamp = stampLocked(),
            json = mergedCollectionsJsonLocked().toString(),
            dirty = dirty,
        )
    }

    internal fun currentStamp(): CollectionStateStamp = synchronized(lock) {
        ensureLoadedLocked()
        stampLocked()
    }

    internal fun isDirty(): Boolean = synchronized(lock) {
        ensureLoadedLocked()
        dirty
    }

    /**
     * Clear the persisted dirty flag after a confirmed push, but only if
     * no newer local edit (or profile reset) happened since the snapshot
     * that was pushed.
     */
    internal fun markPushed(stamp: CollectionStateStamp) {
        synchronized(lock) {
            if (stamp.profileId != ProfileRepository.activeProfileId) return
            if (stamp.generation != generation || stamp.sequence != editSequence) return
            dirty = false
            runCatching { CollectionStorage.saveDirtyFlag(false, stamp.profileId) }
        }
    }

    private fun stampLocked(): CollectionStateStamp = CollectionStateStamp(
        profileId = loadedProfileId ?: ProfileRepository.activeProfileId,
        generation = generation,
        sequence = editSequence,
    )

    fun importFromJson(jsonString: String): Result<List<Collection>> {
        // Captured up front: an import started in profile A must not
        // land in profile B if the user switches while it parses.
        val importProfileId = ProfileRepository.activeProfileId
        return runCatching {
            if (jsonString.length > MAX_IMPORT_CHARS) {
                throw IllegalArgumentException(
                    runBlocking {
                        getString(
                            Res.string.collections_import_error_invalid_json,
                            "payload too large (${jsonString.length} chars, max $MAX_IMPORT_CHARS)",
                        )
                    },
                )
            }
            // Parse once: validate, decode, and keep the raw tree from the
            // same parse instead of re-parsing the payload three times.
            val parsed = json.parseToJsonElement(jsonString)
            val decoded = json.decodeFromJsonElement<List<Collection>>(parsed)
            validateImportModel(decoded)?.let { error ->
                throw IllegalArgumentException(error.localizedMessage())
            }
            val imported = decoded.deduplicatedById()
            synchronized(lock) {
                check(ProfileRepository.activeProfileId == importProfileId) {
                    "Profile changed during import; import aborted"
                }
                ensureLoadedLocked()
                val removedIds = _collections.value.map { it.id }.toSet() -
                    imported.map { it.id }.toSet()
                rawCollectionsJson = parsed
                // Imported state is authoritative even if initialize() has
                // not run yet; otherwise it would re-read storage and
                // revert this. It also supersedes a failed load.
                hasLoaded = true
                loadFailed = false
                loadedProfileId = importProfileId
                _collections.value = CollectionMobileSettingsRepository.applyToCollections(imported)
                if (!persistLocked()) {
                    throw IllegalStateException("Failed to persist imported collections")
                }
                CollectionMobileSettingsRepository.pruneCollections(removedIds)
            }
            imported
        }
    }

    fun validateJson(jsonString: String): ValidationResult {
        if (jsonString.isBlank()) {
            return ValidationResult(
                valid = false,
                error = runBlocking { getString(Res.string.collections_import_error_empty_json) },
            )
        }
        if (jsonString.length > MAX_IMPORT_CHARS) {
            return ValidationResult(
                valid = false,
                error = runBlocking {
                    getString(
                        Res.string.collections_import_error_invalid_json,
                        "payload too large (${jsonString.length} chars, max $MAX_IMPORT_CHARS)",
                    )
                },
            )
        }
        return try {
            val collections = json.decodeFromString<List<Collection>>(jsonString)
            validateImportModel(collections)?.let { error ->
                return ValidationResult(valid = false, error = error.localizedMessage())
            }
            ValidationResult(
                valid = true,
                collectionCount = collections.size,
                folderCount = collections.sumOf { it.folders.size },
            )
        } catch (e: Exception) {
            ValidationResult(
                valid = false,
                error = runBlocking {
                    getString(Res.string.collections_import_error_invalid_json, e.message.orEmpty())
                },
            )
        }
    }

    @OptIn(ExperimentalUuidApi::class)
    fun generateId(): String = Uuid.random().toString()

    fun getAvailableCatalogs(): List<AvailableCatalog> {
        val addons = AddonRepository.uiState.value.addons.enabledAddons()
        return addons.mapNotNull { addon ->
            val manifest = addon.manifest ?: return@mapNotNull null
            addon to manifest
        }.flatMap { (addon, manifest) ->
            manifest.catalogs
                .filter { catalog -> catalog.extra.none { it.isRequired && it.name != "genre" } }
                .map { catalog ->
                    val genreExtra = catalog.extra.firstOrNull { it.name == "genre" }
                    AvailableCatalog(
                        addonId = manifest.id,
                        addonName = addon.displayTitle,
                        type = catalog.type,
                        catalogId = catalog.id,
                        catalogName = catalog.name,
                        genreOptions = genreExtra?.options.orEmpty(),
                        genreRequired = genreExtra?.isRequired == true,
                    )
                }
        }
    }

    /**
     * Apply a remote payload only if it still belongs to the active
     * profile/generation captured when the pull started, and only when
     * there are no unsynced local edits it would destroy. Returns false
     * when refused; the caller should push local state instead.
     */
    internal fun applyFromRemote(
        collections: List<Collection>,
        rawJson: JsonElement,
        expectedStamp: CollectionStateStamp,
    ): Boolean = synchronized(lock) {
        if (expectedStamp.profileId != ProfileRepository.activeProfileId) return@synchronized false
        if (expectedStamp.generation != generation) return@synchronized false
        ensureLoadedLocked()
        if (dirty) return@synchronized false
        // Same as import: remote state must not be reverted by a later
        // first initialize() re-reading (possibly stale) storage.
        val removedIds = _collections.value.map { it.id }.toSet() -
            collections.map { it.id }.toSet()
        hasLoaded = true
        loadFailed = false
        loadedProfileId = expectedStamp.profileId
        rawCollectionsJson = rawJson
        val sanitized = sanitizeRemoteCollections(collections)
        _collections.value = CollectionMobileSettingsRepository.applyToCollections(sanitized)
        // Report persist failure instead of claiming the remote state
        // is stored when it is memory-only and reverts on restart.
        val persisted = persistLocked(sync = false)
        if (persisted) {
            CollectionMobileSettingsRepository.pruneCollections(removedIds)
        }
        persisted
    }

    internal fun onMobileSettingsChanged() {
        synchronized(lock) {
            if (!hasLoaded) return
            _collections.value = CollectionMobileSettingsRepository.applyToCollections(
                _collections.value.deduplicatedById(),
            )
        }
    }

    private fun normalizeCollections(collections: List<Collection>, source: String): List<Collection> {
        val normalized = collections.deduplicatedById()
        if (normalized.size != collections.size) {
            log.w {
                "Dropped ${collections.size - normalized.size} duplicate collection IDs from $source"
            }
        }
        return normalized
    }

    private fun ensureLoadedLocked() {
        if (!hasLoaded || loadedProfileId != ProfileRepository.activeProfileId) {
            initializeLocked()
        }
    }

    /** Returns true when the payload was written. Caller holds [lock]. */
    private fun persistLocked(sync: Boolean = true, clearDirty: Boolean = !sync): Boolean {
        if (loadFailed) {
            log.e { "Refusing to persist over collections that failed to load" }
            return false
        }
        val profileId = ProfileRepository.activeProfileId
        if (loadedProfileId != null && loadedProfileId != profileId) {
            log.e { "Refusing to persist profile $loadedProfileId collections under profile $profileId" }
            return false
        }
        loadedProfileId = profileId
        return runCatching {
            val payload = mergedCollectionsJsonLocked().toString()
            if (sync) {
                editSequence++
                dirty = true
                // Dirty flag first, under the captured profile: a crash
                // (or a throw) between payload and flag used to leave a
                // persisted edit marked clean, and the next pull then
                // overwrote it. Dirty-with-old-payload only re-pushes.
                CollectionStorage.saveDirtyFlag(true, profileId)
                CollectionStorage.savePayload(payload, profileId)
                _localChangeEvents.tryEmit(stampLocked())
            } else {
                CollectionStorage.savePayload(payload, profileId)
                if (clearDirty) {
                    dirty = false
                    CollectionStorage.saveDirtyFlag(false, profileId)
                }
            }
            true
        }.onFailure { e ->
            log.e(e) { "Failed to persist collections" }
        }.getOrDefault(false)
    }

    private fun mergedCollectionsJsonLocked(): JsonArray =
        CollectionJsonPreserver.merge(json, rawCollectionsJson, _collections.value).also {
            rawCollectionsJson = it
        }

    private const val MAX_IMPORT_CHARS = 4_000_000
}

/**
 * Remote payloads get no import validation on the writing client, so
 * drop structurally broken entries (blank/duplicate ids, blank titles)
 * instead of persisting them into duplicate-key crashes downstream.
 */
internal fun sanitizeRemoteCollections(collections: List<Collection>): List<Collection> =
    collections
        .filter {
            it.id.isNotBlank() && it.title.isNotBlank() &&
                it.id.length <= MAX_COLLECTION_STRING_CHARS &&
                it.title.length <= MAX_COLLECTION_STRING_CHARS
        }
        .deduplicatedById()
        .take(MAX_COLLECTIONS)
        .map { collection ->
            val seenFolderIds = mutableSetOf<String>()
            collection.copy(
                backdropImageUrl = collection.backdropImageUrl
                    ?.takeIf { it.length <= MAX_COLLECTION_URL_CHARS },
                folders = collection.folders
                    .filter {
                        it.id.isNotBlank() && it.title.isNotBlank() &&
                            it.id.length <= MAX_COLLECTION_STRING_CHARS &&
                            it.title.length <= MAX_COLLECTION_STRING_CHARS &&
                            seenFolderIds.add(it.id)
                    }
                    .take(MAX_FOLDERS_PER_COLLECTION)
                    .map { folder ->
                        folder.copy(
                            coverImageUrl = folder.coverImageUrl
                                ?.takeIf { it.length <= MAX_COLLECTION_URL_CHARS },
                            focusGifUrl = folder.focusGifUrl
                                ?.takeIf { it.length <= MAX_COLLECTION_URL_CHARS },
                            coverEmoji = folder.coverEmoji?.take(64),
                            // An unbounded source list from another
                            // client must not reach folder/hero fan-out.
                            sources = folder.resolvedSources
                                .filter { it.isStructurallyValidSource() }
                                .take(MAX_SOURCES_PER_FOLDER),
                            catalogSources = emptyList(),
                        )
                    },
            )
        }

/** Structural validity shared by remote sanitize and import checks. */
internal fun CollectionSource.isStructurallyValidSource(): Boolean = when {
    isTmdb -> {
        val type = tmdbSourceType?.trim()?.uppercase()
        type != null &&
            TmdbCollectionSourceType.entries.any { it.name == type } &&
            (type == TmdbCollectionSourceType.DISCOVER.name ||
                (tmdbId != null && tmdbId > 0))
    }
    isTrakt -> !hasInvalidTraktListId()
    // Unknown providers fall through to addon handling downstream;
    // only accept them when they actually carry addon fields, and
    // only for the known addon provider spellings.
    provider.isBlank() || provider.equals("addon", ignoreCase = true) ->
        addonCatalogSource() != null
    else -> false
}

internal const val MAX_COLLECTIONS = 200
internal const val MAX_FOLDERS_PER_COLLECTION = 200
internal const val MAX_SOURCES_PER_FOLDER = 100
internal const val MAX_COLLECTION_STRING_CHARS = 2_048
internal const val MAX_COLLECTION_URL_CHARS = 8_192

internal fun List<Collection>.deduplicatedById(): List<Collection> {
    if (size < 2) return this

    val collectionsById = linkedMapOf<String, Collection>()
    forEach { collection ->
        collectionsById[collection.id] = collection
    }
    return if (collectionsById.size == size) this else collectionsById.values.toList()
}

internal fun List<Collection>.upsertCollectionById(collection: Collection): List<Collection> {
    val normalized = deduplicatedById()
    val existingIndex = normalized.indexOfFirst { existing -> existing.id == collection.id }
    if (existingIndex == -1) return normalized + collection

    return normalized.toMutableList().apply {
        this[existingIndex] = collection
    }
}

internal sealed interface CollectionImportModelError {
    data class BlankCollectionId(val collectionIndex: Int) : CollectionImportModelError
    data class DuplicateCollectionId(val collectionId: String) : CollectionImportModelError
    data class BlankCollectionTitle(val collectionId: String) : CollectionImportModelError
    data class BlankFolderId(val folderIndex: Int, val collectionTitle: String) : CollectionImportModelError
    data class DuplicateFolderId(val folderId: String, val collectionTitle: String) : CollectionImportModelError
    data class BlankFolderTitle(val folderId: String, val collectionTitle: String) : CollectionImportModelError
    data class InvalidTraktListId(val sourceIndex: Int, val folderTitle: String) : CollectionImportModelError
    data class BlankSourceFields(val sourceIndex: Int, val folderTitle: String) : CollectionImportModelError
    data class TooLarge(val detail: String) : CollectionImportModelError
}

internal fun validateImportModel(collections: List<Collection>): CollectionImportModelError? {
    if (collections.size > MAX_COLLECTIONS) {
        return CollectionImportModelError.TooLarge(
            "${collections.size} collections (max $MAX_COLLECTIONS)",
        )
    }
    val collectionIds = mutableSetOf<String>()
    collections.forEachIndexed { ci, c ->
        if (c.id.isBlank()) {
            return CollectionImportModelError.BlankCollectionId(ci + 1)
        }
        if (!collectionIds.add(c.id)) {
            return CollectionImportModelError.DuplicateCollectionId(c.id)
        }
        if (c.title.isBlank()) {
            return CollectionImportModelError.BlankCollectionTitle(c.id)
        }
        if (c.id.length > MAX_COLLECTION_STRING_CHARS ||
            c.title.length > MAX_COLLECTION_STRING_CHARS ||
            (c.backdropImageUrl?.length ?: 0) > MAX_COLLECTION_URL_CHARS
        ) {
            return CollectionImportModelError.TooLarge("collection '${c.title.take(40)}' field too long")
        }
        if (c.folders.size > MAX_FOLDERS_PER_COLLECTION) {
            return CollectionImportModelError.TooLarge(
                "${c.folders.size} folders in '${c.title.take(40)}' (max $MAX_FOLDERS_PER_COLLECTION)",
            )
        }

        val folderIds = mutableSetOf<String>()
        c.folders.forEachIndexed { fi, f ->
            if (f.id.isBlank()) {
                return CollectionImportModelError.BlankFolderId(fi + 1, c.title)
            }
            if (!folderIds.add(f.id)) {
                return CollectionImportModelError.DuplicateFolderId(f.id, c.title)
            }
            if (f.title.isBlank()) {
                return CollectionImportModelError.BlankFolderTitle(f.id, c.title)
            }
            if (f.id.length > MAX_COLLECTION_STRING_CHARS ||
                f.title.length > MAX_COLLECTION_STRING_CHARS ||
                (f.coverEmoji?.length ?: 0) > 64 ||
                listOf(f.coverImageUrl, f.focusGifUrl, f.heroBackdropUrl, f.heroVideoUrl, f.titleLogoUrl)
                    .any { (it?.length ?: 0) > MAX_COLLECTION_URL_CHARS }
            ) {
                return CollectionImportModelError.TooLarge("folder '${f.title.take(40)}' field too long")
            }
            if (f.resolvedSources.size > MAX_SOURCES_PER_FOLDER) {
                return CollectionImportModelError.TooLarge(
                    "${f.resolvedSources.size} sources in '${f.title.take(40)}' (max $MAX_SOURCES_PER_FOLDER)",
                )
            }
            f.resolvedSources.forEachIndexed { si, s ->
                if (s.hasInvalidTraktListId()) {
                    return CollectionImportModelError.InvalidTraktListId(si + 1, f.title)
                }

                if (!s.isStructurallyValidSource()) {
                    return CollectionImportModelError.BlankSourceFields(si + 1, f.title)
                }
            }
        }
    }
    return null
}

private fun CollectionImportModelError.localizedMessage(): String =
    runBlocking {
        when (this@localizedMessage) {
            is CollectionImportModelError.BlankCollectionId ->
                getString(Res.string.collections_import_error_collection_blank_id, collectionIndex)
            is CollectionImportModelError.DuplicateCollectionId ->
                getString(Res.string.collections_import_error_collection_duplicate_id, collectionId)
            is CollectionImportModelError.BlankCollectionTitle ->
                getString(Res.string.collections_import_error_collection_blank_title, collectionId)
            is CollectionImportModelError.BlankFolderId ->
                getString(Res.string.collections_import_error_folder_blank_id, folderIndex, collectionTitle)
            is CollectionImportModelError.DuplicateFolderId ->
                getString(Res.string.collections_import_error_folder_duplicate_id, folderId, collectionTitle)
            is CollectionImportModelError.BlankFolderTitle ->
                getString(Res.string.collections_import_error_folder_blank_title, folderId, collectionTitle)
            is CollectionImportModelError.InvalidTraktListId ->
                getString(Res.string.collections_import_error_trakt_list_id, sourceIndex, folderTitle)
            is CollectionImportModelError.BlankSourceFields ->
                getString(Res.string.collections_import_error_source_blank_fields, sourceIndex, folderTitle)
            is CollectionImportModelError.TooLarge ->
                getString(Res.string.collections_import_error_invalid_json, detail)
        }
    }
