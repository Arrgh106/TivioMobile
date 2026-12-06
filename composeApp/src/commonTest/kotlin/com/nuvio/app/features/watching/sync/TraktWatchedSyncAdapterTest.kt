package com.nuvio.app.features.watching.sync

import com.nuvio.app.features.addons.DefaultRawHttpResponseMaxBytes
import com.nuvio.app.features.addons.RawHttpResponse
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.TivioListLoad
import com.nuvio.app.features.details.TivioSeriesInfo
import com.nuvio.app.features.trakt.TRAKT_WATCHED_MAX_RESPONSE_BODY_BYTES
import com.nuvio.app.features.trakt.TraktWatchedHttpEngine
import com.nuvio.app.features.trakt.TraktWatchedHttpException
import com.nuvio.app.features.trakt.TraktWatchedPageClient
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watched.markKey
import com.nuvio.app.features.watched.watchedItemKey
import com.nuvio.app.features.watched.watchedItemKeys
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TraktWatchedSyncAdapterTest {
    @Test
    fun `watched content ids preserve every Trakt identity in canonical order`() {
        val result = traktWatchedContentIds(
            imdb = "tt1234567",
            tmdb = 123,
            tvdb = 456,
            trakt = 789,
            slug = "example-movie",
        )

        assertEquals(
            listOf("tt1234567", "tmdb:123", "trakt:789", "example-movie", "tvdb:456"),
            result,
        )
    }

    @Test
    fun `movie projection emits one canonical key for every Trakt identity`() {
        val item = watchedItem(id = "tt1234567", type = "movie")

        val projection = buildTraktWatchedProjection(
            listOf(
                TraktWatchedProjectionCandidate(
                    item = item,
                    contentIds = listOf("tt1234567", "tmdb:123", "trakt:789", "example-movie"),
                ),
            ),
        )

        assertEquals(listOf(item), projection.items)
        assertTrue(watchedItemKey("movie", "tmdb:123") in projection.extraWatchedKeys)
        assertTrue(watchedItemKey("movie", "trakt:789") in projection.extraWatchedKeys)
        assertTrue(watchedItemKey("movie", "example-movie") in projection.extraWatchedKeys)
        assertFalse(watchedItemKey("film", "tt1234567") in projection.extraWatchedKeys)
        assertFalse(watchedItemKey("movie", "tt1234567") in projection.extraWatchedKeys)
        assertTrue(
            watchedItemKeys("film", "tmdb:123").any(projection.extraWatchedKeys::contains),
        )
    }

    @Test
    fun `episode projection emits canonical aliases with matching coordinates`() {
        val projection = buildTraktWatchedProjection(
            listOf(
                TraktWatchedProjectionCandidate(
                    item = watchedItem(
                        id = "tt7654321",
                        type = "series",
                        season = 2,
                        episode = 4,
                    ),
                    contentIds = listOf("tt7654321", "tmdb:321", "trakt:987", "example-show"),
                ),
            ),
        )

        assertTrue(watchedItemKey("series", "tmdb:321", 2, 4) in projection.extraWatchedKeys)
        assertTrue(watchedItemKey("series", "trakt:987", 2, 4) in projection.extraWatchedKeys)
        assertTrue(watchedItemKey("series", "example-show", 2, 4) in projection.extraWatchedKeys)
        assertFalse(watchedItemKey("tv", "tt7654321", 2, 4) in projection.extraWatchedKeys)
        assertTrue(
            watchedItemKeys("tvshow", "example-show", 2, 4).any(projection.extraWatchedKeys::contains),
        )
    }

    @Test
    fun `ambiguous show ids are excluded while unique siblings remain usable`() {
        val firstIds = listOf("tt-shared", "tmdb:100", "trakt:1", "first-show")
        val secondIds = listOf("tt-shared", "tmdb:200", "trakt:2", "second-show")
        val ambiguousIds = ambiguousTraktWatchedShowIds(listOf(firstIds, secondIds))
        val safeFirstIds = firstIds.filterNot(ambiguousIds::contains)
        val projection = buildTraktWatchedProjection(
            listOf(
                TraktWatchedProjectionCandidate(
                    item = watchedItem(id = safeFirstIds.first(), type = "series", season = 1, episode = 1),
                    contentIds = safeFirstIds,
                ),
            ),
        )

        assertEquals(setOf("tt-shared"), ambiguousIds)
        assertFalse(watchedItemKey("series", "tt-shared", 1, 1) in projection.extraWatchedKeys)
        assertTrue(watchedItemKey("series", "trakt:1", 1, 1) in projection.extraWatchedKeys)
        assertTrue(watchedItemKey("series", "first-show", 1, 1) in projection.extraWatchedKeys)
    }

    @Test
    fun `watched history responses larger than generic limit remain complete`() = runBlocking {
        val body = "x".repeat(DefaultRawHttpResponseMaxBytes + 1)
        var requestedLimit = 0
        val client = TraktWatchedPageClient(
            TraktWatchedHttpEngine { _, _, maxResponseBodyBytes ->
                requestedLimit = maxResponseBodyBytes
                val truncated = body.length > maxResponseBodyBytes
                RawHttpResponse(
                    status = 200,
                    statusText = "OK",
                    url = "https://api.trakt.tv/sync/watched/shows",
                    body = if (truncated) body.take(maxResponseBodyBytes) else body,
                    headers = emptyMap(),
                )
            },
        )

        val response = client.get(
            url = "https://api.trakt.tv/sync/watched/shows",
            headers = emptyMap(),
        )

        assertEquals(TRAKT_WATCHED_MAX_RESPONSE_BODY_BYTES, requestedLimit)
        assertFalse(response.body.length < body.length)
        assertEquals(body, response.body)
    }

    @Test
    fun `rate limited watched request retries once after retry after`() = runBlocking {
        var attempts = 0
        val delays = mutableListOf<Long>()
        val client = TraktWatchedPageClient(
            engine = TraktWatchedHttpEngine { _, _, _ ->
                attempts += 1
                response(
                    status = if (attempts == 1) 429 else 200,
                    headers = if (attempts == 1) mapOf("Retry-After" to "2") else emptyMap(),
                )
            },
            sleep = delays::add,
        )

        val result = client.get("https://api.trakt.tv/sync/watched/shows", emptyMap())

        assertEquals(200, result.status)
        assertEquals(2, attempts)
        assertEquals(listOf(2_000L), delays)
    }

    @Test
    fun `repeated rate limit becomes a bounded typed failure`() = runBlocking {
        var attempts = 0
        val client = TraktWatchedPageClient(
            engine = TraktWatchedHttpEngine { _, _, _ ->
                attempts += 1
                response(status = 429)
            },
            sleep = {},
        )

        val error = assertFailsWith<TraktWatchedHttpException> {
            client.get("https://api.trakt.tv/sync/watched/shows", emptyMap())
        }

        assertEquals(429, error.status)
        assertEquals(2, attempts)
    }

    private fun response(
        status: Int,
        headers: Map<String, String> = emptyMap(),
    ): RawHttpResponse = RawHttpResponse(
        status = status,
        statusText = "",
        url = "https://api.trakt.tv/sync/watched/shows",
        body = "[]",
        headers = headers,
    )

    @Test
    fun `Trakt mark moves onto the Tivio episode by aired numbers`() {
        val moved = watchedItem(id = "tt0118480", type = "series", season = 1, episode = 3)
            .onTivioList(tivioList())

        assertEquals("tt0118480", moved?.id)
        assertEquals(1, moved?.season)
        assertEquals(2, moved?.episode)
        assertEquals("tt0118480:tvdb:85752", moved?.videoId)
        assertEquals(watchedItemKey("series", "tt0118480", 1, 2, "tt0118480:tvdb:85752"), moved?.markKey)
    }

    @Test
    fun `Trakt mark the Tivio list does not have is left out`() {
        assertNull(watchedItem(id = "tt0118480", type = "series", season = 1, episode = 9).onTivioList(tivioList()))
        assertNull(
            watchedItem(id = "tt0118480", type = "series", season = 1, episode = 3)
                .onTivioList(tivioList().copy(tivioSeries = null)),
        )
    }

    @Test
    fun `Tivio mark keeps Trakt numbering only under the show's other ids`() {
        val moved = watchedItem(id = "tt0118480", type = "series", season = 1, episode = 3)
            .onTivioList(tivioList())!!

        val projection = buildTraktWatchedProjection(
            listOf(
                TraktWatchedProjectionCandidate(
                    item = moved,
                    contentIds = listOf("tt0118480", "tmdb:4629"),
                    trackerSeason = 1,
                    trackerEpisode = 3,
                ),
            ),
        )

        assertEquals(listOf(moved), projection.items)
        assertTrue(watchedItemKey("series", "tmdb:4629", 1, 3) in projection.extraWatchedKeys)
        assertFalse(watchedItemKey("series", "tmdb:4629", 1, 2) in projection.extraWatchedKeys)
        assertFalse(projection.extraWatchedKeys.any { key -> key.startsWith("series:tt0118480:") })
    }

    @Test
    fun `show projection moves marks onto a loaded Tivio list`() {
        val projected = projectTraktShowOnTivio(
            traktCandidates = listOf(traktCandidate(season = 1, episode = 3), traktCandidate(season = 1, episode = 9)),
            listLoad = TivioListLoad.Loaded(tivioList()),
            previousTivioCandidates = null,
        )

        assertEquals(listOf("tt0118480:tvdb:85752"), projected.map { it.item.videoId })
        assertEquals(listOf(3), projected.map { it.trackerEpisode })
    }

    @Test
    fun `show projection keeps Trakt numbering when Tivio has no list`() {
        val trakt = listOf(traktCandidate(season = 1, episode = 3))

        assertEquals(trakt, projectTraktShowOnTivio(trakt, TivioListLoad.NoList, previousTivioCandidates = null))
    }

    @Test
    fun `show projection never emits legacy keys when the Tivio list failed`() {
        val trakt = listOf(traktCandidate(season = 1, episode = 3))
        val previous = projectTraktShowOnTivio(trakt, TivioListLoad.Loaded(tivioList()), previousTivioCandidates = null)

        val kept = projectTraktShowOnTivio(trakt, TivioListLoad.Failed("timed out"), previous)
        val none = projectTraktShowOnTivio(trakt, TivioListLoad.Failed("timed out"), previousTivioCandidates = null)

        assertEquals(previous, kept)
        assertTrue(none.isEmpty())
        val keys = buildTraktWatchedProjection(kept).items.map { it.markKey }
        assertFalse(watchedItemKey("series", "tt0118480", 1, 3) in keys)
        assertTrue(watchedItemKey("series", "tt0118480", 1, 2, "tt0118480:tvdb:85752") in keys)
    }

    private fun traktCandidate(season: Int, episode: Int) = TraktWatchedProjectionCandidate(
        item = watchedItem(id = "tt0118480", type = "series", season = season, episode = episode),
        contentIds = listOf("tt0118480", "tmdb:4629"),
    )

    @Test
    fun `Tivio marks are recognised by their own episode id`() {
        val tivio = watchedItem(id = "tt0118480", type = "series", season = 1, episode = 2)
            .copy(videoId = "tt0118480:tvdb:85752")
        val numbered = watchedItem(id = "tt0118480", type = "series", season = 1, episode = 2)
            .copy(videoId = "tt0118480:1:2")

        assertEquals("tt0118480:tvdb:85752", tivio.tivioEpisodeId())
        assertNull(numbered.tivioEpisodeId())
        assertNull(watchedItem(id = "tt0118480", type = "series", season = 1, episode = 2).tivioEpisodeId())
    }

    private fun tivioList(): MetaDetails = MetaDetails(
        id = "tt0118480",
        type = "series",
        name = "Stargate Kommando SG-1",
        videos = listOf(
            MetaVideo(
                id = "tt0118480:tvdb:7497869", title = "Das Tor zum Universum", season = 1, episode = 1,
                tvdbId = 7497869, airedSeason = 1, airedEpisode = 1,
            ),
            MetaVideo(
                id = "tt0118480:tvdb:85752", title = "Der Feind in mir", season = 1, episode = 2,
                tvdbId = 85752, airedSeason = 1, airedEpisode = 3,
            ),
        ),
        tivioSeries = TivioSeriesInfo(order = "dvd"),
    )

    @Test
    fun `only Tivio episodes Trakt did not find by tvdb id are retried`() {
        val found = TivioHistoryEpisode(
            item = watchedItem(id = "tt0118480", type = "series", season = 1, episode = 1),
            episode = com.nuvio.app.features.tracking.TivioTrackerEpisode(tvdbId = 7497869, airedSeason = 1, airedEpisode = 1),
            watchedAt = null,
        )
        val missing = TivioHistoryEpisode(
            item = watchedItem(id = "tt0118480", type = "series", season = 1, episode = 2),
            episode = com.nuvio.app.features.tracking.TivioTrackerEpisode(tvdbId = 85752, airedSeason = 1, airedEpisode = 3),
            watchedAt = null,
        )

        assertEquals(listOf(missing), tivioEpisodesNotFoundByTvdbId(listOf(found, missing), setOf(85752L)))
        assertTrue(tivioEpisodesNotFoundByTvdbId(listOf(found, missing), emptySet()).isEmpty())
    }

    private fun watchedItem(
        id: String,
        type: String,
        season: Int? = null,
        episode: Int? = null,
    ): WatchedItem = WatchedItem(
        id = id,
        type = type,
        name = id,
        season = season,
        episode = episode,
        markedAtEpochMs = 1L,
    )
}
