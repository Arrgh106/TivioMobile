package com.nuvio.app.features.addons

/**
 * GETs an add-on URL as text.
 *
 * `catalog`, `meta` and `subtitles` requests go through [withAddonRateLimitRetry] (429 + `Retry-After`
 * is waited out and retried, gated per add-on host). Stream and manifest requests are never gated.
 * A non-2xx answer throws [AddonHttpException].
 */
internal suspend fun fetchAddonResponseText(
    url: String,
    forceRefresh: Boolean = false,
): String =
    if (isAddonRateLimitedResourceUrl(url)) {
        withAddonRateLimitRetryForUrl(url) { fetchAddonResponseTextOnce(url, forceRefresh) }
    } else {
        fetchAddonResponseTextOnce(url, forceRefresh)
    }

private suspend fun fetchAddonResponseTextOnce(
    url: String,
    forceRefresh: Boolean,
): String =
    if (forceRefresh) {
        httpGetTextWithHeaders(
            url = url,
            headers = mapOf("Cache-Control" to "no-cache"),
        )
    } else {
        httpGetText(url)
    }
