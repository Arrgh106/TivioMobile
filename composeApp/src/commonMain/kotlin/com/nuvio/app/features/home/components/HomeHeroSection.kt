package com.nuvio.app.features.home.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Scale
import com.nuvio.app.core.ui.preloadBackdropFocus
import com.nuvio.app.core.ui.focusedAlignment
import com.nuvio.app.core.ui.rememberBackdropFocusState
import com.nuvio.app.core.ui.heroStretchHeight
import com.nuvio.app.core.ui.LocalVerticalBarPadding
import com.nuvio.app.core.ui.ScreenActivityEffect
import com.nuvio.app.core.ui.heroStretchZoom
import com.nuvio.app.core.ui.centeredVerticalBarPadding
import com.nuvio.app.core.ui.withVerticalBar
import com.nuvio.app.core.ui.skeleton
import com.nuvio.app.features.home.HeroLogoLoad
import com.nuvio.app.features.home.HeroPagePlan
import com.nuvio.app.features.home.heroAutoAdvanceOffset
import com.nuvio.app.features.home.heroLogoLoad
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.heroPagePlan
import com.nuvio.app.features.home.stableKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs

private const val HERO_BACKGROUND_PARALLAX = 0.055f
private const val HERO_BACKGROUND_SCALE = 1.14f
private const val HERO_BACKDROP_FADE_MS = 320
private const val HERO_LOGO_MAX_PX = 1000
private const val HERO_CONTENT_PARALLAX = 0.18f
private const val HERO_SCROLL_PARALLAX = 0.3f
private const val HERO_SCROLL_DOWN_SCALE_MULTIPLIER = 0.0001f
private const val HERO_SCROLL_UP_SCALE_MULTIPLIER = 0.002f
private const val HERO_SCROLL_MAX_SCALE = 1.3f
private const val HERO_SWIPE_THRESHOLD_FRACTION = 0.16f
private const val HERO_SWIPE_VELOCITY_THRESHOLD = 300f
private const val HERO_AUTO_SCROLL_INTERVAL_MS = 8_000L
private const val HERO_AUTO_ADVANCE_WAIT_MS = 6_000L
private const val HERO_MAX_REMEMBERED_PAGES = 64
private const val HERO_MAX_PRELOADED_URLS = 128
private const val MOBILE_HERO_VIEWPORT_RATIO = 0.82f
private const val MOBILE_HERO_MIN_HEIGHT_DP = 360f
private const val MOBILE_HERO_MAX_HEIGHT_DP = 760f

internal data class HomeHeroLayout(
    val isTablet: Boolean,
    val heroHeight: Dp,
    val contentMaxWidth: Dp,
    val contentWidthFraction: Float,
    val contentHorizontalPadding: Dp,
    val contentVerticalPadding: Dp,
    val bottomFadeHeight: Dp,
    val logoWidthFraction: Float,
)

@Composable
fun HomeHeroSection(
    items: List<MetaPreview>,
    modifier: Modifier = Modifier,
    viewportHeight: Dp? = null,
    mobileBelowSectionHeightHint: Dp? = null,
    listState: LazyListState? = null,
    stretchPx: () -> Float = { 0f },
    showImdbRating: Boolean = true,
    showMdbListRatings: Boolean = false,
    /** Stable keys of [items] whose details are still loading; those pages show the skeleton. */
    pendingItemKeys: Set<String> = emptySet(),
    /** Keep this outside the list item so pages revealed once are not faded in again. */
    revealMemory: HomeHeroRevealMemory = rememberHomeHeroRevealMemory(),
    onItemClick: ((MetaPreview) -> Unit)? = null,
) {
    if (items.isEmpty()) return

    val pagerState = key(items.size) {
        rememberPagerState(
            initialPage = if (items.size > 1) {
                Int.MAX_VALUE / 2 - (Int.MAX_VALUE / 2) % items.size
            } else {
                0
            },
            pageCount = { if (items.size > 1) Int.MAX_VALUE else 1 },
        )
    }
    val coroutineScope = rememberCoroutineScope()
    val autoScrollPage = pagerState.settledPage

    LaunchedEffect(pagerState) {
        pagerState.scrollToPage(pagerState.currentPage)
    }

    ScreenActivityEffect(pagerState) { active ->
        if (!active) {
            pagerState.stopScroll(MutatePriority.PreventUserInput)
            pagerState.scrollToPage(pagerState.currentPage)
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .homeHeroPagerGesture(
                pagerState = pagerState,
                itemCount = items.size,
                coroutineScope = coroutineScope,
            )
            .clip(RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp)),
    ) {
        val layout = homeHeroLayout(
            maxWidthDp = maxWidth.value,
            viewportHeightDp = viewportHeight?.value,
            mobileBelowSectionHeightHintDp = mobileBelowSectionHeightHint?.value,
        )
        val heroWidthPx = with(LocalDensity.current) { maxWidth.toPx() }
        val heroHeightPx = with(LocalDensity.current) { layout.heroHeight.toPx() }
        // Drawn backdrop height (zoomed); decides w1280 vs original for TMDB backdrops.
        val backdropDisplayHeightPx = heroHeightPx * HERO_BACKGROUND_SCALE
        val pagePlans = remember(items, pendingItemKeys, backdropDisplayHeightPx) {
            items.map { heroPagePlan(it, pendingItemKeys, backdropDisplayHeightPx) }
        }
        // Size of the backdrop box; the displayed and the preloaded requests both use it, so a
        // preloaded image is a memory-cache hit.
        val backdropWidthPx = heroWidthPx.toInt().coerceAtLeast(1)
        val backdropHeightPx = heroHeightPx.toInt().coerceAtLeast(1)
        HeroPreloadEffect(
            plans = pagePlans,
            settledPage = autoScrollPage,
            widthPx = backdropWidthPx,
            heightPx = backdropHeightPx,
            memory = revealMemory,
        )
        val currentPlans by rememberUpdatedState(pagePlans)
        ScreenActivityEffect(autoScrollPage, items.size) { active ->
            if (!active || items.size <= 1) return@ScreenActivityEffect
            while (true) {
                delay(HERO_AUTO_SCROLL_INTERVAL_MS)
                while (pagerState.isScrollInProgress) {
                    delay(100L)
                }
                val startPage = pagerState.currentPage
                fun preloaded(offset: Int): Boolean {
                    val plans = currentPlans
                    return plans[(startPage + offset) % plans.size].isPreloaded(revealMemory::isPreloaded)
                }
                // Never auto-advance onto a half-loaded page: wait (bounded) for the next page's
                // details and images; if it is not ready, take the first following page that is,
                // else stay and try again after the next interval.
                val nextReady = withTimeoutOrNull(HERO_AUTO_ADVANCE_WAIT_MS) {
                    snapshotFlow { preloaded(1) }.first { it }
                } != null
                val offset = if (nextReady) 1 else heroAutoAdvanceOffset(currentPlans.size, ::preloaded)
                // Skip this round if none is ready or the user moved the hero meanwhile.
                if (offset == null || pagerState.isScrollInProgress || pagerState.currentPage != startPage) {
                    continue
                }
                pagerState.animateScrollToPage(startPage + offset)
                break
            }
        }
        val scrollOffsetPx by remember(listState, heroHeightPx) {
            derivedStateOf {
                when {
                    listState == null -> 0f
                    listState.firstVisibleItemIndex > 0 -> heroHeightPx
                    else -> listState.firstVisibleItemScrollOffset.toFloat()
                }
            }
        }
        val currentPage = pagerState.currentPage
        val visiblePages = listOf(
            currentPage,
            (currentPage - 1).coerceAtLeast(0),
            (currentPage + 1).coerceAtMost(pagerState.pageCount - 1),
        ).distinct()
            .mapNotNull { index ->
                val pageOffset = heroPageOffset(pagerState, index)
                val visibility = (1f - abs(pageOffset)).coerceIn(0f, 1f)
                if (visibility <= 0f) {
                    null
                } else {
                    HeroPageLayer(
                        itemIndex = index % items.size,
                        visibility = visibility,
                        offset = pageOffset,
                    )
                }
            }
            .sortedBy(HeroPageLayer::visibility)
        val currentItem = visiblePages
            .lastOrNull()
            ?.itemIndex
            ?.let(items::get)
            ?: items[currentPage % items.size]

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heroStretchHeight(layout.heroHeight, stretchPx),
        ) {
            HorizontalPager(
                state = pagerState,
                userScrollEnabled = false,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = 0.01f },
            ) {
                Box(modifier = Modifier.fillMaxSize())
            }

            Box(
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(layout.heroHeight)
                        .heroStretchZoom(stretchPx),
                ) {
                    visiblePages.forEach { layer ->
                        key(layer.itemIndex) {
                            val plan = pagePlans[layer.itemIndex]
                            val reveal = revealMemory.reveal(plan.key)
                            HeroPageRevealEffect(plan, reveal)
                            HeroBackdropLayer(
                                item = items[layer.itemIndex],
                                plan = plan,
                                reveal = reveal,
                                widthPx = backdropWidthPx,
                                heightPx = backdropHeightPx,
                                fallbackAlignment = if (layout.isTablet) Alignment.TopCenter else Alignment.Center,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        val offset = scrollOffsetPx
                                        val scrollScale = heroBackgroundScrollScale(offset)
                                        alpha = layer.visibility
                                        translationX = -layer.offset * heroWidthPx * HERO_BACKGROUND_PARALLAX
                                        translationY = heroBackgroundScrollTranslationY(offset)
                                        scaleX = HERO_BACKGROUND_SCALE * scrollScale
                                        scaleY = HERO_BACKGROUND_SCALE * scrollScale
                                    },
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    MaterialTheme.colorScheme.background.copy(alpha = 0.02f),
                                    MaterialTheme.colorScheme.background.copy(alpha = 0.12f),
                                    MaterialTheme.colorScheme.background.copy(alpha = 0.34f),
                                    MaterialTheme.colorScheme.background.copy(alpha = 0.78f),
                                ),
                            ),
                        ),
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(layout.bottomFadeHeight)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    MaterialTheme.colorScheme.background.copy(alpha = 0f),
                                    MaterialTheme.colorScheme.background,
                                ),
                            ),
                        ),
                )

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(
                            if (layout.isTablet) {
                                PaddingValues(horizontal = layout.contentHorizontalPadding).withVerticalBar()
                            } else {
                                centeredVerticalBarPadding(layout.contentHorizontalPadding)
                            },
                        )
                        .padding(vertical = layout.contentVerticalPadding),
                    horizontalAlignment = if (layout.isTablet) Alignment.Start else Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(layout.contentWidthFraction)
                            .widthIn(max = layout.contentMaxWidth),
                        contentAlignment = Alignment.BottomStart,
                    ) {
                        visiblePages.forEach { layer ->
                            val item = items[layer.itemIndex]
                            key(item.stableKey()) {
                                val plan = pagePlans[layer.itemIndex]
                                val reveal = revealMemory.reveal(plan.key)
                                Box(
                                    modifier = Modifier.graphicsLayer {
                                        alpha = layer.visibility * reveal.drawAlpha(plan)
                                        translationX = -layer.offset * heroWidthPx * HERO_CONTENT_PARALLAX
                                    },
                                ) {
                                    HeroContentBlock(
                                        item = item,
                                        plan = plan,
                                        reveal = reveal,
                                        layout = layout,
                                        showImdbRating = showImdbRating,
                                        showMdbListRatings = showMdbListRatings,
                                        onItemClick = onItemClick,
                                    )
                                }
                            }
                        }
                    }

                    if (!layout.isTablet) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Surface(
                            modifier = Modifier
                                .clickable(enabled = onItemClick != null) {
                                    onItemClick?.invoke(currentItem)
                                },
                            color = MaterialTheme.colorScheme.onBackground,
                            contentColor = MaterialTheme.colorScheme.background,
                            shape = RoundedCornerShape(40.dp),
                        ) {
                            Text(
                                text = stringResource(Res.string.home_view_details),
                                modifier = Modifier.padding(horizontal = 28.dp, vertical = 12.dp),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    if (items.size > 1) {
                        Spacer(modifier = Modifier.height(if (layout.isTablet) 14.dp else 12.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            items.forEachIndexed { index, _ ->
                                val activeFraction = visiblePages
                                    .firstOrNull { it.itemIndex == index }
                                    ?.visibility ?: 0f
                                Box(
                                    modifier = Modifier
                                        .clickable {
                                            coroutineScope.launch {
                                                pagerState.animateScrollToPage(
                                                    heroPageForItem(pagerState.currentPage, index, items.size),
                                                )
                                            }
                                        }
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.onBackground)
                                        .graphicsLayer {
                                            alpha = 0.35f + (0.57f * activeFraction)
                                        }
                                        .width(8.dp + (24.dp * activeFraction))
                                        .height(8.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class HeroPageLayer(
    val itemIndex: Int,
    val visibility: Float,
    val offset: Float,
)

private fun heroPageOffset(
    pagerState: PagerState,
    page: Int,
): Float = (pagerState.currentPage - page) + pagerState.currentPageOffsetFraction

internal fun heroPageForItem(currentPage: Int, itemIndex: Int, itemCount: Int): Int {
    val page = currentPage.toLong() - currentPage % itemCount + itemIndex
    return listOf(page - itemCount, page, page + itemCount)
        .filter { it in 0L until Int.MAX_VALUE.toLong() }
        .minBy { abs(it - currentPage) }
        .toInt()
}

@Composable
fun HomeHeroReservedSpace(
    modifier: Modifier = Modifier,
    viewportHeight: Dp? = null,
    mobileBelowSectionHeightHint: Dp? = null,
) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp)),
    ) {
        val layout = homeHeroLayout(
            maxWidthDp = maxWidth.value,
            viewportHeightDp = viewportHeight?.value,
            mobileBelowSectionHeightHintDp = mobileBelowSectionHeightHint?.value,
        )

        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(layout.heroHeight),
        )
    }
}

/**
 * Reveal state of one hero title, shared by its backdrop and its title block so both appear in
 * one fade. [settledImageKey] / [settledLogoKey] say which image set / logo has settled (loaded
 * and framed, or failed over to a fallback); they are cleared when the page leaves the screen so
 * a re-entering page is hidden until its (cached) images are drawn again.
 */
/**
 * Reveal and preload memory of the Home hero. The Home screen keeps it outside the list item, so
 * scrolling the hero out of view and back does not fade its pages in again. Bounded (LRU).
 */
@Stable
class HomeHeroRevealMemory internal constructor() {
    private val reveals = LinkedHashMap<String, HeroPageReveal>()
    private val preloadedUrls = mutableStateMapOf<String, Boolean>()
    private val preloadedOrder = ArrayDeque<String>()

    /** The reveal state of the title with stable key [key]. */
    internal fun reveal(key: String): HeroPageReveal {
        val reveal = reveals.remove(key) ?: HeroPageReveal()
        reveals[key] = reveal
        while (reveals.size > HERO_MAX_REMEMBERED_PAGES) reveals.remove(reveals.keys.first())
        return reveal
    }

    /** Whether the preload of [url] finished (successfully or not). Snapshot-observable. */
    internal fun isPreloaded(url: String): Boolean = preloadedUrls[url] == true

    internal fun markPreloaded(url: String) {
        if (preloadedUrls.put(url, true) != null) return
        preloadedOrder.addLast(url)
        while (preloadedOrder.size > HERO_MAX_PRELOADED_URLS) preloadedUrls.remove(preloadedOrder.removeFirst())
    }
}

@Composable
fun rememberHomeHeroRevealMemory(): HomeHeroRevealMemory = remember { HomeHeroRevealMemory() }

/** The request the hero draws a backdrop with; the preload uses the same one (cache hit). */
private fun heroBackdropRequest(context: PlatformContext, url: String, widthPx: Int, heightPx: Int): ImageRequest =
    ImageRequest.Builder(context)
        .data(url)
        .size(widthPx, heightPx)
        .scale(Scale.FILL)
        .build()

/** The request the hero draws a title logo with; the preload uses the same one (cache hit). */
private fun heroLogoRequest(context: PlatformContext, url: String): ImageRequest =
    ImageRequest.Builder(context)
        .data(url)
        .size(HERO_LOGO_MAX_PX)
        .build()

@Stable
internal class HeroPageReveal {
    var settledImageKey by mutableStateOf<String?>(null)
    var settledLogoKey by mutableStateOf<String?>(null)
    val alpha = Animatable(0f)
    var revealedOnce = false

    fun isReady(plan: HeroPagePlan): Boolean = plan.isReady(settledImageKey, settledLogoKey)

    /** Alpha for the page's image and title; 0 whenever the page is not ready. */
    fun drawAlpha(plan: HeroPagePlan): Float = if (isReady(plan)) alpha.value else 0f
}

/** Fades the page in the first time it is ready; later returns snap (no second fade). */
@Composable
private fun HeroPageRevealEffect(plan: HeroPagePlan, reveal: HeroPageReveal) {
    val ready = reveal.isReady(plan)
    LaunchedEffect(reveal, ready) {
        if (!ready) return@LaunchedEffect
        if (reveal.revealedOnce) {
            reveal.alpha.snapTo(1f)
        } else {
            reveal.alpha.animateTo(1f, tween(HERO_BACKDROP_FADE_MS))
            reveal.revealedOnce = true
        }
    }
}

/**
 * Preloads, for the settled page and its two direct neighbours (current ±1) whose details are
 * known, the final hero image with the exact request the hero draws it with, plus its focus
 * framing, and the title logo with the title block's request, so a page that slides in is ready
 * at once. Finished URLs (success or failure) are recorded in [memory]; auto-advance waits for them.
 */
@Composable
private fun HeroPreloadEffect(
    plans: List<HeroPagePlan>,
    settledPage: Int,
    widthPx: Int,
    heightPx: Int,
    memory: HomeHeroRevealMemory,
) {
    if (plans.isEmpty() || widthPx <= 0 || heightPx <= 0) return
    val context = LocalPlatformContext.current
    val targets = listOf(settledPage, settledPage + 1, settledPage - 1)
        .filter { it >= 0 }
        .map { plans[it % plans.size] }
        .distinctBy { it.key }
        .flatMap { plan ->
            listOfNotNull(
                plan.preloadImageUrl?.let { it to false },
                plan.logoUrl?.let { it to true },
            )
        }
        .distinctBy { it.first }
    targets.forEach { (url, isLogo) ->
        key(url) {
            LaunchedEffect(url, widthPx, heightPx) {
                if (memory.isPreloaded(url)) return@LaunchedEffect
                val request = if (isLogo) {
                    heroLogoRequest(context, url)
                } else {
                    heroBackdropRequest(context, url, widthPx, heightPx)
                }
                val result = SingletonImageLoader.get(context).execute(request)
                if (!isLogo && result is SuccessResult) preloadBackdropFocus(url, result.image)
                memory.markPreloaded(url)
            }
        }
    }
}

/**
 * One hero page's backdrop. Until the page is ready (details known, final image decoded and
 * framed, logo settled) only the skeleton is drawn; then the final image fades in once, together
 * with the title block. If an image fails, the next candidate (w780 poster, then catalog poster)
 * is tried; if all fail the page is revealed without an image.
 */
@Composable
private fun HeroBackdropLayer(
    item: MetaPreview,
    plan: HeroPagePlan,
    reveal: HeroPageReveal,
    widthPx: Int,
    heightPx: Int,
    fallbackAlignment: Alignment,
    modifier: Modifier = Modifier,
) {
    val ready = reveal.isReady(plan)
    // The skeleton stays under the image until it is fully opaque, then stops animating.
    val showSkeleton = !ready || reveal.alpha.value < 1f

    Box(modifier = modifier) {
        if (showSkeleton) {
            Box(modifier = Modifier.fillMaxSize().skeleton(RectangleShape))
        }
        if (plan.resolved) {
            val imageKey = plan.imageKey
            var candidateIndex by remember(imageKey) { mutableStateOf(0) }
            val url = plan.imageCandidates.getOrNull(candidateIndex)
            if (url == null) {
                // No image, or every candidate failed: reveal the page on the skeleton-free
                // background with its title.
                LaunchedEffect(reveal, imageKey) { reveal.settledImageKey = imageKey }
            } else {
                // Keyed by the image set too: a new set with the same first URL must settle anew.
                key(imageKey, url) {
                    HeroBackdropImage(
                        url = url,
                        widthPx = widthPx,
                        heightPx = heightPx,
                        contentDescription = item.name,
                        alpha = { reveal.drawAlpha(plan) },
                        fallbackAlignment = fallbackAlignment,
                        onSettled = { reveal.settledImageKey = imageKey },
                        onFailed = { candidateIndex++ },
                    )
                }
            }
            DisposableEffect(reveal, imageKey) {
                onDispose {
                    if (reveal.settledImageKey == imageKey) reveal.settledImageKey = null
                }
            }
        }
    }
}

@Composable
private fun HeroBackdropImage(
    url: String,
    widthPx: Int,
    heightPx: Int,
    contentDescription: String,
    alpha: () -> Float,
    fallbackAlignment: Alignment,
    onSettled: () -> Unit,
    onFailed: () -> Unit,
) {
    val backdropFocus = rememberBackdropFocusState(url)
    var loaded by remember { mutableStateOf(false) }
    val currentOnSettled by rememberUpdatedState(onSettled)
    // Settled once the image is decoded and framed (focus analysis done).
    val ready = loaded && backdropFocus.isResolved

    LaunchedEffect(ready) {
        if (ready) currentOnSettled()
    }

    val context = LocalPlatformContext.current
    val request = remember(url, widthPx, heightPx) { heroBackdropRequest(context, url, widthPx, heightPx) }

    AsyncImage(
        model = request,
        contentDescription = contentDescription,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { this.alpha = alpha() },
        alignment = backdropFocus.focusedAlignment(fallbackAlignment),
        contentScale = ContentScale.Crop,
        onSuccess = { state ->
            loaded = true
            backdropFocus.onImageLoaded(state.result.image)
        },
        onError = {
            backdropFocus.onImageFailed()
            onFailed()
        },
    )
}

/**
 * The title (logo, or text when there is no logo or it fails) and meta rows of one page. It is
 * drawn only through the page's reveal alpha, so the text never shows before the logo; while
 * details load it holds a logo-sized space so the layout hardly moves when it appears.
 */
@Composable
private fun HeroContentBlock(
    item: MetaPreview,
    plan: HeroPagePlan,
    reveal: HeroPageReveal,
    layout: HomeHeroLayout,
    showImdbRating: Boolean,
    showMdbListRatings: Boolean,
    onItemClick: ((MetaPreview) -> Unit)?,
) {
    val logoUrl = plan.logoUrl
    // The painter loads as soon as it is remembered, even while not drawn.
    val context = LocalPlatformContext.current
    val logoPainter = rememberAsyncImagePainter(
        model = remember(logoUrl) { logoUrl?.let { heroLogoRequest(context, it) } },
    )
    val logoState by logoPainter.state.collectAsState()
    // Only a result for the current logo request counts (not e.g. the Error of the earlier null
    // model before details arrived).
    val logoLoad = when (val state = logoState) {
        is AsyncImagePainter.State.Success -> heroLogoLoad(logoUrl, state.result.request.data, isSuccess = true, isError = false)
        is AsyncImagePainter.State.Error -> heroLogoLoad(logoUrl, state.result.request.data, isSuccess = false, isError = true)
        else -> heroLogoLoad(logoUrl, resultData = null, isSuccess = false, isError = false)
    }
    val logoLoaded = logoLoad == HeroLogoLoad.Loaded
    val logoSettled = plan.resolved && logoLoad != HeroLogoLoad.Loading
    val logoKey = plan.logoKey

    LaunchedEffect(reveal, logoKey, logoSettled) {
        if (logoSettled) reveal.settledLogoKey = logoKey
    }
    DisposableEffect(reveal, logoKey) {
        onDispose {
            if (reveal.settledLogoKey == logoKey) reveal.settledLogoKey = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(),
        horizontalAlignment = if (layout.isTablet) Alignment.Start else Alignment.CenterHorizontally,
    ) {
        // The logo-sized space is held until the logo has loaded or failed, so the block never
        // lays out the text title first and then jumps to the logo.
        if (!logoSettled || logoLoaded) {
            val logoModifier = Modifier
                .fillMaxWidth(layout.logoWidthFraction)
                .aspectRatio(2.6f)
            if (logoLoaded) {
                Image(
                    painter = logoPainter,
                    contentDescription = item.name,
                    modifier = logoModifier
                        .clickable(enabled = onItemClick != null) {
                            onItemClick?.invoke(item)
                        },
                    alignment = if (layout.isTablet) Alignment.CenterStart else Alignment.Center,
                    contentScale = ContentScale.Fit,
                )
            } else {
                // Details or logo still loading: keep the logo's space, show nothing.
                Spacer(modifier = logoModifier)
            }
        } else {
            Text(
                text = item.name,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = onItemClick != null) {
                        onItemClick?.invoke(item)
                    },
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Black,
                textAlign = if (layout.isTablet) TextAlign.Start else TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
        HomeHeroMetaRows(
            item = item,
            isTablet = layout.isTablet,
            showImdbRating = showImdbRating,
            showMdbListRatings = showMdbListRatings,
        )
    }
}

internal fun homeHeroLayout(
    maxWidthDp: Float,
    viewportHeightDp: Float? = null,
    mobileBelowSectionHeightHintDp: Float? = null,
): HomeHeroLayout =
    when {
        maxWidthDp >= 1200f -> HomeHeroLayout(
            isTablet = true,
            heroHeight = (maxWidthDp * 0.42f).dp.coerceIn(360.dp, 440.dp),
            contentMaxWidth = 640.dp,
            contentWidthFraction = 0.56f,
            contentHorizontalPadding = 56.dp,
            contentVerticalPadding = 22.dp,
            bottomFadeHeight = 190.dp,
            logoWidthFraction = 0.58f,
        )
        maxWidthDp >= 840f -> HomeHeroLayout(
            isTablet = true,
            heroHeight = (maxWidthDp * 0.46f).dp.coerceIn(340.dp, 420.dp),
            contentMaxWidth = 560.dp,
            contentWidthFraction = 0.62f,
            contentHorizontalPadding = 40.dp,
            contentVerticalPadding = 20.dp,
            bottomFadeHeight = 180.dp,
            logoWidthFraction = 0.56f,
        )
        maxWidthDp >= 600f -> HomeHeroLayout(
            isTablet = true,
            heroHeight = (maxWidthDp * 0.58f).dp.coerceIn(320.dp, 380.dp),
            contentMaxWidth = 520.dp,
            contentWidthFraction = 0.72f,
            contentHorizontalPadding = 32.dp,
            contentVerticalPadding = 18.dp,
            bottomFadeHeight = 170.dp,
            logoWidthFraction = 0.54f,
        )
        else -> HomeHeroLayout(
            isTablet = false,
            heroHeight = mobileHeroHeight(
                maxWidthDp = maxWidthDp,
                viewportHeightDp = viewportHeightDp,
                mobileBelowSectionHeightHintDp = mobileBelowSectionHeightHintDp,
            ),
            contentMaxWidth = 480.dp,
            contentWidthFraction = 1f,
            contentHorizontalPadding = 24.dp,
            contentVerticalPadding = 16.dp,
            bottomFadeHeight = 220.dp,
            logoWidthFraction = 0.62f,
        )
    }

private fun mobileHeroHeight(
    maxWidthDp: Float,
    viewportHeightDp: Float?,
    mobileBelowSectionHeightHintDp: Float?,
): Dp {
    val viewportDrivenHeight = viewportHeightDp?.let { (it * MOBILE_HERO_VIEWPORT_RATIO).dp }
    val widthFallbackHeight = (maxWidthDp * 1.16f).dp
    val baseHeight = if (mobileBelowSectionHeightHintDp == null) {
        viewportDrivenHeight?.coerceAtMost(widthFallbackHeight) ?: widthFallbackHeight
    } else {
        viewportDrivenHeight ?: widthFallbackHeight
    }

    val maxAllowedFromViewportDp = if (viewportHeightDp != null && mobileBelowSectionHeightHintDp != null) {
        viewportHeightDp - mobileBelowSectionHeightHintDp
    } else {
        null
    }
    val cappedHeight = if (maxAllowedFromViewportDp != null) {
        val maxAllowedFromViewport = maxAllowedFromViewportDp.dp
        baseHeight.coerceAtMost(maxAllowedFromViewport)
    } else {
        baseHeight
    }
    val minHeight = if (maxAllowedFromViewportDp != null) {
        minOf(MOBILE_HERO_MIN_HEIGHT_DP, maxAllowedFromViewportDp.coerceAtLeast(0f)).dp
    } else {
        MOBILE_HERO_MIN_HEIGHT_DP.dp
    }

    return cappedHeight.coerceIn(minHeight, MOBILE_HERO_MAX_HEIGHT_DP.dp)
}

private fun heroBackgroundScrollScale(scrollOffsetPx: Float): Float {
    val scaleIncrease = if (scrollOffsetPx < 0f) {
        abs(scrollOffsetPx) * HERO_SCROLL_UP_SCALE_MULTIPLIER
    } else {
        scrollOffsetPx * HERO_SCROLL_DOWN_SCALE_MULTIPLIER
    }
    return (1f + scaleIncrease).coerceAtMost(HERO_SCROLL_MAX_SCALE)
}

private fun heroBackgroundScrollTranslationY(scrollOffsetPx: Float): Float {
    return scrollOffsetPx * HERO_SCROLL_PARALLAX
}

private fun Modifier.homeHeroPagerGesture(
    pagerState: PagerState,
    itemCount: Int,
    coroutineScope: CoroutineScope,
): Modifier {
    if (itemCount <= 1) return this

    return pointerInput(pagerState, itemCount) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            val widthPx = size.width.toFloat().takeIf { it > 0f } ?: return@awaitEachGesture
            val velocityTracker = VelocityTracker().apply {
                addPosition(down.uptimeMillis, down.position)
            }
            val startPage = pagerState.currentPage
            var totalDx = 0f
            var totalDy = 0f
            var dragging = false

            while (true) {
                val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                velocityTracker.addPosition(change.uptimeMillis, change.position)

                if (!change.pressed) {
                    if (dragging) {
                        val targetPage = resolveHeroTargetPage(
                            startPage = startPage,
                            pageCount = pagerState.pageCount,
                            totalDx = totalDx,
                            velocityX = velocityTracker.calculateVelocity().x,
                            widthPx = widthPx,
                        )
                        coroutineScope.launch {
                            pagerState.animateScrollToPage(targetPage)
                        }
                    }
                    break
                }

                val delta = change.position - change.previousPosition
                totalDx += delta.x
                totalDy += delta.y

                if (!dragging) {
                    val horizontalDrag =
                        abs(totalDx) > viewConfiguration.touchSlop && abs(totalDx) > abs(totalDy)
                    val verticalDrag =
                        abs(totalDy) > viewConfiguration.touchSlop && abs(totalDy) > abs(totalDx)

                    when {
                        verticalDrag -> break
                        horizontalDrag -> dragging = true
                        else -> continue
                    }
                }

                pagerState.dispatchRawDelta(-delta.x)
                change.consume()
            }
        }
    }
}

private fun resolveHeroTargetPage(
    startPage: Int,
    pageCount: Int,
    totalDx: Float,
    velocityX: Float,
    widthPx: Float,
): Int {
    val thresholdPassed = abs(totalDx) > widthPx * HERO_SWIPE_THRESHOLD_FRACTION ||
        abs(velocityX) > HERO_SWIPE_VELOCITY_THRESHOLD
    if (!thresholdPassed) return startPage

    val currentPage = startPage.coerceIn(0, pageCount - 1)
    return when {
        totalDx > 0f -> (currentPage - 1).coerceAtLeast(0)
        totalDx < 0f -> (currentPage + 1).coerceAtMost(pageCount - 1)
        else -> currentPage
    }
}
