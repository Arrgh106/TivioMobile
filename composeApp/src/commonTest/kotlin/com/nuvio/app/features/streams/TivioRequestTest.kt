package com.nuvio.app.features.streams

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TivioRequestTest {

    // --- Parsing ---------------------------------------------------------------------------

    @Test
    fun `marked entry is parsed as a request and its fallback url is dropped`() {
        val stream = parseSingle(movieEntry(state = "requestable", label = "Request movie", withRequestUrl = true))

        val request = assertNotNull(stream.tivioRequest)
        assertEquals(1, request.version)
        assertEquals("movie", request.kind)
        assertEquals(TivioRequestState.REQUESTABLE, request.status.state)
        assertEquals("Request movie", request.status.label)
        assertEquals(REQUEST_URL, request.requestUrl)
        assertEquals(STATUS_URL, request.statusUrl)
        assertTrue(request.canRequest)
        assertNull(stream.url)
        assertNull(stream.playableDirectUrl)
        assertFalse(stream.hasPlayableSource)
        assertFalse(stream.isSelectableForPlayback(debridEnabled = true))
    }

    @Test
    fun `downloading marker keeps progress and eta`() {
        val stream = parseSingle(
            """
            {"name":"Tivio","title":"Downloading – 45 %","url":"https://tivio.test/addon/KEY/anfrage/S.mp4",
             "behaviorHints":{"tivioRequest":{"version":1,"kind":"season","state":"downloading","progress":45,
             "eta":"2026-12-03T12:12:00Z","label":"Downloading – 45 % · 12 min left","statusUrl":"$STATUS_URL"}}}
            """,
        )

        val request = assertNotNull(stream.tivioRequest)
        assertEquals(45, request.status.progress)
        assertEquals("2026-12-03T12:12:00Z", request.status.eta)
        assertFalse(request.canRequest)
        assertEquals(STATUS_URL, request.pollUrl)
    }

    @Test
    fun `newer contract version is shown as label only`() {
        val stream = parseSingle(
            """
            {"name":"Tivio","title":"Request movie","url":"https://tivio.test/clip.mp4",
             "behaviorHints":{"tivioRequest":{"version":2,"kind":"movie","state":"requestable","label":"Request movie",
             "requestUrl":"$REQUEST_URL","statusUrl":"$STATUS_URL"}}}
            """,
        )

        val request = assertNotNull(stream.tivioRequest)
        assertFalse(request.canRequest)
        assertNull(request.pollUrl)
        assertNull(stream.url)
    }

    @Test
    fun `unknown state is a status without button`() {
        val request = assertNotNull(
            parseSingle(movieEntry(state = "queued_somewhere", label = "Somewhere", withRequestUrl = true)).tivioRequest,
        )
        val display = assertNotNull(TivioRequestPageState(markers = listOf(request)).displayFor(request))

        assertFalse(display.tappable)
        assertEquals("Somewhere", display.status.label)
        assertEquals(STATUS_URL, request.pollUrl)
    }

    @Test
    fun `episode page keeps its two buttons in order, also with a legacy kind`() {
        val streams = StreamParser.parse(
            payload = """
                {"streams":[
                  {"name":"Tivio","url":"https://tivio.test/e.mp4","behaviorHints":{"tivioRequest":{"version":1,
                   "kind":"episode","state":"requestable","label":"Folge 2 anfragen",
                   "requestUrl":"$REQUEST_URL-episode","statusUrl":"$STATUS_URL"}}},
                  {"name":"Tivio","url":"https://tivio.test/s.mp4","behaviorHints":{"tivioRequest":{"version":1,
                   "kind":"season","state":"requestable","label":"Staffel 1 anfragen",
                   "requestUrl":"$REQUEST_URL-season","statusUrl":"$STATUS_URL"}}},
                  {"name":"Tivio","url":"https://tivio.test/x.mp4","behaviorHints":{"tivioRequest":{"version":1,
                   "kind":"series","state":"requestable","label":"Ganze Serie anfragen",
                   "requestUrl":"$REQUEST_URL-series","statusUrl":"$STATUS_URL"}}}
                ]}
            """.trimIndent(),
            addonName = "Tivio",
            addonId = "tivio",
        )

        val requests = streams.map { assertNotNull(it.tivioRequest) }
        assertEquals(listOf("episode", "season", "series"), requests.map { it.kind })
        assertEquals(listOf("Folge 2 anfragen", "Staffel 1 anfragen", "Ganze Serie anfragen"), requests.map { it.status.label })
        assertTrue(requests.all { it.canRequest })
        assertTrue(streams.all { it.url == null })
    }

    @Test
    fun `entry without marker is unchanged`() {
        val stream = parseSingle("""{"name":"Jellyfin","url":"https://media.test/movie.mkv"}""")

        assertNull(stream.tivioRequest)
        assertEquals("https://media.test/movie.mkv", stream.url)
    }

    // --- Autoplay --------------------------------------------------------------------------

    @Test
    fun `autoplay skips request entries and plays the first real stream`() {
        val marked = parseSingle(movieEntry(state = "requestable", label = "Request movie", withRequestUrl = true))
        val real = StreamItem(name = "1080p", url = "https://media.test/movie.mkv", addonName = "Tivio", addonId = "tivio")

        val selected = selectFirstStream(listOf(marked, real))

        assertEquals(real, selected)
    }

    @Test
    fun `a list with only request entries has nothing to autoplay`() {
        val marked = parseSingle(movieEntry(state = "requestable", label = "Request movie", withRequestUrl = true))
        val status = parseSingle(movieEntry(state = "downloading", label = "Downloading – 10 %", withRequestUrl = false))

        assertNull(selectFirstStream(listOf(marked, status)))
    }

    // --- Requests --------------------------------------------------------------------------

    @Test
    fun `tapping sends exactly one POST and shows its answer`() = runTest {
        val http = FakeHttp().apply { postDelayMs = 1_000 }
        val session = session(http)
        val marker = requestableMarker()
        session.updateMarkers(listOf(marker))
        session.setActive(true)

        session.request(marker)
        session.request(marker) // double tap while the POST runs
        runCurrent()
        assertTrue(session.state.value.displayFor(marker)!!.busy)
        session.request(marker)
        advanceTimeBy(1_001)

        assertEquals(listOf(REQUEST_URL), http.posts)
        val display = assertNotNull(session.state.value.displayFor(marker))
        assertEquals(TivioRequestState.REQUESTED, display.status.state)
        assertEquals("Requested – searching", display.status.label)
        assertFalse(display.tappable)

        session.request(marker) // the button is a status now
        runCurrent()
        assertEquals(1, http.posts.size)
        session.close()
    }

    @Test
    fun `a page status replaces every request button`() = runTest {
        val http = FakeHttp()
        val session = session(http)
        val episode = requestableMarker(kind = "episode", requestUrl = "$REQUEST_URL-episode")
        val season = requestableMarker(kind = "season", requestUrl = "$REQUEST_URL-season")
        session.updateMarkers(listOf(episode, season))

        session.request(season)
        runCurrent()

        assertEquals(listOf("$REQUEST_URL-season"), http.posts)
        assertEquals(TivioRequestState.REQUESTED, session.state.value.displayFor(episode)?.status?.state)
        assertNull(session.state.value.displayFor(season))
        session.close()
    }

    @Test
    fun `a failed request can be tapped again but too many requests cannot`() = runTest {
        val http = FakeHttp()
        val session = session(http)
        val marker = requestableMarker()
        session.updateMarkers(listOf(marker))

        http.postResult = TivioRequestHttpResult(200, """{"state":"error","label":"Request failed – please try again later"}""")
        session.request(marker)
        runCurrent()
        val failed = assertNotNull(session.state.value.displayFor(marker))
        assertEquals("Request failed – please try again later", failed.status.label)
        assertTrue(failed.tappable)

        http.postResult = TivioRequestHttpResult(200, """{"state":"rate_limited","label":"Too many requests – please try again later"}""")
        session.request(marker)
        runCurrent()
        val limited = assertNotNull(session.state.value.displayFor(marker))
        assertEquals(TivioRequestState.RATE_LIMITED, limited.status.state)
        assertFalse(limited.tappable)
        assertEquals(2, http.posts.size)
        session.close()
    }

    @Test
    fun `request link 404 reloads the stream list`() = runTest {
        val http = FakeHttp().apply { postResult = TivioRequestHttpResult(404, "") }
        val reloads = Counter()
        val session = session(http, onReload = reloads)
        val marker = requestableMarker()
        session.updateMarkers(listOf(marker))

        session.request(marker)
        runCurrent()

        assertEquals(1, reloads.count)
        session.close()
    }

    // --- Polling ---------------------------------------------------------------------------

    @Test
    fun `polls the status while active and reloads when the title is available`() = runTest {
        val http = FakeHttp()
        http.statuses += ok("""{"state":"downloading","progress":45,"label":"Downloading – 45 %"}""")
        http.statuses += ok("""{"state":"importing","label":"Importing"}""")
        http.statuses += ok("""{"state":"available","label":"Available now"}""")
        val available = Counter()
        val session = session(http, onAvailable = available)
        val marker = statusMarker("requested", "Requested – searching")
        session.updateMarkers(listOf(marker))
        session.setActive(true)

        advanceTimeBy(POLL + 1)
        assertEquals(1, http.gets.size)
        val downloading = assertNotNull(session.state.value.displayFor(marker))
        assertEquals(45, downloading.status.progress)

        advanceTimeBy(POLL)
        assertEquals("Importing", session.state.value.displayFor(marker)?.status?.label)

        advanceTimeBy(POLL)
        assertEquals(1, available.count)

        advanceTimeBy(POLL * 3)
        assertEquals(3, http.gets.size) // polling ended with "available"
        assertTrue(http.gets.all { it == STATUS_URL })
        session.close()
    }

    @Test
    fun `does not poll while the page is in the background or closed`() = runTest {
        val http = FakeHttp()
        val session = session(http)
        session.updateMarkers(listOf(statusMarker("requested", "Requested – searching")))

        advanceTimeBy(POLL * 2)
        assertEquals(0, http.gets.size)

        session.setActive(true)
        advanceTimeBy(POLL + 1)
        assertEquals(1, http.gets.size)

        session.setActive(false)
        advanceTimeBy(POLL * 3)
        assertEquals(1, http.gets.size)

        session.setActive(true)
        session.close()
        advanceTimeBy(POLL * 3)
        assertEquals(1, http.gets.size)
    }

    @Test
    fun `status link 404 reloads the stream list once`() = runTest {
        val http = FakeHttp()
        http.statuses += TivioRequestHttpResult(404, "")
        val reloads = Counter()
        val session = session(http, onReload = reloads)
        session.updateMarkers(listOf(statusMarker("downloading", "Downloading – 10 %")))
        session.setActive(true)

        advanceTimeBy(POLL * 4)

        assertEquals(1, reloads.count)
        assertEquals(1, http.gets.size)
        session.close()
    }

    @Test
    fun `requestable status without request links reloads the stream list`() = runTest {
        val http = FakeHttp()
        http.statuses += ok("""{"state":"requestable","label":"Request movie"}""")
        val reloads = Counter()
        val session = session(http, onReload = reloads)
        session.updateMarkers(listOf(statusMarker("requested", "Requested – searching")))
        session.setActive(true)

        advanceTimeBy(POLL + 1)

        assertEquals(1, reloads.count)
        session.close()
    }

    @Test
    fun `a newly loaded list resumes polling with its links`() = runTest {
        val http = FakeHttp()
        http.statuses += TivioRequestHttpResult(404, "")
        val session = session(http)
        session.updateMarkers(listOf(statusMarker("requested", "Requested – searching")))
        session.setActive(true)
        advanceTimeBy(POLL + 1)
        assertEquals(1, http.gets.size)

        session.updateMarkers(emptyList())
        val fresh = statusMarker("requested", "Requested – searching", statusUrl = "$STATUS_URL-new")
        session.updateMarkers(listOf(fresh))
        advanceTimeBy(POLL + 1)

        assertEquals(listOf(STATUS_URL, "$STATUS_URL-new"), http.gets)
        session.close()
    }

    @Test
    fun `polls faster while downloading and notes when the state was confirmed`() = runTest {
        val http = FakeHttp()
        http.statuses += ok("""{"state":"downloading","progress":10,"label":"Downloading – 10 %"}""")
        http.statuses += ok("""{"state":"downloading","progress":30,"label":"Downloading – 30 %"}""")
        val session = session(http)
        session.updateMarkers(listOf(statusMarker("requested", "Requested – searching")))
        assertEquals(0L, session.state.value.updatedAtMs)
        session.setActive(true)

        advanceTimeBy(POLL + 1)
        assertEquals(1, http.gets.size)
        assertEquals(POLL, session.state.value.updatedAtMs)
        assertEquals(10, session.state.value.download?.progress)

        advanceTimeBy(DOWNLOADING_POLL)
        assertEquals(2, http.gets.size)
        val estimate = assertNotNull(session.state.value.download)
        assertEquals(30, estimate.progress)
        assertEquals(2.0, estimate.percentPerSecond) // 20 % in 10 s
        session.close()
    }

    @Test
    fun `a failed poll is shown and cleared by the next answer`() = runTest {
        val http = object : TivioRequestHttp {
            var fail = true
            override suspend fun post(url: String) = ok("{}")
            override suspend fun get(url: String): TivioRequestHttpResult =
                if (fail) throw IllegalStateException("offline") else ok("""{"state":"importing","label":"Importing"}""")
            override suspend fun live(url: String, onOpen: () -> Unit, onLine: suspend (String) -> Boolean): Int =
                error("not live")
        }
        val session = TivioRequestSession(
            scope = backgroundScope,
            onReloadStreams = {},
            onAvailable = {},
            http = http,
            pollIntervalMs = POLL,
            nowMs = { testScheduler.currentTime },
        )
        session.updateMarkers(listOf(statusMarker("requested", "Requested – searching")))
        session.setActive(true)

        advanceTimeBy(POLL + 1)
        assertTrue(session.state.value.connectionProblem)
        assertEquals(0L, session.state.value.updatedAtMs)

        http.fail = false
        advanceTimeBy(POLL)
        assertFalse(session.state.value.connectionProblem)
        assertEquals(TivioRequestState.IMPORTING, session.state.value.shownStatus?.state)
        session.close()
    }


    // --- Live status -----------------------------------------------------------------------

    @Test
    fun `live marker is read`() {
        val item = parseSingle(
            """
            {"name":"Tivio","title":"Request movie","url":"$REQUEST_URL.mp4",
             "behaviorHints":{"tivioRequest":{"version":1,"kind":"movie","state":"requestable","label":"Request movie",
             "requestUrl":"$REQUEST_URL","statusUrl":"$STATUS_URL","live":true}}}
            """,
        )
        assertTrue(assertNotNull(item.tivioRequest).followsLive)
        assertFalse(statusMarker("requested", "Requested").followsLive)
    }

    @Test
    fun `event stream reader returns status events and skips pings and other events`() {
        val reader = TivioStatusEventReader()
        val lines = listOf(
            "event: status", "data: {\"state\":\"requested\"}", "",
            ": ping", "",
            "event: other", "data: x", "",
            "event:status", "data:{\"state\":", "data: \"importing\"}", "",
        )
        assertEquals(
            listOf("{\"state\":\"requested\"}", "{\"state\":\n\"importing\"}"),
            lines.mapNotNull(reader::feed),
        )
    }

    @Test
    fun `live status follows the events without polling and ends on available`() = runTest {
        val http = FakeHttp()
        http.liveScripts += LiveScript(
            steps = event("""{"state":"requested","label":"Requested – searching"}""") +
                LiveStep.Wait(3_000) +
                event("""{"state":"downloading","progress":45,"label":"Downloading – 45 %"}""") +
                LiveStep.Wait(3_000) +
                event("""{"state":"available","label":"Available now"}"""),
            end = LiveEnd.END,
        )
        val available = Counter()
        val session = session(http, onAvailable = available)
        session.updateMarkers(listOf(liveMarker()))
        session.setActive(true)

        runCurrent()
        assertEquals(TivioRequestState.REQUESTED, session.state.value.shownStatus?.state)
        advanceTimeBy(3_001)
        assertEquals(45, session.state.value.shownStatus?.progress)
        advanceTimeBy(3_000)
        assertEquals(1, available.count)

        advanceTimeBy(POLL * 4)
        assertEquals(1, http.lives.size)
        assertEquals(0, http.gets.size)
        session.close()
    }

    @Test
    fun `a dropped live status connects again with growing waits and polls meanwhile`() = runTest {
        val http = FakeHttp()
        repeat(4) { http.liveScripts += LiveScript(status = 502) }
        http.liveScripts += LiveScript(steps = event("""{"state":"importing","label":"Importing"}"""), end = LiveEnd.DROP)
        val session = session(http)
        session.updateMarkers(listOf(liveMarker()))
        session.setActive(true)

        runCurrent()
        assertEquals(1, http.lives.size)
        assertTrue(session.state.value.connectionProblem)
        advanceTimeBy(2_001)
        assertEquals(2, http.lives.size)
        advanceTimeBy(4_000)
        assertEquals(3, http.lives.size)
        advanceTimeBy(8_000)
        assertEquals(4, http.lives.size)
        assertEquals(0, http.gets.size)

        // A 16 s wait polls once at the usual pace before connecting again.
        advanceTimeBy(16_000)
        assertEquals(1, http.gets.size)
        assertEquals(5, http.lives.size)
        assertEquals(TivioRequestState.IMPORTING, session.state.value.shownStatus?.state)
        assertFalse(session.state.value.connectionProblem)

        // That connection worked, so the next wait is 2 seconds again.
        advanceTimeBy(2_001)
        assertEquals(6, http.lives.size)
        session.close()
    }

    @Test
    fun `too many live connections fall back to polling`() = runTest {
        val http = FakeHttp()
        http.liveScripts += LiveScript(status = 429)
        val session = session(http)
        session.updateMarkers(listOf(liveMarker()))
        session.setActive(true)

        advanceTimeBy(POLL * 2 + 1)
        assertEquals(1, http.lives.size)
        assertEquals(2, http.gets.size)
        session.close()
    }

    @Test
    fun `live status 404 reloads the stream list once`() = runTest {
        val http = FakeHttp()
        http.liveScripts += LiveScript(status = 404)
        val reload = Counter()
        val session = session(http, onReload = reload)
        session.updateMarkers(listOf(liveMarker()))
        session.setActive(true)

        advanceTimeBy(POLL * 3)
        assertEquals(1, reload.count)
        assertEquals(1, http.lives.size)
        assertEquals(0, http.gets.size)
        session.close()
    }

    @Test
    fun `live status closes when the page goes to the background and opens again`() = runTest {
        val http = FakeHttp()
        val session = session(http)
        session.updateMarkers(listOf(liveMarker()))
        session.setActive(true)
        runCurrent()
        assertEquals(1, http.openLives)

        session.setActive(false)
        runCurrent()
        assertEquals(0, http.openLives)

        session.setActive(true)
        runCurrent()
        assertEquals(1, http.openLives)
        assertEquals(2, http.lives.size)

        session.close()
        runCurrent()
        assertEquals(0, http.openLives)
    }

    @Test
    fun `a request on a live page sends one POST and keeps the live status`() = runTest {
        val http = FakeHttp()
        http.liveScripts += LiveScript(
            steps = event("""{"state":"requestable","label":"Request movie"}""") +
                LiveStep.Wait(5_000) +
                event("""{"state":"downloading","progress":3,"label":"Downloading – 3 %"}"""),
        )
        val session = session(http)
        val marker = liveMarker()
        session.updateMarkers(listOf(marker))
        session.setActive(true)
        runCurrent()
        assertTrue(assertNotNull(session.state.value.displayFor(marker)).tappable)

        session.request(marker)
        session.request(marker)
        runCurrent()
        assertEquals(1, http.posts.size)
        assertEquals(TivioRequestState.REQUESTED, session.state.value.shownStatus?.state)

        advanceTimeBy(5_001)
        assertEquals(TivioRequestState.DOWNLOADING, session.state.value.shownStatus?.state)
        assertEquals(1, http.lives.size)
        session.close()
    }

    // --- Download estimate -----------------------------------------------------------------

    @Test
    fun `download progress moves on from eta between polls`() {
        val estimate = assertNotNull(
            TivioDownloadEstimate.next(
                previous = null,
                status = TivioRequestStatus("downloading", "Downloading – 50 %", progress = 50, eta = "2026-12-03T12:01:40Z"),
                nowMs = at("2026-12-03T12:00:00Z"),
            ),
        )

        assertEquals(50.0, estimate.progressAt(at("2026-12-03T12:00:00Z")))
        assertEquals(55.0, estimate.progressAt(at("2026-12-03T12:00:10Z")))
        assertEquals(90L, estimate.remainingSecondsAt(at("2026-12-03T12:00:10Z")))
    }

    @Test
    fun `download progress without eta follows the measured speed and stays below 100`() {
        val first = assertNotNull(TivioDownloadEstimate.next(null, downloading(10), nowMs = 0))
        assertEquals(10.0, first.progressAt(30_000)) // no speed known yet

        val second = assertNotNull(TivioDownloadEstimate.next(first, downloading(40), nowMs = 10_000))
        assertEquals(3.0, second.percentPerSecond)
        assertEquals(55.0, second.progressAt(15_000))
        assertEquals(20L, second.remainingSecondsAt(10_000))
        assertEquals(TivioDownloadEstimate.MAX_ESTIMATED_PROGRESS, second.progressAt(40_000))
    }

    @Test
    fun `a repeated answer keeps its timing and a stalled download stops moving`() {
        val first = assertNotNull(TivioDownloadEstimate.next(null, downloading(10), nowMs = 0))
        val moving = assertNotNull(TivioDownloadEstimate.next(first, downloading(20), nowMs = 10_000))
        val repeated = TivioDownloadEstimate.next(moving, downloading(20), nowMs = 20_000)

        assertEquals(moving, repeated)
        // 1 % per second, carried forward for one minute at most.
        assertEquals(80.0, moving.progressAt(10_000 + 120_000))
        assertNull(TivioDownloadEstimate.next(moving, TivioRequestStatus("importing", "Importing"), nowMs = 30_000))
    }

    @Test
    fun `remaining time reads the same in English and German`() {
        assertEquals("45 s", formatRemaining(45))
        assertEquals("12 min", formatRemaining(11 * 60 + 5))
        assertEquals("1 h", formatRemaining(3_600))
        assertEquals("1 h 5 min", formatRemaining(3_600 + 4 * 60 + 30))
        assertEquals("2 h", formatRemaining(2 * 3_600 - 10))
    }

    // --- Helpers ---------------------------------------------------------------------------

    private class Counter : () -> Unit {
        var count = 0
        override fun invoke() {
            count++
        }
    }

    private class FakeHttp : TivioRequestHttp {
        val posts = mutableListOf<String>()
        val gets = mutableListOf<String>()
        val statuses = ArrayDeque<TivioRequestHttpResult>()
        var postDelayMs = 0L
        var postResult = ok("""{"state":"requested","label":"Requested – searching"}""")

        override suspend fun post(url: String): TivioRequestHttpResult {
            posts += url
            if (postDelayMs > 0) delay(postDelayMs)
            return postResult
        }

        override suspend fun get(url: String): TivioRequestHttpResult {
            gets += url
            return statuses.removeFirstOrNull() ?: ok("""{"state":"requested","label":"Requested – searching"}""")
        }

        val lives = mutableListOf<String>()
        val liveScripts = ArrayDeque<LiveScript>()
        var openLives = 0

        override suspend fun live(url: String, onOpen: () -> Unit, onLine: suspend (String) -> Boolean): Int {
            lives += url
            val script = liveScripts.removeFirstOrNull() ?: LiveScript()
            if (script.status !in 200..299) return script.status
            openLives++
            try {
                onOpen()
                for (step in script.steps) {
                    when (step) {
                        is LiveStep.Wait -> delay(step.ms)
                        is LiveStep.Line -> if (!onLine(step.text)) return script.status
                    }
                }
                when (script.end) {
                    LiveEnd.END -> return script.status
                    LiveEnd.DROP -> throw IllegalStateException("dropped")
                    LiveEnd.HANG -> awaitCancellation()
                }
            } finally {
                openLives--
            }
        }
    }

    private sealed interface LiveStep {
        data class Line(val text: String) : LiveStep
        data class Wait(val ms: Long) : LiveStep
    }

    private enum class LiveEnd { END, DROP, HANG }

    private data class LiveScript(
        val status: Int = 200,
        val steps: List<LiveStep> = emptyList(),
        val end: LiveEnd = LiveEnd.HANG,
    )

    private fun event(json: String): List<LiveStep> =
        listOf(LiveStep.Line(": ping"), LiveStep.Line("event: status"), LiveStep.Line("data: $json"), LiveStep.Line(""))

    private fun liveMarker() = requestableMarker().copy(live = true)

    private fun TestScope.session(
        http: FakeHttp,
        onReload: () -> Unit = {},
        onAvailable: () -> Unit = {},
    ) = TivioRequestSession(
        scope = backgroundScope,
        onReloadStreams = onReload,
        onAvailable = onAvailable,
        http = http,
        pollIntervalMs = POLL,
        downloadingPollIntervalMs = DOWNLOADING_POLL,
        nowMs = { testScheduler.currentTime },
    )

    private fun requestableMarker(kind: String = "movie", requestUrl: String = REQUEST_URL) =
        TivioRequestMarker(
            version = 1,
            kind = kind,
            status = TivioRequestStatus(TivioRequestState.REQUESTABLE, "Request $kind"),
            requestUrl = requestUrl,
            statusUrl = STATUS_URL,
        )

    private fun statusMarker(state: String, label: String, statusUrl: String = STATUS_URL) =
        TivioRequestMarker(
            version = 1,
            kind = "movie",
            status = TivioRequestStatus(state, label),
            statusUrl = statusUrl,
        )

    private fun selectFirstStream(streams: List<StreamItem>): StreamItem? =
        StreamAutoPlaySelector.selectAutoPlayStream(
            streams = streams,
            mode = StreamAutoPlayMode.FIRST_STREAM,
            regexPattern = "",
            source = StreamAutoPlaySource.ALL_SOURCES,
            installedAddonNames = setOf("Tivio"),
            selectedAddons = emptySet(),
            selectedPlugins = emptySet(),
        )

    private fun parseSingle(entry: String): StreamItem =
        StreamParser.parse(
            payload = """{"streams":[${entry.trimIndent()}]}""",
            addonName = "Tivio",
            addonId = "tivio",
        ).single()

    private fun movieEntry(state: String, label: String, withRequestUrl: Boolean): String {
        val requestUrl = if (withRequestUrl) ""","requestUrl":"$REQUEST_URL"""" else ""
        return """
            {"name":"Tivio","title":"$label\nThe Matrix","url":"$REQUEST_URL.mp4",
             "behaviorHints":{"tivioRequest":{"version":1,"kind":"movie","state":"$state","label":"$label"$requestUrl,
             "statusUrl":"$STATUS_URL"}}}
        """
    }

    private fun downloading(progress: Int) =
        TivioRequestStatus("downloading", "Downloading – $progress %", progress = progress)

    private fun at(instant: String): Long = kotlin.time.Instant.parse(instant).toEpochMilliseconds()

    private companion object {
        const val POLL = 15_000L
        const val DOWNLOADING_POLL = 10_000L
        const val REQUEST_URL = "https://tivio.test/addon/KEY/anfrage/BLOB_MOVIE"
        const val STATUS_URL = "https://tivio.test/addon/KEY/anfrage-stand/BLOB_STATUS"

        fun ok(body: String) = TivioRequestHttpResult(200, body)
    }
}
