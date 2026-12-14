package com.example.raw

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * High-bit-depth 32-bit floating-point planar RGB image buffer for PH Studio 1.3.
 *
 * Preserves scene-linear headroom (> 1.0f) and full 12/14/16-bit tonal precision throughout
 * RAW development, color space conversions, global adjustments, curves, HSL, color grading,
 * LUTs, masks, effects, and detail processing — avoiding premature 8-bit quantization until
 * final display rendering or 8-bit/16-bit file encoding.
 */
class FloatRgbBuffer(
    val width: Int,
    val height: Int,
    val r: FloatArray,
    val g: FloatArray,
    val b: FloatArray,
    val sourceBitDepth: Int = 16,
    val isSceneLinear: Boolean = false,
    val workingColorSpace: RawWorkingColorSpace = RawWorkingColorSpace.LINEAR_SRGB
) {
    init {
        val expected = Math.multiplyExact(width, height)
        require(width > 0 && height > 0) { "Dimensões inválidas para FloatRgbBuffer: ${width}x${height}" }
        require(r.size >= expected && g.size >= expected && b.size >= expected) {
            "Tamanho de buffer insuficiente para ${width}x${height}."
        }
    }

    val pixelCount: Int get() = width * height
    val memoryBytes: Long get() = pixelCount.toLong() * 12L

    fun copy(): FloatRgbBuffer = FloatRgbBuffer(
        width = width,
        height = height,
        r = r.copyOf(),
        g = g.copyOf(),
        b = b.copyOf(),
        sourceBitDepth = sourceBitDepth,
        isSceneLinear = isSceneLinear,
        workingColorSpace = workingColorSpace
    )

    /**
     * Converts display-referred [0f..1f] float RGB into an 8-bit ARGB_8888 Bitmap for screen display
     * or 8-bit export. Call ONLY at the end of the pipeline.
     */
    fun toDisplayBitmap8Bit(): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val row = IntArray(width)
        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until width) {
                val idx = rowOff + x
                val ri = (r[idx].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
                val gi = (g[idx].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
                val bi = (b[idx].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
                row[x] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
            }
            bmp.setPixels(row, 0, width, 0, y, width, 1)
        }
        return bmp
    }

    /**
     * Bilinearly resizes the float buffer to fit within [maxLongEdge] while preserving full
     * floating-point precision (never converts through 8-bit).
     */
    fun downsampleToMaxEdge(maxLongEdge: Int): FloatRgbBuffer {
        val longEdge = max(width, height)
        if (maxLongEdge <= 0 || longEdge <= maxLongEdge) return copy()
        val scale = maxLongEdge.toFloat() / longEdge.toFloat()
        val dstW = (width * scale).roundToInt().coerceAtLeast(1)
        val dstH = (height * scale).roundToInt().coerceAtLeast(1)
        return resizeBilinear(dstW, dstH)
    }

    fun resizeBilinear(dstW: Int, dstH: Int): FloatRgbBuffer {
        require(dstW > 0 && dstH > 0)
        val count = Math.multiplyExact(dstW, dstH)
        val outR = FloatArray(count)
        val outG = FloatArray(count)
        val outB = FloatArray(count)

        val scaleX = width.toFloat() / dstW.toFloat()
        val scaleY = height.toFloat() / dstH.toFloat()

        for (y in 0 until dstH) {
            val srcY = ((y + 0.5f) * scaleY - 0.5f).coerceIn(0f, (height - 1).toFloat())
            val y0 = srcY.toInt().coerceIn(0, height - 1)
            val y1 = (y0 + 1).coerceAtMost(height - 1)
            val fy = srcY - y0
            val fyInv = 1f - fy
            val row0 = y0 * width
            val row1 = y1 * width
            val dstRow = y * dstW

            for (x in 0 until dstW) {
                val srcX = ((x + 0.5f) * scaleX - 0.5f).coerceIn(0f, (width - 1).toFloat())
                val x0 = srcX.toInt().coerceIn(0, width - 1)
                val x1 = (x0 + 1).coerceAtMost(width - 1)
                val fx = srcX - x0
                val fxInv = 1f - fx

                val w00 = fxInv * fyInv
                val w10 = fx * fyInv
                val w01 = fxInv * fy
                val w11 = fx * fy

                val i00 = row0 + x0
                val i10 = row0 + x1
                val i01 = row1 + x0
                val i11 = row1 + x1

                val dstIdx = dstRow + x
                outR[dstIdx] = r[i00] * w00 + r[i10] * w10 + r[i01] * w01 + r[i11] * w11
                outG[dstIdx] = g[i00] * w00 + g[i10] * w10 + g[i01] * w01 + g[i11] * w11
                outB[dstIdx] = b[i00] * w00 + b[i10] * w10 + b[i01] * w01 + b[i11] * w11
            }
        }
        return FloatRgbBuffer(
            width = dstW,
            height = dstH,
            r = outR,
            g = outG,
            b = outB,
            sourceBitDepth = sourceBitDepth,
            isSceneLinear = isSceneLinear,
            workingColorSpace = workingColorSpace
        )
    }

    fun cropRegion(left: Int, top: Int, cropW: Int, cropH: Int): FloatRgbBuffer {
        val x0 = left.coerceIn(0, width - 1)
        val y0 = top.coerceIn(0, height - 1)
        val w = cropW.coerceIn(1, width - x0)
        val h = cropH.coerceIn(1, height - y0)
        if (x0 == 0 && y0 == 0 && w == width && h == height) return copy()

        val count = Math.multiplyExact(w, h)
        val outR = FloatArray(count)
        val outG = FloatArray(count)
        val outB = FloatArray(count)
        for (row in 0 until h) {
            val srcOff = (y0 + row) * width + x0
            val dstOff = row * w
            System.arraycopy(r, srcOff, outR, dstOff, w)
            System.arraycopy(g, srcOff, outG, dstOff, w)
            System.arraycopy(b, srcOff, outB, dstOff, w)
        }
        return FloatRgbBuffer(
            width = w,
            height = h,
            r = outR,
            g = outG,
            b = outB,
            sourceBitDepth = sourceBitDepth,
            isSceneLinear = isSceneLinear,
            workingColorSpace = workingColorSpace
        )
    }

    fun applyOrientation(orientation: Int): FloatRgbBuffer {
        if (orientation == 1 || orientation !in 2..8) return this
        val swapDims = orientation in setOf(5, 6, 7, 8)
        val dstW = if (swapDims) height else width
        val dstH = if (swapDims) width else height
        val count = Math.multiplyExact(dstW, dstH)
        val outR = FloatArray(count)
        val outG = FloatArray(count)
        val outB = FloatArray(count)

        for (y in 0 until height) {
            for (x in 0 until width) {
                val (dx, dy) = when (orientation) {
                    2 -> (width - 1 - x) to y                    // Flip horizontal
                    3 -> (width - 1 - x) to (height - 1 - y)     // Rotate 180
                    4 -> x to (height - 1 - y)                   // Flip vertical
                    5 -> y to x                                  // Transpose
                    6 -> (height - 1 - y) to x                   // Rotate 90 CW
                    7 -> (height - 1 - y) to (width - 1 - x)     // Transverse
                    8 -> y to (width - 1 - x)                    // Rotate 270 CW
                    else -> x to y
                }
                val srcIdx = y * width + x
                val dstIdx = dy * dstW + dx
                outR[dstIdx] = r[srcIdx]
                outG[dstIdx] = g[srcIdx]
                outB[dstIdx] = b[srcIdx]
            }
        }
        return FloatRgbBuffer(
            width = dstW,
            height = dstH,
            r = outR,
            g = outG,
            b = outB,
            sourceBitDepth = sourceBitDepth,
            isSceneLinear = isSceneLinear,
            workingColorSpace = workingColorSpace
        )
    }

    companion object {
        fun allocate(
            width: Int,
            height: Int,
            sourceBitDepth: Int = 16,
            isSceneLinear: Boolean = false,
            workingColorSpace: RawWorkingColorSpace = RawWorkingColorSpace.LINEAR_SRGB
        ): FloatRgbBuffer {
            val count = Math.multiplyExact(width, height)
            return FloatRgbBuffer(
                width = width,
                height = height,
                r = FloatArray(count),
                g = FloatArray(count),
                b = FloatArray(count),
                sourceBitDepth = sourceBitDepth,
                isSceneLinear = isSceneLinear,
                workingColorSpace = workingColorSpace
            )
        }

        fun fromBitmap(bitmap: Bitmap): FloatRgbBuffer {
            val w = bitmap.width
            val h = bitmap.height
            val count = Math.multiplyExact(w, h)
            val pixels = IntArray(count)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val r = FloatArray(count)
            val g = FloatArray(count)
            val b = FloatArray(count)
            val inv255 = 1f / 255f
            for (i in 0 until count) {
                val p = pixels[i]
                r[i] = ((p ushr 16) and 0xFF) * inv255
                g[i] = ((p ushr 8) and 0xFF) * inv255
                b[i] = (p and 0xFF) * inv255
            }
            return FloatRgbBuffer(
                width = w,
                height = h,
                r = r,
                g = g,
                b = b,
                sourceBitDepth = 8,
                isSceneLinear = false,
                workingColorSpace = RawWorkingColorSpace.LINEAR_SRGB
            )
        }
    }
}
