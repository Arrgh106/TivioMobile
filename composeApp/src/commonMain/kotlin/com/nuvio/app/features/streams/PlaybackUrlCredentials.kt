package com.nuvio.app.features.streams

private val credentialQueryKeys = setOf(
    "accesskey",
    "accesssignature",
    "accesssig",
    "access_token",
    "accesstoken",
    "auth",
    "authkey",
    "authsig",
    "authsignature",
    "auth_token",
    "authtoken",
    "e",
    "exp",
    "expiration",
    "expire",
    "expires",
    "expiresat",
    "expiresin",
    "expires_in",
    "expiry",
    "hmac",
    "jwt",
    "keypairid",
    "policy",
    "sig",
    "signature",
    "signed",
    "st",
    "t",
    "token",
)

private val credentialKeyFragments = listOf(
    "token",
    "signature",
    "expires",
    "expiry",
)

internal fun String.hasLikelyExpiringPlaybackCredentials(): Boolean {
    val query = substringAfter('?', missingDelimiterValue = "")
        .substringBefore('#')
        .takeIf { it.isNotBlank() }
        ?: return false

    return query
        .split('&', ';')
        .any { rawParameter ->
            val rawKey = rawParameter
                .substringBefore('=', missingDelimiterValue = "")
                .trim()
                .lowercase()
            if (rawKey.isBlank()) return@any false

            val compactKey = rawKey
                .replace("-", "")
                .replace("_", "")
                .replace(".", "")

            rawKey in credentialQueryKeys ||
                compactKey in credentialQueryKeys ||
                credentialKeyFragments.any { fragment ->
                    rawKey.contains(fragment) || compactKey.contains(fragment)
                }
        }
}

/**
 * A URL that is safe to log: scheme, host and, when it names a file such as
 * `manifest.json` or `tt123.json`, the last path segment; everything else is "…".
 * Add-on URLs often carry secrets in the path (Tivio's per-profile add-on key,
 * configured add-ons with API keys), in user info or in the query. Input without
 * a scheme (as typed by users) is treated as host-first.
 */
internal fun String.redactedForLogs(): String {
    val trimmed = trim().substringBefore('?').substringBefore('#')
    val schemeEnd = trimmed.indexOf("://")
    val scheme = if (schemeEnd >= 0) trimmed.substring(0, schemeEnd + 3) else ""
    val rest = if (schemeEnd >= 0) trimmed.substring(schemeEnd + 3) else trimmed
    val authority = rest.substringBefore('/').substringAfterLast('@')
    val segments = rest.substringAfter('/', missingDelimiterValue = "")
        .split('/')
        .filter { it.isNotEmpty() }
    if (segments.isEmpty()) return scheme + authority
    val last = segments.last()
    val shownLast = if (last.contains('.') && last.length <= 64) last else "…"
    return if (segments.size == 1) "$scheme$authority/$shownLast" else "$scheme$authority/…/$shownLast"
}
