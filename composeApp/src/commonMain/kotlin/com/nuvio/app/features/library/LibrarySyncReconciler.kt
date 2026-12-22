package com.nuvio.app.features.library

import com.nuvio.app.features.library.sync.LibraryDeltaEvent
import com.nuvio.app.features.library.sync.LibrarySyncKey
import com.nuvio.app.features.library.sync.toLibrarySyncKey

internal data class LibrarySnapshotReconciliation(
    val itemsByKey: MutableMap<String, LibraryItem>,
    val pendingUpsertKeysByKey: MutableMap<String, LibrarySyncKey>,
    val pendingDeleteKeysByKey: MutableMap<String, LibrarySyncKey>,
    val preservedLocalItems: Boolean,
    // Upserts queued only to heal a legacy null server status. They ride
    // in pendingUpsertKeysByKey so the push uploads them, but they are
    // not local mutations: a later remote delete must still win over
    // them instead of being treated as conflicting with a local edit.
    val healOnlyUpsertKeysByKey: MutableMap<String, LibrarySyncKey> = mutableMapOf(),
)

internal data class LibraryDeltaReconciliation(
    val itemsByKey: MutableMap<String, LibraryItem>,
    val changed: Boolean,
    val cursorEventId: Long,
    val pendingUpsertKeysByKey: MutableMap<String, LibrarySyncKey> = mutableMapOf(),
    val healOnlyUpsertKeysByKey: MutableMap<String, LibrarySyncKey> = mutableMapOf(),
)

internal fun reconcileLibrarySnapshot(
    serverItems: Collection<LibraryItem>,
    localItemsByKey: Map<String, LibraryItem>,
    pendingUpsertKeysByKey: Map<String, LibrarySyncKey>,
    pendingDeleteKeysByKey: Map<String, LibrarySyncKey>,
    healOnlyUpsertKeysByKey: Map<String, LibrarySyncKey> = emptyMap(),
): LibrarySnapshotReconciliation {
    val serverItemsByKey = serverItems.associateTo(mutableMapOf()) { item ->
        val key = libraryItemKey(item.id, item.type)
        key to item.withPreservedLocalStatus(localItemsByKey[key])
    }
    val pendingUpserts = pendingUpsertKeysByKey.toMutableMap()
    val pendingDeletes = pendingDeleteKeysByKey.toMutableMap()
    // Heal-only upserts from an earlier snapshot are not preserved local
    // items, and neither are the ones queued by the heal pass below.
    val preservedLocalItems = pendingUpserts.keys.any { it !in healOnlyUpsertKeysByKey } ||
        pendingDeletes.isNotEmpty()
    val healOnlyUpserts = healOnlyUpsertKeysByKey
        .filterKeys { it in pendingUpserts }
        .toMutableMap()
    pendingDeletes.keys.forEach(serverItemsByKey::remove)
    pendingUpserts.keys.forEach { key ->
        localItemsByKey[key]?.let { item -> serverItemsByKey[key] = item.withNewerStatusFrom(serverItemsByKey[key]) }
    }
    // Heal legacy rows: a server item with status = null (written by a
    // pre-status client) previously kept needsSnapshot true forever, so
    // every sync re-paged the whole snapshot and nothing ever pushed a
    // status back. Normalize to the effective status (preserved local
    // status above, else PLAN_TO_WATCH) and queue an upsert so the push
    // after the snapshot writes it to the server row.
    val serverNullStatusKeys = serverItems
        .filter { item -> item.status == null }
        .mapTo(mutableSetOf()) { item -> libraryItemKey(item.id, item.type) }
    serverItemsByKey.entries.forEach { (key, item) ->
        // Queue when the server row is null even if a preserved local
        // status filled the merged item: the row itself still needs
        // healing, or it stays null for every other client.
        if (item.status == null || key in serverNullStatusKeys) {
            val healed = if (item.status == null) {
                item.copy(
                    status = item.effectiveStatus,
                    statusUpdatedAt = if (item.statusUpdatedAt > 0L) {
                        item.statusUpdatedAt
                    } else {
                        item.savedAtEpochMs
                    },
                )
            } else {
                item
            }
            serverItemsByKey[key] = healed
            if (key !in pendingUpserts) {
                healOnlyUpserts[key] = healed.toLibrarySyncKey()
            }
            pendingUpserts[key] = healed.toLibrarySyncKey()
        }
    }

    return LibrarySnapshotReconciliation(
        itemsByKey = serverItemsByKey,
        pendingUpsertKeysByKey = pendingUpserts,
        pendingDeleteKeysByKey = pendingDeletes,
        preservedLocalItems = preservedLocalItems,
        healOnlyUpsertKeysByKey = healOnlyUpserts,
    )
}

internal fun reconcileLibraryDelta(
    events: Collection<LibraryDeltaEvent>,
    currentItemsByKey: Map<String, LibraryItem>,
    pendingUpsertKeysByKey: Map<String, LibrarySyncKey>,
    pendingDeleteKeysByKey: Map<String, LibrarySyncKey>,
    currentCursorEventId: Long,
    healOnlyUpsertKeysByKey: Map<String, LibrarySyncKey> = emptyMap(),
): LibraryDeltaReconciliation {
    val items = currentItemsByKey.toMutableMap()
    val pendingUpserts = pendingUpsertKeysByKey.toMutableMap()
    val healOnlyUpserts = healOnlyUpsertKeysByKey
        .filterKeys { it in pendingUpserts }
        .toMutableMap()

    events.sortedBy(LibraryDeltaEvent::eventId).forEach { event ->
        val key = libraryItemKey(event.item.id, event.item.type)
        val operation = event.operation.trim().lowercase()
        if (key in pendingDeleteKeysByKey) return@forEach
        if (key in pendingUpserts && key !in healOnlyUpserts) {
            if (operation == "upsert") items[key]?.let { item -> items[key] = item.withNewerStatusFrom(event.item) }
            return@forEach
        }

        when (operation) {
            "upsert" -> {
                items[key] = event.item.withPreservedLocalStatus(items[key])
                if (event.item.status != null) {
                    // The server row now carries a status; a queued
                    // heal for it is moot.
                    pendingUpserts.remove(key)
                    healOnlyUpserts.remove(key)
                }
            }
            "delete" -> {
                items.remove(key)
                // Drop any heal-only upsert so the next push cannot
                // resurrect the remotely deleted item.
                pendingUpserts.remove(key)
                healOnlyUpserts.remove(key)
            }
        }
    }

    return LibraryDeltaReconciliation(
        itemsByKey = items,
        changed = items != currentItemsByKey,
        pendingUpsertKeysByKey = pendingUpserts,
        healOnlyUpsertKeysByKey = healOnlyUpserts,
        cursorEventId = maxOf(
            currentCursorEventId,
            events.maxOfOrNull(LibraryDeltaEvent::eventId) ?: currentCursorEventId,
        ),
    )
}

private fun LibraryItem.withPreservedLocalStatus(localItem: LibraryItem?): LibraryItem =
    if (status == null && localItem?.status != null) {
        copy(status = localItem.status, statusUpdatedAt = localItem.statusUpdatedAt)
    } else {
        this
    }

private fun LibraryItem.withNewerStatusFrom(remoteItem: LibraryItem?): LibraryItem {
    val remoteStatus = remoteItem?.status ?: return this
    return if (remoteItem.statusUpdatedAt > statusUpdatedAt) {
        copy(status = remoteStatus, statusUpdatedAt = remoteItem.statusUpdatedAt)
    } else {
        this
    }
}
