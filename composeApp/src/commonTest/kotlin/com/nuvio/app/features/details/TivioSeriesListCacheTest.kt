package com.nuvio.app.features.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TivioSeriesListCacheTest {
    private var nowMs = 1_000L
    private val list = MetaDetails(id = "tt0118480", type = "series", name = "Stargate Kommando SG-1")

    @Test
    fun `a kept list is reused until its time is up`() {
        val cache = TivioSeriesListCache(ttlMs = 600_000L, nowMs = { nowMs })
        cache.put("tt0118480", TivioListLoad.Loaded(list))

        nowMs += 599_999L
        assertSame(list, assertIs<TivioListLoad.Loaded>(cache.get("tt0118480")).meta)

        nowMs += 1L
        assertNull(cache.get("tt0118480"))
    }

    @Test
    fun `no list is kept with a time limit too, so a series added later is found`() {
        val cache = TivioSeriesListCache(ttlMs = 600_000L, nowMs = { nowMs })
        cache.put("tt0118480", TivioListLoad.NoList)

        assertEquals(TivioListLoad.NoList, cache.get("tt0118480"))
        nowMs += 600_000L
        assertNull(cache.get("tt0118480"))
    }

    @Test
    fun `failures are never kept and leave an earlier answer in place`() {
        val cache = TivioSeriesListCache(ttlMs = 600_000L, nowMs = { nowMs })
        cache.put("tt1", TivioListLoad.Failed("timed out"))
        assertNull(cache.get("tt1"))

        cache.put("tt0118480", TivioListLoad.Loaded(list))
        cache.put("tt0118480", TivioListLoad.Failed("HTTP 503"))
        assertIs<TivioListLoad.Loaded>(cache.get("tt0118480"))
    }

    @Test
    fun `a newer list replaces the kept one and restarts its time`() {
        val cache = TivioSeriesListCache(ttlMs = 600_000L, nowMs = { nowMs })
        cache.put("tt0118480", TivioListLoad.NoList)
        nowMs += 500_000L
        val newer = list.copy(name = "newer")
        cache.put("tt0118480", TivioListLoad.Loaded(newer))

        nowMs += 500_000L
        assertSame(newer, assertIs<TivioListLoad.Loaded>(cache.get("tt0118480")).meta)
    }

    @Test
    fun `a list that misses an episode is dropped only once it is not brand new`() {
        val cache = TivioSeriesListCache(ttlMs = 600_000L, nowMs = { nowMs })
        cache.put("tt0118480", TivioListLoad.Loaded(list))

        cache.invalidate("tt0118480", minAgeMs = 60_000L)
        assertIs<TivioListLoad.Loaded>(cache.get("tt0118480"))

        nowMs += 60_000L
        cache.invalidate("tt0118480", minAgeMs = 60_000L)
        assertNull(cache.get("tt0118480"))
    }

    @Test
    fun `requests are skipped for the backoff window after a failure`() {
        val backoff = TivioFailureBackoff(windowMs = 60_000L, nowMs = { nowMs })
        assertFalse(backoff.isBackingOff())

        backoff.recordFailure()
        assertTrue(backoff.isBackingOff())
        nowMs += 59_999L
        assertTrue(backoff.isBackingOff())

        nowMs += 1L
        assertFalse(backoff.isBackingOff())
    }

    @Test
    fun `an answer from Tivio ends the backoff`() {
        val backoff = TivioFailureBackoff(windowMs = 60_000L, nowMs = { nowMs })
        backoff.recordFailure()

        backoff.recordAnswer()
        assertFalse(backoff.isBackingOff())
    }

    @Test
    fun `only a loaded list is a list`() {
        assertSame(list, TivioListLoad.Loaded(list).listOrNull)
        assertNull(TivioListLoad.NoList.listOrNull)
        assertNull(TivioListLoad.Failed("timed out").listOrNull)
    }
}
