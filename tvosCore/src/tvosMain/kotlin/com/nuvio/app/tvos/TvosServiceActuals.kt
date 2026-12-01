// tvOS actuals for app services whose iOS versions rely on iPhone-only features.
@file:Suppress("PackageDirectoryMismatch")

package com.nuvio.app.features.settings

import platform.Foundation.NSUserDefaults

private const val SELECTED_ICON_KEY = "tivio.selectedAppIconKey"

/** Apple TV apps cannot switch their home-screen icon; only the choice is remembered. */
internal actual object AppIconPlatform {
    actual val requiresCloseConfirmation: Boolean = false
    actual fun loadSelectedIconKey(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(SELECTED_ICON_KEY)
    actual fun saveSelectedIconKey(key: String) =
        NSUserDefaults.standardUserDefaults.setObject(key, forKey = SELECTED_ICON_KEY)
    actual fun currentIconName(): String? = null
    actual suspend fun activateIcon(name: String?): Boolean = false
}
