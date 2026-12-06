package com.nuvio.app.features.plugins

/** A Tivio episode's own id part (`tt…:tvdb:7497869`), after the series id. */
private val TIVIO_EPISODE_ID_SUFFIX = Regex(""":tvdb:\d+$""")

internal fun pluginContentId(
    videoId: String,
    season: Int?,
    episode: Int?,
): String {
    val trimmed = videoId.trim()
    if (trimmed.isBlank()) return videoId

    val withoutPrefix = when {
        trimmed.startsWith("tmdb:") -> trimmed.removePrefix("tmdb:")
        trimmed.startsWith("tmdb/") -> trimmed.removePrefix("tmdb/")
        else -> trimmed
    }

    val withoutNumberedSuffix = if (season != null && episode != null) {
        withoutPrefix.removeSuffix(":$season:$episode")
    } else {
        withoutPrefix
    }
    val withoutEpisodeSuffix = withoutNumberedSuffix.replace(TIVIO_EPISODE_ID_SUFFIX, "")

    return withoutEpisodeSuffix.substringBefore('/').ifBlank { trimmed }
}
