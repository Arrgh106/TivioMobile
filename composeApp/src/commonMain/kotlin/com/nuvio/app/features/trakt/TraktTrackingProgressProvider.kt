package com.nuvio.app.features.trakt

import co.touchlab.kermit.Logger
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.tracking.TrackingProgressProvider
import com.nuvio.app.features.tracking.TrackingProgressSnapshot
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.details.TivioListLoad
import com.nuvio.app.features.tracking.loadTivioEpisodeListFor
import com.nuvio.app.features.tracking.loadTivioListCovering
import com.nuvio.app.features.tracking.onTivioEpisode
import com.nuvio.app.features.tracking.tivioTrackerEpisodeFor
import com.nuvio.app.features.tracking.tivioVideoForProgress
import com.nuvio.app.features.watching.domain.stableEpisodeId
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressSourceTraktPlayback
import com.nuvio.app.features.watchprogress.buildPlaybackVideoId
import com.nuvio.app.features.watchprogress.shouldUseAsCompletedSeedForContinueWatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

object TraktTrackingProgressProvider : TrackingProgressProvider {
    private val log = Logger.withTag("TraktProgressPort")

    override val providerId: TrackingProviderId = TrackingProviderId.TRAKT
    override val changes: Flow<Unit> = TraktProgressRepository.uiState.map { Unit }
    override val providesCompleteMetadata: Boolean = true
    override val ownsCompletedHistoryProjection: Boolean = true
    override fun showIdSiblings() = TraktProgressRepository.getShowIdSiblings()

    override fun continueWatchingCutoffEpochMs(daysCap: Int, nowEpochMs: Long): Long? {
        val normalizedDaysCap = normalizeTraktContinueWatchingDaysCap(daysCap)
        if (normalizedDaysCap == TRAKT_CONTINUE_WATCHING_DAYS_CAP_ALL) return null
        return nowEpochMs - normalizedDaysCap.toLong() * MILLIS_PER_DAY
    }

    override fun shouldUseAsNextUpSeed(entry: WatchProgressEntry, nowEpochMs: Long): Boolean {
        if (!entry.shouldUseAsCompletedSeedForContinueWatching()) return false
        if (entry.source != WatchProgressSourceTraktPlayback) return true

        val explicitPercent = entry.normalizedProgressPercent ?: return false
        if (explicitPercent < TRAKT_PLAYBACK_NEXT_UP_SEED_PERCENT_THRESHOLD) return false

        val ageMs = nowEpochMs - entry.lastUpdatedEpochMs
        return ageMs in 0..OPTIMISTIC_NEXT_UP_SEED_WINDOW_MS
    }

    override suspend fun prepareNextUpProgressEntries(
        entries: List<WatchProgressEntry>,
        contentId: String,
    ): List<WatchProgressEntry> {
        if (entries.none { entry -> entry.parentMetaId == contentId }) return entries
        // Tivio lists: rows are matched by aired numbers or own id, not by the remapping service.
        val ownEpisodeIds = entries.mapNotNull { entry ->
            entry.takeIf { it.parentMetaId == contentId }?.tivioEpisodeId()
        }
        return when (val load = loadTivioListCovering(contentId, ownEpisodeIds)) {
            is TivioListLoad.Loaded -> {
                val onList = entries.onTivioList(load.meta, contentId)
                if (onList.size < entries.size) {
                    log.i { "Left out ${entries.size - onList.size} Trakt row(s) of $contentId without a Tivio episode" }
                }
                onList
            }
            // Tivio may well have a list: the remapping service's numbers would mean other episodes
            // there, so the rows stay as they are until the list loads again.
            is TivioListLoad.Failed -> {
                log.w { "Tivio list of $contentId failed to load (${load.reason}); Trakt rows kept unmapped" }
                entries
            }
            TivioListLoad.NoList -> remapToAddonEpisodes(entries, contentId)
        }
    }

    private suspend fun remapToAddonEpisodes(
        entries: List<WatchProgressEntry>,
        contentId: String,
    ): List<WatchProgressEntry> = entries.map { entry ->
        if (entry.parentMetaId != contentId) {
            entry
        } else {
            val mapping = TraktEpisodeMappingService.resolveAddonEpisodeMapping(
                contentId = entry.parentMetaId,
                contentType = entry.contentType,
                season = entry.seasonNumber,
                episode = entry.episodeNumber,
                episodeTitle = entry.episodeTitle,
            )
            if (mapping == null) {
                entry
            } else {
                entry.copy(
                    seasonNumber = mapping.season,
                    episodeNumber = mapping.episode,
                    videoId = buildPlaybackVideoId(
                        parentMetaId = entry.parentMetaId,
                        seasonNumber = mapping.season,
                        episodeNumber = mapping.episode,
                        fallbackVideoId = entry.videoId,
                    ),
                    episodeTitle = mapping.title ?: entry.episodeTitle,
                )
            }
        }
    }

    override fun ensureLoaded() = TraktProgressRepository.ensureLoaded()

    override fun onProfileChanged() = TraktProgressRepository.onProfileChanged()

    override fun clearLocalState() = TraktProgressRepository.clearLocalState()

    override fun onActivated() = TraktProgressRepository.clearLocalState()

    override suspend fun refresh(force: Boolean, sourceChanged: Boolean) {
        if (force || sourceChanged) {
            TraktProgressRepository.invalidateAndRefresh()
        } else {
            TraktProgressRepository.refreshNow()
        }
    }

    override fun snapshot(): TrackingProgressSnapshot {
        val state = TraktProgressRepository.uiState.value
        return TrackingProgressSnapshot(
            entries = state.entries,
            hasLoadedRemoteProgress = state.hasLoadedRemoteProgress,
            errorMessage = state.errorMessage,
        )
    }

    override suspend fun removeProgress(entries: Collection<WatchProgressEntry>) {
        val compatible = entries.filter { entry -> isTraktCompatibleId(entry.parentMetaId) }
        val withTraktNumbers = compatible.map { entry -> entry to entry.withTraktEpisodeNumbers() }
        val skipped = withTraktNumbers.filter { (_, traktEntry) -> traktEntry == null }
        if (skipped.isNotEmpty()) {
            log.w {
                "Skipped removing Trakt progress of ${skipped.size} Tivio episode(s) without aired numbers: " +
                    skipped.joinToString { (entry, _) -> entry.videoId }
            }
        }
        withTraktNumbers
            .mapNotNull { (_, traktEntry) -> traktEntry }
            .distinctBy { entry -> Triple(entry.parentMetaId, entry.seasonNumber, entry.episodeNumber) }
            .forEach { entry ->
                try {
                    TraktProgressRepository.removeProgress(
                        contentId = entry.parentMetaId,
                        seasonNumber = entry.seasonNumber,
                        episodeNumber = entry.episodeNumber,
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    log.e(error) { "Failed to remove Trakt progress for ${entry.parentMetaId}" }
                }
            }
    }

    override fun applyOptimisticRemoval(entries: Collection<WatchProgressEntry>) {
        // Rows on a Tivio episode carry display numbers: they are removed by their own id.
        val (tivioEntries, otherEntries) = entries.partition { entry -> entry.tivioEpisodeId() != null }
        tivioEntries.forEach { entry -> TraktProgressRepository.applyOptimisticRemoval(entry.videoId) }
        otherEntries
            .distinctBy { entry -> Triple(entry.parentMetaId, entry.seasonNumber, entry.episodeNumber) }
            .forEach { entry ->
                TraktProgressRepository.applyOptimisticRemoval(
                    contentId = entry.parentMetaId,
                    seasonNumber = entry.seasonNumber,
                    episodeNumber = entry.episodeNumber,
                )
            }
    }

    override fun applyOptimisticProgress(entry: WatchProgressEntry) =
        TraktProgressRepository.applyOptimisticProgress(entry)

    override fun normalizeParentContentId(parentContentId: String, videoId: String?): String =
        resolveEffectiveContentId(parentContentId, videoId)

    override suspend fun refreshEpisodeProgress(contentId: String, forceRefresh: Boolean) =
        TraktProgressRepository.refreshEpisodeProgress(contentId, forceRefresh)

    override fun isHiddenFromProgress(contentId: String): Boolean =
        TraktProgressRepository.isShowHiddenFromProgress(contentId)
}

/** The own id of the Tivio episode this row is on, or null. */
private fun WatchProgressEntry.tivioEpisodeId(): String? =
    stableEpisodeId(parentMetaId, seasonNumber, episodeNumber, videoId)

/**
 * This row with the season and episode Trakt's playback knows it by. Rows on a Tivio episode
 * carry the list's display numbers, so they get the episode's aired numbers; null when those are
 * unknown (the row is then not removed on Trakt rather than removing another episode).
 */
private suspend fun WatchProgressEntry.withTraktEpisodeNumbers(): WatchProgressEntry? {
    val episodeId = tivioEpisodeId() ?: return this
    val episode = tivioTrackerEpisodeFor(loadTivioEpisodeListFor(parentMetaId, episodeId), episodeId)
    if (!episode.hasAiredNumbers) return null
    return copy(seasonNumber = episode.airedSeason, episodeNumber = episode.airedEpisode)
}

/**
 * Trakt rows of series [contentId] moved onto its Tivio list: matched by their own id or, for rows
 * Trakt wrote, by the aired numbers, and keyed by the episode's own id with its display numbers.
 * Trakt rows the list has no episode for are dropped, since their numbers mean another episode
 * there. Rows of other series are kept as they are.
 */
internal fun List<WatchProgressEntry>.onTivioList(
    tivioList: MetaDetails,
    contentId: String,
): List<WatchProgressEntry> = mapNotNull { entry ->
    if (entry.parentMetaId != contentId) return@mapNotNull entry
    if (entry.seasonNumber == null && entry.episodeNumber == null && entry.tivioEpisodeId() == null) {
        return@mapNotNull entry
    }
    val video = tivioList.tivioVideoForProgress(entry) ?: return@mapNotNull null
    entry.onTivioEpisode(video).copy(
        episodeTitle = video.title.takeIf(String::isNotBlank) ?: entry.episodeTitle,
    )
}

private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1_000L
private const val OPTIMISTIC_NEXT_UP_SEED_WINDOW_MS = 3L * 60L * 1_000L
private const val TRAKT_PLAYBACK_NEXT_UP_SEED_PERCENT_THRESHOLD = 95f
