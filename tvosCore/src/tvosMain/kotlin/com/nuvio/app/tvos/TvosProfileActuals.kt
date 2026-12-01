// The Siri Remote has no haptics.
@file:Suppress("PackageDirectoryMismatch")

package com.nuvio.app.features.profiles

internal actual object ProfileHoverHapticFeedback {
    actual fun prepare() = Unit
    actual fun perform() = Unit
    actual fun release() = Unit
}
