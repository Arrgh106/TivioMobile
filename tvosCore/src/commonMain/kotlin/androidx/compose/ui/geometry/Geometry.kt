// tvOS stand-ins for the Compose geometry types used by shared navigation/motion state.
package androidx.compose.ui.geometry

data class Offset(val x: Float, val y: Float) {
    operator fun plus(other: Offset) = Offset(x + other.x, y + other.y)
    operator fun minus(other: Offset) = Offset(x - other.x, y - other.y)
    operator fun times(operand: Float) = Offset(x * operand, y * operand)
    operator fun div(operand: Float) = Offset(x / operand, y / operand)

    companion object {
        val Zero = Offset(0f, 0f)
        val Unspecified = Offset(Float.NaN, Float.NaN)
    }
}

data class Size(val width: Float, val height: Float) {
    val minDimension: Float get() = minOf(width, height)
    val maxDimension: Float get() = maxOf(width, height)
    fun isEmpty() = width <= 0f || height <= 0f

    companion object {
        val Zero = Size(0f, 0f)
        val Unspecified = Size(Float.NaN, Float.NaN)
    }
}

data class Rect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    constructor(offset: Offset, size: Size) : this(offset.x, offset.y, offset.x + size.width, offset.y + size.height)

    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val size: Size get() = Size(width, height)
    val topLeft: Offset get() = Offset(left, top)
    val center: Offset get() = Offset(left + width / 2f, top + height / 2f)
    val isEmpty: Boolean get() = left >= right || top >= bottom

    fun translate(offset: Offset) = Rect(left + offset.x, top + offset.y, right + offset.x, bottom + offset.y)

    companion object {
        val Zero = Rect(0f, 0f, 0f, 0f)
    }
}

private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

fun lerp(start: Offset, stop: Offset, fraction: Float) =
    Offset(mix(start.x, stop.x, fraction), mix(start.y, stop.y, fraction))

fun lerp(start: Size, stop: Size, fraction: Float) =
    Size(mix(start.width, stop.width, fraction), mix(start.height, stop.height, fraction))

fun lerp(start: Rect, stop: Rect, fraction: Float) = Rect(
    mix(start.left, stop.left, fraction),
    mix(start.top, stop.top, fraction),
    mix(start.right, stop.right, fraction),
    mix(start.bottom, stop.bottom, fraction),
)
