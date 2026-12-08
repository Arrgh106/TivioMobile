package com.nuvio.app.features.home.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.size.Scale
import com.nuvio.app.core.ui.NuvioCardDepthSurface
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.NuvioShelfSection
import com.nuvio.app.core.ui.PosterLandscapeAspectRatio
import com.nuvio.app.core.ui.landscapePosterWidth
import com.nuvio.app.core.ui.nuvioCardDepth
import com.nuvio.app.core.ui.posterCardClickable
import com.nuvio.app.core.ui.rememberPosterCardStyleUiState
import com.nuvio.app.features.collection.Collection
import com.nuvio.app.features.collection.CollectionFolder
import com.nuvio.app.features.collection.isTivioManaged
import com.nuvio.app.features.home.PosterShape
import kotlin.math.abs
import kotlin.math.pow

@Composable
fun HomeCollectionRowSection(
    collection: Collection,
    modifier: Modifier = Modifier,
    sectionPadding: Dp? = null,
    animateGifs: Boolean = true,
    /** The folder shown right now (service home page): its tile is highlighted. */
    selectedFolderId: String? = null,
    onFolderClick: ((collectionId: String, folderId: String) -> Unit)? = null,
) {
    if (collection.folders.isEmpty()) return

    if (sectionPadding != null) {
        HomeCollectionRowSectionContent(
            collection = collection,
            modifier = modifier.fillMaxWidth(),
            sectionPadding = sectionPadding,
            animateGifs = animateGifs,
            selectedFolderId = selectedFolderId,
            onFolderClick = onFolderClick,
        )
    } else {
        BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
            HomeCollectionRowSectionContent(
                collection = collection,
                modifier = Modifier.fillMaxWidth(),
                sectionPadding = homeSectionHorizontalPaddingForWidth(maxWidth.value),
                animateGifs = animateGifs,
                selectedFolderId = selectedFolderId,
                onFolderClick = onFolderClick,
            )
        }
    }
}

@Composable
private fun HomeCollectionRowSectionContent(
    collection: Collection,
    modifier: Modifier,
    sectionPadding: Dp,
    animateGifs: Boolean,
    selectedFolderId: String?,
    onFolderClick: ((collectionId: String, folderId: String) -> Unit)?,
) {
    val tivioManaged = collection.isTivioManaged
    NuvioShelfSection(
        title = collection.title,
        entries = collection.folders,
        modifier = modifier,
        headerHorizontalPadding = sectionPadding,
        rowContentPadding = PaddingValues(horizontal = sectionPadding),
        key = { folder -> "collection_${collection.id}_folder_${folder.id}" },
    ) { folder ->
        CollectionFolderCard(
            folder = folder,
            tivioManaged = tivioManaged,
            selected = folder.id == selectedFolderId,
            animateGifs = animateGifs,
            onClick = onFolderClick?.let { { it(collection.id, folder.id) } },
        )
    }
}

/**
 * The tile shape of a folder. Tivio folders always use the shape Root chose (`tileShape`, POSTER
 * when missing); user folders follow the global landscape mode as before.
 */
internal fun collectionFolderTileShape(
    folder: CollectionFolder,
    tivioManaged: Boolean,
    landscapeModeEnabled: Boolean,
): PosterShape =
    if (!tivioManaged && landscapeModeEnabled) PosterShape.Landscape else folder.posterShape

/** What a folder tile shows. */
internal enum class CollectionFolderTileContent {
    /** The cover image (for Tivio: a logo, drawn whole and centred on a neutral card). */
    Image,
    Emoji,

    /** The folder title, centred in the card (Tivio folders without a cover). */
    Title,

    /** The first two letters of the title (user folders without a cover). */
    Initials,
}

internal fun collectionFolderTileContent(
    imageUrl: String?,
    coverEmoji: String?,
    tivioManaged: Boolean,
): CollectionFolderTileContent =
    when {
        !imageUrl.isNullOrBlank() -> CollectionFolderTileContent.Image
        !coverEmoji.isNullOrBlank() -> CollectionFolderTileContent.Emoji
        tivioManaged -> CollectionFolderTileContent.Title
        else -> CollectionFolderTileContent.Initials
    }

@Composable
private fun CollectionFolderCard(
    folder: CollectionFolder,
    modifier: Modifier = Modifier,
    tivioManaged: Boolean = false,
    selected: Boolean = false,
    animateGifs: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val posterCardStyle = rememberPosterCardStyleUiState()
    val shape = collectionFolderTileShape(
        folder = folder,
        tivioManaged = tivioManaged,
        landscapeModeEnabled = posterCardStyle.catalogLandscapeModeEnabled,
    )
    val cardWidth: Dp
    val aspectRatio: Float

    when (shape) {
        PosterShape.Poster -> {
            cardWidth = posterCardStyle.widthDp.dp
            aspectRatio = 0.675f
        }
        PosterShape.Landscape -> {
            cardWidth = landscapePosterWidth(posterCardStyle.widthDp)
            aspectRatio = PosterLandscapeAspectRatio
        }
        PosterShape.Square -> {
            cardWidth = posterCardStyle.widthDp.dp
            aspectRatio = 1f
        }
    }

    Column(
        modifier = modifier
            .width(cardWidth)
            .then(if (selected) Modifier.semantics { this.selected = true } else Modifier),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val shapeCorner = RoundedCornerShape(posterCardStyle.cornerRadiusDp.dp)
        val imageUrl = collectionFolderCardImageUrl(folder)
        val content = collectionFolderTileContent(imageUrl, folder.coverEmoji, tivioManaged)
        // Root's brand colour for the tile (Tivio only); without one the neutral card as before.
        val tileColorArgb = if (tivioManaged) parseTileColorArgb(folder.tileColor) else null
        val tileColor = tileColorArgb?.let { Color(it) }
        val tileTextColor = when {
            tileColorArgb == null -> MaterialTheme.colorScheme.onSurfaceVariant
            tileUsesDarkText(tileColorArgb) -> Color.Black
            else -> Color.White
        }
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .nuvioCardDepth(
                    shape = shapeCorner,
                    surface = NuvioCardDepthSurface.Posters,
                ),
            shape = shapeCorner,
            colors = CardDefaults.cardColors(
                // Tivio covers are mostly logos (often transparent PNGs): a neutral card behind.
                containerColor = if (tivioManaged) {
                    tileColor ?: MaterialTheme.colorScheme.surfaceVariant
                } else {
                    MaterialTheme.colorScheme.surface
                },
            ),
            border = if (selected) {
                BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
            } else {
                null
            },
            elevation = CardDefaults.cardElevation(
                defaultElevation = 2.dp,
            ),
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                when (content) {
                    CollectionFolderTileContent.Image -> {
                        val url = imageUrl.orEmpty()
                        if (tivioManaged) {
                            TivioTileImage(
                                imageUrl = url,
                                contentDescription = folder.title,
                                tileShape = shape,
                            )
                        } else {
                            CollectionCardRemoteImage(
                                imageUrl = url,
                                contentDescription = folder.title,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                                animateIfPossible = animateGifs &&
                                    isAnimatedCollectionFolderImage(folder, url) &&
                                    LocalScreenActive.current,
                            )
                        }
                    }
                    CollectionFolderTileContent.Emoji -> {
                        Text(
                            text = folder.coverEmoji.orEmpty(),
                            fontSize = 36.sp,
                        )
                    }
                    CollectionFolderTileContent.Title -> {
                        Text(
                            text = folder.title,
                            modifier = Modifier.padding(horizontal = 10.dp),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = tileTextColor,
                            textAlign = TextAlign.Center,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    CollectionFolderTileContent.Initials -> {
                        Text(
                            text = folder.title.take(2).uppercase(),
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                if (onClick != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .posterCardClickable(onClick = onClick, onLongClick = null),
                    )
                }
            }
        }

        // A Tivio tile without a cover already shows its title inside the card.
        if (!folder.hideTitle && content != CollectionFolderTileContent.Title) {
            Text(
                text = folder.title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * The cover of a Tivio tile. A logo is drawn whole, centred with room around it (Fit). An image
 * that already has the tile's aspect ratio (a finished tile picture) is drawn edge to edge (Crop).
 * Which one is only known once the image has loaded, so it stays invisible until then and is
 * revealed once, already in its final form.
 */
@Composable
private fun TivioTileImage(
    imageUrl: String,
    contentDescription: String,
    tileShape: PosterShape,
) {
    val context = LocalPlatformContext.current
    // Fixed request (size from the tile, FILL), so switching Fit/Crop never reloads the image.
    val request = remember(context, imageUrl) {
        ImageRequest.Builder(context)
            .data(imageUrl)
            .scale(Scale.FILL)
            .build()
    }
    var fillsTile by remember(imageUrl, tileShape) { mutableStateOf<Boolean?>(null) }
    AsyncImage(
        model = request,
        contentDescription = contentDescription,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                // Room around a logo by scaling, not padding: the layout (and so the request
                // size) stays the same whatever is decided.
                val scale = if (fillsTile == false) TIVIO_TILE_LOGO_SCALE else 1f
                scaleX = scale
                scaleY = scale
                alpha = if (fillsTile == null) 0f else 1f
            },
        contentScale = if (fillsTile == true) ContentScale.Crop else ContentScale.Fit,
        onSuccess = { state ->
            val image = state.result.image
            fillsTile = tivioTileImageFillsTile(image.width, image.height, tileShape)
        },
        onError = { fillsTile = false },
    )
}

/** Share of the tile a logo may use (the rest is the margin around it). */
private const val TIVIO_TILE_LOGO_SCALE = 0.8f

/** How far an image's aspect ratio may be from the tile's to be drawn edge to edge. */
internal const val TIVIO_TILE_ASPECT_TOLERANCE = 0.06f

/**
 * Whether a cover of [width] x [height] pixels already has the shape of the tile (16:9 for
 * landscape, 2:3 for poster, 1:1 for square, within [TIVIO_TILE_ASPECT_TOLERANCE]) and is drawn
 * edge to edge. Otherwise it is a logo and drawn whole with a margin.
 */
internal fun tivioTileImageFillsTile(width: Int, height: Int, tileShape: PosterShape): Boolean {
    if (width <= 0 || height <= 0) return false
    val target = when (tileShape) {
        PosterShape.Landscape -> 16f / 9f
        PosterShape.Poster -> 2f / 3f
        PosterShape.Square -> 1f
    }
    val ratio = width.toFloat() / height.toFloat()
    return abs(ratio - target) / target <= TIVIO_TILE_ASPECT_TOLERANCE
}

/**
 * The tile colour `#RRGGBB` (any case, surrounding blanks ignored) as an opaque ARGB value, or null
 * when missing or invalid (then the neutral tile is used).
 */
internal fun parseTileColorArgb(raw: String?): Long? {
    val value = raw?.trim() ?: return null
    if (value.length != 7 || value[0] != '#') return null
    val hex = value.substring(1)
    if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
    return 0xFF000000L or hex.toLong(16)
}

/**
 * Whether text on a tile of colour [argb] should be black (else white): the one with the higher
 * WCAG contrast against the colour.
 */
internal fun tileUsesDarkText(argb: Long): Boolean {
    fun channel(shift: Int): Double {
        val c = ((argb shr shift) and 0xFF).toDouble() / 255.0
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }
    val luminance = 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    val contrastWithBlack = (luminance + 0.05) / 0.05
    val contrastWithWhite = 1.05 / (luminance + 0.05)
    return contrastWithBlack >= contrastWithWhite
}

private fun collectionFolderCardImageUrl(folder: CollectionFolder): String? {
    return if (folder.mobileFocusGifEnabled) {
        firstNonBlank(folder.focusGifUrl, folder.coverImageUrl)
    } else {
        firstNonBlank(folder.coverImageUrl)
    }
}

private fun firstNonBlank(vararg candidates: String?): String? {
    return candidates.firstOrNull { !it.isNullOrBlank() }?.trim()
}

private fun isAnimatedCollectionFolderImage(
    folder: CollectionFolder,
    imageUrl: String,
): Boolean {
    val gifUrl = firstNonBlank(folder.focusGifUrl) ?: return false
    return folder.mobileFocusGifEnabled && imageUrl == gifUrl
}
