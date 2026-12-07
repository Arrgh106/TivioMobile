package com.nuvio.app.features.addons

import com.nuvio.app.core.network.ServerCapabilities
import com.nuvio.app.core.network.ServerConfiguration
import com.nuvio.app.core.network.UNCONFIGURED_BACKEND_URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Only the Tivio add-on served by the configured backend is trusted for privileged behaviour; an
 * add-on that merely claims the manifest id `org.tivio.sources` must get none of it.
 */
class TivioTrustTest {

    @Test
    fun `trusted tivio needs the tivio id and the backend origin`() {
        assertTrue(trustedTivio(onlyTivio = true).isTrustedTivio(BACKEND))
        assertFalse(impostor(onlyTivio = true).isTrustedTivio(BACKEND))
        assertFalse(foreign().isTrustedTivio(BACKEND))
        // Not loaded yet: nothing to trust.
        assertFalse(ManagedAddon(manifestUrl = TIVIO_URL, isRefreshing = true).isTrustedTivio(BACKEND))
        // A manifest whose transport URL points elsewhere is not trusted either.
        val redirected = ManagedAddon(
            manifestUrl = TIVIO_URL,
            manifest = manifest(TIVIO_ADDON_MANIFEST_ID, onlyTivio = true, url = IMPOSTOR_URL),
        )
        assertFalse(redirected.isTrustedTivio(BACKEND))
    }

    @Test
    fun `impersonating add-on neither prunes nor blocks`() {
        val addons = listOf(foreign(), impostor(onlyTivio = true))

        assertFalse(isOnlyTivioAddonList(listOf(impostor(onlyTivio = true)), BACKEND))
        assertFalse(addons.tivioRequiresOnlyTivio(BACKEND))
        assertEquals(addons, addons.withOnlyTivioRuleApplied(BACKEND))
        assertNull(addons.loadedTivioOnlyTivio(BACKEND))
        assertFalse(isAddonInstallBlockedFor(addons, lastKnownOnlyTivio = null, backendUrl = BACKEND))
        assertFalse(isAddonInstallBlockedFor(listOf(impostor(onlyTivio = true)), null, BACKEND))
    }

    @Test
    fun `impersonating add-on can always be removed`() {
        assertFalse(isAddonRemovalBlockedFor(listOf(impostor(onlyTivio = true)), IMPOSTOR_URL, BACKEND))
        // Even next to an active trusted only_tivio add-on (before pruning ran).
        val mixed = listOf(trustedTivio(onlyTivio = true), impostor(onlyTivio = true))
        assertFalse(isAddonRemovalBlockedFor(mixed, IMPOSTOR_URL, BACKEND))
        assertTrue(isAddonRemovalBlockedFor(mixed, TIVIO_URL, BACKEND))
    }

    @Test
    fun `installing an impersonating add-on is refused`() {
        val claimed = manifest(TIVIO_ADDON_MANIFEST_ID, onlyTivio = true, url = IMPOSTOR_URL)
        assertTrue(isTivioImpersonation(claimed, IMPOSTOR_URL, BACKEND))
        // Unknown backend: a Tivio claim can never be verified, so it is refused too.
        assertTrue(isTivioImpersonation(claimed, IMPOSTOR_URL, null))
        // The real Tivio add-on from the backend and any other add-on install normally.
        val real = manifest(TIVIO_ADDON_MANIFEST_ID, onlyTivio = true, url = TIVIO_URL)
        assertFalse(isTivioImpersonation(real, TIVIO_URL, BACKEND))
        assertFalse(isTivioImpersonation(manifest("foreign"), "https://foreign.example/manifest.json", BACKEND))
    }

    @Test
    fun `trusted tivio on the backend host behaves as before`() {
        val addons = listOf(foreign(), trustedTivio(onlyTivio = true, enabled = false))

        assertTrue(addons.tivioRequiresOnlyTivio(BACKEND))
        val pruned = addons.withOnlyTivioRuleApplied(BACKEND)
        assertEquals(listOf(TIVIO_URL), pruned.map { it.manifestUrl })
        assertTrue(pruned.single().enabled)
        assertTrue(isOnlyTivioAddonList(pruned, BACKEND))
        assertTrue(isAddonInstallBlockedFor(pruned, lastKnownOnlyTivio = null, backendUrl = BACKEND))
        assertTrue(isAddonRemovalBlockedFor(pruned, TIVIO_URL, BACKEND))
        assertEquals(true, pruned.loadedTivioOnlyTivio(BACKEND))
    }

    @Test
    fun `trusted tivio without only_tivio blocks nothing`() {
        val addons = listOf(foreign(), trustedTivio(onlyTivio = false))
        assertFalse(isAddonInstallBlockedFor(addons, lastKnownOnlyTivio = false, backendUrl = BACKEND))
        assertFalse(isAddonRemovalBlockedFor(addons, TIVIO_URL, BACKEND))
        assertEquals(false, addons.loadedTivioOnlyTivio(BACKEND))
    }

    @Test
    fun `unknown backend gives no privileged behaviour`() {
        val addons = listOf(foreign(), trustedTivio(onlyTivio = true))
        listOf(null, "", "   ", "not a url", "tivio.example").forEach { backend ->
            assertFalse(addons.tivioRequiresOnlyTivio(backend), "backend=$backend")
            assertEquals(addons, addons.withOnlyTivioRuleApplied(backend), "backend=$backend")
            assertFalse(isOnlyTivioAddonList(listOf(trustedTivio(onlyTivio = true)), backend), "backend=$backend")
            assertFalse(isAddonInstallBlockedFor(addons, lastKnownOnlyTivio = true, backendUrl = backend), "backend=$backend")
            assertFalse(isAddonRemovalBlockedFor(addons, TIVIO_URL, backend), "backend=$backend")
            assertNull(addons.loadedTivioOnlyTivio(backend), "backend=$backend")
        }
    }

    @Test
    fun `backend origin compares host case-insensitively and the port`() {
        val addon = "https://tivio.example/addon/key/manifest.json"
        assertTrue(isTivioBackendOrigin(addon, "https://tivio.example"))
        assertTrue(isTivioBackendOrigin(addon, "https://TIVIO.Example/"))
        assertTrue(isTivioBackendOrigin("https://Tivio.EXAMPLE/addon/k/manifest.json", "https://tivio.example"))
        // An explicit default port equals the omitted one.
        assertTrue(isTivioBackendOrigin(addon, "https://tivio.example:443"))
        // A backend with a path still anchors to its origin.
        assertTrue(isTivioBackendOrigin(addon, "https://tivio.example/base"))
        assertTrue(isTivioBackendOrigin("http://192.168.1.5:8000/addon/k/manifest.json", "http://192.168.1.5:8000"))

        assertFalse(isTivioBackendOrigin(addon, "https://tivio.example:8443"))
        assertFalse(isTivioBackendOrigin("http://192.168.1.5:8001/addon/k/manifest.json", "http://192.168.1.5:8000"))
        assertFalse(isTivioBackendOrigin(addon, "http://tivio.example"))
        assertFalse(isTivioBackendOrigin(addon, "https://other.example"))
        assertFalse(isTivioBackendOrigin("https://tivio.example.evil.test/addon/k/manifest.json", "https://tivio.example"))
        assertFalse(isTivioBackendOrigin("https://tivio.example@evil.test/addon/k/manifest.json", "https://tivio.example"))
        assertFalse(isTivioBackendOrigin("tivio.example/addon/k/manifest.json", "https://tivio.example"))
        assertFalse(isTivioBackendOrigin(null, "https://tivio.example"))
        assertFalse(isTivioBackendOrigin(addon, null))
    }

    @Test
    fun `trust anchor is addon_origin when the server reports one`() {
        val server = server(backendUrl = "https://api.tivio.example", addonOrigin = "https://addons.tivio.example")
        val anchor = tivioAddonTrustAnchorOf(server)
        assertEquals("https://addons.tivio.example", anchor)

        // The add-on on addon_origin is trusted although the backend host differs.
        val onAddonOrigin = tivioAt("https://addons.tivio.example/addon/key/manifest.json")
        assertTrue(onAddonOrigin.isTrustedTivio(anchor))
        assertTrue(isOnlyTivioAddonList(listOf(onAddonOrigin), anchor))
        assertFalse(
            isTivioImpersonation(onAddonOrigin.manifest!!, onAddonOrigin.manifestUrl, anchor),
        )

        // An add-on on the backend host is NOT trusted when addon_origin differs.
        val onBackend = tivioAt("https://api.tivio.example/addon/key/manifest.json")
        assertFalse(onBackend.isTrustedTivio(anchor))
        assertFalse(isOnlyTivioAddonList(listOf(onBackend), anchor))
        assertTrue(isTivioImpersonation(onBackend.manifest!!, onBackend.manifestUrl, anchor))
        assertFalse(isAddonInstallBlockedFor(listOf(onBackend), lastKnownOnlyTivio = null, backendUrl = anchor))
    }

    @Test
    fun `ipv6 addon_origin trusts the add-on at that origin`() {
        val server = server(backendUrl = "http://[fd00::2]:8000", addonOrigin = "http://[fd00::1]:8080")
        val anchor = tivioAddonTrustAnchorOf(server)
        assertEquals("http://[fd00::1]:8080", anchor)
        assertTrue(tivioAt("http://[fd00::1]:8080/addon/key/manifest.json").isTrustedTivio(anchor))
        assertTrue(tivioAt("http://[FD00::1]:8080/addon/key/manifest.json").isTrustedTivio(anchor))
        assertFalse(tivioAt("http://[fd00::1]:8081/addon/key/manifest.json").isTrustedTivio(anchor))
        assertFalse(tivioAt("http://[fd00::2]:8000/addon/key/manifest.json").isTrustedTivio(anchor))
    }

    @Test
    fun `urls without a host never match (no implicit localhost)`() {
        val localAddon = "https://localhost/addon/key/manifest.json"
        listOf("https://", "https:///", "https:///x", "https://:443", "http://:8080/x", "https://?x", "https://#f")
            .forEach { anchor ->
                assertFalse(isUsableTivioBackendUrl(anchor), anchor)
                assertFalse(isTivioBackendOrigin(localAddon, anchor), anchor)
                assertFalse(isTivioBackendOrigin(anchor, anchor), anchor)
            }
        assertFalse(isTivioBackendOrigin("https:///addon/key/manifest.json", "https://localhost"))
        // A real localhost URL still works as before.
        assertTrue(isTivioBackendOrigin("http://localhost:8000/addon/k/manifest.json", "http://localhost:8000"))
    }

    @Test
    fun `trust anchor falls back to the backend url without addon_origin`() {
        val server = server(backendUrl = BACKEND, addonOrigin = null)
        val anchor = tivioAddonTrustAnchorOf(server)
        assertEquals(BACKEND, anchor)

        val onBackend = trustedTivio(onlyTivio = true)
        assertTrue(onBackend.isTrustedTivio(anchor))
        assertFalse(isTivioImpersonation(onBackend.manifest!!, onBackend.manifestUrl, anchor))
        assertTrue(isAddonInstallBlockedFor(listOf(onBackend), lastKnownOnlyTivio = null, backendUrl = anchor))

        val elsewhere = tivioAt("https://addons.tivio.example/addon/key/manifest.json")
        assertFalse(elsewhere.isTrustedTivio(anchor))
        assertTrue(isTivioImpersonation(elsewhere.manifest!!, elsewhere.manifestUrl, anchor))
    }

    @Test
    fun `unconfigured server has no trust anchor even with addon_origin`() {
        val server = server(backendUrl = UNCONFIGURED_BACKEND_URL, addonOrigin = "https://addons.tivio.example")
        assertNull(tivioAddonTrustAnchorOf(server))
        assertNull(tivioAddonTrustAnchorOf(server(backendUrl = UNCONFIGURED_BACKEND_URL, addonOrigin = null)))
    }

    private fun server(backendUrl: String, addonOrigin: String?) = ServerConfiguration(
        backendUrl = backendUrl,
        publishableKey = "pk-test",
        capabilities = ServerCapabilities(emailPasswordAuth = true, tvLogin = false),
        isCustom = true,
        addonOrigin = addonOrigin,
    )

    private fun tivioAt(url: String) = ManagedAddon(
        manifestUrl = url,
        manifest = manifest(TIVIO_ADDON_MANIFEST_ID, onlyTivio = true, url = url),
    )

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

    private fun trustedTivio(onlyTivio: Boolean, enabled: Boolean = true) = ManagedAddon(
        manifestUrl = TIVIO_URL,
        manifest = manifest(TIVIO_ADDON_MANIFEST_ID, onlyTivio, TIVIO_URL),
        enabled = enabled,
    )

    private fun impostor(onlyTivio: Boolean) = ManagedAddon(
        manifestUrl = IMPOSTOR_URL,
        manifest = manifest(TIVIO_ADDON_MANIFEST_ID, onlyTivio, IMPOSTOR_URL),
    )

    private fun foreign() = ManagedAddon(
        manifestUrl = "https://foreign.example/manifest.json",
        manifest = manifest("foreign"),
    )

    private companion object {
        const val BACKEND = "https://tivio.example"
        const val TIVIO_URL = "https://tivio.example/addon/key/manifest.json"
        const val IMPOSTOR_URL = "https://impostor.example/addon/key/manifest.json"
    }
}
