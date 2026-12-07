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
    fun `initial underlay is the catalog poster unchanged`() {
        val item = MetaPreview(id = "tt1", type = "movie", name = "Film", poster = "https://image.tmdb.org/t/p/w500/p.jpg")
        assertEquals("https://image.tmdb.org/t/p/w500/p.jpg", heroInitialUnderlayUrl(item))
        assertEquals(null, heroInitialUnderlayUrl(item.copy(poster = " ")))
        assertEquals(
            listOf("https://image.tmdb.org/t/p/w500/p.jpg", "https://image.tmdb.org/t/p/w780/p.jpg"),
            heroBackdropLayers(heroInitialUnderlayUrl(item), heroBackdropUrl(item, 2_400f)),
        )
    }

    @Test
    fun `previous image stays underneath until the new one is shown`() {
        assertEquals(listOf("b"), heroBackdropLayers(shownUrl = null, targetUrl = "b"))
        assertEquals(listOf("p", "b"), heroBackdropLayers(shownUrl = "p", targetUrl = "b"))
        assertEquals(listOf("b"), heroBackdropLayers(shownUrl = "b", targetUrl = "b"))
        assertEquals(listOf("p"), heroBackdropLayers(shownUrl = "p", targetUrl = null))
        assertEquals(emptyList<String>(),heroBackdropLayers(shownUrl = null, targetUrl = null))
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
