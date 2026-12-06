package com.nuvio.app.features.home

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HomeTivioOrderingTest {
    private val tivioTrending = "org.tivio.sources:movie:tivio-row-movie-trending"
    private val tivioNowPlaying = "org.tivio.sources:movie:tivio-row-movie-now-playing"
    private val tivioFolder = "org.tivio.sources:movie:tivio-coll-0b6f"
    private val foreignPopular = "other.addon:movie:popular"
    private val tivioCollection = "collection_tivio-9d3c"
    private val tivioCollection2 = "collection_tivio-1a2b"
    private val userCollection = "collection_favorites"
    private val userCollection2 = "collection_kids"

    @Test
    fun managedKeysAreRecognised() {
        assertTrue(isTivioManagedHomeKey(tivioTrending))
        assertTrue(isTivioManagedHomeKey(tivioCollection))
        assertFalse(isTivioManagedHomeKey(foreignPopular))
        assertFalse(isTivioManagedHomeKey(userCollection))
        assertFalse(isTivioManagedHomeKey("collection_mytivio-list"))
    }

    @Test
    fun tivioRowsKeepManifestOrderWhateverTheStoredOrder() {
        val order = orderHomeSettingsKeys(
            catalogKeys = listOf(tivioTrending, tivioNowPlaying, tivioFolder),
            collectionKeys = emptyList(),
            // The user once reversed the rows: ignored for Tivio rows.
            storedOrder = mapOf(tivioTrending to 2, tivioNowPlaying to 1, tivioFolder to 0),
        )
        assertEquals(listOf(tivioTrending, tivioNowPlaying, tivioFolder), order)
    }

    @Test
    fun tivioCollectionsThenTivioRowsThenUserItemsInUserOrder() {
        val order = orderHomeSettingsKeys(
            catalogKeys = listOf(tivioTrending, tivioNowPlaying, foreignPopular),
            collectionKeys = listOf(tivioCollection, tivioCollection2, userCollection, userCollection2),
            storedOrder = mapOf(
                userCollection2 to 0,
                userCollection to 1,
                tivioCollection2 to 2,
                foreignPopular to 3,
                tivioTrending to 4,
                tivioNowPlaying to 5,
                tivioCollection to 6,
            ),
        )
        assertEquals(
            listOf(
                tivioCollection,
                tivioCollection2,
                tivioTrending,
                tivioNowPlaying,
                userCollection2,
                userCollection,
                foreignPopular,
            ),
            order,
        )
    }

    @Test
    fun newManifestRowsAppearInManifestPosition() {
        val order = orderHomeSettingsKeys(
            catalogKeys = listOf(tivioNowPlaying, tivioTrending),
            collectionKeys = listOf(userCollection),
            storedOrder = mapOf(tivioTrending to 0, userCollection to 1),
        )
        assertEquals(listOf(tivioNowPlaying, tivioTrending, userCollection), order)
    }

    @Test
    fun userItemsWithoutStoredOrderFallBackToDefaultPosition() {
        val order = orderHomeSettingsKeys(
            catalogKeys = listOf(foreignPopular),
            collectionKeys = listOf(userCollection),
            storedOrder = emptyMap(),
        )
        assertEquals(listOf(foreignPopular, userCollection), order)
    }

    @Test
    fun managedEntriesCannotBeMovedAndUserEntriesCannotEnterTheBlock() {
        val ordered = listOf(tivioCollection, tivioTrending, userCollection, userCollection2)
        assertNull(moveHomeSettingsKey(ordered, fromIndex = 1, toIndex = 3))
        assertNull(moveHomeSettingsKey(ordered, fromIndex = 2, toIndex = 1))
        assertNull(moveHomeSettingsKey(ordered, fromIndex = 2, toIndex = 2))
        assertNull(moveHomeSettingsKey(ordered, fromIndex = 2, toIndex = 9))
        assertEquals(
            listOf(tivioCollection, tivioTrending, userCollection2, userCollection),
            moveHomeSettingsKey(ordered, fromIndex = 2, toIndex = 3),
        )
    }
}
