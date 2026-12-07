package com.nuvio.app.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConnectivityProbeTest {

    private fun server(url: String, fallback: String? = null) = ServerConfiguration(
        backendUrl = url,
        publishableKey = "key",
        capabilities = ServerCapabilities(emailPasswordAuth = true, tvLogin = true),
        isCustom = true,
        fallbackBackendUrl = fallback,
    )

    @Test
    fun probesOnlyTheConfiguredServer() {
        assertEquals(
            ConnectivityProbePlan.ProbeServer(listOf("https://tivio.example.com/.well-known/tivio")),
            connectivityProbePlan(server("https://tivio.example.com/")),
        )
    }

    @Test
    fun probesFallbackBackendAfterPrimaryAndSkipsDuplicates() {
        assertEquals(
            ConnectivityProbePlan.ProbeServer(
                listOf(
                    "https://a.example.com/.well-known/tivio",
                    "https://b.example.com/.well-known/tivio",
                ),
            ),
            connectivityProbePlan(server("https://a.example.com", fallback = "https://b.example.com/")),
        )
        assertEquals(
            ConnectivityProbePlan.ProbeServer(listOf("https://a.example.com/.well-known/tivio")),
            connectivityProbePlan(server("https://a.example.com", fallback = "https://A.example.com")),
        )
    }

    @Test
    fun unconfiguredServerIsNotProbedAndCountsAsOnline() {
        assertEquals(ConnectivityProbePlan.AssumeOnline, connectivityProbePlan(server(UNCONFIGURED_BACKEND_URL)))
    }

    @Test
    fun invalidServerAddressIsNotProbed() {
        assertEquals(ConnectivityProbePlan.AssumeOnline, connectivityProbePlan(server("  ")))
        assertEquals(ConnectivityProbePlan.AssumeOnline, connectivityProbePlan(server("ftp://tivio.example.com")))
    }

    @Test
    fun probeTargetsNeverIncludeThirdPartyHosts() {
        val plan = connectivityProbePlan(server("https://tivio.example.com"))
        val urls = (plan as ConnectivityProbePlan.ProbeServer).urls
        assertTrue(urls.isNotEmpty())
        assertTrue(urls.all { it.startsWith("https://tivio.example.com/") })
    }

    @Test
    fun offlineErrorsMeanNoInternet() {
        assertEquals(
            NetworkCondition.NoInternet,
            conditionForUnreachableServer(listOf(RuntimeException("connect failed: Network is unreachable"))),
        )
        assertEquals(
            NetworkCondition.NoInternet,
            conditionForUnreachableServer(
                listOf(RuntimeException("Error Domain=NSURLErrorDomain Code=-1009 \"The Internet connection appears to be offline.\"")),
            ),
        )
        assertEquals(
            NetworkCondition.NoInternet,
            conditionForUnreachableServer(listOf(RuntimeException("wrapper", RuntimeException("connect failed: ENETUNREACH")))),
        )
        assertEquals(
            NetworkCondition.NoInternet,
            conditionForUnreachableServer(
                listOf(
                    RuntimeException("Error Domain=NSURLErrorDomain Code=-1018 \"International roaming is currently off.\""),
                    RuntimeException("Error Domain=NSURLErrorDomain Code=-1020 \"A data connection is not currently allowed.\""),
                ),
            ),
        )
    }

    @Test
    fun dnsFailuresMeanServerUnreachableNotOffline() {
        // Self-hosted names (LAN, Tailscale, DynDNS) can fail to resolve while the device is online.
        assertEquals(
            NetworkCondition.ServersUnreachable,
            conditionForUnreachableServer(listOf(UnknownHostException("Unable to resolve host: No address associated with hostname"))),
        )
        assertEquals(
            NetworkCondition.ServersUnreachable,
            conditionForUnreachableServer(
                listOf(
                    RuntimeException(
                        "Error Domain=NSURLErrorDomain Code=-1003 \"A server with the specified hostname could not be found.\"",
                    ),
                ),
            ),
        )
        assertEquals(
            NetworkCondition.ServersUnreachable,
            conditionForUnreachableServer(
                listOf(UnknownHostException("Unable to resolve host"), RuntimeException("Network is unreachable")),
            ),
        )
    }

    @Test
    fun otherFailuresMeanServerUnreachable() {
        assertEquals(NetworkCondition.ServersUnreachable, conditionForUnreachableServer(listOf(null)))
        assertEquals(
            NetworkCondition.ServersUnreachable,
            conditionForUnreachableServer(listOf(RuntimeException("Failed to connect: Connection refused"))),
        )
        assertEquals(
            NetworkCondition.ServersUnreachable,
            conditionForUnreachableServer(listOf(RuntimeException("Network is unreachable"), null)),
        )
        assertEquals(NetworkCondition.ServersUnreachable, conditionForUnreachableServer(emptyList()))
    }

    /** Mirrors java.net.UnknownHostException by simple class name, which commonTest cannot reference. */
    private class UnknownHostException(message: String) : Exception(message)
}
