package com.nuvio.app.features.details

import com.nuvio.app.core.time.isoEpochDay
import com.nuvio.app.core.time.parseIsoCalendarDate
import com.nuvio.app.features.library.LibraryClock

internal data class AddonEpisodeAirDate(
    val season: Int?,
    val episode: Int?,
    val released: String?,
)

internal data class ExternalEpisodeRating(
    val season: Int,
    val episode: Int,
    val airDate: String?,
    val rating: Double?,
)

private data class DatedEpisode(
    val season: Int,
    val episode: Int,
    val day: Long?,
    val rating: Double? = null,
)

private const val MILLIS_PER_DAY = 86_400_000L

internal fun alignEpisodeRatings(
    addonEpisodes: List<AddonEpisodeAirDate>,
    externalEpisodes: List<ExternalEpisodeRating>,
    today: Long = LibraryClock.nowEpochMs() / MILLIS_PER_DAY,
): Map<Pair<Int, Int>, Double> {
    val byNumber = externalEpisodes
        .mapNotNull { episode -> episode.rating?.let { (episode.season to episode.episode) to it } }
        .toMap()

    val addonRegular = addonEpisodes
        .mapNotNull { addon ->
            val season = addon.season?.takeIf { it > 0 } ?: return@mapNotNull null
            val episode = addon.episode ?: return@mapNotNull null
            DatedEpisode(season, episode, parseAirDay(addon.released))
        }
        .distinctBy { it.season to it.episode }
        .sortedWith(compareBy(DatedEpisode::season, DatedEpisode::episode))
    val externalRegular = externalEpisodes
        .filter { it.season > 0 }
        .distinctBy { it.season to it.episode }
        .sortedWith(compareBy(ExternalEpisodeRating::season, ExternalEpisodeRating::episode))
        .map { DatedEpisode(it.season, it.episode, parseAirDay(it.airDate), it.rating) }

    if (addonRegular.isEmpty() || externalRegular.isEmpty()) return byNumber
    if (addonRegular.map { it.season }.toSet() == externalRegular.map { it.season }.toSet()) return byNumber

    val addonAired = addonRegular.filter { it.day == null || it.day <= today }
    val externalAired = externalRegular.filter { it.day == null || it.day <= today }
    if (addonAired.size == externalAired.size) {
        return buildAlignedRatings(byNumber, addonAired.zip(externalAired))
    }

    val addonByDay = addonRegular.filter { it.day != null }.groupBy { it.day!! }
    val externalByDay = externalRegular.filter { it.day != null }.groupBy { it.day!! }
    if (addonByDay.isEmpty() || externalByDay.isEmpty()) return byNumber

    val matches = addonByDay.flatMap { (day, sameDayAddon) ->
        val sameDayExternal = (externalByDay[day] ?: externalByDay[day - 1] ?: externalByDay[day + 1])
            ?.takeIf { it.size == sameDayAddon.size }
            ?: return@flatMap emptyList()
        sameDayAddon.zip(sameDayExternal)
    }
    return buildAlignedRatings(byNumber, matches)
}

/** An episode of a stable (Tivio) list: display numbers in the series' order and its aired numbers. */
internal data class DisplayAiredEpisodeNumbers(
    val display: Pair<Int, Int>,
    val aired: Pair<Int, Int>,
)

/** What a stable (Tivio) list's ratings are looked up with and how they are shown again. */
internal data class StableListRatingQuery(
    /** The list's episodes by their outside (aired) numbers. */
    val addonEpisodes: List<AddonEpisodeAirDate>,
    val displayNumbers: List<DisplayAiredEpisodeNumbers>,
)

/**
 * The rating lookup for a stable (Tivio) list: episodes by their outside numbers
 * ([outsideSeasonEpisode]). Episodes without them are left out and get no rating, rather than
 * one guessed from display numbers in another order.
 */
internal fun MetaDetails.stableListRatingQuery(): StableListRatingQuery {
    val episodes = videos.mapNotNull { video ->
        outsideSeasonEpisode(video)?.let { outside -> video to outside }
    }
    return StableListRatingQuery(
        addonEpisodes = episodes.map { (video, outside) ->
            AddonEpisodeAirDate(outside.first, outside.second, video.released)
        },
        displayNumbers = episodes.mapNotNull { (video, outside) ->
            val season = video.season ?: return@mapNotNull null
            val episode = video.episode ?: return@mapNotNull null
            DisplayAiredEpisodeNumbers(display = season to episode, aired = outside)
        },
    )
}

/**
 * Re-keys ratings that were looked up with aired numbers to the display numbers the UI uses.
 * Several display episodes can share one aired key (double episodes); each of them gets that rating.
 */
internal fun rekeyEpisodeRatingsToDisplay(
    ratingsByAired: Map<Pair<Int, Int>, Double>,
    episodes: List<DisplayAiredEpisodeNumbers>,
): Map<Pair<Int, Int>, Double> = buildMap {
    episodes.forEach { episode ->
        ratingsByAired[episode.aired]?.let { put(episode.display, it) }
    }
}

private fun buildAlignedRatings(
    byNumber: Map<Pair<Int, Int>, Double>,
    matches: List<Pair<DatedEpisode, DatedEpisode>>,
): Map<Pair<Int, Int>, Double> = buildMap {
    byNumber.forEach { (key, rating) -> if (key.first == 0) put(key, rating) }
    matches.forEach { (addon, external) ->
        external.rating?.let { put(addon.season to addon.episode, it) }
    }
}

private fun parseAirDay(value: String?): Long? =
    parseIsoCalendarDate(value?.trim()?.take(10))?.let(::isoEpochDay)
