package com.nuvio.app.features.details

import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.streams.StreamItem

data class MetaDetails(
    val id: String,
    val type: String,
    val name: String,
    val imdbId: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val releaseInfo: String? = null,
    /** TV: ISO last air date from TMDB (or addon) for year-range display. */
    val lastAirDate: String? = null,
    val status: String? = null,
    /** Only real IMDb ratings (as an add-on sent them). The app's TMDB vote is [tmdbRating]. */
    val imdbRating: String? = null,
    /**
     * The TMDB vote average the app looked up itself (TMDB enrichment or TMDB-only meta), 0-10.
     * Label it TMDB, never IMDb. UI: use [tmdbRatingForDisplay].
     */
    val tmdbRating: Double? = null,
    val ageRating: String? = null,
    val runtime: String? = null,
    val externalRatings: List<MetaExternalRating> = emptyList(),
    val genres: List<String> = emptyList(),
    val director: List<String> = emptyList(),
    val writer: List<String> = emptyList(),
    val cast: List<MetaPerson> = emptyList(),
    val productionCompanies: List<MetaCompany> = emptyList(),
    val networks: List<MetaCompany> = emptyList(),
    val country: String? = null,
    val awards: String? = null,
    val language: String? = null,
    val website: String? = null,
    val hasScheduledVideos: Boolean = false,
    val defaultVideoId: String? = null,
    val moreLikeThis: List<MetaPreview> = emptyList(),
    val moreLikeThisSource: MoreLikeThisSource? = null,
    val collectionName: String? = null,
    val collectionItems: List<MetaPreview> = emptyList(),
    val trailers: List<MetaTrailer> = emptyList(),
    val links: List<MetaLink> = emptyList(),
    val seasonPosters: Map<Int, String> = emptyMap(),
    val videos: List<MetaVideo> = emptyList(),
    /**
     * Set only when the Tivio add-on sent this series' episode list (`behaviorHints.tivio` with an
     * `order` or `videos`). Null for movies, also when Tivio sent them.
     */
    val tivioSeries: TivioSeriesInfo? = null,
    /** The meta came from the Tivio add-on (it carries `behaviorHints.tivio`), movie or series. */
    val fromTivio: Boolean = false,
    /** `behaviorHints.tivio.rating` (movies): TMDB's average with its source. Show as TMDB, never IMDb. */
    val tivioRating: TivioRating? = null,
    /**
     * `behaviorHints.tivio.available` (movies): whether a source of this profile has a stream.
     * Parsed only; by the owner's decision it is not shown anywhere (may be hours old).
     */
    val tivioAvailable: Boolean? = null,
    /** `behaviorHints.tivio.attribution`, e.g. "Daten von TMDB" / "Daten von TheTVDB.com". */
    val tivioAttribution: String? = null,
    /** `behaviorHints.tivio.attribution_url` (http/https only). */
    val tivioAttributionUrl: String? = null,
) {
    /**
     * Episodes are known by their `video.id` alone: Tivio numbers them in the library's order
     * (DVD, absolute, TMDB's), so season and episode are for display only and an id is never
     * built from them. True only for Tivio series lists, never for movies.
     */
    val usesStableEpisodeIds: Boolean
        get() = tivioSeries != null && !type.trim().equals("movie", ignoreCase = true)

    /**
     * The TMDB rating to show, labelled TMDB (one decimal): Tivio's `rating` when its source is
     * TMDB, else the app's own TMDB vote ([tmdbRating]). Null when neither is known.
     */
    val tmdbRatingForDisplay: Double?
        get() = tivioRating?.takeIf { it.source.equals(TIVIO_RATING_SOURCE_TMDB, ignoreCase = true) }?.value
            ?: tmdbRating
}

/** `behaviorHints.tivio.rating`: a rating with its source (today always `tmdb`). */
data class TivioRating(
    val source: String,
    val value: Double,
)

const val TIVIO_RATING_SOURCE_TMDB = "tmdb"

/** `behaviorHints.tivio.order` of a TMDB list (no TVDB data: no `tvdb_id`, no `aired_*`). */
const val TIVIO_ORDER_TMDB = "tmdb"

/** What the Tivio add-on says about a series' episode list. */
data class TivioSeriesInfo(
    /** `aired`, `dvd`, `absolute` (TVDB lists) or `tmdb` (TMDB lists), as sent. */
    val order: String? = null,
    /** `auto`, `admin` or `tmdb`, as sent. */
    val orderSource: String? = null,
    /** Required notice, e.g. "Daten von TheTVDB.com" or "Daten von TMDB". */
    val attribution: String? = null,
    val attributionUrl: String? = null,
) {
    /** A TMDB list: episode ids `…:tmdb:<id>`, TMDB's numbers, no TVDB ids or aired numbers. */
    val isTmdbOrder: Boolean
        get() = order.equals(TIVIO_ORDER_TMDB, ignoreCase = true)
}

enum class MoreLikeThisSource {
    TMDB,
    TRAKT,
    SIMKL,
}

data class MetaExternalRating(
    val source: String,
    val value: Double,
    val isCertified: Boolean = false,
)

data class MetaTrailer(
    val id: String,
    val key: String,
    val name: String,
    val site: String,
    val size: Int? = null,
    val type: String = "Trailer",
    val official: Boolean = false,
    val publishedAt: String? = null,
    val seasonNumber: Int? = null,
    val displayName: String? = null,
    val iso6391: String? = null,
)

data class MetaPerson(
    val name: String,
    val role: String? = null,
    val photo: String? = null,
    val tmdbId: Int? = null,
)

data class MetaCompany(
    val name: String,
    val logo: String? = null,
    val tmdbId: Int? = null,
)

data class MetaLink(
    val name: String,
    val category: String,
    val url: String,
)

data class MetaVideo(
    val id: String,
    val title: String,
    val released: String? = null,
    val available: Boolean = true,
    val thumbnail: String? = null,
    val seasonPoster: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val overview: String? = null,
    val runtime: Int? = null,
    val rating: Double? = null,
    val streams: List<StreamItem> = emptyList(),
    /**
     * The episode on IMDb, when the addon numbers it its own way (anime catalogs restart each
     * season or count on past a thousand): its IMDb id, season and episode.
     */
    val imdbId: String? = null,
    val imdbSeason: Int? = null,
    val imdbEpisode: Int? = null,
    /**
     * Tivio lists: whether a source of the household has this episode (`available` there).
     * Null for other lists. An episode missing from the library stays playable and requestable.
     */
    val inLibrary: Boolean? = null,
    /** TheTVDB episode id (Tivio TVDB lists), for Trakt. */
    val tvdbId: Long? = null,
    /** TMDB episode id (`tmdb_id`, Tivio TMDB lists). Not used for trackers. */
    val tmdbId: Long? = null,
    /** Season and episode by original airing (Tivio lists), for Trakt only. */
    val airedSeason: Int? = null,
    val airedEpisode: Int? = null,
)

data class MetaDetailsUiState(
    val isLoading: Boolean = false,
    val meta: MetaDetails? = null,
    val errorMessage: String? = null,
    /**
     * Nothing failed, there are simply no details (Tivio answered 404 / `{"meta":null}` and no
     * other source had any). The UI shows a calm "no details" state instead of an error;
     * [errorMessage] is still set for screens that do not know this flag.
     */
    val noDetails: Boolean = false,
)

/**
 * Season and episode of [video] (an episode of this list) as outside services (IMDb, TMDB)
 * count them: by original airing.
 *
 * - Lists with stable episode ids (Tivio) may display another order (DVD, absolute) and send the
 *   aired numbers beside it: those, else the displayed numbers only when the list is in aired
 *   order, else null (the episode is not looked up outside rather than guessed). TMDB lists
 *   (`order: "tmdb"`) send no aired numbers: null.
 * - Other lists display aired numbers already: the displayed numbers.
 */
fun MetaDetails.outsideSeasonEpisode(video: MetaVideo): Pair<Int, Int>? {
    if (usesStableEpisodeIds) {
        val airedSeason = video.airedSeason
        val airedEpisode = video.airedEpisode
        if (airedSeason != null && airedEpisode != null) return airedSeason to airedEpisode
        if (!tivioSeries?.order.equals("aired", ignoreCase = true)) return null
    }
    val season = video.season ?: return null
    val episode = video.episode ?: return null
    return season to episode
}

/** The episode with this own id in the list, or null. */
fun MetaDetails.videoById(videoId: String?): MetaVideo? =
    videoId?.takeIf { it.isNotBlank() }?.let { id -> videos.firstOrNull { it.id == id } }
