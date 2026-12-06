package com.nuvio.app.features.collection

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject

internal data class CollectionPushSnapshot(
    val json: JsonArray,
    val revision: Long,
)

internal enum class CollectionRemoteApplyResult {
    /** Server list equals what the app already has; nothing changed locally. */
    Unchanged,

    /** No unpushed local changes: the server list was taken over as it is. No push needed. */
    Applied,

    /** Unpushed local changes were merged with the server list; a push is still needed. */
    MergedNeedsPush,

    /** Unpushed local changes were merged, but the result already matches the server. */
    MergedInSync,

    /** The server list could not be decoded; local state left untouched. */
    Rejected,
}

/**
 * Sync bookkeeping that has to survive an app restart: whether the stored list holds user
 * changes the server has not got yet, and the last list both sides agreed on (base of the
 * three-way merge). Stored next to the payload by [CollectionStorage].
 */
internal data class CollectionSyncMeta(
    val unpushed: Boolean,
    val syncBase: JsonArray?,
) {
    fun encode(): String =
        buildJsonObject {
            put(VERSION_KEY, JsonPrimitive(VERSION))
            put(UNPUSHED_KEY, JsonPrimitive(unpushed))
            syncBase?.let { put(SYNC_BASE_KEY, it) }
        }.toString()

    companion object {
        private const val VERSION = 1
        private const val VERSION_KEY = "version"
        private const val UNPUSHED_KEY = "unpushed"
        private const val SYNC_BASE_KEY = "syncBase"

        /** Decodes a stored meta; null when missing or unreadable (treated as "nothing pending"). */
        fun decode(json: Json, stored: String?): CollectionSyncMeta? {
            if (stored.isNullOrBlank()) return null
            val obj = runCatching { json.parseToJsonElement(stored) }.getOrNull() as? JsonObject
                ?: return null
            val unpushed = (obj[UNPUSHED_KEY] as? JsonPrimitive)?.booleanOrNull ?: return null
            return CollectionSyncMeta(
                unpushed = unpushed,
                syncBase = obj[SYNC_BASE_KEY] as? JsonArray,
            )
        }
    }
}

/**
 * Storage- and network-free state behind [CollectionRepository].
 *
 * Holds the raw `collections_json` (source of truth for the verbatim Tivio block), the typed
 * list shown in the UI (Tivio block first) and the bookkeeping that decides whether local
 * changes still need a push.
 *
 * Thread-safe: every public member runs under one lock, so a server list applied by the sync
 * coroutine and a user edit from the UI never interleave (a user edit is either merged into the
 * server list as an unpushed change, or happens after it). User edits mark themselves as
 * unpushed in the same locked step.
 */
internal class CollectionSyncState(private val json: Json) {
    private val lock = SynchronizedObject()

    private var rawValue: JsonElement = JsonArray(emptyList())
    private var collectionsValue: List<Collection> = emptyList()

    private var localRevision = 0L
    private var pushedRevision = 0L

    /** Last list both sides agreed on, in export form. Base for the three-way merge. */
    private var syncBase: JsonArray? = null

    /** Last list seen on (or pushed to) the server, as JSON value. */
    private var lastRemote: JsonArray? = null

    val raw: JsonElement
        get() = synchronized(lock) { rawValue }

    val collections: List<Collection>
        get() = synchronized(lock) { collectionsValue }

    val hasUnpushedLocalChanges: Boolean
        get() = synchronized(lock) { isDirty() }

    val tivioCount: Int
        get() = synchronized(lock) { pinnedCount() }

    private fun isDirty(): Boolean = localRevision != pushedRevision

    private fun pinnedCount(): Int = collectionsValue.count { it.isTivioManaged }

    fun reset() {
        synchronized(lock) {
            rawValue = JsonArray(emptyList())
            collectionsValue = emptyList()
            localRevision = 0L
            pushedRevision = 0L
            syncBase = null
            lastRemote = null
        }
    }

    /**
     * Loads the stored payload and, if present, the stored sync bookkeeping ([meta]): unpushed
     * changes from before a restart stay unpushed. Returns true if duplicates were dropped
     * (caller should re-persist). Throws if the payload cannot be decoded.
     */
    fun load(parsed: JsonElement, meta: CollectionSyncMeta? = null): Boolean = synchronized(lock) {
        val decoded = decodeCollections(json, parsed)
            ?: throw IllegalArgumentException("Stored collections could not be decoded")
        rawValue = parsed
        collectionsValue = decoded.list
        lastRemote = null
        syncBase = meta?.syncBase
        if (meta?.unpushed == true) {
            localRevision = pushedRevision + 1
        } else {
            localRevision = pushedRevision
        }
        decoded.droppedDuplicates
    }

    /** The bookkeeping to store next to the payload. */
    fun syncMeta(): CollectionSyncMeta = synchronized(lock) {
        CollectionSyncMeta(unpushed = isDirty(), syncBase = syncBase)
    }

    /** The JSON that is stored and pushed. Also becomes the new [raw]. */
    fun export(): JsonArray = synchronized(lock) { exportLocked() }

    private fun exportLocked(): JsonArray =
        CollectionJsonPreserver.merge(json, rawValue, collectionsValue).also { rawValue = it }

    /** Records a user change that has to reach the server. Edits below call this themselves. */
    fun markLocalChange() {
        synchronized(lock) { localRevision++ }
    }

    fun add(collection: Collection): Boolean = synchronized(lock) {
        if (collection.isTivioManaged) return@synchronized false
        collectionsValue = collectionsValue.upsertCollectionById(collection).withTivioBlockFirst()
        localRevision++
        true
    }

    fun update(collection: Collection): Boolean = synchronized(lock) {
        if (collection.isTivioManaged) return@synchronized false
        collectionsValue = collectionsValue.deduplicatedById().map {
            if (it.id == collection.id) collection else it
        }
        localRevision++
        true
    }

    fun remove(collectionId: String): Boolean = synchronized(lock) {
        if (isTivioManagedId(collectionId)) return@synchronized false
        val next = collectionsValue.filter { it.id != collectionId }
        if (next.size == collectionsValue.size) return@synchronized false
        collectionsValue = next
        localRevision++
        true
    }

    /** Moves a user collection. Tivio collections are pinned at the top and never move. */
    fun move(fromIndex: Int, toIndex: Int): Boolean = synchronized(lock) {
        if (fromIndex == toIndex) return@synchronized false
        val list = collectionsValue.toMutableList()
        if (fromIndex !in list.indices || toIndex !in list.indices) return@synchronized false
        val pinned = pinnedCount()
        if (fromIndex < pinned || toIndex < pinned) return@synchronized false
        val item = list.removeAt(fromIndex)
        list.add(toIndex, item)
        collectionsValue = list
        localRevision++
        true
    }

    /** Replaces the user's own collections; Tivio collections in [userCollections] are ignored. */
    fun replaceUserCollections(userCollections: List<Collection>) {
        synchronized(lock) {
            val tivio = collectionsValue.filter { it.isTivioManaged }
            collectionsValue = tivio + userCollections.filterNot { it.isTivioManaged }.deduplicatedById()
            localRevision++
        }
    }

    /**
     * Imports a user-provided list. Tivio entries in the import are dropped; the current Tivio
     * block stays exactly as it is.
     */
    fun importUserCollections(importedRaw: JsonElement, imported: List<Collection>) {
        synchronized(lock) {
            val tivioTyped = collectionsValue.filter { it.isTivioManaged }
            rawValue = JsonArray(rawValue.tivioEntries() + importedRaw.userEntries())
            collectionsValue = tivioTyped + imported.filterNot { it.isTivioManaged }.deduplicatedById()
            localRevision++
        }
    }

    fun snapshotForPush(): CollectionPushSnapshot = synchronized(lock) {
        CollectionPushSnapshot(json = exportLocked(), revision = localRevision)
    }

    /** True when the server already holds exactly [snapshot]; the push can be skipped. */
    fun isAlreadyOnServer(snapshot: CollectionPushSnapshot): Boolean = synchronized(lock) {
        lastRemote != null && lastRemote == snapshot.json
    }

    fun onPushSucceeded(snapshot: CollectionPushSnapshot) {
        synchronized(lock) {
            if (snapshot.revision >= pushedRevision) {
                pushedRevision = snapshot.revision
            }
            syncBase = snapshot.json
            lastRemote = snapshot.json
        }
    }

    fun applyRemote(remote: JsonArray): CollectionRemoteApplyResult = synchronized(lock) {
        applyRemoteLocked(remote)
    }

    private fun applyRemoteLocked(remote: JsonArray): CollectionRemoteApplyResult {
        if (lastRemote != null && lastRemote == remote) {
            return CollectionRemoteApplyResult.Unchanged
        }
        val remoteDecoded = decodeCollections(json, remote)
            ?: return CollectionRemoteApplyResult.Rejected
        val local = exportLocked()

        if (!isDirty()) {
            lastRemote = remote
            if (remote == local) {
                syncBase = local
                return CollectionRemoteApplyResult.Unchanged
            }
            rawValue = remote
            collectionsValue = remoteDecoded.list
            syncBase = exportLocked()
            return CollectionRemoteApplyResult.Applied
        }

        val merged = CollectionSyncMerge.mergeWithUnpushedLocal(
            remote = remote,
            local = local,
            base = syncBase,
        )
        val mergedDecoded = decodeCollections(json, merged)
            ?: return CollectionRemoteApplyResult.Rejected
        rawValue = merged
        collectionsValue = mergedDecoded.list
        lastRemote = remote
        val remoteExportForm = CollectionJsonPreserver.merge(json, remote, remoteDecoded.list)
        syncBase = remoteExportForm
        val after = exportLocked()
        return if (CollectionSyncMerge.sameUserEntries(after, remoteExportForm)) {
            // The server already has our user entries; the Tivio block came from it verbatim.
            pushedRevision = localRevision
            CollectionRemoteApplyResult.MergedInSync
        } else {
            CollectionRemoteApplyResult.MergedNeedsPush
        }
    }
}

internal data class DecodedCollections(
    val list: List<Collection>,
    val droppedDuplicates: Boolean,
)

/**
 * Decodes a `collections_json` array element by element. A Tivio entry the app cannot decode
 * is left out of the typed list (it still travels verbatim in the raw JSON); any other entry
 * that cannot be decoded makes the whole list invalid (null), as before.
 */
internal fun decodeCollections(json: Json, raw: JsonElement): DecodedCollections? {
    val array = raw as? JsonArray ?: return null
    val decoded = ArrayList<Collection>(array.size)
    for (element in array) {
        val collection = runCatching {
            json.decodeFromJsonElement(Collection.serializer(), element)
        }.getOrNull()
        if (collection == null) {
            if (element.isTivioEntry()) continue
            return null
        }
        decoded += collection
    }
    val deduplicated = decoded.deduplicatedById()
    return DecodedCollections(
        list = deduplicated.withTivioBlockFirst(),
        droppedDuplicates = deduplicated.size != decoded.size,
    )
}
