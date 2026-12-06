package com.nuvio.app.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServerDiscoveryPolicyTest {
    private fun document(service: String = "tivio") = """
        {"version":1,"service":"$service","self_hosted":true,
         "backend_url":"https://tivio.example.com/","publishable_key":"pk-test",
         "capabilities":{"email_password_auth":true,"tv_login":true}}
    """.trimIndent()

    @Test
    fun discoveryUsesTivioWellKnownPath() {
        assertEquals("https://tivio.example.com/.well-known/tivio", ServerDiscoveryPolicy.discoveryUrl("tivio.example.com"))
        assertEquals("https://tivio.example.com/.well-known/tivio", ServerDiscoveryPolicy.discoveryUrl("https://tivio.example.com/"))
        assertEquals("http://192.168.1.5:8000/base/.well-known/tivio", ServerDiscoveryPolicy.discoveryUrl("http://192.168.1.5:8000/base"))
        assertEquals(
            "https://tivio.example.com/.well-known/tivio",
            ServerDiscoveryPolicy.discoveryUrl("https://tivio.example.com/.well-known/tivio"),
        )
    }

    @Test
    fun neverRequestsLegacyNuvioDiscoveryPath() {
        val inputs = listOf(
            "tivio.example.com",
            "https://tivio.example.com/.well-known/nuvio",
            "https://tivio.example.com/sub/.well-known/nuvio/",
        )
        inputs.forEach { input ->
            val url = ServerDiscoveryPolicy.discoveryUrl(input)
            assertFalse(url.contains(".well-known/nuvio"), url)
            assertTrue(url.endsWith("/.well-known/tivio"), url)
        }
    }

    @Test
    fun acceptsTivioService() {
        val configuration = ServerDiscoveryPolicy.parse("https://tivio.example.com/.well-known/tivio", document())
        assertEquals("https://tivio.example.com", configuration.backendUrl)
        assertEquals("pk-test", configuration.publishableKey)
        assertTrue(configuration.isCustom)
        assertTrue(configuration.capabilities.tvLogin)

        ServerDiscoveryPolicy.parse("https://tivio.example.com/.well-known/tivio", document(service = "Tivio"))
    }

    @Test
    fun rejectsNuvioAndOtherServices() {
        listOf("nuvio", "Nuvio", "other", "").forEach { service ->
            val error = assertFailsWith<ServerDiscoveryException> {
                ServerDiscoveryPolicy.parse("https://tivio.example.com/.well-known/tivio", document(service))
            }
            assertEquals(ServerDiscoveryFailure.WrongService, error.failure)
        }
    }

    @Test
    fun officialDetectionOnlyAppliesWhenBuildHasOfficialServer() {
        assertFalse(ServerDiscoveryPolicy.isOfficial("https://api.nuvio.tv/.well-known/tivio", officialBackendUrl = ""))
        assertTrue(
            ServerDiscoveryPolicy.isOfficial(
                "https://api.example.com/.well-known/tivio",
                officialBackendUrl = "https://api.example.com",
            ),
        )
        assertFalse(
            ServerDiscoveryPolicy.isOfficial(
                "https://api.nuvio.tv/.well-known/tivio",
                officialBackendUrl = "https://api.example.com",
            ),
        )
    }

    @Test
    fun userAgentIsTivio() {
        assertEquals("Tivio/1.2.3", tivioUserAgent("1.2.3"))
        assertEquals("Tivio/dev", tivioUserAgent(""))
    }

    @Test
    fun defaultUserAgentNeverOverridesCallerHeader() {
        val custom = mapOf("user-agent" to "AddonPlayer/1.0", "Referer" to "https://example.com")
        assertEquals(custom, custom.withDefaultUserAgent())

        val added = mapOf("Accept" to "application/json").withDefaultUserAgent()
        assertTrue(added.getValue("User-Agent").startsWith("Tivio/"))
        assertEquals("application/json", added.getValue("Accept"))
    }
}
