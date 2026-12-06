package com.nuvio.app.features.addons

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AddonRateLimitTest {

    @AfterTest
    fun resetGate() {
        AddonRateLimit.gate = AddonRateLimitGate()
    }

    @Test
    fun `retry after parses delta seconds`() {
        assertEquals(7L, parseAddonRetryAfterSeconds("7", nowEpochMs = 0L))
        assertEquals(7L, parseAddonRetryAfterSeconds(" 7 ", nowEpochMs = 0L))
        assertEquals(0L, parseAddonRetryAfterSeconds("-3", nowEpochMs = 0L))
    }

    @Test
    fun `retry after parses an http date relative to now and rounds up`() {
        val dateEpochMs = 1_445_412_480_000L // Wed, 21 Oct 2015 07:28:00 GMT
        assertEquals(
            10L,
            parseAddonRetryAfterSeconds("Wed, 21 Oct 2015 07:28:00 GMT", nowEpochMs = dateEpochMs - 9_500L),
        )
        assertEquals(
            0L,
            parseAddonRetryAfterSeconds("Wed, 21 Oct 2015 07:28:00 GMT", nowEpochMs = dateEpochMs + 5_000L),
        )
    }

    @Test
    fun `retry after is null when missing or unparsable`() {
        assertNull(parseAddonRetryAfterSeconds(null, nowEpochMs = 0L))
        assertNull(parseAddonRetryAfterSeconds("  ", nowEpochMs = 0L))
        assertNull(parseAddonRetryAfterSeconds("soon", nowEpochMs = 0L))
    }

    @Test
    fun `retry after header lookup ignores case`() {
        assertEquals(4L, mapOf("retry-after" to "4").addonRetryAfterSeconds(nowEpochMs = 0L))
        assertEquals(4L, mapOf("Retry-After" to "4").addonRetryAfterSeconds(nowEpochMs = 0L))
        assertNull(mapOf("content-type" to "application/json").addonRetryAfterSeconds(nowEpochMs = 0L))
    }

    @Test
    fun `raw response maps to an exception only when not 2xx`() {
        val ok = RawHttpResponse(status = 200, statusText = "OK", url = "u", body = "{}", headers = emptyMap())
        val limited = ok.copy(status = 429, body = "", headers = mapOf("retry-after" to "3"))
        assertNull(ok.toAddonHttpExceptionOrNull())
        val error = limited.toAddonHttpExceptionOrNull()!!
        assertEquals(429, error.status)
        assertEquals(3L, error.retryAfterSeconds)
        assertTrue(error.isRateLimited)
    }

    @Test
    fun `wait uses default when missing and is capped`() {
        assertEquals(2_000L, addonRateLimitWaitMillis(null))
        assertEquals(5_000L, addonRateLimitWaitMillis(5L))
        assertEquals(30_000L, addonRateLimitWaitMillis(600L))
        assertEquals(500L, addonRateLimitWaitMillis(0L))
    }

    @Test
    fun `only 429 is retried and only within the attempt budget`() {
        val limited = AddonHttpException(status = 429, retryAfterSeconds = 1L)
        assertTrue(shouldRetryAddonRateLimit(limited, attempt = 1))
        assertTrue(shouldRetryAddonRateLimit(limited, attempt = ADDON_RATE_LIMIT_MAX_ATTEMPTS - 1))
        assertFalse(shouldRetryAddonRateLimit(limited, attempt = ADDON_RATE_LIMIT_MAX_ATTEMPTS))
        assertFalse(shouldRetryAddonRateLimit(AddonHttpException(404, null), attempt = 1))
        assertFalse(shouldRetryAddonRateLimit(AddonHttpException(503, 5L), attempt = 1))
        assertFalse(shouldRetryAddonRateLimit(IllegalStateException("x"), attempt = 1))
    }

    @Test
    fun `exception message never contains the url`() {
        val error = AddonHttpException(status = 429, retryAfterSeconds = 2L)
        assertEquals("HTTP 429", error.message)
    }

    @Test
    fun `catalog meta and subtitles urls are rate limited but streams and manifests are not`() {
        val base = "https://tivio.example/addon/secret-key"
        assertTrue(isAddonRateLimitedResourceUrl("$base/catalog/movie/tivio-row-movie-trending.json"))
        assertTrue(isAddonRateLimitedResourceUrl("$base/catalog/movie/tivio-search/search=matrix.json"))
        assertTrue(isAddonRateLimitedResourceUrl("$base/meta/series/tmdb%3A4629.json"))
        assertTrue(isAddonRateLimitedResourceUrl("$base/subtitles/movie/tt0133093/videoHash=1&videoSize=2.json"))
        assertFalse(isAddonRateLimitedResourceUrl("$base/stream/movie/tt0133093.json"))
        assertFalse(isAddonRateLimitedResourceUrl("$base/stream/series/tt1:tvdb:2.json"))
        assertFalse(isAddonRateLimitedResourceUrl("$base/manifest.json"))
        assertFalse(isAddonRateLimitedResourceUrl("https://other.example/meta"))
    }

    @Test
    fun `gate key is scheme and host only`() {
        assertEquals(
            "https://tivio.example",
            addonRateLimitKey("https://Tivio.example/addon/secret/meta/movie/tt1.json?x=1"),
        )
        assertEquals("http://host:8080", addonRateLimitKey("http://host:8080/a"))
    }

    @Test
    fun `429 waits retry after and then succeeds`() = runTest {
        val clock = FakeClock()
        AddonRateLimit.gate = AddonRateLimitGate(
            currentTimeMillis = clock::now,
            pause = { clock.advance(it) },
            slotSpacingMillis = 0L,
        )
        var calls = 0
        val result = withAddonRateLimitRetry("k") {
            calls++
            if (calls == 1) throw AddonHttpException(429, retryAfterSeconds = 3L)
            "ok"
        }
        assertEquals("ok", result)
        assertEquals(2, calls)
        assertEquals(3_000L, clock.now())
    }

    @Test
    fun `persistent 429 is rethrown after the attempt budget`() = runTest {
        val clock = FakeClock()
        AddonRateLimit.gate = AddonRateLimitGate(
            currentTimeMillis = clock::now,
            pause = { clock.advance(it) },
            slotSpacingMillis = 0L,
        )
        var calls = 0
        val error = assertFailsWith<AddonHttpException> {
            withAddonRateLimitRetry("k") {
                calls++
                throw AddonHttpException(429, retryAfterSeconds = null)
            }
        }
        assertEquals(429, error.status)
        assertEquals(ADDON_RATE_LIMIT_MAX_ATTEMPTS, calls)
    }

    @Test
    fun `other errors are not retried`() = runTest {
        var calls = 0
        assertFailsWith<AddonHttpException> {
            withAddonRateLimitRetry("k") {
                calls++
                throw AddonHttpException(404, retryAfterSeconds = null)
            }
        }
        assertEquals(1, calls)
    }

    @Test
    fun `an active cooldown makes other requests to the same host wait`() = runTest {
        val clock = FakeClock()
        val gate = AddonRateLimitGate(
            currentTimeMillis = clock::now,
            pause = { clock.advance(it) },
            slotSpacingMillis = 0L,
        )
        gate.record("host-a", 5_000L)
        gate.awaitPermission("host-b")
        assertEquals(0L, clock.now())
        gate.awaitPermission("host-a")
        assertEquals(5_000L, clock.now())
        assertEquals(0L, gate.cooldownRemainingMillis("host-a"))
    }

    @Test
    fun `parallel requests share the cooldown`() = runTest {
        val gate = AddonRateLimitGate(slotSpacingMillis = 0L, currentTimeMillis = { testScheduler.currentTime })
        AddonRateLimit.gate = gate
        var firstCalls = 0
        val first = async {
            withAddonRateLimitRetry("host") {
                firstCalls++
                if (firstCalls == 1) throw AddonHttpException(429, retryAfterSeconds = 4L)
                testScheduler.currentTime
            }
        }
        testScheduler.runCurrent()
        val second = async { withAddonRateLimitRetry("host") { testScheduler.currentTime } }
        assertTrue(second.await() >= 4_000L)
        assertTrue(first.await() >= 4_000L)
    }

    @Test
    fun `retries stop at the overall deadline even within the attempt budget`() = runTest {
        val clock = FakeClock()
        AddonRateLimit.gate = AddonRateLimitGate(
            currentTimeMillis = clock::now,
            pause = { clock.advance(it) },
            slotSpacingMillis = 0L,
        )
        var calls = 0
        val error = assertFailsWith<AddonHttpException> {
            withAddonRateLimitRetry("k") {
                calls++
                throw AddonHttpException(429, retryAfterSeconds = 30L)
            }
        }
        assertTrue(error.isRateLimited)
        // 0 s: first try, 30 s: second try; a third wait would end at 60 s > 50 s.
        assertEquals(2, calls)
        assertEquals(30_000L, clock.now())
    }

    @Test
    fun `a cooldown caused by others past the deadline fails with 429 without calling the add-on`() = runTest {
        val clock = FakeClock()
        val gate = AddonRateLimitGate(
            currentTimeMillis = clock::now,
            pause = { clock.advance(it) },
            slotSpacingMillis = 0L,
        )
        AddonRateLimit.gate = gate
        gate.record("k", 20_000L)
        var calls = 0
        val error = assertFailsWith<AddonHttpException> {
            AddonRateLimit.run("k", maxAttempts = 4, overallDeadlineMs = 10_000L) { calls++ }
        }
        assertEquals(429, error.status)
        assertEquals(0, calls)
        assertEquals(0L, clock.now())
    }

    @Test
    fun `a cooldown that keeps being extended by others ends at the deadline`() = runTest {
        val clock = FakeClock()
        lateinit var gate: AddonRateLimitGate
        gate = AddonRateLimitGate(
            currentTimeMillis = clock::now,
            pause = { ms ->
                clock.advance(ms)
                // Another request hits a 429 just as our wait ends.
                gate.record("k", 20_000L)
            },
            slotSpacingMillis = 0L,
        )
        AddonRateLimit.gate = gate
        gate.record("k", 20_000L)
        var calls = 0
        assertFailsWith<AddonHttpException> { withAddonRateLimitRetry("k") { calls++ } }
        assertEquals(0, calls)
        assertTrue(clock.now() <= ADDON_RATE_LIMIT_OVERALL_DEADLINE_MS)
    }

    @Test
    fun `waiters leave one by one after a cooldown`() = runTest {
        val gate = AddonRateLimitGate(
            currentTimeMillis = { testScheduler.currentTime },
            slotSpacingMillis = 250L,
        )
        gate.record("k", 1_000L)
        val departures = (1..4).map {
            async {
                gate.awaitPermission("k")
                testScheduler.currentTime
            }
        }.map { it.await() }.sorted()
        assertEquals(listOf(1_000L, 1_250L, 1_500L, 1_750L), departures)
        // A request after the queue has drained goes right away.
        gate.awaitPermission("k")
        assertEquals(1_750L, testScheduler.currentTime)
    }

    @Test
    fun `a request arriving while the queue drains goes behind it`() = runTest {
        val gate = AddonRateLimitGate(
            currentTimeMillis = { testScheduler.currentTime },
            slotSpacingMillis = 250L,
        )
        gate.record("k", 1_000L)
        val queued = (1..3).map { async { gate.awaitPermission("k"); testScheduler.currentTime } }
        testScheduler.advanceTimeBy(1_100L)
        testScheduler.runCurrent()
        // Cooldown is over at 1 000, but slots 1 250 and 1 500 are still taken.
        gate.awaitPermission("k")
        assertEquals(1_750L, testScheduler.currentTime)
        assertEquals(listOf(1_000L, 1_250L, 1_500L), queued.map { it.await() }.sorted())
    }

    private class FakeClock {
        private var nowMs = 0L
        fun now(): Long = nowMs
        fun advance(ms: Long) {
            nowMs += ms
        }
    }
}
