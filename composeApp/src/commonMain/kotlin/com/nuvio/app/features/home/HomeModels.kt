package com.nuvio.app.features.home

import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.details.MetaExternalRating

data class MetaPreview(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val banner: String? = null,
    val logo: String? = null,
    val posterShape: PosterShape = PosterShape.Poster,
    val description: String? = null,
    val releaseInfo: String? = null,
    val rawReleaseDate: String? = null,
    val popularity: Double? = null,
    val voteCount: Int? = null,
    /** Only real IMDb ratings (add-on catalogs). A TMDB vote goes to [tmdbRating]. */
    val imdbRating: String? = null,
    /** TMDB's vote average (0-10, e.g. TMDB recommendations/collections). Label it TMDB, never IMDb. */
    val tmdbRating: Double? = null,
    val genres: List<String> = emptyList(),
    val rawPosterUrl: String? = null,
    val landscapePoster: String? = null,
    val rawLandscapePosterUrl: String? = null,
    val runtime: String? = null,
    val status: String? = null,
    val ageRating: String? = null,
    val language: String? = null,
    val externalRatings: List<MetaExternalRating> = emptyList(),
)

fun MetaPreview.stableKey(): String = "$type:$id"

enum class PosterShape {
    Poster,
    Square,
    Landscape,
}

data class HomeCatalogSection(
    val key: String,
    val title: String,
    val subtitle: String,
    val addonName: String,
    val target: CatalogTarget,
    val items: List<MetaPreview>,
    val availableItemCount: Int = items.size,
    val hasMore: Boolean = false,
)

fun HomeCatalogSection.canOpenCatalog(previewLimit: Int): Boolean =
    availableItemCount > previewLimit || hasMore

data class HomeUiState(
    val isLoading: Boolean = false,
    val heroItems: List<MetaPreview> = emptyList(),
    val sections: List<HomeCatalogSection> = emptyList(),
    val errorMessage: String? = null,
    /**
     * True when rows still answered 429 after every scheduled retry. With no rows to show, Home
     * then offers a calm "Tivio is busy" state with a retry instead of "no rows".
     */
    val isRateLimited: Boolean = false,
)

/** What Home shows when it has no rows at all (and is not loading). */
internal enum class HomeEmptyReason {
    LoadFailed,
    RateLimited,
    NoRows,
}

/** A real failure wins over rate limiting; rate limiting wins over a plain "no rows". */
internal fun homeEmptyReason(
    errorMessage: String?,
    isRateLimited: Boolean,
): HomeEmptyReason = when {
    !errorMessage.isNullOrBlank() -> HomeEmptyReason.LoadFailed
    isRateLimited -> HomeEmptyReason.RateLimited
    else -> HomeEmptyReason.NoRows
}

/** What a finished Home load does about rows that ended with a final 429. */
internal data class HomeRateLimitOutcome(
    /** Another non-forced refresh is scheduled: Home stays in its loading state meanwhile. */
    val retryScheduled: Boolean,
    /** Every retry is used up: Home shows the calm "busy" state if it has no rows. */
    val exhausted: Boolean,
)

internal fun homeRateLimitOutcome(
    hasRateLimitedRows: Boolean,
    retriesSoFar: Int,
    maxRetries: Int,
): HomeRateLimitOutcome = when {
    !hasRateLimitedRows -> HomeRateLimitOutcome(retryScheduled = false, exhausted = false)
    retriesSoFar < maxRetries -> HomeRateLimitOutcome(retryScheduled = true, exhausted = false)
    else -> HomeRateLimitOutcome(retryScheduled = false, exhausted = true)
}

internal fun shouldShowInitialHomeLoading(
    hasRenderableHomeRows: Boolean,
    addonManifestsLoading: Boolean,
    homeCatalogLoading: Boolean,
): Boolean = !hasRenderableHomeRows && (addonManifestsLoading || homeCatalogLoading)

internal fun shouldShowHomeHeroSlot(
    heroEnabled: Boolean,
    hasHeroItems: Boolean,
    isResolvingHeroSources: Boolean,
    hasRenderableHomeRows: Boolean,
): Boolean = heroEnabled && (hasHeroItems || isResolvingHeroSources || hasRenderableHomeRows)

internal data class CatalogRequest(
    val addon: ManagedAddon,
    val catalogId: String,
    val catalogName: String,
    val type: String,
    val supportsPagination: Boolean,
)
