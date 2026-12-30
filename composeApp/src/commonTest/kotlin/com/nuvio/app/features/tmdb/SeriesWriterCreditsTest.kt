package com.nuvio.app.features.tmdb

import kotlin.test.Test
import kotlin.test.assertEquals

class SeriesWriterCreditsTest {

    private data class Credit(val id: Int, val name: String, val episodes: Int?)

    private fun List<Credit>.ranked(limit: Int = MAX_STORED_SERIES_WRITERS) =
        rankAndCapSeriesWriterCredits(
            episodeCount = { it.episodes },
            personKey = { it.id },
            limit = limit,
        )

    @Test
    fun `huge writer list is capped`() {
        val credits = (1..300).map { Credit(it, "Writer $it", episodes = 1) }
        val result = credits.ranked()
        assertEquals(MAX_STORED_SERIES_WRITERS, result.size)
        // Equal episode counts keep TMDB's order.
        assertEquals((1..MAX_STORED_SERIES_WRITERS).toList(), result.map { it.id })
    }

    @Test
    fun `writers with more episodes come first`() {
        val credits = listOf(
            Credit(1, "One-off", episodes = 1),
            Credit(2, "Head writer", episodes = 40),
            Credit(3, "Regular", episodes = 12),
            Credit(4, "Unknown", episodes = null),
        )
        assertEquals(listOf(2, 3, 1, 4), credits.ranked().map { it.id })
    }

    @Test
    fun `one entry per person keeps the job with most episodes`() {
        val credits = listOf(
            Credit(1, "Anna", episodes = 2),
            Credit(2, "Ben", episodes = 5),
            Credit(1, "Anna", episodes = 9),
        )
        val result = credits.ranked()
        assertEquals(listOf(1, 2), result.map { it.id })
        assertEquals(9, result.first().episodes)
    }

    @Test
    fun `duplicates do not use up the cap`() {
        val credits = (1..5).flatMap { id -> List(3) { Credit(id, "Writer $id", episodes = 1) } }
        assertEquals(listOf(1, 2, 3), credits.ranked(limit = 3).map { it.id })
    }
}
