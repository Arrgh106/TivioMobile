package com.nuvio.app.features.addons

/** The manifest id of the Tivio add-on (the user's own backend). */
const val TIVIO_ADDON_MANIFEST_ID = "org.tivio.sources"

val AddonManifest.isTivio: Boolean
    get() = id == TIVIO_ADDON_MANIFEST_ID

/**
 * The order in which `meta` add-ons are asked. For series Tivio comes first whatever the add-on
 * order in the settings: its episode list follows the library. The others keep their order.
 */
fun List<AddonManifest>.inMetaPriorityOrder(type: String): List<AddonManifest> =
    if (type == "series") sortedBy { if (it.isTivio) 0 else 1 } else this
