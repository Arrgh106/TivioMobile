package com.nuvio.app.features.player.skip

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.videoById
import com.nuvio.app.features.watching.domain.stableEpisodeId

/**
 * Whether the skip-segment lookup for this episode depends on its list: the episode has its own
 * id (Tivio's `tt…:tvdb:N` or `tt…:tmdb:N`) and is not an anime (`mal:`/`kitsu:`) id, which have their own lookup.
 */
internal fun skipLookupNeedsEpisodeList(
    contentId: String?,
    videoId: String?,
    season: Int?,
    episode: Int?,
): Boolean {
    val id = videoId ?: return false
    if (id.startsWith("mal:") || id.startsWith("kitsu:")) return false
    return contentId != null && stableEpisodeId(contentId, season, episode, id) != null
}

/**
 * Season and episode to look skip segments up (or submit them) by. Skip services (IntroDB,
 * AniSkip) count by original airing; lists with stable episode ids (Tivio) may display another
 * order (DVD, absolute) and send the aired numbers beside it.
 *
 * - Episodes without an own id, and own-id episodes of a list that does not use stable ids, keep
 *   [season] and [episode] (null when either is missing).
 * - Own-id episodes of a stable list use the aired numbers of the video with that id. A list in
 *   aired order shows them already. Otherwise null: skip the lookup rather than guess.
 * - Own-id episodes of a TMDB list (`order: "tmdb"`): null. Such lists carry no aired numbers.
 * - Own-id episodes whose list is not loaded ([meta] null): null.
 */
internal fun skipLookupSeasonEpisode(
    contentId: String?,
    videoId: String?,
    season: Int?,
    episode: Int?,
    meta: MetaDetails?,
): Pair<Int, Int>? {
    val displayed = if (season != null && episode != null) season to episode else null
    if (!skipLookupNeedsEpisodeList(contentId, videoId, season, episode)) return displayed
    val list = meta ?: return null
    if (!list.usesStableEpisodeIds) return displayed
    if (list.tivioSeries?.isTmdbOrder == true) return null
    val video = list.videoById(videoId) ?: return null
    val airedSeason = video.airedSeason
    val airedEpisode = video.airedEpisode
    if (airedSeason != null && airedEpisode != null) return airedSeason to airedEpisode
    if (!list.tivioSeries?.order.equals("aired", ignoreCase = true)) return null
    val listSeason = video.season ?: return null
    val listEpisode = video.episode ?: return null
    return listSeason to listEpisode
}
