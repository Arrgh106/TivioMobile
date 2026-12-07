package com.nuvio.app.core.ui

import kotlin.math.max
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class ArgbBoxDownsamplerTest {

    /** The original whole-image box filter, kept here as the reference. */
    private fun reference(pixels: IntArray, srcWidth: Int, srcHeight: Int, targetWidth: Int): SampledPixels {
        val width = minOf(targetWidth, srcWidth).coerceAtLeast(1)
        val height = max(1, (srcHeight.toLong() * width / srcWidth).toInt())
        val out = IntArray(width * height)
        for (ty in 0 until height) {
            val y0 = (ty.toLong() * srcHeight / height).toInt()
            val y1 = max(y0 + 1, ((ty + 1).toLong() * srcHeight / height).toInt())
            for (tx in 0 until width) {
                val x0 = (tx.toLong() * srcWidth / width).toInt()
                val x1 = max(x0 + 1, ((tx + 1).toLong() * srcWidth / width).toInt())
                var r = 0L
                var g = 0L
                var b = 0L
                for (y in y0 until y1) for (x in x0 until x1) {
                    val p = pixels[y * srcWidth + x]
                    r += (p shr 16) and 0xFF
                    g += (p shr 8) and 0xFF
                    b += p and 0xFF
                }
                val n = (y1 - y0).toLong() * (x1 - x0)
                out[ty * width + tx] = (0xFF shl 24) or
                    ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
            }
        }
        return SampledPixels(out, width, height)
    }

    private fun assertSame(expected: SampledPixels, actual: SampledPixels) {
        assertEquals(expected.width, actual.width)
        assertEquals(expected.height, actual.height)
        assertContentEquals(expected.pixels, actual.pixels)
    }

    @Test
    fun bandedSamplingMatchesWholeImageBoxFilter() {
        val random = Random(7)
        listOf(Triple(1280, 720, 96), Triple(333, 500, 96), Triple(97, 41, 96), Triple(50, 30, 96), Triple(1, 1, 96))
            .forEach { (w, h, target) ->
                val pixels = IntArray(w * h) { random.nextInt() or (0xFF shl 24) }
                val expected = reference(pixels, w, h, target)
                assertSame(expected, downsampleArgb(pixels, w, h, target))

                val banded = ArgbBoxDownsampler(w, h, target)
                var row = 0
                while (row < h) {
                    val rows = minOf(BackdropSampleBandRows, h - row)
                    banded.addRows(firstRow = row, rowCount = rows, pixels = pixels.copyOfRange(row * w, (row + rows) * w))
                    row += rows
                }
                assertSame(expected, banded.result())
            }
    }
}
