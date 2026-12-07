package com.nuvio.app.core.network

/** Path probed on the user's server; any HTTP answer (even 404/401) proves it is reachable. */
internal const val CONNECTIVITY_PROBE_PATH = "/.well-known/tivio"

/** What the connectivity check may contact. Only ever the user's own server, never a third party. */
internal sealed interface ConnectivityProbePlan {
    /**
     * No server configured yet (first start, before an address was entered): nothing is probed
     * and the app counts as online, so the server-entry screen is not blocked by an offline state.
     */
    data object AssumeOnline : ConnectivityProbePlan

    /** Probe these URLs in order; the first HTTP response of any status means online. */
    data class ProbeServer(val urls: List<String>) : ConnectivityProbePlan
}

internal fun connectivityProbePlan(configuration: ServerConfiguration): ConnectivityProbePlan {
    if (!configuration.isConfigured) return ConnectivityProbePlan.AssumeOnline
    val urls = listOfNotNull(
        configuration.backendUrl.probeBaseOrNull(),
        configuration.fallbackBackendUrl?.probeBaseOrNull(),
    ).distinctBy(String::lowercase).map { base -> base + CONNECTIVITY_PROBE_PATH }
    return if (urls.isEmpty()) ConnectivityProbePlan.AssumeOnline else ConnectivityProbePlan.ProbeServer(urls)
}

/**
 * Condition when no probe target answered. Without a third-party probe the app cannot test "the
 * internet" separately, so the errors decide: when every attempt failed with a sign that the
 * device itself is offline (no route to any network, iOS "not connected"), it is
 * [NetworkCondition.NoInternet]; anything else (timeouts, refused connections, TLS errors, DNS
 * failures) means the server is down or blocked: [NetworkCondition.ServersUnreachable]. A null
 * entry is a timeout.
 *
 * DNS failures deliberately do not count as offline: self-hosted servers are often reached by names
 * that only resolve on the LAN, over Tailscale or through DynDNS, so a failed lookup says nothing
 * about the device's own connection.
 */
internal fun conditionForUnreachableServer(failures: List<Throwable?>): NetworkCondition =
    if (failures.isNotEmpty() && failures.all { it != null && it.looksLikeDeviceOffline() }) {
        NetworkCondition.NoInternet
    } else {
        NetworkCondition.ServersUnreachable
    }

private fun String.probeBaseOrNull(): String? {
    val base = trim().trimEnd('/')
    if (base.isBlank()) return null
    val isHttp = base.startsWith("https://", ignoreCase = true) || base.startsWith("http://", ignoreCase = true)
    return base.takeIf { isHttp }
}

private fun Throwable.looksLikeDeviceOffline(): Boolean {
    val text = generateSequence(this) { it.cause }
        .take(8)
        .joinToString(separator = " ") { error ->
            listOfNotNull(error::class.simpleName, error.message).joinToString(separator = " ")
        }
        .lowercase()
    return deviceOfflineMarkers.any(text::contains)
}

// DNS errors (UnknownHostException, "unable to resolve host", NSURLError -1003 "could not be
// found") are intentionally absent: they mean the server name did not resolve, not that the device
// is offline. See [conditionForUnreachableServer].
private val deviceOfflineMarkers = listOf(
    // Android / JVM (OkHttp)
    "network is unreachable",
    "enetunreach",
    // iOS (NSURLErrorDomain): not connected, roaming off, data not allowed
    "appears to be offline",
    "not connected to the internet",
    "code=-1009",
    "code=-1018",
    "code=-1020",
)
