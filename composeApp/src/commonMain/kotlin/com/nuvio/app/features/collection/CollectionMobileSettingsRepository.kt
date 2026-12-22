package com.nuvio.app.features.collection

import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class CollectionMobileSettingsUiState(
    val folderGifOverrides: Map<String, Boolean> = emptyMap(),
)

object CollectionMobileSettingsRepository {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    // Guards all state below. This repository is touched from the UI,
    // profile switch, and (via CollectionRepository) sync threads; the
    // previous unsynchronized read-modify-write could persist one
    // profile's GIF overrides under the next profile after a switch.
    // Lock order: CollectionRepository.lock -> this lock. The callback
    // into CollectionRepository therefore always runs after releasing it.
    private val lock = Any()

    private val _uiState = MutableStateFlow(CollectionMobileSettingsUiState())
    val uiState: StateFlow<CollectionMobileSettingsUiState> = _uiState.asStateFlow()

    private var hasLoaded = false
    private var loadedProfileId: Int? = null

    fun ensureLoaded() {
        synchronized(lock) { ensureLoadedLocked() }
    }

    private fun ensureLoadedLocked() {
        if (hasLoaded && loadedProfileId == ProfileRepository.activeProfileId) return
        loadFromDiskLocked()
    }

    fun onProfileChanged() {
        synchronized(lock) { loadFromDiskLocked() }
        CollectionRepository.onMobileSettingsChanged()
    }

    fun clearLocalState() {
        synchronized(lock) {
            hasLoaded = false
            loadedProfileId = null
            _uiState.value = CollectionMobileSettingsUiState()
        }
    }

    /**
     * A profile was deleted: if its overrides are the ones in memory
     * (including the no-surviving-profile case where no selectProfile
     * follows), drop them so a later persist cannot resurrect them
     * under a recreated profile reusing the same index.
     */
    fun onProfileDataRemoved(profileId: Int) {
        synchronized(lock) {
            if (loadedProfileId == profileId || ProfileRepository.activeProfileId == profileId) {
                hasLoaded = false
                loadedProfileId = null
                _uiState.value = CollectionMobileSettingsUiState()
            }
        }
    }

    fun isFolderGifEnabled(collectionId: String, folderId: String): Boolean {
        synchronized(lock) {
            ensureLoadedLocked()
            return _uiState.value.folderGifOverrides[folderKey(collectionId, folderId)] ?: true
        }
    }

    fun applyToCollections(collections: List<Collection>): List<Collection> {
        val overrides = synchronized(lock) {
            ensureLoadedLocked()
            _uiState.value.folderGifOverrides
        }
        if (overrides.isEmpty()) {
            // Still normalize a stale false left by a removed override,
            // but avoid copying every folder on the common path.
            return if (collections.all { c -> c.folders.all { it.mobileFocusGifEnabled } }) {
                collections
            } else {
                collections.map { applyOverrides(it, overrides) }
            }
        }
        var changed = false
        val mapped = collections.map { collection ->
            applyOverrides(collection, overrides).also { if (it !== collection) changed = true }
        }
        // Identity-preserving: unchanged input returns the same list, so
        // StateFlow collectors do not recompose shelves for a no-op.
        return if (changed) mapped else collections
    }

    fun applyToCollection(collection: Collection): Collection {
        val overrides = synchronized(lock) {
            ensureLoadedLocked()
            _uiState.value.folderGifOverrides
        }
        return applyOverrides(collection, overrides)
    }

    private fun applyOverrides(
        collection: Collection,
        overrides: Map<String, Boolean>,
    ): Collection {
        var changed = false
        val folders = collection.folders.map { folder ->
            val enabled = overrides[folderKey(collection.id, folder.id)] ?: true
            if (folder.mobileFocusGifEnabled == enabled) {
                folder
            } else {
                changed = true
                folder.copy(mobileFocusGifEnabled = enabled)
            }
        }
        return if (changed) collection.copy(folders = folders) else collection
    }

    /** Drop a deleted/imported-away collection's GIF overrides. */
    fun pruneCollection(collectionId: String) = pruneCollections(listOf(collectionId))

    /** Batch form: one persist for import/remote-replace removals. */
    fun pruneCollections(collectionIds: kotlin.collections.Collection<String>) {
        if (collectionIds.isEmpty()) return
        synchronized(lock) {
            ensureLoadedLocked()
            val prefixes = collectionIds.map { "${it.trim()}$FolderKeySeparator" }
            val next = _uiState.value.folderGifOverrides
                .filterKeys { key -> prefixes.none { key.startsWith(it) } }
            if (next.size == _uiState.value.folderGifOverrides.size) return
            _uiState.value = CollectionMobileSettingsUiState(folderGifOverrides = next)
            persistLocked()
        }
    }

    fun replaceCollectionFolderGifSettings(collectionId: String, folders: List<CollectionFolder>) {
        synchronized(lock) {
            ensureLoadedLocked()
            val collectionPrefix = "${collectionId.trim()}$FolderKeySeparator"
            val next = _uiState.value.folderGifOverrides
                .filterKeys { key -> !key.startsWith(collectionPrefix) }
                .toMutableMap()
            folders.forEach { folder ->
                if (!isValidOverrideId(collectionId) || !isValidOverrideId(folder.id)) return@forEach
                val key = folderKey(collectionId, folder.id)
                if (folder.mobileFocusGifEnabled) {
                    next.remove(key)
                } else {
                    next[key] = false
                }
            }
            _uiState.value = CollectionMobileSettingsUiState(folderGifOverrides = next)
            persistLocked()
        }
        CollectionRepository.onMobileSettingsChanged()
    }

    private fun loadFromDiskLocked() {
        val profileId = ProfileRepository.activeProfileId
        // Bound decode memory before parsing: the entry cap below only
        // applies after the whole payload is already in memory.
        val payload = CollectionMobileSettingsStorage.loadPayload(profileId)
            ?.takeIf { it.length <= MAX_OVERRIDE_PAYLOAD_CHARS }
            .orEmpty()
            .trim()
        if (ProfileRepository.activeProfileId != profileId) {
            // Flipped mid-load: never serve the old profile's overrides
            // as the new profile's. Reload for whoever is active now.
            loadFromDiskLocked()
            return
        }
        hasLoaded = true
        loadedProfileId = profileId
        if (payload.isEmpty()) {
            _uiState.value = CollectionMobileSettingsUiState()
            return
        }

        val stored = runCatching {
            json.decodeFromString<StoredCollectionMobileSettingsPayload>(payload)
        }.getOrNull()

        _uiState.value = CollectionMobileSettingsUiState(
            folderGifOverrides = stored
                ?.folderGifOverrides
                .orEmpty()
                .asSequence()
                .mapNotNull { item ->
                    if (!isValidOverrideId(item.collectionId) || !isValidOverrideId(item.folderId)) {
                        null
                    } else {
                        folderKey(item.collectionId, item.folderId) to item.enabled
                    }
                }
                // Uncapped synced/imported payloads must not grow this
                // map (and every re-encode of it) without bound.
                .take(MAX_FOLDER_GIF_OVERRIDES)
                .toMap(),
        )
    }

    private fun persistLocked() {
        // Write under the profile these overrides were loaded for, not
        // whichever profile happens to be active at write time.
        val profileId = loadedProfileId ?: ProfileRepository.activeProfileId
        if (_uiState.value.folderGifOverrides.isEmpty()) {
            CollectionMobileSettingsStorage.savePayload("", profileId)
            return
        }
        val payload = StoredCollectionMobileSettingsPayload(
            folderGifOverrides = _uiState.value.folderGifOverrides
                .mapNotNull { (key, enabled) ->
                    val parts = key.split(FolderKeySeparator, limit = 2)
                    val collectionId = parts.getOrNull(0).orEmpty()
                    val folderId = parts.getOrNull(1).orEmpty()
                    if (collectionId.isBlank() || folderId.isBlank()) {
                        null
                    } else {
                        StoredFolderGifOverride(
                            collectionId = collectionId,
                            folderId = folderId,
                            enabled = enabled,
                        )
                    }
                }
                .sortedWith(compareBy<StoredFolderGifOverride> { it.collectionId }.thenBy { it.folderId }),
        )
        CollectionMobileSettingsStorage.savePayload(json.encodeToString(payload), profileId)
    }

    private fun folderKey(collectionId: String, folderId: String): String =
        "${collectionId.trim()}$FolderKeySeparator${folderId.trim()}"

    // Ids containing the separator (or only differing by whitespace)
    // would collide / break the persist round-trip; refuse to store
    // overrides for them instead of corrupting neighbouring entries.
    private fun isValidOverrideId(id: String): Boolean =
        id.isNotBlank() &&
            id.length <= MAX_COLLECTION_STRING_CHARS &&
            !id.contains(FolderKeySeparator) &&
            id.none { it.isISOControl() }
}

private const val FolderKeySeparator = "\u001F"
private const val MAX_FOLDER_GIF_OVERRIDES = 10_000
private const val MAX_OVERRIDE_PAYLOAD_CHARS = 4_000_000

@Serializable
private data class StoredCollectionMobileSettingsPayload(
    @SerialName("folder_gif_overrides") val folderGifOverrides: List<StoredFolderGifOverride> = emptyList(),
)

@Serializable
private data class StoredFolderGifOverride(
    @SerialName("collection_id") val collectionId: String,
    @SerialName("folder_id") val folderId: String,
    val enabled: Boolean = true,
)
