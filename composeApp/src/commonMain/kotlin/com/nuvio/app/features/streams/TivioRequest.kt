package com.nuvio.app.features.streams

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Instant

/**
 * Request entries of the Tivio add-on: a movie or episode that none of the profile's sources has
 * can be requested in Radarr/Sonarr straight from the stream list. The contract is
 * `docs/app-request-contract.md` in the Tivio backend repository.
 *
 * An entry belongs to it only through `behaviorHints.tivioRequest`. Such an entry is never played:
 * its `url` is a fallback clip for apps without this contract and is dropped while parsing.
 */
object TivioRequestState {
    const val REQUESTABLE = "requestable"
    const val REQUESTED = "requested"
    const val DOWNLOADING = "downloading"
    const val IMPORTING = "importing"
    const val WAITING_RELEASE = "waiting_release"
    const val AVAILABLE_SOON = "available_soon"
    const val AVAILABLE = "available"
    const val ERROR = "error"
    const val RATE_LIMITED = "rate_limited"
}

/** A state with its ready-made label, as in a marker or in a `statusUrl`/`requestUrl` answer. */
data class TivioRequestStatus(
    val state: String,
    /** Display text in the profile's language. Blank only for a local network failure. */
    val label: String,
    val progress: Int? = null,
    /** Expected end of the download, ISO 8601 in UTC. */
    val eta: String? = null,
    /** Release day, `YYYY-MM-DD`. */
    val availableFrom: String? = null,
)

data class TivioRequestMarker(
    val version: Int,
    /** `movie`, `episode` or `season` (older backends: `series`); kept as given, unknown kinds work alike. */
    val kind: String,
    val status: TivioRequestStatus,
    val requestUrl: String? = null,
    val statusUrl: String? = null,
    /** `statusUrl` also answers as a live event stream (Server-Sent Events). */
    val live: Boolean = false,
) {
    val isKnownVersion: Boolean
        get() = version == SUPPORTED_VERSION

    /** Only a known `requestable` marker with a request link is a button; anything else is a status. */
    val canRequest: Boolean
        get() = isKnownVersion && status.state == TivioRequestState.REQUESTABLE && !requestUrl.isNullOrBlank()

    /** The link polled for the page's state; markers of a newer contract version are shown only. */
    val pollUrl: String?
        get() = statusUrl?.takeIf { isKnownVersion && it.isNotBlank() }

    /** Whether [pollUrl] can be followed live instead of polled. */
    val followsLive: Boolean
        get() = live && pollUrl != null

    companion object {
        const val SUPPORTED_VERSION = 1
    }
}

internal object TivioRequestJson {
    private val json = Json { ignoreUnknownKeys = true }

    /** Reads `behaviorHints.tivioRequest`. [fallbackLabel] is used only if the marker has no label. */
    fun parseMarker(marker: JsonObject, fallbackLabel: String?): TivioRequestMarker =
        TivioRequestMarker(
            version = marker.int("version") ?: -1,
            kind = marker.string("kind").orEmpty(),
            status = marker.toStatus(fallbackLabel),
            requestUrl = marker.string("requestUrl")?.trim()?.takeIf { it.isNotEmpty() },
            statusUrl = marker.string("statusUrl")?.trim()?.takeIf { it.isNotEmpty() },
            live = runCatching { marker["live"]?.jsonPrimitive?.booleanOrNull }.getOrNull() == true,
        )

    /** Reads the answer of `GET statusUrl` or `POST requestUrl`; null if it is not such an answer. */
    fun parseStatus(body: String): TivioRequestStatus? =
        runCatching { json.parseToJsonElement(body).jsonObject }
            .getOrNull()
            ?.takeIf { it.string("state") != null }
            ?.toStatus(fallbackLabel = null)

    private fun JsonObject.toStatus(fallbackLabel: String?): TivioRequestStatus {
        val state = string("state").orEmpty()
        return TivioRequestStatus(
            state = state,
            label = string("label")?.takeIf { it.isNotBlank() }
                ?: fallbackLabel?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                ?: state,
            progress = int("progress")?.coerceIn(0, 100),
            eta = string("eta")?.takeIf { it.isNotBlank() },
            availableFrom = string("availableFrom")?.takeIf { it.isNotBlank() },
        )
    }

    private fun JsonObject.string(name: String): String? =
        runCatching { this[name]?.jsonPrimitive?.contentOrNull }.getOrNull()

    private fun JsonObject.int(name: String): Int? =
        runCatching {
            this[name]?.jsonPrimitive?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
        }.getOrNull()
}

/** How one marked entry is shown right now. */
data class TivioRequestEntryDisplay(
    val status: TivioRequestStatus,
    /** A button that sends `POST requestUrl` when tapped. */
    val tappable: Boolean,
    /** The request is being sent. */
    val busy: Boolean,
)

/** What the page knows beyond the stream list: answers of `POST requestUrl` and `GET statusUrl`. */
data class TivioRequestPageState(
    /** The marked entries of the stream list, in list order. */
    val markers: List<TivioRequestMarker> = emptyList(),
    /** The page's latest state from polling or a successful request; it replaces every entry. */
    val pageStatus: TivioRequestStatus? = null,
    /** Failed or refused requests (`error`, `rate_limited`), by request link. */
    val entryStatus: Map<String, TivioRequestStatus> = emptyMap(),
    /** The request link whose `POST` is running; every button is locked meanwhile. */
    val pendingRequestUrl: String? = null,
    /** When the shown state was last confirmed (list load or answer), epoch milliseconds. */
    val updatedAtMs: Long? = null,
    /** The last status poll failed; polling goes on. */
    val connectionProblem: Boolean = false,
    /** Follows a running download so its progress can move on between polls. */
    val download: TivioDownloadEstimate? = null,
) {
    /** The state the page shows as a whole: the latest answer, else the first entry of the list. */
    val shownStatus: TivioRequestStatus?
        get() = pageStatus?.takeIf { it.state != TivioRequestState.REQUESTABLE } ?: markers.firstOrNull()?.status

    /** Null hides the entry: once the page has one state, only the first entry shows it. */
    fun displayFor(marker: TivioRequestMarker): TivioRequestEntryDisplay? {
        val requestUrl = marker.requestUrl?.takeIf { marker.canRequest }
        if (requestUrl != null && requestUrl == pendingRequestUrl) {
            return TivioRequestEntryDisplay(marker.status, tappable = false, busy = true)
        }
        val page = pageStatus
        if (page != null && page.state != TivioRequestState.REQUESTABLE) {
            return if (markers.firstOrNull() == marker) {
                TivioRequestEntryDisplay(page, tappable = false, busy = false)
            } else {
                null
            }
        }
        val idle = pendingRequestUrl == null
        requestUrl?.let(entryStatus::get)?.let { refused ->
            // After an error the user may try again; too many requests stay refused for a while.
            return TivioRequestEntryDisplay(
                status = refused,
                tappable = idle && refused.state == TivioRequestState.ERROR,
                busy = false,
            )
        }
        return TivioRequestEntryDisplay(marker.status, tappable = idle && marker.canRequest, busy = false)
    }
}

/**
 * A download's last known progress and speed. Polls come every 10 seconds and the backend keeps a
 * state for up to 15 more, so the shown progress is carried forward in between: from `eta` when
 * the backend knows it, otherwise from the speed between two answers.
 */
data class TivioDownloadEstimate(
    val progress: Int,
    val sampledAtMs: Long,
    /** Percent per second, when known. */
    val percentPerSecond: Double? = null,
    val etaMs: Long? = null,
) {
    /** Progress at [nowMs], never below the last answer and never 100 before the backend says so. */
    fun progressAt(nowMs: Long): Double {
        val rate = effectiveRate() ?: return progress.toDouble()
        // A download that stops moving must not look busy forever: carry forward one minute at most.
        val elapsedSeconds = (nowMs - sampledAtMs).coerceIn(0, MAX_CARRY_FORWARD_MS) / 1000.0
        return (progress + rate * elapsedSeconds).coerceAtMost(MAX_ESTIMATED_PROGRESS).coerceAtLeast(progress.toDouble())
    }

    /** Seconds left at [nowMs]; null when unknown or already due. */
    fun remainingSecondsAt(nowMs: Long): Long? {
        val fromEta = etaMs?.let { (it - nowMs) / 1000 }
        if (fromEta != null) return fromEta.takeIf { it > 0 }
        val rate = percentPerSecond?.takeIf { it > 0 } ?: return null
        return ((100.0 - progressAt(nowMs)) / rate).toLong().takeIf { it > 0 }
    }

    private fun effectiveRate(): Double? {
        val fromEta = etaMs?.takeIf { it > sampledAtMs }?.let { (100.0 - progress) * 1000.0 / (it - sampledAtMs) }
        return (fromEta ?: percentPerSecond)?.takeIf { it > 0 && it.isFinite() }
    }

    companion object {
        const val MAX_ESTIMATED_PROGRESS = 99.0
        const val MAX_CARRY_FORWARD_MS = 60_000L

        /** The estimate after [status] arrived at [nowMs]; null when nothing is downloading. */
        fun next(previous: TivioDownloadEstimate?, status: TivioRequestStatus?, nowMs: Long): TivioDownloadEstimate? {
            val progress = status?.progress?.takeIf { status.state == TivioRequestState.DOWNLOADING } ?: return null
            val eta = status.eta?.let { runCatching { Instant.parse(it).toEpochMilliseconds() }.getOrNull() }
            if (previous != null && previous.progress == progress && previous.etaMs == eta) {
                // The same answer again (the backend keeps it for a while): keep the earlier timing.
                return previous
            }
            val measured = previous
                ?.takeIf { progress > it.progress && nowMs > it.sampledAtMs }
                ?.let { (progress - it.progress) * 1000.0 / (nowMs - it.sampledAtMs) }
                ?: previous?.percentPerSecond?.takeIf { previous.progress <= progress }
            return TivioDownloadEstimate(progress, nowMs, measured, eta)
        }
    }
}

/**
 * Reads a Server-Sent Events stream line by line, as the live status sends it. Only `status`
 * events count; comments (`: ping`) and other events are skipped.
 */
internal class TivioStatusEventReader {
    private var event: String? = null
    private val data = StringBuilder()
    private var hasData = false

    /** Takes one line without its line break; returns the `data` of a `status` event it completes. */
    fun feed(line: String): String? {
        if (line.isEmpty()) return dispatch()
        if (line.startsWith(":")) return null
        val colon = line.indexOf(':')
        val field = if (colon < 0) line else line.substring(0, colon)
        val value = if (colon < 0) "" else line.substring(colon + 1).removePrefix(" ")
        when (field) {
            "event" -> event = value
            "data" -> {
                if (hasData) data.append('\n')
                data.append(value)
                hasData = true
            }
        }
        return null
    }

    private fun dispatch(): String? {
        val result = data.toString().takeIf { hasData && event == STATUS_EVENT }
        event = null
        data.clear()
        hasData = false
        return result
    }

    private companion object {
        const val STATUS_EVENT = "status"
    }
}
