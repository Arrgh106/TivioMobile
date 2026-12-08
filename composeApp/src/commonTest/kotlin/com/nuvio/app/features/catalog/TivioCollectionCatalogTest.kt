package com.nuvio.app.features.catalog

import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonExtraProperty
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.TIVIO_ADDON_MANIFEST_ID
import com.nuvio.app.features.collection.CollectionCatalogSource
import com.nuvio.app.features.collection.UnresolvedFolderSourceOutcome
import com.nuvio.app.features.collection.unresolvedFolderSourceOutcome
import com.nuvio.app.features.home.isHomeRowCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TivioCollectionCatalogTest {
    @Test
    fun collectionCatalogsAreRecognisedByTheirPrefix() {
        assertTrue(isTivioCollectionCatalogId("tivio-coll-0b6f"))
        assertTrue(isTivioCollectionCatalogId("tivio-collrow-6f1c"))
        assertFalse(isTivioCollectionCatalogId("tivio-row-movie-trending"))
        assertFalse(isTivioCollectionCatalogId(TIVIO_SEARCH_CATALOG_ID))
        assertFalse(isTivioCollectionCatalogId("popular"))
    }

    @Test
    fun collectionRowsFollowTheTivioPagingRules() {
        assertTrue(isTivioPagedCatalogId("tivio-collrow-6f1c"))
        assertEquals(100, nextCatalogSkip("tivio-collrow-6f1c", requestedSkip = 0, rawItemCount = 100))
        assertEquals(237, nextCatalogSkip("tivio-collrow-6f1c", requestedSkip = 137, rawItemCount = 100))
        // A short page is the last one: no extra request (collections hold at most 300 titles).
        assertNull(nextCatalogSkip("tivio-collrow-6f1c", requestedSkip = 200, rawItemCount = 100 - 1))
        assertNull(nextCatalogSkip("tivio-collrow-6f1c", requestedSkip = 0, rawItemCount = 0))
    }

    @Test
    fun collectionCatalogsAreNeverHomeRows() {
        assertFalse(AddonCatalog(type = "movie", id = "tivio-coll-0b6f", name = "Weihnachtsfilme").isHomeRowCatalog())
        assertFalse(AddonCatalog(type = "series", id = "tivio-collrow-6f1c", name = "Serien").isHomeRowCatalog())
        assertTrue(AddonCatalog(type = "movie", id = "tivio-row-movie-trending", name = "Im Trend").isHomeRowCatalog())
        assertTrue(AddonCatalog(type = "movie", id = "popular", name = "Popular").isHomeRowCatalog())
        // Unchanged: catalogs with a required extra are no Home rows either.
        assertFalse(
            AddonCatalog(
                type = "movie",
                id = "by-genre",
                name = "Genre",
                extra = listOf(AddonExtraProperty(name = "genre", isRequired = true)),
            ).isHomeRowCatalog(),
        )
    }

    @Test
    fun missingCollectionRowCatalogIsAnEmptyRowOnlyWithALoadedTivioManifest() {
        val source = CollectionCatalogSource(
            addonId = "org.tivio.sources",
            type = "movie",
            catalogId = "tivio-collrow-6f1c",
        )
        // No Tivio manifest loaded: keep the error, as for tivio-coll- catalogs.
        assertEquals(UnresolvedFolderSourceOutcome.NotAvailable, unresolvedFolderSourceOutcome(source, emptyList()))

        val loadedTivio = ManagedAddon(
            manifestUrl = "https://addon.example/tivio/manifest.json",
            manifest = AddonManifest(
                id = TIVIO_ADDON_MANIFEST_ID,
                name = "Tivio",
                description = "",
                version = "1",
                resources = emptyList(),
                types = listOf("movie"),
                catalogs = listOf(AddonCatalog("movie", "tivio-row-movie-trending", "Trend")),
                transportUrl = "https://addon.example/tivio",
            ),
        )
        // The loaded manifest no longer lists the row: an empty row (hidden), no error.
        assertEquals(
            UnresolvedFolderSourceOutcome.EmptyTivioCollection,
            unresolvedFolderSourceOutcome(source, listOf(loadedTivio)),
        )
    }
}
