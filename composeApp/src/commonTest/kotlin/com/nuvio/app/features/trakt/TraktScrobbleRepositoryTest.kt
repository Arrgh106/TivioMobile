package com.nuvio.app.features.trakt

import com.nuvio.app.features.tracking.TivioTrackerEpisode
import com.nuvio.app.features.tracking.buildTrackingMediaReference
import com.nuvio.app.features.tracking.tivioEpisodeId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TraktScrobbleRepositoryTest {
    @Test
    fun episodeMappingInput_preservesAddonCatalogIdentity() {
        val media = buildTrackingMediaReference(
            contentType = "anime",
            parentMetaId = "anime-addon:the-crow-girl",
            videoId = "tt33307200:1:3",
            title = "The Crow Girl",
            seasonNumber = 1,
            episodeNumber = 3,
            episodeTitle = "Episode 3",
        )

        val input = media.toTraktEpisodeMappingInput()

        assertEquals("anime-addon:the-crow-girl", input?.contentId)
        assertEquals("anime", input?.contentType)
        assertEquals("tt33307200:1:3", input?.videoId)
        assertEquals(1, input?.season)
        assertEquals(3, input?.episode)
    }

    @Test
    fun tivioEpisode_isRecognisedByItsOwnId() {
        val tivio = buildTrackingMediaReference(
            contentType = "series",
            parentMetaId = "tt0118480",
            videoId = "tt0118480:tvdb:85752",
            seasonNumber = 1,
            episodeNumber = 2,
        )
        val numbered = buildTrackingMediaReference(
            contentType = "series",
            parentMetaId = "tt0118480",
            videoId = "tt0118480:1:2",
            seasonNumber = 1,
            episodeNumber = 2,
        )

        assertEquals("tt0118480:tvdb:85752", tivio.tivioEpisodeId())
        assertNull(numbered.tivioEpisodeId())
    }

    @Test
    fun tivioEpisode_isSentByTvdbIdWithoutNumbers() {
        val item = buildTivioTraktEpisodeItem(
            showTitle = "Stargate",
            showYear = 1997,
            showIds = TraktExternalIds(imdb = "tt0118480"),
            episode = TivioTrackerEpisode(tvdbId = 85752, airedSeason = 1, airedEpisode = 3),
            episodeTitle = "Der Feind in mir",
        )

        assertEquals(85752, item?.tvdbId)
        assertNull(item?.season)
        assertNull(item?.number)
        assertEquals("episode:tvdb:85752", item?.itemKey)
    }

    @Test
    fun tivioEpisode_fallsBackToAiredNumbers() {
        val item = buildTivioTraktEpisodeItem(
            showTitle = "Stargate",
            showYear = 1997,
            showIds = TraktExternalIds(imdb = "tt0118480"),
            episode = TivioTrackerEpisode(airedSeason = 1, airedEpisode = 3),
            episodeTitle = null,
        )

        assertNull(item?.tvdbId)
        assertEquals(1, item?.season)
        assertEquals(3, item?.number)
    }

    @Test
    fun tivioEpisode_byTvdbId_canBeRetriedByAiredNumbers() {
        val item = buildTivioTraktEpisodeItem(
            showTitle = "Stargate",
            showYear = 1997,
            showIds = TraktExternalIds(imdb = "tt0118480"),
            episode = TivioTrackerEpisode(tvdbId = 85752, airedSeason = 1, airedEpisode = 3),
            episodeTitle = null,
        )

        val retry = item?.byAiredNumbers()

        assertNull(retry?.tvdbId)
        assertEquals(1, retry?.season)
        assertEquals(3, retry?.number)
        assertEquals("episode:tt0118480:1:3", retry?.itemKey)
    }

    @Test
    fun tivioEpisode_byTvdbIdWithoutAiredNumbersOrShowIds_hasNoRetry() {
        val withoutAired = buildTivioTraktEpisodeItem(
            showTitle = "Stargate",
            showYear = 1997,
            showIds = TraktExternalIds(imdb = "tt0118480"),
            episode = TivioTrackerEpisode(tvdbId = 85752),
            episodeTitle = null,
        )
        val withoutShowIds = buildTivioTraktEpisodeItem(
            showTitle = "Stargate",
            showYear = 1997,
            showIds = TraktExternalIds(),
            episode = TivioTrackerEpisode(tvdbId = 85752, airedSeason = 1, airedEpisode = 3),
            episodeTitle = null,
        )

        assertNull(withoutAired?.byAiredNumbers())
        assertNull(withoutShowIds?.byAiredNumbers())
    }

    @Test
    fun tivioEpisode_withoutTvdbIdOrAiredNumbers_isNotSent() {
        assertNull(
            buildTivioTraktEpisodeItem(
                showTitle = "Stargate",
                showYear = 1997,
                showIds = TraktExternalIds(imdb = "tt0118480"),
                episode = TivioTrackerEpisode(),
                episodeTitle = null,
            ),
        )
        assertNull(
            buildTivioTraktEpisodeItem(
                showTitle = "Stargate",
                showYear = 1997,
                showIds = TraktExternalIds(),
                episode = TivioTrackerEpisode(airedSeason = 1, airedEpisode = 3),
                episodeTitle = null,
            ),
        )
    }
}
