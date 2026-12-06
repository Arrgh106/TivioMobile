package com.nuvio.app.core.auth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class DeviceLinkAuthRepositoryTest {
    @Test
    fun redirectBaseUsesActiveServerLinkPath() {
        assertEquals("https://tivio.example.com/link", deviceLinkRedirectBaseUrl("https://tivio.example.com"))
        assertEquals("https://tivio.example.com/link", deviceLinkRedirectBaseUrl(" https://tivio.example.com/ "))
        assertFalse(deviceLinkRedirectBaseUrl("https://tivio.example.com").contains("nuvio.tv"))
    }
}
