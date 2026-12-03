package com.nuvio.app.features.streams

import co.touchlab.kermit.Logger
import com.nuvio.app.core.network.createApiHttpClient
import com.nuvio.app.features.addons.httpRequestRaw
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.time.Clock

/** The calls of the request contract. The links are secrets and are never logged. */
interface TivioRequestHttp {
    suspend fun post(url: String): TivioRequestHttpResult
    suspend fun get(url: String): TivioRequestHttpResult

    /**
     * Opens the live status of [url] (`Accept: text/event-stream`) and hands every line to [onLine]
     * until the server ends the stream or [onLine] returns false. [onOpen] runs once the stream is
     * open. Returns the HTTP status; throws when the connection fails or drops.
     */
    suspend fun live(url: String, onOpen: () -> Unit, onLine: suspend (String) -> Boolean): Int
}

data class TivioRequestHttpResult(val status: Int, val body: String)

object PlatformTivioRequestHttp : TivioRequestHttp {
    // The backend waits up to about 7 seconds for Radarr/Sonarr; the contract asks for at least 15.
    private const val TIMEOUT_MS = 30_000L
    private const val MAX_BODY_BYTES = 64 * 1024

    override suspend fun post(url: String): TivioRequestHttpResult = call("POST", url)

    override suspend fun get(url: String): TivioRequestHttpResult = call("GET", url)

    /** A stream stays open for up to 10 minutes; a ping comes at least every 15 seconds. */
    private val liveClient by lazy {
        createApiHttpClient().config {
            install(HttpTimeout) {
                requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                socketTimeoutMillis = LIVE_IDLE_TIMEOUT_MS
            }
        }
    }

    override suspend fun live(url: String, onOpen: () -> Unit, onLine: suspend (String) -> Boolean): Int =
        liveClient.prepareGet(url) {
            header(HttpHeaders.Accept, "text/event-stream")
            header(HttpHeaders.CacheControl, "no-cache")
        }.execute { response ->
            val status = response.status.value
            if (status !in 200..299) return@execute status
            if (response.contentType()?.match(ContentType.Text.EventStream) != true) {
                throw IllegalStateException("Live status is not an event stream")
            }
            onOpen()
            val channel = response.bodyAsChannel()
            while (true) {
                val line = channel.readUTF8Line(MAX_LINE_LENGTH) ?: break
                if (!onLine(line)) break
            }
            status
        }

    private const val LIVE_IDLE_TIMEOUT_MS = 45_000L
    private const val MAX_LINE_LENGTH = 64 * 1024

    private suspend fun call(method: String, url: String): TivioRequestHttpResult =
        withTimeout(TIMEOUT_MS) {
            val response = httpRequestRaw(
                method = method,
                url = url,
                headers = emptyMap(),
                body = "",
                maxResponseBodyBytes = MAX_BODY_BYTES,
            )
            TivioRequestHttpResult(response.status, response.body)
        }
}

/**
 * Requests and live status of the Tivio request entries on one stream page.
 *
 * Feed it the page's marked entries with [updateMarkers] whenever the stream list changes, tell it
 * with [setActive] whether the page is visible with the app in the foreground, and [close] it when
 * the page goes away. While active it follows `statusUrl`, live when the marker allows it and by
 * polling otherwise; it asks the page to reload the stream list
 * when a link expired (404) or new request links are needed, and calls [onAvailable] when a source
 * has the title now (the page reloads and may start playback).
 */
class TivioRequestSession(
    private val scope: CoroutineScope,
    private val onReloadStreams: () -> Unit,
    private val onAvailable: () -> Unit,
    private val http: TivioRequestHttp = PlatformTivioRequestHttp,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val downloadingPollIntervalMs: Long = DOWNLOADING_POLL_INTERVAL_MS,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val log = Logger.withTag("TivioRequest")
    private val _state = MutableStateFlow(TivioRequestPageState())
    val state: StateFlow<TivioRequestPageState> = _state.asStateFlow()

    private var active = false
    private var closed = false
    private var pollJob: Job? = null
    /** Status link polling ended for (available, or a reload was asked for); a new list clears it. */
    private var haltedFor: String? = null
    /** The backend refused a live status (`429`): this page polls instead. */
    private var liveRefused = false

    private val statusUrl: String?
        get() = _state.value.markers.firstNotNullOfOrNull { it.pollUrl }

    fun updateMarkers(markers: List<TivioRequestMarker>) {
        if (closed) return
        val current = _state.value
        if (markers == current.markers) return
        // A newly loaded list is fresher than earlier answers; only a running request is kept.
        _state.value = TivioRequestPageState(
            markers = markers,
            pendingRequestUrl = current.pendingRequestUrl,
            download = current.download,
        )
        markFresh()
        haltedFor = null
        if (markers.firstNotNullOfOrNull { it.pollUrl } != current.markers.firstNotNullOfOrNull { it.pollUrl }) {
            pollJob?.cancel()
            pollJob = null
        }
        ensurePolling()
    }

    /** Whether the page is open, visible and the app in the foreground. */
    fun setActive(active: Boolean) {
        if (closed || this.active == active) return
        this.active = active
        if (active) {
            ensurePolling()
        } else {
            pollJob?.cancel()
            pollJob = null
        }
    }

    /** Sends `POST requestUrl` for a tapped button. Ignored while another request is running. */
    fun request(marker: TivioRequestMarker) {
        if (closed) return
        val current = _state.value
        val display = current.displayFor(marker) ?: return
        val url = marker.requestUrl ?: return
        if (!display.tappable || current.pendingRequestUrl != null) return
        _state.update { it.copy(pendingRequestUrl = url, entryStatus = it.entryStatus - url) }
        log.i { "Requesting ${marker.kind.ifBlank { "title" }}" }
        scope.launch {
            val result = runCatchingUnlessCancelled { http.post(url) }
            _state.update { it.copy(pendingRequestUrl = null) }
            val response = result.getOrNull()
            when {
                response == null -> {
                    log.w { "Request failed: ${result.exceptionOrNull()?.let { it::class.simpleName }}" }
                    setEntryStatus(url, TivioRequestStatus(state = TivioRequestState.ERROR, label = ""))
                }
                response.status == 404 -> {
                    log.i { "Request link no longer valid, reloading streams" }
                    reloadStreams()
                }
                response.status !in 200..299 -> {
                    log.w { "Request answered HTTP ${response.status}" }
                    setEntryStatus(url, TivioRequestStatus(state = TivioRequestState.ERROR, label = ""))
                }
                else -> {
                    val status = TivioRequestJson.parseStatus(response.body)
                    log.i { "Request answered ${status?.state ?: "an unreadable body"}" }
                    when (status?.state) {
                        null -> setEntryStatus(url, TivioRequestStatus(state = TivioRequestState.ERROR, label = ""))
                        TivioRequestState.ERROR, TivioRequestState.RATE_LIMITED -> setEntryStatus(url, status)
                        else -> {
                            applyPageStatus(status, holdsRequestLinks = true)
                            markFresh()
                        }
                    }
                }
            }
            ensurePolling()
        }
    }

    fun close() {
        closed = true
        pollJob?.cancel()
        pollJob = null
    }

    /** New state information arrived: note when, and follow the download's speed. */
    private fun markFresh() {
        val now = nowMs()
        _state.update { current ->
            current.copy(
                updatedAtMs = now,
                connectionProblem = false,
                download = TivioDownloadEstimate.next(current.download, current.shownStatus, now),
            )
        }
    }

    private fun setEntryStatus(url: String, status: TivioRequestStatus) {
        _state.update { it.copy(entryStatus = it.entryStatus + (url to status)) }
    }

    private fun ensurePolling() {
        if (closed || !active || pollJob?.isActive == true) return
        val url = statusUrl ?: return
        if (url == haltedFor) return
        val live = _state.value.markers.any { it.pollUrl == url && it.followsLive }
        pollJob = scope.launch { if (live) followLive(url) else pollUntilDone(url) }
    }

    private fun pollInterval(): Long =
        if (_state.value.shownStatus?.state == TivioRequestState.DOWNLOADING) downloadingPollIntervalMs else pollIntervalMs

    private suspend fun pollUntilDone(url: String) {
        while (currentCoroutineContext().isActive) {
            delay(pollInterval())
            if (!poll(url)) return
        }
    }

    /** Keeps the live status open, connecting again after it drops; polls while it is away. */
    private suspend fun followLive(url: String) {
        var retryMs = LIVE_RETRY_MIN_MS
        while (currentCoroutineContext().isActive) {
            if (liveRefused) return pollUntilDone(url)
            when (openLive(url, onOpen = { retryMs = LIVE_RETRY_MIN_MS })) {
                LiveEnd.STOP -> return
                LiveEnd.REFUSED -> {
                    log.i { "Live status refused, polling instead" }
                    liveRefused = true
                }
                LiveEnd.DROPPED -> {
                    if (!waitPolling(url, retryMs)) return
                    retryMs = (retryMs * 2).coerceAtMost(LIVE_RETRY_MAX_MS)
                }
            }
        }
    }

    /** Waits [totalMs] before the live status is opened again, polling at the usual pace meanwhile. */
    private suspend fun waitPolling(url: String, totalMs: Long): Boolean {
        var remaining = totalMs
        while (remaining > 0) {
            val step = minOf(remaining, pollInterval())
            delay(step)
            remaining -= step
            if (remaining > 0 && !poll(url)) return false
        }
        return statusUrl == url && haltedFor != url
    }

    private enum class LiveEnd { STOP, REFUSED, DROPPED }

    private suspend fun openLive(url: String, onOpen: () -> Unit): LiveEnd {
        if (statusUrl != url) return LiveEnd.STOP
        val reader = TivioStatusEventReader()
        var done = false
        var opened = false
        val result = runCatchingUnlessCancelled {
            http.live(
                url = url,
                onOpen = {
                    log.d { "Live status open" }
                    opened = true
                    onOpen()
                },
                onLine = onLine@{ line ->
                    val data = reader.feed(line) ?: return@onLine true
                    // An event that cannot be read is skipped; the next one brings the state again.
                    val status = TivioRequestJson.parseStatus(data) ?: return@onLine true
                    if (statusUrl != url || !handleStatus(status)) {
                        done = true
                        return@onLine false
                    }
                    true
                },
            )
        }
        if (done || statusUrl != url || haltedFor == url) return LiveEnd.STOP
        val status = result.getOrNull()
        return when {
            status == 404 -> {
                log.i { "Status link no longer valid, reloading streams" }
                haltedFor = url
                reloadStreams()
                LiveEnd.STOP
            }
            status == 429 -> LiveEnd.REFUSED
            opened || (status != null && status in 200..299) -> {
                // The server ends a stream after 10 minutes or on restart, and networks drop idle
                // connections: connect again without calling it a problem.
                log.d { "Live status ended" }
                LiveEnd.DROPPED
            }
            else -> {
                log.d { "Live status failed: ${status?.let { "HTTP $it" } ?: result.exceptionOrNull()?.let { it::class.simpleName }}" }
                _state.update { it.copy(connectionProblem = true) }
                LiveEnd.DROPPED
            }
        }
    }

    /** One `GET statusUrl`; false ends polling. */
    private suspend fun poll(url: String): Boolean {
        if (statusUrl != url) return false
        val response = runCatchingUnlessCancelled { http.get(url) }.getOrNull()
        if (statusUrl != url) return false
        if (response == null) {
            // Offline or timed out: say so and try again next round.
            _state.update { it.copy(connectionProblem = true) }
            return true
        }
        if (response.status == 404) {
            log.i { "Status link no longer valid, reloading streams" }
            haltedFor = url
            reloadStreams()
            return false
        }
        val status = response.takeIf { it.status in 200..299 }?.let { TivioRequestJson.parseStatus(it.body) }
        if (status == null) {
            _state.update { it.copy(connectionProblem = true) }
            return true
        }
        return handleStatus(status)
    }

    /** Applies a state from a poll or an event; false when following it ends. */
    private fun handleStatus(status: TivioRequestStatus): Boolean {
        log.d {
            "Status ${status.state}" +
                status.progress?.let { " $it %" }.orEmpty() +
                status.eta?.let { " eta $it" }.orEmpty()
        }
        val holdsRequestLinks = _state.value.markers.any { it.canRequest }
        applyPageStatus(status, holdsRequestLinks)
        markFresh()
        return when (status.state) {
            TivioRequestState.AVAILABLE -> false
            TivioRequestState.REQUESTABLE -> holdsRequestLinks
            else -> true
        }
    }

    private fun applyPageStatus(status: TivioRequestStatus, holdsRequestLinks: Boolean) {
        when (status.state) {
            TivioRequestState.AVAILABLE -> {
                haltedFor = statusUrl
                _state.update { it.copy(pageStatus = status) }
                log.i { "Title is available now" }
                onAvailable()
            }
            TivioRequestState.REQUESTABLE -> {
                if (holdsRequestLinks) {
                    // Requestable again: the buttons of the list come back.
                    _state.update { it.copy(pageStatus = null) }
                } else {
                    // The page only had a status entry; fresh request links come with a new list.
                    haltedFor = statusUrl
                    reloadStreams()
                }
            }
            else -> _state.update { it.copy(pageStatus = status) }
        }
    }

    private fun reloadStreams() {
        haltedFor = statusUrl
        pollJob?.cancel()
        pollJob = null
        onReloadStreams()
    }

    companion object {
        /** The contract allows 10 to 30 seconds; each call also searches the profile's sources. */
        const val DEFAULT_POLL_INTERVAL_MS = 15_000L

        /** While downloading the state changes fastest, so the contract's minimum is used. */
        const val DOWNLOADING_POLL_INTERVAL_MS = 10_000L

        /** A dropped live status is opened again after 2 seconds, then after ever longer waits. */
        const val LIVE_RETRY_MIN_MS = 2_000L
        const val LIVE_RETRY_MAX_MS = 30_000L
    }
}
