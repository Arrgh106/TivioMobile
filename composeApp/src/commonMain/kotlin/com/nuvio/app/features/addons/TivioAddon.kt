package com.nuvio.app.features.addons

/** The manifest id of the Tivio add-on (the user's own backend). */
const val TIVIO_ADDON_MANIFEST_ID = "org.tivio.sources"

val AddonManifest.isTivio: Boolean
    get() = id == TIVIO_ADDON_MANIFEST_ID

/**
 * The order in which `meta` add-ons are asked. Tivio comes first for every type (movies and series)
 * whatever the add-on order in the settings: it is the app's own metadata source. The others keep
 * their order (stable sort). [type] is kept for callers; it no longer changes the order.
 */
@Suppress("UNUSED_PARAMETER")
fun List<AddonManifest>.inMetaPriorityOrder(type: String): List<AddonManifest> =
    sortedBy { if (it.isTivio) 0 else 1 }

/**
 * Whether [addons] is an "only Tivio" account: exactly one add-on, it is Tivio (manifest id
 * [TIVIO_ADDON_MANIFEST_ID]), and its manifest reports `behaviorHints.tivio.only_tivio = true`.
 */
internal fun isOnlyTivioAddonList(addons: List<ManagedAddon>): Boolean {
    val single = addons.singleOrNull() ?: return false
    val manifest = single.manifest ?: return false
    return manifest.isTivio && manifest.behaviorHints.onlyTivio
}

/** Whether any loaded Tivio manifest in [addons] says `only_tivio`. */
internal fun List<ManagedAddon>.tivioRequiresOnlyTivio(): Boolean =
    any { addon -> addon.manifest?.let { it.isTivio && it.behaviorHints.onlyTivio } == true }

/**
 * Applies the "only Tivio" rule locally: once a Tivio manifest reports `only_tivio`, every add-on that
 * is not a loaded Tivio add-on is a leftover (the server already removed it), so it is dropped, and
 * the Tivio add-on is forced enabled (its management UI is hidden, a disabled row could never be
 * turned back on). Returns the list unchanged when the rule is not active.
 */
internal fun List<ManagedAddon>.withOnlyTivioRuleApplied(): List<ManagedAddon> {
    if (!tivioRequiresOnlyTivio()) return this
    return filter { addon -> addon.manifest?.isTivio == true }
        .map { addon -> if (addon.enabled) addon else addon.copy(enabled = true) }
}
