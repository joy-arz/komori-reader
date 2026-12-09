package app.komori.ui

import kotlin.math.roundToInt

/** Page-local source coordinates. Persisted offsets are fractions of the entire page. */
internal data class WebtoonPageGeometry(val width: Int, val height: Int, val animated: Boolean) {
    private companion object { const val STRIP_HEIGHT = 1024 }

    private val itemHeight = if (animated) height else STRIP_HEIGHT
    val strips = (height - 1) / itemHeight + 1
    fun top(strip: Int) = strip * itemHeight
    fun bottom(strip: Int) = top(strip) + minOf(itemHeight, height - top(strip))
    fun height(strip: Int) = bottom(strip) - top(strip)
    fun displayedHeight(strip: Int, displayWidth: Float) =
        (height(strip) * displayWidth / width).roundToInt().coerceAtLeast(1)

    fun fraction(strip: Int, offset: Int, displayWidth: Float) =
        ((top(strip) + offset.toFloat() * width / displayWidth.coerceAtLeast(1f)) / height).coerceIn(0f, 1f)

    data class Offset(val strip: Int, val pixels: Int)

    fun restore(fraction: Float, displayWidth: Float): Offset =
        locate((fraction * height).toInt().coerceIn(0, height - 1).toFloat(), displayWidth)

    /** Retain source Y on repair, clamping to the replacement if it is shorter. */
    fun replace(old: WebtoonPageGeometry, strip: Int, pixels: Int, displayWidth: Float) =
        locate(
            old.top(strip) + pixels.toFloat() * old.width / displayWidth.coerceAtLeast(1f),
            displayWidth,
        )

    private fun locate(sourceY: Float, displayWidth: Float): Offset {
        val y = sourceY.coerceIn(0f, (height - 1).toFloat())
        val strip = (y.toInt() / itemHeight).coerceIn(0, strips - 1)
        return Offset(strip, ((y - top(strip)) * displayWidth / width).toInt()
            .coerceIn(0, displayedHeight(strip, displayWidth) - 1))
    }
}
