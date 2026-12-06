package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class DownloadsModelsTest {
    @Test
    fun `logical key keeps numbers for ordinary episodes and movies`() {
        assertEquals("tt1|1|2", downloadLogicalKey("tt1", 1, 2, "tt1:1:2"))
        assertEquals("tt1|1|2", downloadLogicalKey(" tt1 ", 1, 2, null))
        assertEquals("tt1|movie", downloadLogicalKey("tt1", null, null, "tt1"))
        assertEquals("tt1|1|2", item(videoId = "tt1:1:2").logicalContentKey)
    }

    @Test
    fun `logical key of an own-id episode is its id, not its numbers`() {
        val first = item(videoId = "tt1:tvdb:100", season = 1, episode = 2)
        val other = item(videoId = "tt1:tvdb:200", season = 1, episode = 2)
        val renumbered = item(videoId = "tt1:tvdb:100", season = 3, episode = 4)

        assertEquals("tt1|v|tt1:tvdb:100", first.logicalContentKey)
        assertNotEquals(first.logicalContentKey, other.logicalContentKey)
        assertEquals(first.logicalContentKey, renumbered.logicalContentKey)
        assertEquals(first.logicalContentKey, downloadLogicalKey("tt1", 9, 9, "tt1:tvdb:100"))
    }

    @Test
    fun `ordinary episode falls back to numbers`() {
        val download = item(id = "d1", videoId = "tt1:1:2")

        val found = listOf(download).selectPlayableDownload(
            parentMetaId = "tt1",
            seasonNumber = 1,
            episodeNumber = 2,
            videoId = "other-alias",
            isPlayable = { true },
        )

        assertEquals("d1", found?.id)
    }

    @Test
    fun `own-id episode is found by id after renumbering`() {
        val download = item(id = "d1", videoId = "tt1:tvdb:100", season = 1, episode = 2)

        val found = listOf(download).selectPlayableDownload(
            parentMetaId = "tt1",
            seasonNumber = 2,
            episodeNumber = 5,
            videoId = "tt1:tvdb:100",
            isPlayable = { true },
        )

        assertEquals("d1", found?.id)
    }

    @Test
    fun `own-id episode never takes another episode with the same numbers`() {
        val otherEpisode = item(id = "d1", videoId = "tt1:tvdb:200", season = 1, episode = 2)

        val found = listOf(otherEpisode).selectPlayableDownload(
            parentMetaId = "tt1",
            seasonNumber = 1,
            episodeNumber = 2,
            videoId = "tt1:tvdb:100",
            isPlayable = { true },
        )

        assertNull(found)
    }

    @Test
    fun `numbered lookup skips a downloaded own-id episode`() {
        val ownIdDownload = item(id = "d1", videoId = "tt1:tvdb:100", season = 1, episode = 2)
        val numberedDownload = item(id = "d2", videoId = "tt1:1:2", season = 1, episode = 2)

        assertNull(
            listOf(ownIdDownload).selectPlayableDownload(
                parentMetaId = "tt1",
                seasonNumber = 1,
                episodeNumber = 2,
                videoId = "tt1:1:2",
                isPlayable = { true },
            ),
        )
        assertEquals(
            "d2",
            listOf(ownIdDownload, numberedDownload).selectPlayableDownload(
                parentMetaId = "tt1",
                seasonNumber = 1,
                episodeNumber = 2,
                videoId = null,
                isPlayable = { true },
            )?.id,
        )
    }

    @Test
    fun `unplayable downloads are not selected`() {
        val download = item(id = "d1", videoId = "tt1:tvdb:100")

        val found = listOf(download).selectPlayableDownload(
            parentMetaId = "tt1",
            seasonNumber = 1,
            episodeNumber = 2,
            videoId = "tt1:tvdb:100",
            isPlayable = { false },
        )

        assertNull(found)
    }

    private fun item(
        id: String = "download",
        parentMetaId: String = "tt1",
        videoId: String,
        season: Int? = 1,
        episode: Int? = 2,
    ): DownloadItem =
        DownloadItem(
            id = id,
            contentType = "series",
            parentMetaId = parentMetaId,
            parentMetaType = "series",
            videoId = videoId,
            title = "Show",
            seasonNumber = season,
            episodeNumber = episode,
            streamTitle = "Stream",
            providerName = "Provider",
            sourceUrl = "https://example.com/video.mp4",
            fileName = "video.mp4",
            status = DownloadStatus.Completed,
            localFileUri = "file:///video.mp4",
            createdAtEpochMs = 0L,
            updatedAtEpochMs = 0L,
        )
}
