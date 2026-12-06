package com.nuvio.app.features.details

import com.nuvio.app.core.time.isoEpochDay
import kotlin.test.Test
import kotlin.test.assertEquals

class EpisodeRatingsAlignmentTest {
    @Test
    fun `same seasons keep their numbers`() {
        val videos = listOf(video(1, 1, "2020-01-01"), video(1, 2, "2020-01-08"), video(2, 1, "2020-06-01"))
        val external = listOf(
            external(1, 1, "2020-01-01", 7.0),
            external(1, 2, "2020-01-08", 7.5),
            external(1, 3, "2020-01-15", 8.0),
            external(2, 1, "2020-06-01", 8.5),
        )

        val result = alignEpisodeRatings(videos, external)

        assertEquals(mapOf((1 to 1) to 7.0, (1 to 2) to 7.5, (1 to 3) to 8.0, (2 to 1) to 8.5), result)
    }

    @Test
    fun `different totals are matched by air date`() {
        val videos = listOf(
            video(1, 1, "2020-01-01"),
            video(1, 2, "2020-01-08"),
            video(1, 3, "2020-01-15"),
            video(1, 4, "2020-01-22"),
            video(2, 1, "2021-01-01"),
            video(2, 2, "2021-01-08"),
            video(2, 3, "2021-01-15"),
        )
        val external = listOf(
            external(1, 1, "2020-01-01", 7.0),
            external(1, 2, "2020-01-08", null),
            external(2, 1, "2020-01-15", 7.2),
            external(2, 2, "2020-01-22", 7.3),
            external(3, 1, "2021-01-01", 8.0),
            external(3, 2, "2021-01-08", 8.1),
        )

        val result = alignEpisodeRatings(videos, external)

        assertEquals(
            mapOf(
                (1 to 1) to 7.0,
                (1 to 3) to 7.2,
                (1 to 4) to 7.3,
                (2 to 1) to 8.0,
                (2 to 2) to 8.1,
            ),
            result,
        )
    }

    @Test
    fun `single cour entry is matched by air date instead of position`() {
        val videos = listOf(video(1, 1, "2020-04-01"), video(1, 2, "2020-04-08"), video(1, 3, "2020-04-15"))
        val external = listOf(
            external(1, 1, "2020-01-01", 6.0),
            external(1, 2, "2020-01-08", 6.1),
            external(1, 3, "2020-01-15", 6.2),
            external(2, 1, "2020-04-01", 9.0),
            external(2, 2, "2020-04-08", 9.1),
            external(2, 3, "2020-04-15", 9.2),
        )

        val result = alignEpisodeRatings(videos, external)

        assertEquals(mapOf((1 to 1) to 9.0, (1 to 2) to 9.1, (1 to 3) to 9.2), result)
    }

    @Test
    fun `equal totals follow the airing order`() {
        val videos = (1..4).map { video(1, it, null) }
        val external = listOf(
            external(1, 1, null, 7.0),
            external(1, 2, null, 7.1),
            external(2, 1, null, 7.2),
            external(2, 2, null, 7.3),
        )

        val result = alignEpisodeRatings(videos, external)

        assertEquals(mapOf((1 to 1) to 7.0, (1 to 2) to 7.1, (1 to 3) to 7.2, (1 to 4) to 7.3), result)
    }

    @Test
    fun `different totals without air dates keep their numbers`() {
        val videos = (1..3).map { video(1, it, null) }
        val external = listOf(
            external(1, 1, null, 7.0),
            external(1, 2, null, 7.1),
            external(2, 1, null, 7.2),
            external(2, 2, null, 7.3),
        )

        val result = alignEpisodeRatings(videos, external)

        assertEquals(mapOf((1 to 1) to 7.0, (1 to 2) to 7.1, (2 to 1) to 7.2, (2 to 2) to 7.3), result)
    }

    @Test
    fun `unaired episodes are left out when comparing totals`() {
        val videos = listOf(
            video(1, 1, "2020-01-01"),
            video(1, 2, "2020-01-08"),
            video(1, 3, "2020-01-15"),
            video(2, 1, "2020-01-22"),
            video(2, 2, "2020-01-29"),
        )
        val external = listOf(
            external(1, 1, "2020-01-01", 7.0),
            external(1, 2, "2020-01-08", 7.1),
            external(2, 1, "2020-01-15", 7.2),
            external(3, 1, null, 7.3),
        )

        val result = alignEpisodeRatings(videos, external, today = isoEpochDay("2020-01-23"))

        assertEquals(mapOf((1 to 1) to 7.0, (1 to 2) to 7.1, (1 to 3) to 7.2, (2 to 1) to 7.3), result)
    }

    @Test
    fun `episodes sharing an air date are paired in order`() {
        val videos = listOf(video(1, 1, "2020-01-01"), video(1, 2, "2020-01-01"), video(1, 3, "2020-01-08"))
        val external = listOf(
            external(1, 1, "2020-01-01", 7.0),
            external(1, 2, "2020-01-01", 7.1),
            external(2, 1, "2020-01-09", 7.2),
            external(2, 2, "2020-01-16", 7.3),
        )

        val result = alignEpisodeRatings(videos, external)

        assertEquals(mapOf((1 to 1) to 7.0, (1 to 2) to 7.1, (1 to 3) to 7.2), result)
    }

    @Test
    fun `specials keep their numbers when regular seasons are remapped`() {
        val videos = listOf(video(0, 1, "2019-12-01"), video(1, 1, "2020-01-01"), video(1, 2, "2020-01-08"))
        val external = listOf(
            external(0, 1, "2019-12-01", 6.5),
            external(1, 1, "2020-01-01", 7.0),
            external(2, 1, "2020-01-08", 7.5),
        )

        val result = alignEpisodeRatings(videos, external)

        assertEquals(mapOf((0 to 1) to 6.5, (1 to 1) to 7.0, (1 to 2) to 7.5), result)
    }

    @Test
    fun `missing videos keep external numbering`() {
        val external = listOf(external(1, 1, "2020-01-01", 7.0), external(2, 1, "2020-06-01", 8.0))

        assertEquals(mapOf((1 to 1) to 7.0, (2 to 1) to 8.0), alignEpisodeRatings(emptyList(), external))
    }

    @Test
    fun `stable list ratings are looked up by aired numbers and shown by display numbers`() {
        // DVD order: display 1x2 is the second part of the aired double episode 1x1,
        // and the aired 1x2 is shown last.
        val episodes = listOf(
            DisplayAiredEpisodeNumbers(display = 1 to 1, aired = 1 to 1),
            DisplayAiredEpisodeNumbers(display = 1 to 2, aired = 1 to 1),
            DisplayAiredEpisodeNumbers(display = 1 to 3, aired = 1 to 3),
            DisplayAiredEpisodeNumbers(display = 1 to 4, aired = 1 to 2),
        )
        val queried = listOf(
            video(1, 1, "2020-01-01"),
            video(1, 1, "2020-01-01"),
            video(1, 3, "2020-01-15"),
            video(1, 2, "2020-01-08"),
        )
        val external = listOf(
            external(1, 1, "2020-01-01", 8.0),
            external(1, 2, "2020-01-08", 7.0),
            external(1, 3, "2020-01-15", 7.5),
        )

        val result = rekeyEpisodeRatingsToDisplay(alignEpisodeRatings(queried, external), episodes)

        assertEquals(mapOf((1 to 1) to 8.0, (1 to 2) to 8.0, (1 to 3) to 7.5, (1 to 4) to 7.0), result)
    }

    @Test
    fun `rekeying leaves out episodes without a rating`() {
        val episodes = listOf(
            DisplayAiredEpisodeNumbers(display = 1 to 1, aired = 1 to 1),
            DisplayAiredEpisodeNumbers(display = 1 to 2, aired = 1 to 5),
            DisplayAiredEpisodeNumbers(display = 0 to 1, aired = 0 to 3),
        )
        val ratingsByAired = mapOf((1 to 1) to 6.0, (0 to 3) to 5.5, (2 to 1) to 9.0)

        assertEquals(
            mapOf((1 to 1) to 6.0, (0 to 1) to 5.5),
            rekeyEpisodeRatingsToDisplay(ratingsByAired, episodes),
        )
    }

    @Test
    fun `stable list rating query uses outside numbers and leaves out episodes without them`() {
        val meta = MetaDetails(
            id = "tt1",
            type = "series",
            name = "Series",
            videos = listOf(
                MetaVideo(id = "tt1:tvdb:101", title = "A", released = "2020-01-01", season = 1, episode = 1, airedSeason = 1, airedEpisode = 2),
                MetaVideo(id = "tt1:tvdb:102", title = "B", released = "2020-01-08", season = 1, episode = 2),
            ),
            tivioSeries = TivioSeriesInfo(order = "dvd"),
        )

        val query = meta.stableListRatingQuery()

        assertEquals(listOf(AddonEpisodeAirDate(1, 2, "2020-01-01")), query.addonEpisodes)
        assertEquals(listOf(DisplayAiredEpisodeNumbers(display = 1 to 1, aired = 1 to 2)), query.displayNumbers)
        // The episode without aired numbers gets no rating, even when one exists at its display numbers.
        val ratings = rekeyEpisodeRatingsToDisplay(mapOf((1 to 2) to 7.0, (1 to 1) to 9.0), query.displayNumbers)
        assertEquals(mapOf((1 to 1) to 7.0), ratings)
    }

    @Test
    fun `stable list in aired order uses display numbers when aired ones are missing`() {
        val meta = MetaDetails(
            id = "tt1",
            type = "series",
            name = "Series",
            videos = listOf(MetaVideo(id = "tt1:tvdb:102", title = "B", released = "2020-01-08", season = 1, episode = 2)),
            tivioSeries = TivioSeriesInfo(order = "aired"),
        )

        assertEquals(
            listOf(DisplayAiredEpisodeNumbers(display = 1 to 2, aired = 1 to 2)),
            meta.stableListRatingQuery().displayNumbers,
        )
    }

    private fun video(season: Int, episode: Int, released: String?) = AddonEpisodeAirDate(
        season = season,
        episode = episode,
        released = released?.let { "${it}T00:00:00.000Z" },
    )

    private fun external(season: Int, episode: Int, airDate: String?, rating: Double?) =
        ExternalEpisodeRating(season = season, episode = episode, airDate = airDate, rating = rating)
}
