package com.nuvio.app.features.tracking

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.TivioListLoad
import com.nuvio.app.features.details.TivioSeriesInfo
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressSourceTraktPlayback
import com.nuvio.app.features.watchprogress.enrichWatchProgressEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TivioTrackingEpisodesTest {
    // DVD order: display S1E2 is aired S1E3, display S1E3 is aired S1E2.
    private val pilot = tivioVideo("tt0118480:tvdb:7497869", season = 1, episode = 1, tvdbId = 7497869, airedSeason = 1, airedEpisode = 1)
    private val enemyWithin = tivioVideo("tt0118480:tvdb:85752", season = 1, episode = 2, tvdbId = 85752, airedSeason = 1, airedEpisode = 3)
    private val emancipation = tivioVideo("tt0118480:tvdb:85751", season = 1, episode = 3, tvdbId = 85751, airedSeason = 1, airedEpisode = 2)
    private val tivioList = MetaDetails(
        id = "tt0118480",
        type = "series",
        name = "Stargate Kommando SG-1",
        videos = listOf(pilot, enemyWithin, emancipation),
        tivioSeries = TivioSeriesInfo(order = "dvd"),
    )

    @Test
    fun `skipped episodes say whether the list failed or lacked aired numbers`() {
        assertEquals("Tivio list failed to load: timed out", TivioListLoad.Failed("timed out").skipReason())
        assertEquals("no Tivio list", TivioListLoad.NoList.skipReason())
        assertEquals("no aired numbers", TivioListLoad.Loaded(tivioList).skipReason())
    }

    @Test
    fun `tvdb id is read from a Tivio episode id only`() {
        assertEquals(7497869L, tvdbIdFromTivioEpisodeId("tt0118480:tvdb:7497869"))
        assertNull(tvdbIdFromTivioEpisodeId("tt0118480:1:2"))
        assertNull(tvdbIdFromTivioEpisodeId("tt0118480:tvdb:"))
        assertNull(tvdbIdFromTivioEpisodeId(null))
    }

    @Test
    fun `tracker episode comes from the list and never from display numbers`() {
        val episode = tivioTrackerEpisodeFor(tivioList, enemyWithin.id)

        assertEquals(TivioTrackerEpisode(tvdbId = 85752, airedSeason = 1, airedEpisode = 3), episode)
        assertTrue(episode.isResolvable)
    }

    @Test
    fun `tracker episode falls back to the tvdb id inside the episode id`() {
        val withoutList = tivioTrackerEpisodeFor(null, "tt0118480:tvdb:85752")
        val missingFromList = tivioTrackerEpisodeFor(tivioList, "tt0118480:tvdb:999")

        assertEquals(TivioTrackerEpisode(tvdbId = 85752), withoutList)
        assertEquals(TivioTrackerEpisode(tvdbId = 999), missingFromList)
        assertFalse(withoutList.hasAiredNumbers)
    }

    @Test
    fun `tracker episode without tvdb id keeps the aired numbers`() {
        val video = tivioVideo("tt1:x:1", season = 2, episode = 5, tvdbId = null, airedSeason = 3, airedEpisode = 1)
        val list = tivioList.copy(id = "tt1", videos = listOf(video))

        val episode = tivioTrackerEpisodeFor(list, video.id)

        assertEquals(TivioTrackerEpisode(airedSeason = 3, airedEpisode = 1), episode)
        assertTrue(episode.isResolvable)
        assertFalse(TivioTrackerEpisode().isResolvable)
    }

    @Test
    fun `tracker episode is matched by aired numbers or tvdb id`() {
        assertEquals(emancipation, tivioList.tivioVideoForTrackerEpisode(season = 1, episode = 2))
        assertEquals(enemyWithin, tivioList.tivioVideoForTrackerEpisode(season = 1, episode = 3))
        assertEquals(pilot, tivioList.tivioVideoForTrackerEpisode(season = 9, episode = 9, tvdbId = 7497869))
        assertNull(tivioList.tivioVideoForTrackerEpisode(season = 1, episode = 4))
        assertNull(tivioList.tivioVideoForTrackerEpisode(season = null, episode = 2))
    }

    @Test
    fun `lists not from Tivio are never matched`() {
        val numbered = tivioList.copy(tivioSeries = null)

        assertNull(numbered.tivioVideoForTrackerEpisode(season = 1, episode = 2))
        assertNull(numbered.tivioVideoForProgress(progress(videoId = "tt0118480:1:2", season = 1, episode = 2)))
    }

    @Test
    fun `progress row is matched by own id or by Trakt's aired numbers`() {
        val appRow = progress(videoId = emancipation.id, season = 1, episode = 3)
        val traktRow = progress(videoId = "tt0118480:1:3", season = 1, episode = 3)

        assertEquals(emancipation, tivioList.tivioVideoForProgress(appRow))
        assertEquals(enemyWithin, tivioList.tivioVideoForProgress(traktRow))
    }

    @Test
    fun `Trakt row moves onto the Tivio episode id and display numbers`() {
        val traktRow = progress(videoId = "tt0118480:1:3", season = 1, episode = 3)

        val moved = traktRow.onTivioEpisode(enemyWithin)

        assertEquals("tt0118480:tvdb:85752", moved.videoId)
        assertEquals(1, moved.seasonNumber)
        assertEquals(2, moved.episodeNumber)
    }

    @Test
    fun `tracker row enrichment uses aired numbers on a Tivio list`() {
        val traktRow = progress(videoId = "tt0118480:1:3", season = 1, episode = 3)
            .copy(source = WatchProgressSourceTraktPlayback)

        val enriched = enrichWatchProgressEntry(current = traktRow, meta = tivioList)

        assertEquals(enemyWithin.id, enriched.videoId)
        assertEquals(2, enriched.episodeNumber)
        assertEquals(enemyWithin.title, enriched.episodeTitle)
    }

    @Test
    fun `local row without own id keeps its id on a Tivio list`() {
        val localRow = progress(videoId = "tt0118480:1:3", season = 1, episode = 3)

        val enriched = enrichWatchProgressEntry(current = localRow, meta = tivioList)

        assertEquals("tt0118480:1:3", enriched.videoId)
        assertEquals(3, enriched.episodeNumber)
    }

    @Test
    fun `trackers get a Tivio episode's aired numbers and tvdb id, never display numbers`() {
        val media = buildTrackingMediaReference(
            contentType = "series",
            parentMetaId = "tt0118480",
            videoId = enemyWithin.id,
            seasonNumber = 1,
            episodeNumber = 2,
            episodeTitle = "Der Feind in mir",
        )

        val resolved = media.withTivioAiredEpisode(tivioList)

        assertEquals(1, resolved?.episode?.season)
        assertEquals(3, resolved?.episode?.number)
        assertEquals(85752L, resolved?.episode?.tvdbId)
        assertEquals("Der Feind in mir", resolved?.episode?.title)
        assertEquals(enemyWithin.id, resolved?.catalog?.videoId)
    }

    @Test
    fun `a Tivio episode without aired numbers is not sent to trackers`() {
        val media = buildTrackingMediaReference(
            contentType = "series",
            parentMetaId = "tt0118480",
            videoId = "tt0118480:tvdb:85752",
            seasonNumber = 1,
            episodeNumber = 2,
        )

        assertNull(media.withTivioAiredEpisode(null))
        assertNull(media.withTivioAiredEpisode(tivioList.copy(videos = listOf(pilot))))
    }

    @Test
    fun `other episodes reach trackers unchanged`() {
        val numbered = buildTrackingMediaReference(
            contentType = "series",
            parentMetaId = "tt0118480",
            videoId = "tt0118480:1:2",
            seasonNumber = 1,
            episodeNumber = 2,
        )
        val anime = buildTrackingMediaReference(
            contentType = "series",
            parentMetaId = "kitsu:7442",
            videoId = "kitsu:7442:5",
            seasonNumber = 1,
            episodeNumber = 5,
        )

        assertEquals(numbered, numbered.withTivioAiredEpisode(tivioList))
        assertEquals(anime, anime.withTivioAiredEpisode(tivioList))
        assertNull(numbered.tivioEpisodeId())
    }

    @Test
    fun `IMDb, tvdb and tmdb ids can have a Tivio list`() {
        assertTrue(isTivioListCandidateId("tt0118480"))
        assertTrue(isTivioListCandidateId("tvdb:72449"))
        assertTrue(isTivioListCandidateId("tmdb:4629"))
        assertFalse(isTivioListCandidateId("trakt:789"))
        assertFalse(isTivioListCandidateId(null))
    }

    // TMDB lists (order "tmdb"): no TVDB ids, no aired numbers, never sent to trackers.

    private val tmdbSpecial = MetaVideo(id = "tmdb:4629:tmdb:900001", title = "Special", season = 0, episode = 1, tmdbId = 900001)
    private val tmdbPilot = MetaVideo(id = "tmdb:4629:tmdb:334079", title = "Pilot", season = 1, episode = 1, tmdbId = 334079)
    private val tmdbList = MetaDetails(
        id = "tmdb:4629",
        type = "series",
        name = "SG-1",
        videos = listOf(tmdbSpecial, tmdbPilot),
        tivioSeries = TivioSeriesInfo(order = "tmdb", orderSource = "tmdb"),
    )

    @Test
    fun `episodes of a TMDB list are never resolvable for trackers`() {
        assertTrue(tmdbList.usesStableEpisodeIds)
        assertFalse(tivioTrackerEpisodeFor(tmdbList, tmdbPilot.id).isResolvable)
        assertFalse(tivioTrackerEpisodeFor(tmdbList, tmdbSpecial.id).isResolvable)
        // Also without the list: the id alone says it is a TMDB list episode.
        assertFalse(tivioTrackerEpisodeFor(null, tmdbPilot.id).isResolvable)
        assertFalse(tivioTrackerEpisodeFor(null, "tt0118480:tmdb:334079").isResolvable)
        assertNull(tvdbIdFromTivioEpisodeId("tt0118480:tmdb:334079"))
        assertTrue(isTmdbListEpisodeId(" tmdb:4629:tmdb:334079 "))
        assertFalse(isTmdbListEpisodeId("tmdb:4629:tvdb:7497869"))
        assertEquals(7497869L, tvdbIdFromTivioEpisodeId("tmdb:4629:tvdb:7497869"))
    }

    @Test
    fun `tracker numbers never match an episode of a TMDB list`() {
        assertNull(tmdbList.tivioVideoForTrackerEpisode(season = 1, episode = 1))
        assertNull(tmdbList.tivioVideoForTrackerEpisode(season = 1, episode = 1, tvdbId = 334079L))
        assertNull(tmdbList.tivioVideoForTrackerEpisode(season = 0, episode = 1))
    }

    private fun tivioVideo(
        id: String,
        season: Int,
        episode: Int,
        tvdbId: Long?,
        airedSeason: Int?,
        airedEpisode: Int?,
    ): MetaVideo = MetaVideo(
        id = id,
        title = "Episode $id",
        season = season,
        episode = episode,
        tvdbId = tvdbId,
        airedSeason = airedSeason,
        airedEpisode = airedEpisode,
    )

    private fun progress(videoId: String, season: Int?, episode: Int?): WatchProgressEntry = WatchProgressEntry(
        contentType = "series",
        parentMetaId = "tt0118480",
        parentMetaType = "series",
        videoId = videoId,
        title = "Stargate",
        seasonNumber = season,
        episodeNumber = episode,
        lastPositionMs = 100L,
        durationMs = 1_000L,
        lastUpdatedEpochMs = 10L,
    )
}
