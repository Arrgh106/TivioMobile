package com.nuvio.app.features.home.components

import com.nuvio.app.core.ui.ArgbBoxDownsampler
import com.nuvio.app.core.ui.SampledPixels
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TivioTileImageTest {
    private val black = 0xFF000000.toInt()
    private val red = 0xFFE50914.toInt()
    private val transparent = 0x00000000

    /** A [size] x [size] image of [background] with a centred square of [logo] (half the size). */
    private fun logo(size: Int, background: Int, logo: Int): SampledPixels {
        val pixels = IntArray(size * size) { index ->
            val x = index % size
            val y = index / size
            if (x in size / 4 until size * 3 / 4 && y in size / 4 until size * 3 / 4) logo else background
        }
        return SampledPixels(pixels, size, size)
    }

    @Test
    fun squareBlackLogoGivesABlackTile() {
        assertEquals(0xFF000000L, tivioTileBackgroundArgb(logo(32, black, red)))
    }

    @Test
    fun logoTouchingSomeEdgeCellsStillGivesTheBackground() {
        val sample = logo(16, 0xFF0F1B4C.toInt(), red)
        // The logo reaches the left edge in a few rows.
        for (y in 6 until 9) sample.pixels[y * 16] = red
        assertEquals(0xFF0F1B4CL, tivioTileBackgroundArgb(sample))
    }

    @Test
    fun transparentLogoUsesTheNeutralTile() {
        assertNull(tivioTileBackgroundArgb(logo(32, transparent, red)))
        // Half-transparent edges (anti-aliasing) do not count as a background either.
        assertNull(tivioTileBackgroundArgb(logo(32, 0x80FFFFFF.toInt(), red)))
    }

    @Test
    fun roundedIconWithTransparentCornersUsesItsColour() {
        val size = 20
        val sample = logo(size, 0xFFFFD400.toInt(), black)
        listOf(0, size - 1).forEach { x ->
            listOf(0, size - 1).forEach { y -> sample.pixels[y * size + x] = transparent }
        }
        assertEquals(0xFFFFD400L, tivioTileBackgroundArgb(sample))
    }

    @Test
    fun emptySampleHasNoColour() {
        assertNull(tivioTileBackgroundArgb(SampledPixels(IntArray(0), 0, 0)))
    }

    @Test
    fun downsamplerKeepsAlphaOnlyWhenAsked() {
        val pixels = intArrayOf(transparent, black, transparent, black)
        val opaque = ArgbBoxDownsampler(2, 2, 1).apply { addRows(0, 2, pixels) }.result()
        assertEquals(0xFF, (opaque.pixels[0] ushr 24) and 0xFF)
        val withAlpha = ArgbBoxDownsampler(2, 2, 1, keepAlpha = true).apply { addRows(0, 2, pixels) }.result()
        assertEquals(0x7F, (withAlpha.pixels[0] ushr 24) and 0xFF)
    }

    @Test
    fun tileIsRevealedOnlyInItsFinalForm() {
        // Not loaded yet: hidden (neutral skeleton).
        assertFalse(tivioTileImageReady(loaded = false, failed = false, fillsTile = null, hasTileColor = false, colourDerived = false))
        // A picture with the tile's shape: at once.
        assertTrue(tivioTileImageReady(loaded = true, failed = false, fillsTile = true, hasTileColor = false, colourDerived = false))
        // A logo: only once its background colour is known (Root's or derived).
        assertFalse(tivioTileImageReady(loaded = true, failed = false, fillsTile = false, hasTileColor = false, colourDerived = false))
        assertTrue(tivioTileImageReady(loaded = true, failed = false, fillsTile = false, hasTileColor = true, colourDerived = false))
        assertTrue(tivioTileImageReady(loaded = true, failed = false, fillsTile = false, hasTileColor = false, colourDerived = true))
        // Failed: the fallback title shows.
        assertTrue(tivioTileImageReady(loaded = false, failed = true, fillsTile = null, hasTileColor = false, colourDerived = false))
    }

    @Test
    fun logoInsetIsAboutSixPercentPerSide() {
        assertEquals(0.06f, (1f - TIVIO_TILE_LOGO_SCALE) / 2f, 0.001f)
    }

    @Test
    fun tivioTilesNeverShowACaption() {
        assertFalse(collectionFolderShowsCaption(hideTitle = false, tivioManaged = true))
        assertFalse(collectionFolderShowsCaption(hideTitle = true, tivioManaged = true))
        // User collections keep their caption unless the folder hides it.
        assertTrue(collectionFolderShowsCaption(hideTitle = false, tivioManaged = false))
        assertFalse(collectionFolderShowsCaption(hideTitle = true, tivioManaged = false))
    }
}
