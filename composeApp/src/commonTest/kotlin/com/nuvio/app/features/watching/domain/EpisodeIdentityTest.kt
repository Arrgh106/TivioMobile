package com.nuvio.app.features.watching.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The contract's `video_id` rule: `^(tt[0-9]+|tvdb:[0-9]+|tmdb:[0-9]+):(tvdb|tmdb):[0-9]+$` after trimming. */
class EpisodeIdentityTest {
    @Test
    fun `every series and list form is an own episode id`() {
        val valid = listOf(
            "tt0118480" to "tt0118480:tvdb:7497869",
            "tvdb:72449" to "tvdb:72449:tvdb:7497869",
            "tmdb:4629" to "tmdb:4629:tvdb:7497869",
            "tt0118480" to "tt0118480:tmdb:334079",
            "tmdb:4629" to "tmdb:4629:tmdb:334079",
            "tvdb:72449" to "tvdb:72449:tmdb:334079",
        )
        valid.forEach { (series, id) ->
            assertEquals(id, stableEpisodeId(series, null, null, id), id)
            assertTrue(isTivioEpisodeId(id), id)
        }
    }

    @Test
    fun `surrounding whitespace is trimmed from the id and the series`() {
        assertEquals("tmdb:4629:tmdb:334079", stableEpisodeId("tmdb:4629", 1, 1, "  tmdb:4629:tmdb:334079\n"))
        assertEquals("tt0118480:tvdb:7497869", stableEpisodeId(" tt0118480 ", 1, 1, "\ttt0118480:tvdb:7497869 "))
        assertTrue(isTivioEpisodeId(" tt1:tmdb:2 "))
    }

    @Test
    fun `other forms are not own ids`() {
        val invalid = listOf(
            "tt0118480:1:2",            // Cinemeta numbering
            "tmdb:4629:1:2",            // old form with numbers
            "tt0118480:tvdb:",          // no episode id
            "tt0118480:tvdb:12a",       // not digits
            "tt0118480:imdb:12",        // unknown list kind
            "tt0118480:TVDB:12",        // case matters
            "TT0118480:tvdb:12",
            "tvdb:72449",               // a series, not an episode
            "tt0118480:tvdb:1:2",       // trailing parts
            "kitsu:7442:tvdb:5",        // other series prefixes
            "tt0118480 :tvdb:5",        // inner whitespace
            "tt:tvdb:5",                // series without digits
            "",
            "   ",
        )
        invalid.forEach { id ->
            val series = id.trim().substringBefore(":tvdb:").substringBefore(":tmdb:")
            assertNull(stableEpisodeId(series, 1, 2, id), id)
            assertFalse(isTivioEpisodeId(id), id)
        }
        assertNull(stableEpisodeId("tt1", 1, 2, null))
        assertFalse(isTivioEpisodeId(null))
    }

    @Test
    fun `the series part must be the content id`() {
        assertNull(stableEpisodeId("tt0118480", 1, 1, "tmdb:4629:tmdb:334079"))
        assertNull(stableEpisodeId("tmdb:4629", 1, 1, "tt0118480:tmdb:334079"))
        assertNull(stableEpisodeId("tt1", 1, 1, "tt12:tvdb:5"))
        assertNull(stableEpisodeId("tt12", 1, 1, "tt1:tvdb:5"))
    }

    @Test
    fun `season zero specials of a TMDB list keep their own id`() {
        assertEquals("tmdb:4629:tmdb:900001", stableEpisodeId("tmdb:4629", 0, 1, "tmdb:4629:tmdb:900001"))
    }
}
