// tvOS stand-in for Compose's Modifier. Shared code only passes it through to platform
// surfaces (e.g. the player view), which the SwiftUI app replaces with native views.
package androidx.compose.ui

interface Modifier {
    infix fun then(other: Modifier): Modifier = if (other === Modifier) this else other

    companion object : Modifier {
        override infix fun then(other: Modifier): Modifier = other
        override fun toString() = "Modifier"
    }
}
