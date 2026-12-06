package com.nuvio.app.features.watching.sync

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.TivioListLoad
import com.nuvio.app.features.tracking.tivioVideoForTrackerEpisode
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watched.markKey
import com.nuvio.app.features.watched.watchedItemKey
import com.nuvio.app.features.watching.domain.stableEpisodeId

internal data class TraktWatchedProjectionCandidate(
    val item: WatchedItem,
    val contentIds: List<String>,
    /**
     * The season and episode as Trakt has them. They differ from [item]'s when the item was moved
     * onto a Tivio list; the keys under the show's other ids keep Trakt's numbering.
     */
    val trackerSeason: Int? = item.season,
    val trackerEpisode: Int? = item.episode,
)

/**
 * This Trakt mark (aired season and episode) moved onto the Tivio list [tivioList]: keyed by the
 * episode's own id and numbered as the list shows it. Null when the list has no such episode.
 */
internal fun WatchedItem.onTivioList(tivioList: MetaDetails): WatchedItem? {
    val video = tivioList.tivioVideoForTrackerEpisode(season, episode) ?: return null
    return copy(
        id = tivioList.id,
        season = video.season ?: return null,
        episode = video.episode ?: return null,
        videoId = video.id,
    )
}

/**
 * One show's Trakt marks ([traktCandidates], in Trakt's aired numbering) as the pull projects
 * them, by how the show's Tivio list loaded:
 * - Loaded: moved onto the list's episodes (own ids); marks the list has no episode for are left out.
 * - NoList: kept as Trakt has them (legacy `series:id:S:E` keys).
 * - Failed: Tivio may well have a list, so Trakt's numbers must not be used as display numbers;
 *   the show's projection from an earlier pull with its list ([previousTivioCandidates]) is kept,
 *   or nothing when there is none.
 */
internal fun projectTraktShowOnTivio(
    traktCandidates: List<TraktWatchedProjectionCandidate>,
    listLoad: TivioListLoad,
    previousTivioCandidates: List<TraktWatchedProjectionCandidate>?,
): List<TraktWatchedProjectionCandidate> = when (listLoad) {
    is TivioListLoad.Loaded -> traktCandidates.mapNotNull { candidate ->
        candidate.item.onTivioList(listLoad.meta)?.let { item -> candidate.copy(item = item) }
    }
    TivioListLoad.NoList -> traktCandidates
    is TivioListLoad.Failed -> previousTivioCandidates.orEmpty()
}

internal data class TraktWatchedProjection(
    val items: List<WatchedItem>,
    val extraWatchedKeys: Set<String>,
)

internal fun traktWatchedContentIds(
    imdb: String?,
    tmdb: Int?,
    tvdb: Int?,
    trakt: Int?,
    slug: String?,
): List<String> = buildList {
    imdb?.trim()?.takeIf(String::isNotBlank)?.let(::add)
    tmdb?.let { add("tmdb:$it") }
    trakt?.let { add("trakt:$it") }
    slug?.trim()?.takeIf(String::isNotBlank)?.let(::add)
    tvdb?.let { add("tvdb:$it") }
}.distinct()

internal fun ambiguousTraktWatchedShowIds(
    contentIdsByShow: Collection<Collection<String>>,
): Set<String> = contentIdsByShow
    .asSequence()
    .flatMap { ids -> ids.toSet().asSequence() }
    .groupingBy { it }
    .eachCount()
    .filterValues { count -> count > 1 }
    .keys

internal fun buildTraktWatchedProjection(
    candidates: Collection<TraktWatchedProjectionCandidate>,
): TraktWatchedProjection {
    val items = candidates
        .groupBy { candidate ->
            candidate.item.markKey
        }
        .mapNotNull { (_, matches) -> matches.maxByOrNull { it.item.markedAtEpochMs }?.item }
        .sortedByDescending(WatchedItem::markedAtEpochMs)
    val extraWatchedKeys = buildSet {
        candidates.forEach { candidate ->
            val item = candidate.item
            val storedKey = item.markKey
            val tivioEpisodeId = stableEpisodeId(item.id, item.season, item.episode, item.videoId)
            candidate.contentIds.forEach { contentId ->
                // A Tivio list numbers its own series differently: no Trakt-numbered key there.
                if (tivioEpisodeId != null && contentId == item.id) return@forEach
                val key = watchedItemKey(item.type, contentId, candidate.trackerSeason, candidate.trackerEpisode)
                if (key != storedKey) add(key)
            }
        }
    }
    return TraktWatchedProjection(
        items = items,
        extraWatchedKeys = extraWatchedKeys,
    )
}
