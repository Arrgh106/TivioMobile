package com.nuvio.app.features.player

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.videoById

/**
 * The numbers the episode with [videoId] has in [meta]'s list now, for lists whose episodes are
 * known by their own id (Tivio). Numbers passed along with such an id (progress entries, launch
 * arguments) may be stale when the list's order changed since. Null for other lists or when the
 * episode is not in the list.
 */
internal fun stableListEpisodeNumbers(meta: MetaDetails?, videoId: String?): Pair<Int, Int>? {
    if (meta?.usesStableEpisodeIds != true) return null
    val video = meta.videoById(videoId) ?: return null
    val season = video.season ?: return null
    val episode = video.episode ?: return null
    return season to episode
}

/**
 * Whether [episode] is the one playing. Lists with stable episode ids compare the id (their
 * numbers are display numbers that may change); others compare season and episode as before.
 */
internal fun isCurrentPlayerEpisode(
    episode: MetaVideo,
    currentSeason: Int?,
    currentEpisode: Int?,
    currentVideoId: String?,
    episodeIdsAreStable: Boolean,
): Boolean {
    if (episodeIdsAreStable && !currentVideoId.isNullOrBlank()) return episode.id == currentVideoId
    return episode.season == currentSeason && episode.episode == currentEpisode
}
