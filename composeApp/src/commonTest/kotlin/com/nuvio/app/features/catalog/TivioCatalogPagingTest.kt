package com.nuvio.app.features.catalog

import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonExtraProperty
import com.nuvio.app.features.addons.AddonHttpException
import com.nuvio.app.features.home.HomeCatalogParser
import com.nuvio.app.features.home.MetaPreview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TivioCatalogPagingTest {
    @Test
    fun tivioRowFullPageContinuesAtRawCount() {
        assertEquals(100, nextCatalogSkip("tivio-row-movie-trending", requestedSkip = 0, rawItemCount = 100))
        assertEquals(200, nextCatalogSkip("tivio-row-movie-trending", requestedSkip = 100, rawItemCount = 100))
    }

    @Test
    fun tivioSkipIsPositionalForAnyValue() {
        // Any skip is valid (not only multiples of 100): the next page starts right after this one.
        assertEquals(137, nextCatalogSkip("tivio-coll-0b6f", requestedSkip = 37, rawItemCount = 100))
    }

    @Test
    fun tivioShortPageIsTheLastPage() {
        assertNull(nextCatalogSkip("tivio-row-movie-trending", requestedSkip = 100, rawItemCount = 99))
        assertNull(nextCatalogSkip("tivio-coll-0b6f", requestedSkip = 0, rawItemCount = 12))
        assertNull(nextCatalogSkip("tivio-row-movie-trending", requestedSkip = 0, rawItemCount = 0))
    }

    @Test
    fun tivioSearchIsNeverPaged() {
        assertNull(nextCatalogSkip(TIVIO_SEARCH_CATALOG_ID, requestedSkip = 0, rawItemCount = 20))
        assertNull(nextCatalogSkip(TIVIO_SEARCH_CATALOG_ID, requestedSkip = 0, rawItemCount = 100))
    }

    @Test
    fun otherAddonsKeepTheOldRule() {
        // Foreign add-ons use other page sizes: only an empty page ends the list.
        assertEquals(17, nextCatalogSkip("top", requestedSkip = 0, rawItemCount = 17))
        assertEquals(53, nextCatalogSkip("top", requestedSkip = 36, rawItemCount = 17))
        assertNull(nextCatalogSkip("top", requestedSkip = 53, rawItemCount = 0))
    }

    @Test
    fun skipCountsRawItemsNotFilteredItems() {
        // 100 raw metas where 3 are invalid and dropped by the parser: skip still advances by 100.
        val metas = (1..100).joinToString(",") { index ->
            if (index <= 3) """{"id":"tt$index","type":"movie"}""" else """{"id":"tt$index","type":"movie","name":"M$index"}"""
        }
        val parsed = HomeCatalogParser.parseCatalogResponse("""{"metas":[$metas]}""")
        assertEquals(97, parsed.items.size)
        assertEquals(100, parsed.rawItemCount)
        assertEquals(100, nextCatalogSkip("tivio-row-x", requestedSkip = 0, rawItemCount = parsed.rawItemCount))
    }

    @Test
    fun emptyCatalogListIsAValidEmptyPage() {
        val parsed = HomeCatalogParser.parseCatalogResponse("""{"metas":[]}""")
        assertTrue(parsed.items.isEmpty())
        assertEquals(0, parsed.rawItemCount)
        assertNull(nextCatalogSkip("tivio-row-x", requestedSkip = 0, rawItemCount = parsed.rawItemCount))
    }

    @Test
    fun pagingMergeDropsDuplicates() {
        val first = listOf(meta("tt1"), meta("tt2"))
        val second = listOf(meta("tt2"), meta("tt3"), meta("tmdb:9"))
        val merged = mergeCatalogItems(first, second)
        assertEquals(listOf("tt1", "tt2", "tt3", "tmdb:9"), merged.map { it.id })
        // Same id with another type is a different title.
        val withSeries = mergeCatalogItems(merged, listOf(meta("tt1", type = "series")))
        assertEquals(5, withSeries.size)
    }

    @Test
    fun genrePickerOnlyWhenOfferedWithOptions() {
        val noGenre = AddonCatalog(type = "movie", id = "tivio-row-now", name = "Now", extra = listOf(AddonExtraProperty("skip")))
        val genreWithoutOptions = AddonCatalog(
            type = "movie",
            id = "tivio-row-trending",
            name = "Trending",
            extra = listOf(AddonExtraProperty("skip"), AddonExtraProperty("genre")),
        )
        val genreWithOptions = AddonCatalog(
            type = "movie",
            id = "tivio-row-trending",
            name = "Trending",
            extra = listOf(AddonExtraProperty("skip"), AddonExtraProperty("genre", options = listOf("Action", "Drama"))),
        )
        assertTrue(noGenre.genrePickerOptions().isEmpty())
        assertTrue(genreWithoutOptions.genrePickerOptions().isEmpty())
        assertEquals(listOf("Action", "Drama"), genreWithOptions.genrePickerOptions())
    }

    @Test
    fun genreIsSentOnlyWhenOffered() {
        assertNull(resolveCatalogGenre(options = emptyList(), genreRequired = false, requested = "Action"))
        assertNull(resolveCatalogGenre(options = listOf("Action"), genreRequired = false, requested = "Horror"))
        assertNull(resolveCatalogGenre(options = listOf("Action"), genreRequired = false, requested = null))
        assertEquals("Action", resolveCatalogGenre(options = listOf("Action", "Drama"), genreRequired = false, requested = "Action"))
        assertEquals("Action", resolveCatalogGenre(options = listOf("Action", "Drama"), genreRequired = true, requested = null))
    }

    @Test
    fun genreUrlIsItsOwnList() {
        val url = buildCatalogUrl(
            manifestUrl = "https://example.org/addon/key/manifest.json",
            type = "movie",
            catalogId = "tivio-row-trending",
            genre = "Science Fiction",
            search = null,
            skip = 100,
        )
        assertTrue(url.contains("genre=Science%20Fiction&skip=100"), url)
    }

    @Test
    fun finalRateLimitIsRecognised() {
        val limited = AddonHttpException(status = 429, retryAfterSeconds = 12)
        assertTrue(limited.isAddonRateLimited())
        assertTrue(IllegalStateException("wrapped", limited).isAddonRateLimited())
        assertFalse(AddonHttpException(status = 500, retryAfterSeconds = null).isAddonRateLimited())
        assertFalse(IllegalStateException("boom").isAddonRateLimited())
        assertEquals(12_000L, limited.addonRateLimitRetryDelayMs())
        assertEquals(30_000L, AddonHttpException(status = 429, retryAfterSeconds = 600).addonRateLimitRetryDelayMs())
        assertEquals(5_000L, AddonHttpException(status = 429, retryAfterSeconds = null).addonRateLimitRetryDelayMs())
    }

    private fun meta(id: String, type: String = "movie") = MetaPreview(id = id, type = type, name = id)
}
