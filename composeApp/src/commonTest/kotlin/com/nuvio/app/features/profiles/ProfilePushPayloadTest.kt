package com.nuvio.app.features.profiles

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ProfilePushPayloadTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun `payload always sends uses_primary_addons false`() {
        val payload = ProfilePushPayload(profileIndex = 2, name = "Kids", avatarColorHex = "#1E88E5")
        val encoded = json.encodeToJsonElement(payload).jsonObject
        assertFalse(encoded.getValue("uses_primary_addons").jsonPrimitive.boolean)
    }

    @Test
    fun `a stored profile with uses_primary_addons true still decodes`() {
        val profile = json.decodeFromString(
            NuvioProfile.serializer(),
            """{"profile_index":2,"name":"Kids","uses_primary_addons":true}""",
        )
        assertEquals(2, profile.profileIndex)
        val payload = ProfilePushPayload(
            profileIndex = profile.profileIndex,
            name = profile.name,
            avatarColorHex = profile.avatarColorHex,
        )
        assertFalse(json.encodeToJsonElement(payload).jsonObject.getValue("uses_primary_addons").jsonPrimitive.boolean)
    }
}
