package com.nuvio.app.features.streams

import com.nuvio.app.features.addons.AddonHttpException
import kotlinx.coroutines.delay

/** HTTP status Tivio answers a `stream` request with when a lookup was cut off (see the app contract). */
private const val STREAM_HTTP_SERVICE_UNAVAILABLE = 503

/** Wait before asking again after a 503 that carries no (usable) `Retry-After`. */
internal const val TIVIO_RETRY_AFTER_DEFAULT_WAIT_SECONDS = 5L

/** Shortest wait accepted from `Retry-After` after a 503, so `0` does not retry at once. */
internal const val TIVIO_RETRY_AFTER_MIN_WAIT_SECONDS = 1L

/** Longest wait accepted from `Retry-After` after a 503. */
internal const val TIVIO_RETRY_AFTER_MAX_WAIT_SECONDS = 30L

/**
 * How long to wait after a Tivio 503 that said [retryAfterSeconds]: the header value clamped to
 * 1–30 s, 5 s when it was missing or unparsable. Same rule as the meta endpoint's
 * `tivioMetaUnavailableWaitMillis` (features/details/TivioMetaUnavailable.kt).
 */
internal fun tivioRetryAfterWaitMillis(retryAfterSeconds: Long?): Long =
    (retryAfterSeconds ?: TIVIO_RETRY_AFTER_DEFAULT_WAIT_SECONDS)
        .coerceIn(TIVIO_RETRY_AFTER_MIN_WAIT_SECONDS, TIVIO_RETRY_AFTER_MAX_WAIT_SECONDS) * 1_000L

/** A 503 that carries a `Retry-After` header (parsable or not): Tivio's "lookup cut off, ask again". */
private val Throwable.isTivioLookupCutOff: Boolean
    get() = this is AddonHttpException && status == STREAM_HTTP_SERVICE_UNAVAILABLE && hasRetryAfterHeader

/**
 * Runs one add-on `stream` request ([fetchOnce], which returns the parsed streams or throws). When it
 * answers 503 with a `Retry-After` header (Tivio: the list would be empty and a lookup was cut off by
 * a time limit, or the database was briefly unreadable; the lookup goes on in the background), waits
 * `Retry-After` ([tivioRetryAfterWaitMillis]; 5 s when the value is unparsable) and asks the same
 * request exactly once more. Same rule as the meta endpoint (`classifyTivioMetaResponse`).
 *
 * - The retry's streams are returned as they are (an empty list included).
 * - A 503 with `Retry-After` on the retry too gives an empty list ([onStillUnavailable] is called):
 *   the caller shows "no streams", like for `200 {"streams": []}`. Nothing remembers it, so the
 *   next search asks again.
 * - Any other failure of the retry is thrown as a normal fetch failure.
 * - A first answer other than such a 503 (streams, an empty list, a 503 without `Retry-After`,
 *   which is an ordinary outage, or any other failure) is returned or thrown at once, without a
 *   wait or a retry.
 *
 * The wait is a coroutine delay ([pause]), so cancelling the caller cancels it and the retry.
 */
internal suspend fun <T> fetchStreamsRetryingOnceWhenUnavailable(
    // Nullable instead of a default suspend lambda: a default suspend lambda on this generic
    // suspend function crashes the Kotlin/JVM backend (AddContinuationLowering).
    pause: (suspend (Long) -> Unit)? = null,
    onRetry: (waitMillis: Long) -> Unit = {},
    onStillUnavailable: () -> Unit = {},
    fetchOnce: suspend () -> List<T>,
): List<T> {
    // Kept as a plain statement: a `return` inside a `try` used as an expression crashes the
    // Kotlin/JVM backend's suspend lowering here.
    var firstFailure: AddonHttpException? = null
    var firstResult: List<T>? = null
    try {
        firstResult = fetchOnce()
    } catch (error: AddonHttpException) {
        if (!error.isTivioLookupCutOff) throw error
        firstFailure = error
    }
    if (firstFailure == null) return firstResult.orEmpty()
    val waitMillis = tivioRetryAfterWaitMillis(firstFailure.retryAfterSeconds)
    onRetry(waitMillis)
    if (pause != null) pause(waitMillis) else delay(waitMillis)
    return try {
        fetchOnce()
    } catch (error: AddonHttpException) {
        if (!error.isTivioLookupCutOff) throw error
        onStillUnavailable()
        emptyList()
    }
}