package com.nuvio.app.features.collection

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Collections and folders whose id starts with this prefix are written by the Tivio server
 * (contract "Sammlungen"). They are read-only in the app and must be sent back verbatim.
 */
const val TIVIO_MANAGED_ID_PREFIX = "tivio-"

fun isTivioManagedId(id: String?): Boolean =
    id?.startsWith(TIVIO_MANAGED_ID_PREFIX) == true

val Collection.isTivioManaged: Boolean
    get() = isTivioManagedId(id)

val CollectionFolder.isTivioManaged: Boolean
    get() = isTivioManagedId(id)

/** Stable partition: Tivio collections first (their relative order kept), then the user's own. */
internal fun List<Collection>.withTivioBlockFirst(): List<Collection> {
    val (tivio, user) = partition { it.isTivioManaged }
    if (tivio.isEmpty() || user.isEmpty()) return this
    val pinned = tivio + user
    return if (pinned == this) this else pinned
}

internal object CollectionJsonPreserver {
    /**
     * Builds the `collections_json` array for local storage and for pushing.
     *
     * - Tivio entries (`tivio-` ids) are taken from [rawCollectionsJson] as the exact
     *   [JsonObject]s that were received, in their original order, and placed as one block in
     *   front. The typed [Collection] objects of Tivio entries are ignored here, so nothing is
     *   added, dropped, renamed or normalized.
     * - User entries are encoded from [collections] and merged over their raw counterpart so
     *   that unknown fields survive (unchanged behaviour).
     */
    fun merge(
        json: Json,
        rawCollectionsJson: JsonElement,
        collections: List<Collection>,
    ): JsonArray {
        val rawById = rawCollectionsJson.asObjectArrayById()
        val tivioBlock = rawCollectionsJson.tivioEntries()
        return buildJsonArray {
            tivioBlock.forEach { add(it) }
            collections.forEach { collection ->
                if (collection.isTivioManaged) return@forEach
                add(
                    mergeCollection(
                        json = json,
                        raw = rawById[collection.id],
                        collection = collection,
                    ),
                )
            }
        }
    }

    private fun mergeCollection(
        json: Json,
        raw: JsonObject?,
        collection: Collection,
    ): JsonObject {
        val encoded = json.encodeToJsonElement(Collection.serializer(), collection).jsonObject
        val rawFoldersById = raw?.get("folders").asObjectArrayById()
        val mergedFolders = buildJsonArray {
            collection.folders.forEach { folder ->
                val rawFolder = rawFoldersById[folder.id]
                if (folder.isTivioManaged && rawFolder != null) {
                    // A Tivio folder inside a user collection stays verbatim as well.
                    add(rawFolder)
                    return@forEach
                }
                add(
                    mergeFolder(
                        json = json,
                        raw = rawFolder,
                        folder = folder,
                    ),
                )
            }
        }
        return mergeObjects(raw, encoded, mapOf("folders" to mergedFolders))
    }

    private fun mergeFolder(
        json: Json,
        raw: JsonObject?,
        folder: CollectionFolder,
    ): JsonObject {
        val encoded = json.encodeToJsonElement(CollectionFolder.serializer(), folder).jsonObject
        val rawUnifiedSourcesByKey = raw?.get("sources").asObjectArrayByKey(::unifiedSourceKey)
        val mergedUnifiedSources = buildJsonArray {
            folder.resolvedSources.forEach { source ->
                val sourceElement = json.encodeToJsonElement(CollectionSource.serializer(), source)
                add(
                    mergeUnifiedSource(
                        json = json,
                        raw = rawUnifiedSourcesByKey[unifiedSourceKey(sourceElement)],
                        source = source,
                    ),
                )
            }
        }
        val rawSourcesByKey = raw?.get("catalogSources").asObjectArrayByKey(::sourceKey)
        val mergedSources = buildJsonArray {
            folder.resolvedCatalogSources.forEach { source ->
                val sourceElement =
                    json.encodeToJsonElement(CollectionCatalogSource.serializer(), source)
                add(
                    mergeSource(
                        json = json,
                        raw = rawSourcesByKey[sourceKey(sourceElement)],
                        source = source,
                    ),
                )
            }
        }
        return mergeObjects(
            raw,
            encoded,
            mapOf(
                "sources" to mergedUnifiedSources,
                "catalogSources" to mergedSources,
            ),
        )
    }

    private fun mergeUnifiedSource(
        json: Json,
        raw: JsonObject?,
        source: CollectionSource,
    ): JsonObject {
        val encoded = json.encodeToJsonElement(CollectionSource.serializer(), source).jsonObject
        return mergeObjects(raw, encoded)
    }

    private fun mergeSource(
        json: Json,
        raw: JsonObject?,
        source: CollectionCatalogSource,
    ): JsonObject {
        val encoded = json.encodeToJsonElement(CollectionCatalogSource.serializer(), source).jsonObject
        return mergeObjects(raw, encoded)
    }

    private fun mergeObjects(
        raw: JsonObject?,
        encoded: JsonObject,
        overrides: Map<String, JsonElement> = emptyMap(),
    ): JsonObject = buildJsonObject {
        raw?.forEach { (key, value) -> put(key, value) }
        encoded.forEach { (key, value) -> put(key, overrides[key] ?: value) }
    }

    private fun JsonElement?.asObjectArrayById(): Map<String, JsonObject> =
        asObjectArrayByKey { obj -> obj.entryId() }

    private fun JsonElement?.asObjectArrayByKey(keySelector: (JsonObject) -> String?): Map<String, JsonObject> =
        (this as? JsonArray)
            ?.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                keySelector(obj)?.let { key -> key to obj }
            }
            ?.toMap()
            .orEmpty()

    private fun sourceKey(element: JsonElement): String? {
        val obj = element as? JsonObject ?: return null
        val addonId = obj["addonId"]?.jsonPrimitive?.contentOrNull ?: return null
        val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return null
        val catalogId = obj["catalogId"]?.jsonPrimitive?.contentOrNull ?: return null
        return "$addonId|$type|$catalogId"
    }

    private fun unifiedSourceKey(element: JsonElement): String? {
        val obj = element as? JsonObject ?: return null
        val provider = obj["provider"]?.jsonPrimitive?.contentOrNull ?: "addon"
        return when {
            provider.equals("tmdb", ignoreCase = true) -> {
                val sourceType = obj["tmdbSourceType"]?.jsonPrimitive?.contentOrNull ?: return null
                val tmdbId = obj["tmdbId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val mediaType = obj["mediaType"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val sortBy = obj["sortBy"]?.jsonPrimitive?.contentOrNull.orEmpty()
                "$provider|$sourceType|$tmdbId|$mediaType|$sortBy"
            }
            provider.equals("trakt", ignoreCase = true) -> {
                val listId = obj["traktListId"]?.jsonPrimitive?.contentOrNull ?: return null
                val mediaType = obj["mediaType"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val sortBy = obj["sortBy"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val sortHow = obj["sortHow"]?.jsonPrimitive?.contentOrNull.orEmpty()
                "$provider|$listId|$mediaType|$sortBy|$sortHow"
            }
            else -> {
                val addonId = obj["addonId"]?.jsonPrimitive?.contentOrNull ?: return null
                val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return null
                val catalogId = obj["catalogId"]?.jsonPrimitive?.contentOrNull ?: return null
                "$provider|$addonId|$type|$catalogId"
            }
        }
    }
}

/**
 * Pure merge rules for `collections_json` (contract "Sammlungen", rules 3 and 4).
 */
internal object CollectionSyncMerge {
    /**
     * Merges the server list into the local list while the local list has changes that were
     * not pushed yet.
     *
     * - The Tivio block always comes from [remote], verbatim, and replaces the local Tivio
     *   entries at the position of the first local one (front if there is none).
     * - User entries: three-way merge against [base] (the last state both sides agreed on, in
     *   the app's export form). An entry the user did not touch since [base] follows the
     *   server (edited or deleted there); an entry the user changed, added or deleted keeps
     *   the local state; entries added on the server are appended. Without a [base] the local
     *   user entries win as they are.
     */
    fun mergeWithUnpushedLocal(
        remote: JsonArray,
        local: JsonArray,
        base: JsonArray?,
    ): JsonArray {
        val localUser = local.userEntries()
        val remoteUser = remote.userEntries()
        val mergedUser = if (base == null) {
            localUser
        } else {
            threeWayUserMerge(
                local = localUser,
                base = base.userEntries(),
                remote = remoteUser,
            )
        }
        val skeleton = JsonArray(local.filter { it.isTivioEntry() } + mergedUser)
        return replaceTivioBlock(skeleton, remote.tivioEntries())
    }

    /**
     * Replaces all Tivio entries of [target] by [tivioBlock], placing the block where the first
     * Tivio entry of [target] was, or at the front if [target] has none. Non-Tivio entries keep
     * their relative order and content.
     */
    fun replaceTivioBlock(target: JsonArray, tivioBlock: List<JsonElement>): JsonArray {
        val firstTivioIndex = target.indexOfFirst { it.isTivioEntry() }
        val withoutTivio = target.filterNot { it.isTivioEntry() }
        val insertAt = if (firstTivioIndex < 0) {
            0
        } else {
            target.subList(0, firstTivioIndex).count { !it.isTivioEntry() }
        }
        return JsonArray(
            withoutTivio.subList(0, insertAt) + tivioBlock + withoutTivio.subList(insertAt, withoutTivio.size),
        )
    }

    /** True when both lists have the same user entries (by JSON value, in the same order). */
    fun sameUserEntries(a: JsonArray, b: JsonArray): Boolean =
        a.userEntries() == b.userEntries()

    private fun threeWayUserMerge(
        local: List<JsonElement>,
        base: List<JsonElement>,
        remote: List<JsonElement>,
    ): List<JsonElement> {
        val baseById = base.associateByIdOrNull()
        val remoteById = remote.associateByIdOrNull()
        val localIds = local.mapNotNull { it.entryIdOrNull() }.toSet()
        val result = mutableListOf<JsonElement>()
        local.forEach { localEntry ->
            val id = localEntry.entryIdOrNull()
            if (id == null) {
                result += localEntry
                return@forEach
            }
            val baseEntry = baseById[id]
            if (baseEntry != null && baseEntry == localEntry) {
                // Untouched locally: follow the server (may be edited or deleted there).
                remoteById[id]?.let { result += it }
            } else {
                result += localEntry
            }
        }
        remote.forEach { remoteEntry ->
            val id = remoteEntry.entryIdOrNull() ?: return@forEach
            if (id in localIds) return@forEach
            // In base but gone locally means the user deleted it: keep it deleted.
            if (baseById.containsKey(id)) return@forEach
            result += remoteEntry
        }
        return result
    }

    private fun List<JsonElement>.associateByIdOrNull(): Map<String, JsonElement> =
        mapNotNull { element -> element.entryIdOrNull()?.let { it to element } }.toMap()
}

private fun JsonElement.entryIdOrNull(): String? = (this as? JsonObject)?.entryId()

private fun JsonObject.entryId(): String? =
    (this["id"] as? JsonPrimitive)?.contentOrNull

internal fun JsonElement.isTivioEntry(): Boolean = isTivioManagedId(entryIdOrNull())

/** The Tivio entries of a `collections_json` array, verbatim and in order. */
internal fun JsonElement?.tivioEntries(): List<JsonElement> =
    (this as? JsonArray)?.filter { it.isTivioEntry() }.orEmpty()

/** The user's own entries of a `collections_json` array, verbatim and in order. */
internal fun JsonElement?.userEntries(): List<JsonElement> =
    (this as? JsonArray)?.filterNot { it.isTivioEntry() }.orEmpty()
