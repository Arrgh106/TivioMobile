package com.nuvio.app.features.collection

import co.touchlab.kermit.Logger
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.enabledAddons
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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

/** The JSON configuration collections are decoded, stored and pushed with. */
internal val CollectionsJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    // An explicit null for a field with a default (e.g. `tileShape: null` from the server)
    // uses the default instead of dropping the whole collection.
    coerceInputValues = true
}

object CollectionRepository {
    private val log = Logger.withTag("CollectionRepository")
    private val json = CollectionsJson

    private val _collections = MutableStateFlow<List<Collection>>(emptyList())
    val collections: StateFlow<List<Collection>> = _collections.asStateFlow()
    private val _localChangeEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    internal val localChangeEvents: SharedFlow<Unit> = _localChangeEvents.asSharedFlow()
    private val state = CollectionSyncState(json)

    /**
     * Serializes every "change state, publish, store" step: the sync coroutine (pull/push) and
     * UI edits run on different threads. [CollectionSyncState] is thread-safe on its own; this
     * lock also keeps the stored payload/meta in the order the changes happened.
     */
    private val lock = SynchronizedObject()

    private var hasLoaded = false

    /** Last sync meta written to storage, to skip identical rewrites. */
    private var lastStoredMeta: String? = null

    fun initialize() {
        synchronized(lock) { initializeLocked() }
    }

    private fun initializeLocked() {
        if (hasLoaded) return
        hasLoaded = true
        lastStoredMeta = null
        val payload = CollectionStorage.loadPayload()
        if (payload.isNullOrBlank()) return

        runCatching {
            val parsed = json.parseToJsonElement(payload)
            val storedMeta = runCatching { CollectionStorage.loadSyncMeta() }.getOrNull()
            val meta = CollectionSyncMeta.decode(json, storedMeta)
            lastStoredMeta = storedMeta.takeIf { meta != null }
            val droppedDuplicates = state.load(parsed, meta)
            if (droppedDuplicates) {
                log.w { "Dropped duplicate collection IDs from local storage" }
            }
            if (meta?.unpushed == true) {
                log.i { "Restored unpushed collection changes from storage" }
            }
            publish()
            if (droppedDuplicates) {
                persist(sync = false)
            }
        }.onFailure { e ->
            log.e(e) { "Failed to load collections from storage" }
        }
    }

    fun onProfileChanged() {
        synchronized(lock) {
            hasLoaded = false
            lastStoredMeta = null
            state.reset()
            _collections.value = emptyList()
        }
    }

    fun clearLocalState() {
        synchronized(lock) {
            hasLoaded = false
            lastStoredMeta = null
            state.reset()
            _collections.value = emptyList()
        }
    }

    fun getCollection(id: String): Collection? =
        _collections.value.find { it.id == id }

    /** True for collections that belong to Tivio (id prefix `tivio-`): shown, never edited. */
    fun isReadOnly(collectionId: String): Boolean = isTivioManagedId(collectionId)

    /** Adds or replaces a user collection. Returns false (and changes nothing) for Tivio ids. */
    fun addCollection(collection: Collection): Boolean = synchronized(lock) {
        ensureLoaded()
        if (!state.add(collection)) {
            log.w { "Rejected adding a server-managed collection" }
            return@synchronized false
        }
        publish()
        persist()
        true
    }

    /** Updates a user collection. Returns false (and changes nothing) for Tivio ids. */
    fun updateCollection(collection: Collection): Boolean = synchronized(lock) {
        ensureLoaded()
        if (!state.update(collection)) {
            log.w { "Rejected editing a server-managed collection" }
            return@synchronized false
        }
        publish()
        persist()
        true
    }

    /** Removes a user collection. Returns false for Tivio ids or unknown ids. */
    fun removeCollection(collectionId: String): Boolean = synchronized(lock) {
        ensureLoaded()
        if (!state.remove(collectionId)) return@synchronized false
        publish()
        persist()
        true
    }

    /** Replaces the user's own collections. Tivio collections are kept as they are. */
    fun setCollections(collections: List<Collection>) {
        synchronized(lock) {
            ensureLoaded()
            state.replaceUserCollections(collections)
            publish()
            persist()
        }
    }

    fun moveUp(index: Int): Boolean = moveByIndex(index, index - 1)

    fun moveDown(index: Int): Boolean = moveByIndex(index, index + 1)

    /**
     * Moves a collection inside [collections]. Tivio collections are pinned as a block at the
     * top: moving one of them, or moving a user collection into the block, is rejected.
     */
    fun moveByIndex(fromIndex: Int, toIndex: Int): Boolean = synchronized(lock) {
        ensureLoaded()
        if (!state.move(fromIndex, toIndex)) return@synchronized false
        publish()
        persist()
        true
    }

    fun exportToJson(): String = synchronized(lock) {
        ensureLoaded()
        mergedCollectionsJson().toString()
    }

    fun importFromJson(jsonString: String): Result<List<Collection>> {
        return runCatching {
            val validation = validateJson(jsonString)
            if (!validation.valid) {
                throw IllegalArgumentException(validation.error.orEmpty())
            }
            val importedRaw = json.parseToJsonElement(jsonString)
            val imported = json.decodeFromString<List<Collection>>(jsonString)
                .deduplicatedById()
                .filterNot { it.isTivioManaged }
            synchronized(lock) {
                ensureLoaded()
                state.importUserCollections(importedRaw, imported)
                publish()
                persist()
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
     * Applies the server's `collections_json`. Without unpushed local changes the server list is
     * taken over as it is (no push). With unpushed local changes the server's Tivio block
     * replaces the local one and the user's entries are merged; a push follows only if the
     * user's entries still differ from the server.
     */
    internal fun applyRemoteSnapshot(remote: JsonArray): CollectionRemoteApplyResult = synchronized(lock) {
        ensureLoaded()
        val result = state.applyRemote(remote)
        when (result) {
            CollectionRemoteApplyResult.Applied,
            CollectionRemoteApplyResult.MergedInSync -> {
                publish()
                persist(sync = false)
            }
            CollectionRemoteApplyResult.MergedNeedsPush -> {
                publish()
                persist(sync = false)
                _localChangeEvents.tryEmit(Unit)
            }
            // The merge base may have moved even when the list did not change.
            CollectionRemoteApplyResult.Unchanged -> persistSyncMeta()
            CollectionRemoteApplyResult.Rejected -> Unit
        }
        result
    }

    internal val hasUnpushedLocalChanges: Boolean
        get() = synchronized(lock) {
            ensureLoaded()
            state.hasUnpushedLocalChanges
        }

    internal fun snapshotForPush(): CollectionPushSnapshot = synchronized(lock) {
        ensureLoaded()
        state.snapshotForPush()
    }

    internal fun isAlreadyOnServer(snapshot: CollectionPushSnapshot): Boolean =
        state.isAlreadyOnServer(snapshot)

    internal fun onPushSucceeded(snapshot: CollectionPushSnapshot) {
        synchronized(lock) {
            state.onPushSucceeded(snapshot)
            persistSyncMeta()
        }
    }

    internal fun onMobileSettingsChanged() {
        synchronized(lock) {
            if (hasLoaded) publish()
        }
    }

    /** Caller holds [lock]. */
    private fun ensureLoaded() {
        if (!hasLoaded) initializeLocked()
    }

    private fun publish() {
        _collections.value = CollectionMobileSettingsRepository.applyToCollections(state.collections)
    }

    /**
     * Stores payload and sync meta. User edits ([sync] = true) already marked themselves as
     * unpushed in [state]; the "unpushed" meta is written before the payload, so a crash in
     * between can at worst leave an extra (harmless) merge, never a lost edit. Caller holds
     * [lock].
     */
    private fun persist(sync: Boolean = true) {
        runCatching {
            val payload = state.export().toString()
            if (state.hasUnpushedLocalChanges) {
                persistSyncMeta()
                CollectionStorage.savePayload(payload)
            } else {
                CollectionStorage.savePayload(payload)
                persistSyncMeta()
            }
            if (sync) {
                _localChangeEvents.tryEmit(Unit)
            }
        }.onFailure { e ->
            log.e(e) { "Failed to persist collections" }
        }
    }

    /** Caller holds [lock]. */
    private fun persistSyncMeta() {
        if (!hasLoaded) return
        runCatching {
            val encoded = state.syncMeta().encode()
            if (encoded == lastStoredMeta) return@runCatching
            CollectionStorage.saveSyncMeta(encoded)
            lastStoredMeta = encoded
        }.onFailure { e ->
            log.e(e) { "Failed to persist collection sync state" }
        }
    }

    private fun mergedCollectionsJson(): JsonArray = state.export()
}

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
}

internal fun validateImportModel(collections: List<Collection>): CollectionImportModelError? {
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
            f.resolvedSources.forEachIndexed { si, s ->
                if (s.hasInvalidTraktListId()) {
                    return CollectionImportModelError.InvalidTraktListId(si + 1, f.title)
                }

                val invalidAddon = !s.isTmdb && !s.isTrakt &&
                    (s.addonId.isNullOrBlank() || s.type.isNullOrBlank() || s.catalogId.isNullOrBlank())
                val invalidTmdb = s.isTmdb &&
                    s.tmdbSourceType.isNullOrBlank()
                if (invalidAddon || invalidTmdb) {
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
        }
    }
