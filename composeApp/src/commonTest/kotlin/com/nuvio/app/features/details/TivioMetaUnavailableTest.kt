package com.nuvio.app.features.details

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TivioMetaUnavailableTest {
    private val tivioMeta = MetaDetails(id = "tt0806910", type = "series", name = "Tatort")
    private val cinemetaMeta = MetaDetails(id = "tt0806910", type = "series", name = "Tatort (Cinemeta)")

    private fun unavailable(retryAfterSeconds: Long? = 5L) =
        TivioListLoad.Failed("HTTP 503", unavailable = true, retryAfterSeconds = retryAfterSeconds)

    /** A fake Tivio meta endpoint answering [answers] in order and counting its requests. */
    private class FakeTivio(vararg answers: TivioListLoad) {
        private val queue = ArrayDeque(answers.toList())
        var requests = 0
            private set

        fun next(): TivioListLoad {
            requests++
            return queue.removeFirst()
        }
    }

    /** Tivio first (with its one 503 retry), then Cinemeta when [withCinemeta]. */
    private suspend fun loadMeta(tivio: FakeTivio, withCinemeta: Boolean): MetaSourcesOutcome<String> {
        val sources = if (withCinemeta) listOf("tivio", "cinemeta") else listOf("tivio")
        return firstMetaFromSources(sources) { source ->
            when (source) {
                "tivio" -> retryTivioMetaOnceWhenUnavailable { tivio.next() }.toMetaAttempt()
                else -> MetaAttempt(cinemetaMeta)
            }
        }
    }

    @Test
    fun `503 then success waits Retry-After and asks exactly twice`() = runTest {
        val tivio = FakeTivio(unavailable(retryAfterSeconds = 5L), TivioListLoad.Loaded(tivioMeta))

        val outcome = loadMeta(tivio, withCinemeta = true)

        assertEquals(2, tivio.requests)
        assertEquals(5_000L, testScheduler.currentTime, "the retry must wait exactly Retry-After")
        assertSame(tivioMeta, outcome.meta)
        assertEquals("tivio", outcome.source)
        assertTrue(outcome.cacheable, "a list Tivio sent on its retry is a real answer")
    }

    @Test
    fun `503 twice falls back to the next meta add-on without caching`() = runTest {
        val tivio = FakeTivio(unavailable(), unavailable())

        val outcome = loadMeta(tivio, withCinemeta = true)

        assertEquals(2, tivio.requests, "exactly one retry")
        assertSame(cinemetaMeta, outcome.meta)
        assertEquals("cinemeta", outcome.source)
        assertFalse(outcome.cacheable, "a fallback for a 503 must not be cached")
    }

    @Test
    fun `503 twice with Tivio alone ends in a calm no details state`() = runTest {
        val tivio = FakeTivio(unavailable(), unavailable())

        val outcome = loadMeta(tivio, withCinemeta = false)

        assertEquals(2, tivio.requests)
        assertNull(outcome.meta)
        assertTrue(outcome.noDetails, "after the retry a 503 is handled as a 404")
        assertFalse(outcome.cacheable)
        assertFalse(outcome.rateLimited)
    }

    @Test
    fun `404 falls back at once without a retry`() = runTest {
        val tivio = FakeTivio(TivioListLoad.NoList)

        val outcome = loadMeta(tivio, withCinemeta = true)

        assertEquals(1, tivio.requests)
        assertEquals(0L, testScheduler.currentTime, "no wait for a 404")
        assertSame(cinemetaMeta, outcome.meta)
        assertTrue(outcome.cacheable, "a 404 is a real answer: the fallback may be cached")

        val alone = loadMeta(FakeTivio(TivioListLoad.NoList), withCinemeta = false)
        assertTrue(alone.noDetails)
        assertTrue(alone.cacheable)
    }

    @Test
    fun `503 is not cached so a later load asks Tivio again`() = runTest {
        val tivio = FakeTivio(unavailable(), unavailable(), unavailable(), TivioListLoad.Loaded(tivioMeta))
        val cache = TivioSeriesListCache()

        val first = retryTivioMetaOnceWhenUnavailable { tivio.next() }
        cache.put("tt0806910", first)
        assertNull(cache.get("tt0806910"), "a 503 must never be kept as \"no list\"")
        assertEquals(2, tivio.requests)

        val second = retryTivioMetaOnceWhenUnavailable { tivio.next() }
        assertEquals(4, tivio.requests, "the later load must ask Tivio again")
        assertIs<TivioListLoad.Loaded>(second)
        cache.put("tt0806910", second)
        assertIs<TivioListLoad.Loaded>(cache.get("tt0806910"))
    }

    @Test
    fun `a retry that fails otherwise is still treated as unavailable`() = runTest {
        val tivio = FakeTivio(unavailable(), TivioListLoad.Failed("timed out"))

        val load = retryTivioMetaOnceWhenUnavailable { tivio.next() }

        assertIs<TivioListLoad.Failed>(load)
        assertTrue(load.unavailable)
        assertEquals("timed out", load.reason)
    }

    @Test
    fun `a 429 on the retry stays rate limited`() = runTest {
        val tivio = FakeTivio(unavailable(), TivioListLoad.Failed("rate limited", rateLimited = true))

        val outcome = firstMetaFromSources(listOf("tivio", "cinemeta")) { source ->
            if (source == "tivio") retryTivioMetaOnceWhenUnavailable { tivio.next() }.toMetaAttempt() else MetaAttempt(cinemetaMeta)
        }

        assertTrue(outcome.rateLimited, "429 is never replaced by another source")
        assertNull(outcome.meta)
        assertFalse(outcome.cacheable)
    }

    @Test
    fun `other failures are not retried`() = runTest {
        val tivio = FakeTivio(TivioListLoad.Failed("HTTP 500"))

        val load = retryTivioMetaOnceWhenUnavailable { tivio.next() }

        assertEquals(1, tivio.requests)
        assertEquals(0L, testScheduler.currentTime)
        assertIs<TivioListLoad.Failed>(load)
        assertFalse(load.unavailable)
    }

    @Test
    fun `the wait follows Retry-After within sane bounds`() {
        assertEquals(5_000L, tivioMetaUnavailableWaitMillis(null), "missing or unparsable header: 5 s")
        assertEquals(5_000L, tivioMetaUnavailableWaitMillis(5L))
        assertEquals(1_000L, tivioMetaUnavailableWaitMillis(0L), "Retry-After 0 must not retry at once")
        assertEquals(12_000L, tivioMetaUnavailableWaitMillis(12L))
        assertEquals(30_000L, tivioMetaUnavailableWaitMillis(3_600L), "at most 30 s")
    }
}
