package com.nuvio.app.features.watching.domain

import com.nuvio.app.core.i18n.localizedPlayLabel
import com.nuvio.app.core.i18n.localizedResumeLabel
import com.nuvio.app.core.i18n.localizedUpNextLabel

const val DefaultContinueWatchingLimit = 20

private val watchingProgressRecencyComparator =
    compareBy<WatchingProgressRecord> { record -> record.lastUpdatedEpochMs }
        .thenBy { record -> record.seasonNumber ?: 0 }
        .thenBy { record -> record.episodeNumber ?: 0 }
        .thenBy(WatchingProgressRecord::lastPositionMs)
        .thenBy(WatchingProgressRecord::isCompleted)
        .thenBy(WatchingProgressRecord::identityKey)
        .thenBy(WatchingProgressRecord::videoId)

internal fun String?.isSeriesLikeWatchingContentType(): Boolean {
    val type = this?.trim() ?: return false
    return type.equals("series", ignoreCase = true) ||
        type.equals("tv", ignoreCase = true) ||
        type.equals("show", ignoreCase = true) ||
        type.equals("tvshow", ignoreCase = true)
}

private fun WatchingContentRef.matchesWatchingContent(content: WatchingContentRef): Boolean {
    val bothSeriesLike = type.isSeriesLikeWatchingContentType() &&
        content.type.isSeriesLikeWatchingContentType()
    return if (bothSeriesLike) {
        id.trim() == content.id.trim()
    } else {
        this == content
    }
}

fun resumeProgressForSeries(
    content: WatchingContentRef,
    progressRecords: List<WatchingProgressRecord>,
): WatchingProgressRecord? = progressRecords
    .filter { record -> record.content.matchesWatchingContent(content) }
    .maxWithOrNull(watchingProgressRecencyComparator)
    ?.takeUnless { record -> record.isCompleted }

fun continueWatchingProgressEntries(
    progressRecords: List<WatchingProgressRecord>,
    limit: Int = DefaultContinueWatchingLimit,
): List<WatchingProgressRecord> {
    val (seriesEntries, nonSeriesEntries) = progressRecords.partition { record ->
        record.content.type.isSeriesLikeWatchingContentType() ||
            (record.seasonNumber != null && record.episodeNumber != null)
    }
    val latestPerSeries = seriesEntries
        .groupBy { record -> record.content.id.trim() }
        .values
        .mapNotNull { entries -> entries.maxWithOrNull(watchingProgressRecencyComparator) }

    return (nonSeriesEntries + latestPerSeries)
        .filterNot { record -> record.isCompleted }
        .sortedByDescending { record -> record.lastUpdatedEpochMs }
        .take(limit)
}

fun shouldPreferResume(
    resumeRecord: WatchingProgressRecord?,
    latestCompletedEpisode: WatchingCompletedEpisode?,
): Boolean = resumeRecord != null &&
    (latestCompletedEpisode == null || resumeRecord.lastUpdatedEpochMs > latestCompletedEpisode.markedAtEpochMs)

fun nextReleasedEpisodeAfter(
    content: WatchingContentRef,
    episodes: List<WatchingReleasedEpisode>,
    seasonNumber: Int?,
    episodeNumber: Int?,
    todayIsoDate: String,
    showUnairedNextUp: Boolean = false,
    videoId: String? = null,
): WatchingReleasedEpisode? {
    val sortedEpisodes = episodes.sortedWith(
        compareBy<WatchingReleasedEpisode>({ normalizeSeasonNumber(it.seasonNumber) }, { it.episodeNumber ?: 0 }),
    )
    val listHasOwnIds = sortedEpisodes.any { episode ->
        stableEpisodeId(content.id, episode.seasonNumber, episode.episodeNumber, episode.videoId) != null
    }
    val seedId = stableEpisodeId(content.id, seasonNumber, episodeNumber, videoId)
    // A list with own ids numbers episodes for display only: a seed without an own id cannot be placed in it.
    if (listHasOwnIds && seedId == null) return null
    var watchedIndex = if (seedId != null) {
        // An episode with its own id is found by it, whatever its numbers were when it was watched.
        // A list without that id (e.g. the Cinemeta fallback while Tivio is down) cannot place it:
        // its numbers there may belong to another episode.
        sortedEpisodes.indexOfFirst { episode -> episode.videoId == seedId }
    } else {
        val watchedVideoId = buildPlaybackVideoId(content, seasonNumber, episodeNumber)
        sortedEpisodes.indexOfFirst { episode ->
            buildPlaybackVideoId(content, episode.seasonNumber, episode.episodeNumber) == watchedVideoId
        }
    }

    // Fallback: if the seed wasn't found by season+episode (anime with absolute
    // numbering on Trakt vs multi-season on addon), try global index matching.
    if (watchedIndex < 0 && !listHasOwnIds && seedId == null && seasonNumber != null && episodeNumber != null) {
        val mainEpisodes = sortedEpisodes.filter { episode -> normalizeSeasonNumber(episode.seasonNumber) > 0 }
        val addonSeasons = mainEpisodes.mapTo(mutableSetOf()) { episode ->
            normalizeSeasonNumber(episode.seasonNumber)
        }
        if (seasonNumber == 1 && addonSeasons.size > 1 && episodeNumber > 0) {
            val globalIndex = episodeNumber - 1
            if (globalIndex in mainEpisodes.indices) {
                watchedIndex = sortedEpisodes.indexOf(mainEpisodes[globalIndex])
            }
        }
    }

    if (watchedIndex < 0) return null

    val watchedEpisodeSeason = sortedEpisodes[watchedIndex].seasonNumber
    val candidates = sortedEpisodes
        .drop(watchedIndex + 1)
        .filter { episode ->
            shouldSurfaceNextEpisode(
                watchedSeasonNumber = watchedEpisodeSeason,
                candidateSeasonNumber = episode.seasonNumber,
                todayIsoDate = todayIsoDate,
                releasedDate = episode.releasedDate,
                showUnairedNextUp = showUnairedNextUp,
                available = episode.available,
            )
        }
    return candidates.firstOrNull { normalizeSeasonNumber(it.seasonNumber) > 0 }
}

fun decideSeriesPrimaryAction(
    content: WatchingContentRef,
    episodes: List<WatchingReleasedEpisode>,
    progressRecords: List<WatchingProgressRecord>,
    watchedRecords: List<WatchingWatchedRecord>,
    todayIsoDate: String,
    preferFurthestEpisode: Boolean = true,
    showUnairedNextUp: Boolean = false,
    defaultVideoId: String? = null,
    allowRewatch: Boolean = false,
): WatchingSeriesPrimaryAction? {
    // Records saved under an older order carry its numbers; the list's own ids give today's.
    val currentProgressRecords = progressRecords.renumberedBy(content, episodes)
    val resumeRecord = resumeProgressForSeries(
        content = content,
        progressRecords = currentProgressRecords,
    )
    val latestCompletedEpisode = latestCompletedSeriesEpisode(
        content = content,
        progressRecords = currentProgressRecords,
        watchedRecords = watchedRecords.renumberedWatchedBy(content, episodes),
        preferFurthestEpisode = preferFurthestEpisode,
    )

    if (shouldPreferResume(resumeRecord = resumeRecord, latestCompletedEpisode = latestCompletedEpisode)) {
        return resumeRecord?.toResumeAction()
    }

    val nextEpisode = if (latestCompletedEpisode != null) {
        nextReleasedEpisodeAfter(
            content = content,
            episodes = episodes,
            seasonNumber = latestCompletedEpisode.seasonNumber,
            episodeNumber = latestCompletedEpisode.episodeNumber,
            todayIsoDate = todayIsoDate,
            showUnairedNextUp = showUnairedNextUp,
            videoId = latestCompletedEpisode.videoId,
        )
    } else {
        null
    }

    if (latestCompletedEpisode != null && nextEpisode == null && !allowRewatch) return null

    val playbackEpisode = nextEpisode ?: run {
        val sorted = episodes
            .sortedWith(compareBy<WatchingReleasedEpisode>({ normalizeSeasonNumber(it.seasonNumber) }, { it.episodeNumber ?: 0 }))
        val released = sorted.filter { episode ->
            isReleasedBy(
                todayIsoDate = todayIsoDate,
                releasedDate = episode.releasedDate,
                available = episode.available,
            )
        }
        defaultVideoId?.takeIf { latestCompletedEpisode == null }
            ?.let { videoId -> released.firstOrNull { it.videoId == videoId } }
            ?: released.firstOrNull { normalizeSeasonNumber(it.seasonNumber) > 0 }
            ?: released.firstOrNull()
    }

    return playbackEpisode?.let { episode ->
        WatchingSeriesPrimaryAction(
            label = if (nextEpisode != null) {
                upNextLabel(episode.seasonNumber, episode.episodeNumber)
            } else {
                playLabel(episode.seasonNumber, episode.episodeNumber)
            },
            videoId = buildPlaybackVideoId(
                content = content,
                seasonNumber = episode.seasonNumber,
                episodeNumber = episode.episodeNumber,
                fallbackVideoId = episode.videoId,
            ),
            seasonNumber = episode.seasonNumber,
            episodeNumber = episode.episodeNumber,
            episodeTitle = episode.title,
            episodeThumbnail = episode.thumbnail,
            resumePositionMs = null,
        )
    }
}

/**
 * The id an episode is played and remembered by. An episode with its own id (see
 * [stableEpisodeId]) keeps it; otherwise the id is built from its numbers, as Cinemeta names it.
 */
fun buildPlaybackVideoId(
    content: WatchingContentRef,
    seasonNumber: Int?,
    episodeNumber: Int?,
    fallbackVideoId: String? = null,
): String =
    stableEpisodeId(content.id, seasonNumber, episodeNumber, fallbackVideoId)
        ?: if (seasonNumber != null && episodeNumber != null) {
            "${content.id}:$seasonNumber:$episodeNumber"
        } else {
            fallbackVideoId?.takeIf { it.isNotBlank() } ?: content.id
        }

fun playLabel(seasonNumber: Int?, episodeNumber: Int?): String =
    localizedPlayLabel(seasonNumber = seasonNumber, episodeNumber = episodeNumber)

fun upNextLabel(seasonNumber: Int?, episodeNumber: Int?): String =
    localizedUpNextLabel(seasonNumber = seasonNumber, episodeNumber = episodeNumber)

fun resumeLabel(seasonNumber: Int?, episodeNumber: Int?): String =
    localizedResumeLabel(seasonNumber = seasonNumber, episodeNumber = episodeNumber)

private fun WatchingProgressRecord.toResumeAction(): WatchingSeriesPrimaryAction =
    WatchingSeriesPrimaryAction(
        label = resumeLabel(seasonNumber = seasonNumber, episodeNumber = episodeNumber),
        videoId = videoId,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
        episodeTitle = episodeTitle,
        episodeThumbnail = episodeThumbnail,
        resumePositionMs = lastPositionMs,
    )

/**
 * Records of episodes with their own id take the numbers those episodes have in [episodes] now,
 * so "furthest watched" follows the current order even if it changed since.
 */
internal fun List<WatchingProgressRecord>.renumberedBy(
    content: WatchingContentRef,
    episodes: List<WatchingReleasedEpisode>,
): List<WatchingProgressRecord> {
    val current = episodes.currentNumbersById(content)
    if (current.isEmpty()) return this
    return map { record ->
        val episode = stableEpisodeId(content.id, record.seasonNumber, record.episodeNumber, record.videoId)
            ?.let(current::get) ?: return@map record
        record.copy(seasonNumber = episode.seasonNumber, episodeNumber = episode.episodeNumber)
    }
}

internal fun List<WatchingWatchedRecord>.renumberedWatchedBy(
    content: WatchingContentRef,
    episodes: List<WatchingReleasedEpisode>,
): List<WatchingWatchedRecord> {
    val current = episodes.currentNumbersById(content)
    if (current.isEmpty()) return this
    return map { record ->
        val episode = stableEpisodeId(content.id, record.seasonNumber, record.episodeNumber, record.videoId)
            ?.let(current::get) ?: return@map record
        record.copy(seasonNumber = episode.seasonNumber, episodeNumber = episode.episodeNumber)
    }
}

private fun List<WatchingReleasedEpisode>.currentNumbersById(
    content: WatchingContentRef,
): Map<String, WatchingReleasedEpisode> =
    mapNotNull { episode ->
        stableEpisodeId(content.id, episode.seasonNumber, episode.episodeNumber, episode.videoId)
            ?.let { id -> id to episode }
    }.toMap()
