package com.nuvio.app.features.settings

import com.nuvio.app.features.collection.CollectionRepository
import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.library.LibraryRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Credential-free local backup subset for anonymous (no-account) users
 * (backup-final2 C1), who otherwise lose everything on reinstall
 * because account sync is their only restore path and they have none.
 *
 * Included, all merge-on-restore and never credential-bearing:
 * - the full settings file payload ([SettingsConfigTransfer.export],
 *   already recursively credential-scrubbed);
 * - library items reduced to identity fields (id/type/name/release
 *   info/genres/external ids) — poster/banner/logo/addon/tracking URLs
 *   are dropped, they are re-derivable and URL fields are a credential
 *   vector;
 * - collections JSON, recursively scrubbed of credential keys and of
 *   URL values that look credentialed. Restored only into an empty
 *   local collection set, because [CollectionRepository.importFromJson]
 *   replaces rather than merges and must never wipe local collections.
 *
 * Deliberately NOT included (exact blockers, not oversights):
 * - addons / plugin repositories / Live TV sources / WebDAV / media
 *   servers / tracker sign-ins: manifest and playlist URLs can embed
 *   config tokens and credentials; Joshua's rule is credentials are
 *   NEVER exported, with no opt-in exception in this port.
 * - watch progress / watched history: no bulk merge/import API exists
 *   on WatchProgressRepository/WatchedRepository (per-item writes that
 *   also drive sync/status automation); a safe bulk restore needs that
 *   API first. Library status fields are likewise not restored.
 * - UI wiring: the backup section UI and its strings are owned by the
 *   settings-UI worker; this core is ready for a button + confirm
 *   dialog there. Until wired, it is reachable only from code/tests.
 */
internal object AnonymousLocalBackup {
    private const val FORMAT = "nuvio_anonymous_local_backup"
    private const val VERSION = 1
    private const val MAX_LIBRARY_ITEMS = 2_000
    private const val MAX_BACKUP_CHARS = 8_000_000

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    internal data class ParsedBackup(
        val settings: JsonObject,
        val libraryItems: List<LibraryItem>,
        val collectionsJson: String?,
    )

    internal data class RestoreResult(
        val libraryAdded: Int,
        val librarySkippedExisting: Int,
        val collectionsRestored: Boolean,
        val collectionsSkippedNonEmptyLocal: Boolean,
    )

    fun export(): String {
        // Settings export is gated during import inside the transfer
        // object; that check propagates to this backup too.
        val settingsRoot = json.parseToJsonElement(SettingsConfigTransfer.export()) as JsonObject
        LibraryRepository.ensureLoaded()
        CollectionRepository.initialize()
        val items = LibraryRepository.uiState.value.items
            .sortedBy { it.id }
            .take(MAX_LIBRARY_ITEMS)
        val root = buildJsonObject {
            put("format", FORMAT)
            put("version", VERSION)
            put(
                "_note",
                "Anonymous local backup. Never contains credentials, addon or " +
                    "Live TV sources, watch progress or watched history. " +
                    "Restore merges library items and settings; collections " +
                    "restore only when none exist locally.",
            )
            put("settings_config", settingsRoot)
            put("library", encodeLibraryItems(items))
            put("collections", scrubCollections(CollectionRepository.exportToJson()))
        }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    /** Validate everything before anything is applied; null = reject. */
    internal fun parse(content: String): ParsedBackup? {
        if (content.length > MAX_BACKUP_CHARS) return null
        val root = runCatching {
            json.parseToJsonElement(content.removePrefix("\uFEFF").trim()) as? JsonObject
        }.getOrNull() ?: return null
        if ((root["format"] as? JsonPrimitive)?.contentOrNull != FORMAT) return null
        val version = (root["version"] as? JsonPrimitive)?.intOrNull ?: 0
        if (version > VERSION) return null
        val settingsConfig = root["settings_config"] as? JsonObject ?: return null
        // Re-run the settings gate (format/version/credential scrub) on
        // the embedded payload instead of trusting this file's shape.
        val settings = SettingsConfigTransfer.parse(
            json.encodeToString(JsonObject.serializer(), settingsConfig),
        )?.settings ?: return null
        val library = decodeLibraryItems(root["library"] as? JsonArray ?: return null)
            ?: return null
        val collections = root["collections"]
        val collectionsJson = when {
            collections == null -> null
            // Scrub again on restore: a hand-crafted backup must not
            // smuggle credential keys/URLs in through collections.
            collections is JsonArray -> json.encodeToString(
                JsonElement.serializer(),
                dropCredentialedUrls(collections),
            )
            else -> return null
        }
        // Collections import validates its own model; check now so a
        // bad collections payload rejects the whole file up front
        // rather than failing after settings/library were applied.
        if (collectionsJson != null && collectionsJson.trim() != "[]" &&
            !CollectionRepository.validateJson(collectionsJson).valid
        ) {
            return null
        }
        return ParsedBackup(settings, library, collectionsJson)
    }

    /**
     * Merge-restore a [parse]d backup. Settings go through the normal
     * import path (snapshot/undo, validate-before-apply, partial
     * reporting); library items already present are skipped; local
     * collections are never replaced.
     */
    fun restore(backup: ParsedBackup): RestoreResult {
        LibraryRepository.ensureLoaded()
        CollectionRepository.initialize()
        var added = 0
        var skipped = 0
        backup.libraryItems.forEach { item ->
            if (LibraryRepository.savedItem(item.id) != null) {
                skipped++
            } else {
                LibraryRepository.save(item)
                added++
            }
        }
        var collectionsRestored = false
        var collectionsSkipped = false
        val collectionsJson = backup.collectionsJson
        if (collectionsJson != null) {
            if (CollectionRepository.collections.value.isEmpty()) {
                collectionsRestored =
                    CollectionRepository.importFromJson(collectionsJson).isSuccess
            } else {
                collectionsSkipped = true
            }
        }
        SettingsConfigTransfer.startImport(backup.settings)
        return RestoreResult(added, skipped, collectionsRestored, collectionsSkipped)
    }

    internal fun encodeLibraryItems(items: List<LibraryItem>): JsonArray = buildJsonArray {
        items.forEach { item ->
            add(
                buildJsonObject {
                    put("id", item.id)
                    put("type", item.type)
                    put("name", item.name)
                    item.releaseInfo?.let { put("release_info", it) }
                    item.imdbRating?.let { put("imdb_rating", it) }
                    put(
                        "genres",
                        buildJsonArray { item.genres.forEach { add(JsonPrimitive(it)) } },
                    )
                    item.imdbId?.let { put("imdb_id", it) }
                    item.tmdbId?.let { put("tmdb_id", it) }
                    item.mediaCategory?.let { put("media_category", it) }
                    put("saved_at_epoch_ms", item.savedAtEpochMs)
                    // poster/banner/logo/addonBaseUrl/tracking* URLs and
                    // list ranks deliberately omitted (see class doc).
                },
            )
        }
    }

    internal fun decodeLibraryItems(array: JsonArray): List<LibraryItem>? {
        if (array.size > MAX_LIBRARY_ITEMS) return null
        val out = mutableListOf<LibraryItem>()
        for (element in array) {
            val obj = element as? JsonObject ?: return null
            fun string(key: String): String? =
                (obj[key] as? JsonPrimitive)?.contentOrNull
            val id = string("id")?.takeIf {
                it.isNotBlank() && it.length <= 200 && "://" !in it
            } ?: return null
            val type = string("type")?.takeIf { it.isNotBlank() && it.length <= 32 }
                ?: return null
            val name = string("name")?.take(300) ?: return null
            out += LibraryItem(
                id = id,
                type = type,
                name = name,
                releaseInfo = string("release_info")?.take(64),
                imdbRating = string("imdb_rating")?.take(16),
                genres = (obj["genres"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.take(64) }
                    ?.take(20)
                    .orEmpty(),
                imdbId = string("imdb_id")?.takeIf { Regex("tt[0-9]+").matches(it) },
                tmdbId = (obj["tmdb_id"] as? JsonPrimitive)?.intOrNull
                    ?.takeIf { it > 0 },
                mediaCategory = string("media_category")?.take(32),
                savedAtEpochMs = (obj["saved_at_epoch_ms"] as? JsonPrimitive)
                    ?.longOrNull?.takeIf { it > 0 } ?: 1L,
            )
        }
        return out.distinctBy { it.type to it.id }
    }

    private fun scrubCollections(collectionsJson: String): JsonElement {
        val parsed = runCatching { json.parseToJsonElement(collectionsJson) }
            .getOrNull() ?: return JsonArray(emptyList())
        return dropCredentialedUrls(parsed)
    }

    private fun dropCredentialedUrls(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(
            element.entries
                .filterNot { (key, value) ->
                    val lowerKey = key.lowercase()
                    val text = (value as? JsonPrimitive)?.contentOrNull
                    lowerKey in setOf("password", "token", "secret", "api_key", "apikey") ||
                        lowerKey.endsWith("_token") || lowerKey.endsWith("_password") ||
                        lowerKey.endsWith("_secret") || lowerKey.endsWith("_api_key") ||
                        (text != null && urlLooksCredentialed(text) &&
                            lowerKey.contains("url"))
                }
                .associate { (key, value) -> key to dropCredentialedUrls(value) },
        )
        is JsonArray -> JsonArray(element.map(::dropCredentialedUrls))
        else -> element
    }

    private fun urlLooksCredentialed(url: String): Boolean {
        val lower = url.lowercase()
        if (Regex("://[^/@\\s]+@").containsMatchIn(lower)) return true
        return listOf(
            "key=", "token=", "apikey=", "api_key=", "auth=", "secret=",
            "password=", "client_id=", "access_token=", "signature=",
        ).any { lower.contains(it) }
    }
}
