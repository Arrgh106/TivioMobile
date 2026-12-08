package com.nuvio.app.features.catalog

import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonExtraProperty
import com.nuvio.app.features.addons.AddonHttpException
import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.fetchAddonResponseText
import com.nuvio.app.features.home.HomeCatalogParser
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.stableKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

const val CATALOG_PAGE_SIZE = 100
private const val DUPLICATE_CATALOG_PAGE_ADVANCE_LIMIT = 3

/** Tivio row catalogs (`tivio-row-<row id>`): positional pages of exactly [CATALOG_PAGE_SIZE] titles. */
const val TIVIO_ROW_CATALOG_PREFIX = "tivio-row-"

/** Tivio collection folder catalogs (`tivio-coll-<folder uuid>`): same paging rules as rows. */
const val TIVIO_COLLECTION_CATALOG_PREFIX = "tivio-coll-"

/** Tivio collection row catalogs (`tivio-collrow-<row uuid>`), one per folder row: same paging rules. */
const val TIVIO_COLLECTION_ROW_CATALOG_PREFIX = "tivio-collrow-"

/**
 * Common prefix of every catalog that belongs to a Tivio collection (`tivio-coll-` and
 * `tivio-collrow-`). Such catalogs stay in the manifest for other Stremio apps, but this app shows
 * them only through their collection, never as Home rows or Discover sources.
 */
const val TIVIO_COLLECTION_CATALOG_FAMILY_PREFIX = "tivio-coll"

/** Tivio search catalog (one per type): TMDB's best 20 hits, never paged. */
const val TIVIO_SEARCH_CATALOG_ID = "tivio-search"

/** Shortest / longest pause before a rate-limited (final 429) catalog request is tried again. */
private const val CATALOG_RATE_LIMIT_MIN_RETRY_MS = 5_000L
private const val CATALOG_RATE_LIMIT_MAX_RETRY_MS = 30_000L

/**
 * Whether [catalogId] follows the Tivio paging contract: a page is exactly the titles
 * `[skip, skip + 100)` of a positional list, and a page with fewer than 100 titles is the last one.
 */
fun isTivioPagedCatalogId(catalogId: String): Boolean =
    catalogId.startsWith(TIVIO_ROW_CATALOG_PREFIX) || isTivioCollectionCatalogId(catalogId)

/**
 * Whether [catalogId] belongs to a Tivio collection (`tivio-coll-…` or `tivio-collrow-…`). These
 * catalogs are never shown as their own Home row or offered as a Discover source.
 */
fun isTivioCollectionCatalogId(catalogId: String): Boolean =
    catalogId.startsWith(TIVIO_COLLECTION_CATALOG_FAMILY_PREFIX)

/** Whether [catalogId] is Tivio's search catalog, which is never paged. */
fun isTivioSearchCatalogId(catalogId: String): Boolean = catalogId == TIVIO_SEARCH_CATALOG_ID

/**
 * The `skip` of the page after the one requested with [requestedSkip], or null when there is none.
 *
 * `skip` is positional: it counts the raw titles the add-on returned ([rawItemCount], before any
 * app-side filtering such as hiding unreleased titles), never the titles the app shows.
 * - Tivio rows and folders ([isTivioPagedCatalogId]): a page shorter than [CATALOG_PAGE_SIZE] is the
 *   last one, so no extra (empty) request is made.
 * - Tivio search ([isTivioSearchCatalogId]): never paged.
 * - Other add-ons keep the old rule: only an empty page ends the list.
 */
fun nextCatalogSkip(
    catalogId: String,
    requestedSkip: Int,
    rawItemCount: Int,
): Int? = when {
    rawItemCount <= 0 -> null
    isTivioSearchCatalogId(catalogId) -> null
    isTivioPagedCatalogId(catalogId) && rawItemCount < CATALOG_PAGE_SIZE -> null
    else -> requestedSkip.coerceAtLeast(0) + rawItemCount
}

/** True when this failure is a final HTTP 429 from an add-on (after the built-in retries). */
fun Throwable.isAddonRateLimited(): Boolean {
    var current: Throwable? = this
    var depth = 0
    while (current != null && depth < 8) {
        if (current is AddonHttpException && current.isRateLimited) return true
        current = current.cause
        depth++
    }
    return false
}

/** How long to wait before trying a rate-limited catalog request again (honours `Retry-After`). */
fun Throwable.addonRateLimitRetryDelayMs(): Long {
    var current: Throwable? = this
    var depth = 0
    while (current != null && depth < 8) {
        if (current is AddonHttpException && current.isRateLimited) {
            val seconds = current.retryAfterSeconds ?: 0L
            return (seconds * 1_000L).coerceIn(CATALOG_RATE_LIMIT_MIN_RETRY_MS, CATALOG_RATE_LIMIT_MAX_RETRY_MS)
        }
        current = current.cause
        depth++
    }
    return CATALOG_RATE_LIMIT_MIN_RETRY_MS
}

data class CatalogPage(
    val items: List<MetaPreview>,
    val rawItemCount: Int,
    val nextSkip: Int?,
)

data class CatalogPaginationState(
    val nextSkip: Int?,
    val consecutiveDuplicatePages: Int = 0,
)

private val inflightMutex = Mutex()
private val inflightRequestScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
private val inflightRequests = mutableMapOf<CatalogFetchKey, CompletableDeferred<String>>()

private suspend fun deduplicatedHttpGetText(
    url: String,
    forceRefresh: Boolean,
): String {
    val requestKey = CatalogFetchKey(
        url = url,
        forceRefresh = forceRefresh,
    )
    val deferred = inflightMutex.withLock {
        inflightRequests[requestKey] ?: CompletableDeferred<String>().also { created ->
            inflightRequests[requestKey] = created
            inflightRequestScope.launch {
                try {
                    created.complete(
                        fetchAddonResponseText(
                            url = url,
                            forceRefresh = forceRefresh,
                        ),
                    )
                } catch (error: Throwable) {
                    created.completeExceptionally(error)
                } finally {
                    inflightMutex.withLock {
                        if (inflightRequests[requestKey] === created) {
                            inflightRequests.remove(requestKey)
                        }
                    }
                }
            }
        }
    }

    return deferred.await()
}

suspend fun fetchCatalogPage(
    manifestUrl: String,
    type: String,
    catalogId: String,
    genre: String? = null,
    search: String? = null,
    skip: Int? = null,
    maxItems: Int? = null,
    forceRefresh: Boolean = false,
): CatalogPage {
    val url = buildCatalogUrl(
        manifestUrl = manifestUrl,
        type = type,
        catalogId = catalogId,
        genre = genre,
        search = search,
        skip = skip,
    )
    val payload = deduplicatedHttpGetText(
        url = url,
        forceRefresh = forceRefresh,
    )
    val parsed = HomeCatalogParser.parseCatalogResponse(
        payload = payload,
        maxItems = maxItems,
    )
    val nextSkip = nextCatalogSkip(
        catalogId = catalogId,
        requestedSkip = skip ?: 0,
        rawItemCount = parsed.rawItemCount,
    )
    return CatalogPage(
        items = parsed.items,
        rawItemCount = parsed.rawItemCount,
        nextSkip = nextSkip,
    )
}

private data class CatalogFetchKey(
    val url: String,
    val forceRefresh: Boolean,
)

fun AddonCatalog.supportsPagination(): Boolean =
    extra.any { property -> property.name.equals("skip", ignoreCase = true) }

/** The catalog's `genre` extra, if its manifest entry offers one. */
fun AddonCatalog.genreExtraOrNull(): AddonExtraProperty? =
    extra.firstOrNull { property -> property.name.equals("genre", ignoreCase = true) }

/**
 * The genres a picker may offer for this catalog. Empty when the catalog does not offer `genre`, and
 * also when it offers `genre` without `options` (the contract allows that while TMDB is unavailable):
 * without a list there is nothing to choose from, so no picker is shown and no `genre` is sent.
 */
fun AddonCatalog.genrePickerOptions(): List<String> =
    genreExtraOrNull()?.options.orEmpty().filter { it.isNotBlank() }.distinct()

/**
 * The `genre` value to send for a request, or null to send none. A genre is sent only when the
 * catalog's manifest entry offers it with [options] that contain the [requested] value; when the
 * extra is required, the first option is used as a fallback.
 */
fun resolveCatalogGenre(
    options: List<String>,
    genreRequired: Boolean,
    requested: String?,
): String? = when {
    options.isEmpty() -> null
    requested != null && requested in options -> requested
    genreRequired -> options.first()
    else -> null
}

fun nextCatalogPaginationState(
    supportsPagination: Boolean,
    requestedSkip: Int,
    page: CatalogPage,
    loadedNewItems: Boolean,
    consecutiveDuplicatePages: Int,
): CatalogPaginationState {
    if (!supportsPagination || page.rawItemCount <= 0 || page.nextSkip == null) {
        return CatalogPaginationState(nextSkip = null)
    }
    if (loadedNewItems) {
        return CatalogPaginationState(nextSkip = page.nextSkip)
    }

    val duplicatePages = consecutiveDuplicatePages + 1
    val advancedSkip = if (page.nextSkip > requestedSkip) {
        page.nextSkip
    } else {
        requestedSkip + page.rawItemCount.coerceAtLeast(1)
    }
    return if (duplicatePages < DUPLICATE_CATALOG_PAGE_ADVANCE_LIMIT && advancedSkip > requestedSkip) {
        CatalogPaginationState(
            nextSkip = advancedSkip,
            consecutiveDuplicatePages = duplicatePages,
        )
    } else {
        CatalogPaginationState(
            nextSkip = null,
            consecutiveDuplicatePages = duplicatePages,
        )
    }
}

fun mergeCatalogItems(
    existing: List<MetaPreview>,
    incoming: List<MetaPreview>,
): List<MetaPreview> {
    if (incoming.isEmpty()) return existing
    val seen = existing.mapTo(mutableSetOf()) { item -> item.stableKey() }
    return buildList(existing.size + incoming.size) {
        addAll(existing)
        incoming.forEach { item ->
            val key = item.stableKey()
            if (seen.add(key)) {
                add(item)
            }
        }
    }
}

fun dedupeCatalogItems(items: List<MetaPreview>): List<MetaPreview> {
    if (items.size < 2) return items
    val seen = mutableSetOf<String>()
    return buildList(items.size) {
        items.forEach { item ->
            if (seen.add(item.stableKey())) {
                add(item)
            }
        }
    }
}

internal fun buildCatalogUrl(
    manifestUrl: String,
    type: String,
    catalogId: String,
    genre: String?,
    search: String?,
    skip: Int?,
): String {
    val extraParts = buildList {
        if (!search.isNullOrBlank()) add("search=${search.encodeCatalogExtra()}")
        if (!genre.isNullOrBlank()) add("genre=${genre.encodeCatalogExtra()}")
        if (skip != null && skip > 0) add("skip=$skip")
    }

    return buildAddonResourceUrl(
        manifestUrl = manifestUrl,
        resource = "catalog",
        type = type,
        id = catalogId,
        extraPathSegment = extraParts.joinToString(separator = "&").ifBlank { null },
    )
}

private fun String.encodeCatalogExtra(): String =
    buildString {
        encodeToByteArray().forEach { byte ->
            val value = byte.toInt() and 0xFF
            val char = value.toChar()
            if (
                char in 'a'..'z' ||
                char in 'A'..'Z' ||
                char in '0'..'9' ||
                char == '-' ||
                char == '_' ||
                char == '.' ||
                char == '~'
            ) {
                append(char)
            } else {
                append('%')
                append(HEX[value shr 4])
                append(HEX[value and 0x0F])
            }
        }
    }

private val HEX = "0123456789ABCDEF"
