package com.nuvio.app.features.home

import kotlin.test.Test
import kotlin.test.assertEquals

class HomeRateLimitStateTest {
    @Test
    fun noRateLimitedRowsNeitherRetriesNorShowsBusy() {
        assertEquals(
            HomeRateLimitOutcome(retryScheduled = false, exhausted = false),
            homeRateLimitOutcome(hasRateLimitedRows = false, retriesSoFar = 3, maxRetries = 3),
        )
    }

    @Test
    fun rateLimitedRowsKeepLoadingWhileRetriesAreLeft() {
        for (retries in 0 until 3) {
            assertEquals(
                HomeRateLimitOutcome(retryScheduled = true, exhausted = false),
                homeRateLimitOutcome(hasRateLimitedRows = true, retriesSoFar = retries, maxRetries = 3),
            )
        }
    }

    @Test
    fun rateLimitedRowsAfterTheLastRetryAreExhausted() {
        assertEquals(
            HomeRateLimitOutcome(retryScheduled = false, exhausted = true),
            homeRateLimitOutcome(hasRateLimitedRows = true, retriesSoFar = 3, maxRetries = 3),
        )
    }

    @Test
    fun emptyHomeReasonPrefersRealFailureThenBusyThenNoRows() {
        assertEquals(HomeEmptyReason.LoadFailed, homeEmptyReason(errorMessage = "Timed out", isRateLimited = true))
        assertEquals(HomeEmptyReason.RateLimited, homeEmptyReason(errorMessage = null, isRateLimited = true))
        assertEquals(HomeEmptyReason.RateLimited, homeEmptyReason(errorMessage = " ", isRateLimited = true))
        assertEquals(HomeEmptyReason.NoRows, homeEmptyReason(errorMessage = null, isRateLimited = false))
    }
}
