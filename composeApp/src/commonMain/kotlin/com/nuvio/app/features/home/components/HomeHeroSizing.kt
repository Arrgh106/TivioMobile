package com.nuvio.app.features.home.components

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.watchprogress.ContinueWatchingSectionStyle
import kotlin.math.abs

/**
 * The space the hero is sized in: the screen's width and height and the height of the bottom
 * navigation drawn over it. Home measures it inside the tab host (below a classic bottom bar,
 * under a floating or native one); a service home page is a pushed screen without bottom
 * navigation and therefore taller, so it reuses Home's viewport ([serviceHomeHeroViewport]) and
 * its hero gets exactly Home's size.
 */
@Immutable
internal data class HomeHeroViewport(
    val width: Dp,
    val height: Dp,
    val bottomNavigationOverlay: Dp,
)

/** What [HomeHeroSection] / [HomeSkeletonHero] are sized from. */
@Immutable
internal data class HomeHeroSizing(
    val viewportHeight: Dp,
    val mobileBelowSectionHeightHint: Dp?,
)

/**
 * The hero sizing of Home and of service home pages (one function, so the two cannot drift).
 * On phones with visible Continue Watching rows the hero leaves room for them and for the bottom
 * navigation; tablets size the hero by width only (see [homeHeroLayout]).
 */
internal fun homeHeroSizing(
    viewport: HomeHeroViewport,
    continueWatchingVisible: Boolean,
    hasContinueWatchingRows: Boolean,
    continueWatchingStyle: ContinueWatchingSectionStyle,
    continueWatchingLayout: ContinueWatchingLayout,
    basePosterWidthDp: Int,
): HomeHeroSizing {
    val hint = if (viewport.width.value < 600f && continueWatchingVisible && hasContinueWatchingRows) {
        continueWatchingHeroViewportReserveHeight(
            style = continueWatchingStyle,
            layout = continueWatchingLayout,
            basePosterWidthDp = basePosterWidthDp,
        ) + viewport.bottomNavigationOverlay
    } else {
        null
    }
    return HomeHeroSizing(viewportHeight = viewport.height, mobileBelowSectionHeightHint = hint)
}

/**
 * The viewport a service home page sizes its hero in: Home's last measured viewport when it has
 * the same width (same device orientation / window size), else the page's own (e.g. after a
 * process restore before Home was ever laid out).
 */
internal fun serviceHomeHeroViewport(
    homeViewport: HomeHeroViewport?,
    ownWidth: Dp,
    ownHeight: Dp,
): HomeHeroViewport =
    homeViewport?.takeIf { abs(it.width.value - ownWidth.value) < 0.5f }
        ?: HomeHeroViewport(width = ownWidth, height = ownHeight, bottomNavigationOverlay = 0.dp)

/** Home's last measured hero viewport, read by service home pages. Main thread only. */
internal object HomeHeroViewportMemory {
    var last: HomeHeroViewport? by mutableStateOf(null)
        private set

    fun record(viewport: HomeHeroViewport) {
        if (last != viewport) last = viewport
    }
}
