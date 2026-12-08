package com.nuvio.app.features.home.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import coil3.Image
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.size.Scale
import com.nuvio.app.core.ui.SampledPixels
import com.nuvio.app.core.ui.sampleBackdropPixels
import com.nuvio.app.features.home.PosterShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The cover of a Tivio tile, filling the whole tile:
 * - an image that already has the tile's aspect ratio (a finished tile picture) is drawn edge to
 *   edge (Crop);
 * - any other image is a logo: drawn whole (Fit) with a small inset on a background that continues
 *   the logo's own background: [tileColorArgb] when Root set one, else the colour of the logo's
 *   outer edge ([tivioTileBackgroundArgb]), else [neutralColor] (free-standing, transparent logo).
 *   A square black logo with a red N so becomes a seamless black tile with a big centred N.
 *
 * Which of these applies, and the derived colour, are only known once the image has loaded (the
 * colour is sampled from a small downscaled copy off the main thread). Until then the layer is
 * invisible over the card's neutral colour, and it is revealed once, already in its final form.
 * Derived colours are cached per URL, so a tile shown again appears at once.
 * [fallback] is drawn instead when the image fails to load.
 */
@Composable
internal fun TivioTileImage(
    imageUrl: String,
    contentDescription: String,
    tileShape: PosterShape,
    tileColorArgb: Long?,
    neutralColor: Color,
    fallback: @Composable () -> Unit,
) {
    val context = LocalPlatformContext.current
    // Fixed request (size from the tile, FILL), so switching Fit/Crop never reloads the image.
    val request = remember(context, imageUrl) {
        ImageRequest.Builder(context)
            .data(imageUrl)
            .scale(Scale.FILL)
            .build()
    }
    var loadedWidth by remember(imageUrl) { mutableStateOf(0) }
    var loadedHeight by remember(imageUrl) { mutableStateOf(0) }
    var loaded by remember(imageUrl) { mutableStateOf(false) }
    var failed by remember(imageUrl) { mutableStateOf(false) }
    // The loaded image, kept only until its background colour has been sampled.
    var pendingImage by remember(imageUrl) { mutableStateOf<Image?>(null) }
    var derived by remember(imageUrl) { mutableStateOf(TivioTileBackgroundCache.get(imageUrl)) }

    val fillsTile: Boolean? = if (loaded) tivioTileImageFillsTile(loadedWidth, loadedHeight, tileShape) else null
    val needsDerivedColour = fillsTile == false && tileColorArgb == null

    LaunchedEffect(imageUrl, pendingImage, needsDerivedColour) {
        val image = pendingImage ?: return@LaunchedEffect
        if (!needsDerivedColour || derived != null) return@LaunchedEffect
        val argb = withContext(Dispatchers.Default) {
            runCatching {
                sampleBackdropPixels(image, TIVIO_TILE_SAMPLE_WIDTH, keepAlpha = true)
                    ?.let(::tivioTileBackgroundArgb)
            }.getOrNull()
        }
        val result = TivioTileBackground(argb)
        TivioTileBackgroundCache.put(imageUrl, result)
        derived = result
        pendingImage = null
    }

    val ready = tivioTileImageReady(
        loaded = loaded,
        failed = failed,
        fillsTile = fillsTile,
        hasTileColor = tileColorArgb != null,
        colourDerived = derived != null,
    )
    val background: Color? = when {
        failed -> null
        fillsTile == true -> null
        tileColorArgb != null -> Color(tileColorArgb)
        else -> derived?.argb?.let { Color(it) } ?: neutralColor
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = if (ready) 1f else 0f }
            .then(if (background != null) Modifier.background(background) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (failed) {
            fallback()
        } else {
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        // The inset around a logo by scaling, not padding: the layout (and so the
                        // request size) stays the same whatever is decided.
                        val scale = if (fillsTile == false) TIVIO_TILE_LOGO_SCALE else 1f
                        scaleX = scale
                        scaleY = scale
                    },
                contentScale = if (fillsTile == true) ContentScale.Crop else ContentScale.Fit,
                onSuccess = { state ->
                    val image = state.result.image
                    loadedWidth = image.width
                    loadedHeight = image.height
                    loaded = true
                    if (derived == null) pendingImage = image
                },
                onError = { failed = true },
            )
        }
    }
}

/**
 * Whether the tile layer may be shown: the image failed (the fallback shows), or it has loaded
 * and, for a logo without Root's colour, its background colour has been derived.
 */
internal fun tivioTileImageReady(
    loaded: Boolean,
    failed: Boolean,
    fillsTile: Boolean?,
    hasTileColor: Boolean,
    colourDerived: Boolean,
): Boolean = when {
    failed -> true
    !loaded || fillsTile == null -> false
    fillsTile == true -> true
    else -> hasTileColor || colourDerived
}

/** Share of the tile's width/height a logo may use: about 6 % inset on each side. */
internal const val TIVIO_TILE_LOGO_SCALE = 0.88f

/** Width of the downscaled copy the background colour is sampled from. */
private const val TIVIO_TILE_SAMPLE_WIDTH = 32

/** Alpha from which a sampled cell counts as opaque (anti-aliased or transparent cells do not). */
private const val TIVIO_TILE_OPAQUE_ALPHA = 0xF0

/**
 * The colour behind a logo on a Tivio tile, from [sample] (small ARGB pixels of the logo, alpha
 * kept): the per-channel median of the opaque cells on the image's outer ring (corners and
 * edges), so a logo on a solid background continues seamlessly into the tile; the median ignores
 * the few edge cells a logo may touch. Null when at least half of the ring is transparent (a
 * free-standing logo): then the neutral tile colour is used.
 */
internal fun tivioTileBackgroundArgb(sample: SampledPixels): Long? {
    val width = sample.width
    val height = sample.height
    if (width <= 0 || height <= 0 || sample.pixels.size < width * height) return null
    val ring = ArrayList<Int>(2 * (width + height))
    for (y in 0 until height) {
        for (x in 0 until width) {
            if (x == 0 || y == 0 || x == width - 1 || y == height - 1) ring += sample.pixels[y * width + x]
        }
    }
    val opaque = ring.filter { ((it ushr 24) and 0xFF) >= TIVIO_TILE_OPAQUE_ALPHA }
    if (opaque.isEmpty() || opaque.size * 2 <= ring.size) return null
    fun median(shift: Int): Long = opaque.map { (it shr shift) and 0xFF }.sorted()[opaque.size / 2].toLong()
    return 0xFF000000L or (median(16) shl 16) or (median(8) shl 8) or median(0)
}

/** A derived tile background; [argb] null means "use the neutral colour". */
internal data class TivioTileBackground(val argb: Long?)

/** Derived tile backgrounds per image URL (bounded, LRU); used on the main thread only. */
internal object TivioTileBackgroundCache {
    private const val MAX_ENTRIES = 64
    private val entries = LinkedHashMap<String, TivioTileBackground>()

    fun get(url: String): TivioTileBackground? = entries.remove(url)?.also { entries[url] = it }

    fun put(url: String, background: TivioTileBackground) {
        entries.remove(url)
        entries[url] = background
        while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
    }
}
