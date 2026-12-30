package com.nuvio.app.features.watching.sync

import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.RawHttpResponse
import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.details.TivioListLoad
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.features.tracking.TivioTrackerEpisode
import com.nuvio.app.features.tracking.isTivioListCandidateId
import com.nuvio.app.features.tracking.loadTivioEpisodeListFor
import com.nuvio.app.features.tracking.TIVIO_BULK_LIST_LOAD_TIMEOUT_MS
import com.nuvio.app.features.tracking.loadTivioListState
import com.nuvio.app.features.tracking.tivioTrackerEpisodeFor
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingWatchedProvider
import com.nuvio.app.features.trakt.TraktAuthRepository
import com.nuvio.app.features.trakt.TraktEpisodeMappingService
import com.nuvio.app.features.trakt.TraktPlatformClock
import com.nuvio.app.features.trakt.TraktWatchedHttpEngine
import com.nuvio.app.features.trakt.TraktWatchedPageClient
import com.nuvio.app.features.trakt.TraktWatchedShowSnapshotRepository
import com.nuvio.app.features.trakt.TraktWatchedSnapshotIds
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watched.normalizeWatchedMarkedAtEpochMs
import com.nuvio.app.features.watching.domain.stableEpisodeId
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val BASE_URL = "https://api.trakt.tv"
private const val WATCHED_PAGE_LIMIT = 250
private const val WATCHED_MAX_PAGES = 1_000
private const val TIVIO_LIST_LOAD_CONCURRENCY = 6

private val platformTraktWatchedHttpEngine = TraktWatchedHttpEngine { url, headers, maxResponseBodyBytes ->
    httpRequestRaw(
        method = "GET",
        url = url,
        headers = headers,
        body = "",
        maxResponseBodyBytes = maxResponseBodyBytes,
    )
}


object TraktWatchedSyncAdapter : TrackingWatchedProvider {
    override val providerId: TrackingProviderId = TrackingProviderId.TRAKT
    private val log = Logger.withTag("TraktWatchedSync")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }
    private val pageClient = TraktWatchedPageClient(platformTraktWatchedHttpEngine)
    private val extraWatchedKeysLock = SynchronizedObject()
    private val extraWatchedKeysByProfile = mutableMapOf<Int, Set<String>>()

    /**
     * Per profile, the last projection of each show that has a Tivio list (by the id its list is
     * loaded for), kept for pulls during which that list fails to load.
     */
    private val tivioShowCandidatesByProfile =
        mutableMapOf<Int, Map<String, List<TraktWatchedProjectionCandidate>>>()

    // ── pull ────────────────────────────────────────────────────────────
    override suspend fun pull(
        profileId: Int,
        pageSize: Int,
    ): List<WatchedItem> {
        val headers = TraktAuthRepository.authorizedHeaders() ?: run {
            setExtraWatchedKeys(profileId, emptySet())
            synchronized(extraWatchedKeysLock) { tivioShowCandidatesByProfile.remove(profileId) }
            return emptyList()
        }

        val (movieItems, showItems) = coroutineScope {
            val movies = async { fetchWatchedMoviePages(headers) }
            val shows = async { TraktWatchedShowSnapshotRepository.get(headers) }
            movies.await() to shows.await()
        }

        val candidates = mutableListOf<TraktWatchedProjectionCandidate>()

        movieItems.forEach { item ->
            val movie = item.movie ?: return@forEach
            val contentIds = movie.ids.watchedContentIds()
            val id = contentIds.firstOrNull() ?: return@forEach
            candidates += TraktWatchedProjectionCandidate(
                item = WatchedItem(
                    id = id,
                    type = "movie",
                    name = movie.title ?: id,
                    season = null,
                    episode = null,
                    markedAtEpochMs = rankedTimestamp(item.lastWatchedAt),
                ),
                contentIds = contentIds,
            )
        }

        val showItemsWithIds = showItems.map { item -> item to item.show?.ids.watchedContentIds() }
        val ambiguousShowIds = ambiguousTraktWatchedShowIds(
            showItemsWithIds.map { (_, contentIds) -> contentIds },
        )
        val safeShowItems = showItemsWithIds.map { (item, contentIds) ->
            item to contentIds.filterNot(ambiguousShowIds::contains)
        }
        val tivioListsByShowId = loadTivioLists(safeShowItems.map { (_, contentIds) -> contentIds })
        val previousTivioShows = synchronized(extraWatchedKeysLock) {
            tivioShowCandidatesByProfile[profileId].orEmpty()
        }
        val tivioShows = mutableMapOf<String, List<TraktWatchedProjectionCandidate>>()
        safeShowItems.forEach { (item, safeContentIds) ->
            val show = item.show ?: return@forEach
            val showId = safeContentIds.firstOrNull() ?: return@forEach
            val showName = show.title ?: showId
            val tivioListId = tivioListShowId(safeContentIds)
            val listLoad = tivioListId?.let(tivioListsByShowId::get) ?: TivioListLoad.NoList
            val showCandidates = mutableListOf<TraktWatchedProjectionCandidate>()

            item.seasons.orEmpty().forEach seasonLoop@{ season ->
                val seasonNumber = season.number ?: return@seasonLoop
                season.episodes.orEmpty().forEach episodeLoop@{ episode ->
                    val episodeNumber = episode.number ?: return@episodeLoop
                    if ((episode.plays ?: 1) <= 0) return@episodeLoop
                    val traktItem = WatchedItem(
                        id = showId,
                        type = "series",
                        name = showName,
                        season = seasonNumber,
                        episode = episodeNumber,
                        markedAtEpochMs = rankedTimestamp(episode.lastWatchedAt ?: item.lastWatchedAt),
                    )
                    showCandidates += TraktWatchedProjectionCandidate(
                        item = traktItem,
                        contentIds = safeContentIds,
                        trackerSeason = seasonNumber,
                        trackerEpisode = episodeNumber,
                    )
                }
            }

            // Tivio lists: Trakt's aired numbers name another episode there, so the marks move onto
            // the Tivio episodes (own ids); while the list fails, the last such projection is kept.
            val previous = tivioListId?.let(previousTivioShows::get)
            if (listLoad is TivioListLoad.Failed) {
                log.w {
                    "Tivio list of $tivioListId failed to load (${listLoad.reason}); " +
                        "kept ${previous?.size ?: 0} earlier watched mark(s) instead of ${showCandidates.size} from Trakt"
                }
            }
            val projected = projectTraktShowOnTivio(showCandidates, listLoad, previous)
            val keepForNextPull = listLoad is TivioListLoad.Loaded || (listLoad is TivioListLoad.Failed && previous != null)
            if (tivioListId != null && keepForNextPull) {
                tivioShows[tivioListId] = projected
            }
            candidates += projected
        }

        val projection = buildTraktWatchedProjection(candidates)
        setExtraWatchedKeys(profileId, projection.extraWatchedKeys)
        synchronized(extraWatchedKeysLock) { tivioShowCandidatesByProfile[profileId] = tivioShows }
        return projection.items
    }

    /**
     * How the Tivio episode lists of the watched shows loaded, by the id they were loaded for.
     * Lists come from the meta cache when they are there.
     */
    private suspend fun loadTivioLists(contentIdsByShow: List<List<String>>): Map<String, TivioListLoad> {
        val showIds = contentIdsByShow.mapNotNull { contentIds -> tivioListShowId(contentIds) }.distinct()
        if (showIds.isEmpty()) return emptyMap()
        val semaphore = Semaphore(TIVIO_LIST_LOAD_CONCURRENCY)
        return coroutineScope {
            showIds
                .map { showId ->
                    async {
                        showId to semaphore.withPermit {
                            // Many shows: no 503 retry and the short cap, so an outage stays quick.
                            loadTivioListState(
                                showId,
                                timeoutMs = TIVIO_BULK_LIST_LOAD_TIMEOUT_MS,
                                retryUnavailable = false,
                            )
                        }
                    }
                }
                .associate { deferred -> deferred.await() }
        }
    }

    /** The id a show's Tivio list is asked for: its IMDb id, else its TVDB id. */
    private fun tivioListShowId(contentIds: List<String>): String? =
        contentIds.firstOrNull { it.startsWith("tt") }
            ?: contentIds.firstOrNull { isTivioListCandidateId(it) }

    override suspend fun pullExtraWatchedKeys(profileId: Int): Set<String> =
        synchronized(extraWatchedKeysLock) { extraWatchedKeysByProfile[profileId].orEmpty() }

    override fun observeExtraWatchedKeys(profileId: Int) = emptyFlow<Set<String>>()

    private suspend fun fetchWatchedMoviePages(headers: Map<String, String>): List<TraktWatchedMovieDto> {
        val items = mutableListOf<TraktWatchedMovieDto>()
        var page = 1
        while (page <= WATCHED_MAX_PAGES) {
            val response = pageClient.get(
                url = "$BASE_URL/sync/watched/movies?page=$page&limit=$WATCHED_PAGE_LIMIT",
                headers = headers,
            )
            val pageItems = json.decodeFromString<List<TraktWatchedMovieDto>>(response.body)
            val pageCount = response.headerInt("x-pagination-page-count")
            if (pageItems.isEmpty()) break
            items.addAll(pageItems)
            if (pageCount != null && page >= pageCount) break
            page += 1
        }
        if (page > WATCHED_MAX_PAGES) {
            error("Trakt watched movies exceeded max pages")
        }
        return items
    }

    private fun RawHttpResponse.headerInt(name: String): Int? =
        headers[name.lowercase()]
            ?.substringBefore(",")
            ?.trim()
            ?.toIntOrNull()

    // ── push (add to history) ───────────────────────────────────────────
    override suspend fun push(
        profileId: Int,
        items: Collection<WatchedItem>,
    ) {
        if (items.isEmpty()) return
        val headers = TraktAuthRepository.authorizedHeaders() ?: return

        val movies = mutableListOf<TraktHistoryMovieRequestDto>()
        val shows = mutableListOf<TraktHistoryShowRequestDto>()
        val episodes = mutableListOf<TraktHistoryEpisodeByIdsRequestDto>()
        val tivioSentByTvdbId = mutableListOf<TivioHistoryEpisode>()
        val tivioSkipped = mutableListOf<WatchedItem>()

        for (item in items) {
            if (!item.shouldSyncToTraktHistory()) continue
            val watchedAt = if (item.markedAtEpochMs > 0) epochMsToIso(item.markedAtEpochMs) else null

            // Tivio lists: by the episode's TVDB id, else by its aired numbers; never by the
            // display numbers, and without the number remapping retry below.
            val tivioEpisode = item.tivioTrackerEpisode()
            if (tivioEpisode != null) {
                val tvdbId = tivioEpisode.traktTvdbId()
                val airedSeason = tivioEpisode.airedSeason
                val airedEpisode = tivioEpisode.airedEpisode
                if (tvdbId != null) {
                    episodes += TraktHistoryEpisodeByIdsRequestDto(
                        ids = TraktSyncIdsDto(tvdb = tvdbId),
                        watchedAt = watchedAt,
                    )
                    tivioSentByTvdbId += TivioHistoryEpisode(item, tivioEpisode, watchedAt)
                } else if (airedSeason != null && airedEpisode != null) {
                    val ids = resolveHistoryIds(item)
                    if (ids == null) {
                        tivioSkipped += item
                        continue
                    }
                    shows.addHistoryEpisode(
                        item = item,
                        ids = ids,
                        season = airedSeason,
                        number = airedEpisode,
                        watchedAt = watchedAt,
                    )
                } else {
                    tivioSkipped += item
                }
                continue
            }

            val ids = resolveHistoryIds(item) ?: continue
            val normalizedType = item.type.trim().lowercase()

            if (normalizedType == "movie" || normalizedType == "film") {
                movies += TraktHistoryMovieRequestDto(
                    title = item.name.takeIf { it.isNotBlank() },
                    year = parseYear(item.releaseInfo),
                    ids = ids,
                    watchedAt = watchedAt,
                )
            } else if (item.season != null && item.episode != null) {
                // Episode-level mark → attach to show with specific season/episode
                shows.addHistoryEpisode(
                    item = item,
                    ids = ids,
                    season = item.season,
                    number = item.episode,
                    watchedAt = watchedAt,
                )
            }
        }
        logSkippedTivioEpisodes(action = "add", items = tivioSkipped, reason = "no TVDB id or aired numbers")

        if (movies.isEmpty() && shows.isEmpty() && episodes.isEmpty()) return

        val body = json.encodeToString(
            TraktHistoryAddRequestDto(
                movies = movies.takeIf { it.isNotEmpty() },
                shows = shows.takeIf { it.isNotEmpty() },
                episodes = episodes.takeIf { it.isNotEmpty() },
            ),
        )

        val response = runCatching {
            httpRequestRaw(
                method = "POST",
                url = "$BASE_URL/sync/history",
                body = body,
                headers = jsonHeaders(headers),
            )
        }.onFailure { e ->
            if (e is CancellationException) throw e
            log.w { "Failed to push watched items to Trakt: ${e.message}" }
        }.getOrNull()

        val responseBody = response?.body?.takeIf { it.isNotBlank() }?.let { payload ->
            runCatching { json.decodeFromString<TraktHistoryAddResponseDto>(payload) }.getOrNull()
        }
        retryTivioEpisodesNotFoundByTvdbId(
            headers = headers,
            sent = tivioSentByTvdbId,
            notFound = responseBody?.notFound,
            remove = false,
        )
        val shouldRetryRemap = shows.isNotEmpty() && (
            response == null ||
                response.status !in 200..299 ||
                hasHistoryAddNotFound(responseBody) ||
                !hasSuccessfulHistoryAdd(responseBody)
        )
        if (shouldRetryRemap) {
            val episodeItems = items.filter {
                it.season != null && it.episode != null &&
                    it.type.trim().lowercase() !in listOf("movie", "film") &&
                    it.tivioEpisodeId() == null
            }
            if (episodeItems.isNotEmpty()) {
                retryWithRemappedEpisodes(headers, episodeItems)
            }
        }
        if (shows.isNotEmpty() || episodes.isNotEmpty()) {
            TraktWatchedShowSnapshotRepository.clear()
        }
    }

    /** Adds one episode to the show entry with [ids], creating the show or season as needed. */
    private fun MutableList<TraktHistoryShowRequestDto>.addHistoryEpisode(
        item: WatchedItem,
        ids: TraktSyncIdsDto,
        season: Int,
        number: Int,
        watchedAt: String?,
    ) {
        val episode = TraktHistoryEpisodeRequestDto(number = number, watchedAt = watchedAt)
        val showIndex = indexOfFirst { it.ids == ids }
        if (showIndex < 0) {
            add(
                TraktHistoryShowRequestDto(
                    title = item.name.takeIf { it.isNotBlank() },
                    year = parseYear(item.releaseInfo),
                    ids = ids,
                    seasons = listOf(TraktHistorySeasonRequestDto(number = season, episodes = listOf(episode))),
                ),
            )
            return
        }
        val show = this[showIndex]
        val seasons = show.seasons.orEmpty()
        val seasonIndex = seasons.indexOfFirst { it.number == season }
        this[showIndex] = show.copy(
            seasons = if (seasonIndex < 0) {
                seasons + TraktHistorySeasonRequestDto(number = season, episodes = listOf(episode))
            } else {
                seasons.mapIndexed { index, seasonDto ->
                    if (index == seasonIndex) seasonDto.copy(episodes = seasonDto.episodes.orEmpty() + episode) else seasonDto
                }
            },
        )
    }

    /**
     * How Trakt can find this mark's episode when it belongs to a Tivio list (own episode id),
     * else null. Unresolvable Tivio episodes come back with nothing to send.
     */
    private suspend fun WatchedItem.tivioTrackerEpisode(): TivioTrackerEpisode? {
        val episodeId = tivioEpisodeId() ?: return null
        return tivioTrackerEpisodeFor(loadTivioEpisodeListFor(id, episodeId), episodeId)
    }

    private fun TivioTrackerEpisode.traktTvdbId(): Int? =
        tvdbId?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt()

    /** Logs Tivio episodes left out of a Trakt history [action]: count and episode ids, no URLs. */
    private fun logSkippedTivioEpisodes(action: String, items: List<WatchedItem>, reason: String) {
        if (items.isEmpty()) return
        log.w {
            "Skipped ${items.size} Tivio episode(s) on Trakt history $action ($reason): " +
                items.joinToString { item -> item.videoId ?: item.id }
        }
    }

    /**
     * Sends again, by the show and the aired numbers, the Tivio episodes Trakt did not find by
     * their TVDB id (`not_found.episodes`). Those without aired numbers are only logged.
     */
    private suspend fun retryTivioEpisodesNotFoundByTvdbId(
        headers: Map<String, String>,
        sent: List<TivioHistoryEpisode>,
        notFound: TraktHistoryNotFoundDto?,
        remove: Boolean,
    ) {
        val notFoundTvdbIds = notFound?.episodes.orEmpty()
            .mapNotNullTo(mutableSetOf()) { episode -> episode.ids?.tvdb?.toLong() }
        val missing = tivioEpisodesNotFoundByTvdbId(sent, notFoundTvdbIds)
        if (missing.isEmpty()) return
        val action = if (remove) "remove" else "add"
        val shows = mutableListOf<TraktHistoryShowRequestDto>()
        val unresolved = mutableListOf<WatchedItem>()
        for (entry in missing) {
            val season = entry.episode.airedSeason
            val number = entry.episode.airedEpisode
            val ids = if (season != null && number != null) resolveHistoryIds(entry.item) else null
            if (season == null || number == null || ids == null) {
                unresolved += entry.item
                continue
            }
            shows.addHistoryEpisode(
                item = entry.item,
                ids = ids,
                season = season,
                number = number,
                watchedAt = if (remove) null else entry.watchedAt,
            )
        }
        logSkippedTivioEpisodes(action = action, items = unresolved, reason = "TVDB id not found, no aired numbers")
        if (shows.isEmpty()) return
        log.i {
            "Retrying ${missing.size - unresolved.size} Tivio episode(s) on Trakt history $action by aired numbers: " +
                missing.filterNot { entry -> entry.item in unresolved }
                    .joinToString { entry -> entry.item.videoId ?: entry.item.id }
        }
        val body = if (remove) {
            json.encodeToString(TraktHistoryRemoveRequestDto(shows = shows))
        } else {
            json.encodeToString(TraktHistoryAddRequestDto(shows = shows))
        }
        runCatching {
            httpRequestRaw(
                method = "POST",
                url = if (remove) "$BASE_URL/sync/history/remove" else "$BASE_URL/sync/history",
                body = body,
                headers = jsonHeaders(headers),
            )
        }.onFailure { e ->
            if (e is CancellationException) throw e
            log.w { "Failed to $action Tivio episodes on Trakt by aired numbers: ${e.message}" }
        }.getOrNull()?.let { response ->
            if (response.status !in 200..299) {
                log.w { "Trakt history $action of Tivio episodes by aired numbers failed: HTTP ${response.status}" }
            }
        }
    }

    private suspend fun retryWithRemappedEpisodes(
        headers: Map<String, String>,
        items: Collection<WatchedItem>,
    ) {
        val remappedShows = mutableListOf<TraktHistoryShowRequestDto>()

        for (item in items) {
            val season = item.season ?: continue
            val episode = item.episode ?: continue
            val mapped = TraktEpisodeMappingService.resolveEpisodeMapping(
                contentId = item.id,
                contentType = item.type,
                videoId = null,
                season = season,
                episode = episode,
            ) ?: continue
            if (mapped.season == season && mapped.episode == episode) continue

            val ids = resolveHistoryIds(item) ?: continue
            val existing = remappedShows.firstOrNull { it.ids == ids }
            if (existing != null) {
                val seasonDto = existing.seasons?.firstOrNull { it.number == mapped.season }
                if (seasonDto != null) {
                    (seasonDto.episodes as? MutableList)?.add(
                        TraktHistoryEpisodeRequestDto(
                            number = mapped.episode,
                            watchedAt = if (item.markedAtEpochMs > 0) epochMsToIso(item.markedAtEpochMs) else null,
                        ),
                    )
                } else {
                    (existing.seasons as? MutableList)?.add(
                        TraktHistorySeasonRequestDto(
                            number = mapped.season,
                            episodes = mutableListOf(
                                TraktHistoryEpisodeRequestDto(
                                    number = mapped.episode,
                                    watchedAt = if (item.markedAtEpochMs > 0) epochMsToIso(item.markedAtEpochMs) else null,
                                ),
                            ),
                        ),
                    )
                }
            } else {
                remappedShows += TraktHistoryShowRequestDto(
                    title = item.name.takeIf { it.isNotBlank() },
                    year = parseYear(item.releaseInfo),
                    ids = ids,
                    seasons = mutableListOf(
                        TraktHistorySeasonRequestDto(
                            number = mapped.season,
                            episodes = mutableListOf(
                                TraktHistoryEpisodeRequestDto(
                                    number = mapped.episode,
                                    watchedAt = if (item.markedAtEpochMs > 0) epochMsToIso(item.markedAtEpochMs) else null,
                                ),
                            ),
                        ),
                    ),
                )
            }
        }

        if (remappedShows.isEmpty()) return

        val retryBody = json.encodeToString(
            TraktHistoryAddRequestDto(
                movies = null,
                shows = remappedShows,
            ),
        )

        runCatching {
            httpRequestRaw(
                method = "POST",
                url = "$BASE_URL/sync/history",
                body = retryBody,
                headers = jsonHeaders(headers),
            )
        }.onFailure { e ->
            if (e is CancellationException) throw e
            log.w { "Failed to push remapped episodes to Trakt: ${e.message}" }
        }
    }

    // ── delete (remove from history) ────────────────────────────────────
    override suspend fun delete(
        profileId: Int,
        items: Collection<WatchedItem>,
    ) {
        if (items.isEmpty()) return
        val headers = TraktAuthRepository.authorizedHeaders() ?: return

        val movies = mutableListOf<TraktHistoryMovieRequestDto>()
        val shows = mutableListOf<TraktHistoryShowRequestDto>()
        val episodes = mutableListOf<TraktHistoryEpisodeByIdsRequestDto>()
        val tivioSentByTvdbId = mutableListOf<TivioHistoryEpisode>()
        val tivioSkipped = mutableListOf<WatchedItem>()

        for (item in items) {
            if (!item.shouldSyncToTraktHistory()) continue

            // Tivio lists: by the episode's TVDB id, else by its aired numbers (see push).
            val tivioEpisode = item.tivioTrackerEpisode()
            if (tivioEpisode != null) {
                val tvdbId = tivioEpisode.traktTvdbId()
                val airedSeason = tivioEpisode.airedSeason
                val airedEpisode = tivioEpisode.airedEpisode
                if (tvdbId != null) {
                    episodes += TraktHistoryEpisodeByIdsRequestDto(ids = TraktSyncIdsDto(tvdb = tvdbId))
                    tivioSentByTvdbId += TivioHistoryEpisode(item, tivioEpisode, watchedAt = null)
                } else if (airedSeason != null && airedEpisode != null) {
                    val ids = resolveHistoryIds(item)
                    if (ids == null) {
                        tivioSkipped += item
                        continue
                    }
                    shows += TraktHistoryShowRequestDto(
                        title = item.name.takeIf { it.isNotBlank() },
                        year = parseYear(item.releaseInfo),
                        ids = ids,
                        seasons = listOf(
                            TraktHistorySeasonRequestDto(
                                number = airedSeason,
                                episodes = listOf(TraktHistoryEpisodeRequestDto(number = airedEpisode)),
                            ),
                        ),
                    )
                } else {
                    tivioSkipped += item
                }
                continue
            }

            val ids = resolveHistoryIds(item) ?: continue
            val normalizedType = item.type.trim().lowercase()

            if (normalizedType == "movie" || normalizedType == "film") {
                movies += TraktHistoryMovieRequestDto(
                    title = item.name.takeIf { it.isNotBlank() },
                    year = parseYear(item.releaseInfo),
                    ids = ids,
                )
            } else if (item.season != null && item.episode != null) {
                shows += TraktHistoryShowRequestDto(
                    title = item.name.takeIf { it.isNotBlank() },
                    year = parseYear(item.releaseInfo),
                    ids = ids,
                    seasons = listOf(
                        TraktHistorySeasonRequestDto(
                            number = item.season,
                            episodes = listOf(
                                TraktHistoryEpisodeRequestDto(number = item.episode),
                            ),
                        ),
                    ),
                )
            }
        }
        logSkippedTivioEpisodes(action = "remove", items = tivioSkipped, reason = "no TVDB id or aired numbers")

        if (movies.isEmpty() && shows.isEmpty() && episodes.isEmpty()) return

        val body = json.encodeToString(
            TraktHistoryRemoveRequestDto(
                movies = movies.takeIf { it.isNotEmpty() },
                shows = shows.takeIf { it.isNotEmpty() },
                episodes = episodes.takeIf { it.isNotEmpty() },
            ),
        )

        val response = runCatching {
            httpRequestRaw(
                method = "POST",
                url = "$BASE_URL/sync/history/remove",
                body = body,
                headers = jsonHeaders(headers),
            )
        }.onFailure { e ->
            if (e is CancellationException) throw e
            log.w { "Failed to remove watched items from Trakt: ${e.message}" }
        }.getOrNull()

        val episodeItems = items.filter {
            it.season != null && it.episode != null &&
                it.type.trim().lowercase() !in listOf("movie", "film") &&
                it.tivioEpisodeId() == null
        }
        val responseBody = response?.body?.takeIf { it.isNotBlank() }?.let { payload ->
            runCatching { json.decodeFromString<TraktHistoryRemoveResponseDto>(payload) }.getOrNull()
        }
        retryTivioEpisodesNotFoundByTvdbId(
            headers = headers,
            sent = tivioSentByTvdbId,
            notFound = responseBody?.notFound,
            remove = true,
        )
        val shouldRetryRemap = episodeItems.isNotEmpty() && (
            response == null ||
                response.status !in 200..299 ||
                hasHistoryRemoveNotFound(responseBody) ||
                (responseBody?.deleted?.episodes ?: 0) == 0
        )
        if (shouldRetryRemap) {
            retryDeleteWithRemappedEpisodes(headers, episodeItems)
        }
        if (shows.isNotEmpty() || episodes.isNotEmpty()) {
            TraktWatchedShowSnapshotRepository.clear()
        }
    }

    private suspend fun retryDeleteWithRemappedEpisodes(
        headers: Map<String, String>,
        items: Collection<WatchedItem>,
    ) {
        val remappedShowDtos = mutableListOf<TraktHistoryShowRequestDto>()

        for (item in items) {
            val season = item.season ?: continue
            val episode = item.episode ?: continue
            val mapped = TraktEpisodeMappingService.resolveEpisodeMapping(
                contentId = item.id,
                contentType = item.type,
                videoId = null,
                season = season,
                episode = episode,
            ) ?: continue
            if (mapped.season == season && mapped.episode == episode) continue

            val ids = resolveHistoryIds(item) ?: continue
            remappedShowDtos += TraktHistoryShowRequestDto(
                title = item.name.takeIf { it.isNotBlank() },
                year = parseYear(item.releaseInfo),
                ids = ids,
                seasons = listOf(
                    TraktHistorySeasonRequestDto(
                        number = mapped.season,
                        episodes = listOf(
                            TraktHistoryEpisodeRequestDto(number = mapped.episode),
                        ),
                    ),
                ),
            )
        }

        if (remappedShowDtos.isEmpty()) return

        val retryBody = json.encodeToString(
            TraktHistoryRemoveRequestDto(
                movies = null,
                shows = remappedShowDtos,
            ),
        )

        runCatching {
            httpRequestRaw(
                method = "POST",
                url = "$BASE_URL/sync/history/remove",
                body = retryBody,
                headers = jsonHeaders(headers),
            )
        }.onFailure { e ->
            if (e is CancellationException) throw e
            log.w { "Failed to remove remapped episodes from Trakt: ${e.message}" }
        }
    }

    // ── helpers ─────────────────────────────────────────────────────────

    private fun TraktSyncIdsDto?.watchedContentIds(): List<String> = traktWatchedContentIds(
        imdb = this?.imdb,
        tmdb = this?.tmdb,
        tvdb = this?.tvdb,
        trakt = this?.trakt,
        slug = this?.slug,
    )

    private fun TraktWatchedSnapshotIds?.watchedContentIds(): List<String> = traktWatchedContentIds(
        imdb = this?.imdb,
        tmdb = this?.tmdb,
        tvdb = this?.tvdb,
        trakt = this?.trakt,
        slug = this?.slug,
    )

    private fun setExtraWatchedKeys(profileId: Int, keys: Set<String>) {
        synchronized(extraWatchedKeysLock) {
            extraWatchedKeysByProfile[profileId] = keys
        }
    }

    private fun parseIds(rawId: String): TraktSyncIdsDto? {
        val trimmed = rawId.trim()
        if (trimmed.isBlank()) return null

        if (trimmed.startsWith("tt")) {
            return TraktSyncIdsDto(imdb = trimmed.substringBefore(':'))
        }
        if (trimmed.startsWith("tmdb:", ignoreCase = true)) {
            val value = trimmed.substringAfter(':').toIntOrNull() ?: return null
            return TraktSyncIdsDto(tmdb = value)
        }
        if (trimmed.startsWith("tvdb:", ignoreCase = true)) {
            val value = trimmed.substringAfter(':').toIntOrNull() ?: return null
            return TraktSyncIdsDto(tvdb = value)
        }
        if (trimmed.startsWith("trakt:", ignoreCase = true)) {
            val value = trimmed.substringAfter(':').toIntOrNull() ?: return null
            return TraktSyncIdsDto(trakt = value)
        }
        val numeric = trimmed.substringBefore(':').toIntOrNull()
        if (numeric != null) {
            return TraktSyncIdsDto(trakt = numeric)
        }
        if (':' !in trimmed) {
            return TraktSyncIdsDto(slug = trimmed)
        }

        return null
    }

    private suspend fun resolveHistoryIds(item: WatchedItem): TraktSyncIdsDto? {
        val ids = parseIds(item.id) ?: return null
        return enrichWithImdb(ids = ids, contentType = item.type)
    }

    private suspend fun enrichWithImdb(
        ids: TraktSyncIdsDto,
        contentType: String,
    ): TraktSyncIdsDto {
        if (ids.tmdb == null || !ids.imdb.isNullOrBlank()) return ids
        val imdb = runCatching {
            TmdbService.tmdbToImdb(tmdbId = ids.tmdb, mediaType = contentType)
        }.getOrNull() ?: return ids
        return ids.copy(imdb = imdb)
    }

    private fun jsonHeaders(headers: Map<String, String>): Map<String, String> =
        mapOf(
            "Accept" to "application/json",
            "Content-Type" to "application/json",
        ) + headers

    private fun hasSuccessfulHistoryAdd(body: TraktHistoryAddResponseDto?): Boolean {
        val added = body?.added ?: return false
        val addedCount = (added.movies ?: 0) +
            (added.episodes ?: 0) +
            (added.shows ?: 0) +
            (added.seasons ?: 0)
        return addedCount > 0
    }

    private fun hasHistoryAddNotFound(body: TraktHistoryAddResponseDto?): Boolean {
        val notFound = body?.notFound ?: return false
        return !notFound.movies.isNullOrEmpty() ||
            !notFound.shows.isNullOrEmpty() ||
            !notFound.seasons.isNullOrEmpty() ||
            !notFound.episodes.isNullOrEmpty()
    }

    private fun hasHistoryRemoveNotFound(body: TraktHistoryRemoveResponseDto?): Boolean {
        val notFound = body?.notFound ?: return false
        return !notFound.movies.isNullOrEmpty() ||
            !notFound.shows.isNullOrEmpty() ||
            !notFound.seasons.isNullOrEmpty() ||
            !notFound.episodes.isNullOrEmpty()
    }

    private val yearRegex = Regex("(19|20)\\d{2}")
    private fun parseYear(value: String?): Int? {
        if (value.isNullOrBlank()) return null
        return yearRegex.find(value)?.value?.toIntOrNull()
    }

    private fun rankedTimestamp(isoDate: String?): Long {
        return isoDate
            ?.takeIf { it.isNotBlank() }
            ?.let(TraktPlatformClock::parseIsoDateTimeToEpochMs)
            ?: 0L
    }

    private fun epochMsToIso(epochMs: Long): String {
        val normalizedEpochMs = normalizeWatchedMarkedAtEpochMs(epochMs)
        if (normalizedEpochMs <= 0L) return "unknown"
        if (normalizedEpochMs < 10_000_000_000L) return "unknown"
        // Real epoch ms → simple ISO via arithmetic
        val totalSeconds = normalizedEpochMs / 1000
        val s = (totalSeconds % 60).toInt()
        val m = ((totalSeconds / 60) % 60).toInt()
        val h = ((totalSeconds / 3600) % 24).toInt()
        var days = (totalSeconds / 86400).toInt()

        // Simple Gregorian conversion
        var year = 1970
        while (true) {
            val daysInYear = if (isLeapYear(year)) 366 else 365
            if (days < daysInYear) break
            days -= daysInYear
            year++
        }
        val monthDays = if (isLeapYear(year)) {
            intArrayOf(31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
        } else {
            intArrayOf(31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
        }
        var month = 0
        while (month < 12 && days >= monthDays[month]) {
            days -= monthDays[month]
            month++
        }
        month += 1
        val day = days + 1

        return "${year.pad4()}-${month.pad2()}-${day.pad2()}T${h.pad2()}:${m.pad2()}:${s.pad2()}.000Z"
    }

    private fun isLeapYear(y: Int): Boolean = (y % 4 == 0 && y % 100 != 0) || (y % 400 == 0)
    private fun Int.pad2(): String = if (this < 10) "0$this" else "$this"
    private fun Int.pad4(): String = "$this".padStart(4, '0')
}

/** A Tivio episode sent to Trakt history by its TVDB id, kept for a retry by aired numbers. */
internal data class TivioHistoryEpisode(
    val item: WatchedItem,
    val episode: TivioTrackerEpisode,
    val watchedAt: String?,
)

/** The sent Tivio episodes whose TVDB id Trakt reported in `not_found.episodes`. */
internal fun tivioEpisodesNotFoundByTvdbId(
    sent: List<TivioHistoryEpisode>,
    notFoundTvdbIds: Set<Long>,
): List<TivioHistoryEpisode> {
    if (notFoundTvdbIds.isEmpty()) return emptyList()
    return sent.filter { entry -> entry.episode.tvdbId in notFoundTvdbIds }
}

/** The own id of this mark's episode when it belongs to a Tivio list, else null. */
internal fun WatchedItem.tivioEpisodeId(): String? {
    if (type.trim().lowercase() in listOf("movie", "film")) return null
    return stableEpisodeId(id, season, episode, videoId)
}

internal fun WatchedItem.shouldSyncToTraktHistory(): Boolean {
    val normalizedType = type.trim().lowercase()
    return normalizedType == "movie" ||
        normalizedType == "film" ||
        (season != null && episode != null)
}

// ── DTOs for pull (GET /sync/watched) ───────────────────────────────────

@Serializable
private data class TraktWatchedMovieDto(
    @SerialName("plays") val plays: Int? = null,
    @SerialName("last_watched_at") val lastWatchedAt: String? = null,
    @SerialName("movie") val movie: TraktSyncMediaDto? = null,
)

@Serializable
private data class TraktSyncMediaDto(
    @SerialName("title") val title: String? = null,
    @SerialName("year") val year: Int? = null,
    @SerialName("ids") val ids: TraktSyncIdsDto? = null,
)

@Serializable
private data class TraktSyncIdsDto(
    @SerialName("trakt") val trakt: Int? = null,
    @SerialName("slug") val slug: String? = null,
    @SerialName("imdb") val imdb: String? = null,
    @SerialName("tmdb") val tmdb: Int? = null,
    @SerialName("tvdb") val tvdb: Int? = null,
)

// ── DTOs for push (POST /sync/history) ──────────────────────────────────

@Serializable
private data class TraktHistoryAddRequestDto(
    @SerialName("movies") val movies: List<TraktHistoryMovieRequestDto>? = null,
    @SerialName("shows") val shows: List<TraktHistoryShowRequestDto>? = null,
    @SerialName("episodes") val episodes: List<TraktHistoryEpisodeByIdsRequestDto>? = null,
)

@Serializable
private data class TraktHistoryAddResponseDto(
    @SerialName("added") val added: TraktHistoryMutationCountDto? = null,
    @SerialName("not_found") val notFound: TraktHistoryNotFoundDto? = null,
)

@Serializable
private data class TraktHistoryRemoveResponseDto(
    @SerialName("deleted") val deleted: TraktHistoryMutationCountDto? = null,
    @SerialName("not_found") val notFound: TraktHistoryNotFoundDto? = null,
)

@Serializable
private data class TraktHistoryMutationCountDto(
    @SerialName("movies") val movies: Int? = null,
    @SerialName("episodes") val episodes: Int? = null,
    @SerialName("shows") val shows: Int? = null,
    @SerialName("seasons") val seasons: Int? = null,
)

@Serializable
private data class TraktHistoryNotFoundDto(
    @SerialName("movies") val movies: List<TraktSyncMediaDto>? = null,
    @SerialName("shows") val shows: List<TraktSyncMediaDto>? = null,
    @SerialName("seasons") val seasons: List<TraktHistorySeasonRequestDto>? = null,
    @SerialName("episodes") val episodes: List<TraktSyncEpisodeDto>? = null,
)

@Serializable
private data class TraktHistoryMovieRequestDto(
    @SerialName("title") val title: String? = null,
    @SerialName("year") val year: Int? = null,
    @SerialName("ids") val ids: TraktSyncIdsDto,
    @SerialName("watched_at") val watchedAt: String? = null,
)

@Serializable
private data class TraktHistoryShowRequestDto(
    @SerialName("title") val title: String? = null,
    @SerialName("year") val year: Int? = null,
    @SerialName("ids") val ids: TraktSyncIdsDto,
    @SerialName("seasons") val seasons: List<TraktHistorySeasonRequestDto>? = null,
)

@Serializable
private data class TraktHistorySeasonRequestDto(
    @SerialName("number") val number: Int,
    @SerialName("episodes") val episodes: List<TraktHistoryEpisodeRequestDto>? = null,
)

@Serializable
private data class TraktHistoryEpisodeRequestDto(
    @SerialName("number") val number: Int,
    @SerialName("watched_at") val watchedAt: String? = null,
)

/** An episode Trakt finds by its ids alone (Tivio lists: the TVDB id). */
@Serializable
private data class TraktHistoryEpisodeByIdsRequestDto(
    @SerialName("ids") val ids: TraktSyncIdsDto,
    @SerialName("watched_at") val watchedAt: String? = null,
)

@Serializable
private data class TraktSyncEpisodeDto(
    @SerialName("season") val season: Int? = null,
    @SerialName("number") val number: Int? = null,
    @SerialName("ids") val ids: TraktSyncIdsDto? = null,
)

// ── DTOs for delete (POST /sync/history/remove) ─────────────────────────

@Serializable
private data class TraktHistoryRemoveRequestDto(
    @SerialName("movies") val movies: List<TraktHistoryMovieRequestDto>? = null,
    @SerialName("shows") val shows: List<TraktHistoryShowRequestDto>? = null,
    @SerialName("episodes") val episodes: List<TraktHistoryEpisodeByIdsRequestDto>? = null,
)
