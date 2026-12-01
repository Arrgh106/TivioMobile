package org.jetbrains.compose.resources

import platform.Foundation.NSBundle

private const val TABLE = "NuvioCompose"
private const val MISSING = "\u0000tivio-missing\u0000"

/**
 * Language chosen inside the app (Settings > Language), e.g. "de" or "pt-BR".
 * Null follows the system language, which NSBundle resolves on its own.
 */
var tivioLanguageOverride: String? = null
    set(value) {
        field = value
        overrideBundle = null
    }

private var overrideBundle: NSBundle? = null

private fun bundleForOverride(): NSBundle? {
    val language = tivioLanguageOverride ?: return null
    overrideBundle?.let { return it }
    val path = NSBundle.mainBundle.pathForResource(language, ofType = "lproj")
        ?: NSBundle.mainBundle.pathForResource(language.substringBefore('-'), ofType = "lproj")
        ?: return null
    return NSBundle.bundleWithPath(path).also { overrideBundle = it }
}

internal actual fun lookupLocalizedString(key: String): String? {
    val bundle = bundleForOverride() ?: NSBundle.mainBundle
    val value = bundle.localizedStringForKey(key, value = MISSING, table = TABLE)
    if (value != MISSING) return value
    // Fall back to English when a translation is missing.
    val english = NSBundle.mainBundle.pathForResource("en", ofType = "lproj")
        ?.let { NSBundle.bundleWithPath(it) }
        ?.localizedStringForKey(key, value = MISSING, table = TABLE)
    return english?.takeIf { it != MISSING }
}
