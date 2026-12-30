package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import com.nuvio.app.core.i18n.localizedEpisodeTitle
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import com.nuvio.app.features.watchprogress.continueWatchingDisplayTitleOrNull
import com.nuvio.app.features.watchprogress.isSeriesTypeForContinueWatching
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
fun localizedContinueWatchingSubtitle(item: ContinueWatchingItem, compact: Boolean = false): String {
    val seasonNumber = item.seasonNumber
    val episodeNumber = item.episodeNumber
    val episodeTitle = localizedEpisodeTitle(item.episodeTitle, item.episodeNumber)

    val base = when {
        seasonNumber != null && episodeNumber != null ->
            stringResource(Res.string.compose_player_episode_code_full, seasonNumber, episodeNumber)
        else ->
            stringResource(Res.string.media_movie)
    }

    return episodeTitle?.let { "$base • $it" } ?: base
}

/**
 * The item's title, or a neutral placeholder ("Series", "Movie") while only its id is known
 * (metadata not resolved yet): a raw id is never shown as a title.
 */
@Composable
fun localizedContinueWatchingTitle(item: ContinueWatchingItem): String =
    localizedMediaDisplayTitle(
        title = item.title,
        parentMetaId = item.parentMetaId,
        videoId = item.videoId,
        metaType = item.parentMetaType,
        isEpisode = item.seasonNumber != null && item.episodeNumber != null,
    )

/**
 * [title] for display only: a neutral placeholder ("Series", "Movie", "Untitled") replaces a blank
 * title or a bare id. Never store or sync the result: callers keep [title] itself in progress,
 * downloads and tracking so the row is still recognised as unresolved and gets its metadata.
 */
@Composable
fun localizedMediaDisplayTitle(
    title: String?,
    parentMetaId: String,
    videoId: String?,
    metaType: String?,
    isEpisode: Boolean,
): String {
    continueWatchingDisplayTitleOrNull(title = title, parentMetaId = parentMetaId, videoId = videoId)
        ?.let { return it }
    return when {
        metaType.isSeriesTypeForContinueWatching() || isEpisode ->
            stringResource(Res.string.home_continue_watching_title_placeholder_series)
        metaType.equals("movie", ignoreCase = true) ->
            stringResource(Res.string.home_continue_watching_title_placeholder_movie)
        else -> stringResource(Res.string.home_continue_watching_title_placeholder)
    }
}
