package com.nuvio.app.features.details

import com.nuvio.app.features.streams.redactedForLogs
import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.AddonHttpException
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.addons.fetchAddonResponseText
import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.core.network.API_RESPONSE_MAX_BYTES
import com.nuvio.app.features.addons.inMetaPriorityOrder
import com.nuvio.app.features.addons.isTivio
import com.nuvio.app.core.poster.withCustomPosterUrls
import com.nuvio.app.features.addons.supportsResource
import com.nuvio.app.features.addons.HTTP_TOO_MANY_REQUESTS
import com.nuvio.app.features.addons.addonRetryAfterSeconds
import com.nuvio.app.features.addons.withAddonRateLimitRetryForUrl
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.filterReleasedItems
import com.nuvio.app.features.mdblist.MdbListMetadataService
import com.nuvio.app.features.mdblist.MdbListSettingsRepository
import com.nuvio.app.features.tmdb.TmdbMetadataService
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.trakt.TraktAuthRepository
import com.nuvio.app.features.trakt.TraktConnectionMode
import com.nuvio.app.features.trakt.TraktRelatedRepository
import com.nuvio.app.features.trakt.MoreLikeThisSourcePreference
import com.nuvio.app.features.tracking.TrackingSettingsRepository
import com.nuvio.app.features.trakt.shouldUseTraktMoreLikeThis
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

/**
 * How long the Tivio add-on gets to answer a meta request before other sources are used. Above
 * Tivio's own 4 s limit after which it answers 503, so that answer arrives instead of a timeout.
 */
internal const val TIVIO_META_FETCH_TIMEOUT_MS = 7_000L

/** What a meta request to the Tivio add-on came back with. */
internal sealed interface TivioMetaResponse {
    data class Payload(val body: String) : TivioMetaResponse

    /** HTTP 404: Tivio has no list for this series (per contract), so other sources apply. */
    data object NoList : TivioMetaResponse

    /** Any other failure: Tivio may well have a list, so what replaces it is only temporary. */
    data class Failed(val reason: String) : TivioMetaResponse

    /**
     * HTTP 429: the add-on key's request budget is used up for now. Not an outage and not "no
     * meta": wait `Retry-After` and ask again; never fall back or cache anything for it.
     */
    data object RateLimited : TivioMetaResponse

    /**
     * HTTP 503 with `Retry-After`: TMDB/TVDB failed or were too slow and Tivio has no last good
     * answer; its lookup goes on. Not "no meta": wait [retryAfterSeconds] (null when the header
     * could not be parsed) and ask once more (see [retryTivioMetaOnceWhenUnavailable]). A 503
     * without the header is not Tivio's answer (e.g. a proxy before a stopped Tivio): [Failed].
     */
    data class Unavailable(val retryAfterSeconds: Long?) : TivioMetaResponse
}

internal const val HTTP_SERVICE_UNAVAILABLE = 503

/**
 * Sorts a Tivio meta response by its HTTP status and body; [reason]s never contain the URL.
 * `{"meta":null}` with HTTP 200 is how Stremio add-ons commonly say "not found": no list, like a 404.
 */
internal fun classifyTivioMetaResponse(
    status: Int,
    body: String,
    headers: Map<String, String> = emptyMap(),
): TivioMetaResponse = when {
    status == 404 -> TivioMetaResponse.NoList
    status == HTTP_TOO_MANY_REQUESTS -> TivioMetaResponse.RateLimited
    status == HTTP_SERVICE_UNAVAILABLE && headers.hasRetryAfterHeader() ->
        TivioMetaResponse.Unavailable(headers.addonRetryAfterSeconds())
    status !in 200..299 -> TivioMetaResponse.Failed("HTTP $status")
    body.isBlank() -> TivioMetaResponse.Failed("empty response")
    body.endsWith(TRUNCATED_BODY_MARKER) -> TivioMetaResponse.Failed("response too large")
    isNullMetaBody(body) -> TivioMetaResponse.NoList
    else -> TivioMetaResponse.Payload(body)
}

/** Whether [body] is a JSON object whose `meta` is explicitly null. Only short bodies are checked. */
private fun isNullMetaBody(body: String): Boolean {
    if (body.length > NULL_META_BODY_MAX_LENGTH || !body.contains("null")) return false
    val root = try {
        Json.parseToJsonElement(body) as? JsonObject
    } catch (error: Exception) {
        null
    } ?: return false
    return root["meta"] is JsonNull
}

private const val NULL_META_BODY_MAX_LENGTH = 1_024

/** Whether a non-blank `Retry-After` header (any key casing) is present, parsable or not. */
private fun Map<String, String>.hasRetryAfterHeader(): Boolean =
    entries.any { (key, value) -> key.equals("Retry-After", ignoreCase = true) && value.isNotBlank() }

/**
 * Whether a failed Tivio answer means the add-on itself is unavailable, not just this title.
 * 429 is not: it is a request budget (wait and retry), so it never starts the failure backoff.
 * Nor is a 503 with `Retry-After` ([hasRetryAfter]): that is Tivio itself answering that one
 * title's lookup is still running, and a backoff would skip the retry and every other title. A
 * 503 without it (e.g. from a proxy in front of a stopped Tivio) still counts as an outage.
 */
internal fun isTivioServiceFailureStatus(status: Int, hasRetryAfter: Boolean = false): Boolean =
    status >= 500 && !(status == HTTP_SERVICE_UNAVAILABLE && hasRetryAfter)


/** Why a Tivio request was not sent: Tivio failed less than [TIVIO_FAILURE_BACKOFF_MS] ago. */
private const val TIVIO_BACKOFF_REASON = "backing off after a recent failure"

/** What `httpRequestRaw` appends to a body cut at its size limit. */
private const val TRUNCATED_BODY_MARKER = "\n...[truncated]"

object MetaDetailsRepository {
    private data class CachedMetaEntry(
        val baseMeta: MetaDetails,
        val metaScreenMeta: MetaDetails? = null,
        val metaScreenSettingsFingerprint: String? = null,
    )

    private val log = Logger.withTag("MetaDetailsRepo")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _uiState = MutableStateFlow(MetaDetailsUiState())
    val uiState: StateFlow<MetaDetailsUiState> = _uiState.asStateFlow()
    private var activeRequestKey: String? = null
    private val cachedMetaByRequestKey = mutableMapOf<String, CachedMetaEntry>()

    /** Request keys shown from other sources because Tivio failed: the next load asks Tivio again. */
    private val requestKeysToRetryTivio = mutableSetOf<String>()

    /** Tivio-only series lists for trackers, by id, each for a limited time; failures are not kept. */
    private val tivioSeriesLists = TivioSeriesListCache()

    /** While Tivio recently failed, its requests are skipped (treated as failed) instead of waited for. */
    private val tivioBackoff = TivioFailureBackoff()

    /** A meta add-on and the id it is asked with. */
    private class MetaSource(val manifest: AddonManifest, val id: String)

    /**
     * Loads the details of [type] [id] into [uiState]. A result shown only for now (Tivio failed
     * or stayed unavailable, so another source's list is shown and nothing was cached) is kept as
     * it is by a plain call; only [refreshTemporary] (a new visit of the screen) asks Tivio again,
     * and the shown list stays visible meanwhile. Without that, the screen's own reload effects
     * would refetch a temporary result over and over.
     */
    fun load(type: String, id: String, refreshTemporary: Boolean = false) {
        log.d { "load() called — type=$type id=$id refreshTemporary=$refreshTemporary" }
        val requestKey = "$type:$id"
        val currentState = _uiState.value
        val mdbListSettings = MdbListSettingsRepository.snapshot()
        val metaScreenSettingsFingerprint = buildMetaScreenSettingsFingerprint(mdbListSettings)

        cachedMetaByRequestKey[requestKey]?.let { cachedEntry ->
            cachedEntry.metaScreenMeta
                ?.takeIf { cachedEntry.metaScreenSettingsFingerprint == metaScreenSettingsFingerprint }
                ?.let { cachedMeta ->
                    _uiState.value = MetaDetailsUiState(meta = cachedMeta.withUnreleasedFilter())
                    activeRequestKey = requestKey
                    return
                }

            val cachedBaseMeta = cachedEntry.baseMeta
            if (!shouldEnrichForMetaScreen(cachedBaseMeta, id, mdbListSettings)) {
                _uiState.value = MetaDetailsUiState(meta = cachedBaseMeta.withUnreleasedFilter())
                activeRequestKey = requestKey
                return
            }

            if (currentState.isLoading && activeRequestKey == requestKey) {
                log.d { "Meta screen enrichment already in flight — type=$type id=$id" }
                return
            }

            activeRequestKey = requestKey
            _uiState.value = MetaDetailsUiState(
                isLoading = true,
                meta = cachedBaseMeta,
            )

            scope.launch {
                val enrichedMeta = withContext(Dispatchers.Default) {
                    enrichForMetaScreen(
                        requestKey = requestKey,
                        meta = cachedBaseMeta,
                        fallbackItemId = id,
                        fallbackItemType = type,
                        settings = mdbListSettings,
                        settingsFingerprint = metaScreenSettingsFingerprint,
                    )
                }
                if (!isActiveRequest(requestKey)) return@launch
                _uiState.value = MetaDetailsUiState(meta = enrichedMeta.withUnreleasedFilter())
            }
            return
        }

        val decision = metaReloadDecision(
            showsItemMeta = currentState.meta?.type == type && currentState.meta.id == id,
            isLoading = currentState.isLoading,
            loadInFlightForItem = currentState.isLoading && activeRequestKey == requestKey,
            temporary = requestKey in requestKeysToRetryTivio,
            refreshTemporary = refreshTemporary,
        )
        when (decision) {
            MetaReloadDecision.KEEP -> {
                log.d { "Skipping reload for shown meta — type=$type id=$id" }
                activeRequestKey = requestKey
                return
            }
            MetaReloadDecision.IN_FLIGHT -> {
                log.d { "Request already in flight — type=$type id=$id" }
                return
            }
            MetaReloadDecision.LOAD, MetaReloadDecision.LOAD_KEEPING_META -> Unit
        }
        // Re-asking Tivio for a temporary result: keep showing it until something better comes.
        val keptMeta = currentState.meta.takeIf { decision == MetaReloadDecision.LOAD_KEEPING_META }

        activeRequestKey = requestKey
        _uiState.value = MetaDetailsUiState(isLoading = true, meta = keptMeta)

        scope.launch {
            val sources = findMetaSources(type = type, id = id)

            if (sources.isEmpty()) {
                val tmdbMeta = tryFetchTmdbFallbackMeta(type = type, id = id)
                if (tmdbMeta != null) {
                    publishLoadedMeta(
                        requestKey = requestKey,
                        meta = tmdbMeta,
                        fallbackItemId = id,
                        fallbackItemType = type,
                        mdbListSettings = mdbListSettings,
                        metaScreenSettingsFingerprint = metaScreenSettingsFingerprint,
                    )
                    return@launch
                }

                log.w { "No addon provides meta for type=$type id=$id" }
                if (!isActiveRequest(requestKey)) return@launch
                _uiState.value = MetaDetailsUiState(
                    errorMessage = getString(Res.string.details_no_addon_meta),
                    noDetails = true,
                )
                activeRequestKey = null
                return@launch
            }

            // A list from other sources because Tivio failed or stayed unavailable (503, not a 404)
            // is shown but not cached. While Tivio's 503 is waited out the screen stays loading.
            val outcome = firstMetaFromSources(sources) { source ->
                withContext(Dispatchers.Default) {
                    fetchAddonMeta(source.manifest, type, source.id, otherAddonTimeoutMs = null)
                }
            }
            if (outcome.rateLimited) {
                // Not an outage and not "no meta": nothing replaces Tivio; the user can retry.
                if (!isActiveRequest(requestKey)) return@launch
                if (keptMeta != null) {
                    _uiState.value = MetaDetailsUiState(meta = keptMeta)
                    return@launch
                }
                _uiState.value = MetaDetailsUiState(
                    errorMessage = getString(Res.string.details_tivio_busy),
                )
                activeRequestKey = null
                return@launch
            }
            val result = outcome.meta
            if (result != null) {
                publishLoadedMeta(
                    requestKey = requestKey,
                    meta = result,
                    fallbackItemId = outcome.source?.id ?: id,
                    fallbackItemType = type,
                    mdbListSettings = mdbListSettings,
                    metaScreenSettingsFingerprint = metaScreenSettingsFingerprint,
                    cacheResult = outcome.cacheable,
                )
                return@launch
            }

            val tmdbMeta = tryFetchTmdbFallbackMeta(type = type, id = id)
            if (tmdbMeta != null) {
                publishLoadedMeta(
                    requestKey = requestKey,
                    meta = tmdbMeta,
                    fallbackItemId = id,
                    fallbackItemType = type,
                    mdbListSettings = mdbListSettings,
                    metaScreenSettingsFingerprint = metaScreenSettingsFingerprint,
                    cacheResult = outcome.cacheable,
                )
                return@launch
            }

            // Tivio said it has nothing (404, or 503 again after its retry) and no other source had
            // anything: a calm "no details". Nothing is cached, so the next visit asks again.
            if (!isActiveRequest(requestKey)) return@launch
            if (keptMeta != null) {
                // The re-ask found nothing better: the list shown before stays (still temporary).
                _uiState.value = MetaDetailsUiState(meta = keptMeta)
                return@launch
            }
            _uiState.value = MetaDetailsUiState(
                errorMessage = getString(Res.string.details_load_failed_all_addons),
                noDetails = outcome.noDetails,
            )
            activeRequestKey = null
        }
    }

    /**
     * Whether [requestKey] is still the request the screen waits for. A load that finishes after
     * the user moved on to another title (or after [clear]) must not touch [_uiState]; anything it
     * fetched may still go into the cache.
     */
    private fun isActiveRequest(requestKey: String): Boolean = activeRequestKey == requestKey

    /** Whether a load of [type] [id] is running right now (fetch or enrichment). */
    fun isLoadInFlight(type: String, id: String): Boolean =
        _uiState.value.isLoading && activeRequestKey == "$type:$id"

    /** Whether [type] [id] is shown from other sources only for now (Tivio failed), not cached. */
    fun showsTemporaryResult(type: String, id: String): Boolean = "$type:$id" in requestKeysToRetryTivio

    fun peek(type: String, id: String): MetaDetails? {
        val requestKey = "$type:$id"
        val currentMeta = _uiState.value.meta?.takeIf { it.type == type && it.id == id }
        if (currentMeta != null) return currentMeta

        val metaScreenSettingsFingerprint = buildMetaScreenSettingsFingerprint(MdbListSettingsRepository.snapshot())
        val cachedEntry = cachedMetaByRequestKey[requestKey] ?: return null
        val cachedMeta = cachedEntry.metaScreenMeta
            ?.takeIf { cachedEntry.metaScreenSettingsFingerprint == metaScreenSettingsFingerprint }
            ?: cachedEntry.baseMeta
        return cachedMeta.withUnreleasedFilter()
    }

    fun clear() {
        activeRequestKey = null
        cachedMetaByRequestKey.clear()
        requestKeysToRetryTivio.clear()
        tivioSeriesLists.clear()
        tivioBackoff.clear()
        _uiState.value = MetaDetailsUiState()
    }

    suspend fun fetch(type: String, id: String, cacheResult: Boolean = true): MetaDetails? {
        val requestKey = "$type:$id"
        cachedMetaByRequestKey[requestKey]?.let { return it.baseMeta }

        val sources = findMetaSources(type = type, id = id)

        // A result from other sources because Tivio failed or stayed unavailable (not a 404) is
        // not cached.
        val outcome = firstMetaFromSources(sources) { source ->
            fetchAddonMeta(source.manifest, type, source.id, otherAddonTimeoutMs = FETCH_TIMEOUT_MS)
        }
        // Rate limited after waiting: no other source replaces Tivio, nothing is cached.
        if (outcome.rateLimited) return null
        outcome.meta?.let { result ->
            if (cacheResult && outcome.cacheable) {
                cachedMetaByRequestKey[requestKey] = CachedMetaEntry(baseMeta = result)
            }
            return result
        }

        return tryFetchTmdbFallbackMeta(type = type, id = id)?.also { result ->
            if (cacheResult && outcome.cacheable) {
                cachedMetaByRequestKey[requestKey] = CachedMetaEntry(baseMeta = result)
            }
        }
    }

    /**
     * The episode list series [id] has in the Tivio add-on alone, for trackers: no other add-on,
     * no TMDB or MDBList enrichment. [TivioListLoad.NoList] when Tivio is not installed or has no
     * list; [TivioListLoad.Failed] when Tivio failed or is backing off after a failure. Lists and
     * NoList answers are reused for [TIVIO_SERIES_LIST_TTL_MS]; failures are never kept, so a later
     * call asks again. [refresh] drops a kept answer older than [TIVIO_SERIES_LIST_REFRESH_MIN_AGE_MS]
     * first (when a lookup misses an episode that may have been added since). [retryUnavailable]
     * false skips the one retry after a 503 (bulk syncs: a 503 then just fails for now).
     */
    suspend fun fetchTivioSeriesList(
        id: String,
        refresh: Boolean = false,
        retryUnavailable: Boolean = true,
    ): TivioListLoad {
        val seriesId = id.trim().takeIf(String::isNotEmpty) ?: return TivioListLoad.NoList
        if (refresh) tivioSeriesLists.invalidate(seriesId, minAgeMs = TIVIO_SERIES_LIST_REFRESH_MIN_AGE_MS)
        tivioSeriesLists.get(seriesId)?.let { return it }
        val manifest = findReadyMetaManifests(type = "series", id = seriesId).firstOrNull { it.isTivio }
            ?: return TivioListLoad.NoList
        val load = fetchTivioMeta(manifest, type = "series", id = seriesId, retryUnavailable = retryUnavailable)
        tivioSeriesLists.put(seriesId, load)
        // While backing off nothing was asked: the failure that started it was logged already.
        if (load is TivioListLoad.Failed && load.reason != TIVIO_BACKOFF_REASON && !load.rateLimited) {
            log.w { "Tivio series list for $seriesId unavailable: ${load.reason}" }
        }
        return load
    }

    private const val FETCH_TIMEOUT_MS = 5_000L
    private const val METADATA_PROVIDER_READY_TIMEOUT_MS = 10_000L
    private const val TMDB_ENRICH_TIMEOUT_MS = 5_000L
    private const val MDBLIST_ENRICH_TIMEOUT_MS = 5_000L

    /**
     * The meta [manifest] serves for the item. Tivio gets its own timeout and tells a missing list
     * (404) from a failure; other add-ons are bounded by [otherAddonTimeoutMs] when given.
     */
    private suspend fun fetchAddonMeta(
        manifest: AddonManifest,
        type: String,
        id: String,
        otherAddonTimeoutMs: Long?,
    ): MetaAttempt {
        if (!manifest.isTivio) {
            val meta = if (otherAddonTimeoutMs != null) {
                withTimeoutOrNull(otherAddonTimeoutMs) { tryFetchMeta(manifest, type, id, includeMdbList = false) }
            } else {
                tryFetchMeta(manifest, type, id, includeMdbList = false)
            }
            return MetaAttempt(meta)
        }
        val load = fetchTivioMeta(manifest, type, id)
        // A newer answer than the trackers' copy: keep theirs current too (failures are not kept).
        if (type == "series") tivioSeriesLists.put(id, load)
        if (load is TivioListLoad.Failed) {
            when {
                load.rateLimited ->
                    log.w { "Tivio meta for $type $id still rate limited after waiting; not replaced, not cached" }
                load.unavailable ->
                    log.w { "Tivio meta for $type $id unavailable after its retry; other sources are used, not cached" }
                else ->
                    log.w { "Tivio meta for $type $id unavailable (${load.reason}); other sources are used, not cached" }
            }
        }
        return load.toMetaAttempt { meta -> enrichTivioMeta(meta, type, id) }
    }

    /**
     * Tivio's meta for the item, parsed but not enriched. Tivio answers 404 when it has no list,
     * or may not answer at all: [TIVIO_META_FETCH_TIMEOUT_MS] bounds each request. After Tivio
     * itself failed (timeout, network, 5xx) no request is sent for [TIVIO_FAILURE_BACKOFF_MS]; the
     * result is Failed then, so nothing is cached as if Tivio had no list. A 429 is a request
     * budget, not an outage: [withAddonRateLimitRetryForUrl] waits `Retry-After` and asks again; if it
     * stays 429 the result is Failed with `rateLimited` (no backoff, no fallback, nothing cached).
     * A 503 is Tivio's "lookup still running": [retryTivioMetaOnceWhenUnavailable] waits
     * `Retry-After` and asks once more; if that fails too the result is Failed with `unavailable`
     * (handled like a 404, but nothing cached); without [retryUnavailable] the first 503 is the
     * result. Reasons carry no URL (it holds per-profile keys).
     */
    private suspend fun fetchTivioMeta(
        manifest: AddonManifest,
        type: String,
        id: String,
        retryUnavailable: Boolean = true,
    ): TivioListLoad {
        if (tivioBackoff.isBackingOff()) return TivioListLoad.Failed(TIVIO_BACKOFF_REASON)
        val url = buildAddonResourceUrl(
            manifestUrl = manifest.transportUrl,
            resource = "meta",
            type = type,
            id = id,
        )
        if (!retryUnavailable) return fetchTivioMetaRateLimited(url)
        return retryTivioMetaOnceWhenUnavailable { fetchTivioMetaRateLimited(url) }
    }

    /** [fetchTivioMetaOnce] with the 429 wait-and-retry of [withAddonRateLimitRetryForUrl]. */
    private suspend fun fetchTivioMetaRateLimited(url: String): TivioListLoad {
        return try {
            withAddonRateLimitRetryForUrl(url) { fetchTivioMetaOnce(url) }
        } catch (e: AddonHttpException) {
            if (e.isRateLimited) {
                TivioListLoad.Failed("rate limited", rateLimited = true)
            } else {
                TivioListLoad.Failed("HTTP ${e.status}")
            }
        }
    }

    /** One meta request to Tivio; throws [AddonHttpException] for 429 so the caller can wait and retry. */
    private suspend fun fetchTivioMetaOnce(url: String): TivioListLoad {
        val response = try {
            withTimeoutOrNull(TIVIO_META_FETCH_TIMEOUT_MS) {
                httpRequestRaw(
                    method = "GET",
                    url = url,
                    headers = mapOf("Accept" to "application/json"),
                    body = "",
                    maxResponseBodyBytes = API_RESPONSE_MAX_BYTES,
                )
            } ?: run {
                tivioBackoff.recordFailure()
                return TivioListLoad.Failed("timed out")
            }
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            tivioBackoff.recordFailure()
            return TivioListLoad.Failed("network error ${e::class.simpleName}")
        }
        val outcome = classifyTivioMetaResponse(response.status, response.body, response.headers)
        if (outcome == TivioMetaResponse.RateLimited) {
            // Tivio answered: it is up. Neither a failure nor an answer for the backoff.
            throw AddonHttpException(HTTP_TOO_MANY_REQUESTS, response.headers.addonRetryAfterSeconds())
        }
        // Only a failure of the add-on itself pauses requests; a bad answer for one title does not.
        val tivioAnswered503 = outcome is TivioMetaResponse.Unavailable
        if (isTivioServiceFailureStatus(response.status, hasRetryAfter = tivioAnswered503)) {
            tivioBackoff.recordFailure()
        } else {
            tivioBackoff.recordAnswer()
        }
        return when (outcome) {
            TivioMetaResponse.NoList -> TivioListLoad.NoList
            TivioMetaResponse.RateLimited -> TivioListLoad.Failed("rate limited", rateLimited = true)
            is TivioMetaResponse.Unavailable -> TivioListLoad.Failed(
                reason = "HTTP $HTTP_SERVICE_UNAVAILABLE",
                unavailable = true,
                retryAfterSeconds = outcome.retryAfterSeconds,
            )
            is TivioMetaResponse.Failed -> TivioListLoad.Failed(outcome.reason)
            is TivioMetaResponse.Payload -> try {
                TivioListLoad.Loaded(MetaDetailsParser.parse(outcome.body))
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                TivioListLoad.Failed("unreadable response ${e::class.simpleName}")
            }
        }
    }

    private suspend fun tryFetchMeta(
        manifest: AddonManifest,
        type: String,
        id: String,
        includeMdbList: Boolean,
    ): MetaDetails? {
        val url = buildAddonResourceUrl(
            manifestUrl = manifest.transportUrl,
            resource = "meta",
            type = type,
            id = id,
        )

        return try {
            log.d { "Fetching meta from: ${url.redactedForLogs()}" }
            val payload = fetchAddonResponseText(url)
            log.d { "Raw payload length=${payload.length}, first 500 chars: ${payload.take(500)}" }
            enrichAddonMeta(MetaDetailsParser.parse(payload), fallbackItemId = id, includeMdbList = includeMdbList)
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            log.e(e) { "Failed to fetch/parse meta from ${url.redactedForLogs()} (manifest=${manifest.transportUrl.redactedForLogs()})" }
            null
        }
    }

    /**
     * Tivio's list enriched with extras; the list itself is valid, so a failing extra leaves it
     * as Tivio sent it instead of dropping it. Only the error type is logged (no URLs or keys).
     */
    private suspend fun enrichTivioMeta(meta: MetaDetails, type: String, id: String): MetaDetails =
        try {
            enrichAddonMeta(meta, fallbackItemId = id, includeMdbList = false)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log.w { "Enriching Tivio meta for $type $id failed (${error::class.simpleName}); shown without extras" }
            meta
        }

    private suspend fun enrichAddonMeta(
        result: MetaDetails,
        fallbackItemId: String,
        includeMdbList: Boolean,
    ): MetaDetails {
        TmdbSettingsRepository.ensureLoaded()
        val tmdbEnriched = withTimeoutOrNull(TMDB_ENRICH_TIMEOUT_MS) {
            TmdbMetadataService.enrichMeta(
                meta = result,
                fallbackItemId = fallbackItemId,
                settings = TmdbSettingsRepository.snapshot(),
            )
        } ?: result
        val enriched = if (includeMdbList) {
            MdbListSettingsRepository.ensureLoaded()
            withTimeoutOrNull(MDBLIST_ENRICH_TIMEOUT_MS) {
                MdbListMetadataService.enrichMeta(
                    meta = tmdbEnriched,
                    fallbackItemId = fallbackItemId,
                    settings = MdbListSettingsRepository.snapshot(),
                )
            } ?: tmdbEnriched
        } else {
            tmdbEnriched
        }
        log.d { "Parsed meta: type=${enriched.type}, name=${enriched.name}, videos=${enriched.videos.size}" }
        if (enriched.videos.isNotEmpty()) {
            val first = enriched.videos.first()
            log.d { "First video: id=${first.id} title=${first.title} s=${first.season} e=${first.episode} embeddedStreams=${first.streams.size}" }
        }
        return enriched
    }

    private suspend fun findReadyMetaManifests(type: String, id: String): List<AddonManifest> {
        AddonRepository.initialize()

        findMetaManifests(AddonRepository.uiState.value, type, id).takeIf { it.isNotEmpty() }?.let { return it }

        if (!AddonRepository.uiState.value.hasPendingEnabledAddonManifests()) {
            return emptyList()
        }

        val readyState = withTimeoutOrNull(METADATA_PROVIDER_READY_TIMEOUT_MS) {
            AddonRepository.uiState.first { state ->
                findMetaManifests(state, type, id).isNotEmpty() ||
                    !state.hasPendingEnabledAddonManifests()
            }
        } ?: AddonRepository.uiState.value

        return findMetaManifests(readyState, type, id)
    }

    private fun findMetaManifests(state: com.nuvio.app.features.addons.AddonsUiState, type: String, id: String): List<AddonManifest> =
        state.addons
            .enabledAddons()
            .mapNotNull { it.manifest }
            .filter { manifest -> manifest.supportsResource("meta", type, id) }
            .inMetaPriorityOrder(type)

    private fun com.nuvio.app.features.addons.AddonsUiState.hasPendingEnabledAddonManifests(): Boolean =
        addons.enabledAddons().any { addon -> addon.manifest == null && addon.isRefreshing }

    /**
     * The meta add-ons for the item in the order they are asked, each with the id it gets. Tivio is
     * asked with the id as given (`tmdb:<id>` stays `tmdb:<id>`: the series part of its episode ids
     * is the id it was asked with). Other add-ons get the IMDb id of a `tmdb:` title as before;
     * that TMDB lookup only runs when another add-on could serve meta at all.
     */
    private suspend fun findMetaSources(type: String, id: String): List<MetaSource> {
        val direct = findReadyMetaManifests(type = type, id = id)
        val needsLookupId = id.startsWith("tmdb:", ignoreCase = true) &&
            (direct.none { it.isTivio } || hasOtherMetaAddons(type))
        val lookupId = if (needsLookupId) resolveMetaLookupId(itemId = id, itemType = type) else id
        val resolved = if (lookupId != id) findReadyMetaManifests(type = type, id = lookupId) else emptyList()
        val directIds = direct.mapTo(mutableSetOf()) { it.transportUrl }
        val resolvedIds = resolved.mapTo(mutableSetOf()) { it.transportUrl }
        // Keep the add-ons' own order (as in the settings) before Tivio is moved first.
        val addonOrder = AddonRepository.uiState.value.addons
            .enabledAddons()
            .mapNotNull { it.manifest?.transportUrl }
            .withIndex()
            .associate { (index, url) -> url to index }
        return (direct + resolved)
            .distinctBy { it.transportUrl }
            .sortedBy { addonOrder[it.transportUrl] ?: Int.MAX_VALUE }
            .inMetaPriorityOrder(type)
            .map { manifest ->
                val sourceId = when {
                    manifest.isTivio && manifest.transportUrl in directIds -> id
                    manifest.transportUrl in resolvedIds -> lookupId
                    else -> id
                }
                MetaSource(manifest, sourceId)
            }
    }

    private fun hasOtherMetaAddons(type: String): Boolean =
        AddonRepository.uiState.value.addons
            .enabledAddons()
            .mapNotNull { it.manifest }
            .any { manifest -> !manifest.isTivio && manifest.resources.any { it.name == "meta" && type in it.types } }

    /** The IMDb id TMDB knows for a `tmdb:<id>` title, else [itemId]. Never used for Tivio. */
    private suspend fun resolveMetaLookupId(itemId: String, itemType: String): String {
        val tmdbId = itemId
            .takeIf { it.startsWith("tmdb:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.substringBefore(':')
            ?.toIntOrNull()
            ?: return itemId

        return withTimeoutOrNull(FETCH_TIMEOUT_MS) {
            TmdbService.tmdbToImdb(tmdbId = tmdbId, mediaType = itemType)
        }
            ?.takeIf { it.isNotBlank() }
            ?: itemId
    }

    private suspend fun tryFetchTmdbFallbackMeta(type: String, id: String): MetaDetails? =
        withTimeoutOrNull(TMDB_ENRICH_TIMEOUT_MS) {
            TmdbMetadataService.fetchStandaloneMeta(
                type = type,
                id = id,
                settings = TmdbSettingsRepository.snapshot(),
            )
        }

    private suspend fun publishLoadedMeta(
        requestKey: String,
        meta: MetaDetails,
        fallbackItemId: String,
        fallbackItemType: String,
        mdbListSettings: com.nuvio.app.features.mdblist.MdbListSettings,
        metaScreenSettingsFingerprint: String,
        cacheResult: Boolean = true,
    ) {
        val cachedEntry = CachedMetaEntry(baseMeta = meta)
        if (cacheResult) {
            cachedMetaByRequestKey[requestKey] = cachedEntry
            requestKeysToRetryTivio -= requestKey
        } else {
            requestKeysToRetryTivio += requestKey
        }

        if (!isActiveRequest(requestKey)) return

        if (!shouldEnrichForMetaScreen(meta, fallbackItemId, mdbListSettings)) {
            _uiState.value = MetaDetailsUiState(meta = meta.withUnreleasedFilter())
            return
        }

        _uiState.value = MetaDetailsUiState(
            isLoading = true,
            meta = meta,
        )
        val enrichedMeta = withContext(Dispatchers.Default) {
            enrichForMetaScreen(
                requestKey = requestKey,
                meta = meta,
                fallbackItemId = fallbackItemId,
                fallbackItemType = fallbackItemType,
                settings = mdbListSettings,
                settingsFingerprint = metaScreenSettingsFingerprint,
                cacheResult = cacheResult,
            )
        }
        if (cacheResult) {
            cachedMetaByRequestKey[requestKey] = cachedEntry.copy(
                metaScreenMeta = enrichedMeta,
                metaScreenSettingsFingerprint = metaScreenSettingsFingerprint,
            )
        }
        if (!isActiveRequest(requestKey)) return
        _uiState.value = MetaDetailsUiState(meta = enrichedMeta.withUnreleasedFilter())
    }

    private suspend fun enrichForMetaScreen(
        requestKey: String,
        meta: MetaDetails,
        fallbackItemId: String,
        fallbackItemType: String,
        settings: com.nuvio.app.features.mdblist.MdbListSettings,
        settingsFingerprint: String,
        cacheResult: Boolean = true,
    ): MetaDetails {
        val mdbListEnrichedMeta = withTimeoutOrNull(MDBLIST_ENRICH_TIMEOUT_MS) {
            MdbListMetadataService.enrichMeta(
                meta = meta,
                fallbackItemId = fallbackItemId,
                settings = settings,
            )
        } ?: meta
        val enrichedMeta = applyMoreLikeThisSource(
            meta = mdbListEnrichedMeta,
            fallbackItemId = fallbackItemId,
            fallbackItemType = fallbackItemType,
        )

        if (!cacheResult) return enrichedMeta
        cachedMetaByRequestKey[requestKey] = cachedMetaByRequestKey[requestKey]
            ?.copy(
                metaScreenMeta = enrichedMeta,
                metaScreenSettingsFingerprint = settingsFingerprint,
            )
            ?: CachedMetaEntry(
                baseMeta = meta,
                metaScreenMeta = enrichedMeta,
                metaScreenSettingsFingerprint = settingsFingerprint,
            )

        return enrichedMeta
    }

    private suspend fun applyMoreLikeThisSource(
        meta: MetaDetails,
        fallbackItemId: String,
        fallbackItemType: String,
    ): MetaDetails {
        TrackingSettingsRepository.ensureLoaded()
        TraktAuthRepository.ensureLoaded()
        TmdbSettingsRepository.ensureLoaded()

        val trackingSettings = TrackingSettingsRepository.uiState.value
        val isTraktAuthenticated = TraktAuthRepository.uiState.value.mode == TraktConnectionMode.CONNECTED

        // Simkl source
        if (shouldUseSimklMoreLikeThis(trackingSettings.moreLikeThisSource) &&
            supportsMoreLikeThis(meta, fallbackItemType)
        ) {
            val items = runCatching {
                com.nuvio.app.features.simkl.SimklRelatedRepository.getRelated(
                    meta = meta,
                    fallbackItemId = fallbackItemId,
                    fallbackItemType = fallbackItemType,
                )
            }.onFailure { error ->
                log.w { "Failed to load Simkl related titles for ${meta.id}: ${error.message}" }
            }.getOrDefault(emptyList())

            return meta.copy(
                moreLikeThis = items,
                moreLikeThisSource = MoreLikeThisSource.SIMKL.takeIf { items.isNotEmpty() },
            )
        }

        // Trakt source
        val shouldUseTrakt = shouldUseTraktMoreLikeThis(
            isAuthenticated = isTraktAuthenticated,
            source = trackingSettings.moreLikeThisSource,
        ) && supportsMoreLikeThis(meta, fallbackItemType)

        if (shouldUseTrakt) {
            val items = runCatching {
                TraktRelatedRepository.getRelated(
                    meta = meta,
                    fallbackItemId = fallbackItemId,
                    fallbackItemType = fallbackItemType,
                )
            }.onFailure { error ->
                log.w { "Failed to load Trakt related titles for ${meta.id}: ${error.message}" }
            }.getOrDefault(emptyList())

            return meta.copy(
                moreLikeThis = items,
                moreLikeThisSource = MoreLikeThisSource.TRAKT.takeIf { items.isNotEmpty() },
            )
        }

        val tmdbSettings = TmdbSettingsRepository.snapshot()
        if (!tmdbSettings.enabled || !tmdbSettings.useMoreLikeThis) {
            return meta.copy(moreLikeThis = emptyList(), moreLikeThisSource = null)
        }

        return meta.copy(
            moreLikeThisSource = MoreLikeThisSource.TMDB.takeIf { meta.moreLikeThis.isNotEmpty() },
        )
    }

    private fun shouldFetchMdbListOnMetaScreen(
        meta: MetaDetails,
        fallbackItemId: String,
        settings: com.nuvio.app.features.mdblist.MdbListSettings,
    ): Boolean = MdbListMetadataService.shouldFetchForMeta(
        meta = meta,
        fallbackItemId = fallbackItemId,
        settings = settings,
    )

    private fun shouldEnrichForMetaScreen(
        meta: MetaDetails,
        fallbackItemId: String,
        settings: com.nuvio.app.features.mdblist.MdbListSettings,
    ): Boolean {
        if (shouldFetchMdbListOnMetaScreen(meta, fallbackItemId, settings)) return true
        return shouldApplyMoreLikeThisSource(meta)
    }

    private fun shouldApplyMoreLikeThisSource(meta: MetaDetails): Boolean {
        TrackingSettingsRepository.ensureLoaded()
        TraktAuthRepository.ensureLoaded()
        TmdbSettingsRepository.ensureLoaded()

        val trackingSettings = TrackingSettingsRepository.uiState.value
        val isTraktAuthenticated = TraktAuthRepository.uiState.value.mode == TraktConnectionMode.CONNECTED
        val tmdbSettings = TmdbSettingsRepository.snapshot()
        return shouldUseTraktMoreLikeThis(
            isAuthenticated = isTraktAuthenticated,
            source = trackingSettings.moreLikeThisSource,
        ) || !tmdbSettings.enabled || !tmdbSettings.useMoreLikeThis || meta.moreLikeThisSource == null && meta.moreLikeThis.isNotEmpty()
    }

    private fun buildMetaScreenSettingsFingerprint(
        settings: com.nuvio.app.features.mdblist.MdbListSettings,
    ): String {
        TrackingSettingsRepository.ensureLoaded()
        TraktAuthRepository.ensureLoaded()
        TmdbSettingsRepository.ensureLoaded()
        val providers = settings.enabledProvidersInPriorityOrder().joinToString(",")
        val trackingSettings = TrackingSettingsRepository.uiState.value
        val traktAuthMode = TraktAuthRepository.uiState.value.mode
        val tmdbSettings = TmdbSettingsRepository.snapshot()
        return buildString {
            append("${settings.enabled}:${settings.apiKey.trim()}:$providers")
            append("|mdblist_account=${settings.accountScope.takeUnless { settings.hasApiKey }}")
            append("|more_like=${trackingSettings.moreLikeThisSource}:$traktAuthMode")
            append("|tmdb=${tmdbSettings.enabled}:${tmdbSettings.useMoreLikeThis}:${tmdbSettings.language}")
        }
    }

    private fun supportsMoreLikeThis(meta: MetaDetails, fallbackItemType: String): Boolean =
        normalizeMoreLikeThisType(meta.type) != null || normalizeMoreLikeThisType(fallbackItemType) != null

    private fun shouldUseSimklMoreLikeThis(source: MoreLikeThisSourcePreference): Boolean {
        if (source != MoreLikeThisSourcePreference.SIMKL) return false
        com.nuvio.app.features.simkl.SimklAuthRepository.ensureLoaded()
        return com.nuvio.app.features.simkl.SimklAuthRepository.isAuthenticated.value
    }

    private fun normalizeMoreLikeThisType(value: String?): String? =
        when (value?.trim()?.lowercase()) {
            "movie", "film" -> "movie"
            "series", "show", "tv", "tvshow" -> "series"
            else -> null
        }

    private fun MetaDetails.withUnreleasedFilter(): MetaDetails {
        val posterPattern = com.nuvio.app.core.poster.CustomPosterUrlRepository.let {
            it.ensureLoaded()
            it.patternForScreen(com.nuvio.app.core.poster.CustomPosterScreen.DETAILS)
        }
        val base = withCustomPosterUrls(posterPattern)
        if (!HomeCatalogSettingsRepository.snapshot().hideUnreleasedContent) return base
        val todayIsoDate = CurrentDateProvider.todayIsoDate()
        val releasedMoreLikeThis = base.moreLikeThis.filterReleasedItems(todayIsoDate)
        return base.copy(
            moreLikeThis = releasedMoreLikeThis,
            moreLikeThisSource = base.moreLikeThisSource.takeIf { releasedMoreLikeThis.isNotEmpty() },
            collectionItems = base.collectionItems.filterReleasedItems(todayIsoDate),
        )
    }

   
    fun findEmbeddedStreams(videoId: String): List<com.nuvio.app.features.streams.StreamItem> {
        val meta = _uiState.value.meta ?: return emptyList()
        val videosWithStreams = meta.videos.filter { it.streams.isNotEmpty() }
        if (videosWithStreams.isEmpty()) return emptyList()

        val directMatch = videosWithStreams.firstOrNull { it.id == videoId }
        if (directMatch != null) return directMatch.streams

        val parts = videoId.split(":")
        if (parts.size >= 3) {
            val season = parts[parts.size - 2].toIntOrNull()
            val episode = parts[parts.size - 1].toIntOrNull()
            if (season != null && episode != null) {
                val episodeMatch = videosWithStreams.firstOrNull { it.season == season && it.episode == episode }
                if (episodeMatch != null) return episodeMatch.streams
            }
        }

        val prefixMatch = videosWithStreams.firstOrNull { it.id.startsWith("$videoId:") }
        if (prefixMatch != null) return prefixMatch.streams

        if (videoId == meta.id && videosWithStreams.size == 1) {
            return videosWithStreams.first().streams
        }

        if (videoId == meta.id && videosWithStreams.isNotEmpty()) {
            return videosWithStreams.flatMap { it.streams }
        }

        return emptyList()
    }
}
