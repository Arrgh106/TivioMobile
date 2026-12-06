package com.nuvio.app.features.player

import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CachedSourceRefreshCandidateTest {
    private val failedUrl = "https://cdn.example.com/dld/old?token=expired"

    @Test
    fun freshLinkOfTheSameAddonIsACandidate() {
        val fresh = StreamItem(name = "4K", url = "https://cdn.example.com/dld/new?token=fresh", addonName = "Torrents", addonId = "addon:torrents")

        assertEquals(fresh, find(listOf(fresh)))
    }

    @Test
    fun streamWithoutUrlIsSkipped() {
        val torrent = StreamItem(name = "4K", infoHash = "abc", addonName = "Torrents", addonId = "addon:torrents")

        assertNull(find(listOf(torrent)))
    }

    @Test
    fun streamWithTheFailedUrlIsSkipped() {
        val stale = StreamItem(name = "4K", url = failedUrl, addonName = "Torrents", addonId = "addon:torrents")

        assertNull(find(listOf(stale)))
    }

    @Test
    fun sameTorrentWinsOverAnotherStreamWithTheSameName() {
        val other = StreamItem(
            name = "4K",
            url = "https://cdn.example.com/other.mkv",
            infoHash = "other",
            addonName = "Torrents",
            addonId = "addon:torrents",
        )
        val same = StreamItem(
            name = "4K HDR",
            url = "https://cdn.example.com/same.mkv",
            infoHash = "abc",
            addonName = "Torrents",
            addonId = "addon:torrents",
            behaviorHints = StreamBehaviorHints(filename = "Movie.mkv"),
        )

        val candidate = find(
            listOf(other, same),
            expectedInfoHash = "abc",
            expectedFilename = "Movie.mkv",
        )

        assertEquals(same, candidate)
    }

    @Test
    fun otherAddonIsNeverACandidate() {
        val other = StreamItem(name = "4K", url = "https://other.example/new.mkv", addonName = "Other", addonId = "addon:other")

        assertNull(find(listOf(other)))
    }

    private fun find(
        streams: List<StreamItem>,
        expectedInfoHash: String? = null,
        expectedFilename: String? = null,
    ) = findCredentialRefreshCandidate(
        streams = streams,
        failedUrl = failedUrl,
        expectedProviderAddonId = "addon:torrents",
        expectedProviderName = "Torrents",
        expectedStreamTitle = "4K",
        expectedBingeGroup = null,
        expectedInfoHash = expectedInfoHash,
        expectedFilename = expectedFilename,
    )
}
