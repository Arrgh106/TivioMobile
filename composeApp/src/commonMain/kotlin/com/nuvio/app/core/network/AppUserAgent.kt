package com.nuvio.app.core.network

import com.nuvio.app.core.build.AppVersionConfig

/** `Tivio/<version>`: the app identifier sent to the Tivio backend and generic HTTP endpoints. */
internal fun tivioUserAgent(version: String = AppVersionConfig.VERSION_NAME): String =
    "Tivio/${version.ifBlank { "dev" }}"

/**
 * Adds `User-Agent: Tivio/<version>` only when the caller supplied no User-Agent (any case),
 * so headers chosen by add-ons (e.g. stream/playback headers) always win.
 */
internal fun Map<String, String>.withDefaultUserAgent(): Map<String, String> =
    if (keys.any { it.equals("User-Agent", ignoreCase = true) }) this
    else this + ("User-Agent" to tivioUserAgent())
