package com.nuvio.app.features.shuffle

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.SeriesPrimaryAction
import com.nuvio.app.features.details.playLabel
import com.nuvio.app.features.details.resumeLabel
import com.nuvio.app.features.watching.application.WatchingState
import com.nuvio.app.features.watching.domain.stableEpisodeId
import com.nuvio.app.features.watchprogress.WatchProgressEntry

internal fun watchedShuffleEpisodes(
    contentId: String,
    contentType: String,
    videos: List<MetaVideo>,
    watchedKeys: Set<String>,
): Set<Pair<Int, Int>> = videos.mapNotNull { video ->
    val season = video.season ?: return@mapNotNull null
    val episode = video.episode ?: return@mapNotNull null
    (season to episode).takeIf {
        WatchingState.isEpisodeWatched(watchedKeys, contentType, contentId, video)
    }
}.toSet()

/**
 * Progress by (season, episode) as the shuffle counts. With [episodeIdsAreStable] (Tivio lists) an
 * entry of an episode with its own id takes the numbers that episode has in [videos] now (its own
 * may be from an older order) and is left out when the episode is no longer in the list.
 */
internal fun shuffleEpisodeProgress(
    contentId: String,
    entries: Collection<WatchProgressEntry>,
    videos: List<MetaVideo> = emptyList(),
    episodeIdsAreStable: Boolean = false,
): Map<Pair<Int, Int>, WatchProgressEntry> {
    val currentById = if (episodeIdsAreStable) videos.associateBy { it.id } else emptyMap()
    return entries
        .filter { it.parentMetaId == contentId }
        .mapNotNull { entry ->
            entry.shuffleNumbers(contentId, currentById, episodeIdsAreStable)?.let { numbers -> numbers to entry }
        }
        .groupBy({ it.first }, { it.second })
        .mapValues { (_, progress) -> progress.maxBy { it.lastUpdatedEpochMs } }
}

private fun WatchProgressEntry.shuffleNumbers(
    contentId: String,
    currentById: Map<String, MetaVideo>,
    episodeIdsAreStable: Boolean,
): Pair<Int, Int>? {
    if (episodeIdsAreStable) {
        stableEpisodeId(contentId, seasonNumber, episodeNumber, videoId)?.let { ownId ->
            return currentById[ownId]?.shuffleNumbers()
        }
    }
    val season = seasonNumber ?: return null
    val episode = episodeNumber ?: return null
    return season to episode
}

/**
 * The (season, episode) of the playing episode as the shuffle counts: for an episode with its own
 * id in a list with [episodeIdsAreStable] the numbers it has in [videos] now (null when it is not
 * in the list), otherwise [seasonNumber] and [episodeNumber].
 */
internal fun shuffleCurrentEpisode(
    contentId: String,
    videos: List<MetaVideo>,
    episodeIdsAreStable: Boolean,
    seasonNumber: Int?,
    episodeNumber: Int?,
    videoId: String?,
): Pair<Int, Int>? {
    if (episodeIdsAreStable) {
        stableEpisodeId(contentId, seasonNumber, episodeNumber, videoId)?.let { ownId ->
            return videos.firstOrNull { it.id == ownId }?.shuffleNumbers()
        }
    }
    val season = seasonNumber ?: return null
    val episode = episodeNumber ?: return null
    return season to episode
}

private fun MetaVideo.shuffleNumbers(): Pair<Int, Int>? {
    val seasonNumber = season ?: return null
    val episodeNumber = episode ?: return null
    return seasonNumber to episodeNumber
}

internal fun MetaDetails.shufflePrimaryAction(
    profileId: Int,
    settings: EpisodeShuffleSettings,
    entries: List<WatchProgressEntry>,
    watchedKeys: Set<String>,
    visit: Long,
    shuffle: EpisodeShuffle = EpisodeShuffleRepository.shuffle,
    surface: ShuffleSurface = ShuffleSurface.DETAIL,
): SeriesPrimaryAction? {
    val resume = entries.filter {
        it.parentMetaId == id && it.seasonNumber != null && it.episodeNumber != null &&
            it.videoId.isNotBlank() && !it.isEffectivelyCompleted &&
            (it.lastPositionMs > 0 || it.progressFraction > 0)
    }.maxByOrNull { it.lastUpdatedEpochMs }
    if (resume != null) {
        // Episodes with their own id resume under the numbers they have in the list now.
        val current = if (usesStableEpisodeIds) {
            shuffleCurrentEpisode(id, videos, true, resume.seasonNumber, resume.episodeNumber, resume.videoId)
        } else {
            null
        }
        val renumbered = current?.let { (season, episode) ->
            resume.copy(seasonNumber = season, episodeNumber = episode)
        } ?: resume
        return SeriesPrimaryAction(
            label = renumbered.resumeLabel(), videoId = resume.videoId,
            seasonNumber = renumbered.seasonNumber, episodeNumber = renumbered.episodeNumber,
            episodeTitle = resume.episodeTitle, episodeThumbnail = resume.episodeThumbnail,
            resumePositionMs = resume.lastPositionMs,
        )
    }
    val selected = shuffle.select(
        profileId, id, videos, settings.includeWatched,
        watchedShuffleEpisodes(id, type, videos, watchedKeys),
        shuffleEpisodeProgress(id, entries, videos, usesStableEpisodeIds),
        surface, visit = visit,
    ) ?: return null
    return SeriesPrimaryAction(
        label = selected.playLabel(), videoId = selected.id,
        seasonNumber = selected.season, episodeNumber = selected.episode,
        episodeTitle = selected.title, episodeThumbnail = selected.thumbnail,
        resumePositionMs = null,
    )
}
