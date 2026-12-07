package com.nuvio.app.features.home

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaExternalRating
import kotlin.test.Test
import kotlin.test.assertEquals

class HomeHeroMetaRepositoryTest {

    private val preview = MetaPreview(
        id = "tt1",
        type = "series",
        name = "Show",
        imdbRating = "7.1",
        genres = listOf("Drama"),
        runtime = "52 min",
        status = "Continuing",
    )

    @Test
    fun `full meta fills hero fields over catalog values`() {
        val merged = preview.withHeroMeta(
            HomeHeroMeta(
                details = MetaDetails(
                    id = "tt1",
                    type = "series",
                    name = "Show",
                    imdbRating = "8.4",
                    genres = listOf("Crime"),
                    runtime = "58 min",
                    status = "Ended",
                    ageRating = "TV-MA",
                    language = "en",
                ),
            ),
        )

        assertEquals("8.4", merged.imdbRating)
        assertEquals(listOf("Crime"), merged.genres)
        assertEquals("58 min", merged.runtime)
        assertEquals("Ended", merged.status)
        assertEquals("TV-MA", merged.ageRating)
        assertEquals("en", merged.language)
    }

    @Test
    fun `catalog values stay when full meta has gaps`() {
        val merged = preview.withHeroMeta(
            HomeHeroMeta(
                details = MetaDetails(
                    id = "tt1",
                    type = "series",
                    name = "Show",
                    imdbRating = " ",
                    runtime = "",
                ),
            ),
        )

        assertEquals("7.1", merged.imdbRating)
        assertEquals(listOf("Drama"), merged.genres)
        assertEquals("52 min", merged.runtime)
        assertEquals("Continuing", merged.status)
        assertEquals(null, merged.ageRating)
    }

    @Test
    fun `full meta fills missing backdrop and logo`() {
        val merged = preview.copy(poster = "https://image.tmdb.org/t/p/w500/p.jpg").withHeroMeta(
            HomeHeroMeta(
                details = MetaDetails(
                    id = "tt1",
                    type = "series",
                    name = "Show",
                    background = "https://image.tmdb.org/t/p/w1280/b.jpg",
                    logo = "https://image.tmdb.org/t/p/w500/l.png",
                ),
            ),
        )

        assertEquals("https://image.tmdb.org/t/p/w1280/b.jpg", merged.banner)
        assertEquals("https://image.tmdb.org/t/p/w500/l.png", merged.logo)
        assertEquals("https://image.tmdb.org/t/p/w500/p.jpg", merged.poster)
    }

    @Test
    fun `catalog backdrop and logo win over full meta`() {
        val merged = preview.copy(banner = "https://catalog/b.jpg", logo = "https://catalog/l.png").withHeroMeta(
            HomeHeroMeta(
                details = MetaDetails(
                    id = "tt1",
                    type = "series",
                    name = "Show",
                    background = "https://image.tmdb.org/t/p/w1280/b.jpg",
                    logo = "https://image.tmdb.org/t/p/w500/l.png",
                ),
            ),
        )

        assertEquals("https://catalog/b.jpg", merged.banner)
        assertEquals("https://catalog/l.png", merged.logo)
    }

    @Test
    fun `blank catalog images fall back to full meta and gaps keep null`() {
        val merged = preview.copy(banner = " ", logo = "").withHeroMeta(
            HomeHeroMeta(
                details = MetaDetails(
                    id = "tt1",
                    type = "series",
                    name = "Show",
                    background = "https://image.tmdb.org/t/p/w1280/b.jpg",
                ),
            ),
        )

        assertEquals("https://image.tmdb.org/t/p/w1280/b.jpg", merged.banner)
        assertEquals("", merged.logo)
        assertEquals(null, preview.withHeroMeta(HomeHeroMeta()).banner)
        assertEquals(null, preview.withHeroMeta(HomeHeroMeta()).logo)
    }

    @Test
    fun `ratings attach without full meta`() {
        val ratings = listOf(MetaExternalRating(source = "imdb", value = 8.4))

        val merged = preview.withHeroMeta(HomeHeroMeta(ratings = ratings))

        assertEquals(ratings, merged.externalRatings)
        assertEquals("7.1", merged.imdbRating)
        assertEquals("52 min", merged.runtime)
    }
}
