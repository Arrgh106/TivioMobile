package com.nuvio.app.features.home

import com.nuvio.app.features.addons.AddonBehaviorHints
import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonResource
import com.nuvio.app.features.addons.ManagedAddon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class HomeCatalogDefinitionTest {
    private val definition = HomeCatalogDefinition(
        key = "addon:movie:popular",
        defaultTitle = "Popular - Movie",
        catalogName = "Popular",
        addonName = "Addon",
        manifestUrl = "https://example.com/manifest.json",
        type = "movie",
        catalogId = "popular",
        supportsPagination = true,
        descriptorSignature = "signature",
    )

    @Test
    fun `shows the type suffix by default`() {
        assertEquals("Popular - Movie", definition.titleFor(showCatalogType = true))
    }

    @Test
    fun `omits the type suffix when disabled`() {
        assertEquals("Popular", definition.titleFor(showCatalogType = false))
    }

    @Test
    fun `addon refresh signature tracks unresolved terminal and loaded manifest states`() {
        val pendingAddon = ManagedAddon(
            manifestUrl = "https://example.test/manifest.json",
            isRefreshing = true,
        )
        val failedAddon = pendingAddon.copy(
            isRefreshing = false,
            errorMessage = "Timed out",
        )
        val loadedAddon = pendingAddon.copy(
            manifest = AddonManifest(
                id = "addon",
                name = "Addon",
                description = "",
                version = "1.0.0",
                resources = listOf(AddonResource(name = "meta", types = listOf("movie"))),
                types = listOf("movie"),
                catalogs = emptyList(),
                transportUrl = pendingAddon.manifestUrl,
            ),
            isRefreshing = false,
        )

        val pendingSignature = buildAddonCatalogRefreshSignature(listOf(pendingAddon))
        val failedSignature = buildAddonCatalogRefreshSignature(listOf(failedAddon))
        val loadedSignature = buildAddonCatalogRefreshSignature(listOf(loadedAddon))

        assertTrue(pendingSignature.isNotEmpty())
        assertNotEquals(pendingSignature, failedSignature)
        assertNotEquals(pendingSignature, loadedSignature)
        assertNotEquals(failedSignature, loadedSignature)
    }

    private val catalogA = AddonCatalog(type = "movie", id = "tivio-row-movie-trending", name = "Im Trend")
    private val catalogB = AddonCatalog(type = "movie", id = "tivio-row-movie-now-playing", name = "Neu im Kino")

    private fun loadedTivio(
        catalogs: List<AddonCatalog> = listOf(catalogA),
        version: String = "1.0.0",
        onlyTivio: Boolean = true,
    ) = ManagedAddon(
        manifestUrl = "https://tivio.example/addon/key/manifest.json",
        manifest = AddonManifest(
            id = "org.tivio.sources",
            name = "Tivio",
            description = "",
            version = version,
            resources = listOf(AddonResource(name = "catalog", types = listOf("movie"))),
            types = listOf("movie"),
            catalogs = catalogs,
            behaviorHints = AddonBehaviorHints(onlyTivio = onlyTivio),
            transportUrl = "https://tivio.example/addon/key/manifest.json",
        ),
    )

    private fun rowSignature(addon: ManagedAddon, catalog: AddonCatalog): String =
        buildHomeCatalogDescriptorSignature(addon, addon.manifest!!, catalog)

    @Test
    fun `refresh state of a loaded manifest changes neither signature`() {
        val loaded = loadedTivio()
        val refreshing = loaded.copy(isRefreshing = true)
        val failedRefresh = loaded.copy(errorMessage = "Timed out")

        assertEquals(buildAddonCatalogRefreshSignature(listOf(loaded)), buildAddonCatalogRefreshSignature(listOf(refreshing)))
        assertEquals(buildAddonCatalogRefreshSignature(listOf(loaded)), buildAddonCatalogRefreshSignature(listOf(failedRefresh)))
        assertEquals(rowSignature(loaded, catalogA), rowSignature(refreshing, catalogA))
        assertEquals(rowSignature(loaded, catalogA), rowSignature(failedRefresh, catalogA))
    }

    @Test
    fun `an identical re-fetched manifest keeps the signatures`() {
        assertEquals(
            buildAddonCatalogRefreshSignature(listOf(loadedTivio())),
            buildAddonCatalogRefreshSignature(listOf(loadedTivio())),
        )
        assertEquals(rowSignature(loadedTivio(), catalogA), rowSignature(loadedTivio(), catalogA))
    }

    @Test
    fun `a new catalog rebuilds definitions but keeps existing rows`() {
        val before = loadedTivio(catalogs = listOf(catalogA))
        val after = loadedTivio(catalogs = listOf(catalogA, catalogB), version = "1.0.1", onlyTivio = false)

        assertNotEquals(buildAddonCatalogRefreshSignature(listOf(before)), buildAddonCatalogRefreshSignature(listOf(after)))
        assertEquals(rowSignature(before, catalogA), rowSignature(after, catalogA))
        assertNotEquals(rowSignature(after, catalogA), rowSignature(after, catalogB))
    }

    @Test
    fun `a changed catalog definition reloads that row`() {
        val addon = loadedTivio()
        val withGenre = catalogA.copy(
            extra = listOf(com.nuvio.app.features.addons.AddonExtraProperty(name = "genre", options = listOf("Action"))),
        )
        assertNotEquals(rowSignature(addon, catalogA), rowSignature(addon, withGenre))
        assertNotEquals(rowSignature(addon, catalogA), rowSignature(addon.copy(enabled = false), catalogA))
    }
}
