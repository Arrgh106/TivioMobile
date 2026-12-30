package com.nuvio.app.features.details

import kotlinx.coroutines.delay

/** Wait before asking again after a Tivio 503 that carries no (usable) `Retry-After`. */
internal const val TIVIO_META_UNAVAILABLE_DEFAULT_WAIT_SECONDS = 5L

/** Shortest wait accepted from `Retry-After` after a 503, so `0` does not retry at once. */
internal const val TIVIO_META_UNAVAILABLE_MIN_WAIT_SECONDS = 1L

/** Longest wait accepted from `Retry-After` after a 503. */
internal const val TIVIO_META_UNAVAILABLE_MAX_WAIT_SECONDS = 30L

/** How long to wait after a Tivio meta 503 that said [retryAfterSeconds]. */
internal fun tivioMetaUnavailableWaitMillis(retryAfterSeconds: Long?): Long =
    (retryAfterSeconds ?: TIVIO_META_UNAVAILABLE_DEFAULT_WAIT_SECONDS)
        .coerceIn(TIVIO_META_UNAVAILABLE_MIN_WAIT_SECONDS, TIVIO_META_UNAVAILABLE_MAX_WAIT_SECONDS) * 1_000L

/**
 * Runs one Tivio meta request ([fetchOnce]); when Tivio answers 503 (TMDB/TVDB failed or were
 * slow, the lookup goes on in the background), waits `Retry-After` ([tivioMetaUnavailableWaitMillis])
 * and asks the same request exactly once more. When that one fails too (other than by a 429), the
 * result is a Failed marked [TivioListLoad.Failed.unavailable]: callers go on as on a 404 (next meta
 * add-on, else "no details") but never keep it as "no meta". A 404, a list, a 429 or any other
 * failure of the first request is returned as it is, without a retry. The wait is a coroutine
 * delay, so cancelling the caller cancels it.
 */
internal suspend fun retryTivioMetaOnceWhenUnavailable(
    pause: suspend (Long) -> Unit = { delay(it) },
    fetchOnce: suspend () -> TivioListLoad,
): TivioListLoad {
    val first = fetchOnce()
    if (first !is TivioListLoad.Failed || !first.unavailable) return first
    pause(tivioMetaUnavailableWaitMillis(first.retryAfterSeconds))
    val second = fetchOnce()
    return if (second is TivioListLoad.Failed && !second.rateLimited && !second.unavailable) {
        second.copy(unavailable = true)
    } else {
        second
    }
}

/**
 * One meta add-on's answer. [tivioFailed]: it was Tivio and it failed (timeout, network, other
 * errors). [tivioNoMeta]: Tivio answered that it has nothing (404, `{"meta":null}`).
 * [tivioUnavailable]: Tivio stayed unavailable (503) after its one retry; treated as a 404 for what
 * is shown, but nothing is cached for it. [tivioRateLimited]: Tivio stayed rate limited (429)
 * after waiting; then no other source replaces it (it is not an outage and not "no meta").
 */
internal class MetaAttempt(
    val meta: MetaDetails?,
    val tivioFailed: Boolean = false,
    val tivioNoMeta: Boolean = false,
    val tivioUnavailable: Boolean = false,
    val tivioRateLimited: Boolean = false,
)

/** The attempt a Tivio [TivioListLoad] makes; [enrich] runs on a loaded list only. */
internal suspend fun TivioListLoad.toMetaAttempt(
    enrich: suspend (MetaDetails) -> MetaDetails = { it },
): MetaAttempt = when (this) {
    is TivioListLoad.Loaded -> MetaAttempt(enrich(meta))
    TivioListLoad.NoList -> MetaAttempt(meta = null, tivioNoMeta = true)
    is TivioListLoad.Failed -> when {
        rateLimited -> MetaAttempt(meta = null, tivioRateLimited = true)
        unavailable -> MetaAttempt(meta = null, tivioUnavailable = true)
        else -> MetaAttempt(meta = null, tivioFailed = true)
    }
}

/**
 * How asking the meta add-ons in order ended: [meta] and the [source] it came from, if any.
 * [cacheable]: neither a Tivio failure nor a Tivio 503 came before, so [meta] (or a later
 * fallback found for the same request) may be cached. [rateLimited]: Tivio stayed rate limited;
 * nothing else was asked. [noDetails]: no add-on had meta, Tivio said it has none (404) or stayed
 * unavailable (503 twice), and nothing else failed: a calm "no details" state.
 */
internal class MetaSourcesOutcome<S>(
    val meta: MetaDetails?,
    val source: S? = null,
    val cacheable: Boolean,
    val rateLimited: Boolean = false,
    val noDetails: Boolean = false,
)

/** Asks [sources] in order with [fetch] until one has meta; see [MetaSourcesOutcome]. */
internal suspend fun <S> firstMetaFromSources(
    sources: List<S>,
    fetch: suspend (S) -> MetaAttempt,
): MetaSourcesOutcome<S> {
    var tivioFailed = false
    var tivioNoMeta = false
    var tivioUnavailable = false
    for (source in sources) {
        val attempt = fetch(source)
        tivioFailed = tivioFailed || attempt.tivioFailed
        tivioNoMeta = tivioNoMeta || attempt.tivioNoMeta
        tivioUnavailable = tivioUnavailable || attempt.tivioUnavailable
        if (attempt.tivioRateLimited) return MetaSourcesOutcome(meta = null, cacheable = false, rateLimited = true)
        val meta = attempt.meta
        if (meta != null) return MetaSourcesOutcome(meta, source, cacheable = !tivioFailed && !tivioUnavailable)
    }
    return MetaSourcesOutcome(
        meta = null,
        cacheable = !tivioFailed && !tivioUnavailable,
        noDetails = (tivioNoMeta || tivioUnavailable) && !tivioFailed,
    )
}
