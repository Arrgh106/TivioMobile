package com.nuvio.app.features.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TivioMetaResponseTest {
    @Test
    fun `404 means Tivio has no list`() {
        assertEquals(TivioMetaResponse.NoList, classifyTivioMetaResponse(status = 404, body = "Not found"))
    }

    @Test
    fun `other errors are failures, not a missing list`() {
        assertEquals(TivioMetaResponse.Failed("HTTP 500"), classifyTivioMetaResponse(status = 500, body = ""))
        assertEquals(TivioMetaResponse.Failed("HTTP 401"), classifyTivioMetaResponse(status = 401, body = ""))
        assertEquals(TivioMetaResponse.Failed("empty response"), classifyTivioMetaResponse(status = 200, body = " "))
        assertEquals(
            TivioMetaResponse.Failed("response too large"),
            classifyTivioMetaResponse(status = 200, body = "{\"meta\":{\n...[truncated]"),
        )
    }

    @Test
    fun `503 with Retry-After is unavailable and carries the wait`() {
        assertEquals(
            TivioMetaResponse.Unavailable(retryAfterSeconds = 5L),
            classifyTivioMetaResponse(status = 503, body = "", headers = mapOf("Retry-After" to "5")),
        )
        assertEquals(
            TivioMetaResponse.Unavailable(retryAfterSeconds = 7L),
            classifyTivioMetaResponse(status = 503, body = "busy", headers = mapOf("retry-after" to " 7 ")),
        )
        // Present but unparsable: still Tivio's 503, waited with the default.
        val unparsable = classifyTivioMetaResponse(status = 503, body = "", headers = mapOf("Retry-After" to "soon"))
        assertEquals(TivioMetaResponse.Unavailable(retryAfterSeconds = null), unparsable)
        assertEquals(
            TIVIO_META_UNAVAILABLE_DEFAULT_WAIT_SECONDS * 1_000L,
            tivioMetaUnavailableWaitMillis((unparsable as TivioMetaResponse.Unavailable).retryAfterSeconds),
        )
    }

    @Test
    fun `503 without Retry-After is an outage, not the own 503 of Tivio`() {
        assertEquals(TivioMetaResponse.Failed("HTTP 503"), classifyTivioMetaResponse(status = 503, body = "busy"))
        assertEquals(
            TivioMetaResponse.Failed("HTTP 503"),
            classifyTivioMetaResponse(status = 503, body = "", headers = mapOf("Retry-After" to " ", "Server" to "nginx")),
        )
        assertTrue(isTivioServiceFailureStatus(503), "a proxy 503 keeps the backoff")
    }

    @Test
    fun `a null meta with HTTP 200 means Tivio has no list`() {
        assertEquals(TivioMetaResponse.NoList, classifyTivioMetaResponse(status = 200, body = "{\"meta\":null}"))
        assertEquals(
            TivioMetaResponse.NoList,
            classifyTivioMetaResponse(status = 200, body = " { \"meta\" : null, \"cacheMaxAge\": 60 } "),
        )
    }

    @Test
    fun `an unparseable body is still a payload that fails later, not a missing list`() {
        val body = "{\"meta\":null"

        assertEquals(TivioMetaResponse.Payload(body), classifyTivioMetaResponse(status = 200, body = body))
        assertEquals(
            TivioMetaResponse.Payload("{\"other\":null}"),
            classifyTivioMetaResponse(status = 200, body = "{\"other\":null}"),
        )
    }

    @Test
    fun `a successful answer carries its body`() {
        val body = "{\"meta\":{\"id\":\"tt0118480\",\"type\":\"series\",\"name\":\"Stargate\"}}"

        assertEquals(TivioMetaResponse.Payload(body), classifyTivioMetaResponse(status = 200, body = body))
    }

    @Test
    fun `429 is rate limited, neither an outage nor a missing list`() {
        assertEquals(TivioMetaResponse.RateLimited, classifyTivioMetaResponse(status = 429, body = ""))
        assertFalse(isTivioServiceFailureStatus(429), "429 must not start the Tivio failure backoff")
        assertTrue(isTivioServiceFailureStatus(500))
        assertTrue(isTivioServiceFailureStatus(503), "a 503 without Retry-After (proxy) is an outage")
        assertFalse(
            isTivioServiceFailureStatus(503, hasRetryAfter = true),
            "Tivio's own 503 with Retry-After must not start the backoff (it would skip the retry)",
        )
        assertTrue(isTivioServiceFailureStatus(502, hasRetryAfter = true))
        assertFalse(isTivioServiceFailureStatus(404))
    }

    @Test
    fun `a failed load may be marked rate limited and is never cached`() {
        val cache = TivioSeriesListCache()
        cache.put("tt0118480", TivioListLoad.Failed("rate limited", rateLimited = true))
        assertNull(cache.get("tt0118480"))
        assertFalse(TivioListLoad.Failed("HTTP 503").rateLimited)
    }
}
