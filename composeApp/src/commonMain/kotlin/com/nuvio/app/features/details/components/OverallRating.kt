package com.nuvio.app.features.details.components

import com.nuvio.app.features.details.MetaExternalRating
import com.nuvio.app.features.mdblist.MdbListMetadataService.PROVIDER_TMDB
import kotlin.math.absoluteValue
import kotlin.math.roundToInt

/** Where the single "overall" rating beside year/runtime comes from. Decides logo and label. */
internal enum class OverallRatingSource { IMDB, TMDB }

/** The overall rating to show: its [source] (IMDb or TMDB logo) and the [text] (one decimal). */
internal data class OverallRating(
    val source: OverallRatingSource,
    val text: String,
)

/**
 * The one overall rating of a details page or hero, or null.
 *
 * - [imdbRating] holds only real IMDb values (add-ons, MDBList). It wins and keeps today's IMDb
 *   look; like today it is hidden while MDBList ratings are active (their row replaces it).
 * - [tmdbRating] (0-10) is TMDB's vote and is always labelled TMDB, never IMDb. It shows when
 *   there is no real IMDb value, also with MDBList active as long as the MDBList ratings carry no
 *   TMDB entry of their own (so the value never vanishes, nor shows twice).
 * - [showOverallRatings] off (user setting) hides both.
 */
internal fun selectOverallRating(
    imdbRating: String?,
    tmdbRating: Double?,
    showOverallRatings: Boolean,
    isMdbListActive: Boolean,
    mdbListRatings: List<MetaExternalRating> = emptyList(),
): OverallRating? {
    if (!showOverallRatings) return null
    val imdb = imdbRating?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
    if (imdb != null && !isMdbListActive) {
        return OverallRating(OverallRatingSource.IMDB, formatOneDecimal(imdb))
    }
    val tmdb = tmdbRating?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val mdbListHasTmdb = isMdbListActive && mdbListRatings.any { it.source == PROVIDER_TMDB }
    if (mdbListHasTmdb) return null
    return OverallRating(OverallRatingSource.TMDB, formatOneDecimal(tmdb))
}

/** One decimal, locale-independent (8.25 -> "8.3", 7.0 -> "7.0"). Kept free of Compose resources. */
internal fun formatOneDecimal(value: Double): String {
    val rounded = (value * 10.0).roundToInt()
    val whole = rounded / 10
    val decimal = (rounded % 10).absoluteValue
    return "$whole.$decimal"
}
