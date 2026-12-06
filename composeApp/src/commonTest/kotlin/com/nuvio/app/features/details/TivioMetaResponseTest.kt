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
        assertEquals(TivioMetaResponse.Failed("HTTP 503"), classifyTivioMetaResponse(status = 503, body = "busy"))
        assertEquals(TivioMetaResponse.Failed("HTTP 401"), classifyTivioMetaResponse(status = 401, body = ""))
        assertEquals(TivioMetaResponse.Failed("empty response"), classifyTivioMetaResponse(status = 200, body = " "))
        assertEquals(
            TivioMetaResponse.Failed("response too large"),
            classifyTivioMetaResponse(status = 200, body = "{\"meta\":{\n...[truncated]"),
        )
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
        assertTrue(isTivioServiceFailureStatus(503))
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
