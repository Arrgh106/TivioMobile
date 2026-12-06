package com.nuvio.app.features.player

import com.nuvio.app.features.addons.AddonHttpException
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonRateLimit
import com.nuvio.app.features.addons.AddonRateLimitGate
import com.nuvio.app.features.addons.AddonResource
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.TIVIO_ADDON_MANIFEST_ID
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AddonSubtitleTivioTest {

    @AfterTest
    fun resetGate() {
        AddonRateLimit.gate = AddonRateLimitGate()
    }

    @Test
    fun `episode video id goes to tivio unchanged`() {
        listOf(
            "tt0903747:tvdb:349232",
            "tmdb:4629:tmdb:334079",
            "tvdb:81189:tvdb:349232",
            "tt0903747:1:5",
        ).forEach { videoId ->
            val request = buildAddonSubtitleRequests(
                addons = listOf(tivio()),
                type = "series",
                videoId = videoId,
            ).single()
            assertEquals(
                "$TIVIO_BASE/subtitles/series/${videoId.replace(":", "%3A")}.json",
                request.url,
                "videoId=$videoId",
            )
            assertEquals(TIVIO_ADDON_MANIFEST_ID, request.addonId)
        }
    }

    @Test
    fun `movie tmdb id goes to tivio with extras`() {
        val request = buildAddonSubtitleRequests(
            addons = listOf(tivio()),
            type = "movie",
            videoId = "tmdb:603",
            extras = SubtitleRequestExtras(filename = "Movie.mkv", videoSize = 42L, videoHash = "abc"),
        ).single()
        assertEquals(
            "$TIVIO_BASE/subtitles/movie/tmdb%3A603/videoHash=abc&videoSize=42&filename=Movie.mkv.json",
            request.url,
        )
    }

    @Test
    fun `tv type is sent as series`() {
        val request = buildAddonSubtitleRequests(listOf(tivio()), type = "tv", videoId = "tt1:1:1").single()
        assertTrue(request.url.contains("/subtitles/series/"))
    }

    @Test
    fun `add-ons without subtitles resource or prefix are skipped`() {
        val noSubtitles = tivio(resources = listOf(AddonResource(name = "stream", types = listOf("movie"))))
        assertTrue(buildAddonSubtitleRequests(listOf(noSubtitles), "movie", "tmdb:603").isEmpty())
        assertTrue(buildAddonSubtitleRequests(listOf(tivio()), "movie", "kitsu:1").isEmpty())
        assertTrue(buildAddonSubtitleRequests(listOf(tivio(enabled = false)), "movie", "tt1").isEmpty())
    }

    @Test
    fun `separate opensubtitles add-on is still asked`() {
        val openSubtitles = ManagedAddon(
            manifestUrl = "https://opensubtitles-v3.strem.io/manifest.json",
            manifest = manifest(
                id = "org.stremio.opensubtitlesv3",
                url = "https://opensubtitles-v3.strem.io/manifest.json",
                resources = listOf(
                    AddonResource(name = "subtitles", types = listOf("movie", "series"), idPrefixes = listOf("tt")),
                ),
            ),
        )
        val ids = buildAddonSubtitleRequests(listOf(tivio(), openSubtitles), "movie", "tt0133093")
            .map(SubtitleAddonRequest::addonId)
        assertEquals(listOf(TIVIO_ADDON_MANIFEST_ID, "org.stremio.opensubtitlesv3"), ids)
    }

    @Test
    fun `iso 639-2 codes from tivio map to app language codes`() {
        assertEquals("de", normalizeLanguageCode("ger"))
        assertEquals("en", normalizeLanguageCode("eng"))
        assertEquals("de", normalizeLanguageCode("GER"))
        assertTrue(SubtitleLanguageMatching.matchesLanguageCode("ger", "de"))
        assertTrue(SubtitleLanguageMatching.matchesLanguageCode("eng", "en"))
    }

    @Test
    fun `a 429 is waited out and retried instead of becoming empty`() = runTest {
        AddonRateLimit.gate = AddonRateLimitGate(
            currentTimeMillis = { testScheduler.currentTime },
            slotSpacingMillis = 0L,
        )
        var calls = 0
        val body = fetchAddonSubtitleResponse("$TIVIO_BASE/subtitles/movie/tmdb%3A603.json") {
            calls++
            if (calls == 1) throw AddonHttpException(429, retryAfterSeconds = 25L)
            """{"subtitles":[]}"""
        }
        assertEquals("""{"subtitles":[]}""", body)
        assertEquals(2, calls)
        // The 25 s wait is longer than the 10 s attempt timeout and must not cut the retry off.
        assertTrue(testScheduler.currentTime >= 25_000L)
    }

    @Test
    fun `persistent 429 is rethrown, not turned into an empty answer`() = runTest {
        AddonRateLimit.gate = AddonRateLimitGate(
            currentTimeMillis = { testScheduler.currentTime },
            slotSpacingMillis = 0L,
        )
        val error = assertFailsWith<AddonHttpException> {
            fetchAddonSubtitleResponse("$TIVIO_BASE/subtitles/movie/tmdb%3A603.json") {
                throw AddonHttpException(429, retryAfterSeconds = 1L)
            }
        }
        assertTrue(error.isRateLimited)
    }

    @Test
    fun `a hanging attempt times out per attempt`() = runTest {
        val body = fetchAddonSubtitleResponse("$TIVIO_BASE/subtitles/movie/tt1.json", attemptTimeoutMs = 1_000L) {
            delay(5_000L)
            "late"
        }
        assertNull(body)
    }

    @Test
    fun `one add-on hanging past the overall timeout yields empty without blocking the others`() = runTest {
        val slow = SubtitleAddonRequest(url = "$TIVIO_BASE/subtitles/movie/slow.json", addonId = "a", addonName = "A")
        val failing = SubtitleAddonRequest(url = "$TIVIO_BASE/subtitles/movie/bad.json", addonId = "b", addonName = "B")
        val loaded = mutableListOf<String>()
        val result = loadAddonSubtitles(
            requests = listOf(slow, failing),
            overallTimeoutMs = 45_000L,
            fetch = { url ->
                if (url.endsWith("slow.json")) {
                    delay(120_000L)
                    """{"subtitles":[]}"""
                } else {
                    throw AddonHttpException(429, retryAfterSeconds = 5L)
                }
            },
        ) { request, subtitles ->
            assertTrue(subtitles.isEmpty())
            loaded += request.addonId
        }
        assertTrue(result.isEmpty())
        assertEquals(setOf("a", "b"), loaded.toSet())
        assertTrue(testScheduler.currentTime <= 45_000L)
    }

    private fun manifest(
        id: String,
        url: String,
        resources: List<AddonResource>,
    ) = AddonManifest(
        id = id,
        name = id,
        description = "",
        version = "1.0.0",
        resources = resources,
        types = listOf("movie", "series"),
        transportUrl = url,
    )

    private fun tivio(
        enabled: Boolean = true,
        resources: List<AddonResource> = listOf(
            AddonResource(
                name = "subtitles",
                types = listOf("movie", "series"),
                idPrefixes = listOf("tt", "tmdb:", "tvdb:"),
            ),
        ),
    ) = ManagedAddon(
        manifestUrl = TIVIO_URL,
        manifest = manifest(TIVIO_ADDON_MANIFEST_ID, TIVIO_URL, resources),
        enabled = enabled,
    )

    private companion object {
        const val TIVIO_BASE = "https://tivio.example/addon/key"
        const val TIVIO_URL = "$TIVIO_BASE/manifest.json"
    }
}
