package com.nuvio.app.features.player

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.TivioSeriesInfo
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerStableEpisodeTest {
    // Tivio list in DVD order: list order is the play order, a special sits first.
    private val special = tivio(9000, season = 0, episode = 1)
    private val pilot = tivio(7497869, season = 1, episode = 1)
    private val second = tivio(85752, season = 1, episode = 2)
    private val nextSeason = tivio(85800, season = 2, episode = 1)
    private val tivioVideos = listOf(special, pilot, second, nextSeason)
    private val tivioMeta = MetaDetails(
        id = "tt0118480", type = "series", name = "SG-1", videos = tivioVideos,
        tivioSeries = TivioSeriesInfo(order = "dvd"),
    )

    @Test
    fun nextEpisodeFollowsListOrderByIdAcrossSeasons() {
        // Stale numbers (1x1) must not matter: the id says the second episode is playing.
        val next = PlayerNextEpisodeRules.resolveNextEpisode(
            videos = tivioVideos, currentSeason = 1, currentEpisode = 1,
            currentVideoId = second.id, episodeIdsAreStable = true,
        )
        assertEquals(nextSeason.id, next?.id)
    }

    @Test
    fun nextEpisodeSkipsSpecialsForStableLists() {
        assertNull(
            PlayerNextEpisodeRules.resolveNextEpisode(
                videos = tivioVideos, currentSeason = 2, currentEpisode = 1,
                currentVideoId = nextSeason.id, episodeIdsAreStable = true,
            ),
        )
        // A special in the middle of the list is passed over.
        assertEquals(
            second.id,
            PlayerNextEpisodeRules.resolveNextEpisode(
                videos = listOf(pilot, special, second), currentSeason = 1, currentEpisode = 1,
                currentVideoId = pilot.id, episodeIdsAreStable = true,
            )?.id,
        )
    }

    @Test
    fun nextEpisodeForOrdinaryListsStillUsesNumbers() {
        val videos = listOf(
            MetaVideo("show:1:2", "E2", season = 1, episode = 2),
            MetaVideo("show:1:1", "E1", season = 1, episode = 1),
            MetaVideo("show:2:1", "E3", season = 2, episode = 1),
        )
        assertEquals(
            "show:2:1",
            PlayerNextEpisodeRules.resolveNextEpisode(videos, currentSeason = 1, currentEpisode = 2)?.id,
        )
    }

    @Test
    fun stableListNumbersComeFromTheListById() {
        assertEquals(1 to 2, stableListEpisodeNumbers(tivioMeta, second.id))
        assertNull(stableListEpisodeNumbers(tivioMeta, "tt0118480:tvdb:1"))
        assertNull(stableListEpisodeNumbers(tivioMeta, null))
        assertNull(stableListEpisodeNumbers(tivioMeta.copy(tivioSeries = null), second.id))
        assertNull(stableListEpisodeNumbers(null, second.id))
    }

    @Test
    fun currentRowIsFoundByIdForStableLists() {
        assertTrue(isCurrentPlayerEpisode(second, 1, 1, second.id, episodeIdsAreStable = true))
        assertFalse(isCurrentPlayerEpisode(pilot, 1, 1, second.id, episodeIdsAreStable = true))
        // Without an id the numbers decide.
        assertTrue(isCurrentPlayerEpisode(pilot, 1, 1, null, episodeIdsAreStable = true))
        // Ordinary lists keep comparing numbers.
        assertTrue(isCurrentPlayerEpisode(pilot, 1, 1, second.id, episodeIdsAreStable = false))
        assertFalse(isCurrentPlayerEpisode(second, 1, 1, second.id, episodeIdsAreStable = false))
    }

    private fun tivio(tvdbId: Long, season: Int, episode: Int) = MetaVideo(
        id = "tt0118480:tvdb:$tvdbId", title = "Episode $tvdbId", released = "2000-01-01",
        season = season, episode = episode, tvdbId = tvdbId,
    )
}
