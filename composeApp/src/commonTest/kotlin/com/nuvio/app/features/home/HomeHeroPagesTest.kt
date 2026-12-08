package com.nuvio.app.features.home

import com.nuvio.app.features.details.MetaDetails
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HomeHeroPagesTest {

    private val item = MetaPreview(
        id = "tt1",
        type = "movie",
        name = "Film",
        poster = "https://image.tmdb.org/t/p/w342/p.jpg",
        banner = "https://image.tmdb.org/t/p/w1280/b.jpg",
        logo = "https://image.tmdb.org/t/p/w300/l.png",
    )

    @Test
    fun `pending page shows no image and no logo, so the catalog poster is never drawn first`() {
        val plan = heroPagePlan(item, pendingKeys = setOf(item.stableKey()), displayHeightPx = 2_400f)

        assertFalse(plan.resolved)
        assertEquals(emptyList<String>(), plan.imageCandidates)
        assertNull(plan.logoUrl)
        assertNull(plan.preloadImageUrl)
        assertFalse(plan.isReady(settledImageKey = plan.imageKey, settledLogoKey = plan.logoKey))
        assertFalse(plan.isPreloaded { true })
    }

    @Test
    fun `resolved page targets the hero-size backdrop with poster fallback and the logo`() {
        val plan = heroPagePlan(item, pendingKeys = emptySet(), displayHeightPx = 2_400f)

        assertTrue(plan.resolved)
        assertEquals(
            listOf(
                "https://image.tmdb.org/t/p/original/b.jpg",
                "https://image.tmdb.org/t/p/w780/p.jpg",
                "https://image.tmdb.org/t/p/w342/p.jpg",
            ),
            plan.imageCandidates,
        )
        assertEquals("https://image.tmdb.org/t/p/w500/l.png", plan.logoUrl)
        assertEquals("https://image.tmdb.org/t/p/original/b.jpg", plan.preloadImageUrl)
    }

    @Test
    fun `page is ready only when its own image set and logo have settled`() {
        val plan = heroPagePlan(item, pendingKeys = emptySet(), displayHeightPx = 2_400f)

        assertTrue(plan.isReady(plan.imageKey, plan.logoKey))
        assertFalse(plan.isReady(null, plan.logoKey))
        assertFalse(plan.isReady(plan.imageKey, null))
        // State settled for another image set (e.g. other height bucket) does not count.
        val other = heroPagePlan(item, pendingKeys = emptySet(), displayHeightPx = 800f)
        assertFalse(plan.isReady(other.imageKey, plan.logoKey))
    }

    @Test
    fun `page without images or logo is ready on its own`() {
        val bare = MetaPreview(id = "tt2", type = "movie", name = "Bare")
        val plan = heroPagePlan(bare, pendingKeys = emptySet(), displayHeightPx = 2_400f)

        assertEquals("", plan.imageKey)
        assertEquals("", plan.logoKey)
        assertTrue(plan.isReady("", ""))
        assertTrue(plan.isPreloaded { false })
    }

    @Test
    fun `failed details fall back to the w780 poster and the text title`() {
        val failed = MetaPreview(id = "tt3", type = "movie", name = "Film", poster = "https://image.tmdb.org/t/p/w342/p.jpg")
            .withHeroMeta(HomeHeroMeta(details = null, detailsResolved = true))
        val plan = heroPagePlan(failed, pendingKeys = emptySet(), displayHeightPx = 2_400f)

        assertEquals(
            listOf("https://image.tmdb.org/t/p/w780/p.jpg", "https://image.tmdb.org/t/p/w342/p.jpg"),
            plan.imageCandidates,
        )
        assertNull(plan.logoUrl)
    }

    @Test
    fun `preloaded needs the final image and the logo settled`() {
        val plan = heroPagePlan(item, pendingKeys = emptySet(), displayHeightPx = 2_400f)
        val image = "https://image.tmdb.org/t/p/original/b.jpg"
        val logo = "https://image.tmdb.org/t/p/w500/l.png"

        assertTrue(plan.isPreloaded { it == image || it == logo })
        assertFalse(plan.isPreloaded { it == image })
        assertFalse(plan.isPreloaded { it == logo })
    }

    @Test
    fun `logo settles only on a result for the current logo url`() {
        val logo = "https://image.tmdb.org/t/p/w500/l.png"

        assertEquals(HeroLogoLoad.Loaded, heroLogoLoad(logo, logo, isSuccess = true, isError = false))
        assertEquals(HeroLogoLoad.Failed, heroLogoLoad(logo, logo, isSuccess = false, isError = true))
        assertEquals(HeroLogoLoad.Loading, heroLogoLoad(logo, resultData = null, isSuccess = false, isError = false))
        // Stale Error of the earlier null model (before details gave the logo) does not count.
        assertEquals(HeroLogoLoad.Loading, heroLogoLoad(logo, resultData = null, isSuccess = false, isError = true))
        assertEquals(HeroLogoLoad.Loading, heroLogoLoad(logo, "https://other/l.png", isSuccess = true, isError = false))
        // No logo: the text title is used.
        assertEquals(HeroLogoLoad.Failed, heroLogoLoad(null, resultData = null, isSuccess = false, isError = true))
    }

    @Test
    fun `auto-advance takes the first following ready page or waits`() {
        assertEquals(1, heroAutoAdvanceOffset(itemCount = 5) { true })
        assertEquals(3, heroAutoAdvanceOffset(itemCount = 5) { it == 3 || it == 4 })
        assertNull(heroAutoAdvanceOffset(itemCount = 5) { false })
        // The current page itself (offset 0 or itemCount) is never a target.
        assertNull(heroAutoAdvanceOffset(itemCount = 5) { it == 0 || it == 5 })
        assertNull(heroAutoAdvanceOffset(itemCount = 1) { true })
    }

    @Test
    fun `pending keys are items whose details are not resolved yet`() {
        val other = item.copy(id = "tt9")
        val metas = mapOf(
            item.stableKey() to HomeHeroMeta(
                details = MetaDetails(id = "tt1", type = "movie", name = "Film"),
                detailsResolved = true,
            ),
            // Ratings alone do not resolve an item.
            other.stableKey() to HomeHeroMeta(),
        )

        assertEquals(setOf(other.stableKey()), homeHeroPendingKeys(listOf(item, other), metas))
        assertEquals(setOf(item.stableKey()), homeHeroPendingKeys(listOf(item), emptyMap()))
        assertEquals(
            emptySet<String>(),
            homeHeroPendingKeys(listOf(item), mapOf(item.stableKey() to HomeHeroMeta(detailsResolved = true))),
        )
    }
}
