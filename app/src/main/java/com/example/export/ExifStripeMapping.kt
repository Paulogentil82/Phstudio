package com.example.export

/** Exact integer coordinate transform: output is the physically oriented image. */
internal class ExifStripeMapping(val rawWidth: Int, val rawHeight: Int, val orientation: Int) {
    init { require(rawWidth > 0 && rawHeight > 0 && orientation in 1..8) }
    val width = if (orientation >= 5) rawHeight else rawWidth
    val height = if (orientation >= 5) rawWidth else rawHeight
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
    }
    fun sourceX(x: Int, y: Int): Int = when (orientation) {
        1, 4 -> x
        2, 3 -> rawWidth - 1 - x
        5, 6 -> y
        else -> rawWidth - 1 - y
    }
    fun sourceY(x: Int, y: Int): Int = when (orientation) {
        1, 2 -> y
        3, 4 -> rawHeight - 1 - y
        5, 8 -> x
        else -> rawHeight - 1 - x
    }
    fun boundsForRows(top: Int, bottom: Int): Bounds {
        require(top in 0 until height && bottom in (top + 1)..height)
        val x0 = sourceX(0, top); val x1 = sourceX(width - 1, bottom - 1)
        val y0 = sourceY(0, top); val y1 = sourceY(width - 1, bottom - 1)
        return Bounds(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1) + 1, maxOf(y0, y1) + 1)
    }
    companion object {
        fun normalize(value: Int): Int = if (value == 0) 1 else value.also { require(it in 1..8) }
    }
}
