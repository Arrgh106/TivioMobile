package com.nuvio.app.features.addons

import com.nuvio.app.core.network.ServerConfiguration
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.core.network.hasExplicitHost
import io.ktor.http.Url

/** The manifest id of the Tivio add-on (the user's own backend). */
const val TIVIO_ADDON_MANIFEST_ID = "org.tivio.sources"

/**
 * Whether the manifest *claims* to be Tivio. Any add-on can claim this id, so use it only for
 * harmless display and ordering decisions; privileged behaviour (only_tivio, blocking add-on
 * management) needs [ManagedAddon.isTrustedTivio].
 */
val AddonManifest.isTivio: Boolean
    get() = id == TIVIO_ADDON_MANIFEST_ID

/**
 * The URL the Tivio add-on trust is anchored to for [server]: its `addon_origin` from discovery, or
 * its backend URL when the server reported none (older servers, configurations stored before the
 * field existed). Null while no server is configured (then no add-on is trusted as Tivio).
 */
internal fun tivioAddonTrustAnchorOf(server: ServerConfiguration): String? =
    server.takeIf { it.isConfigured }
        ?.tivioAddonTrustAnchor
        ?.takeIf { it.isNotBlank() }

/** [tivioAddonTrustAnchorOf] for the active server: pass it as the trust anchor of the checks below. */
internal fun configuredTivioAddonOrigin(): String? =
    tivioAddonTrustAnchorOf(ServerConfigurationRepository.active.value)

/** Scheme, lower-case host and effective port of an absolute http(s) URL; null for anything else. */
private data class HttpOrigin(val scheme: String, val host: String, val port: Int)

private fun httpOriginOf(url: String?): HttpOrigin? {
    val value = url?.trim().orEmpty()
    // Without an explicit scheme Ktor would fill in defaults (e.g. host "localhost"): refuse.
    if (!value.startsWith("https://", ignoreCase = true) && !value.startsWith("http://", ignoreCase = true)) {
        return null
    }
    val parsed = runCatching { Url(value) }.getOrNull() ?: return null
    val scheme = parsed.protocol.name.lowercase()
    if (scheme != "http" && scheme != "https") return null
    val host = parsed.host.trim().lowercase()
    if (host.isEmpty()) return null
    // Ktor fills in "localhost" when the host is missing (e.g. "https://"): refuse that.
    if (!hasExplicitHost(value, parsed)) return null
    return HttpOrigin(scheme = scheme, host = host, port = parsed.port)
}

/*
 * Note on naming: the `backendUrl` parameters below take the Tivio trust anchor, i.e.
 * [configuredTivioAddonOrigin] (the server's `addon_origin`, else its backend URL). The name is kept
 * for the existing callers; only the origin of the value is compared.
 */

/** Whether [backendUrl] (the trust anchor) is an absolute http(s) URL the app can anchor trust to. */
internal fun isUsableTivioBackendUrl(backendUrl: String?): Boolean = httpOriginOf(backendUrl) != null

/**
 * Whether [addonUrl] is served by the trust anchor [backendUrl] (see [configuredTivioAddonOrigin]):
 * same scheme, host (case ignored) and port (an omitted port counts as the scheme's default). False
 * when either URL is missing or not an absolute http(s) URL, so an unknown anchor trusts nothing.
 */
internal fun isTivioBackendOrigin(addonUrl: String?, backendUrl: String?): Boolean {
    val backend = httpOriginOf(backendUrl) ?: return false
    val candidate = httpOriginOf(addonUrl) ?: return false
    return candidate == backend
}

/**
 * The trusted Tivio add-on: its loaded manifest has the Tivio id AND both its manifest URL and its
 * transport URL are on the trust anchor's origin ([backendUrl], see [configuredTivioAddonOrigin]:
 * the server's `addon_origin`, else its backend URL). Only this add-on may switch on
 * privileged behaviour (only_tivio pruning, blocking add-on management, provisioning hints).
 */
internal fun ManagedAddon.isTrustedTivio(backendUrl: String?): Boolean {
    val loaded = manifest ?: return false
    return loaded.isTivio &&
        isTivioBackendOrigin(manifestUrl, backendUrl) &&
        isTivioBackendOrigin(loaded.transportUrl, backendUrl)
}

/**
 * A manifest with the Tivio id that is NOT served from the trust anchor's origin ([backendUrl], see
 * [configuredTivioAddonOrigin]): it impersonates Tivio and must not be installed.
 */
internal fun isTivioImpersonation(manifest: AddonManifest, manifestUrl: String, backendUrl: String?): Boolean =
    manifest.isTivio && !isTivioBackendOrigin(manifestUrl, backendUrl)

/**
 * The order in which `meta` add-ons are asked. Tivio comes first for every type (movies and series)
 * whatever the add-on order in the settings: it is the app's own metadata source. The others keep
 * their order (stable sort). [type] is kept for callers; it no longer changes the order.
 */
@Suppress("UNUSED_PARAMETER")
fun List<AddonManifest>.inMetaPriorityOrder(type: String): List<AddonManifest> =
    sortedBy { if (it.isTivio) 0 else 1 }

/**
 * Whether [addons] is an "only Tivio" account: exactly one add-on, it is the trusted Tivio add-on
 * (see [isTrustedTivio]), and its manifest reports `behaviorHints.tivio.only_tivio = true`.
 */
internal fun isOnlyTivioAddonList(addons: List<ManagedAddon>, backendUrl: String?): Boolean {
    val single = addons.singleOrNull() ?: return false
    if (!single.isTrustedTivio(backendUrl)) return false
    return single.manifest?.behaviorHints?.onlyTivio == true
}

/** Whether any loaded, trusted Tivio manifest in [addons] says `only_tivio`. */
internal fun List<ManagedAddon>.tivioRequiresOnlyTivio(backendUrl: String?): Boolean =
    any { addon -> addon.isTrustedTivio(backendUrl) && addon.manifest?.behaviorHints?.onlyTivio == true }

/**
 * Applies the "only Tivio" rule locally: once the trusted Tivio manifest reports `only_tivio`, every
 * add-on that is not a loaded trusted Tivio add-on is a leftover (the server already removed it), so
 * it is dropped, and the Tivio add-on is forced enabled (its management UI is hidden, a disabled row
 * could never be turned back on). Returns the list unchanged when the rule is not active.
 */
internal fun List<ManagedAddon>.withOnlyTivioRuleApplied(backendUrl: String?): List<ManagedAddon> {
    if (!tivioRequiresOnlyTivio(backendUrl)) return this
    return filter { addon -> addon.isTrustedTivio(backendUrl) }
        .map { addon -> if (addon.enabled) addon else addon.copy(enabled = true) }
}
