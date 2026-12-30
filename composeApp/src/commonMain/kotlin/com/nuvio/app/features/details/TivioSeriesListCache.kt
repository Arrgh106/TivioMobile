package com.nuvio.app.features.details

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.time.TimeSource

/** How loading a series' Tivio episode list ended. */
sealed interface TivioListLoad {
    /** Tivio sent its list. */
    class Loaded(val meta: MetaDetails) : TivioListLoad

    /** Tivio has no list for the item (404, `{"meta":null}`) or is not installed. */
    data object NoList : TivioListLoad

    /**
     * Tivio did not answer usefully (timeout, network, 5xx, unreadable body, or still backing off
     * after such a failure). It may well have a list, so callers must not act as if it had none.
     * [reason] never contains a URL. [rateLimited]: Tivio kept answering 429 after waiting; that is
     * no outage (no backoff) and no "no list", so nothing replaces it and nothing is cached.
     * [unavailable]: Tivio answered 503 (its TMDB/TVDB lookup failed or is still running), with
     * [retryAfterSeconds] from `Retry-After`; see [retryTivioMetaOnceWhenUnavailable]. Never cached.
     */
    data class Failed(
        val reason: String,
        val rateLimited: Boolean = false,
        val unavailable: Boolean = false,
        val retryAfterSeconds: Long? = null,
    ) : TivioListLoad
}

/** The list when it loaded, else null (no list or failed). */
val TivioListLoad.listOrNull: MetaDetails?
    get() = (this as? TivioListLoad.Loaded)?.meta

/** How long a failure of the Tivio add-on keeps further Tivio requests from being sent. */
internal const val TIVIO_FAILURE_BACKOFF_MS = 60_000L

/** How long a Tivio list (or the knowledge that there is none) is reused for trackers. */
internal const val TIVIO_SERIES_LIST_TTL_MS = 10L * 60L * 1_000L

/** A kept list younger than this is not loaded again just because it lacks an episode. */
internal const val TIVIO_SERIES_LIST_REFRESH_MIN_AGE_MS = 60_000L

private val tivioClockOrigin = TimeSource.Monotonic.markNow()

/** Milliseconds on a monotonic clock, for the Tivio cache and backoff. */
internal fun tivioMonotonicNowMs(): Long = tivioClockOrigin.elapsedNow().inWholeMilliseconds

/**
 * Tivio series lists for trackers by series id, each kept for [ttlMs]. A null list means Tivio
 * has none. Failures are never stored here.
 */
internal class TivioSeriesListCache(
    private val ttlMs: Long = TIVIO_SERIES_LIST_TTL_MS,
    private val nowMs: () -> Long = ::tivioMonotonicNowMs,
) {
    private class Entry(val list: MetaDetails?, val storedAtMs: Long)

    private val lock = SynchronizedObject()
    private val entries = mutableMapOf<String, Entry>()

    /** The stored answer for [id] while it is fresh: Loaded or NoList; null when unknown or expired. */
    fun get(id: String): TivioListLoad? = synchronized(lock) {
        val entry = entries[id] ?: return@synchronized null
        if (nowMs() - entry.storedAtMs >= ttlMs) {
            entries.remove(id)
            return@synchronized null
        }
        entry.list?.let(TivioListLoad::Loaded) ?: TivioListLoad.NoList
    }

    /** Stores [load] for [id]; a failure is not stored and leaves an earlier answer in place. */
    fun put(id: String, load: TivioListLoad) {
        val list = when (load) {
            is TivioListLoad.Loaded -> load.meta
            TivioListLoad.NoList -> null
            is TivioListLoad.Failed -> return
        }
        synchronized(lock) { entries[id] = Entry(list, nowMs()) }
    }

    /**
     * Drops the entry for [id] unless it was stored less than [minAgeMs] ago, so that repeated
     * lookups of an episode the list really lacks do not each ask Tivio again.
     */
    fun invalidate(id: String, minAgeMs: Long = 0L) {
        synchronized(lock) {
            val entry = entries[id] ?: return@synchronized
            if (nowMs() - entry.storedAtMs >= minAgeMs) entries.remove(id)
        }
    }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }
}

/**
 * Remembers when the Tivio add-on last failed, so that while it is down requests are not sent
 * (and waited for) again and again: for [windowMs] after a failure every Tivio request is
 * treated as failed without asking. Any real answer from Tivio (a list or a 404) ends it.
 */
internal class TivioFailureBackoff(
    private val windowMs: Long = TIVIO_FAILURE_BACKOFF_MS,
    private val nowMs: () -> Long = ::tivioMonotonicNowMs,
) {
    private val lock = SynchronizedObject()
    private var failedAtMs: Long? = null

    /** Whether a Tivio request should be skipped now because Tivio failed less than [windowMs] ago. */
    fun isBackingOff(): Boolean = synchronized(lock) {
        val failedAt = failedAtMs ?: return@synchronized false
        if (nowMs() - failedAt < windowMs) return@synchronized true
        failedAtMs = null
        false
    }

    fun recordFailure() {
        synchronized(lock) { failedAtMs = nowMs() }
    }

    fun recordAnswer() {
        synchronized(lock) { failedAtMs = null }
    }

    fun clear() = recordAnswer()
}
