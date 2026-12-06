package com.nuvio.app.features.catalog

import com.nuvio.app.features.addons.AddonHttpException
import kotlin.test.Test
import kotlin.test.assertEquals

class CatalogFailureMessageTest {
    private val busy = "Tivio is busy right now"
    private val fallback = "Unable to load catalog items."

    @Test
    fun finalRateLimitShowsTheCalmTextNotHttp429() {
        val message = catalogFailureMessage(
            error = AddonHttpException(status = 429, retryAfterSeconds = 5),
            rateLimitedMessage = busy,
            fallbackMessage = fallback,
        )
        assertEquals(busy, message)
    }

    @Test
    fun wrappedRateLimitIsStillRecognised() {
        val wrapped = IllegalStateException("outer", AddonHttpException(status = 429, retryAfterSeconds = null))
        assertEquals(busy, catalogFailureMessage(wrapped, rateLimitedMessage = busy, fallbackMessage = fallback))
    }

    @Test
    fun otherFailuresKeepTheirMessageOrTheFallback() {
        assertEquals(
            "HTTP 500",
            catalogFailureMessage(AddonHttpException(status = 500, retryAfterSeconds = null), busy, fallback),
        )
        assertEquals(fallback, catalogFailureMessage(IllegalStateException(), busy, fallback))
        assertEquals(fallback, catalogFailureMessage(IllegalStateException(" "), busy, fallback))
    }
}
