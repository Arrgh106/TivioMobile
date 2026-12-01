// tvOS stand-ins for the Compose unit types that shared layout constants use.
package androidx.compose.ui.unit

import kotlin.jvm.JvmInline

@JvmInline
value class Dp(val value: Float) : Comparable<Dp> {
    operator fun plus(other: Dp) = Dp(value + other.value)
    operator fun minus(other: Dp) = Dp(value - other.value)
    operator fun unaryMinus() = Dp(-value)
    operator fun times(other: Float) = Dp(value * other)
    operator fun times(other: Int) = Dp(value * other)
    operator fun div(other: Float) = Dp(value / other)
    operator fun div(other: Int) = Dp(value / other)
    operator fun div(other: Dp): Float = value / other.value
    override fun compareTo(other: Dp) = value.compareTo(other.value)
    override fun toString() = if (value.isNaN()) "Dp.Unspecified" else "$value.dp"

    companion object {
        val Hairline = Dp(0f)
        val Infinity = Dp(Float.POSITIVE_INFINITY)
        val Unspecified = Dp(Float.NaN)
    }
}

inline val Int.dp: Dp get() = Dp(toFloat())
inline val Float.dp: Dp get() = Dp(this)
inline val Double.dp: Dp get() = Dp(toFloat())

operator fun Float.times(other: Dp) = Dp(this * other.value)
operator fun Int.times(other: Dp) = Dp(this * other.value)

fun min(a: Dp, b: Dp): Dp = if (a <= b) a else b
fun max(a: Dp, b: Dp): Dp = if (a >= b) a else b
fun Dp.coerceIn(minimumValue: Dp, maximumValue: Dp): Dp =
    Dp(value.coerceIn(minimumValue.value, maximumValue.value))
fun Dp.coerceAtLeast(minimumValue: Dp): Dp = Dp(value.coerceAtLeast(minimumValue.value))
fun Dp.coerceAtMost(maximumValue: Dp): Dp = Dp(value.coerceAtMost(maximumValue.value))
val Dp.isSpecified: Boolean get() = !value.isNaN()
fun lerp(start: Dp, stop: Dp, fraction: Float): Dp = Dp(start.value + (stop.value - start.value) * fraction)

data class IntSize(val width: Int, val height: Int) {
    companion object {
        val Zero = IntSize(0, 0)
    }
}
