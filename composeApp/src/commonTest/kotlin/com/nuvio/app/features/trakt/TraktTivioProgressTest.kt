package com.nuvio.app.features.trakt

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.TivioSeriesInfo
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TraktTivioProgressTest {
    private val tivioList = MetaDetails(
        id = "tt0118480",
        type = "series",
        name = "Stargate Kommando SG-1",
        videos = listOf(
            MetaVideo(
                id = "tt0118480:tvdb:7497869", title = "Das Tor zum Universum", season = 1, episode = 1,
                tvdbId = 7497869, airedSeason = 1, airedEpisode = 1,
            ),
            MetaVideo(
                id = "tt0118480:tvdb:85752", title = "Der Feind in mir", season = 1, episode = 2,
                tvdbId = 85752, airedSeason = 1, airedEpisode = 3,
            ),
        ),
        tivioSeries = TivioSeriesInfo(order = "dvd"),
    )

    @Test
    fun `next-up rows of a Tivio series move onto own ids and unmatched Trakt rows are dropped`() {
        val traktRow = entry(contentId = "tt0118480", videoId = "tt0118480:1:3", season = 1, episode = 3)
        val unmatchedTraktRow = entry(contentId = "tt0118480", videoId = "tt0118480:1:2", season = 1, episode = 2)
        val appRow = entry(contentId = "tt0118480", videoId = "tt0118480:tvdb:7497869", season = 1, episode = 1)
        val otherShow = entry(contentId = "tt999", videoId = "tt999:1:3", season = 1, episode = 3)

        val prepared = listOf(traktRow, unmatchedTraktRow, appRow, otherShow)
            .onTivioList(tivioList, contentId = "tt0118480")

        assertEquals(
            listOf("tt0118480:tvdb:85752", "tt0118480:tvdb:7497869", "tt999:1:3"),
            prepared.map(WatchProgressEntry::videoId),
        )
        assertEquals(2, prepared[0].episodeNumber)
        assertEquals("Der Feind in mir", prepared[0].episodeTitle)
        assertEquals(otherShow, prepared[2])
    }

    @Test
    fun `hydration moves matched Trakt rows and drops rows without a Tivio episode`() {
        val traktRow = entry(contentId = "tt0118480", videoId = "tt0118480:1:3", season = 1, episode = 3)
        val unmatchedTraktRow = entry(contentId = "tt0118480", videoId = "tt0118480:1:2", season = 1, episode = 2)
        val unknownOwnId = entry(contentId = "tt0118480", videoId = "tt0118480:tvdb:999", season = 1, episode = 1)

        val hydrated = hydrateTraktEntryWithTivioList(traktRow, tivioList)

        assertEquals("tt0118480:tvdb:85752", hydrated?.videoId)
        assertEquals(2, hydrated?.episodeNumber)
        assertEquals("Der Feind in mir", hydrated?.episodeTitle)
        assertNull(hydrateTraktEntryWithTivioList(unmatchedTraktRow, tivioList))
        assertNull(hydrateTraktEntryWithTivioList(unknownOwnId, tivioList))
    }

    @Test
    fun `hydration keeps a series-level row on a Tivio list`() {
        val seriesRow = WatchProgressEntry(
            contentType = "series",
            parentMetaId = "tt0118480",
            parentMetaType = "series",
            videoId = "tt0118480",
            title = "",
            lastPositionMs = 1L,
            durationMs = 1L,
            lastUpdatedEpochMs = 10L,
        )

        val hydrated = hydrateTraktEntryWithTivioList(seriesRow, tivioList)

        assertEquals("tt0118480", hydrated?.videoId)
        assertEquals("Stargate Kommando SG-1", hydrated?.title)
    }

    private fun entry(
        contentId: String,
        videoId: String,
        season: Int,
        episode: Int,
    ): WatchProgressEntry = WatchProgressEntry(
        contentType = "series",
        parentMetaId = contentId,
        parentMetaType = "series",
        videoId = videoId,
        title = "Show",
        seasonNumber = season,
        episodeNumber = episode,
        lastPositionMs = 1L,
        durationMs = 1L,
        lastUpdatedEpochMs = 10L,
        isCompleted = true,
    )
}
