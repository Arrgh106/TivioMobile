package com.nuvio.app.features.collection

import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.TIVIO_ADDON_MANIFEST_ID
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.addons.hasPendingEnabledManifests
import com.nuvio.app.features.addons.isTivio
import com.nuvio.app.features.catalog.addonRateLimitRetryDelayMs
import com.nuvio.app.features.catalog.isAddonRateLimited
import com.nuvio.app.features.catalog.CATALOG_PAGE_SIZE
import com.nuvio.app.features.catalog.CatalogPage
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.catalog.fetchCatalogPage
import com.nuvio.app.features.catalog.isTivioCollectionCatalogId
import com.nuvio.app.features.catalog.mergeCatalogItems
import com.nuvio.app.features.catalog.nextCatalogPaginationState
import com.nuvio.app.features.catalog.supportsPagination
import com.nuvio.app.core.poster.withCustomPosterUrls
import com.nuvio.app.core.i18n.localizedMediaTypeLabel
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.filterReleasedItems
import com.nuvio.app.features.home.stableKey
import com.nuvio.app.features.trakt.TraktPublicListSourceResolver
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.collections_folder_addon_not_found
import nuvio.composeapp.generated.resources.collections_folder_rate_limited
import nuvio.composeapp.generated.resources.collections_folder_trakt_movie_list
import nuvio.composeapp.generated.resources.collections_folder_trakt_series_list
import nuvio.composeapp.generated.resources.collections_tab_all
import nuvio.composeapp.generated.resources.home_catalog_default_title
import org.jetbrains.compose.resources.getString

data class FolderTab(
    val label: String,
    val typeLabel: String = "",
    val source: CollectionSource? = null,
    val sourceKey: String? = null,
    val manifestUrl: String? = null,
    val type: String = "",
    val catalogId: String = "",
    val genre: String? = null,
    val supportsPagination: Boolean = false,
    val items: List<MetaPreview> = emptyList(),
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    val nextSkip: Int? = null,
    val consecutiveDuplicatePages: Int = 0,
    val error: String? = null,
    val isAllTab: Boolean = false,
) {
    val canLoadMore: Boolean
        get() = supportsPagination && nextSkip != null
}

data class FolderDetailUiState(
    val folder: CollectionFolder? = null,
    val collectionTitle: String = "",
    val viewMode: FolderViewMode = FolderViewMode.TABBED_GRID,
    val tabs: List<FolderTab> = emptyList(),
    val selectedTabIndex: Int = 0,
    val isLoading: Boolean = true,
    val showAllTab: Boolean = true,
) {
    val selectedTab: FolderTab?
        get() = tabs.getOrNull(selectedTabIndex)

    val selectedTabCanLoadMore: Boolean
        get() {
            val currentTab = selectedTab ?: return false
            return if (currentTab.isAllTab) {
                tabs.any { !it.isAllTab && it.canLoadMore }
            } else {
                currentTab.canLoadMore
            }
        }

    val selectedTabIsLoadingMore: Boolean
        get() {
            val currentTab = selectedTab ?: return false
            return if (currentTab.isAllTab) {
                tabs.any { !it.isAllTab && it.isLoadingMore }
            } else {
                currentTab.isLoadingMore
            }
        }
}

/**
 * Loads the sources of one collection folder (one tab per source, with paging and 429 handling).
 * [FolderDetailRepository] backs the folder screen; [ServiceHomeFolderRepository] backs the service
 * home screen, so both can be open at the same time without sharing state.
 *
 * [allowAllTab]: whether the collection's "All" tab (a merge of all sources) is built.
 */
open class FolderDetailStore internal constructor(
    logTag: String,
    private val allowAllTab: Boolean,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag(logTag)

    private val _uiState = MutableStateFlow(FolderDetailUiState())
    val uiState: StateFlow<FolderDetailUiState> = _uiState.asStateFlow()

    /** Guards [loadJobs] and [generation]: jobs are started from the UI and from coroutines. */
    private val jobsLock = SynchronizedObject()
    private val loadJobs = mutableMapOf<Int, Job>()

    /** Bumped by [clear]; a manifest wait that finishes for an older folder does nothing. */
    private var generation = 0
    private var activeCollectionId: String? = null
    private var activeFolderId: String? = null
    private var activeShowCatalogType: Boolean? = null

    fun initialize(collectionId: String, folderId: String) {
        val current = _uiState.value
        val showCatalogType = HomeCatalogSettingsRepository.snapshot().showCatalogType
        if (
            activeCollectionId == collectionId &&
            activeFolderId == folderId &&
            activeShowCatalogType == showCatalogType &&
            current.folder?.id == folderId &&
            current.tabs.isNotEmpty()
        ) {
            return
        }

        clear()
        activeCollectionId = collectionId
        activeFolderId = folderId
        activeShowCatalogType = showCatalogType

        val collection = CollectionRepository.getCollection(collectionId)
        if (collection == null) {
            _uiState.value = FolderDetailUiState(isLoading = false)
            return
        }

        val folder = collection.folders.find { it.id == folderId }
        if (folder == null) {
            _uiState.value = FolderDetailUiState(isLoading = false)
            return
        }

        val sources = folder.resolvedSources
        val showAll = allowAllTab && collection.showAllTab && sources.size > 1
        val addons = AddonRepository.uiState.value.addons

        // Tab index of every source that got a tab (sources without a usable catalog get none).
        val sourceTabs = mutableListOf<Pair<Int, CollectionSource>>()
        val tabs = buildList {
            if (showAll) {
                add(
                    FolderTab(
                        label = runBlocking { getString(Res.string.collections_tab_all) },
                        isAllTab = true,
                        isLoading = true,
                    ),
                )
            }
            sources.forEach { source ->
                if (source.isTmdb) {
                    val mediaType = TmdbCollectionMediaType.fromString(source.mediaType)
                    val type = if (mediaType == TmdbCollectionMediaType.TV) "series" else "movie"
                    sourceTabs += size to source
                    add(
                        FolderTab(
                            label = source.title?.takeIf { it.isNotBlank() } ?: "TMDB",
                            typeLabel = "TMDB",
                            source = source,
                            sourceKey = source.catalogRouteKey(),
                            type = type,
                            catalogId = tmdbCatalogId(source),
                            supportsPagination = source.tmdbSourceType !in setOf(
                                TmdbCollectionSourceType.COLLECTION.name,
                                TmdbCollectionSourceType.PERSON.name,
                                TmdbCollectionSourceType.DIRECTOR.name,
                            ),
                            isLoading = true,
                        ),
                    )
                } else if (source.isTrakt) {
                    val mediaType = TmdbCollectionMediaType.fromString(source.mediaType)
                    val type = if (mediaType == TmdbCollectionMediaType.TV) "series" else "movie"
                    val typeLabel = runBlocking {
                        getString(
                            if (mediaType == TmdbCollectionMediaType.TV) {
                                Res.string.collections_folder_trakt_series_list
                            } else {
                                Res.string.collections_folder_trakt_movie_list
                            },
                        )
                    }
                    sourceTabs += size to source
                    add(
                        FolderTab(
                            label = source.title?.takeIf { it.isNotBlank() } ?: "Trakt",
                            typeLabel = typeLabel,
                            source = source,
                            sourceKey = source.catalogRouteKey(),
                            type = type,
                            catalogId = traktCatalogId(source),
                            supportsPagination = true,
                            isLoading = true,
                        ),
                    )
                } else {
                    val catalogSource = source.addonCatalogSource() ?: return@forEach
                    sourceTabs += size to source
                    add(
                        addonSourceTab(
                            source = source,
                            catalogSource = catalogSource,
                            resolved = addons.findCollectionCatalog(catalogSource),
                            folder = folder,
                            showCatalogType = showCatalogType,
                        ),
                    )
                }
            }
        }

        _uiState.value = FolderDetailUiState(
            folder = folder,
            collectionTitle = collection.title,
            viewMode = collection.folderViewMode,
            tabs = tabs,
            selectedTabIndex = 0,
            isLoading = true,
            showAllTab = showAll,
        )

        // Load catalog data for each source. Add-on sources whose catalog is not in a loaded
        // manifest yet wait (bounded) for the manifests before they are judged.
        val pending = mutableListOf<PendingAddonTab>()
        sourceTabs.forEach { (tabIndex, source) ->
            val catalogSource = source.addonCatalogSource()
            if (source.isTmdb || source.isTrakt || catalogSource == null) {
                loadTabPage(tabIndex, reset = true)
            } else if (addons.findCollectionCatalog(catalogSource) != null) {
                loadTabPage(tabIndex, reset = true)
            } else {
                pending += PendingAddonTab(tabIndex, source, catalogSource)
            }
        }
        if (pending.isNotEmpty()) {
            val catalogSources = pending.map { it.catalogSource }
            if (folderManifestsSettled(addons, catalogSources)) {
                resolvePendingAddonTabs(pending, addons, folder, showCatalogType)
            } else {
                val startedGeneration = currentGeneration()
                val waitJob = scope.launch {
                    val settled = withTimeoutOrNull(FOLDER_MANIFEST_WAIT_MS) {
                        AddonRepository.uiState.first { state ->
                            folderManifestsSettled(state.addons, catalogSources)
                        }
                    }
                    if (settled == null) {
                        log.w { "Add-on manifests still loading after ${FOLDER_MANIFEST_WAIT_MS} ms" }
                    }
                    if (currentGeneration() != startedGeneration) return@launch
                    resolvePendingAddonTabs(
                        pending = pending,
                        addons = AddonRepository.uiState.value.addons,
                        folder = folder,
                        showCatalogType = showCatalogType,
                    )
                }
                putJob(MANIFEST_WAIT_JOB_KEY, waitJob)
            }
        }

        // If no sources, mark as done
        if (sourceTabs.isEmpty()) {
            _uiState.value = _uiState.value.copy(isLoading = false)
        }
    }

    private fun addonSourceTab(
        source: CollectionSource,
        catalogSource: CollectionCatalogSource,
        resolved: ResolvedCollectionCatalog?,
        folder: CollectionFolder,
        showCatalogType: Boolean,
    ): FolderTab {
        val catalog = resolved?.catalog
        val typeLabel = localizedMediaTypeLabel(catalogSource.type)
        return FolderTab(
            label = folderCatalogTabLabel(
                catalogName = tivioSourceRowTitle(source, catalogSource, folder)
                    ?: catalog?.name
                    ?: folder.title.takeIf { isTivioCollectionSource(catalogSource, folder) }
                    ?: catalogSource.catalogId,
                typeLabel = typeLabel,
                genre = catalogSource.genre,
                showCatalogType = showCatalogType,
                withType = { name, type ->
                    runBlocking { getString(Res.string.home_catalog_default_title, name, type) }
                },
            ),
            typeLabel = typeLabel,
            source = source,
            sourceKey = source.catalogRouteKey(),
            manifestUrl = resolved?.addon?.manifestUrl,
            type = catalogSource.type,
            catalogId = catalogSource.catalogId,
            genre = catalogSource.genre,
            supportsPagination = catalog?.supportsPagination() == true,
            isLoading = true,
        )
    }

    /** Judges add-on sources that were not resolvable when the folder opened. */
    private fun resolvePendingAddonTabs(
        pending: List<PendingAddonTab>,
        addons: List<ManagedAddon>,
        folder: CollectionFolder,
        showCatalogType: Boolean,
    ) {
        pending.forEach { (tabIndex, source, catalogSource) ->
            val resolved = addons.findCollectionCatalog(catalogSource)
            if (resolved != null) {
                val tab = addonSourceTab(source, catalogSource, resolved, folder, showCatalogType)
                updateTab(tabIndex) { tab }
                loadTabPage(tabIndex, reset = true)
                return@forEach
            }
            when (unresolvedFolderSourceOutcome(catalogSource, addons)) {
                UnresolvedFolderSourceOutcome.EmptyTivioCollection -> {
                    // Contract "Sammlungen" rule 5: the season of this Tivio collection just
                    // ended and the loaded Tivio manifest no longer lists its catalog. Show an
                    // empty list, no error, until the server removes the collection.
                    updateTab(tabIndex) {
                        it.copy(
                            isLoading = false,
                            items = emptyList(),
                            nextSkip = null,
                            error = null,
                        )
                    }
                }
                UnresolvedFolderSourceOutcome.NotAvailable -> {
                    updateTab(tabIndex) {
                        it.copy(
                            isLoading = false,
                            error = runBlocking {
                                getString(Res.string.collections_folder_addon_not_found, catalogSource.addonId)
                            },
                        )
                    }
                }
            }
        }
        rebuildAllTab()
    }

    fun selectTab(index: Int) {
        _uiState.value = _uiState.value.copy(selectedTabIndex = index)
    }

    fun clear() {
        synchronized(jobsLock) {
            generation++
            loadJobs.values.forEach { it.cancel() }
            loadJobs.clear()
        }
        activeCollectionId = null
        activeFolderId = null
        activeShowCatalogType = null
        _uiState.value = FolderDetailUiState()
    }

    private fun currentGeneration(): Int = synchronized(jobsLock) { generation }

    private fun putJob(key: Int, job: Job) {
        synchronized(jobsLock) {
            loadJobs.remove(key)?.cancel()
            loadJobs[key] = job
        }
    }

    fun loadMoreSelectedTab() {
        val current = _uiState.value
        val selectedTab = current.selectedTab ?: return
        if (selectedTab.isAllTab) {
            current.tabs.forEachIndexed { index, tab ->
                if (!tab.isAllTab && tab.canLoadMore && !tab.isLoading && !tab.isLoadingMore) {
                    loadTabPage(index, reset = false)
                }
            }
            return
        }

        if (selectedTab.canLoadMore && !selectedTab.isLoading && !selectedTab.isLoadingMore) {
            loadTabPage(current.selectedTabIndex, reset = false)
        }
    }

    private fun updateTab(index: Int, transform: (FolderTab) -> FolderTab) {
        _uiState.update { current ->
            val updatedTabs = current.tabs.toMutableList()
            if (index !in updatedTabs.indices) return@update current
            updatedTabs[index] = transform(updatedTabs[index])

            val allDone = updatedTabs.none { !it.isAllTab && it.isLoading }
            current.copy(
                tabs = updatedTabs,
                isLoading = !allDone,
            )
        }
    }

    private fun loadTabPage(index: Int, reset: Boolean) {
        val currentTab = _uiState.value.tabs.getOrNull(index) ?: return
        val requestedSkip = if (reset) 0 else currentTab.nextSkip ?: return
        val currentSource = currentTab.source
        if (
            currentSource?.isTmdb != true &&
            currentSource?.isTrakt != true &&
            currentTab.manifestUrl == null
        ) return

        updateTab(index) { tab ->
            if (reset) {
                tab.copy(
                    items = emptyList(),
                    isLoading = true,
                    isLoadingMore = false,
                    nextSkip = null,
                    consecutiveDuplicatePages = 0,
                    error = null,
                )
            } else {
                tab.copy(
                    isLoadingMore = true,
                    error = null,
                )
            }
        }

        synchronized(jobsLock) { loadJobs.remove(index)?.cancel() }
        val job = scope.launch {
            var rateLimitRetries = 0
            while (true) {
                val result = runCatching {
                    val source = currentTab.source
                    when {
                        source?.isTmdb == true -> TmdbCollectionSourceResolver.resolve(
                            source = source,
                            page = if (reset) 1 else requestedSkip,
                        )

                        source?.isTrakt == true -> TraktPublicListSourceResolver.resolve(
                            source = source,
                            page = if (reset) 1 else requestedSkip,
                        )

                        else -> fetchCatalogPage(
                            manifestUrl = requireNotNull(currentTab.manifestUrl),
                            type = currentTab.type,
                            catalogId = currentTab.catalogId,
                            genre = currentTab.genre,
                            skip = requestedSkip.takeIf { it > 0 },
                        )
                    }.withUnreleasedFilter()
                }
                val page = result.getOrNull()
                if (page != null) {
                    applyLoadedPage(index, reset, requestedSkip, page)
                    return@launch
                }
                val error = result.exceptionOrNull() ?: return@launch
                if (error is CancellationException) throw error
                when (
                    folderRateLimitDecision(
                        isRateLimited = error.isAddonRateLimited(),
                        retriesSoFar = rateLimitRetries,
                    )
                ) {
                    FolderRateLimitDecision.Retry -> {
                        // A 429 is not an error: keep what is loaded (and the paging position),
                        // wait as the add-on asks and try again.
                        rateLimitRetries++
                        log.w { "Rate limited loading a folder source; retry $rateLimitRetries" }
                        delay(error.addonRateLimitRetryDelayMs())
                    }
                    FolderRateLimitDecision.GiveUpQuietly -> {
                        log.w { "Still rate limited loading a folder source; stopped for now" }
                        val busyMessage = getString(Res.string.collections_folder_rate_limited)
                        updateTab(index) { tab ->
                            tab.copy(
                                isLoading = false,
                                isLoadingMore = false,
                                // Keep the position so scrolling on tries this page again.
                                nextSkip = if (reset) null else requestedSkip,
                                error = busyMessage.takeIf { tab.items.isEmpty() },
                            )
                        }
                        rebuildAllTab()
                        return@launch
                    }
                    FolderRateLimitDecision.Fail -> {
                        log.e(error) { "Failed to load source ${currentTab.catalogId}" }
                        updateTab(index) { tab ->
                            tab.copy(
                                isLoading = false,
                                isLoadingMore = false,
                                nextSkip = if (reset) null else tab.nextSkip,
                                error = error.message,
                            )
                        }
                        rebuildAllTab()
                        return@launch
                    }
                }
            }
        }
        putJob(index, job)
    }

    private fun applyLoadedPage(index: Int, reset: Boolean, requestedSkip: Int, page: CatalogPage) {
        val posterPattern = com.nuvio.app.core.poster.CustomPosterUrlRepository.let { repo ->
            repo.ensureLoaded()
            repo.patternForScreen(com.nuvio.app.core.poster.CustomPosterScreen.COLLECTIONS)
        }
        updateTab(index) { tab ->
            val mergedItems = if (reset) {
                page.items
            } else {
                mergeCatalogItems(tab.items, page.items)
            }.withCustomPosterUrls(posterPattern)
            val supportsPagination = tab.supportsPagination || page.rawItemCount >= CATALOG_PAGE_SIZE
            val loadedNewItems = reset || mergedItems.size > tab.items.size
            val paginationState = nextCatalogPaginationState(
                supportsPagination = supportsPagination,
                requestedSkip = requestedSkip,
                page = page,
                loadedNewItems = loadedNewItems,
                consecutiveDuplicatePages = if (reset) 0 else tab.consecutiveDuplicatePages,
            )
            tab.copy(
                items = mergedItems,
                supportsPagination = supportsPagination,
                isLoading = false,
                isLoadingMore = false,
                nextSkip = paginationState.nextSkip,
                consecutiveDuplicatePages = paginationState.consecutiveDuplicatePages,
                error = null,
            )
        }
        rebuildAllTab()
    }

    private fun rebuildAllTab() {
        val current = _uiState.value
        if (!current.showAllTab) return
        val sourceTabs = current.tabs.filter { !it.isAllTab }

        // Round-robin merge
        val merged = mutableListOf<MetaPreview>()
        val seenKeys = mutableSetOf<String>()
        val iterators = sourceTabs.map { it.items.iterator() }
        var hasMore = true
        while (hasMore) {
            hasMore = false
            for (iterator in iterators) {
                if (iterator.hasNext()) {
                    val item = iterator.next()
                    if (seenKeys.add(item.stableKey())) {
                        merged.add(item)
                    }
                    hasMore = true
                }
            }
        }

        val updatedTabs = current.tabs.toMutableList()
        val allTabIndex = updatedTabs.indexOfFirst { it.isAllTab }
        if (allTabIndex >= 0) {
            val hasInitialLoads = sourceTabs.any { it.isLoading }
            val hasLoadMore = sourceTabs.any { it.isLoadingMore }
            val errorMessage = sourceTabs.firstOrNull { it.error != null }?.error
            updatedTabs[allTabIndex] = updatedTabs[allTabIndex].copy(
                items = merged,
                isLoading = hasInitialLoads,
                isLoadingMore = hasLoadMore,
                error = errorMessage.takeIf { merged.isEmpty() },
            )
        }
        _uiState.value = current.copy(tabs = updatedTabs)
    }

    fun getCatalogSectionsForRows(): List<HomeCatalogSection> {
        val current = _uiState.value
        val folder = current.folder ?: return emptyList()
        val collectionId = activeCollectionId ?: return emptyList()

        return current.tabs.filter { !it.isAllTab && it.items.isNotEmpty() }.mapNotNull { tab ->
            val directSource = tab.source?.let { it.isTmdb || it.isTrakt } == true
            val target = if (directSource) {
                val sourceKey = tab.sourceKey ?: return@mapNotNull null
                CatalogTarget.CollectionSource(
                    collectionId = collectionId,
                    folderId = folder.id,
                    sourceKey = sourceKey,
                    contentType = tab.type,
                    supportsPagination = tab.supportsPagination,
                )
            } else {
                val manifestUrl = tab.manifestUrl ?: return@mapNotNull null
                CatalogTarget.Addon(
                    manifestUrl = manifestUrl,
                    contentType = tab.type,
                    catalogId = tab.catalogId,
                    genre = tab.genre,
                    supportsPagination = tab.supportsPagination,
                )
            }
            HomeCatalogSection(
                key = "folder_${folder.id}_${tab.label}",
                title = tab.label,
                subtitle = tab.typeLabel,
                addonName = "",
                target = target,
                items = tab.items,
                availableItemCount = tab.items.size,
                hasMore = tab.canLoadMore,
            )
        }
    }
}

/** The folder screen ([FolderDetailScreen]). */
object FolderDetailRepository : FolderDetailStore(logTag = "FolderDetailRepository", allowAllTab = true)

/** The service home screen of a `viewMode: "HOME"` collection: one row per source, no "All" tab. */
object ServiceHomeFolderRepository : FolderDetailStore(logTag = "ServiceHomeFolderRepository", allowAllTab = false)

private fun Boolean?.orFalse(): Boolean = this == true

/**
 * Sources of Tivio collections point at `tivio-coll-*` / `tivio-collrow-*` catalogs of the Tivio
 * add-on.
 */
internal fun isTivioCollectionSource(
    source: CollectionCatalogSource,
    folder: CollectionFolder? = null,
): Boolean =
    folder?.isTivioManaged == true ||
        source.addonId == TIVIO_ADDON_MANIFEST_ID ||
        isTivioCollectionCatalogId(source.catalogId)

/**
 * The row title Root set for a source of a Tivio collection (`title` in `sources`), or null when it
 * has none (older backends) or the source is not a Tivio collection source.
 */
internal fun tivioSourceRowTitle(
    source: CollectionSource,
    catalogSource: CollectionCatalogSource,
    folder: CollectionFolder,
): String? =
    source.title
        ?.trim()
        ?.takeIf { it.isNotEmpty() && isTivioCollectionSource(catalogSource, folder) }

internal const val TIVIO_COLLECTION_CATALOG_PREFIX = "tivio-coll-"

/** How long a folder waits for add-on manifests before judging a source it cannot resolve. */
internal const val FOLDER_MANIFEST_WAIT_MS = 10_000L

/** How often a rate-limited (HTTP 429) folder page is asked again before stopping quietly. */
internal const val FOLDER_RATE_LIMIT_MAX_RETRIES = 3

private const val MANIFEST_WAIT_JOB_KEY = -1

internal data class PendingAddonTab(
    val tabIndex: Int,
    val source: CollectionSource,
    val catalogSource: CollectionCatalogSource,
)

internal enum class UnresolvedFolderSourceOutcome {
    /** A `tivio-coll-*` / `tivio-collrow-*` catalog the loaded Tivio manifest no longer lists: empty, no error. */
    EmptyTivioCollection,

    /** Anything else: "add-on not found" error, as before. */
    NotAvailable,
}

/**
 * What a folder shows for an add-on source whose catalog is not in any enabled, loaded manifest
 * (after waiting for the manifests). Only a `tivio-coll-*` / `tivio-collrow-*` catalog that a *loaded* Tivio manifest
 * lacks counts as a finished season (contract "Sammlungen" rule 5). A Tivio manifest that is still
 * loading or failed, a disabled `tivio-row-*`, or any other add-on keeps the error.
 */
internal fun unresolvedFolderSourceOutcome(
    source: CollectionCatalogSource,
    addons: List<ManagedAddon>,
): UnresolvedFolderSourceOutcome {
    if (!isTivioCollectionCatalogId(source.catalogId)) {
        return UnresolvedFolderSourceOutcome.NotAvailable
    }
    val tivioManifest = addons.enabledAddons()
        .firstNotNullOfOrNull { addon -> addon.manifest?.takeIf { it.isTivio } }
        ?: return UnresolvedFolderSourceOutcome.NotAvailable
    val listed = tivioManifest.catalogs.any { it.id == source.catalogId && it.type == source.type }
    return if (listed) {
        UnresolvedFolderSourceOutcome.NotAvailable
    } else {
        UnresolvedFolderSourceOutcome.EmptyTivioCollection
    }
}

/**
 * True once [sources] can be judged: every one resolves to a loaded catalog, or no enabled add-on
 * is still loading its manifest (each one has a manifest or an error).
 */
internal fun folderManifestsSettled(
    addons: List<ManagedAddon>,
    sources: List<CollectionCatalogSource>,
): Boolean {
    if (sources.all { addons.findCollectionCatalog(it) != null }) return true
    val enabled = addons.enabledAddons()
    if (enabled.isEmpty()) return false
    if (addons.hasPendingEnabledManifests()) return false
    return enabled.all { it.manifest != null || it.errorMessage != null }
}

internal enum class FolderRateLimitDecision { Retry, GiveUpQuietly, Fail }

/** A failed folder page: retry a 429 up to [FOLDER_RATE_LIMIT_MAX_RETRIES] times, then stop quietly. */
internal fun folderRateLimitDecision(isRateLimited: Boolean, retriesSoFar: Int): FolderRateLimitDecision =
    when {
        !isRateLimited -> FolderRateLimitDecision.Fail
        retriesSoFar < FOLDER_RATE_LIMIT_MAX_RETRIES -> FolderRateLimitDecision.Retry
        else -> FolderRateLimitDecision.GiveUpQuietly
    }

private fun CatalogPage.withUnreleasedFilter(): CatalogPage {
    if (!HomeCatalogSettingsRepository.snapshot().hideUnreleasedContent) return this
    val filteredItems = items.filterReleasedItems(CurrentDateProvider.todayIsoDate())
    return if (filteredItems.size == items.size) this else copy(items = filteredItems)
}

private fun tmdbCatalogId(source: CollectionSource): String =
    buildString {
        append("tmdb_")
        append(source.tmdbSourceType?.lowercase().orEmpty())
        source.tmdbId?.let {
            append("_")
            append(it)
        }
        append("_")
        append(source.mediaType?.lowercase().orEmpty())
    }

private fun traktCatalogId(source: CollectionSource): String =
    listOf(
        "trakt",
        "list",
        source.traktListId?.toString().orEmpty(),
        source.mediaType?.lowercase().orEmpty(),
        TraktListSort.normalize(source.sortBy),
        TraktSortHow.normalize(source.sortHow),
    ).joinToString("_")

/**
 * A folder tab's label: the catalog name and its genre, followed by the type when "Show catalog
 * type" is on. [withType] formats it like a home row title ("Popular · Drama - Movies"), as NuvioTV
 * does in folders.
 */
internal fun folderCatalogTabLabel(
    catalogName: String,
    typeLabel: String,
    genre: String?,
    showCatalogType: Boolean,
    withType: (name: String, type: String) -> String,
): String {
    val name = if (genre != null) "$catalogName · $genre" else catalogName
    return if (showCatalogType && typeLabel.isNotBlank()) withType(name, typeLabel) else name
}
