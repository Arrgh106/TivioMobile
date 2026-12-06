package com.nuvio.app.features.watching.domain

/**
 * How the app recognises one episode of a series.
 *
 * Most meta add-ons (Cinemeta) name an episode `{seriesId}:{season}:{episode}`, so the numbers
 * are its identity. Tivio's add-on gives every episode its own id instead (`tt…:tvdb:7497869`)
 * and numbers it in the library's order (DVD, absolute, …), which may change. Such an episode is
 * known by its id alone: progress, watched marks and playback use the id, never the numbers.
 */

/**
 * The episode's own id when it has one: Tivio's form `{seriesId}:tvdb:{tvdbEpisodeId}`
 * (`tt0118480:tvdb:7497869`). Every other form (Cinemeta `tt…:S:E`, anime `kitsu:7442:5`, …)
 * keeps the app's usual numbering rules.
 */
fun stableEpisodeId(
    contentId: String,
    @Suppress("UNUSED_PARAMETER") seasonNumber: Int?,
    @Suppress("UNUSED_PARAMETER") episodeNumber: Int?,
    videoId: String?,
): String? {
    val id = videoId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val prefix = "${contentId.trim()}:$TIVIO_EPISODE_MARKER"
    if (!id.startsWith(prefix)) return null
    val tvdbEpisodeId = id.substring(prefix.length)
    return id.takeIf { tvdbEpisodeId.isNotEmpty() && tvdbEpisodeId.all(Char::isDigit) }
}

private const val TIVIO_EPISODE_MARKER = "tvdb:"

/** Whether [this] is `{contentId}:{season}:{episode}` with whole numbers. */
internal fun String.isNumberedEpisodeIdOf(contentId: String): Boolean {
    if (!startsWith("$contentId:")) return false
    val rest = substring(contentId.length + 1).split(':')
    return rest.size == 2 && rest.all { part -> part.isNotEmpty() && part.all(Char::isDigit) }
}
