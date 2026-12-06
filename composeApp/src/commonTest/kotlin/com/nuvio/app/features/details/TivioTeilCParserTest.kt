package com.nuvio.app.features.details

import com.nuvio.app.features.watching.domain.stableEpisodeId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tivio's Teil C meta: movies with rating/available/attribution, TMDB series lists. */
class TivioTeilCParserTest {
    @Test
    fun `tivio movie carries rating, availability and attribution but no series list`() {
        val meta = MetaDetailsParser.parse(
            """
            {"meta":{"id":"tt0133093","type":"movie","name":"Matrix","releaseInfo":"1999",
              "genres":["Action"],"cast":["Keanu Reeves"],"director":["Lana Wachowski"],"links":[],
              "behaviorHints":{"tivio":{"available":true,"rating":{"source":"tmdb","value":8.2},
                "attribution":"Daten von TMDB","attribution_url":"https://www.themoviedb.org"}}}}
            """.trimIndent(),
        )

        assertTrue(meta.fromTivio)
        assertNull(meta.tivioSeries, "A movie is no series list, even with behaviorHints.tivio")
        assertFalse(meta.usesStableEpisodeIds)
        assertEquals(TivioRating(source = "tmdb", value = 8.2), meta.tivioRating)
        assertEquals(8.2, meta.tmdbRatingForDisplay)
        assertNull(meta.imdbRating, "Tivio's TMDB rating is never an IMDb rating")
        assertEquals(true, meta.tivioAvailable)
        assertEquals("Daten von TMDB", meta.tivioAttribution)
        assertEquals("https://www.themoviedb.org", meta.tivioAttributionUrl)
        assertEquals(listOf("Keanu Reeves"), meta.cast.map(MetaPerson::name))
    }

    @Test
    fun `missing or malformed tivio movie fields are null`() {
        val meta = MetaDetailsParser.parse(
            """
            {"meta":{"id":"tmdb:603","type":"movie","name":"X",
              "behaviorHints":{"tivio":{"available":"yes","rating":{"source":"tmdb","value":"8.2"},
                "attribution_url":"javascript:alert(1)"}}}}
            """.trimIndent(),
        )

        assertTrue(meta.fromTivio)
        assertEquals("tmdb:603", meta.id)
        assertNull(meta.tivioAvailable)
        assertNull(meta.tivioRating)
        assertNull(meta.tivioAttribution)
        assertNull(meta.tivioAttributionUrl)
        assertEquals(false, MetaDetailsParser.parse(movieWithAvailable(false)).tivioAvailable)
        assertNull(MetaDetailsParser.parse(movieWithRating("{\"value\":8.2}")).tivioRating, "No source")
        assertNull(MetaDetailsParser.parse(movieWithRating("{\"source\":\"tmdb\",\"value\":42}")).tivioRating)
    }

    @Test
    fun `rating and attribution are only read under behaviorHints tivio`() {
        val meta = MetaDetailsParser.parse(
            """
            {"meta":{"id":"tt1","type":"movie","name":"X","imdbRating":"7.1",
              "rating":{"source":"tmdb","value":8.2},"available":false,"attribution":"Other",
              "behaviorHints":{"other":{"rating":{"source":"tmdb","value":5.0}}}}}
            """.trimIndent(),
        )

        assertFalse(meta.fromTivio)
        assertNull(meta.tivioRating)
        assertNull(meta.tivioAvailable)
        assertNull(meta.tivioAttribution)
        assertEquals("7.1", meta.imdbRating)
        assertNull(meta.tmdbRatingForDisplay)
    }

    @Test
    fun `tmdb series list has stable ids, tmdb episode ids and season zero specials`() {
        val meta = MetaDetailsParser.parse(
            """
            {"meta":{"id":"tmdb:4629","type":"series","name":"SG-1","genres":["Sci-Fi & Fantasy"],
              "videos":[
                {"id":"tmdb:4629:tmdb:900001","title":"Special","season":0,"episode":1,
                 "released":"1997-07-01T00:00:00.000Z","available":false,"tmdb_id":900001},
                {"id":"tmdb:4629:tmdb:334079","title":"Das Tor zum Universum","season":1,"episode":1,
                 "released":"1997-07-27T00:00:00.000Z","runtime":92,"available":true,"tmdb_id":334079}
              ],
              "behaviorHints":{"tivio":{"order":"tmdb","order_source":"tmdb",
                "attribution":"Daten von TMDB","attribution_url":"https://www.themoviedb.org"}}}}
            """.trimIndent(),
        )

        val info = assertNotNull(meta.tivioSeries)
        assertTrue(info.isTmdbOrder)
        assertEquals("tmdb", info.orderSource)
        assertEquals("Daten von TMDB", info.attribution)
        assertEquals("Daten von TMDB", meta.tivioAttribution)
        assertTrue(meta.usesStableEpisodeIds)
        assertNull(meta.tivioRating, "Series answers carry no rating")

        val special = meta.videos.single { it.season == 0 }
        assertEquals(900001L, special.tmdbId)
        assertNull(special.tvdbId)
        assertNull(special.airedSeason)
        assertEquals(false, special.inLibrary)
        assertTrue(special.available, "available:false is not 'unreleased'")
        val pilot = meta.videos.single { it.season == 1 }
        assertEquals(334079L, pilot.tmdbId)
        assertEquals(92, pilot.runtime)

        meta.videos.forEach { video ->
            assertEquals(video.id, stableEpisodeId(meta.id, video.season, video.episode, video.id))
            assertNull(meta.outsideSeasonEpisode(video), "TMDB lists have no aired numbers")
        }
    }

    @Test
    fun `tvdb list keeps its order and tvdb ids, tmdb ids stay null`() {
        val meta = MetaDetailsParser.parse(
            """
            {"meta":{"id":"tmdb:4629","type":"series","name":"SG-1",
              "videos":[{"id":"tmdb:4629:tvdb:7497869","title":"Pilot","season":1,"episode":1,"tvdb_id":7497869}],
              "behaviorHints":{"tivio":{"order":"dvd","order_source":"auto"}}}}
            """.trimIndent(),
        )

        assertFalse(assertNotNull(meta.tivioSeries).isTmdbOrder)
        assertEquals(7497869L, meta.videos.single().tvdbId)
        assertNull(meta.videos.single().tmdbId)
        assertEquals("tmdb:4629:tvdb:7497869", stableEpisodeId(meta.id, 1, 1, meta.videos.single().id))
    }

    @Test
    fun `tivio series without order or episodes is no list`() {
        val meta = MetaDetailsParser.parse(
            """{"meta":{"id":"tt1","type":"series","name":"X","behaviorHints":{"tivio":{"attribution":"Daten von TMDB"}}}}""",
        )

        assertTrue(meta.fromTivio)
        assertNull(meta.tivioSeries)
        assertFalse(meta.usesStableEpisodeIds)
    }

    private fun movieWithAvailable(available: Boolean) =
        """{"meta":{"id":"tt1","type":"movie","name":"X","behaviorHints":{"tivio":{"available":$available}}}}"""

    private fun movieWithRating(rating: String) =
        """{"meta":{"id":"tt1","type":"movie","name":"X","behaviorHints":{"tivio":{"rating":$rating}}}}"""
}
