package com.nuvio.app.features.home

import kotlin.test.Test
import kotlin.test.assertEquals

class HeroImageUrlsTest {

    @Test
    fun `background is upgraded to original`() {
        assertEquals(
            "https://image.tmdb.org/t/p/original/abc.jpg",
            tmdbImageUrlForHero("https://image.tmdb.org/t/p/w1280/abc.jpg", HeroImageKind.Background),
        )
        assertEquals(
            "https://image.tmdb.org/t/p/original/abc.jpg",
            tmdbImageUrlForHero("https://image.tmdb.org/t/p/w780/abc.jpg", HeroImageKind.Background),
        )
    }

    @Test
    fun `poster is upgraded to w780`() {
        assertEquals(
            "https://image.tmdb.org/t/p/w780/p.jpg",
            tmdbImageUrlForHero("https://image.tmdb.org/t/p/w500/p.jpg", HeroImageKind.Poster),
        )
    }

    @Test
    fun `logo is upgraded to w500 but larger logos stay`() {
        assertEquals(
            "https://image.tmdb.org/t/p/w500/l.png",
            tmdbImageUrlForHero("https://image.tmdb.org/t/p/w300/l.png", HeroImageKind.Logo),
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w500/l.png",
            tmdbImageUrlForHero("https://image.tmdb.org/t/p/w500/l.png", HeroImageKind.Logo),
        )
        assertEquals(
            "https://image.tmdb.org/t/p/original/l.png",
            tmdbImageUrlForHero("https://image.tmdb.org/t/p/original/l.png", HeroImageKind.Logo),
        )
    }

    @Test
    fun `never downgrades larger sizes`() {
        assertEquals(
            "https://image.tmdb.org/t/p/original/p.jpg",
            tmdbImageUrlForHero("https://image.tmdb.org/t/p/original/p.jpg", HeroImageKind.Poster),
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w1280/p.jpg",
            tmdbImageUrlForHero("https://image.tmdb.org/t/p/w1280/p.jpg", HeroImageKind.Poster),
        )
    }

    @Test
    fun `hero backdrop prefers the backdrop over the poster`() {
        val item = MetaPreview(
            id = "tt1",
            type = "movie",
            name = "Film",
            poster = "https://image.tmdb.org/t/p/w500/p.jpg",
        )
        val tall = 2_400f
        assertEquals("https://image.tmdb.org/t/p/w780/p.jpg", heroBackdropUrl(item, tall))
        assertEquals(
            "https://image.tmdb.org/t/p/original/b.jpg",
            heroBackdropUrl(item.copy(banner = "https://image.tmdb.org/t/p/w780/b.jpg"), tall),
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w1280/b.jpg",
            heroBackdropUrl(item.copy(banner = "https://image.tmdb.org/t/p/w780/b.jpg"), 900f),
        )
        assertEquals("https://image.tmdb.org/t/p/w780/p.jpg", heroBackdropUrl(item.copy(banner = " "), tall))
        assertEquals(null, heroBackdropUrl(item.copy(poster = null), tall))
    }

    @Test
    fun `details hero uses the same rule as the home hero`() {
        val background = "https://image.tmdb.org/t/p/w1280/b.jpg"
        val poster = "https://image.tmdb.org/t/p/w342/p.jpg"
        // Phone details hero: 547 dp * 2.625 density * 1.08 zoom ~ 1551 px -> original.
        assertEquals(
            "https://image.tmdb.org/t/p/original/b.jpg",
            heroBackdropUrl(background = background, poster = poster, displayHeightPx = 1_436f * 1.08f),
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w1280/b.jpg",
            heroBackdropUrl(background = background, poster = poster, displayHeightPx = 900f),
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w780/p.jpg",
            heroBackdropUrl(background = null, poster = poster, displayHeightPx = 1_600f),
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w780/p.jpg",
            heroBackdropUrl(background = "", poster = poster, displayHeightPx = 1_600f),
        )
        assertEquals(null, heroBackdropUrl(background = null, poster = " ", displayHeightPx = 1_600f))
        // Same source and same height bucket -> identical URL for Home and details (cache hit).
        val item = MetaPreview(id = "tt1", type = "movie", name = "Film", poster = poster, banner = background)
        assertEquals(
            heroBackdropUrl(item, 1_200f),
            heroBackdropUrl(background = background, poster = poster, displayHeightPx = 1_500f),
        )
    }

    @Test
    fun `backdrop size follows the drawn hero height`() {
        assertEquals("w1280", heroBackdropTmdbSize(720f))
        assertEquals("w1280", heroBackdropTmdbSize(1_000f))
        assertEquals("original", heroBackdropTmdbSize(1_001f))
        assertEquals(
            "https://image.tmdb.org/t/p/w1280/b.jpg",
            tmdbImageUrlForHero("https://image.tmdb.org/t/p/w1280/b.jpg", HeroImageKind.Background, 800f),
        )
        assertEquals(
            "https://image.tmdb.org/t/p/original/b.jpg",
            tmdbImageUrlForHero("https://image.tmdb.org/t/p/original/b.jpg", HeroImageKind.Background, 800f),
        )
        assertEquals(
            "https://image.tmdb.org/t/p/original/b.jpg",
            tmdbImageUrlForHero("https://image.tmdb.org/t/p/w1280/b.jpg", HeroImageKind.Background, 1_200f * 1.14f),
        )
    }

    @Test
    fun `candidates are the backdrop, the hero-size poster, then the catalog poster`() {
        assertEquals(
            listOf(
                "https://image.tmdb.org/t/p/original/b.jpg",
                "https://image.tmdb.org/t/p/w780/p.jpg",
                // Last: the poster exactly as the rows load it (often cached, e.g. offline).
                "https://image.tmdb.org/t/p/w342/p.jpg",
            ),
            heroBackdropCandidates(
                background = "https://image.tmdb.org/t/p/w1280/b.jpg",
                poster = "https://image.tmdb.org/t/p/w342/p.jpg",
                displayHeightPx = 2_400f,
            ),
        )
        assertEquals(
            listOf("https://image.tmdb.org/t/p/w780/p.jpg", "https://image.tmdb.org/t/p/w342/p.jpg"),
            heroBackdropCandidates(background = " ", poster = "https://image.tmdb.org/t/p/w342/p.jpg", displayHeightPx = 2_400f),
        )
        assertEquals(listOf("x"), heroBackdropCandidates(background = "x", poster = "x", displayHeightPx = 2_400f))
        // A poster that is already hero size is not repeated.
        assertEquals(
            listOf("https://image.tmdb.org/t/p/w780/p.jpg"),
            heroBackdropCandidates(background = null, poster = "https://image.tmdb.org/t/p/w780/p.jpg", displayHeightPx = 2_400f),
        )
        assertEquals(emptyList<String>(), heroBackdropCandidates(background = null, poster = null, displayHeightPx = 2_400f))
    }

    @Test
    fun `logo url is upgraded and blank logos are dropped`() {
        val item = MetaPreview(id = "tt1", type = "movie", name = "Film", logo = "https://image.tmdb.org/t/p/w300/l.png")
        assertEquals("https://image.tmdb.org/t/p/w500/l.png", heroLogoUrl(item))
        assertEquals(null, heroLogoUrl(item.copy(logo = " ")))
        assertEquals(null, heroLogoUrl(item.copy(logo = null)))
    }

    @Test
    fun `other urls are left untouched`() {
        val urls = listOf(
            "https://images.metahub.space/background/medium/tt1/img",
            "http://image.tmdb.org/t/p/w500/p.jpg",
            "https://image.tmdb.org/t/p/w500/",
            "https://image.tmdb.org/t/p/",
            "https://image.tmdb.org/t/p/h632/p.jpg",
            "https://example.com/t/p/w500/p.jpg",
            "",
        )
        urls.forEach { url ->
            HeroImageKind.entries.forEach { kind ->
                assertEquals(url, tmdbImageUrlForHero(url, kind))
            }
        }
        assertEquals(null, tmdbImageUrlForHero(null, HeroImageKind.Background))
    }
}
