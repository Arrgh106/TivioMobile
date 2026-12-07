package com.nuvio.app.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerDiscoveryPolicyTest {
    /** [addonOrigin] is inserted as raw JSON (e.g. `"\"https://x\""`, `null`, `42`); null omits the field. */
    private fun document(service: String = "tivio", addonOrigin: String? = null) = """
        {"version":1,"service":"$service","self_hosted":true,
         "backend_url":"https://tivio.example.com/","publishable_key":"pk-test",
         ${if (addonOrigin != null) "\"addon_origin\":$addonOrigin," else ""}
         "capabilities":{"email_password_auth":true,"tv_login":true}}
    """.trimIndent()

    private fun parseWithAddonOrigin(rawJson: String?): ServerConfiguration =
        ServerDiscoveryPolicy.parse("https://tivio.example.com/.well-known/tivio", document(addonOrigin = rawJson))

    @Test
    fun parsesAddonOrigin() {
        val configuration = parseWithAddonOrigin("\"https://addons.tivio.example.com\"")
        assertEquals("https://addons.tivio.example.com", configuration.addonOrigin)
        assertEquals("https://addons.tivio.example.com", configuration.tivioAddonTrustAnchor)
        assertEquals("https://tivio.example.com", configuration.backendUrl)

        // Reduced to the origin: trailing slash, default port, upper case and a path are dropped.
        assertEquals("https://addons.example.com", parseWithAddonOrigin("\" HTTPS://Addons.Example.com:443/base/ \"").addonOrigin)
        assertEquals("http://192.168.1.5:8001", parseWithAddonOrigin("\"http://192.168.1.5:8001/\"").addonOrigin)
    }

    @Test
    fun ipv6AddonOriginKeepsSingleBrackets() {
        assertEquals("http://[fd00::1]:8080", parseWithAddonOrigin("\"http://[fd00::1]:8080/\"").addonOrigin)
        assertEquals("https://[fd00::1]", parseWithAddonOrigin("\"https://[FD00::1]:443\"").addonOrigin)
    }

    @Test
    fun addonOriginNormalizationIsIdempotent() {
        listOf(
            "http://[fd00::1]:8080",
            "https://addons.example.com",
            "http://192.168.1.5:8001",
        ).forEach { origin ->
            val once = ServerDiscoveryPolicy.normalizeAddonOrigin(origin)
            assertEquals(origin, once)
            assertEquals(once, ServerDiscoveryPolicy.normalizeAddonOrigin(once))
        }
        // Restoring a stored configuration re-normalizes on every load: it must not change the value.
        var stored: String? = "http://[fd00::1]:8080"
        repeat(3) {
            stored = restoreStoredServerConfiguration(
                backendUrl = "https://tivio.example.com",
                publishableKey = "pk-test",
                emailPasswordAuth = true,
                tvLogin = false,
                watchParty = false,
                discoveryUrl = null,
                addonOrigin = stored,
            )?.addonOrigin
        }
        assertEquals("http://[fd00::1]:8080", stored)
    }

    @Test
    fun backendAndDiscoveryUrlsWithoutHostAreRejected() {
        listOf("https://", "https:///x", "https://:443", "http://:8080").forEach { input ->
            val error = assertFailsWith<ServerDiscoveryException>(input) { ServerDiscoveryPolicy.discoveryUrl(input) }
            assertEquals(ServerDiscoveryFailure.InvalidUrl, error.failure)
        }
        val document = """
            {"version":1,"service":"tivio","self_hosted":true,
             "backend_url":"https://","publishable_key":"pk-test",
             "capabilities":{"email_password_auth":true}}
        """.trimIndent()
        val error = assertFailsWith<ServerDiscoveryException> {
            ServerDiscoveryPolicy.parse("https://tivio.example.com/.well-known/tivio", document)
        }
        assertEquals(ServerDiscoveryFailure.MissingConfiguration, error.failure)
    }

    @Test
    fun ipv6BackendUrlKeepsSingleBrackets() {
        val document = """
            {"version":1,"service":"tivio","self_hosted":true,
             "backend_url":"http://[fd00::1]:8000/","publishable_key":"pk-test",
             "capabilities":{"email_password_auth":true}}
        """.trimIndent()
        val configuration = ServerDiscoveryPolicy.parse("http://[fd00::1]:8000/.well-known/tivio", document)
        assertEquals("http://[fd00::1]:8000", configuration.backendUrl)
        assertEquals("http://[fd00::1]:8000/.well-known/tivio", ServerDiscoveryPolicy.discoveryUrl("http://[fd00::1]:8000"))
    }

    @Test
    fun missingAddonOriginFallsBackToBackend() {
        val configuration = parseWithAddonOrigin(null)
        assertNull(configuration.addonOrigin)
        assertEquals("https://tivio.example.com", configuration.tivioAddonTrustAnchor)
        assertNull(parseWithAddonOrigin("null").addonOrigin)
    }

    @Test
    fun invalidAddonOriginIsIgnored() {
        listOf(
            "\"\"",
            "\"   \"",
            "\"addons.example.com\"",
            "\"ftp://addons.example.com\"",
            "\"https://\"",
            "\"https:///\"",
            "\"https:///x\"",
            "\"https://:443\"",
            "\"http://:8080\"",
            "\"http://:8080/x\"",
            "\"https://[]\"",
            "\"https://addons.example.com:abc\"",
            "\"https://user@addons.example.com\"",
            "\"https://addons.example.com/?x=1\"",
            "\"https://addons.example.com/#frag\"",
            "\"not a url\"",
            "42",
            "true",
            "{\"url\":\"https://addons.example.com\"}",
            "[\"https://addons.example.com\"]",
        ).forEach { raw ->
            // The rest of the document is still accepted; only the field is dropped.
            val configuration = parseWithAddonOrigin(raw)
            assertNull(configuration.addonOrigin, raw)
            assertEquals("https://tivio.example.com", configuration.tivioAddonTrustAnchor, raw)
        }
    }

    @Test
    fun storedConfigurationWithoutAddonOriginLoads() {
        val restored = restoreStoredServerConfiguration(
            backendUrl = " https://tivio.example.com ",
            publishableKey = "pk-test",
            emailPasswordAuth = true,
            tvLogin = true,
            watchParty = false,
            discoveryUrl = "https://tivio.example.com/.well-known/tivio",
            addonOrigin = null,
        ).let { assertNotNull(it) }
        assertEquals("https://tivio.example.com", restored.backendUrl)
        assertNull(restored.addonOrigin)
        assertEquals("https://tivio.example.com", restored.tivioAddonTrustAnchor)
        assertTrue(restored.isCustom)
    }

    @Test
    fun storedConfigurationKeepsValidAddonOriginAndDropsInvalidOne() {
        fun restore(addonOrigin: String?) = restoreStoredServerConfiguration(
            backendUrl = "https://tivio.example.com",
            publishableKey = "pk-test",
            emailPasswordAuth = true,
            tvLogin = false,
            watchParty = false,
            discoveryUrl = null,
            addonOrigin = addonOrigin,
        )
        assertEquals("https://addons.example.com", restore("https://addons.example.com")?.addonOrigin)
        assertNull(restore("garbage")?.addonOrigin)
        assertNull(restore("")?.addonOrigin)
        // Required values are still required.
        assertNull(
            restoreStoredServerConfiguration(
                backendUrl = "",
                publishableKey = "pk-test",
                emailPasswordAuth = true,
                tvLogin = false,
                watchParty = false,
                discoveryUrl = null,
                addonOrigin = "https://addons.example.com",
            ),
        )
    }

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
