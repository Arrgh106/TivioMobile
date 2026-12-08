package com.nuvio.app.features.home

/**
 * What one Home hero page shows once its details are known. A page is revealed exactly once,
 * image and title together, when [resolved] and its image and logo have settled (loaded, or
 * failed so a fallback is used). Until then the page shows the skeleton: no catalog poster and
 * no text title first, so nothing visibly switches.
 *
 * [resolved]: the item's full details finished loading (successfully or not). While false the
 * final backdrop and logo are unknown, so [imageCandidates] is empty and [logoUrl] is null.
 * [imageCandidates]: the final image, then fallbacks tried in order if one fails to load
 * (backdrop at hero size, then the w780 poster, then the catalog poster as the rows load it).
 */
internal data class HeroPagePlan(
    val key: String,
    val resolved: Boolean,
    val imageCandidates: List<String>,
    val logoUrl: String?,
) {
    /** Identifies the image set; a page's image state only counts for the same set. */
    val imageKey: String get() = imageCandidates.joinToString("\n")

    /** Identifies the logo; empty when the page has no logo (title text is shown). */
    val logoKey: String get() = logoUrl.orEmpty()

    /** Whether the page can be revealed: its image ([settledImageKey]) and logo have settled. */
    fun isReady(settledImageKey: String?, settledLogoKey: String?): Boolean =
        resolved && settledImageKey == imageKey && settledLogoKey == logoKey

    /** Images worth preloading so the page is ready when it slides in: final image and logo. */
    val preloadImageUrl: String? get() = imageCandidates.firstOrNull()

    /**
     * Whether the page's preloads are done ([isSettled] is true for a URL whose preload finished,
     * successfully or not), so auto-advancing to it lands on a page that reveals at once.
     */
    fun isPreloaded(isSettled: (String) -> Boolean): Boolean =
        resolved &&
            (preloadImageUrl?.let(isSettled) ?: true) &&
            (logoUrl?.let(isSettled) ?: true)
}

/** The plan for [item]; [pendingKeys] are the stable keys whose details are still loading. */
internal fun heroPagePlan(
    item: MetaPreview,
    pendingKeys: Set<String>,
    displayHeightPx: Float,
): HeroPagePlan {
    val key = item.stableKey()
    val resolved = key !in pendingKeys
    return HeroPagePlan(
        key = key,
        resolved = resolved,
        imageCandidates = if (resolved) heroBackdropCandidates(item, displayHeightPx) else emptyList(),
        logoUrl = if (resolved) heroLogoUrl(item) else null,
    )
}

/** Load state of a page's title logo, as far as it concerns the current logo URL. */
internal enum class HeroLogoLoad { Loading, Loaded, Failed }

/**
 * The load state of [logoUrl] from an image painter's state: [resultData] is the `data` of the
 * request the painter's Success/Error result belongs to. A result for another request (e.g. the
 * Error of an earlier null model, before details gave the logo URL) does not count, so the text
 * title is never chosen from a stale result. No logo ([logoUrl] null) counts as Failed: the
 * text title is shown.
 */
internal fun heroLogoLoad(
    logoUrl: String?,
    resultData: Any?,
    isSuccess: Boolean,
    isError: Boolean,
): HeroLogoLoad = when {
    logoUrl == null -> HeroLogoLoad.Failed
    resultData != logoUrl -> HeroLogoLoad.Loading
    isSuccess -> HeroLogoLoad.Loaded
    isError -> HeroLogoLoad.Failed
    else -> HeroLogoLoad.Loading
}

/**
 * Which page to auto-advance to, as an offset from the current page: the first of the following
 * pages (1 until [itemCount]) whose preloads are done. Null when none is ready: the hero then
 * stays and tries again after the next interval, so it never slides onto a half-loaded page.
 */
internal fun heroAutoAdvanceOffset(itemCount: Int, isPreloaded: (offset: Int) -> Boolean): Int? =
    (1 until itemCount).firstOrNull(isPreloaded)
