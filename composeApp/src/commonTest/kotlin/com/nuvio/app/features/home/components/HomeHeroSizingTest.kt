package com.nuvio.app.features.home.components

import androidx.compose.ui.unit.dp
import com.nuvio.app.features.watchprogress.ContinueWatchingSectionStyle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Home and service home pages size their hero with one function, in Home's viewport. */
class HomeHeroSizingTest {
    private val cwLayout = rememberContinueWatchingLayout(maxWidthDp = 390f)

    private fun sizing(viewport: HomeHeroViewport, hasRows: Boolean = true) = homeHeroSizing(
        viewport = viewport,
        continueWatchingVisible = true,
        hasContinueWatchingRows = hasRows,
        continueWatchingStyle = ContinueWatchingSectionStyle.Card,
        continueWatchingLayout = cwLayout,
        basePosterWidthDp = 110,
    )

    private fun heroHeight(sizing: HomeHeroSizing, widthDp: Float) = homeHeroLayout(
        maxWidthDp = widthDp,
        viewportHeightDp = sizing.viewportHeight.value,
        mobileBelowSectionHeightHintDp = sizing.mobileBelowSectionHeightHint?.value,
    ).heroHeight

    @Test
    fun `service home page on a phone gets exactly the home hero height`() {
        // Home: tab content above a classic bottom bar, floating bar overlay of 72 dp.
        val home = HomeHeroViewport(width = 390.dp, height = 764.dp, bottomNavigationOverlay = 72.dp)
        // The pushed service home page is full height and has no bottom navigation.
        val viewport = serviceHomeHeroViewport(home, ownWidth = 390.dp, ownHeight = 844.dp)

        assertEquals(home, viewport)
        assertEquals(heroHeight(sizing(home), 390f), heroHeight(sizing(viewport), 390f))
    }

    @Test
    fun `own measurement would have made the service home hero taller`() {
        val home = HomeHeroViewport(width = 390.dp, height = 764.dp, bottomNavigationOverlay = 72.dp)
        val own = HomeHeroViewport(width = 390.dp, height = 844.dp, bottomNavigationOverlay = 0.dp)
        assertTrue(heroHeight(sizing(own), 390f) > heroHeight(sizing(home), 390f))
    }

    @Test
    fun `without a measured home of the same width the page uses its own viewport`() {
        val own = HomeHeroViewport(width = 390.dp, height = 844.dp, bottomNavigationOverlay = 0.dp)
        assertEquals(own, serviceHomeHeroViewport(null, ownWidth = 390.dp, ownHeight = 844.dp))
        val rotatedHome = HomeHeroViewport(width = 844.dp, height = 390.dp, bottomNavigationOverlay = 0.dp)
        assertEquals(own, serviceHomeHeroViewport(rotatedHome, ownWidth = 390.dp, ownHeight = 844.dp))
    }

    @Test
    fun `bottom navigation is reserved only on phones with continue watching rows`() {
        val phone = HomeHeroViewport(width = 390.dp, height = 764.dp, bottomNavigationOverlay = 72.dp)
        val reserve = continueWatchingHeroViewportReserveHeight(ContinueWatchingSectionStyle.Card, cwLayout, 110)
        assertEquals(reserve + 72.dp, sizing(phone).mobileBelowSectionHeightHint)
        assertNull(sizing(phone, hasRows = false).mobileBelowSectionHeightHint)
        val tablet = HomeHeroViewport(width = 1024.dp, height = 1366.dp, bottomNavigationOverlay = 0.dp)
        assertNull(sizing(tablet).mobileBelowSectionHeightHint)
    }

    @Test
    fun `tablet hero height depends on the width only`() {
        val home = HomeHeroViewport(width = 1024.dp, height = 1300.dp, bottomNavigationOverlay = 0.dp)
        val page = HomeHeroViewport(width = 1024.dp, height = 1366.dp, bottomNavigationOverlay = 0.dp)
        assertEquals(heroHeight(sizing(home), 1024f), heroHeight(sizing(page), 1024f))
    }
}
