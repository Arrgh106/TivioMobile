package com.nuvio.app.features.collection

import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.stableKey

/*
 * Pure logic of the service home page: a folder of a `viewMode: "HOME"` collection shown like Home
 * (hero, Continue Watching, the collection's tile row, one row per folder source).
 */

/** How many titles of each row the service home hero takes, and how many pages it has at most. */
internal const val SERVICE_HOME_HERO_ITEMS_PER_ROW = 3
internal const val SERVICE_HOME_HERO_MAX_ITEMS = 8

/**
 * The title of a service home row: the `title` Root set on the source; without one (older
 * backends) the folder title for Tivio sources; otherwise the tab's own label.
 */
internal fun serviceHomeRowTitle(tab: FolderTab, folder: CollectionFolder): String {
    tab.source?.title?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    val catalogSource = tab.source?.addonCatalogSource()
    if (catalogSource != null && isTivioCollectionSource(catalogSource, folder)) {
        return folder.title
    }
    return tab.label.ifBlank { folder.title }
}

/**
 * The rows of the service home page, one per source tab of [tabs] in Root's order. A row without
 * titles (still loading, empty or failed) is left out; the "All" tab is never a row.
 */
internal fun serviceHomeSections(
    tabs: List<FolderTab>,
    folder: CollectionFolder,
    collectionId: String,
): List<HomeCatalogSection> =
    tabs.withIndex()
        .filter { (_, tab) -> !tab.isAllTab && tab.items.isNotEmpty() }
        .mapNotNull { (index, tab) ->
            val directSource = tab.source?.let { it.isTmdb || it.isTrakt } == true
            val target = if (directSource) {
                CatalogTarget.CollectionSource(
                    collectionId = collectionId,
                    folderId = folder.id,
                    sourceKey = tab.sourceKey ?: return@mapNotNull null,
                    contentType = tab.type,
                    supportsPagination = tab.supportsPagination,
                )
            } else {
                CatalogTarget.Addon(
                    manifestUrl = tab.manifestUrl ?: return@mapNotNull null,
                    contentType = tab.type,
                    catalogId = tab.catalogId,
                    genre = tab.genre,
                    supportsPagination = tab.supportsPagination,
                )
            }
            HomeCatalogSection(
                key = "service_home_${folder.id}_${index}_${tab.type}_${tab.catalogId}",
                title = serviceHomeRowTitle(tab, folder),
                subtitle = tab.typeLabel,
                addonName = "",
                target = target,
                items = tab.items,
                availableItemCount = tab.items.size,
                hasMore = tab.canLoadMore,
            )
        }

/**
 * The hero of the service home page: the first [perRow] titles of each row, interleaved (first of
 * every row, then second of every row, ...), without duplicates, at most [maxItems].
 */
internal fun selectServiceHomeHeroItems(
    rows: List<List<MetaPreview>>,
    perRow: Int = SERVICE_HOME_HERO_ITEMS_PER_ROW,
    maxItems: Int = SERVICE_HOME_HERO_MAX_ITEMS,
): List<MetaPreview> {
    if (perRow <= 0 || maxItems <= 0) return emptyList()
    val heads = rows.map { row -> row.take(perRow) }
    val seen = mutableSetOf<String>()
    val result = mutableListOf<MetaPreview>()
    for (position in 0 until perRow) {
        for (row in heads) {
            val item = row.getOrNull(position) ?: continue
            if (seen.add(item.stableKey())) {
                result += item
                if (result.size == maxItems) return result
            }
        }
    }
    return result
}

/**
 * The folder the service home page shows: [requestedFolderId] when the collection still has it,
 * otherwise its first folder (the server may have removed the folder meanwhile).
 */
internal fun resolveServiceHomeFolder(collection: Collection, requestedFolderId: String): CollectionFolder? =
    collection.folders.firstOrNull { it.id == requestedFolderId } ?: collection.folders.firstOrNull()
