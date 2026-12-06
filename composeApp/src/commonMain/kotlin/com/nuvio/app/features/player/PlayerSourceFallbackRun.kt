package com.nuvio.app.features.player

/** The sources auto source selection tried before the one that plays, and how many further ones. */
internal data class PlayerSourceFallbackTried(val keys: Set<String>, val attempts: Int) {
    companion object {
        /** A source auto selection picked first, with nothing tried before it. */
        val None = PlayerSourceFallbackTried(keys = emptySet(), attempts = 0)
    }
}

/**
 * Starts the fallback over for a source that replaced the playing one in place, such as the next
 * episode. Only a source auto source selection picked falls back, [autoSelection] then holds the
 * sources tried before it, and the count belongs to the episode the sources were tried for.
 */
internal fun PlayerScreenRuntime.restartSourceFallback(
    sourceUrl: String,
    autoSelection: PlayerSourceFallbackTried?,
) {
    sourceFallbackJob?.cancel()
    autoSelectedSourceUrl = sourceUrl.takeIf { autoSelection != null && it.isNotBlank() }
    sourceFallbackAttempts = autoSelection?.attempts ?: 0
    sourceFallbackTriedKeys.clear()
    autoSelection?.let { tried -> sourceFallbackTriedKeys += tried.keys }
}
