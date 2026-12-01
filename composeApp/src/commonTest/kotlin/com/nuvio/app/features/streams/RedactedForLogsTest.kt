package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class RedactedForLogsTest {
    @Test
    fun hidesSecretsInTheAddonPath() {
        val url = "https://tivio.example.com/addon/s3cr3tKey-abc123/manifest.json"
        val redacted = url.redactedForLogs()
        assertEquals("https://tivio.example.com/…/manifest.json", redacted)
        assertFalse("s3cr3tKey" in redacted)
    }

    @Test
    fun keepsTheRequestedResource() {
        assertEquals(
            "https://tivio.example.com/…/tt27419420.json",
            "https://tivio.example.com/addon/key/stream/movie/tt27419420.json".redactedForLogs(),
        )
    }

    @Test
    fun dropsQueryAndFragment() {
        assertEquals(
            "https://cdn.example.com/video.mkv",
            "https://cdn.example.com/video.mkv?token=abc#t=10".redactedForLogs(),
        )
    }

    @Test
    fun leavesHostOnlyAlone() {
        assertEquals("https://example.com", "https://example.com/".redactedForLogs())
    }

    @Test
    fun redactsInputWithoutScheme() {
        assertEquals(
            "tivio.example.com/…/manifest.json",
            "tivio.example.com/addon/s3cr3tKey/manifest.json".redactedForLogs(),
        )
    }

    @Test
    fun dropsUserInfo() {
        val redacted = "https://user:p4ss@media.example.com/video.mkv".redactedForLogs()
        assertEquals("https://media.example.com/video.mkv", redacted)
        assertFalse("p4ss" in redacted)
    }

    @Test
    fun hidesALastSegmentThatIsNotAFile() {
        assertEquals("https://example.com/…", "https://example.com/s3cr3tKey".redactedForLogs())
        assertEquals("https://example.com/…/…", "https://example.com/addon/s3cr3tKey".redactedForLogs())
    }
}
