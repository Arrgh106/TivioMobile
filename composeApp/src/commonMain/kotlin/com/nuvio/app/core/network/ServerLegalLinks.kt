package com.nuvio.app.core.network

/** Terms of service page served by the user's Tivio server. */
internal const val SERVER_TERMS_PATH = "terms"

/** Privacy policy page served by the user's Tivio server. */
internal const val SERVER_PRIVACY_PATH = "privacy"

/**
 * Link to a legal page on the configured server (`<backendUrl>/<path>`), or null while no
 * server is configured, so callers can hide the link instead of pointing somewhere else.
 */
internal fun ServerConfiguration.legalPageUrl(path: String): String? {
    if (!isConfigured) return null
    val base = backendUrl.trim().trimEnd('/')
    if (base.isBlank()) return null
    return "$base/${path.trim().trimStart('/')}"
}
