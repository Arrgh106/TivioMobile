package com.nuvio.app.core.ui

import coil3.Image
import coil3.toBitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo

/** Samples a loaded image in row bands, so it is never copied at full size. */
internal actual fun sampleBackdropPixels(image: Image, targetWidth: Int, keepAlpha: Boolean): SampledPixels? {
    val source = image.toBitmap()
    val width = source.width
    val height = source.height
    if (width <= 0 || height <= 0) return null
    val downsampler = ArgbBoxDownsampler(width, height, targetWidth, keepAlpha)
    val band = IntArray(width * minOf(BackdropSampleBandRows, height))
    var row = 0
    while (row < height) {
        val rows = minOf(BackdropSampleBandRows, height - row)
        val info = ImageInfo(width, rows, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
        val bytes = source.readPixels(info, width * 4, 0, row) ?: return null
        for (index in 0 until width * rows) {
            val offset = index * 4
            val alpha = if (keepAlpha) bytes[offset + 3].toInt() and 0xFF else 0xFF
            band[index] = (alpha shl 24) or
                ((bytes[offset].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                (bytes[offset + 2].toInt() and 0xFF)
        }
        downsampler.addRows(firstRow = row, rowCount = rows, pixels = band)
        row += rows
    }
    return downsampler.result()
}
