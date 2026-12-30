package com.nuvio.app.features.addons

import io.ktor.http.fromHttpToGmtDate
import io.ktor.util.date.GMTDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A non-2xx answer from an add-on (or any request made through the add-on HTTP functions).
 *
 * The message never contains the URL (add-on URLs carry the user's key). [retryAfterSeconds] is the
 * parsed `Retry-After` header, if the server sent one. [hasRetryAfterHeader]: a non-blank
 * `Retry-After` header was present, parsable or not (a Tivio 503 with it means "lookup cut off, ask
 * again"; without it a 503 is an ordinary outage). It defaults to whether a value was parsed.
 *
 * It extends [IllegalStateException] because the platform HTTP functions threw that type before, so
 * existing `catch` blocks keep working.
 */
class AddonHttpException(
    val status: Int,
    val retryAfterSeconds: Long?,
    message: String = "HTTP $status",
    val hasRetryAfterHeader: Boolean = retryAfterSeconds != null,
) : IllegalStateException(message) {
    val isRateLimited: Boolean
        get() = status == HTTP_TOO_MANY_REQUESTS
}

internal const val HTTP_TOO_MANY_REQUESTS = 429

/** Wait used when a 429 carries no (usable) `Retry-After`. */
internal const val ADDON_RATE_LIMIT_DEFAULT_WAIT_SECONDS = 2L

/** Longest single wait we accept from `Retry-After`. */
internal const val ADDON_RATE_LIMIT_MAX_WAIT_SECONDS = 30L

/** Total attempts (first try included) before a 429 is handed to the caller. */
internal const val ADDON_RATE_LIMIT_MAX_ATTEMPTS = 4

/** Shortest wait between attempts, so `Retry-After: 0` does not turn into a tight loop. */
private const val ADDON_RATE_LIMIT_MIN_WAIT_MS = 500L

/**
 * Spacing between requests that were held back by a cooldown: when the cooldown ends they leave one
 * by one, [ADDON_RATE_LIMIT_WAITER_SPACING_MS] apart, so a queue does not hit the add-on again in
 * the same instant and trigger the next 429 right away.
 */
internal const val ADDON_RATE_LIMIT_WAITER_SPACING_MS = 250L

/**
 * Longest time one rate-limited request may take in total (all attempts plus every cooldown wait,
 * including waits caused by other requests to the same add-on). Past it the request fails with a 429
 * instead of waiting on and on.
 */
internal const val ADDON_RATE_LIMIT_OVERALL_DEADLINE_MS = 50_000L

/**
 * Parses a `Retry-After` header (delta seconds or an HTTP date) into whole seconds, rounded up.
 * Returns null for a missing or unparsable header.
 */
internal fun parseAddonRetryAfterSeconds(
    header: String?,
    nowEpochMs: Long = GMTDate().timestamp,
): Long? {
    val value = header?.trim().orEmpty()
    if (value.isEmpty()) return null
    value.toLongOrNull()?.let { return it.coerceAtLeast(0L) }
    val dateMillis = runCatching { value.fromHttpToGmtDate().timestamp }.getOrNull() ?: return null
    val millis = (dateMillis - nowEpochMs).coerceAtLeast(0L)
    return (millis + 999L) / 1_000L
}

/** Reads `Retry-After` from a header map with any key casing. */
internal fun Map<String, String>.addonRetryAfterSeconds(nowEpochMs: Long = GMTDate().timestamp): Long? =
    entries.firstOrNull { (key, _) -> key.equals("Retry-After", ignoreCase = true) }
        ?.value
        ?.let { parseAddonRetryAfterSeconds(it, nowEpochMs) }

/** The [AddonHttpException] for a non-2xx raw response, or null for a 2xx one. */
fun RawHttpResponse.toAddonHttpExceptionOrNull(): AddonHttpException? =
    if (status in 200..299) {
        null
    } else {
        AddonHttpException(
            status = status,
            retryAfterSeconds = headers.addonRetryAfterSeconds(),
            hasRetryAfterHeader = headers.entries.any { (key, value) ->
                key.equals("Retry-After", ignoreCase = true) && value.isNotBlank()
            },
        )
    }

/** How long to wait before retrying a 429 that said [retryAfterSeconds]. */
internal fun addonRateLimitWaitMillis(retryAfterSeconds: Long?): Long {
    val seconds = (retryAfterSeconds ?: ADDON_RATE_LIMIT_DEFAULT_WAIT_SECONDS)
        .coerceIn(0L, ADDON_RATE_LIMIT_MAX_WAIT_SECONDS)
    return (seconds * 1_000L).coerceAtLeast(ADDON_RATE_LIMIT_MIN_WAIT_MS)
}

/**
 * Whether [error] on attempt number [attempt] (1-based) should be retried after a rate-limit wait.
 * Only 429 is retried; every other failure goes straight to the caller.
 */
internal fun shouldRetryAddonRateLimit(
    error: Throwable,
    attempt: Int,
    maxAttempts: Int = ADDON_RATE_LIMIT_MAX_ATTEMPTS,
): Boolean =
    error is AddonHttpException && error.isRateLimited && attempt < maxAttempts

/** `scheme://host[:port]` of [url], lower-cased; the key of the per-add-on-host gate. */
internal fun addonRateLimitKey(url: String): String {
    val schemeEnd = url.indexOf("://")
    if (schemeEnd < 0) return url.substringBefore('/').lowercase()
    val afterScheme = url.substring(schemeEnd + 3)
    val authority = afterScheme.takeWhile { it != '/' && it != '?' && it != '#' }
        .substringAfterLast('@')
    return (url.substring(0, schemeEnd) + "://" + authority).lowercase()
}

private val rateLimitedAddonResources = setOf("catalog", "meta", "subtitles")
private val knownAddonResources = rateLimitedAddonResources + setOf("stream", "addon_catalog")

/**
 * Whether [url] is an add-on `catalog`, `meta` or `subtitles` request – the resources an add-on may
 * rate-limit. Streams and manifests are never gated (Tivio never limits them).
 *
 * Stremio resource URLs end in `/{resource}/{type}/{id}.json` or `/{resource}/{type}/{id}/{extra}.json`.
 */
internal fun isAddonRateLimitedResourceUrl(url: String): Boolean {
    val path = url.substringBefore('#').substringBefore('?')
    val segments = path.substringAfter("://", path).split('/').drop(1).filter { it.isNotEmpty() }
    if (segments.size < 3 || !segments.last().endsWith(".json")) return false
    val shortForm = segments[segments.size - 3]
    if (shortForm in knownAddonResources) return shortForm in rateLimitedAddonResources
    if (segments.size < 4) return false
    return segments[segments.size - 4] in rateLimitedAddonResources
}

/**
 * A cooldown per add-on host: while one request waits out a 429, the other requests to the same
 * host wait as well instead of hammering the server.
 *
 * Requests that have to wait each reserve their own departure slot: the first leaves when the
 * cooldown ends, every following one [slotSpacingMillis] later. A new 429 during the queue extends
 * the cooldown and the affected requests reserve a new slot after it.
 */
internal class AddonRateLimitGate(
    private val currentTimeMillis: () -> Long = { GMTDate().timestamp },
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val slotSpacingMillis: Long = ADDON_RATE_LIMIT_WAITER_SPACING_MS,
) {
    private val mutex = Mutex()
    private val cooldownUntilByKey = mutableMapOf<String, Long>()
    private val lastSlotByKey = mutableMapOf<String, Long>()

    fun nowMillis(): Long = currentTimeMillis()

    suspend fun record(key: String, waitMillis: Long) {
        val candidate = currentTimeMillis() + waitMillis.coerceAtLeast(0L)
        mutex.withLock {
            val current = cooldownUntilByKey[key] ?: 0L
            if (candidate > current) cooldownUntilByKey[key] = candidate
        }
    }

    suspend fun cooldownRemainingMillis(key: String): Long {
        val now = currentTimeMillis()
        return mutex.withLock {
            val until = cooldownUntilByKey[key] ?: return@withLock 0L
            if (until <= now) {
                cooldownUntilByKey.remove(key)
                0L
            } else {
                until - now
            }
        }
    }

    /**
     * Suspends while [key] is cooling down or earlier waiters still hold their departure slots.
     * Throws [AddonHttpException] (429) when the reserved slot lies after [deadlineMillis]; no slot
     * is reserved in that case.
     */
    suspend fun awaitPermission(key: String, deadlineMillis: Long = Long.MAX_VALUE) {
        var reservedSlot: Long? = null
        while (true) {
            val now = currentTimeMillis()
            val wait = mutex.withLock {
                val until = cooldownUntilByKey[key] ?: 0L
                val lastSlot = lastSlotByKey[key] ?: Long.MIN_VALUE
                val slot = reservedSlot
                when {
                    // Our slot has come and no new cooldown started after it.
                    slot != null && until <= slot -> 0L
                    // Nothing active and nobody queued: go right away.
                    slot == null && until <= now && lastSlot <= now -> {
                        cooldownUntilByKey.remove(key)
                        lastSlotByKey.remove(key)
                        0L
                    }
                    else -> {
                        val afterQueue = if (lastSlot == Long.MIN_VALUE) now else lastSlot + slotSpacingMillis
                        val newSlot = maxOf(until, afterQueue, now)
                        if (newSlot > deadlineMillis) {
                            throw AddonHttpException(
                                status = HTTP_TOO_MANY_REQUESTS,
                                retryAfterSeconds = (newSlot - now + 999L) / 1_000L,
                            )
                        }
                        lastSlotByKey[key] = newSlot
                        reservedSlot = newSlot
                        newSlot - now
                    }
                }
            }
            if (wait <= 0L) return
            pause(wait)
        }
    }
}

internal object AddonRateLimit {
    internal var gate = AddonRateLimitGate()

    private const val DEFAULT_GATE_KEY = "addon:default"

    suspend fun <T> run(
        gateKey: String?,
        maxAttempts: Int,
        overallDeadlineMs: Long = ADDON_RATE_LIMIT_OVERALL_DEADLINE_MS,
        block: suspend () -> T,
    ): T {
        val key = gateKey?.takeIf { it.isNotBlank() } ?: DEFAULT_GATE_KEY
        val activeGate = gate
        val deadline = activeGate.nowMillis() + overallDeadlineMs.coerceAtLeast(0L)
        var attempt = 1
        while (true) {
            activeGate.awaitPermission(key, deadline)
            try {
                return block()
            } catch (error: AddonHttpException) {
                if (!shouldRetryAddonRateLimit(error, attempt, maxAttempts)) throw error
                val waitMillis = addonRateLimitWaitMillis(error.retryAfterSeconds)
                activeGate.record(key, waitMillis)
                // The wait alone already overruns the overall budget: hand the 429 over now.
                if (activeGate.nowMillis() + waitMillis > deadline) throw error
                attempt++
            }
        }
    }
}

/**
 * Runs [block] (an add-on `catalog`, `meta` or `subtitles` request) and, when it throws an
 * [AddonHttpException] with status 429, waits `Retry-After` seconds (default 2 s, at most 30 s) and
 * tries again, up to [ADDON_RATE_LIMIT_MAX_ATTEMPTS] attempts in total and at most
 * [ADDON_RATE_LIMIT_OVERALL_DEADLINE_MS] overall (cooldown waits caused by other requests included).
 * While a wait is active, every other request through this helper with the same [gateKey] waits as
 * well; after the cooldown the waiting requests leave one by one, [ADDON_RATE_LIMIT_WAITER_SPACING_MS]
 * apart.
 *
 * [gateKey] should be [addonRateLimitKey] of the request URL (pass the URL through that function, or
 * use the overload taking a URL); null uses one shared gate.
 *
 * The last 429 is rethrown as [AddonHttpException]: callers must treat it as "try again later",
 * never as "no meta" and never cache it. Never wrap stream requests in this.
 * Cancellation of the calling coroutine cancels the wait.
 */
suspend fun <T> withAddonRateLimitRetry(
    gateKey: String? = null,
    block: suspend () -> T,
): T = AddonRateLimit.run(gateKey, ADDON_RATE_LIMIT_MAX_ATTEMPTS, block = block)

/** [withAddonRateLimitRetry] gated on the host of [url]. */
suspend fun <T> withAddonRateLimitRetryForUrl(
    url: String,
    block: suspend () -> T,
): T = withAddonRateLimitRetry(addonRateLimitKey(url), block)
