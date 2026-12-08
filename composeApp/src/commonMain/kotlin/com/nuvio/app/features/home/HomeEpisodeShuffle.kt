package com.nuvio.app.features.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.shuffle.EpisodeShuffle
import com.nuvio.app.features.shuffle.EpisodeShuffleProfile
import com.nuvio.app.features.shuffle.EpisodeShuffleRepository
import com.nuvio.app.features.shuffle.ShuffleSurface
import com.nuvio.app.features.shuffle.shuffleEpisodeProgress
import com.nuvio.app.features.shuffle.watchedShuffleEpisodes
import com.nuvio.app.features.watching.domain.stableEpisodeId
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.buildContinueWatchingEpisodeSubtitle
import com.nuvio.app.features.watchprogress.toUpNextContinueWatchingItem
import com.nuvio.app.features.watchprogress.toContinueWatchingItem
import kotlinx.coroutines.CancellationException

@Composable
internal fun rememberShuffleHomeItems(
    profileId: Int,
    items: List<ContinueWatchingItem>,
    candidates: List<CompletedSeriesCandidate>,
    progress: List<WatchProgressEntry>,
    watchedKeys: Set<String>,
    visibleProgress: List<WatchProgressEntry>,
): List<ContinueWatchingItem> {
    val profile by remember {
        EpisodeShuffleRepository.ensureLoaded()
        EpisodeShuffleRepository.uiState
    }.collectAsStateWithLifecycle()
    // Shared per profile, so a new engine (another host taking over the rows) keeps the shuffled
    // episodes; a new visit starts only when Home is shown again (HomeContinueWatchingShare).
    val shuffleVisits by HomeContinueWatchingShare.shuffleVisits.collectAsState()
    val visit = HomeContinueWatchingShare.shuffleVisit(shuffleVisits, profileId)
    val content = remember(items, candidates, profile) {
        (items.map { it.parentMetaId to it.parentMetaType } + candidates.map { it.content.id to it.content.type })
            .distinctBy { it.first }.filter { (id, type) -> profile.settings(id, type).enabled }
    }
    // Seeded from the details cache, so a fresh composition (e.g. another host taking over the
    // rows) shows the shuffled items at once instead of flickering until the fetch below.
    var metadata by remember(profileId) {
        mutableStateOf(
            content.mapNotNull { (id, type) -> MetaDetailsRepository.peek(type, id)?.let { id to it } }.toMap(),
        )
    }
    val active = LocalScreenActive.current
    LaunchedEffect(profileId, content, visit, active) {
        // Fetch only while a screen showing the rows is visible.
        if (!active) return@LaunchedEffect
        for ((id, type) in content) {
            val meta = MetaDetailsRepository.peek(type, id) ?: try {
                MetaDetailsRepository.fetch(type, id)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                null
            }
            if (meta != null) metadata = metadata + (id to meta)
        }
    }
    return remember(profileId, profile, items, candidates, progress, watchedKeys, visit, metadata, visibleProgress) {
        val resumes = visibleProgress.filter {
            profile.settings(it.parentMetaId, it.parentMetaType).enabled &&
                !it.isEffectivelyCompleted && (it.lastPositionMs > 0 || it.progressFraction > 0)
        }.groupBy { it.parentMetaId }.mapValues { (_, entries) -> entries.maxBy { it.lastUpdatedEpochMs } }
        val withResumes = items.map { item ->
            val resume = resumes[item.parentMetaId]
            if (resume == null || (!item.isNextUp && item.videoId == resume.videoId)) item
            else resume.toContinueWatchingItem()
        }
        val seeds = candidates.filter { candidate ->
            items.none { it.parentMetaId == candidate.content.id } &&
                profile.settings(candidate.content.id, candidate.content.type).enabled
        }.mapNotNull { candidate ->
            val meta = metadata[candidate.content.id] ?: return@mapNotNull null
            val video = meta.videos.firstOrNull() ?: return@mapNotNull null
            candidate.toContinueWatchingSeed(meta).toUpNextContinueWatchingItem(video)
        }
        applyHomeShuffle(withResumes + seeds, profileId, profile, progress, watchedKeys,
            EpisodeShuffleRepository.shuffle, visit,
            episodeIdsAreStable = { id -> metadata[id]?.usesStableEpisodeIds == true },
        ) { id -> metadata[id]?.videos }
    }
}

internal fun applyHomeShuffle(
    items: List<ContinueWatchingItem>,
    profileId: Int,
    profile: EpisodeShuffleProfile,
    progress: List<WatchProgressEntry>,
    watchedKeys: Set<String>,
    shuffle: EpisodeShuffle,
    visit: Long,
    episodeIdsAreStable: (String) -> Boolean = { false },
    videos: (String) -> List<MetaVideo>?,
): List<ContinueWatchingItem> {
    val resumable = items.filter {
        !it.isNextUp && profile.settings(it.parentMetaId, it.parentMetaType).enabled
    }.groupBy { it.parentMetaId }.mapValues { (_, entries) ->
        entries.maxBy { item ->
            // Episodes with their own id (Tivio lists) are matched by id: their numbers may be stale.
            val ownId = if (episodeIdsAreStable(item.parentMetaId)) {
                stableEpisodeId(item.parentMetaId, item.seasonNumber, item.episodeNumber, item.videoId)
            } else {
                null
            }
            progress.filter {
                val sameEpisode = if (ownId != null) {
                    it.videoId == ownId
                } else {
                    it.seasonNumber == item.seasonNumber && it.episodeNumber == item.episodeNumber
                }
                it.parentMetaId == item.parentMetaId && sameEpisode
            }.maxOfOrNull { it.lastUpdatedEpochMs } ?: 0L
        }
    }
    return items.mapNotNull { item ->
        val settings = profile.settings(item.parentMetaId, item.parentMetaType)
        if (!settings.enabled) return@mapNotNull item
        val resume = resumable[item.parentMetaId]
        if (resume != null) return@mapNotNull item.takeIf { it == resume }?.copy(shufflePlayback = true)
        val catalogue = videos(item.parentMetaId) ?: return@mapNotNull null
        val watched = watchedShuffleEpisodes(item.parentMetaId, item.parentMetaType, catalogue, watchedKeys)
        val episodeProgress = shuffleEpisodeProgress(
            item.parentMetaId, progress, catalogue, episodeIdsAreStable(item.parentMetaId),
        )
        val selected = shuffle.select(
            profileId, item.parentMetaId, catalogue, settings.includeWatched,
            watched, episodeProgress, ShuffleSurface.HOME, visit = visit,
        ) ?: return@mapNotNull null
        item.copy(
            videoId = selected.id, seasonNumber = selected.season, episodeNumber = selected.episode,
            episodeTitle = selected.title, episodeThumbnail = selected.thumbnail,
            pauseDescription = selected.overview, imageUrl = selected.thumbnail ?: item.background ?: item.poster,
            subtitle = buildContinueWatchingEpisodeSubtitle(selected.season, selected.episode, selected.title),
            released = selected.released, shufflePlayback = true,
            isWatched = (selected.season to selected.episode) in watched ||
                episodeProgress[selected.season to selected.episode]?.isEffectivelyCompleted == true,
            isReleaseAlert = false, isNewSeasonRelease = false,
        )
    }.distinctBy { if (it.shufflePlayback) it.parentMetaId else "${it.parentMetaId}:${it.videoId}" }
}
