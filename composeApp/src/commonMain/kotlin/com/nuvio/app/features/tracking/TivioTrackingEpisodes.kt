package com.nuvio.app.features.tracking

import co.touchlab.kermit.Logger
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.TIVIO_META_FETCH_TIMEOUT_MS
import com.nuvio.app.features.details.TIVIO_META_UNAVAILABLE_DEFAULT_WAIT_SECONDS
import com.nuvio.app.features.details.TivioListLoad
import com.nuvio.app.features.details.listOrNull
import com.nuvio.app.features.watching.domain.TIVIO_EPISODE_ID_PATTERN
import com.nuvio.app.features.watching.domain.stableEpisodeId
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Trackers and Tivio episode lists.
 *
 * Tivio numbers a series' episodes in the library's order (DVD, absolute, …) and gives each its
 * own id (`tt0118480:tvdb:7497869`). A tracker such as Trakt knows episodes by original airing,
 * so it gets the episode's TheTVDB id or, without one, its aired season and episode; the display
 * numbers are never sent. What comes back from a tracker is matched to the Tivio episode the same
 * way and then keyed by the episode's own id.
 *
 * TMDB lists (`order: "tmdb"`, ids `…:tmdb:<TMDB episode id>`) carry neither a TVDB id nor aired
 * numbers: their episodes are never sent to a tracker (skipped, not guessed).
 */

/** How a tracker can find one episode of a Tivio list. */
internal data class TivioTrackerEpisode(
    val tvdbId: Long? = null,
    val airedSeason: Int? = null,
    val airedEpisode: Int? = null,
) {
    val hasAiredNumbers: Boolean
        get() = airedSeason != null && airedEpisode != null

    /** Nothing to send when neither the TVDB id nor the aired numbers are known. */
    val isResolvable: Boolean
        get() = tvdbId != null || hasAiredNumbers
}

internal fun MetaVideo.tivioTrackerEpisode(): TivioTrackerEpisode = TivioTrackerEpisode(
    tvdbId = tvdbId?.takeIf { it > 0L },
    airedSeason = airedSeason,
    airedEpisode = airedEpisode,
)

private val TIVIO_TVDB_EPISODE_ID = Regex(":tvdb:(\\d+)$")

/**
 * The TheTVDB episode id inside a Tivio episode id (`tt0118480:tvdb:7497869` → 7497869). Only a
 * fallback for when the episode list cannot be loaded: the list's `tvdb_id` is authoritative.
 */
internal fun tvdbIdFromTivioEpisodeId(videoId: String?): Long? =
    videoId
        ?.trim()
        ?.let { id -> TIVIO_TVDB_EPISODE_ID.find(id) }
        ?.groupValues
        ?.getOrNull(1)
        ?.toLongOrNull()
        ?.takeIf { it > 0L }

/** Whether [videoId] is an episode of a TMDB list (`…:tmdb:<id>`), which trackers never get. */
internal fun isTmdbListEpisodeId(videoId: String?): Boolean =
    videoId?.trim()?.let(TIVIO_EPISODE_ID_PATTERN::matchEntire)?.groupValues?.getOrNull(2) == "tmdb"

/**
 * How a tracker can find the Tivio episode [videoId]: from its entry in [tivioList] when the list
 * is loaded and has it, completed by the TVDB id inside the episode id. An episode of a TMDB list
 * (by its id or by the list's order) is not resolvable: nothing is sent for it.
 */
internal fun tivioTrackerEpisodeFor(tivioList: MetaDetails?, videoId: String): TivioTrackerEpisode {
    if (isTmdbListEpisodeId(videoId)) return TivioTrackerEpisode()
    if (tivioList?.tivioSeries?.isTmdbOrder == true) return TivioTrackerEpisode()
    val fromList = tivioList
        ?.takeIf { it.usesStableEpisodeIds }
        ?.videos
        ?.firstOrNull { video -> video.id == videoId }
        ?.tivioTrackerEpisode()
    val fromId = tvdbIdFromTivioEpisodeId(videoId)
    return fromList?.copy(tvdbId = fromList.tvdbId ?: fromId) ?: TivioTrackerEpisode(tvdbId = fromId)
}

/**
 * The episode of this Tivio list that a tracker reports by its TVDB id or by its aired season and
 * episode. Null for lists not from Tivio and for episodes the list does not have (for instance the
 * second part of a double episode that Tivio lists once).
 */
internal fun MetaDetails.tivioVideoForTrackerEpisode(
    season: Int?,
    episode: Int?,
    tvdbId: Long? = null,
): MetaVideo? {
    if (!usesStableEpisodeIds) return null
    // A TMDB list has no TVDB ids or aired numbers: nothing a tracker sends matches it.
    if (tivioSeries?.isTmdbOrder == true) return null
    if (tvdbId != null && tvdbId > 0L) {
        videos.firstOrNull { video -> video.tvdbId == tvdbId }?.let { return it }
    }
    if (season == null || episode == null) return null
    return videos.firstOrNull { video -> video.airedSeason == season && video.airedEpisode == episode }
}

/**
 * The episode of this Tivio list a progress row stands for: by its own id when the row has one
 * (written by the app), else by its numbers taken as a tracker's aired numbers.
 */
internal fun MetaDetails.tivioVideoForProgress(entry: WatchProgressEntry): MetaVideo? {
    if (!usesStableEpisodeIds) return null
    val ownId = stableEpisodeId(entry.parentMetaId, entry.seasonNumber, entry.episodeNumber, entry.videoId)
    if (ownId != null) return videos.firstOrNull { video -> video.id == ownId }
    val video = tivioVideoForTrackerEpisode(entry.seasonNumber, entry.episodeNumber) ?: return null
    // The row must stay under the series it belongs to, or its own-id key would not apply.
    return video.takeIf { stableEpisodeId(entry.parentMetaId, video.season, video.episode, video.id) != null }
}

/** This row keyed by the Tivio episode's own id and numbered as the list shows it. */
internal fun WatchProgressEntry.onTivioEpisode(video: MetaVideo): WatchProgressEntry = copy(
    videoId = video.id,
    seasonNumber = video.season ?: seasonNumber,
    episodeNumber = video.episode ?: episodeNumber,
)

/**
 * The Tivio episode list of series [contentId], told apart from "Tivio has none" and "Tivio
 * failed / did not answer in time": a failure must not be taken for a missing list, or marks
 * would be keyed by numbers that mean another episode there. Only tracker code calls this, so
 * nothing is loaded while no tracker is connected. Only the Tivio add-on is asked (no other
 * add-on, no enrichment); its answers are kept for a while, and lists the details screen loads
 * from Tivio refresh them. When Tivio fails, a Tivio list the details screen still holds is used
 * instead. A list that is not a Tivio list counts as none.
 */
internal suspend fun loadTivioListState(
    contentId: String,
    timeoutMs: Long = TIVIO_LIST_LOAD_TIMEOUT_MS,
    refresh: Boolean = false,
    retryUnavailable: Boolean = true,
): TivioListLoad {
    val id = contentId.trim().takeIf(String::isNotEmpty) ?: return TivioListLoad.NoList
    // The repository logs Tivio's own failures.
    val load = try {
        // withTimeoutOrNull, not a catch: an outer caller's timeout must still cancel the caller.
        withTimeoutOrNull(timeoutMs) {
            MetaDetailsRepository.fetchTivioSeriesList(id, refresh = refresh, retryUnavailable = retryUnavailable)
        } ?: run {
            trackingLog.w { "Loading the Tivio list of $id timed out after $timeoutMs ms" }
            TivioListLoad.Failed("timed out")
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        // The message may carry the add-on URL with its per-profile key: log the type only.
        trackingLog.w { "Loading the Tivio list of $id failed: ${error::class.simpleName}" }
        TivioListLoad.Failed("error ${error::class.simpleName}")
    }
    return when {
        load is TivioListLoad.Loaded && !load.meta.usesStableEpisodeIds -> TivioListLoad.NoList
        load is TivioListLoad.Failed && !refresh ->
            MetaDetailsRepository.peek(type = "series", id = id)
                ?.takeIf { it.usesStableEpisodeIds }
                ?.let(TivioListLoad::Loaded)
                ?: load
        else -> load
    }
}

/**
 * [loadTivioListState] for a lookup of the Tivio episodes [episodeIds]: when the kept list lacks
 * one of them (episodes added since it was loaded), it is loaded again once, from Tivio itself.
 */
internal suspend fun loadTivioListCovering(
    contentId: String,
    episodeIds: Collection<String>,
): TivioListLoad {
    val load = loadTivioListState(contentId)
    if (load !is TivioListLoad.Loaded || episodeIds.isEmpty()) return load
    val known = load.meta.videos.mapTo(mutableSetOf()) { video -> video.id }
    val missing = episodeIds.filterNot(known::contains)
    if (missing.isEmpty()) return load
    trackingLog.i { "Tivio list of ${contentId.trim()} lacks ${missing.size} episode(s), e.g. ${missing.first()}; reloading it" }
    return when (val reloaded = loadTivioListState(contentId, refresh = true)) {
        // Still the earlier list beats none while Tivio is failing.
        is TivioListLoad.Failed -> load
        else -> reloaded
    }
}

/** The Tivio list for a lookup of episode [episodeId], or null (see [loadTivioListCovering]). */
internal suspend fun loadTivioEpisodeListFor(contentId: String, episodeId: String): MetaDetails? =
    loadTivioListCovering(contentId, listOf(episodeId)).listOrNull

private val trackingLog = Logger.withTag("TivioTracking")

/** The own id of the Tivio episode this reference points at, or null for any other media. */
internal fun TrackingMediaReference.tivioEpisodeId(): String? {
    if (kind == TrackingMediaKind.MOVIE) return null
    val catalogReference = catalog ?: return null
    return stableEpisodeId(
        contentId = catalogReference.contentId,
        seasonNumber = episode?.season,
        episodeNumber = episode?.number,
        videoId = catalogReference.videoId,
    )
}

/**
 * This reference for trackers that know episodes by season and number only (Simkl, MDBList): a
 * Tivio episode gets its aired season and episode (and TVDB id) from [tivioList] instead of the
 * list's display numbers. Any other media is returned unchanged; a Tivio episode whose aired
 * numbers are unknown gives null and is not sent.
 */
internal fun TrackingMediaReference.withTivioAiredEpisode(tivioList: MetaDetails?): TrackingMediaReference? {
    val episodeId = tivioEpisodeId() ?: return this
    val tracker = tivioTrackerEpisodeFor(tivioList, episodeId)
    val season = tracker.airedSeason ?: return null
    val number = tracker.airedEpisode ?: return null
    return copy(
        episode = (episode ?: TrackingEpisode(number = number)).copy(
            season = season,
            number = number,
            tvdbId = tracker.tvdbId,
            usesTvdbSeasonMapping = false,
        ),
    )
}

/** [withTivioAiredEpisode] with the series' Tivio list loaded; logs a Tivio episode left out. */
internal suspend fun TrackingMediaReference.resolveTivioAiredEpisode(tracker: String): TrackingMediaReference? {
    val episodeId = tivioEpisodeId() ?: return this
    val load = loadTivioListCovering(catalog?.contentId.orEmpty(), listOf(episodeId))
    return withTivioAiredEpisode(load.listOrNull) ?: run {
        trackingLog.w { "Skipped 1 Tivio episode for $tracker (${load.skipReason()}): $episodeId" }
        null
    }
}

/** Why a Tivio episode could not be sent to a tracker by aired numbers, for logs. */
internal fun TivioListLoad.skipReason(): String = when (this) {
    is TivioListLoad.Failed -> "Tivio list failed to load: $reason"
    TivioListLoad.NoList -> "no Tivio list"
    is TivioListLoad.Loaded -> "no aired numbers"
}

/** Whether Tivio could serve a list for [contentId]: it takes IMDb ids, `tvdb:<id>` and `tmdb:<id>`. */
internal fun isTivioListCandidateId(contentId: String?): Boolean {
    val id = contentId?.trim().orEmpty()
    return id.startsWith("tt") || id.startsWith("tvdb:", ignoreCase = true) || id.startsWith("tmdb:", ignoreCase = true)
}

/**
 * For single lookups (scrobble, one episode): room for a 503, its default `Retry-After` wait and
 * the one retry, each request at most [TIVIO_META_FETCH_TIMEOUT_MS].
 */
internal const val TIVIO_LIST_LOAD_TIMEOUT_MS =
    2 * TIVIO_META_FETCH_TIMEOUT_MS + TIVIO_META_UNAVAILABLE_DEFAULT_WAIT_SECONDS * 1_000L + 1_000L

/**
 * For bulk loads of many shows (Trakt watched sync), which skip the 503 retry: longer than one
 * Tivio fetch, so a slow answer is still used, but an outage does not add a retry per show.
 */
internal const val TIVIO_BULK_LIST_LOAD_TIMEOUT_MS = TIVIO_META_FETCH_TIMEOUT_MS + 2_500L
