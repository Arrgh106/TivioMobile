package com.nuvio.app.features.shuffle

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.TivioSeriesInfo
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StableEpisodeShuffleTest {
    private val show = "tt0118480"
    // The list's order changed: tvdb:2 is now 1x1, tvdb:1 is now 1x2.
    private val videos = listOf(
        video(2, episode = 1),
        video(1, episode = 2),
        video(3, episode = 3),
    )
    private val meta = MetaDetails(
        id = show, type = "series", name = "SG-1", videos = videos,
        tivioSeries = TivioSeriesInfo(order = "dvd"),
    )

    @Test
    fun progressOfOwnIdEpisodesTakesCurrentNumbers() {
        // Written when tvdb:1 was 1x1.
        val entry = progress(tvdbId = 1, season = 1, episode = 1, percent = 100f)
        val map = shuffleEpisodeProgress(show, listOf(entry), videos, episodeIdsAreStable = true)
        assertEquals(setOf(1 to 2), map.keys)
        assertEquals(entry, map[1 to 2])
    }

    @Test
    fun progressOfEpisodesMissingFromStableListIsLeftOut() {
        val entry = progress(tvdbId = 42, season = 1, episode = 1, percent = 100f)
        assertTrue(shuffleEpisodeProgress(show, listOf(entry), videos, episodeIdsAreStable = true).isEmpty())
    }

    @Test
    fun progressWithoutStableIdsKeepsEntryNumbers() {
        val entry = progress(tvdbId = 1, season = 1, episode = 1, percent = 100f)
        assertEquals(setOf(1 to 1), shuffleEpisodeProgress(show, listOf(entry)).keys)
        assertEquals(setOf(1 to 1), shuffleEpisodeProgress(show, listOf(entry), videos, false).keys)
    }

    @Test
    fun currentEpisodeIsResolvedById() {
        assertEquals(1 to 2, shuffleCurrentEpisode(show, videos, true, 1, 1, "$show:tvdb:1"))
        assertNull(shuffleCurrentEpisode(show, videos, true, 1, 1, "$show:tvdb:42"))
        assertEquals(1 to 1, shuffleCurrentEpisode(show, videos, false, 1, 1, "$show:tvdb:1"))
        assertEquals(1 to 1, shuffleCurrentEpisode(show, videos, true, 1, 1, "$show:1:1"))
    }

    @Test
    fun shuffleNeverPicksThePlayingOwnIdEpisode() {
        val shuffle = EpisodeShuffle()
        val playing = "$show:tvdb:1"
        repeat(10) { visit ->
            val next = shuffle.select(
                1, show, videos, includeWatched = true,
                progress = shuffleEpisodeProgress(show, emptyList(), videos, true),
                surface = ShuffleSurface.PLAYBACK,
                // Stale numbers 1x1 would exclude tvdb:2 instead.
                current = shuffleCurrentEpisode(show, videos, true, 1, 1, playing),
                visit = visit.toLong(),
            )
            assertNotEquals(playing, next?.id)
        }
    }

    @Test
    fun unwatchedShuffleSkipsCompletedOwnIdEpisodeUnderItsCurrentNumbers() {
        val completed = listOf(
            progress(tvdbId = 1, season = 1, episode = 1, percent = 100f),
            progress(tvdbId = 3, season = 1, episode = 3, percent = 100f),
        )
        val next = EpisodeShuffle().select(
            1, show, videos, includeWatched = false,
            progress = shuffleEpisodeProgress(show, completed, videos, true),
            surface = ShuffleSurface.DETAIL,
        )
        assertEquals("$show:tvdb:2", next?.id)
    }

    @Test
    fun resumeActionUsesCurrentNumbers() {
        val partial = progress(tvdbId = 1, season = 1, episode = 1, percent = 30f)
        val action = meta.shufflePrimaryAction(
            1, EpisodeShuffleSettings(enabled = true), listOf(partial), emptySet(), 0, EpisodeShuffle(),
        )
        assertEquals("$show:tvdb:1", action?.videoId)
        assertEquals(1, action?.seasonNumber)
        assertEquals(2, action?.episodeNumber)
    }

    private fun video(tvdbId: Long, episode: Int) = MetaVideo(
        id = "$show:tvdb:$tvdbId", title = "Episode $tvdbId", released = "2000-01-01",
        season = 1, episode = episode, tvdbId = tvdbId,
    )

    private fun progress(tvdbId: Long, season: Int, episode: Int, percent: Float) = WatchProgressEntry(
        contentType = "series", parentMetaId = show, parentMetaType = "series",
        title = "SG-1", videoId = "$show:tvdb:$tvdbId", seasonNumber = season, episodeNumber = episode,
        lastPositionMs = percent.toLong(), durationMs = 100L, lastUpdatedEpochMs = 0L,
        progressPercent = percent,
    )
}
