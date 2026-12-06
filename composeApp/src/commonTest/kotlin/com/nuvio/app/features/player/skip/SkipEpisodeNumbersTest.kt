package com.nuvio.app.features.player.skip

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.TivioSeriesInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SkipEpisodeNumbersTest {
    private val withAired = MetaVideo(
        id = "tt0118480:tvdb:85752", title = "Der Feind in mir", season = 1, episode = 2,
        airedSeason = 1, airedEpisode = 3,
    )
    private val withoutAired = MetaVideo(
        id = "tt0118480:tvdb:99", title = "No aired data", season = 1, episode = 4,
    )
    private val dvdList = MetaDetails(
        id = "tt0118480", type = "series", name = "SG-1", videos = listOf(withAired, withoutAired),
        tivioSeries = TivioSeriesInfo(order = "dvd"),
    )

    @Test
    fun ordinaryEpisodesKeepTheirNumbers() {
        assertFalse(skipLookupNeedsEpisodeList("tt1", "tt1:2:5", 2, 5))
        assertEquals(2 to 5, skipLookupSeasonEpisode("tt1", "tt1:2:5", 2, 5, meta = null))
        assertNull(skipLookupSeasonEpisode("tt1", "tt1:2:5", null, 5, meta = null))
        // Anime ids have their own lookup.
        assertFalse(skipLookupNeedsEpisodeList("kitsu:1", "kitsu:1:5", 1, 5))
    }

    @Test
    fun ownIdEpisodesUseAiredNumbers() {
        assertTrue(skipLookupNeedsEpisodeList("tt0118480", withAired.id, 1, 2))
        assertEquals(1 to 3, skipLookupSeasonEpisode("tt0118480", withAired.id, 1, 2, dvdList))
    }

    @Test
    fun ownIdEpisodesWithoutAiredNumbersOrListAreSkipped() {
        assertNull(skipLookupSeasonEpisode("tt0118480", withoutAired.id, 1, 4, dvdList))
        assertNull(skipLookupSeasonEpisode("tt0118480", withAired.id, 1, 2, meta = null))
        assertNull(skipLookupSeasonEpisode("tt0118480", "tt0118480:tvdb:1", 1, 2, dvdList))
    }

    @Test
    fun listInAiredOrderMayUseDisplayNumbers() {
        val airedList = dvdList.copy(tivioSeries = TivioSeriesInfo(order = "aired"))
        assertEquals(1 to 4, skipLookupSeasonEpisode("tt0118480", withoutAired.id, 1, 4, airedList))
    }

    @Test
    fun ownIdFormInListWithoutStableIdsKeepsNumbers() {
        val ordinary = dvdList.copy(tivioSeries = null)
        assertEquals(1 to 2, skipLookupSeasonEpisode("tt0118480", withAired.id, 1, 2, ordinary))
    }
}
