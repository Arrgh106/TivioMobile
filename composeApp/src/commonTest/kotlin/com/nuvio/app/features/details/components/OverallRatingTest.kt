package com.nuvio.app.features.details.components

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaExternalRating
import com.nuvio.app.features.details.TivioRating
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.withHeroMeta
import com.nuvio.app.features.home.HomeHeroMeta
import com.nuvio.app.features.mdblist.MdbListMetadataService.PROVIDER_IMDB
import com.nuvio.app.features.mdblist.MdbListMetadataService.PROVIDER_TMDB
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class OverallRatingTest {

    private fun select(
        imdb: String? = null,
        tmdb: Double? = null,
        show: Boolean = true,
        mdbList: Boolean = false,
        mdbListRatings: List<MetaExternalRating> = emptyList(),
    ) = selectOverallRating(imdb, tmdb, show, mdbList, mdbListRatings)

    @Test
    fun `real IMDb value keeps the IMDb label`() {
        assertEquals(OverallRating(OverallRatingSource.IMDB, "7.8"), select(imdb = "7.8", tmdb = 8.2))
    }

    @Test
    fun `TMDB value is labelled TMDB with one decimal when there is no IMDb value`() {
        assertEquals(OverallRating(OverallRatingSource.TMDB, "8.2"), select(tmdb = 8.2))
        assertEquals(OverallRating(OverallRatingSource.TMDB, "7.0"), select(tmdb = 7.0))
        assertEquals(OverallRating(OverallRatingSource.TMDB, "6.5"), select(imdb = " ", tmdb = 6.46))
    }

    @Test
    fun `invalid or zero IMDb falls back to TMDB`() {
        assertEquals(OverallRatingSource.TMDB, select(imdb = "n/a", tmdb = 6.0)?.source)
        assertEquals(OverallRatingSource.TMDB, select(imdb = "0", tmdb = 6.0)?.source)
    }

    @Test
    fun `nothing when no positive value or the setting is off`() {
        assertNull(select())
        assertNull(select(tmdb = 0.0))
        assertNull(select(tmdb = Double.NaN))
        assertNull(select(imdb = "7.8", tmdb = 8.2, show = false))
    }

    @Test
    fun `MDBList hides IMDb as today but keeps TMDB unless MDBList has its own TMDB entry`() {
        assertNull(select(imdb = "7.8", mdbList = true))
        assertEquals(
            OverallRating(OverallRatingSource.TMDB, "8.2"),
            select(imdb = "7.8", tmdb = 8.2, mdbList = true, mdbListRatings = listOf(MetaExternalRating(PROVIDER_IMDB, 7.8))),
        )
        assertEquals(OverallRatingSource.TMDB, select(tmdb = 8.2, mdbList = true)?.source)
        assertNull(select(tmdb = 8.2, mdbList = true, mdbListRatings = listOf(MetaExternalRating(PROVIDER_TMDB, 82.0))))
    }

    @Test
    fun `details page uses Tivio's TMDB rating before the app's own vote`() {
        val meta = MetaDetails(
            id = "tt1",
            type = "movie",
            name = "Movie",
            tmdbRating = 7.1,
            tivioRating = TivioRating(source = "tmdb", value = 8.2),
        )
        assertEquals(
            OverallRating(OverallRatingSource.TMDB, "8.2"),
            select(imdb = meta.imdbRating, tmdb = meta.tmdbRatingForDisplay),
        )
    }

    @Test
    fun `hero takes the TMDB rating from full meta`() {
        val preview = MetaPreview(id = "tt1", type = "movie", name = "Movie", tmdbRating = 6.0)
        val merged = preview.withHeroMeta(
            HomeHeroMeta(
                details = MetaDetails(
                    id = "tt1",
                    type = "movie",
                    name = "Movie",
                    tivioRating = TivioRating(source = "tmdb", value = 8.2),
                ),
            ),
        )
        assertNull(merged.imdbRating)
        assertEquals(8.2, merged.tmdbRating)
        assertEquals(6.0, preview.withHeroMeta(HomeHeroMeta()).tmdbRating)
    }
}
