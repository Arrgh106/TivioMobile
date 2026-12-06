package com.nuvio.app.features.trakt

import co.touchlab.kermit.Logger
import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TrackingMediaKind
import com.nuvio.app.features.tracking.TrackingMediaReference
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingProviderRegistry
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.tracking.TrackingScrobbleEvent
import com.nuvio.app.features.tracking.TrackingScrobbler
import com.nuvio.app.features.tracking.TrackingSeekScrobblePolicy
import com.nuvio.app.features.tracking.TivioTrackerEpisode
import com.nuvio.app.features.tracking.loadTivioEpisodeListFor
import com.nuvio.app.features.tracking.tivioEpisodeId
import com.nuvio.app.features.tracking.tivioTrackerEpisodeFor
import com.nuvio.app.features.watching.domain.stableEpisodeId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.abs

private const val BASE_URL = "https://api.trakt.tv"

internal sealed interface TraktScrobbleItem {
    val itemKey: String

    data class Movie(
        val title: String?,
        val year: Int?,
        val ids: TraktExternalIds,
    ) : TraktScrobbleItem {
        override val itemKey: String =
            "movie:${ids.imdb ?: ids.tmdb ?: ids.trakt ?: title.orEmpty()}:${year ?: 0}"
    }

    /**
     * An episode by its show and season/number, or by [tvdbId] alone (episodes of Tivio lists,
     * whose own numbering Trakt does not know); then [season] and [number] are null and
     * [airedSeason]/[airedNumber] are what to send instead when Trakt does not know the TVDB id.
     */
    data class Episode(
        val showTitle: String?,
        val showYear: Int?,
        val showIds: TraktExternalIds,
        val season: Int?,
        val number: Int?,
        val episodeTitle: String?,
        val tvdbId: Int? = null,
        val airedSeason: Int? = null,
        val airedNumber: Int? = null,
    ) : TraktScrobbleItem {
        override val itemKey: String =
            if (tvdbId != null) {
                "episode:tvdb:$tvdbId"
            } else {
                "episode:${showIds.imdb ?: showIds.tmdb ?: showIds.trakt ?: showTitle.orEmpty()}:$season:$number"
            }
    }
}

/**
 * The scrobble item for an episode of a Tivio list: by its TVDB id when known, else by the show and
 * the aired season/episode. Never the list's display numbers; null when neither is known.
 */
internal fun buildTivioTraktEpisodeItem(
    showTitle: String?,
    showYear: Int?,
    showIds: TraktExternalIds,
    episode: TivioTrackerEpisode,
    episodeTitle: String?,
): TraktScrobbleItem.Episode? {
    val tvdbId = episode.tvdbId?.toTraktIntOrNull()
    if (tvdbId != null) {
        return TraktScrobbleItem.Episode(
            showTitle = showTitle,
            showYear = showYear,
            showIds = showIds,
            season = null,
            number = null,
            episodeTitle = episodeTitle,
            tvdbId = tvdbId,
            airedSeason = episode.airedSeason,
            airedNumber = episode.airedEpisode,
        )
    }
    if (!showIds.hasAnyId() || !episode.hasAiredNumbers) return null
    return TraktScrobbleItem.Episode(
        showTitle = showTitle,
        showYear = showYear,
        showIds = showIds,
        season = episode.airedSeason,
        number = episode.airedEpisode,
        episodeTitle = episodeTitle,
    )
}

/**
 * This TVDB-id episode by its show and aired numbers instead, for when Trakt does not know the
 * TVDB id; null when the show ids or the aired numbers are missing.
 */
internal fun TraktScrobbleItem.Episode.byAiredNumbers(): TraktScrobbleItem.Episode? {
    if (tvdbId == null || airedSeason == null || airedNumber == null || !showIds.hasAnyId()) return null
    return copy(season = airedSeason, number = airedNumber, tvdbId = null, airedSeason = null, airedNumber = null)
}

internal data class TraktEpisodeMappingInput(
    val contentId: String,
    val contentType: String,
    val videoId: String?,
    val season: Int,
    val episode: Int,
    val episodeTitle: String?,
)

internal fun TrackingMediaReference.toTraktEpisodeMappingInput(): TraktEpisodeMappingInput? {
    val episodeReference = episode ?: return null
    val season = episodeReference.season ?: return null
    val contentId = catalog?.contentId?.takeIf(String::isNotBlank)
        ?: ids.imdb?.takeIf(String::isNotBlank)
        ?: ids.tmdb?.let { value -> "tmdb:$value" }
        ?: ids.trakt?.let { value -> "trakt:$value" }
        ?: return null
    return TraktEpisodeMappingInput(
        contentId = contentId,
        contentType = catalog?.contentType?.takeIf(String::isNotBlank) ?: "series",
        videoId = catalog?.videoId?.takeIf(String::isNotBlank),
        season = season,
        episode = episodeReference.number,
        episodeTitle = episodeReference.title,
    )
}

internal object TraktScrobbleRepository : TrackingScrobbler {
    override val providerId: TrackingProviderId = TrackingProviderId.TRAKT
    override val seekScrobblePolicy: TrackingSeekScrobblePolicy =
        TrackingSeekScrobblePolicy.STOP_AND_RESTART

    private data class ScrobbleStamp(
        val profileId: Int,
        val action: String,
        val itemKey: String,
        val progress: Float,
        val timestampMs: Long,
    )

    private val log = Logger.withTag("TraktScrobble")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    private var lastScrobbleStamp: ScrobbleStamp? = null
    /** TVDB episode ids Trakt answered 404 for; their episodes are scrobbled by aired numbers. */
    private val tvdbIdsUnknownToTrakt = mutableSetOf<Int>()
    private val minSendIntervalMs = 8_000L
    private val progressWindow = 1.5f
    private val maxStopRetries = 2
    private val retryDelayMs = 1_500L
    private val serverOverloadedRetryDelayMs = 5_000L

    init {
        TrackingProviderRegistry.registerScrobbler(this)
    }

    fun ensureRegistered() = Unit

    override suspend fun scrobble(
        profileId: Int,
        action: TrackingScrobbleAction,
        event: TrackingScrobbleEvent,
    ) {
        val item = buildItem(event.media) ?: return
        sendScrobble(
            profileId = profileId,
            action = action.wireValue,
            item = item,
            progressPercent = event.progressPercent.toFloat(),
        )
    }

    suspend fun scrobbleStart(profileId: Int, item: TraktScrobbleItem, progressPercent: Float) {
        sendScrobble(profileId = profileId, action = "start", item = item, progressPercent = progressPercent)
    }

    suspend fun scrobbleStop(profileId: Int, item: TraktScrobbleItem, progressPercent: Float) {
        sendScrobble(profileId = profileId, action = "stop", item = item, progressPercent = progressPercent)
    }

    suspend fun buildItem(
        contentType: String,
        parentMetaId: String,
        videoId: String?,
        title: String?,
        seasonNumber: Int?,
        episodeNumber: Int?,
        episodeTitle: String?,
        releaseInfo: String? = null,
    ): TraktScrobbleItem? {
        val normalizedType = contentType.trim().lowercase()
        var ids = parseTraktContentIds(parentMetaId)
        val isSeries = normalizedType in listOf("series", "tv", "show", "tvshow")

        // Tivio lists: Trakt gets the TVDB id or the aired numbers, never the display numbers.
        val tivioEpisodeId = if (isSeries) {
            stableEpisodeId(parentMetaId, seasonNumber, episodeNumber, videoId)
        } else {
            null
        }
        if (tivioEpisodeId != null) {
            return buildTivioTraktEpisodeItem(
                showTitle = title,
                showYear = extractTraktYear(releaseInfo),
                showIds = ids,
                episode = tivioTrackerEpisodeFor(loadTivioEpisodeListFor(parentMetaId, tivioEpisodeId), tivioEpisodeId),
                episodeTitle = episodeTitle,
            ) ?: logSkippedTivioEpisode(tivioEpisodeId)
        }

        // Fallback: if parentMetaId doesn't resolve to valid Trakt IDs, try videoId.
        // Some addons use non-standard contentId (e.g. "tun_tt7821582") but set a
        // valid IMDB/TMDB videoId (e.g. "tt7821582:3:7").
        if (!ids.hasAnyId() && !videoId.isNullOrBlank() && videoId != parentMetaId) {
            ids = parseTraktContentIds(videoId)
        }

        // Don't send scrobble if we still have no valid Trakt IDs — would cause
        // title-based fuzzy match on Trakt API resulting in wrong show matched.
        if (!ids.hasAnyId()) return null

        val parsedYear = extractTraktYear(releaseInfo)

        return if (
            isSeries &&
            seasonNumber != null &&
            episodeNumber != null
        ) {
            val mappedEpisode = TraktEpisodeMappingService.resolveEpisodeMapping(
                contentId = parentMetaId,
                contentType = contentType,
                videoId = videoId,
                season = seasonNumber,
                episode = episodeNumber,
                episodeTitle = episodeTitle,
            )
            TraktScrobbleItem.Episode(
                showTitle = title,
                showYear = parsedYear,
                showIds = ids,
                season = mappedEpisode?.season ?: seasonNumber,
                number = mappedEpisode?.episode ?: episodeNumber,
                episodeTitle = episodeTitle,
            )
        } else {
            TraktScrobbleItem.Movie(
                title = title,
                year = parsedYear,
                ids = ids,
            )
        }
    }

    private suspend fun buildItem(media: TrackingMediaReference): TraktScrobbleItem? {
        val ids = TraktExternalIds(
            trakt = media.ids.trakt?.toTraktIntOrNull(),
            imdb = media.ids.imdb?.takeIf(String::isNotBlank),
            tmdb = media.ids.tmdb?.toTraktIntOrNull(),
        )
        // Tivio lists: Trakt gets the TVDB id or the aired numbers, never the display numbers,
        // and the number remapping below does not apply.
        media.tivioEpisodeId()?.let { tivioEpisodeId ->
            val contentId = media.catalog?.contentId.orEmpty()
            return buildTivioTraktEpisodeItem(
                showTitle = media.title,
                showYear = media.year,
                showIds = ids,
                episode = tivioTrackerEpisodeFor(loadTivioEpisodeListFor(contentId, tivioEpisodeId), tivioEpisodeId),
                episodeTitle = media.episode?.title,
            ) ?: logSkippedTivioEpisode(tivioEpisodeId)
        }
        if (!ids.hasAnyId()) return null
        if (media.kind == TrackingMediaKind.MOVIE) {
            return TraktScrobbleItem.Movie(
                title = media.title,
                year = media.year,
                ids = ids,
            )
        }

        val mappingInput = media.toTraktEpisodeMappingInput() ?: return null
        val mappedEpisode = TraktEpisodeMappingService.resolveEpisodeMapping(
            contentId = mappingInput.contentId,
            contentType = mappingInput.contentType,
            videoId = mappingInput.videoId,
            season = mappingInput.season,
            episode = mappingInput.episode,
            episodeTitle = mappingInput.episodeTitle,
        )
        return TraktScrobbleItem.Episode(
            showTitle = media.title,
            showYear = media.year,
            showIds = ids,
            season = mappedEpisode?.season ?: mappingInput.season,
            number = mappedEpisode?.episode ?: mappingInput.episode,
            episodeTitle = mappingInput.episodeTitle,
        )
    }

    private fun logSkippedTivioEpisode(videoId: String): TraktScrobbleItem? {
        log.w { "Skipped Trakt scrobble of 1 Tivio episode (no TVDB id or aired numbers): $videoId" }
        return null
    }

    private suspend fun sendScrobble(
        profileId: Int,
        action: String,
        item: TraktScrobbleItem,
        progressPercent: Float,
    ) {
        // Tivio episodes Trakt did not find by TVDB id this session go by aired numbers directly.
        val effectiveItem = (item as? TraktScrobbleItem.Episode)
            ?.takeIf { episode -> episode.tvdbId != null && episode.tvdbId in tvdbIdsUnknownToTrakt }
            ?.byAiredNumbers()
            ?: item
        sendScrobbleItem(profileId, action, effectiveItem, progressPercent)
    }

    private suspend fun sendScrobbleItem(
        profileId: Int,
        action: String,
        item: TraktScrobbleItem,
        progressPercent: Float,
    ) {
        if (ProfileRepository.activeProfileId != profileId) return
        val headers = TraktAuthRepository.authorizedHeaders() ?: return
        if (ProfileRepository.activeProfileId != profileId) return
        val clampedProgress = progressPercent.coerceIn(0f, 100f)
        if (shouldSkip(profileId, action, item.itemKey, clampedProgress)) return

        val url = "$BASE_URL/scrobble/$action"
        val requestBody = json.encodeToString(buildRequestBody(item, clampedProgress))
        val requestHeaders = mapOf(
            "Accept" to "application/json",
            "Content-Type" to "application/json",
        ) + headers

        log.d {
            buildString {
                append("Trakt scrobble ")
                append(action)
                append(" request")
                append('\n')
                append("url=")
                append(url)
                append('\n')
                append("headers=")
                append(requestHeaders.redactedForLogs().formatForLog())
                append('\n')
                append("body=")
                append(requestBody.ifBlank { "<empty>" })
            }
        }

        val attempts = if (action == "stop") maxStopRetries + 1 else 1
        var wasSent = false
        for (attempt in 1..attempts) {
            val response = runCatching {
                httpRequestRaw(
                    method = "POST",
                    url = url,
                    body = requestBody,
                    headers = requestHeaders,
                )
            }.onFailure { error ->
                if (error is CancellationException) throw error
                log.w(error) {
                    "Trakt scrobble $action transport failure on attempt $attempt/$attempts"
                }
            }.getOrNull()

            if (response == null) {
                if (attempt < attempts) {
                    delay(retryDelayMs * attempt)
                    continue
                }
                return
            }

            log.d {
                buildString {
                    append("Trakt scrobble ")
                    append(action)
                    append(" response")
                    append('\n')
                    append("status=")
                    append(response.status)
                    append(' ')
                    append(response.statusText.ifBlank { "<no-status-text>" })
                    append('\n')
                    append("url=")
                    append(response.url)
                    append('\n')
                    append("headers=")
                    append(response.headers.formatForLog())
                    append('\n')
                    append("body=")
                    append(response.body.ifBlank { "<empty>" })
                }
            }

            if (response.status in 200..299 || response.status == 409) {
                wasSent = true
                break
            }

            if (response.status in 500..599 && attempt < attempts) {
                val delayMs = if (response.status in 502..504) serverOverloadedRetryDelayMs else retryDelayMs * attempt
                delay(delayMs)
                continue
            }

            if (response.status == 404 && item is TraktScrobbleItem.Episode && item.tvdbId != null) {
                tvdbIdsUnknownToTrakt += item.tvdbId
                val byAiredNumbers = item.byAiredNumbers()
                if (byAiredNumbers != null) {
                    log.i { "Trakt does not know TVDB episode ${item.tvdbId}; retrying scrobble $action by aired numbers" }
                    sendScrobbleItem(profileId, action, byAiredNumbers, progressPercent)
                } else {
                    log.w { "Trakt does not know TVDB episode ${item.tvdbId} and it has no aired numbers: scrobble $action skipped" }
                }
                return
            }
            log.w {
                "Failed Trakt scrobble $action: HTTP ${response.status} ${response.statusText.ifBlank { "<no-status-text>" }}"
            }
            return
        }

        if (!wasSent) return

        lastScrobbleStamp = ScrobbleStamp(
            profileId = profileId,
            action = action,
            itemKey = item.itemKey,
            progress = clampedProgress,
            timestampMs = TraktPlatformClock.nowEpochMs(),
        )

        if (action == "stop") {
            runCatching { TraktProgressRepository.invalidateAndRefresh() }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    log.w { "Failed to refresh Trakt progress after stop: ${error.message}" }
                }
        }
    }

    private fun buildRequestBody(
        item: TraktScrobbleItem,
        clampedProgress: Float,
    ): TraktScrobbleRequest {
        return when (item) {
            is TraktScrobbleItem.Movie -> TraktScrobbleRequest(
                movie = TraktMovieBody(
                    title = item.title,
                    year = item.year,
                    ids = item.ids.toRequestBodyOrNull(),
                ),
                progress = clampedProgress,
                appVersion = AppVersionConfig.VERSION_NAME,
            )

            is TraktScrobbleItem.Episode -> if (item.tvdbId != null) {
                // Trakt finds the episode, and its show, by the episode's TVDB id alone.
                TraktScrobbleRequest(
                    episode = TraktEpisodeBody(ids = TraktEpisodeIdsBody(tvdb = item.tvdbId)),
                    progress = clampedProgress,
                    appVersion = AppVersionConfig.VERSION_NAME,
                )
            } else {
                TraktScrobbleRequest(
                    show = TraktShowBody(
                        title = item.showTitle,
                        year = item.showYear,
                        ids = item.showIds.toRequestBodyOrNull(),
                    ),
                    episode = TraktEpisodeBody(
                        title = item.episodeTitle,
                        season = item.season,
                        number = item.number,
                    ),
                    progress = clampedProgress,
                    appVersion = AppVersionConfig.VERSION_NAME,
                )
            }
        }
    }

    private fun shouldSkip(profileId: Int, action: String, itemKey: String, progress: Float): Boolean {
        val last = lastScrobbleStamp ?: return false
        val now = TraktPlatformClock.nowEpochMs()
        val isSameWindow = now - last.timestampMs < minSendIntervalMs
        val isSameProfile = last.profileId == profileId
        val isSameAction = last.action == action
        val isSameItem = last.itemKey == itemKey
        val isNearProgress = abs(last.progress - progress) <= progressWindow
        if (action == "stop" && last.action == "start" && isSameItem && isSameProfile) {
            return false
        }
        return isSameWindow && isSameProfile && isSameAction && isSameItem && isNearProgress
    }

    private fun Map<String, String>.redactedForLogs(): Map<String, String> =
        entries.associate { (key, value) ->
            key to when {
                key.equals("authorization", ignoreCase = true) -> redactBearerValue(value)
                key.equals("trakt-api-key", ignoreCase = true) -> "<redacted>"
                else -> value
            }
        }

    private fun Map<String, String>.formatForLog(): String =
        entries
            .sortedBy { it.key.lowercase() }
            .joinToString(prefix = "{", postfix = "}") { (key, value) -> "$key=$value" }

    private fun redactBearerValue(value: String): String {
        val tokenPrefix = "Bearer "
        if (!value.startsWith(tokenPrefix, ignoreCase = true)) return "<redacted>"
        val token = value.removePrefix(tokenPrefix).trim()
        if (token.isBlank()) return "Bearer <redacted>"
        val prefix = token.take(6)
        val suffix = token.takeLast(4)
        return "Bearer ${prefix}...${suffix}"
    }

    private fun TraktExternalIds.toRequestBodyOrNull(): TraktIdsBody? {
        if (trakt == null && imdb.isNullOrBlank() && tmdb == null) return null
        return TraktIdsBody(
            trakt = trakt,
            imdb = imdb,
            tmdb = tmdb,
        )
    }
}

private fun Long.toTraktIntOrNull(): Int? = takeIf { value -> value in 1L..Int.MAX_VALUE.toLong() }?.toInt()

@Serializable
private data class TraktScrobbleRequest(
    @SerialName("movie") val movie: TraktMovieBody? = null,
    @SerialName("show") val show: TraktShowBody? = null,
    @SerialName("episode") val episode: TraktEpisodeBody? = null,
    @SerialName("progress") val progress: Float,
    @SerialName("app_version") val appVersion: String? = null,
)

@Serializable
private data class TraktMovieBody(
    @SerialName("title") val title: String? = null,
    @SerialName("year") val year: Int? = null,
    @SerialName("ids") val ids: TraktIdsBody? = null,
)

@Serializable
private data class TraktShowBody(
    @SerialName("title") val title: String? = null,
    @SerialName("year") val year: Int? = null,
    @SerialName("ids") val ids: TraktIdsBody? = null,
)

@Serializable
private data class TraktEpisodeBody(
    @SerialName("title") val title: String? = null,
    @SerialName("season") val season: Int? = null,
    @SerialName("number") val number: Int? = null,
    @SerialName("ids") val ids: TraktEpisodeIdsBody? = null,
)

@Serializable
private data class TraktEpisodeIdsBody(
    @SerialName("tvdb") val tvdb: Int? = null,
)

@Serializable
private data class TraktIdsBody(
    @SerialName("trakt") val trakt: Int? = null,
    @SerialName("imdb") val imdb: String? = null,
    @SerialName("tmdb") val tmdb: Int? = null,
)
