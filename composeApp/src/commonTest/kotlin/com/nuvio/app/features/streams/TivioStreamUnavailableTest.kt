package com.nuvio.app.features.streams

import com.nuvio.app.features.addons.AddonHttpException
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonResource
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TivioStreamUnavailableTest {
    private val streamsPayload =
        """{"streams":[{"name":"Mediathek · ZDF · 1080p","url":"https://example.com/folge.mp4"}]}"""
    private val emptyPayload = """{"streams":[]}"""

    private fun unavailable(retryAfterSeconds: Long? = 5L) =
        AddonHttpException(status = 503, retryAfterSeconds = retryAfterSeconds)

    /** A fake Tivio stream endpoint: each answer is a payload or a failure to throw; counts requests. */
    private class FakeTivio(vararg answers: Any) {
        private val queue = ArrayDeque(answers.toList())
        var requests = 0
            private set

        fun next(): String {
            requests++
            return when (val answer = queue.removeFirst()) {
                is Throwable -> throw answer
                else -> answer as String
            }
        }
    }

    private val tivioTarget = InstalledStreamAddonTarget(
        addonName = "Tivio",
        addonId = "addon:org.tivio.sources:https://tivio.example.com/addon/key/manifest.json",
        manifest = AddonManifest(
            id = "org.tivio.sources",
            name = "Tivio",
            description = "",
            version = "1.0.0",
            resources = listOf(AddonResource(name = "stream", types = listOf("series"))),
            types = listOf("series"),
            transportUrl = "https://tivio.example.com/addon/key/manifest.json",
        ),
    )

    private val targets = StreamSearchTargets(
        type = "series",
        videoId = "tt0305095:26:1",
        season = 26,
        episode = 1,
        streamAddons = listOf(tivioTarget),
    )

    /** Runs the real per-addon search task against [tivio]; waits use the test's virtual clock. */
    private suspend fun search(tivio: FakeTivio): List<AddonStreamGroup> {
        val completions = mutableListOf<AddonStreamGroup>()
        coroutineScope {
            launchStreamSearchTasks(
                targets = targets,
                forceRefresh = false,
                fetchText = { _, _ -> tivio.next() },
            ) { completions += it }
        }
        return completions
    }

    @Test
    fun `503 then streams waits Retry-After and asks exactly twice`() = runTest {
        val tivio = FakeTivio(unavailable(retryAfterSeconds = 5L), streamsPayload)

        val groups = search(tivio)

        assertEquals(2, tivio.requests)
        assertEquals(5_000L, testScheduler.currentTime, "the retry must wait exactly Retry-After")
        val group = groups.single()
        assertEquals(listOf("Mediathek · ZDF · 1080p"), group.streams.map { it.name })
        assertNull(group.error)
        assertNull(groups.toEmptyStateReason(anyLoading = false))
    }

    @Test
    fun `the source stays loading while the 503 is waited out`() = runTest {
        val tivio = FakeTivio(unavailable(retryAfterSeconds = 5L), streamsPayload)
        val completions = mutableListOf<AddonStreamGroup>()

        val job = launch {
            launchStreamSearchTasks(targets, forceRefresh = false, fetchText = { _, _ -> tivio.next() }) {
                completions += it
            }
        }
        testScheduler.advanceTimeBy(4_999L)
        testScheduler.runCurrent()
        assertTrue(completions.isEmpty(), "no result (and so no \"no streams\") before Retry-After")
        assertEquals(1, tivio.requests)

        testScheduler.advanceTimeBy(2L)
        testScheduler.runCurrent()
        job.join()
        assertEquals(1, completions.size)
        assertTrue(completions.single().streams.isNotEmpty())
    }

    @Test
    fun `503 twice ends in a calm no streams state`() = runTest {
        val tivio = FakeTivio(unavailable(), unavailable())

        val groups = search(tivio)

        assertEquals(2, tivio.requests, "exactly one retry")
        val group = groups.single()
        assertTrue(group.streams.isEmpty())
        assertNull(group.error, "a 503 after its retry is shown like an empty list, not as an error")
        assertEquals(StreamsEmptyStateReason.NoStreamsFound, groups.toEmptyStateReason(anyLoading = false))
    }

    @Test
    fun `200 with an empty list is no streams at once without a retry`() = runTest {
        val tivio = FakeTivio(emptyPayload)

        val groups = search(tivio)

        assertEquals(1, tivio.requests)
        assertEquals(0L, testScheduler.currentTime, "no wait for an empty list")
        assertNull(groups.single().error)
        assertEquals(StreamsEmptyStateReason.NoStreamsFound, groups.toEmptyStateReason(anyLoading = false))
    }

    @Test
    fun `other failures are not retried`() = runTest {
        val tivio = FakeTivio(AddonHttpException(status = 500, retryAfterSeconds = null))

        val groups = search(tivio)

        assertEquals(1, tivio.requests)
        assertEquals(0L, testScheduler.currentTime)
        assertEquals(StreamsEmptyStateReason.StreamFetchFailed, groups.toEmptyStateReason(anyLoading = false))
    }

    @Test
    fun `a retry that fails otherwise stays a fetch failure`() = runTest {
        val tivio = FakeTivio(unavailable(), IllegalStateException("timed out"))

        val groups = search(tivio)

        assertEquals(2, tivio.requests)
        assertEquals("timed out", groups.single().error)
    }

    @Test
    fun `a 503 without Retry-After is an ordinary failure without a retry`() = runTest {
        val tivio = FakeTivio(AddonHttpException(status = 503, retryAfterSeconds = null), streamsPayload)

        val groups = search(tivio)

        assertEquals(1, tivio.requests)
        assertEquals(0L, testScheduler.currentTime)
        assertEquals(StreamsEmptyStateReason.StreamFetchFailed, groups.toEmptyStateReason(anyLoading = false))
    }

    @Test
    fun `a 503 with an unparsable Retry-After is retried after 5 s`() = runTest {
        val unparsable = AddonHttpException(status = 503, retryAfterSeconds = null, hasRetryAfterHeader = true)
        val tivio = FakeTivio(unparsable, streamsPayload)

        val groups = search(tivio)

        assertEquals(2, tivio.requests)
        assertEquals(5_000L, testScheduler.currentTime)
        assertTrue(groups.single().streams.isNotEmpty())
    }

    @Test
    fun `a 503 without Retry-After on the retry stays a fetch failure`() = runTest {
        val tivio = FakeTivio(unavailable(), AddonHttpException(status = 503, retryAfterSeconds = null))

        val error = assertFailsWith<AddonHttpException> {
            fetchStreamsRetryingOnceWhenUnavailable<String> { listOf(tivio.next()) }
        }

        assertEquals(503, error.status)
        assertEquals(2, tivio.requests)
    }

    @Test
    fun `staying unavailable is reported apart from a real empty list`() = runTest {
        var stillUnavailable = 0
        fetchStreamsRetryingOnceWhenUnavailable<String>(onStillUnavailable = { stillUnavailable++ }) {
            emptyList()
        }
        assertEquals(0, stillUnavailable, "a real 200 [] is not \"stayed unavailable\"")

        val tivio = FakeTivio(unavailable(), unavailable())
        val streams = fetchStreamsRetryingOnceWhenUnavailable<String>(onStillUnavailable = { stillUnavailable++ }) {
            tivio.next()
            emptyList()
        }
        assertTrue(streams.isEmpty())
        assertEquals(1, stillUnavailable)
    }

    @Test
    fun `the header is present in the exception when the platform saw it`() {
        assertTrue(AddonHttpException(status = 503, retryAfterSeconds = 5L).hasRetryAfterHeader)
        assertFalse(AddonHttpException(status = 503, retryAfterSeconds = null).hasRetryAfterHeader)
    }

    @Test
    fun `cancelling during the wait sends no second request`() = runTest {
        val tivio = FakeTivio(unavailable(), streamsPayload)

        val job = launch { fetchStreamsRetryingOnceWhenUnavailable<String> { listOf(tivio.next()) } }
        testScheduler.advanceTimeBy(1_000L)
        job.cancelAndJoin()
        testScheduler.advanceTimeBy(10_000L)

        assertTrue(job.isCancelled)
        assertEquals(1, tivio.requests)
    }

    @Test
    fun `the wait follows Retry-After within sane bounds`() {
        assertEquals(5_000L, tivioRetryAfterWaitMillis(null), "missing or unparsable header: 5 s")
        assertEquals(5_000L, tivioRetryAfterWaitMillis(5L))
        assertEquals(1_000L, tivioRetryAfterWaitMillis(0L), "Retry-After 0 must not retry at once")
        assertEquals(12_000L, tivioRetryAfterWaitMillis(12L))
        assertEquals(30_000L, tivioRetryAfterWaitMillis(3_600L), "at most 30 s")
    }
}
