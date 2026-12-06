package com.nuvio.app.features.watching.domain

/**
 * How the app recognises one episode of a series.
 *
 * Most meta add-ons (Cinemeta) name an episode `{seriesId}:{season}:{episode}`, so the numbers
 * are its identity. Tivio's add-on gives every episode its own id instead (`tt…:tvdb:7497869`,
 * `tt…:tmdb:334079`) and numbers it in the library's order (DVD, absolute, TMDB's), which may
 * change. Such an episode is known by its id alone: progress, watched marks and playback use the id, never the numbers.
 */

/**
 * The episode's own id when it has one: Tivio's form `{seriesId}:{tvdb|tmdb}:{episodeId}`
 * (`tt0118480:tvdb:7497869`, `tmdb:4629:tvdb:7497869`, `tt0118480:tmdb:334079`,
 * `tmdb:4629:tmdb:334079`). The id must match [TIVIO_EPISODE_ID_PATTERN] after trimming (the
 * contract's `video_id` rule) and its series part must be [contentId] (trimmed). Every other form
 * (Cinemeta `tt…:S:E`, anime `kitsu:7442:5`, …) keeps the app's usual numbering rules.
 */
fun stableEpisodeId(
    contentId: String,
    @Suppress("UNUSED_PARAMETER") seasonNumber: Int?,
    @Suppress("UNUSED_PARAMETER") episodeNumber: Int?,
    videoId: String?,
): String? {
    val id = videoId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val match = TIVIO_EPISODE_ID_PATTERN.matchEntire(id) ?: return null
    return id.takeIf { match.groupValues[1] == contentId.trim() }
}

/**
 * The contract's rule for an own episode id (`video_id` of watched marks, delete keys and
 * progress): series `tt…`, `tvdb:…` or `tmdb:…`, then `:tvdb:` or `:tmdb:` and the episode number.
 * Group 1 is the series part, group 2 the list kind (`tvdb`/`tmdb`), group 3 the episode id.
 */
internal val TIVIO_EPISODE_ID_PATTERN = Regex("^(tt[0-9]+|tvdb:[0-9]+|tmdb:[0-9]+):(tvdb|tmdb):([0-9]+)$")

/** Whether [videoId] (trimmed) is an own episode id of any series by the contract's rule. */
fun isTivioEpisodeId(videoId: String?): Boolean =
    videoId?.trim()?.let(TIVIO_EPISODE_ID_PATTERN::matches) == true

/** Whether [this] is `{contentId}:{season}:{episode}` with whole numbers. */
internal fun String.isNumberedEpisodeIdOf(contentId: String): Boolean {
    if (!startsWith("$contentId:")) return false
    val rest = substring(contentId.length + 1).split(':')
    return rest.size == 2 && rest.all { part -> part.isNotEmpty() && part.all(Char::isDigit) }
}
