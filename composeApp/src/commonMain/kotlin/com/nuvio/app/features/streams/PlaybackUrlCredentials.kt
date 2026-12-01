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
 * A URL that is safe to log: scheme, host and the last path segment only.
 * Add-on URLs often carry secrets in the path (Tivio's per-profile add-on key,
 * configured add-ons with API keys), and the query may hold tokens too.
 */
internal fun String.redactedForLogs(): String {
    val withoutQuery = substringBefore('?').substringBefore('#')
    val schemeEnd = withoutQuery.indexOf("://")
    if (schemeEnd < 0) return withoutQuery
    val pathStart = withoutQuery.indexOf('/', schemeEnd + 3)
    if (pathStart < 0) return withoutQuery
    val origin = withoutQuery.substring(0, pathStart)
    val segments = withoutQuery.substring(pathStart + 1).split('/').filter { it.isNotEmpty() }
    return when (segments.size) {
        0 -> origin
        1 -> "$origin/${segments.single()}"
        else -> "$origin/…/${segments.last()}"
    }
}
