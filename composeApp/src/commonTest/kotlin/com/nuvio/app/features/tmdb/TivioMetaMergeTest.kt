package com.nuvio.app.features.tmdb

import com.nuvio.app.features.details.MetaCompany
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaLink
import com.nuvio.app.features.details.MetaPerson
import com.nuvio.app.features.details.MetaTrailer
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.TivioRating
import com.nuvio.app.features.details.TivioSeriesInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TMDB enrichment of Tivio's meta: every non-empty Tivio field wins, TMDB only fills gaps. */
class TivioMetaMergeTest {
    private val enrichment = TmdbEnrichment(
        localizedTitle = "TMDB title",
        description = "TMDB description",
        genres = listOf("TMDB genre"),
        backdrop = "tmdb-backdrop",
        logo = "tmdb-logo",
        poster = "tmdb-poster",
        people = listOf(
            MetaPerson(name = "Keanu Reeves", role = "Neo", photo = "keanu.jpg", tmdbId = 6384),
            MetaPerson(name = "TMDB Only Actor", role = "Extra", photo = "extra.jpg", tmdbId = 1),
        ),
        director = listOf("TMDB Director"),
        writer = listOf("TMDB Writer"),
        releaseInfo = "2000",
        rating = 8.43,
        runtimeMinutes = 140,
        ageRating = "R",
        status = "Released",
        countries = listOf("US"),
        language = "en",
        productionCompanies = listOf(MetaCompany(name = "Warner")),
        networks = emptyList(),
        trailers = listOf(MetaTrailer(id = "tmdb-trailer", key = "tmdbKey", name = "TMDB trailer", site = "YouTube")),
    )

    private val settings = TmdbSettings(enabled = true, useMoreLikeThis = false, useCollections = false)

    private val tivioMovie = MetaDetails(
        id = "tt0133093",
        type = "movie",
        name = "Matrix",
        description = "Tivio description",
        poster = "tivio-poster",
        releaseInfo = "1999",
        runtime = "136 min",
        ageRating = "16",
        genres = listOf("Action", "Science Fiction"),
        cast = listOf(MetaPerson(name = "Keanu Reeves"), MetaPerson(name = "Carrie-Anne Moss")),
        director = listOf("Lana Wachowski", "Lilly Wachowski"),
        writer = listOf("Tivio Writer"),
        trailers = listOf(MetaTrailer(id = "vKQi3bBA1y8", key = "vKQi3bBA1y8", name = "Trailer", site = "YouTube")),
        links = listOf(MetaLink(name = "Tivio", category = "share", url = "https://example.org")),
        fromTivio = true,
        tivioRating = TivioRating(source = "tmdb", value = 8.2),
        tivioAvailable = false,
        tivioAttribution = "Daten von TMDB",
        tivioAttributionUrl = "https://www.themoviedb.org",
    )

    private fun merged(tivio: MetaDetails): MetaDetails = with(TmdbMetadataService) {
        applyEnrichment(tivio, enrichment, emptyMap(), settings).keepingTivioFields(tivio)
    }

    @Test
    fun `tivio movie fields are never overridden by TMDB`() {
        val result = merged(tivioMovie)

        assertEquals("Matrix", result.name)
        assertEquals("Tivio description", result.description)
        assertEquals("tivio-poster", result.poster)
        assertEquals("1999", result.releaseInfo)
        assertEquals("136 min", result.runtime)
        assertEquals("16", result.ageRating)
        assertEquals(listOf("Action", "Science Fiction"), result.genres)
        assertEquals(listOf("Lana Wachowski", "Lilly Wachowski"), result.director)
        assertEquals(listOf("Tivio Writer"), result.writer)
        assertEquals(listOf("vKQi3bBA1y8"), result.trailers.map(MetaTrailer::key))
        assertEquals(tivioMovie.links, result.links)
        assertEquals(listOf("Keanu Reeves", "Carrie-Anne Moss"), result.cast.map(MetaPerson::name))
        assertEquals(TivioRating("tmdb", 8.2), result.tivioRating)
        assertEquals(false, result.tivioAvailable)
        assertEquals("Daten von TMDB", result.tivioAttribution)
        assertEquals("https://www.themoviedb.org", result.tivioAttributionUrl)
        assertTrue(result.fromTivio)
        assertNull(result.tivioSeries)
        assertFalse(result.usesStableEpisodeIds)
    }

    @Test
    fun `TMDB fills only what tivio left empty`() {
        val result = merged(tivioMovie)

        assertEquals("tmdb-backdrop", result.background)
        assertEquals("tmdb-logo", result.logo)
        assertEquals("Released", result.status)
        assertEquals("US", result.country)
        assertEquals(listOf("Warner"), result.productionCompanies.map(MetaCompany::name))
        // Tivio's names keep their order; a TMDB person of the same name adds role and photo.
        val keanu = result.cast.first()
        assertEquals("Neo", keanu.role)
        assertEquals("keanu.jpg", keanu.photo)
        assertEquals(6384, keanu.tmdbId)
        assertNull(result.cast[1].photo)
    }

    @Test
    fun `TMDB vote is a TMDB rating, never an IMDb one`() {
        val result = merged(tivioMovie)

        assertNull(result.imdbRating)
        assertEquals(8.4, result.tmdbRating)
        assertEquals(8.2, result.tmdbRatingForDisplay, "Tivio's rating wins over the app's own TMDB vote")
        assertEquals(8.4, merged(tivioMovie.copy(tivioRating = null)).tmdbRatingForDisplay)
    }

    @Test
    fun `an empty tivio movie is filled by TMDB`() {
        val bare = MetaDetails(id = "tmdb:603", type = "movie", name = "Matrix", fromTivio = true)
        val result = merged(bare)

        assertEquals("Matrix", result.name, "name is always Tivio's")
        assertEquals("TMDB description", result.description)
        assertEquals(listOf("TMDB genre"), result.genres)
        assertEquals(listOf("TMDB Director"), result.director)
        assertEquals(listOf("Keanu Reeves", "TMDB Only Actor"), result.cast.map(MetaPerson::name))
        assertEquals(listOf("tmdbKey"), result.trailers.map(MetaTrailer::key))
        assertEquals("R", result.ageRating)
        assertEquals("tmdb:603", result.id)
    }

    @Test
    fun `tmdb series list keeps tivio episodes, ids and order`() {
        val videos = listOf(
            MetaVideo(id = "tmdb:4629:tmdb:900001", title = "Special", season = 0, episode = 1, tmdbId = 900001),
            MetaVideo(id = "tmdb:4629:tmdb:334079", title = "Pilot", season = 1, episode = 1, tmdbId = 334079),
        )
        val tivio = MetaDetails(
            id = "tmdb:4629", type = "series", name = "SG-1", videos = videos,
            tivioSeries = TivioSeriesInfo(order = "tmdb", orderSource = "tmdb"), fromTivio = true,
        )
        val tmdbEpisodes = mapOf((1 to 1) to TmdbEpisodeEnrichment(title = "TMDB title", overview = null, thumbnail = "thumb", airDate = null, runtimeMinutes = null))
        val result = with(TmdbMetadataService) {
            applyEnrichment(tivio, enrichment, tmdbEpisodes, settings).keepingTivioFields(tivio)
        }

        assertEquals(videos, result.videos)
        assertEquals(tivio.tivioSeries, result.tivioSeries)
        assertTrue(result.usesStableEpisodeIds)
        assertEquals("SG-1", result.name)
    }
}
