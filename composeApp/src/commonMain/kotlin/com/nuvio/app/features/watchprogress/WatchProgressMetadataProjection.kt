package com.nuvio.app.features.watchprogress

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.TIVIO_META_UNAVAILABLE_DEFAULT_WAIT_SECONDS
import com.nuvio.app.features.tracking.onTivioEpisode
import com.nuvio.app.features.tracking.tivioVideoForProgress
import com.nuvio.app.features.watching.domain.stableEpisodeId
import com.nuvio.app.features.tracking.WatchProgressSource
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

internal data class WatchProgressMetadataKey(
    val metaId: String,
    val metaType: String,
)

internal fun WatchProgressEntry.metadataKey(): WatchProgressMetadataKey = WatchProgressMetadataKey(
    metaId = parentMetaId,
    metaType = parentMetaType.ifBlank { contentType },
)

internal fun enrichWatchProgressEntry(
    current: WatchProgressEntry,
    meta: MetaDetails,
): WatchProgressEntry {
    if (meta.usesStableEpisodeIds) return enrichFromTivioList(current, meta)
    val episodeVideo = if (current.seasonNumber != null && current.episodeNumber != null) {
        meta.videos.firstOrNull { video ->
            video.season == current.seasonNumber && video.episode == current.episodeNumber
        }
    } else {
        null
    }
    return current.copy(
        videoId = if (current.source != WatchProgressSourceLocal && episodeVideo != null) {
            episodeVideo.id.takeIf(String::isNotBlank) ?: current.videoId
        } else {
            current.videoId
        },
        title = meta.name.takeIf(String::isNotBlank) ?: current.title,
        poster = meta.poster?.takeIf(String::isNotBlank) ?: current.poster,
        background = meta.background?.takeIf(String::isNotBlank) ?: current.background,
        logo = meta.logo?.takeIf(String::isNotBlank) ?: current.logo,
        episodeTitle = episodeVideo?.title?.takeIf(String::isNotBlank) ?: current.episodeTitle,
        episodeThumbnail = episodeVideo?.thumbnail?.takeIf(String::isNotBlank) ?: current.episodeThumbnail,
        pauseDescription = episodeVideo?.overview?.takeIf(String::isNotBlank)
            ?: meta.description?.takeIf(String::isNotBlank)
            ?: current.pauseDescription,
    )
}

/**
 * Tivio lists number episodes for display only, so a row is never matched by those numbers: by its
 * own episode id, or, for a tracker's row, by the tracker's aired numbers; such a row then moves
 * onto the episode's own id and display numbers. Local rows without an own id keep their id.
 */
private fun enrichFromTivioList(
    current: WatchProgressEntry,
    meta: MetaDetails,
): WatchProgressEntry {
    val hasOwnId = stableEpisodeId(current.parentMetaId, current.seasonNumber, current.episodeNumber, current.videoId) != null
    val episodeVideo = when {
        current.seasonNumber == null && current.episodeNumber == null && !hasOwnId -> null
        hasOwnId || current.source != WatchProgressSourceLocal -> meta.tivioVideoForProgress(current)
        else -> null
    }
    val placed = episodeVideo?.let { video -> current.onTivioEpisode(video) } ?: current
    return placed.copy(
        title = meta.name.takeIf(String::isNotBlank) ?: current.title,
        poster = meta.poster?.takeIf(String::isNotBlank) ?: current.poster,
        background = meta.background?.takeIf(String::isNotBlank) ?: current.background,
        logo = meta.logo?.takeIf(String::isNotBlank) ?: current.logo,
        episodeTitle = episodeVideo?.title?.takeIf(String::isNotBlank) ?: current.episodeTitle,
        episodeThumbnail = episodeVideo?.thumbnail?.takeIf(String::isNotBlank) ?: current.episodeThumbnail,
        pauseDescription = episodeVideo?.overview?.takeIf(String::isNotBlank)
            ?: meta.description?.takeIf(String::isNotBlank)
            ?: current.pauseDescription,
    )
}

internal fun WatchProgressEntry.needsRemoteMetadataEnrichment(): Boolean =
    continueWatchingDisplayTitleOrNull(title = title, parentMetaId = parentMetaId, videoId = videoId) == null ||
        poster.isNullOrBlank() ||
        background.isNullOrBlank()

/** Automatic retries scheduled per row after failed lookups; later ones wait for the next natural trigger. */
internal const val WATCH_PROGRESS_METADATA_AUTO_RETRIES = 3

/** Wait before the first repeat of a failed lookup: twice Tivio's default 503 `Retry-After` wait. */
internal const val WATCH_PROGRESS_METADATA_FIRST_RETRY_DELAY_MS =
    2L * TIVIO_META_UNAVAILABLE_DEFAULT_WAIT_SECONDS * 1_000L

/** Longest wait between two lookups of the same row's metadata after failures. */
internal const val WATCH_PROGRESS_METADATA_MAX_RETRY_DELAY_MS = 10L * 60L * 1_000L

/**
 * Wait before the [failureCount]th failed lookup may be repeated: [WATCH_PROGRESS_METADATA_FIRST_RETRY_DELAY_MS]
 * (10 s; the lookup itself already waited out one Tivio 503 `Retry-After`), doubling each time up to
 * [WATCH_PROGRESS_METADATA_MAX_RETRY_DELAY_MS]: 10 s, 20 s, 40 s, … 10 min.
 */
internal fun watchProgressMetadataRetryDelayMs(failureCount: Int): Long {
    val doublings = (failureCount - 1).coerceIn(0, 16)
    return (WATCH_PROGRESS_METADATA_FIRST_RETRY_DELAY_MS shl doublings)
        .coerceAtMost(WATCH_PROGRESS_METADATA_MAX_RETRY_DELAY_MS)
}

/**
 * When a continue-watching row's metadata may be looked up again after failed lookups. A failure
 * (Tivio still 503 after its `Retry-After` retry, a timeout, a network error) means "not resolved
 * yet", never "no metadata": each failure only delays the next lookup ([watchProgressMetadataRetryDelayMs]),
 * a success forgets the row, and nothing is kept beyond memory. Keyed by video id.
 *
 * The automatic retry is derived from this state alone ([nextAutoRetryAtOrNull]), not from the run
 * that failed, so a cancelled or superseded run never drops another row's pending retry. Each
 * failure grants at most one automatic retry ([consumeDueAutoRetries]), and only for the first
 * [WATCH_PROGRESS_METADATA_AUTO_RETRIES] failures of a row, so a row that no longer needs a lookup
 * cannot make the retry fire again and again.
 */
internal class WatchProgressMetadataBackoff {
    private data class Failure(
        val count: Int,
        val retryAtEpochMs: Long,
        val autoRetryPending: Boolean,
    )

    private val lock = SynchronizedObject()
    private val failures = mutableMapOf<String, Failure>()

    fun isBackedOff(videoId: String, nowEpochMs: Long): Boolean = synchronized(lock) {
        val failure = failures[videoId] ?: return@synchronized false
        nowEpochMs < failure.retryAtEpochMs
    }

    /** Records a failed lookup for [videoIds]; see [nextAutoRetryAtOrNull] for the retry it may grant. */
    fun recordFailure(videoIds: Collection<String>, nowEpochMs: Long) {
        synchronized(lock) {
            videoIds.distinct().forEach { videoId ->
                val count = (failures[videoId]?.count ?: 0) + 1
                failures[videoId] = Failure(
                    count = count,
                    retryAtEpochMs = nowEpochMs + watchProgressMetadataRetryDelayMs(count),
                    autoRetryPending = count <= WATCH_PROGRESS_METADATA_AUTO_RETRIES,
                )
            }
        }
    }

    fun recordSuccess(videoIds: Collection<String>) {
        synchronized(lock) { videoIds.forEach(failures::remove) }
    }

    /** The earliest time an automatic retry is still owed to some row, or null when none is. */
    fun nextAutoRetryAtOrNull(): Long? = synchronized(lock) {
        failures.values
            .filter(Failure::autoRetryPending)
            .minOfOrNull(Failure::retryAtEpochMs)
    }

    /** Marks the automatic retries due at [nowEpochMs] as used; returns whether any was due. */
    fun consumeDueAutoRetries(nowEpochMs: Long): Boolean = synchronized(lock) {
        var consumed = false
        failures.entries.forEach { entry ->
            val failure = entry.value
            if (failure.autoRetryPending && failure.retryAtEpochMs <= nowEpochMs) {
                entry.setValue(failure.copy(autoRetryPending = false))
                consumed = true
            }
        }
        consumed
    }

    fun clear() {
        synchronized(lock) { failures.clear() }
    }
}

internal class ProviderProgressMetadataOverlay {
    private val lock = SynchronizedObject()
    private var source: WatchProgressSource? = null
    private val metadataByKey = mutableMapOf<WatchProgressMetadataKey, MetaDetails>()

    fun clear() {
        synchronized(lock) {
            source = null
            metadataByKey.clear()
        }
    }

    fun put(
        source: WatchProgressSource,
        key: WatchProgressMetadataKey,
        metadata: MetaDetails,
    ): Boolean = synchronized(lock) {
        if (this.source != source) {
            this.source = source
            metadataByKey.clear()
        }
        val previous = metadataByKey.put(key, metadata)
        previous != metadata
    }

    fun project(
        source: WatchProgressSource,
        entries: Collection<WatchProgressEntry>,
    ): List<WatchProgressEntry> {
        val metadata = synchronized(lock) {
            if (this.source == source) metadataByKey.toMap() else emptyMap()
        }
        if (metadata.isEmpty()) return entries.toList()
        return entries.map { entry ->
            metadata[entry.metadataKey()]
                ?.let { meta -> enrichWatchProgressEntry(current = entry, meta = meta) }
                ?: entry
        }
    }
}
