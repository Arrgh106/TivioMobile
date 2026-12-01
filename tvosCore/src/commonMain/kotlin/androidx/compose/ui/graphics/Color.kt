// tvOS stand-in for Compose's Color (sRGB only), so shared models that store colors compile.
// Bit layout matches Compose: ARGB in the upper 32 bits, color space id 0 (sRGB).
package androidx.compose.ui.graphics

import kotlin.jvm.JvmInline
import kotlin.math.pow

@JvmInline
value class Color(val value: ULong) {
    val alpha: Float get() = ((value shr 56) and 0xffUL).toFloat() / 255f
    val red: Float get() = ((value shr 48) and 0xffUL).toFloat() / 255f
    val green: Float get() = ((value shr 40) and 0xffUL).toFloat() / 255f
    val blue: Float get() = ((value shr 32) and 0xffUL).toFloat() / 255f

    operator fun component1(): Float = red
    operator fun component2(): Float = green
    operator fun component3(): Float = blue
    operator fun component4(): Float = alpha

    fun copy(
        alpha: Float = this.alpha,
        red: Float = this.red,
        green: Float = this.green,
        blue: Float = this.blue,
    ): Color = Color(red, green, blue, alpha)

    override fun toString(): String =
        if (this == Unspecified) "Color.Unspecified" else "Color($red, $green, $blue, $alpha, sRGB)"

    companion object {
        val Black = Color(0xFF000000)
        val DarkGray = Color(0xFF444444)
        val Gray = Color(0xFF888888)
        val LightGray = Color(0xFFCCCCCC)
        val White = Color(0xFFFFFFFF)
        val Red = Color(0xFFFF0000)
        val Green = Color(0xFF00FF00)
        val Blue = Color(0xFF0000FF)
        val Yellow = Color(0xFFFFFF00)
        val Cyan = Color(0xFF00FFFF)
        val Magenta = Color(0xFFFF00FF)
        val Transparent = Color(0x00000000)
        val Unspecified = Color(0x10UL)

        /** hue 0..360, saturation/value 0..1, like Compose's Color.hsv for sRGB. */
        fun hsv(hue: Float, saturation: Float, value: Float, alpha: Float = 1f): Color {
            fun f(n: Int): Float {
                val k = (n + hue / 60f) % 6f
                return value - value * saturation * maxOf(0f, minOf(k, 4f - k, 1f))
            }
            return Color(f(5), f(3), f(1), alpha)
        }
    }
}

fun Color(color: Long): Color = Color((color.toULong() and 0xffffffffUL) shl 32)

fun Color(color: Int): Color = Color(color.toLong() and 0xffffffffL)

fun Color(red: Int, green: Int, blue: Int, alpha: Int = 0xFF): Color =
    Color(
        ((alpha and 0xff).toLong() shl 24) or ((red and 0xff).toLong() shl 16) or
            ((green and 0xff).toLong() shl 8) or (blue and 0xff).toLong()
    )

fun Color(red: Float, green: Float, blue: Float, alpha: Float = 1f): Color {
    fun channel(v: Float) = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
    return Color(channel(red), channel(green), channel(blue), channel(alpha))
}

fun Color.toArgb(): Int = (value shr 32).toLong().toInt()

val Color.isSpecified: Boolean get() = this != Color.Unspecified
val Color.isUnspecified: Boolean get() = this == Color.Unspecified

inline fun Color.takeOrElse(block: () -> Color): Color = if (isSpecified) this else block()

fun lerp(start: Color, stop: Color, fraction: Float): Color {
    fun mix(a: Float, b: Float) = a + (b - a) * fraction
    return Color(mix(start.red, stop.red), mix(start.green, stop.green), mix(start.blue, stop.blue), mix(start.alpha, stop.alpha))
}

/** Relative luminance as defined by WCAG (same formula Compose uses for sRGB). */
fun Color.luminance(): Float {
    fun linear(c: Float): Double = if (c <= 0.04045f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    return (0.2126 * linear(red) + 0.7152 * linear(green) + 0.0722 * linear(blue)).toFloat().coerceIn(0f, 1f)
}

fun Color.compositeOver(background: Color): Color {
    val fg = alpha
    val bg = background.alpha
    val a = fg + bg * (1f - fg)
    if (a == 0f) return Color.Transparent
    fun c(f: Float, b: Float) = (f * fg + b * bg * (1f - fg)) / a
    return Color(c(red, background.red), c(green, background.green), c(blue, background.blue), a)
}
