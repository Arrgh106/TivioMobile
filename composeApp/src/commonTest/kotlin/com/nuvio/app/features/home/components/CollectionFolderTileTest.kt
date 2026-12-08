package com.nuvio.app.features.home.components

import com.nuvio.app.features.collection.CollectionFolder
import com.nuvio.app.features.home.PosterShape
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CollectionFolderTileTest {
    private fun folder(tileShape: String) = CollectionFolder(id = "tivio-f", title = "Netflix", tileShape = tileShape)

    @Test
    fun tivioTilesUseRootsShape() {
        assertEquals(PosterShape.Landscape, collectionFolderTileShape(folder("LANDSCAPE"), true, false))
        assertEquals(PosterShape.Poster, collectionFolderTileShape(folder("POSTER"), true, false))
        // Older backends: no tileShape means the model default "poster".
        assertEquals(
            PosterShape.Poster,
            collectionFolderTileShape(CollectionFolder(id = "tivio-f", title = "A"), true, false),
        )
        // Unknown values fall back to POSTER.
        assertEquals(PosterShape.Poster, collectionFolderTileShape(folder("HEXAGON"), true, false))
    }

    @Test
    fun globalLandscapeModeChangesOnlyUserTiles() {
        assertEquals(PosterShape.Poster, collectionFolderTileShape(folder("POSTER"), true, true))
        assertEquals(PosterShape.Landscape, collectionFolderTileShape(folder("POSTER"), false, true))
        assertEquals(PosterShape.Square, collectionFolderTileShape(folder("square"), false, false))
    }

    @Test
    fun tivioTilesWithoutCoverShowTheTitleNotInitials() {
        assertEquals(CollectionFolderTileContent.Image, collectionFolderTileContent("https://x/logo.png", null, true))
        assertEquals(CollectionFolderTileContent.Title, collectionFolderTileContent(null, null, true))
        assertEquals(CollectionFolderTileContent.Title, collectionFolderTileContent(" ", null, true))
        assertEquals(CollectionFolderTileContent.Initials, collectionFolderTileContent(null, null, false))
        assertEquals(CollectionFolderTileContent.Emoji, collectionFolderTileContent(null, "🎄", false))
    }

    @Test
    fun tileColourParsesHexInAnyCase() {
        assertEquals(0xFFE50914L, parseTileColorArgb("#E50914"))
        assertEquals(0xFFE50914L, parseTileColorArgb("#e50914"))
        assertEquals(0xFF00A8E1L, parseTileColorArgb(" #00a8E1 "))
        assertEquals(0xFF000000L, parseTileColorArgb("#000000"))
    }

    @Test
    fun invalidOrMissingTileColourMeansTheNeutralTile() {
        listOf(null, "", "E50914", "#E5091", "#E509144", "#GG0914", "#E50914FF", "red", "#fff").forEach { raw ->
            assertNull(parseTileColorArgb(raw), "should reject $raw")
        }
    }

    @Test
    fun titleTextContrastsWithTheTileColour() {
        assertFalse(tileUsesDarkText(0xFF000000L)) // black tile: white text
        assertTrue(tileUsesDarkText(0xFFFFFFFFL)) // white tile: black text
        assertFalse(tileUsesDarkText(0xFFE50914L)) // Netflix red: white text
        assertFalse(tileUsesDarkText(0xFF0F1B4CL)) // dark blue: white text
        assertTrue(tileUsesDarkText(0xFFFFD400L)) // yellow: black text
        assertTrue(tileUsesDarkText(0xFF00A8E1L)) // light blue: black text
    }

    @Test
    fun imagesWithTheTilesAspectRatioFillTheTile() {
        assertTrue(tivioTileImageFillsTile(1920, 1080, PosterShape.Landscape))
        assertTrue(tivioTileImageFillsTile(1280, 760, PosterShape.Landscape)) // within 6 %
        assertTrue(tivioTileImageFillsTile(1000, 1500, PosterShape.Poster))
        assertTrue(tivioTileImageFillsTile(680, 1000, PosterShape.Poster))
        assertTrue(tivioTileImageFillsTile(500, 500, PosterShape.Square))
    }

    @Test
    fun logosAndOtherShapesAreDrawnWholeWithAMargin() {
        assertFalse(tivioTileImageFillsTile(500, 150, PosterShape.Landscape)) // wide logo
        assertFalse(tivioTileImageFillsTile(512, 512, PosterShape.Landscape)) // square icon
        assertFalse(tivioTileImageFillsTile(1920, 1080, PosterShape.Poster))
        assertFalse(tivioTileImageFillsTile(1000, 1000, PosterShape.Poster))
        assertFalse(tivioTileImageFillsTile(0, 100, PosterShape.Landscape))
        assertFalse(tivioTileImageFillsTile(100, 0, PosterShape.Poster))
    }
}
