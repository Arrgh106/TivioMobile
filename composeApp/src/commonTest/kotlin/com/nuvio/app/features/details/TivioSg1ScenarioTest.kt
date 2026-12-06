package com.nuvio.app.features.details

import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import com.nuvio.app.features.tmdb.TmdbEnrichment
import com.nuvio.app.features.tmdb.TmdbEpisodeEnrichment
import com.nuvio.app.features.tmdb.TmdbMetadataService
import com.nuvio.app.features.tmdb.TmdbSettings
import com.nuvio.app.features.watched.StoredWatchedPayload
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watched.markKey
import com.nuvio.app.features.watched.mergeWatchedSnapshot
import com.nuvio.app.features.watched.watchedItemKey
import com.nuvio.app.features.watched.watchedItemKeys
import com.nuvio.app.features.watching.domain.WatchingContentRef
import com.nuvio.app.features.watching.domain.WatchingReleasedEpisode
import com.nuvio.app.features.watching.domain.buildPlaybackVideoId
import com.nuvio.app.features.watching.domain.nextReleasedEpisodeAfter
import com.nuvio.app.features.watching.domain.stableEpisodeId
import com.nuvio.app.features.watching.sync.ProgressSyncRecord
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.buildWatchProgressKey
import com.nuvio.app.features.watchprogress.resolveProgressForVideo
import com.nuvio.app.features.watchprogress.resolvedProgressKey
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * End-to-end scenarios for a Tivio episode list (TheTVDB, DVD order), built from a realistic
 * meta answer for Stargate SG-1 parsed by the real [MetaDetailsParser]:
 * season 1 has 21 episodes in DVD order (S1E2 aired as 1x3), S1E3 is not in the library,
 * a season 0 special sits between seasons 1 and 2 in the list, season 2 follows.
 */
class TivioSg1ScenarioTest {

    // 1. Parsing and playback ids

    @Test
    fun `tivio list parses all 21 season one episodes with their own ids`() {
        val meta = tivioMeta()

        assertTrue(meta.usesStableEpisodeIds)
        assertEquals(
            TivioSeriesInfo(
                order = "dvd",
                orderSource = "tvdb",
                attribution = "Daten von TheTVDB.com",
                attributionUrl = "https://thetvdb.com",
            ),
            meta.tivioSeries,
        )
        val seasonOne = meta.videos.filter { it.season == 1 }
        assertEquals(21, seasonOne.size)
        assertEquals((1..21).toList(), seasonOne.map { it.episode })
        assertEquals(S1E1, seasonOne[0].id)
        assertEquals(S1E2, seasonOne[1].id)
        assertTrue(
            meta.videos.all { video -> Regex("tt0118480:tvdb:\\d+").matches(video.id) },
            "Every episode keeps Tivio's own id",
        )

        val pilot = assertNotNull(meta.videoById(S1E1))
        assertEquals(7497869L, pilot.tvdbId)
        assertEquals(1, pilot.airedSeason)
        assertEquals(1, pilot.airedEpisode)
        val second = assertNotNull(meta.videoById(S1E2))
        assertEquals(1 to 3, meta.outsideSeasonEpisode(second), "Outside services get the aired numbers")
    }

    @Test
    fun `S1E1 is played by its own id, never by numbers`() {
        val meta = tivioMeta()
        val content = WatchingContentRef(type = meta.type, id = meta.id)
        val pilot = assertNotNull(meta.videoById(S1E1))

        assertEquals(S1E1, stableEpisodeId(meta.id, pilot.season, pilot.episode, pilot.id))
        assertEquals(S1E1, buildPlaybackVideoId(content, pilot.season, pilot.episode, pilot.id))
        meta.videos.forEach { video ->
            val playbackId = buildPlaybackVideoId(content, video.season, video.episode, video.id)
            assertEquals(video.id, playbackId)
            assertFalse(playbackId == "${meta.id}:${video.season}:${video.episode}")
        }

        val action = assertNotNull(meta.seriesPrimaryAction(entries = emptyList(), watchedItems = emptyList(), todayIsoDate = TODAY))
        assertEquals(S1E1, action.videoId)
        assertTrue(action.videoId != "tt0118480:1:1")
        assertEquals(S1E1, meta.videoForAction(action.videoId, action.seasonNumber, action.episodeNumber)?.id)
    }

    // 2. Next episode

    @Test
    fun `next episode after S1E1 is the DVD order's second episode`() {
        val meta = tivioMeta()

        assertEquals(S1E2, meta.nextReleasedEpisodeAfter(1, 1, TODAY, videoId = S1E1)?.id)
        assertEquals(
            S1E2,
            PlayerNextEpisodeRules.resolveNextEpisode(
                videos = meta.videos,
                currentSeason = 1,
                currentEpisode = 1,
                currentVideoId = S1E1,
                episodeIdsAreStable = true,
            )?.id,
        )
    }

    @Test
    fun `next episode after S1E21 crosses to season two and skips the special`() {
        val meta = tivioMeta()
        val finale = assertNotNull(meta.videoById(S1E21))
        assertEquals(1 to 21, finale.season to finale.episode)

        assertEquals(S2E1, meta.nextReleasedEpisodeAfter(1, 21, TODAY, videoId = S1E21)?.id)
        assertEquals(
            S2E1,
            PlayerNextEpisodeRules.resolveNextEpisode(
                videos = meta.videos,
                currentSeason = 1,
                currentEpisode = 21,
                currentVideoId = S1E21,
                episodeIdsAreStable = true,
            )?.id,
        )
        val action = assertNotNull(
            meta.seriesPrimaryAction(
                entries = emptyList(),
                watchedItems = listOf(watchedItem(meta, S1E21, markedAtEpochMs = 1_000L)),
                todayIsoDate = TODAY,
            ),
        )
        assertEquals(S2E1, action.videoId)
        assertEquals(2 to 1, action.seasonNumber to action.episodeNumber)
    }

    // 3. Continue Watching after a restart

    @Test
    fun `completed progress stored by video id resolves after restart and next-up follows`() {
        val meta = tivioMeta()
        val watched = assertNotNull(meta.videoById(S1E2))
        val local = progressEntry(videoId = watched.id, season = 1, episode = 2, positionMs = DURATION_MS)
        val key = local.resolvedProgressKey()

        assertEquals("tt0118480_v_$S1E2", key)
        // The row key does not depend on numbers: same row whatever the episode was numbered.
        assertEquals(key, buildWatchProgressKey(SERIES, 1, 2, watched.id))
        assertEquals(key, buildWatchProgressKey(SERIES, 1, 3, watched.id))
        assertEquals(key, buildWatchProgressKey(SERIES, null, null, watched.id))

        // Restart: the local row comes back from storage, the server row carries only the video id.
        val restoredLocal = json.decodeFromString(
            WatchProgressEntry.serializer(),
            json.encodeToString(WatchProgressEntry.serializer(), local),
        )
        val serverRow = ProgressSyncRecord(
            contentId = SERIES,
            contentType = "series",
            videoId = watched.id,
            position = DURATION_MS,
            duration = DURATION_MS,
            lastWatched = 2_000L,
        )
        val merged = WatchProgressRepository.mergeWatchProgressEntriesPreservingUnsynced(
            serverEntries = listOf(serverRow),
            localEntries = listOf(restoredLocal),
            dirtyProgressKeys = emptySet(),
        )

        assertEquals(setOf(key), merged.keys, "One row for the episode, no duplicate by numbers")
        val entries = merged.values.toList()
        val resolved = assertNotNull(entries.resolveProgressForVideo(watched.id, SERIES, 1, 2))
        assertTrue(resolved.isCompleted)

        assertEquals(S1E3, meta.nextReleasedEpisodeAfter(resolved, TODAY)?.id)
        val action = assertNotNull(meta.seriesPrimaryAction(entries = entries, watchedItems = emptyList(), todayIsoDate = TODAY))
        assertEquals(S1E3, action.videoId)
        assertEquals(1 to 3, action.seasonNumber to action.episodeNumber)
        assertNull(action.resumePositionMs)
    }

    @Test
    fun `unfinished progress with stale numbers resumes the same episode after restart`() {
        val meta = tivioMeta()
        // Saved while the episode was numbered 1x3 (aired order); the DVD list shows it as 1x2 now.
        val stale = progressEntry(videoId = S1E2, season = 1, episode = 3, positionMs = 600_000L)
        val restored = json.decodeFromString(
            WatchProgressEntry.serializer(),
            json.encodeToString(WatchProgressEntry.serializer(), stale),
        )

        val resolved = assertNotNull(listOf(restored).resolveProgressForVideo(S1E2, SERIES, 1, 2))
        assertEquals(S1E2, resolved.videoId)
        assertNull(
            listOf(restored).resolveProgressForVideo(S1E3, SERIES, 1, 3),
            "The episode now numbered 1x3 does not inherit the stale row",
        )

        val action = assertNotNull(meta.seriesPrimaryAction(entries = listOf(restored), watchedItems = emptyList(), todayIsoDate = TODAY))
        assertEquals(S1E2, action.videoId)
        assertEquals(600_000L, action.resumePositionMs)
        // The label shows today's numbers, not the ones the row was saved under.
        assertEquals(1, action.seasonNumber)
        assertEquals(2, action.episodeNumber)
        assertEquals(S1E2, meta.videoForAction(action.videoId, action.seasonNumber, action.episodeNumber)?.id)
    }

    @Test
    fun `watched mark stored by video id survives a restart and drives next-up`() {
        val meta = tivioMeta()
        val withNumbers = watchedItem(meta, S1E2, markedAtEpochMs = 1_000L)
        val idOnly = withNumbers.copy(season = null, episode = null)

        assertEquals("series:tt0118480:v:$S1E2", withNumbers.markKey)
        assertEquals(withNumbers.markKey, idOnly.markKey)
        assertEquals(withNumbers.markKey, watchedItemKey("series", SERIES, 1, 3, S1E2))

        listOf(withNumbers, idOnly).forEach { item ->
            val stored = StoredWatchedPayload(items = listOf(item), dirtyWatchedKeys = setOf(item.markKey))
            val restored = json.decodeFromString(
                StoredWatchedPayload.serializer(),
                json.encodeToString(StoredWatchedPayload.serializer(), stored),
            )
            val restoredItem = restored.items.single()
            assertEquals(S1E2, restoredItem.videoId)
            assertEquals(item.markKey, restoredItem.markKey)
            assertTrue(restoredItem.markKey in restored.dirtyWatchedKeys)

            val action = assertNotNull(
                meta.seriesPrimaryAction(entries = emptyList(), watchedItems = restored.items, todayIsoDate = TODAY),
            )
            assertEquals(S1E3, action.videoId)
            assertEquals(1 to 3, action.seasonNumber to action.episodeNumber)
        }
    }

    // 4. Tivio 404: Cinemeta fallback keeps the old numbering

    @Test
    fun `cinemeta fallback after a tivio 404 keeps numbered playback ids`() {
        assertEquals(TivioMetaResponse.NoList, classifyTivioMetaResponse(status = 404, body = ""))
        val meta = MetaDetailsParser.parse(cinemetaFallbackJson())
        val content = WatchingContentRef(type = meta.type, id = meta.id)

        assertNull(meta.tivioSeries)
        assertFalse(meta.usesStableEpisodeIds)
        meta.videos.forEach { video ->
            assertNull(stableEpisodeId(meta.id, video.season, video.episode, video.id))
            assertNull(video.inLibrary)
            assertEquals("${meta.id}:${video.season}:${video.episode}", buildPlaybackVideoId(content, video.season, video.episode, video.id))
        }
        val pilot = meta.videos.first { it.season == 1 && it.episode == 1 }
        assertEquals("tt0118480:1:1", buildPlaybackVideoId(content, 1, 1, pilot.id))
        assertEquals("tt0118480:1:1", buildPlaybackVideoId(content, 1, 1))
        assertEquals("tt0118480_s1e1", buildWatchProgressKey(SERIES, 1, 1, pilot.id))
        assertEquals("series:tt0118480:1:1", watchedItemKey("series", SERIES, 1, 1, pilot.id))
        assertEquals(1 to 1, meta.outsideSeasonEpisode(pilot))

        val action = assertNotNull(meta.seriesPrimaryAction(entries = emptyList(), watchedItems = emptyList(), todayIsoDate = TODAY))
        assertEquals("tt0118480:1:1", action.videoId)
        assertEquals("tt0118480:1:2", meta.nextReleasedEpisodeAfter(1, 1, TODAY)?.id)
    }

    @Test
    fun `tivio episode is never placed by numbers on the cinemeta fallback list`() {
        val fallback = MetaDetailsParser.parse(cinemetaFallbackJson())
        // Watched DVD 1x2 (aired 1x3) while Tivio is down: the numbers belong to another episode here.
        assertNull(fallback.nextReleasedEpisodeAfter(1, 2, TODAY, videoId = S1E2))
        assertNull(fallback.videoForAction(S1E2, 1, 2))
        assertNull(
            nextReleasedEpisodeAfter(
                content = WatchingContentRef(type = fallback.type, id = fallback.id),
                episodes = fallback.videos.map { video ->
                    WatchingReleasedEpisode(
                        seasonNumber = video.season,
                        episodeNumber = video.episode,
                        videoId = video.id,
                        releasedDate = video.released,
                    )
                },
                seasonNumber = 1,
                episodeNumber = 2,
                todayIsoDate = TODAY,
                videoId = S1E2,
            ),
        )
    }

    // 5. Watched sync without Trakt

    @Test
    fun `watched mark synced from another device matches that episode by video id after a reorder`() {
        val deviceA = tivioMeta()
        val pushed = watchedItem(deviceA, S1E2, markedAtEpochMs = 5_000L)
        assertEquals(1 to 2, pushed.season to pushed.episode)

        // Device B loads the list after TheTVDB swapped 1x2 and 1x3 in the DVD order.
        val deviceB = tivioMeta(reordered = true)
        assertEquals(1 to 3, deviceB.videoById(S1E2)?.let { it.season to it.episode })
        assertEquals(S1E3, deviceB.videos.single { it.season == 1 && it.episode == 2 }.id)

        // What device B pulls: the same row with its video_id (SupabaseWatchedSyncAdapter.pull).
        val pulled = WatchedItem(
            id = pushed.id,
            type = pushed.type,
            name = pushed.name,
            season = pushed.season,
            episode = pushed.episode,
            videoId = pushed.videoId,
            markedAtEpochMs = pushed.markedAtEpochMs,
        )
        val merged = mergeWatchedSnapshot(serverItems = listOf(pulled), localItems = emptyList(), dirtyKeys = emptySet())
        val watchedKeys = merged.items.keys
        assertEquals(setOf(pushed.markKey), watchedKeys)

        fun watchedOnB(video: MetaVideo): Boolean =
            watchedItemKeys(deviceB.type, deviceB.id, video.season, video.episode, video.id).any(watchedKeys::contains)

        assertEquals(listOf(S1E2), deviceB.videos.filter(::watchedOnB).map(MetaVideo::id))
        assertFalse(
            watchedOnB(deviceB.videos.single { it.season == 1 && it.episode == 2 }),
            "The episode that took over the numbers 1x2 is not watched",
        )

        val action = assertNotNull(
            deviceB.seriesPrimaryAction(entries = emptyList(), watchedItems = merged.items.values.toList(), todayIsoDate = TODAY),
        )
        assertEquals(S1E4, action.videoId, "Next-up follows device B's order after the watched episode")
    }

    // 6. TMDB enrichment on a Tivio list

    @Test
    fun `tmdb enrichment keeps tivio episodes and fills only header gaps`() {
        val tivio = tivioMeta()
        assertNull(tivio.logo, "Fixture has no logo: a gap TMDB may fill")
        val enrichment = TmdbEnrichment(
            localizedTitle = "Stargate SG-1",
            description = "TMDB overview",
            genres = listOf("Sci-Fi & Fantasy"),
            backdrop = "https://image.tmdb.org/backdrop.jpg",
            logo = "https://image.tmdb.org/logo.png",
            poster = "https://image.tmdb.org/poster.jpg",
            people = listOf(MetaPerson(name = "Richard Dean Anderson", role = "Jack O'Neill")),
            director = emptyList(),
            writer = emptyList(),
            releaseInfo = "1997",
            rating = 8.0,
            runtimeMinutes = 44,
            ageRating = "TV-PG",
            status = "Ended",
            countries = listOf("US"),
            language = "en",
            productionCompanies = emptyList(),
            networks = emptyList(),
        )
        // TMDB numbers by airing: its 1x2 is Tivio's 1x3 and the other way round.
        val tmdbEpisodes = mapOf(
            (1 to 1) to TmdbEpisodeEnrichment(title = "Children of the Gods", overview = "tmdb", thumbnail = "tmdb-1", seasonPoster = "tmdb-s1", airDate = "1997-07-27", runtimeMinutes = 93),
            (1 to 2) to TmdbEpisodeEnrichment(title = "The Enemy Within", overview = "tmdb", thumbnail = "tmdb-2", seasonPoster = "tmdb-s1", airDate = "1997-08-01", runtimeMinutes = 44),
            (1 to 3) to TmdbEpisodeEnrichment(title = "Emancipation", overview = "tmdb", thumbnail = "tmdb-3", seasonPoster = "tmdb-s1", airDate = "1997-08-08", runtimeMinutes = 44),
        )
        val settings = TmdbSettings(enabled = true, useMoreLikeThis = false, useCollections = false)
        // Header-only settings as used for Tivio lists, and full settings to prove the guard alone holds.
        listOf(settings.copy(useEpisodes = false, useSeasonPosters = false), settings).forEach { appliedSettings ->
            val result = with(TmdbMetadataService) {
                applyEnrichment(tivio, enrichment, tmdbEpisodes, appliedSettings).keepingTivioFields(tivio)
            }

            assertEquals(tivio.videos, result.videos)
            assertEquals("Das Tor zum Universum", result.videoById(S1E1)?.title)
            assertEquals("Der Feind in mir", result.videoById(S1E2)?.title)
            assertEquals(1 to 2, result.videoById(S1E2)?.let { it.season to it.episode })
            assertEquals(tivio.seasonPosters, result.seasonPosters)
            assertEquals(tivio.tivioSeries, result.tivioSeries)
            assertTrue(result.usesStableEpisodeIds)
            assertEquals(tivio.name, result.name)
            assertEquals(tivio.description, result.description)
            assertEquals(tivio.poster, result.poster)
            assertEquals(tivio.genres, result.genres)
            assertEquals("https://image.tmdb.org/logo.png", result.logo)
            assertEquals(listOf("Richard Dean Anderson"), result.cast.map(MetaPerson::name))
        }
    }

    // 7. Episode missing from the library

    @Test
    fun `episode not in the library stays released, playable and next`() {
        val meta = tivioMeta()
        val missing = assertNotNull(meta.videoById(S1E3))

        assertEquals(false, missing.inLibrary)
        assertTrue(missing.available, "available:false from Tivio must not mean unreleased")
        assertTrue(missing.isReleasedBy(TODAY))
        assertTrue(meta.videos.filter { it.id != S1E3 }.all { it.inLibrary == true })
        assertTrue(missing in meta.sortedPlayableEpisodes())

        assertEquals(S1E3, meta.nextReleasedEpisodeAfter(1, 2, TODAY, videoId = S1E2)?.id)
        assertEquals(
            S1E3,
            PlayerNextEpisodeRules.resolveNextEpisode(
                videos = meta.videos,
                currentSeason = 1,
                currentEpisode = 2,
                currentVideoId = S1E2,
                episodeIdsAreStable = true,
            )?.id,
        )
        val action = assertNotNull(
            meta.seriesPrimaryAction(
                entries = emptyList(),
                watchedItems = listOf(watchedItem(meta, S1E2, markedAtEpochMs = 1_000L)),
                todayIsoDate = TODAY,
            ),
        )
        assertEquals(S1E3, action.videoId)
        assertEquals(S1E3, meta.videoForAction(action.videoId, action.seasonNumber, action.episodeNumber)?.id)
    }

    // Fixtures

    private val json = Json { ignoreUnknownKeys = true }

    private fun tivioMeta(reordered: Boolean = false): MetaDetails = MetaDetailsParser.parse(tivioSeriesJson(reordered))

    private fun watchedItem(meta: MetaDetails, videoId: String, markedAtEpochMs: Long): WatchedItem {
        val video = assertNotNull(meta.videoById(videoId))
        return WatchedItem(
            id = meta.id,
            type = meta.type,
            name = video.title,
            season = video.season,
            episode = video.episode,
            videoId = video.id,
            markedAtEpochMs = markedAtEpochMs,
        )
    }

    private fun progressEntry(videoId: String, season: Int?, episode: Int?, positionMs: Long): WatchProgressEntry =
        WatchProgressEntry(
            contentType = "series",
            parentMetaId = SERIES,
            parentMetaType = "series",
            videoId = videoId,
            title = "Stargate Kommando SG-1",
            seasonNumber = season,
            episodeNumber = episode,
            lastPositionMs = positionMs,
            durationMs = DURATION_MS,
            lastUpdatedEpochMs = 1_000L,
            isCompleted = positionMs >= DURATION_MS,
        )

    private data class FixtureEpisode(
        val tvdbId: Long,
        val season: Int,
        val episode: Int,
        val airedSeason: Int,
        val airedEpisode: Int,
        val title: String,
        val released: String,
        val available: Boolean = true,
    )

    /** Tivio's answer for `GET {addon}/meta/series/tt0118480.json`, in list order. */
    private fun tivioSeriesJson(reordered: Boolean): String {
        val seasonOne = (1..21).map { number ->
            val tvdbId = when (number) {
                1 -> 7497869L
                2 -> 85752L
                else -> 85750L + number
            }
            val title = when (number) {
                1 -> "Das Tor zum Universum"
                2 -> "Der Feind in mir"
                else -> "Episode $number"
            }
            // 1x2 aired as 1x3 and 1x3 as 1x2 (DVD order differs from airing).
            val aired = when (number) {
                2 -> 3
                3 -> 2
                else -> number
            }
            FixtureEpisode(
                tvdbId = tvdbId,
                season = 1,
                episode = number,
                airedSeason = 1,
                airedEpisode = aired,
                title = title,
                released = if (number == 1) "1997-07-27T00:00:00Z" else "1997-08-${pad(number)}T00:00:00Z",
                available = number != 3,
            )
        }.let { episodes ->
            if (!reordered) {
                episodes
            } else {
                // A later TVDB edit swaps the DVD positions of 85752 and 85753.
                episodes.map { episode ->
                    when (episode.tvdbId) {
                        85752L -> episode.copy(episode = 3)
                        85753L -> episode.copy(episode = 2)
                        else -> episode
                    }
                }.sortedBy(FixtureEpisode::episode)
            }
        }
        val special = FixtureEpisode(300001L, 0, 1, 0, 1, "Hinter den Kulissen", "1998-03-01T00:00:00Z")
        val seasonTwo = (1..3).map { number ->
            FixtureEpisode(85800L + number, 2, number, 2, number, "Staffel 2 Episode $number", "1998-06-${pad(number)}T00:00:00Z")
        }
        val videos = (seasonOne + special + seasonTwo).joinToString(separator = ",\n") { episode ->
            """
            {"id":"$SERIES:tvdb:${episode.tvdbId}","title":"${episode.title}","season":${episode.season},"episode":${episode.episode},
             "released":"${episode.released}","overview":"…","thumbnail":"https://artworks.thetvdb.com/episodes/${episode.tvdbId}.jpg",
             "runtime":44,"available":${episode.available},"tvdb_id":${episode.tvdbId},
             "aired_season":${episode.airedSeason},"aired_episode":${episode.airedEpisode}}
            """.trimIndent()
        }
        return """
            {"meta":{
              "id":"$SERIES","type":"series","name":"Stargate Kommando SG-1",
              "description":"Ein uraltes Tor verbindet die Erde mit fernen Welten.",
              "poster":"https://artworks.thetvdb.com/posters/72449.jpg",
              "background":"https://artworks.thetvdb.com/fanart/72449.jpg",
              "releaseInfo":"1997–2007","genres":["Science-Fiction"],"imdbRating":"8.4","runtime":"44 min",
              "videos":[
            $videos
              ],
              "behaviorHints":{"tivio":{"order":"dvd","order_source":"tvdb",
                 "attribution":"Daten von TheTVDB.com","attribution_url":"https://thetvdb.com"}}
            }}
        """.trimIndent()
    }

    /** Cinemeta's answer used when Tivio has no list (404): numbered ids, no `behaviorHints.tivio`. */
    private fun cinemetaFallbackJson(): String {
        val videos = (listOf(0 to 1) + (1..3).map { 1 to it } + (1..2).map { 2 to it }).joinToString(",\n") { (season, episode) ->
            """{"id":"$SERIES:$season:$episode","name":"S$season E$episode","season":$season,"episode":$episode,"released":"1998-01-${pad(episode)}T00:00:00.000Z"}"""
        }
        return """
            {"meta":{"id":"$SERIES","type":"series","name":"Stargate SG-1","videos":[
            $videos
            ]}}
        """.trimIndent()
    }

    private fun pad(number: Int): String = number.toString().padStart(2, '0')

    private companion object {
        const val TODAY = "2026-12-06"
        const val DURATION_MS = 2_640_000L
        const val SERIES = "tt0118480"
        const val S1E1 = "tt0118480:tvdb:7497869"
        const val S1E2 = "tt0118480:tvdb:85752"
        const val S1E3 = "tt0118480:tvdb:85753"
        const val S1E4 = "tt0118480:tvdb:85754"
        const val S1E21 = "tt0118480:tvdb:85771"
        const val S2E1 = "tt0118480:tvdb:85801"
    }
}
