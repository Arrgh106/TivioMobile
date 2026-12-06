package com.nuvio.app.features.collection

import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.TIVIO_ADDON_MANIFEST_ID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** SF5 (which unresolved folder sources are "empty, no error") and CR1 (429 handling). */
class FolderSourceRulesTest {
    private val collCatalog = "tivio-coll-0b6f0000-0000-4000-8000-000000000002"
    private val collSource = CollectionCatalogSource(TIVIO_ADDON_MANIFEST_ID, "movie", collCatalog)

    private fun manifest(id: String, vararg catalogs: AddonCatalog) = AddonManifest(
        id = id,
        name = id,
        description = "",
        version = "1",
        resources = emptyList(),
        types = listOf("movie"),
        catalogs = catalogs.toList(),
        transportUrl = "https://addon.example/$id",
    )

    private fun tivio(
        vararg catalogs: AddonCatalog,
        loaded: Boolean = true,
        refreshing: Boolean = false,
        error: String? = null,
        enabled: Boolean = true,
    ) = ManagedAddon(
        manifestUrl = "https://addon.example/tivio/manifest.json",
        manifest = if (loaded) manifest(TIVIO_ADDON_MANIFEST_ID, *catalogs) else null,
        enabled = enabled,
        isRefreshing = refreshing,
        errorMessage = error,
    )

    // --- Outcome of an unresolved source -------------------------------------------------------

    @Test
    fun collectionCatalogMissingFromLoadedTivioManifestIsEmptyWithoutError() {
        val addons = listOf(tivio(AddonCatalog("movie", "tivio-row-movie-trending", "Trend")))

        assertEquals(
            UnresolvedFolderSourceOutcome.EmptyTivioCollection,
            unresolvedFolderSourceOutcome(collSource, addons),
        )
    }

    @Test
    fun collectionCatalogWithTivioManifestNotLoadedKeepsTheError() {
        listOf(
            listOf(tivio(loaded = false, refreshing = true)),
            listOf(tivio(loaded = false, error = "failed")),
            listOf(tivio(enabled = false)),
            emptyList(),
        ).forEach { addons ->
            assertEquals(
                UnresolvedFolderSourceOutcome.NotAvailable,
                unresolvedFolderSourceOutcome(collSource, addons),
            )
        }
    }

    @Test
    fun otherTivioCatalogsAndOtherAddonsKeepTheError() {
        val addons = listOf(tivio(AddonCatalog("movie", "tivio-row-movie-trending", "Trend")))

        // A user folder pointing at a Tivio row that Root switched off.
        val disabledRow = CollectionCatalogSource(TIVIO_ADDON_MANIFEST_ID, "movie", "tivio-row-movie-now-playing")
        val otherAddon = CollectionCatalogSource("com.example.other", "movie", "top")

        assertEquals(UnresolvedFolderSourceOutcome.NotAvailable, unresolvedFolderSourceOutcome(disabledRow, addons))
        assertEquals(UnresolvedFolderSourceOutcome.NotAvailable, unresolvedFolderSourceOutcome(otherAddon, addons))
    }

    @Test
    fun collectionCatalogStillListedButUnresolvableIsNotSilentlyEmpty() {
        // Listed in the manifest (so the season did not end) but resolution failed for another
        // reason: keep the error instead of hiding it.
        val addons = listOf(tivio(AddonCatalog("movie", collCatalog, "Weihnachtsfilme")))

        assertEquals(UnresolvedFolderSourceOutcome.NotAvailable, unresolvedFolderSourceOutcome(collSource, addons))
    }

    // --- Waiting for manifests -----------------------------------------------------------------

    @Test
    fun manifestsAreSettledOnlyWhenNothingIsLoadingAnymore() {
        val sources = listOf(collSource)

        assertFalse(folderManifestsSettled(emptyList(), sources))
        assertFalse(folderManifestsSettled(listOf(tivio(loaded = false, refreshing = true)), sources))
        // Not loaded yet and the refresh has not started: still waiting.
        assertFalse(folderManifestsSettled(listOf(tivio(loaded = false)), sources))
        assertTrue(folderManifestsSettled(listOf(tivio(loaded = false, error = "failed")), sources))
        assertTrue(folderManifestsSettled(listOf(tivio()), sources))
    }

    @Test
    fun manifestsAreSettledAsSoonAsEverySourceResolves() {
        val other = ManagedAddon(
            manifestUrl = "https://addon.example/other/manifest.json",
            manifest = null,
            isRefreshing = true,
        )
        val addons = listOf(tivio(AddonCatalog("movie", collCatalog, "Weihnachtsfilme")), other)

        assertTrue(folderManifestsSettled(addons, listOf(collSource)))
    }

    // --- 429 -----------------------------------------------------------------------------------

    @Test
    fun rateLimitIsRetriedCappedAndNeverAnError() {
        assertEquals(FolderRateLimitDecision.Fail, folderRateLimitDecision(isRateLimited = false, retriesSoFar = 0))
        repeat(FOLDER_RATE_LIMIT_MAX_RETRIES) { retries ->
            assertEquals(FolderRateLimitDecision.Retry, folderRateLimitDecision(isRateLimited = true, retriesSoFar = retries))
        }
        assertEquals(
            FolderRateLimitDecision.GiveUpQuietly,
            folderRateLimitDecision(isRateLimited = true, retriesSoFar = FOLDER_RATE_LIMIT_MAX_RETRIES),
        )
    }
}
