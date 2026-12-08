package com.nuvio.app.features.home

/** Which hero image a URL is used for; decides the TMDB size requested. */
internal enum class HeroImageKind {
    /** Full-width backdrop: `w1280`, or `original` when the hero is taller than w1280 can fill. */
    Background,

    /** Portrait poster used as the final backdrop when an item has no backdrop. */
    Poster,

    /** Transparent title logo. */
    Logo,
}

/**
 * Rewrites an `https://image.tmdb.org/t/p/<size>/<path>` URL to a size that suits the Home hero.
 * [displayHeightPx] is the backdrop's drawn height in pixels (hero height times its zoom); it
 * only matters for [HeroImageKind.Background]: `original` is requested only when that height
 * exceeds [ORIGINAL_BACKDROP_MIN_HEIGHT_PX], otherwise `w1280`.
 * Never downgrades: an image that is already as large (or `original`) stays as it is.
 * Any other host, shape or size token is returned unchanged. Use only for heroes (Home hero and
 * the details hero), not rows/cards.
 */
internal fun tmdbImageUrlForHero(
    url: String?,
    kind: HeroImageKind,
    displayHeightPx: Float = Float.POSITIVE_INFINITY,
): String? {
    if (url == null || !url.startsWith(TMDB_IMAGE_PREFIX)) return url
    val rest = url.substring(TMDB_IMAGE_PREFIX.length)
    val slash = rest.indexOf('/')
    if (slash <= 0 || slash == rest.lastIndex) return url
    val size = rest.substring(0, slash)
    val path = rest.substring(slash + 1)
    if (size == ORIGINAL) return url
    val currentWidth = size.takeIf { it.startsWith('w') }?.drop(1)?.toIntOrNull() ?: return url
    val target = when (kind) {
        HeroImageKind.Background -> heroBackdropTmdbSize(displayHeightPx)
        HeroImageKind.Poster -> "w780"
        HeroImageKind.Logo -> "w500"
    }
    val targetWidth = target.drop(1).toIntOrNull()
    if (targetWidth != null && currentWidth >= targetWidth) return url
    return "$TMDB_IMAGE_PREFIX$target/$path"
}

/** TMDB backdrop size for a hero drawn [displayHeightPx] tall (w1280 is 720 px tall). */
internal fun heroBackdropTmdbSize(displayHeightPx: Float): String =
    if (displayHeightPx > ORIGINAL_BACKDROP_MIN_HEIGHT_PX) ORIGINAL else "w1280"

/**
 * The final hero image for [item]: its backdrop at hero size, else its poster at hero size.
 * [displayHeightPx]: see [tmdbImageUrlForHero].
 */
internal fun heroBackdropUrl(item: MetaPreview, displayHeightPx: Float): String? =
    heroBackdropUrl(background = item.banner, poster = item.poster, displayHeightPx = displayHeightPx)

/**
 * The final hero image from a [background] (backdrop) and a [poster] URL: the backdrop at hero
 * size, else the poster at hero size; blank URLs are skipped. Shared by the Home hero and the
 * details hero, so both request the same URL for the same drawn-height bucket (cache hit).
 * [displayHeightPx]: see [tmdbImageUrlForHero].
 */
internal fun heroBackdropUrl(background: String?, poster: String?, displayHeightPx: Float): String? =
    heroBackdropCandidates(background, poster, displayHeightPx).firstOrNull()

/**
 * The hero images to try in order: the backdrop at hero size, then the poster at hero size
 * (used if the backdrop is missing or fails to load), then the poster exactly as the rows load
 * it, so offline a cached row image can still be shown. Blank URLs are skipped.
 */
internal fun heroBackdropCandidates(background: String?, poster: String?, displayHeightPx: Float): List<String> {
    val catalogPoster = poster?.takeIf { it.isNotBlank() }
    return listOfNotNull(
        background?.takeIf { it.isNotBlank() }
            ?.let { tmdbImageUrlForHero(it, HeroImageKind.Background, displayHeightPx) },
        catalogPoster?.let { tmdbImageUrlForHero(it, HeroImageKind.Poster) },
        catalogPoster,
    ).distinct()
}

/** [heroBackdropCandidates] for [item] (backdrop = its banner). */
internal fun heroBackdropCandidates(item: MetaPreview, displayHeightPx: Float): List<String> =
    heroBackdropCandidates(background = item.banner, poster = item.poster, displayHeightPx = displayHeightPx)

/** The hero title logo for [item] at hero size, or null when it has none. */
internal fun heroLogoUrl(item: MetaPreview): String? =
    item.logo?.takeIf { it.isNotBlank() }?.let { tmdbImageUrlForHero(it, HeroImageKind.Logo) }

private const val TMDB_IMAGE_PREFIX = "https://image.tmdb.org/t/p/"
private const val ORIGINAL = "original"
private const val ORIGINAL_BACKDROP_MIN_HEIGHT_PX = 1000f
