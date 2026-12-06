package com.nuvio.app.features.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SearchEmptyStateReasonTest {
    @Test
    fun emptyResultsFromEveryCatalogAreNoResultsNotAFailure() {
        // Both tivio-search catalogs (movie, series) answered `{"metas":[]}`.
        assertEquals(
            SearchEmptyStateReason.NoResults,
            searchEmptyStateReason(hasSections = false, hasPendingAddonManifests = false, failedCount = 0, rateLimitedCount = 0),
        )
    }

    @Test
    fun realFailuresOfEveryCatalogAreRequestFailed() {
        assertEquals(
            SearchEmptyStateReason.RequestFailed,
            searchEmptyStateReason(hasSections = false, hasPendingAddonManifests = false, failedCount = 2, rateLimitedCount = 0),
        )
    }

    @Test
    fun oneRealFailureIsNotHiddenBehindAnEmptyAnswer() {
        // One catalog failed (network), the other answered `{"metas":[]}`: the failure is shown.
        assertEquals(
            SearchEmptyStateReason.RequestFailed,
            searchEmptyStateReason(hasSections = false, hasPendingAddonManifests = false, failedCount = 1, rateLimitedCount = 0),
        )
    }

    @Test
    fun rateLimitedOnlyIsTheCalmRateLimitedState() {
        assertEquals(
            SearchEmptyStateReason.RateLimited,
            searchEmptyStateReason(hasSections = false, hasPendingAddonManifests = false, failedCount = 0, rateLimitedCount = 2),
        )
        // One catalog still rate-limited, the other answered empty: still "busy", not "no results".
        assertEquals(
            SearchEmptyStateReason.RateLimited,
            searchEmptyStateReason(hasSections = false, hasPendingAddonManifests = false, failedCount = 0, rateLimitedCount = 1),
        )
    }

    @Test
    fun aRealFailureWinsOverRateLimiting() {
        assertEquals(
            SearchEmptyStateReason.RequestFailed,
            searchEmptyStateReason(hasSections = false, hasPendingAddonManifests = false, failedCount = 1, rateLimitedCount = 1),
        )
    }

    @Test
    fun sectionsOrPendingManifestsShowNoEmptyState() {
        assertNull(searchEmptyStateReason(hasSections = true, hasPendingAddonManifests = false, failedCount = 1, rateLimitedCount = 1))
        assertNull(searchEmptyStateReason(hasSections = false, hasPendingAddonManifests = true, failedCount = 2, rateLimitedCount = 0))
    }
}
