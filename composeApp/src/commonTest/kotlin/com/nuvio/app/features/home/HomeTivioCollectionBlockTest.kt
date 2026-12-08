package com.nuvio.app.features.home

import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.collection.decodeCollections
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** The Tivio collections block on Home: Root's order, above the Tivio rows, no tivio-coll rows. */
class HomeTivioCollectionBlockTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun collection(id: String, viewMode: String = "TABBED_GRID") =
        """{"id":"$id","title":"$id","viewMode":"$viewMode",""" +
            """"folders":[{"id":"$id-folder","title":"Folder","sources":[]}]}"""

    @Test
    fun tivioCollectionsKeepRootsOrderAboveTivioRowsAndUserItems() {
        val raw = json.parseToJsonElement(
            "[" + listOf(
                collection("favorites"),
                collection("tivio-services", viewMode = "HOME"),
                collection("tivio-christmas"),
            ).joinToString(",") + "]",
        )
        val collections = assertNotNull(decodeCollections(json, raw)).list
        val collectionKeys = visibleCollectionsWithUniqueIds(collections).map { "collection_${it.id}" }

        val manifestCatalogs = listOf(
            AddonCatalog("movie", "tivio-row-movie-trending", "Im Trend"),
            AddonCatalog("movie", "tivio-coll-0b6f", "Weihnachtsfilme"),
            AddonCatalog("series", "tivio-collrow-6f1c", "Serien"),
            AddonCatalog("series", "tivio-row-series-popular", "Beliebt"),
        )
        val catalogKeys = manifestCatalogs
            .filter(AddonCatalog::isHomeRowCatalog)
            .map { "org.tivio.sources:${it.type}:${it.id}" }

        val order = orderHomeSettingsKeys(
            catalogKeys = catalogKeys,
            collectionKeys = collectionKeys,
            storedOrder = mapOf("collection_favorites" to 0),
        )

        assertEquals(
            listOf(
                "collection_tivio-services",
                "collection_tivio-christmas",
                "org.tivio.sources:movie:tivio-row-movie-trending",
                "org.tivio.sources:series:tivio-row-series-popular",
                "collection_favorites",
            ),
            order,
        )
    }
}
