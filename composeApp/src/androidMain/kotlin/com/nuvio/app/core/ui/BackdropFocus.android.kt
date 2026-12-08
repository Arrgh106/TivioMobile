package com.nuvio.app.core.ui

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.Rect
import android.os.Build
import coil3.Image
import coil3.toBitmap

/**
 * Samples a loaded image without materialising it at full size: software bitmaps are read in
 * row bands, hardware bitmaps are first scaled down on the GPU to a small software bitmap.
 */
internal actual fun sampleBackdropPixels(image: Image, targetWidth: Int, keepAlpha: Boolean): SampledPixels? {
    val source = image.toBitmap()
    if (source.width <= 0 || source.height <= 0) return null
    val isHardware = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        source.config == Bitmap.Config.HARDWARE
    if (!isHardware) return sampleInBands(source, targetWidth, keepAlpha)

    val small = scaleHardwareBitmap(source, targetWidth) ?: return null
    return try {
        sampleInBands(small, targetWidth, keepAlpha)
    } finally {
        small.recycle()
    }
}

// getPixels returns unpremultiplied ARGB, so the alpha channel is the real coverage.
private fun sampleInBands(bitmap: Bitmap, targetWidth: Int, keepAlpha: Boolean): SampledPixels {
    val width = bitmap.width
    val height = bitmap.height
    val downsampler = ArgbBoxDownsampler(width, height, targetWidth, keepAlpha)
    val band = IntArray(width * minOf(BackdropSampleBandRows, height))
    var row = 0
    while (row < height) {
        val rows = minOf(BackdropSampleBandRows, height - row)
        bitmap.getPixels(band, 0, width, 0, row, width, rows)
        downsampler.addRows(firstRow = row, rowCount = rows, pixels = band)
        row += rows
    }
    return downsampler.result()
}

/**
 * A small software copy of a hardware bitmap (a few times the sample width, so the box filter
 * still averages). API 28+ records the scaled draw into a [Picture] and renders it on the GPU;
 * older versions have no such path and copy the full bitmap.
 */
private fun scaleHardwareBitmap(source: Bitmap, targetWidth: Int): Bitmap? {
    val width = minOf(source.width, targetWidth * HardwareScaleFactor).coerceAtLeast(1)
    val height = (source.height.toLong() * width / source.width).toInt().coerceAtLeast(1)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        return runCatching {
            val picture = Picture()
            picture.beginRecording(width, height).drawBitmap(
                source,
                null,
                Rect(0, 0, width, height),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
            picture.endRecording()
            Bitmap.createBitmap(picture, width, height, Bitmap.Config.ARGB_8888)
        }.getOrNull()
    }
    return source.copy(Bitmap.Config.ARGB_8888, false)
}

private const val HardwareScaleFactor = 8
