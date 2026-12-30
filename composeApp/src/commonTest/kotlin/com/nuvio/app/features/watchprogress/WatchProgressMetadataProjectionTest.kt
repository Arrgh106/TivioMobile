package com.nuvio.app.features.watchprogress

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.tracking.WatchProgressSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WatchProgressMetadataProjectionTest {
    @Test
    fun `provider metadata enriches display fields without replacing progress ownership`() {
        val raw = entry(source = WatchProgressSourceSimklPlayback)
        val overlay = ProviderProgressMetadataOverlay()
        overlay.put(
            source = WatchProgressSource.SIMKL,
            key = raw.metadataKey(),
            metadata = metadata(),
        )

        val enriched = overlay.project(
            source = WatchProgressSource.SIMKL,
            entries = listOf(raw),
        ).single()

        assertEquals("Addon title", enriched.title)
        assertEquals("addon-poster", enriched.poster)
        assertEquals("addon-background", enriched.background)
        assertEquals("addon-logo", enriched.logo)
        assertEquals("Episode title", enriched.episodeTitle)
        assertEquals("episode-thumbnail", enriched.episodeThumbnail)
        assertEquals("Episode overview", enriched.pauseDescription)
        assertEquals(raw.progressKey, enriched.progressKey)
        assertEquals(raw.progressPercent, enriched.progressPercent)
        assertEquals(raw.lastPositionMs, enriched.lastPositionMs)
        assertEquals(raw.source, enriched.source)
    }

    @Test
    fun `provider metadata never crosses source boundaries`() {
        val raw = entry(source = WatchProgressSourceSimklPlayback)
        val overlay = ProviderProgressMetadataOverlay()
        overlay.put(
            source = WatchProgressSource.SIMKL,
            key = raw.metadataKey(),
            metadata = metadata(),
        )

        val projected = overlay.project(
            source = WatchProgressSource.TRAKT,
            entries = listOf(raw),
        ).single()

        assertEquals(raw, projected)
        assertNull(projected.background)
        assertNull(projected.episodeThumbnail)
    }

    @Test
    fun `a raw id is never a display title`() {
        assertNull(continueWatchingDisplayTitleOrNull(title = "tt0806910", parentMetaId = "tt0806910"))
        assertNull(continueWatchingDisplayTitleOrNull(title = " TT0806910 ", parentMetaId = "tt0806910"))
        assertNull(
            continueWatchingDisplayTitleOrNull(
                title = "tt0806910:tvdb:11323056",
                parentMetaId = "tt0806910",
                videoId = "tt0806910:tvdb:11323056",
            ),
        )
        assertNull(continueWatchingDisplayTitleOrNull(title = "tt1234567", parentMetaId = "other"))
        assertNull(continueWatchingDisplayTitleOrNull(title = "tmdb:1399", parentMetaId = "other"))
        assertNull(continueWatchingDisplayTitleOrNull(title = "   ", parentMetaId = "tt0806910"))
        assertNull(continueWatchingDisplayTitleOrNull(title = null, parentMetaId = "tt0806910"))
    }

    @Test
    fun `a real title is kept for display`() {
        assertEquals("Tatort", continueWatchingDisplayTitleOrNull(title = " Tatort ", parentMetaId = "tt0806910"))
        assertEquals("Kitsu: The Movie", continueWatchingDisplayTitleOrNull(title = "Kitsu: The Movie", parentMetaId = "x"))
        assertEquals("1923", continueWatchingDisplayTitleOrNull(title = "1923", parentMetaId = "tt19580580"))
    }

    @Test
    fun `an entry titled with its video id still needs metadata`() {
        val entry = entry(source = WatchProgressSourceLocal).copy(
            title = "tt1234567:1:2",
            poster = "poster",
            background = "background",
        )
        assertTrue(entry.needsRemoteMetadataEnrichment())
        assertFalse(entry.copy(title = "Show").needsRemoteMetadataEnrichment())
    }

    @Test
    fun `failed metadata lookups back off for a while and are never final`() {
        val backoff = WatchProgressMetadataBackoff()
        backoff.recordFailure(listOf("v1"), nowEpochMs = 1_000L)

        assertEquals(11_000L, backoff.nextAutoRetryAtOrNull())
        assertTrue(backoff.isBackedOff("v1", nowEpochMs = 10_999L))
        assertFalse(backoff.isBackedOff("v1", nowEpochMs = 11_000L))
        assertFalse(backoff.isBackedOff("v2", nowEpochMs = 1_000L))

        // Three failures get an automatic retry each (10 s, 20 s, 40 s) ...
        assertTrue(backoff.consumeDueAutoRetries(nowEpochMs = 11_000L))
        assertNull(backoff.nextAutoRetryAtOrNull())
        backoff.recordFailure(listOf("v1"), nowEpochMs = 11_000L)
        assertEquals(31_000L, backoff.nextAutoRetryAtOrNull())
        backoff.consumeDueAutoRetries(nowEpochMs = 31_000L)
        backoff.recordFailure(listOf("v1"), nowEpochMs = 31_000L)
        assertEquals(71_000L, backoff.nextAutoRetryAtOrNull())
        backoff.consumeDueAutoRetries(nowEpochMs = 71_000L)
        // ... the fourth none, but the row is still looked up again once its 80 s wait is over.
        backoff.recordFailure(listOf("v1"), nowEpochMs = 71_000L)
        assertNull(backoff.nextAutoRetryAtOrNull())
        assertTrue(backoff.isBackedOff("v1", nowEpochMs = 150_999L))
        assertFalse(backoff.isBackedOff("v1", nowEpochMs = 151_000L))

        backoff.recordSuccess(listOf("v1"))
        assertFalse(backoff.isBackedOff("v1", nowEpochMs = 71_001L))
        backoff.recordFailure(listOf("v1"), nowEpochMs = 200_000L)
        assertEquals(210_000L, backoff.nextAutoRetryAtOrNull())
    }

    @Test
    fun `a cancelled run keeps the retry of an earlier row scheduled`() {
        val backoff = WatchProgressMetadataBackoff()
        backoff.recordFailure(listOf("v1"), nowEpochMs = 0L)
        // A new run starts (v1 is still backed off, so it is not asked) and is cancelled before
        // recording anything: the schedule still comes from v1's pending retry.
        assertEquals(10_000L, backoff.nextAutoRetryAtOrNull())
        // A due-time check before v1 is due does not use up its retry.
        assertFalse(backoff.consumeDueAutoRetries(nowEpochMs = 9_999L))
        assertEquals(10_000L, backoff.nextAutoRetryAtOrNull())
    }

    @Test
    fun `a later shorter failure does not drop a pending longer retry`() {
        val backoff = WatchProgressMetadataBackoff()
        backoff.recordFailure(listOf("long"), nowEpochMs = 0L)
        backoff.consumeDueAutoRetries(nowEpochMs = 10_000L)
        backoff.recordFailure(listOf("long"), nowEpochMs = 10_000L)
        assertEquals(30_000L, backoff.nextAutoRetryAtOrNull())

        backoff.recordFailure(listOf("short"), nowEpochMs = 12_000L)
        assertEquals(22_000L, backoff.nextAutoRetryAtOrNull())

        assertTrue(backoff.consumeDueAutoRetries(nowEpochMs = 22_000L))
        assertEquals(30_000L, backoff.nextAutoRetryAtOrNull())
        assertTrue(backoff.consumeDueAutoRetries(nowEpochMs = 30_000L))
        assertNull(backoff.nextAutoRetryAtOrNull())
    }

    @Test
    fun `metadata retry waits start at 10 s and double up to a cap`() {
        assertEquals(10_000L, watchProgressMetadataRetryDelayMs(1))
        assertEquals(20_000L, watchProgressMetadataRetryDelayMs(2))
        assertEquals(40_000L, watchProgressMetadataRetryDelayMs(3))
        assertEquals(320_000L, watchProgressMetadataRetryDelayMs(6))
        assertEquals(WATCH_PROGRESS_METADATA_MAX_RETRY_DELAY_MS, watchProgressMetadataRetryDelayMs(7))
        assertEquals(WATCH_PROGRESS_METADATA_MAX_RETRY_DELAY_MS, watchProgressMetadataRetryDelayMs(100))
    }

    private fun entry(source: String): WatchProgressEntry = WatchProgressEntry(
        contentType = "series",
        parentMetaId = "tt1234567",
        parentMetaType = "series",
        videoId = "tt1234567:1:2",
        title = "Simkl title",
        poster = "simkl-poster",
        seasonNumber = 1,
        episodeNumber = 2,
        lastPositionMs = 40_000L,
        durationMs = 100_000L,
        lastUpdatedEpochMs = 500L,
        progressPercent = 40f,
        source = source,
        progressKey = "simkl-playback:10",
    )

    private fun metadata(): MetaDetails = MetaDetails(
        id = "tt1234567",
        type = "series",
        name = "Addon title",
        poster = "addon-poster",
        background = "addon-background",
        logo = "addon-logo",
        description = "Show overview",
        videos = listOf(
            MetaVideo(
                id = "tt1234567:1:2",
                title = "Episode title",
                thumbnail = "episode-thumbnail",
                season = 1,
                episode = 2,
                overview = "Episode overview",
            ),
        ),
    )
}
