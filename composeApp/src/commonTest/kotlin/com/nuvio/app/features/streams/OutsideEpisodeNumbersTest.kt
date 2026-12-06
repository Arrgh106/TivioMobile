package com.nuvio.app.features.streams

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.TivioSeriesInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OutsideEpisodeNumbersTest {
    private val tivioSeries = MetaDetails(
        id = "tt1",
        type = "series",
        name = "Stargate SG-1",
        videos = listOf(
            MetaVideo(id = "tt1:tvdb:101", title = "Part 1", season = 1, episode = 1, airedSeason = 1, airedEpisode = 1),
            MetaVideo(id = "tt1:tvdb:102", title = "Part 2", season = 1, episode = 2, airedSeason = 1, airedEpisode = 1),
            MetaVideo(id = "tt1:tvdb:103", title = "Enemy", season = 1, episode = 3, airedSeason = 1, airedEpisode = 3),
            MetaVideo(id = "tt1:tvdb:104", title = "No aired data", season = 2, episode = 4),
        ),
        tivioSeries = TivioSeriesInfo(order = "dvd"),
    )

    @Test
    fun `tivio episode uses its aired numbers`() {
        assertEquals(
            OutsideEpisodeNumbers(season = 1, episode = 3, fromStableList = true),
            outsideEpisodeNumbers(tivioSeries, "tt1", "tt1:tvdb:103", season = 1, episode = 3),
        )
    }

    @Test
    fun `second part of a double episode uses the aired numbers of the first`() {
        assertEquals(
            OutsideEpisodeNumbers(season = 1, episode = 1, fromStableList = true),
            outsideEpisodeNumbers(tivioSeries, "tt1", "tt1:tvdb:102", season = 1, episode = 2),
        )
    }

    @Test
    fun `tivio episode without aired numbers in another order gets no numbers`() {
        val result = outsideEpisodeNumbers(tivioSeries, "tt1", "tt1:tvdb:104", season = 2, episode = 4)

        assertEquals(OutsideEpisodeNumbers(season = null, episode = null, fromStableList = true), result)
        assertTrue(result.skipsNumberedSources)
    }

    @Test
    fun `tivio episode without aired numbers in aired order keeps its display numbers`() {
        val aired = tivioSeries.copy(tivioSeries = TivioSeriesInfo(order = "aired"))

        assertEquals(
            OutsideEpisodeNumbers(season = 2, episode = 4, fromStableList = true),
            outsideEpisodeNumbers(aired, "tt1", "tt1:tvdb:104", season = 2, episode = 4),
        )
    }

    @Test
    fun `episode missing from the tivio list gets no numbers`() {
        assertEquals(
            OutsideEpisodeNumbers(season = null, episode = null, fromStableList = true),
            outsideEpisodeNumbers(tivioSeries, "tt1", "tt1:tvdb:12345", season = 5, episode = 6),
        )
    }

    @Test
    fun `own id without its list gets no numbers`() {
        val result = outsideEpisodeNumbers(null, "tt1", "tt1:tvdb:103", season = 1, episode = 3)

        assertEquals(OutsideEpisodeNumbers(season = null, episode = null, fromStableList = true), result)
        assertTrue(result.skipsNumberedSources)
    }

    @Test
    fun `own id with a list that does not use stable ids gets no numbers`() {
        val ordinaryList = tivioSeries.copy(tivioSeries = null)

        assertEquals(
            OutsideEpisodeNumbers(season = null, episode = null, fromStableList = true),
            outsideEpisodeNumbers(ordinaryList, "tt1", "tt1:tvdb:103", season = 1, episode = 3),
        )
    }

    @Test
    fun `ordinary list keeps the given numbers`() {
        val ordinary = MetaDetails(
            id = "tt0903747",
            type = "series",
            name = "Breaking Bad",
            videos = listOf(
                MetaVideo(id = "tt0903747:1:2", title = "Cat's in the Bag", season = 1, episode = 2, airedSeason = 9, airedEpisode = 9),
            ),
        )

        val result = outsideEpisodeNumbers(ordinary, "tt0903747", "tt0903747:1:2", season = 1, episode = 2)

        assertEquals(OutsideEpisodeNumbers(season = 1, episode = 2, fromStableList = false), result)
        assertFalse(result.skipsNumberedSources)
    }

    @Test
    fun `no meta keeps the given numbers for an ordinary id`() {
        assertEquals(
            OutsideEpisodeNumbers(season = 3, episode = 1, fromStableList = false),
            outsideEpisodeNumbers(null, "tt0903747", "tt0903747:3:1", season = 3, episode = 1),
        )
    }

    @Test
    fun `season pack numbers of a tivio episode come from the known meta`() {
        assertEquals(
            OutsideEpisodeNumbers(season = 1, episode = 1, fromStableList = true),
            resolveOutsideEpisodeNumbers("series", "tt1", "tt1:tvdb:102", season = 1, episode = 2, knownMeta = tivioSeries),
        )
    }

    @Test
    fun `season pack numbers of a tivio episode without aired numbers are null`() {
        val result = resolveOutsideEpisodeNumbers("series", "tt1", "tt1:tvdb:104", season = 2, episode = 4, knownMeta = tivioSeries)

        assertEquals(null, result.season)
        assertEquals(null, result.episode)
    }

    @Test
    fun `season pack numbers keep the given numbers for ordinary ids`() {
        assertEquals(
            OutsideEpisodeNumbers(season = 1, episode = 2, fromStableList = false),
            resolveOutsideEpisodeNumbers("series", "tt0903747", "tt0903747:1:2", season = 1, episode = 2, knownMeta = tivioSeries),
        )
        assertEquals(
            OutsideEpisodeNumbers(season = 1, episode = 5, fromStableList = false),
            resolveOutsideEpisodeNumbers("series", "kitsu:7442", "kitsu:7442:5", season = 1, episode = 5),
        )
        assertEquals(
            OutsideEpisodeNumbers(season = null, episode = null, fromStableList = false),
            resolveOutsideEpisodeNumbers("movie", "tt0133093", "tt0133093", season = null, episode = null),
        )
    }

    @Test
    fun `season pack numbers without a video id keep the given numbers`() {
        assertEquals(
            OutsideEpisodeNumbers(season = 3, episode = 1, fromStableList = false),
            resolveOutsideEpisodeNumbers("series", "tt1", videoId = null, season = 3, episode = 1, knownMeta = tivioSeries),
        )
    }

    @Test
    fun `anime ids keep the given numbers`() {
        assertEquals(
            OutsideEpisodeNumbers(season = 1, episode = 5, fromStableList = false),
            outsideEpisodeNumbers(null, "kitsu:7442", "kitsu:7442:5", season = 1, episode = 5),
        )
    }
}
