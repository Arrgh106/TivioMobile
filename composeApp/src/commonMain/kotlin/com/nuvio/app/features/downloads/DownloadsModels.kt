package com.nuvio.app.features.downloads

import com.nuvio.app.features.player.SubtitleAddonRequest
import com.nuvio.app.features.streams.StreamSubtitle
import com.nuvio.app.features.watching.domain.stableEpisodeId
import kotlinx.serialization.Serializable
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.downloads_enqueue_missing_url
import nuvio.composeapp.generated.resources.downloads_enqueue_replaced
import nuvio.composeapp.generated.resources.downloads_enqueue_started
import nuvio.composeapp.generated.resources.downloads_enqueue_unsupported_format
import org.jetbrains.compose.resources.getString

@Serializable
enum class DownloadStatus {
    Downloading,
    Paused,
    Completed,
    Failed,
}

@Serializable
data class DownloadItem(
    val id: String,
    val contentType: String,
    val parentMetaId: String,
    val parentMetaType: String,
    val videoId: String,
    val title: String,
    val logo: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String? = null,
    val episodeThumbnail: String? = null,
    val streamTitle: String,
    val streamSubtitle: String? = null,
    val providerName: String,
    val providerAddonId: String? = null,
    val sourceUrl: String,
    val sourceHeaders: Map<String, String> = emptyMap(),
    val sourceResponseHeaders: Map<String, String> = emptyMap(),
    val subtitleRequests: List<SubtitleAddonRequest> = emptyList(),
    val sourceSubtitles: List<StreamSubtitle> = emptyList(),
    val localFileUri: String? = null,
    val fileName: String,
    val status: DownloadStatus,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long? = null,
    val errorMessage: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
) {
    val isEpisode: Boolean
        get() = seasonNumber != null && episodeNumber != null

    val isPlayable: Boolean
        get() = status == DownloadStatus.Completed && !localFileUri.isNullOrBlank()

    val displaySubtitle: String
        get() = episodeTitle.orEmpty()

    val progressFraction: Float
        get() {
            val total = totalBytes?.takeIf { it > 0L } ?: return 0f
            return (downloadedBytes.toDouble() / total.toDouble())
                .toFloat()
                .coerceIn(0f, 1f)
        }

    val logicalContentKey: String
        get() = downloadLogicalKey(
            parentMetaId = parentMetaId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            videoId = videoId,
        )

    /** The episode's own id (Tivio lists), which identifies it instead of its numbers. */
    internal val stableVideoId: String?
        get() = stableEpisodeId(parentMetaId.trim(), seasonNumber, episodeNumber, videoId)
}

/**
 * The key of one downloadable title: a new download replaces an existing one with the same key.
 * An episode with its own id is keyed by that id, others by their numbers.
 */
internal fun downloadLogicalKey(
    parentMetaId: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    videoId: String?,
): String {
    val parent = parentMetaId.trim()
    stableEpisodeId(parent, seasonNumber, episodeNumber, videoId)?.let { ownId ->
        return "$parent|v|$ownId"
    }
    return if (seasonNumber != null && episodeNumber != null) {
        "$parent|$seasonNumber|$episodeNumber"
    } else {
        "$parent|movie"
    }
}

/**
 * The playable download for a title: by video id first, then by numbers. An episode with its own
 * id is found by that id only, and a download of such an episode never stands in for numbers.
 */
internal fun List<DownloadItem>.selectPlayableDownload(
    parentMetaId: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    videoId: String?,
    isPlayable: (DownloadItem) -> Boolean,
): DownloadItem? {
    val normalizedParentMetaId = parentMetaId.trim()
    val normalizedVideoId = videoId?.trim().orEmpty()
    if (normalizedVideoId.isNotBlank()) {
        firstOrNull { item -> item.videoId == normalizedVideoId && isPlayable(item) }?.let { return it }
    }
    if (stableEpisodeId(normalizedParentMetaId, seasonNumber, episodeNumber, videoId) != null) return null

    return if (seasonNumber != null && episodeNumber != null) {
        firstOrNull { item ->
            item.parentMetaId == normalizedParentMetaId &&
                item.seasonNumber == seasonNumber &&
                item.episodeNumber == episodeNumber &&
                item.stableVideoId == null &&
                isPlayable(item)
        }
    } else {
        firstOrNull { item ->
            item.parentMetaId == normalizedParentMetaId &&
                item.seasonNumber == null &&
                item.episodeNumber == null &&
                isPlayable(item)
        }
    }
}

data class DownloadsUiState(
    val items: List<DownloadItem> = emptyList(),
) {
    val activeItems: List<DownloadItem>
        get() = items.filter { it.status != DownloadStatus.Completed }

    val completedItems: List<DownloadItem>
        get() = items.filter { it.status == DownloadStatus.Completed }
}

enum class DownloadEnqueueResult {
    Started,
    Replaced,
    MissingUrl,
    UnsupportedFormat;

    fun toastMessage(): String = runBlocking {
        when (this@DownloadEnqueueResult) {
            Started -> getString(Res.string.downloads_enqueue_started)
            Replaced -> getString(Res.string.downloads_enqueue_replaced)
            MissingUrl -> getString(Res.string.downloads_enqueue_missing_url)
            UnsupportedFormat -> getString(Res.string.downloads_enqueue_unsupported_format)
        }
    }
}

internal fun List<DownloadItem>.sortedForSeriesDownloads(): List<DownloadItem> =
    sortedWith(downloadSeriesEpisodeComparator)

internal val downloadSeriesEpisodeComparator: Comparator<DownloadItem> =
    compareBy<DownloadItem> { it.seasonNumber ?: Int.MAX_VALUE }
        .thenBy { it.episodeNumber ?: Int.MAX_VALUE }
        .thenBy { it.episodeTitle?.trim().orEmpty().lowercase() }
        .thenBy { it.title.trim().lowercase() }
        .thenBy { it.id }
