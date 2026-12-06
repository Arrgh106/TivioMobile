package com.nuvio.app.features.servers

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.TivioSeriesInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ServerEpisodeNumbersTest {
    private val tivioSeries = MetaDetails(
        id = "tt1",
        type = "series",
        name = "Stargate SG-1",
        videos = listOf(
            MetaVideo(
                id = "tt1:tvdb:101", title = "Part 1", released = "1997-07-27",
                season = 1, episode = 1, airedSeason = 1, airedEpisode = 1,
            ),
            MetaVideo(
                id = "tt1:tvdb:103", title = "Enemy", released = "1997-08-08",
                season = 1, episode = 2, airedSeason = 1, airedEpisode = 3,
            ),
            MetaVideo(
                id = "tt1:tvdb:102", title = "Other", released = "1997-08-01",
                season = 1, episode = 3, airedSeason = 1, airedEpisode = 2,
            ),
            MetaVideo(
                id = "tt1:tvdb:104", title = "No aired data", released = "1997-08-15",
                season = 1, episode = 4,
            ),
        ),
        tivioSeries = TivioSeriesInfo(order = "dvd"),
    )

    private fun matcher(meta: MetaDetails?) = ServerMatcher(
        cachedMeta = { _, _ -> meta },
        fetchMeta = { _, _ -> null },
        originalTitle = { _, _ -> null },
    )

    @Test
    fun tivioEpisodeIsRequestedByItsAiredNumbers() {
        val request = matcher(tivioSeries).request("series", "tt1:tvdb:103", 1, 2)!!

        assertEquals("tt1", request.parentId)
        assertEquals(1, request.season)
        assertEquals(3, request.episode)
    }

    @Test
    fun tivioEpisodeWithoutNumbersIsRequestedByItsAiredNumbers() {
        val request = matcher(tivioSeries).request("series", "tt1:tvdb:102", null, null)!!

        assertEquals(1, request.season)
        assertEquals(2, request.episode)
    }

    @Test
    fun tivioEpisodeWithoutAiredNumbersIsNotRequested() {
        assertNull(matcher(tivioSeries).request("series", "tt1:tvdb:104", 1, 4))
    }

    @Test
    fun tivioEpisodeWithoutAiredNumbersInAiredOrderUsesItsDisplayNumbers() {
        val aired = tivioSeries.copy(tivioSeries = TivioSeriesInfo(order = "aired"))
        val request = matcher(aired).request("series", "tt1:tvdb:104", null, null)!!

        assertEquals(1, request.season)
        assertEquals(4, request.episode)
    }

    @Test
    fun ownIdWithoutItsListIsNotRequestedByGivenNumbers() {
        assertNull(matcher(null).request("series", "tt1:tvdb:103", 1, 2))
        assertNull(matcher(tivioSeries).request("series", "tt1:tvdb:999", 1, 2))
        assertNull(matcher(tivioSeries.copy(tivioSeries = null)).request("series", "tt1:tvdb:103", 1, 2))
    }

    @Test
    fun ordinaryEpisodeKeepsItsNumbers() {
        val ordinary = MetaDetails(
            id = "tt0903747",
            type = "series",
            name = "Breaking Bad",
            videos = listOf(MetaVideo(id = "tt0903747:1:2", title = "Two", season = 1, episode = 2)),
        )
        val request = matcher(ordinary).request("series", "tt0903747:1:2", 1, 2)!!

        assertEquals(1, request.season)
        assertEquals(2, request.episode)
    }

    @Test
    fun catalogEpisodeOfTivioListIsFoundByAiredNumbers() {
        assertEquals("tt1:tvdb:103", tivioSeries.episodeByServerNumbers(1, 3)?.id)
        assertEquals("tt1:tvdb:102", tivioSeries.episodeByServerNumbers(1, 2)?.id)
        // Display 1x4 has no aired numbers: never matched by its display numbers.
        assertNull(tivioSeries.episodeByServerNumbers(1, 4))
    }

    @Test
    fun catalogEpisodeOfOrdinaryListIsFoundByItsNumbers() {
        val ordinary = tivioSeries.copy(tivioSeries = null)

        assertEquals("tt1:tvdb:103", ordinary.episodeByServerNumbers(1, 2)?.id)
        assertEquals("tt1:tvdb:104", ordinary.episodeByServerNumbers(1, 4)?.id)
    }
}
