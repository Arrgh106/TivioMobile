package com.nuvio.app.features.addons

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OnlyTivioTest {

    @Test
    fun `manifest parser reads behaviorHints tivio only_tivio`() {
        val manifest = AddonManifestParser.parse(
            manifestUrl = "https://tivio.example/addon/key/manifest.json",
            payload = manifestJson("""{"tivio": {"only_tivio": true}}"""),
        )
        assertTrue(manifest.behaviorHints.onlyTivio)
        assertTrue(manifest.isTivio)
    }

    @Test
    fun `manifest parser defaults only_tivio to false`() {
        listOf(
            null,
            """{}""",
            """{"tivio": {}}""",
            """{"tivio": {"only_tivio": false}}""",
            """{"tivio": {"only_tivio": "yes"}}""",
            """{"tivio": true}""",
            """{"only_tivio": true}""",
            """[]""",
        ).forEach { hints ->
            val manifest = AddonManifestParser.parse(
                manifestUrl = "https://tivio.example/addon/key/manifest.json",
                payload = manifestJson(hints),
            )
            assertFalse(manifest.behaviorHints.onlyTivio, "hints=$hints")
        }
    }

    @Test
    fun `manifest parser keeps the other behavior hints`() {
        val manifest = AddonManifestParser.parse(
            manifestUrl = "https://tivio.example/addon/key/manifest.json",
            payload = manifestJson("""{"configurable": true, "tivio": {"only_tivio": true}}"""),
        )
        assertTrue(manifest.behaviorHints.configurable)
        assertTrue(manifest.behaviorHints.onlyTivio)
    }

    @Test
    fun `only tivio needs exactly the tivio add-on with the hint`() {
        assertTrue(isOnlyTivioAddonList(listOf(tivio(onlyTivio = true)), BACKEND))
        assertFalse(isOnlyTivioAddonList(listOf(tivio(onlyTivio = false)), BACKEND))
        assertFalse(isOnlyTivioAddonList(emptyList(), BACKEND))
        assertFalse(isOnlyTivioAddonList(listOf(tivio(onlyTivio = true), foreign()), BACKEND))
        assertFalse(isOnlyTivioAddonList(listOf(foreign(onlyTivio = true)), BACKEND))
        assertFalse(
            isOnlyTivioAddonList(listOf(ManagedAddon(manifestUrl = TIVIO_URL, isRefreshing = true)), BACKEND),
        )
    }

    @Test
    fun `only tivio rule drops leftovers and keeps tivio enabled`() {
        val pending = ManagedAddon(manifestUrl = "https://pending.example/manifest.json", isRefreshing = true)
        val pruned = listOf(foreign(), tivio(onlyTivio = true, enabled = false), pending)
            .withOnlyTivioRuleApplied(BACKEND)

        assertEquals(1, pruned.size)
        assertTrue(pruned.single().manifest!!.isTivio)
        assertTrue(pruned.single().enabled)
        assertTrue(isOnlyTivioAddonList(pruned, BACKEND))
    }

    @Test
    fun `only tivio rule leaves the list alone without the hint`() {
        val addons = listOf(foreign(), tivio(onlyTivio = false, enabled = false))
        assertEquals(addons, addons.withOnlyTivioRuleApplied(BACKEND))
        assertFalse(addons.tivioRequiresOnlyTivio(BACKEND))
    }

    @Test
    fun `tivio comes first for movies and series`() {
        val other = manifest(id = "other")
        val tivio = manifest(id = TIVIO_ADDON_MANIFEST_ID)
        val third = manifest(id = "third")
        listOf("movie", "series", "anime").forEach { type ->
            assertEquals(
                listOf(TIVIO_ADDON_MANIFEST_ID, "other", "third"),
                listOf(other, tivio, third).inMetaPriorityOrder(type).map(AddonManifest::id),
                "type=$type",
            )
        }
    }

    @Test
    fun `awaiting provisioning only for an eligible empty list`() {
        assertTrue(isAwaitingAddonProvisioning(eligible = true, addons = emptyList()))
        assertFalse(isAwaitingAddonProvisioning(eligible = false, addons = emptyList()))
        assertFalse(isAwaitingAddonProvisioning(eligible = true, addons = listOf(tivio(onlyTivio = true))))
        assertFalse(
            isAwaitingAddonProvisioning(
                eligible = true,
                addons = listOf(ManagedAddon(manifestUrl = TIVIO_URL, isRefreshing = true)),
            ),
        )
    }

    @Test
    fun `awaiting provisioning needs a plausible profile`() {
        assertFalse(isAwaitingAddonProvisioning(eligible = true, addons = emptyList(), plausible = false))
        assertTrue(isAwaitingAddonProvisioning(eligible = true, addons = emptyList(), plausible = true))
    }

    @Test
    fun `provisioning is plausible for only tivio accounts and new profiles only`() {
        val now = 1_000_000_000L
        // Last known only_tivio: every profile gets the Tivio row, empty means "not yet".
        assertTrue(isAddonProvisioningPlausible(lastKnownOnlyTivio = true, profileCreatedAtEpochMs = null, nowEpochMs = now))
        // A profile created a few minutes ago (or slightly "in the future" by clock skew).
        assertTrue(isAddonProvisioningPlausible(null, profileCreatedAtEpochMs = now - 2 * 60_000L, nowEpochMs = now))
        assertTrue(isAddonProvisioningPlausible(false, profileCreatedAtEpochMs = now + 30_000L, nowEpochMs = now))
        // An older profile without add-ons on purpose: the usual empty state.
        assertFalse(
            isAddonProvisioningPlausible(
                lastKnownOnlyTivio = false,
                profileCreatedAtEpochMs = now - ADDON_PROVISIONING_NEW_PROFILE_WINDOW_MS - 1L,
                nowEpochMs = now,
            ),
        )
        assertFalse(isAddonProvisioningPlausible(lastKnownOnlyTivio = null, profileCreatedAtEpochMs = null, nowEpochMs = now))
    }

    @Test
    fun `install stays blocked while the tivio manifest failed and only tivio was last known`() {
        val failedTivio = ManagedAddon(manifestUrl = TIVIO_URL, errorMessage = "HTTP 503")
        assertTrue(isAddonInstallBlockedFor(listOf(failedTivio), lastKnownOnlyTivio = true, backendUrl = BACKEND))
        assertFalse(isAddonInstallBlockedFor(listOf(failedTivio), lastKnownOnlyTivio = false, backendUrl = BACKEND))
        assertFalse(isAddonInstallBlockedFor(listOf(failedTivio), lastKnownOnlyTivio = null, backendUrl = BACKEND))
        // A loaded manifest is the current truth.
        assertTrue(isAddonInstallBlockedFor(listOf(tivio(onlyTivio = true)), lastKnownOnlyTivio = null, backendUrl = BACKEND))
        assertFalse(isAddonInstallBlockedFor(listOf(tivio(onlyTivio = false)), lastKnownOnlyTivio = true, backendUrl = BACKEND))
    }

    @Test
    fun `loaded tivio only tivio is read from the tivio manifest only`() {
        assertEquals(true, listOf(foreign(), tivio(onlyTivio = true)).loadedTivioOnlyTivio(BACKEND))
        assertEquals(false, listOf(tivio(onlyTivio = false)).loadedTivioOnlyTivio(BACKEND))
        assertEquals(null, listOf(foreign(onlyTivio = true)).loadedTivioOnlyTivio(BACKEND))
        assertEquals(null, listOf(ManagedAddon(manifestUrl = TIVIO_URL)).loadedTivioOnlyTivio(BACKEND))
    }

    private fun manifestJson(behaviorHints: String?): String = buildString {
        append("""{"id":"$TIVIO_ADDON_MANIFEST_ID","name":"Tivio","version":"1.0.0",""")
        append(""""resources":["stream","catalog"],"types":["movie","series"],"catalogs":[]""")
        if (behaviorHints != null) append(""","behaviorHints":$behaviorHints""")
        append("}")
    }

    private fun manifest(
        id: String,
        onlyTivio: Boolean = false,
        url: String = "https://$id.example/manifest.json",
    ) = AddonManifest(
        id = id,
        name = id,
        description = "",
        version = "1.0.0",
        resources = listOf(AddonResource(name = "stream", types = listOf("movie"))),
        types = listOf("movie"),
        behaviorHints = AddonBehaviorHints(onlyTivio = onlyTivio),
        transportUrl = url,
    )

    private fun tivio(onlyTivio: Boolean, enabled: Boolean = true) = ManagedAddon(
        manifestUrl = TIVIO_URL,
        manifest = manifest(TIVIO_ADDON_MANIFEST_ID, onlyTivio, TIVIO_URL),
        enabled = enabled,
    )

    private fun foreign(onlyTivio: Boolean = false) = ManagedAddon(
        manifestUrl = "https://foreign.example/manifest.json",
        manifest = manifest("foreign", onlyTivio),
    )

    private companion object {
        const val TIVIO_URL = "https://tivio.example/addon/key/manifest.json"
        const val BACKEND = "https://tivio.example"
    }
}
