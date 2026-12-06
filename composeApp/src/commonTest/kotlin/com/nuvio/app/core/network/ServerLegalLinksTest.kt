package com.nuvio.app.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ServerLegalLinksTest {

    private fun server(url: String) = ServerConfiguration(
        backendUrl = url,
        publishableKey = "key",
        capabilities = ServerCapabilities(emailPasswordAuth = true, tvLogin = true),
        isCustom = true,
    )

    @Test
    fun `builds legal page links on the configured server`() {
        assertEquals("https://tivio.example.com/terms", server("https://tivio.example.com").legalPageUrl(SERVER_TERMS_PATH))
        assertEquals("https://tivio.example.com/privacy", server("https://tivio.example.com/").legalPageUrl(SERVER_PRIVACY_PATH))
    }

    @Test
    fun `hides legal page links without a configured server`() {
        assertNull(server(UNCONFIGURED_BACKEND_URL).legalPageUrl(SERVER_TERMS_PATH))
        assertNull(server(UNCONFIGURED_BACKEND_URL).legalPageUrl(SERVER_PRIVACY_PATH))
    }
}
