package com.nuvio.app.features.home

import com.nuvio.app.core.i18n.localizedMediaTypeLabel
import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.catalog.isTivioCollectionCatalogId
import com.nuvio.app.features.catalog.supportsPagination
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.home_catalog_default_title
import org.jetbrains.compose.resources.getString

data class HomeCatalogDefinition(
    val key: String,
    val defaultTitle: String,
    val catalogName: String,
    val addonName: String,
    val manifestUrl: String,
    val type: String,
    val catalogId: String,
    val supportsPagination: Boolean,
    val descriptorSignature: String,
) {
    val cacheKey: String
        get() = "$key|$descriptorSignature"

    fun titleFor(showCatalogType: Boolean): String =
        if (showCatalogType) defaultTitle else catalogName
}

/**
 * Changes whenever Home (and other catalog consumers) must rebuild their catalog definitions.
 *
 * For an add-on with a loaded manifest only stable data counts (identity, manifest, catalogs), so a
 * manifest re-fetch that returns the same manifest – or merely toggles `isRefreshing` – changes
 * nothing. The load state (`isRefreshing`, `errorMessage`) counts only while no manifest is loaded,
 * so "pending", "failed" and "loaded" still differ.
 */
fun buildAddonCatalogRefreshSignature(addons: List<ManagedAddon>): List<String> =
    addons.enabledAddons().map { addon ->
        val signature = CatalogDescriptorSignature()
        signature.addAddon(addon)
        val manifest = addon.manifest
        if (manifest == null) {
            signature.add(addon.isRefreshing)
            signature.add(addon.errorMessage)
        } else {
            signature.addManifest(manifest)
            manifest.catalogs.forEach(signature::addCatalog)
        }
        signature.value()
    }.sorted()

fun buildHomeCatalogDefinitions(addons: List<ManagedAddon>): List<HomeCatalogDefinition> =
    addons.enabledAddons().mapNotNull { addon ->
        val manifest = addon.manifest ?: return@mapNotNull null
        addon to manifest
    }.flatMap { (addon, manifest) ->
        manifest.catalogs
            .filter(AddonCatalog::isHomeRowCatalog)
            .map { catalog ->
                HomeCatalogDefinition(
                    key = "${manifest.id}:${catalog.type}:${catalog.id}",
                    defaultTitle = runBlocking {
                        getString(
                            Res.string.home_catalog_default_title,
                            catalog.name,
                            localizedMediaTypeLabel(catalog.type),
                        )
                    },
                    catalogName = catalog.name,
                    addonName = addon.displayTitle,
                    manifestUrl = addon.manifestUrl,
                    type = catalog.type,
                    catalogId = catalog.id,
                    supportsPagination = catalog.supportsPagination(),
                    descriptorSignature = buildHomeCatalogDescriptorSignature(addon, manifest, catalog),
                )
            }
    }.distinctBy(HomeCatalogDefinition::key)

/**
 * Whether [this] catalog may be a Home row: it needs no required extra, and it is not a Tivio
 * collection catalog (`tivio-coll-…`, `tivio-collrow-…`), which is shown only through its
 * collection (contract), never as its own row.
 */
internal fun AddonCatalog.isHomeRowCatalog(): Boolean =
    extra.none { it.isRequired } && !isTivioCollectionCatalogId(id)

/**
 * The per-row part of [HomeCatalogDefinition.cacheKey]. It holds only what decides the row's content
 * (where it is fetched from and the catalog's definition), never transient state such as
 * `isRefreshing`/`errorMessage` or manifest-wide fields like `version`: a manifest refresh then
 * reloads only rows whose catalog actually changed.
 */
internal fun buildHomeCatalogDescriptorSignature(
    addon: ManagedAddon,
    manifest: AddonManifest,
    catalog: AddonCatalog,
): String {
    val signature = CatalogDescriptorSignature()
    signature.addAddon(addon)
    signature.add(manifest.id)
    signature.add(manifest.name)
    signature.add(manifest.transportUrl)
    signature.addCatalog(catalog)
    return signature.value()
}

private class CatalogDescriptorSignature {
    private var hash = -3750763034362895579L

    fun add(value: String?) {
        val text = value.orEmpty()
        mix(text.length)
        text.forEach { character -> mix(character.code) }
    }

    fun add(value: Boolean) {
        mix(if (value) 1 else 0)
    }

    fun add(value: Int?) {
        mix(value ?: Int.MIN_VALUE)
    }

    /** Stable add-on identity only; transient load state is added by callers that need it. */
    fun addAddon(addon: ManagedAddon) {
        add(addon.userSetName)
        add(addon.enabled)
        add(addon.manifestUrl)
    }

    fun addManifest(manifest: AddonManifest) {
        add(manifest.id)
        add(manifest.name)
        add(manifest.version)
        add(manifest.description)
        add(manifest.logoUrl)
        add(manifest.transportUrl)
        manifest.types.forEach(::add)
        manifest.idPrefixes.forEach(::add)
        manifest.resources.forEach { resource ->
            add(resource.name)
            resource.types.forEach(::add)
            resource.idPrefixes.forEach(::add)
        }
        add(manifest.behaviorHints.configurable)
        add(manifest.behaviorHints.configurationRequired)
        add(manifest.behaviorHints.adult)
        add(manifest.behaviorHints.p2p)
        add(manifest.behaviorHints.onlyTivio)
    }

    fun addCatalog(catalog: AddonCatalog) {
        add(catalog.type)
        add(catalog.id)
        add(catalog.name)
        add(catalog.supportsPagination())
        catalog.extra.forEach { extra ->
            add(extra.name)
            add(extra.isRequired)
            extra.options.forEach(::add)
            add(extra.optionsLimit)
        }
    }

    fun value(): String = hash.toULong().toString(16)

    private fun mix(value: Int) {
        hash = (hash xor value.toLong()) * 1099511628211L
    }
}

internal fun String.displayLabel(): String = localizedMediaTypeLabel(this)
