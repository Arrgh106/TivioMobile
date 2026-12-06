package com.nuvio.app.features.player

import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.AddonHttpException
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.AddonResource
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.addons.encodeAddonPathSegment
import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.addons.withAddonRateLimitRetryForUrl
import com.nuvio.app.features.streams.StreamBehaviorHints
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_addon_subtitle_display_format
import org.jetbrains.compose.resources.getString

@Serializable
data class SubtitleAddonRequest(
    val url: String,
    val addonId: String,
    val addonName: String,
)

data class SubtitleRequestExtras(
    val filename: String? = null,
    val videoSize: Long? = null,
    val videoHash: String? = null,
) {
    fun toPathSegment(): String? = buildList {
        videoHash?.trim()?.takeIf(String::isNotBlank)?.let { hash ->
            add("videoHash=${hash.encodeAddonPathSegment()}")
        }
        videoSize?.takeIf { it > 0L }?.let { size ->
            add("videoSize=$size")
        }
        filename?.trim()?.takeIf(String::isNotBlank)?.let { name ->
            add("filename=${name.encodeAddonPathSegment()}")
        }
    }.joinToString(separator = "&").ifBlank { null }

    companion object {
        fun from(hints: StreamBehaviorHints): SubtitleRequestExtras? =
            SubtitleRequestExtras(
                filename = hints.filename,
                videoSize = hints.videoSize,
                videoHash = hints.videoHash,
            ).takeIf { it.toPathSegment() != null }

        /**
         * Creates extras from stream behavior hints with a filename fallback
         * derived from the playback URL (same pattern as NuvioTV's
         * `streamFilenameFromUrl`).
         */
        fun from(hints: StreamBehaviorHints, sourceUrl: String?): SubtitleRequestExtras? {
            val filename = hints.filename ?: sourceUrl?.let(::sourceFilenameFromUrl)
            return SubtitleRequestExtras(
                filename = filename,
                videoSize = hints.videoSize,
                videoHash = hints.videoHash,
            ).takeIf { it.toPathSegment() != null }
        }
    }
}

internal fun buildSubtitleRequestUrl(
    manifestUrl: String,
    type: String,
    videoId: String,
    extras: SubtitleRequestExtras? = null,
): String = buildAddonResourceUrl(
    manifestUrl = manifestUrl,
    resource = "subtitles",
    type = canonicalSubtitleType(type),
    id = videoId,
    extraPathSegment = extras?.toPathSegment(),
)

/**
 * The subtitle requests for [videoId] against every enabled add-on with a matching `subtitles`
 * resource. The id goes out unchanged: for an episode it is the episode's own `video.id`
 * (`tt…:S:E`, `tt…:tvdb:N`, `tmdb:…:tmdb:N`, …), for a movie the title id (`tt…` or `tmdb:<id>`).
 * Tivio translates its own ids server-side, so the app must not rewrite them.
 */
internal fun addonSubtitleRequests(
    type: String,
    videoId: String,
    extras: SubtitleRequestExtras? = null,
): List<SubtitleAddonRequest> = buildAddonSubtitleRequests(
    addons = AddonRepository.uiState.value.addons,
    type = type,
    videoId = videoId,
    extras = extras,
)

internal fun buildAddonSubtitleRequests(
    addons: List<ManagedAddon>,
    type: String,
    videoId: String,
    extras: SubtitleRequestExtras? = null,
): List<SubtitleAddonRequest> {
    val requestType = canonicalSubtitleType(type)
    return addons.enabledAddons().mapNotNull { addon ->
        val manifest = addon.manifest ?: return@mapNotNull null
        if (manifest.resources.none { resource ->
                (resource.name.equals("subtitles", true) || resource.name.equals("subtitle", true)) &&
                    resource.supportsSubtitleType(requestType, videoId)
            }) return@mapNotNull null
        SubtitleAddonRequest(
            url = buildSubtitleRequestUrl(manifest.transportUrl, requestType, videoId, extras),
            addonId = manifest.id,
            addonName = addon.displayTitle,
        )
    }
}

/** Timeout of one HTTP attempt of a subtitle request; rate-limit waits between attempts are not counted. */
internal const val ADDON_SUBTITLE_ATTEMPT_TIMEOUT_MS = 10_000L

/**
 * Fetches one subtitle list. Each attempt gets [attemptTimeoutMs] (null on timeout), while a
 * `429 Too Many Requests` is waited out (`Retry-After`, shared per-host cooldown) and retried via
 * [withAddonRateLimitRetryForUrl] – the waits sit outside the per-attempt timeout, so a Retry-After
 * of up to 30 s is not cut off. A 429 that persists past the retry budget is rethrown as
 * [AddonHttpException]; callers must not treat it as "no subtitles" in any cache.
 */
internal suspend fun fetchAddonSubtitleResponse(
    url: String,
    attemptTimeoutMs: Long = ADDON_SUBTITLE_ATTEMPT_TIMEOUT_MS,
    fetchOnce: suspend (String) -> String = { requestUrl -> httpGetText(requestUrl) },
): String? = withAddonRateLimitRetryForUrl(url) {
    withTimeoutOrNull(attemptTimeoutMs) { fetchOnce(url) }
}

/**
 * Upper bound for one add-on's subtitle list, rate-limit waits and retries included. Past it the
 * list stays empty for this load (the player must not wait on subtitles for minutes).
 */
internal const val ADDON_SUBTITLE_OVERALL_TIMEOUT_MS = 45_000L

private val subtitleLog = Logger.withTag("AddonSubtitles")

internal suspend fun loadAddonSubtitles(
    requests: List<SubtitleAddonRequest>,
    overallTimeoutMs: Long = ADDON_SUBTITLE_OVERALL_TIMEOUT_MS,
    fetch: suspend (String) -> String? = { url -> fetchAddonSubtitleResponse(url) },
    onLoaded: (SubtitleAddonRequest, List<AddonSubtitle>) -> Unit = { _, _ -> },
): List<AddonSubtitle> = supervisorScope {
    requests.map { request ->
        async {
            val subtitles = try {
                val response = withTimeoutOrNull(overallTimeoutMs) {
                    // Wrapped so a null body ("attempt timed out") is told apart from the overall timeout.
                    Result.success(fetch(request.url))
                }
                if (response == null) {
                    subtitleLog.w { "Subtitles from add-on '${request.addonName}' timed out after ${overallTimeoutMs} ms" }
                }
                response?.getOrNull()
                    ?.let { body -> parseAddonSubtitles(body, request) }
                    .orEmpty()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                // A persistent 429 (AddonHttpException.isRateLimited) lands here as well: the list
                // stays empty for this load only. Nothing is cached, no error is shown, and the next
                // load (source/episode switch, reopening the player) asks again.
                // Only the error class (and HTTP status) is logged: messages may carry the URL/key.
                val status = (error as? AddonHttpException)?.let { " (HTTP ${it.status})" }.orEmpty()
                subtitleLog.w { "Subtitles from add-on '${request.addonName}' failed: ${error::class.simpleName}$status" }
                emptyList()
            }
            currentCoroutineContext().ensureActive()
            onLoaded(request, subtitles)
            subtitles
        }
    }.awaitAll().flatten()
}

private suspend fun parseAddonSubtitles(response: String, request: SubtitleAddonRequest): List<AddonSubtitle> {
    val subtitles = Json.parseToJsonElement(response).jsonObject["subtitles"]?.jsonArray.orEmpty()
    return subtitles.mapIndexedNotNull { index, element ->
        val obj = element as? JsonObject ?: return@mapIndexedNotNull null
        val url = obj.stringValue("url") ?: return@mapIndexedNotNull null
        val language = listOf("lang", "language", "languageCode", "locale", "label")
            .firstNotNullOfOrNull(obj::stringValue) ?: "unknown"
        val addonProvidedId = obj.stringValue("id")
        AddonSubtitle(
            id = addonProvidedId ?: "${request.addonId}_$index",
            url = url,
            language = normalizeLanguageCode(language) ?: language,
            display = getString(
                Res.string.player_addon_subtitle_display_format,
                getLanguageLabelForCode(language),
                request.addonName,
            ),
            addonName = request.addonName,
            label = addonProvidedId?.takeIf { it != language && it != url },
            title = obj.stringValue("label"),
        )
    }
}

private fun canonicalSubtitleType(type: String): String =
    if (type.equals("tv", ignoreCase = true)) "series" else type.lowercase()

private fun AddonResource.supportsSubtitleType(type: String, videoId: String): Boolean {
    val canonical = canonicalSubtitleType(type)
    val typeMatches = types.isEmpty() || types.any { canonicalSubtitleType(it).equals(canonical, ignoreCase = true) }
    return typeMatches && (idPrefixes.isEmpty() || idPrefixes.any { videoId.startsWith(it) })
}

private fun JsonObject.stringValue(name: String): String? =
    this[name]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
