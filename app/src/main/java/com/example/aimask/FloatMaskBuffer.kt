package com.example.aimask

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * High-precision 32-bit floating-point single-channel alpha matte (`0f..1f`) produced by
 * on-device AI segmentation or mask refinement.
 *
 * Resolution-independent normalized sampling ([sampleBilinear]) allows the exact same matte
 * to drive interactive previews and full-resolution 12 MP–50 MP+ / 16-bit RAW exports seamlessly.
 */
class FloatMaskBuffer(
    val width: Int,
    val height: Int,
    val alpha: FloatArray
) {
    init {
        require(width > 0 && height > 0) { "Mask dimensions must be positive: ${width}x$height" }
        require(alpha.size == width * height) { "Alpha array size ${alpha.size} != ${width * height}" }
    }

    val pixelCount: Int get() = width * height

    fun copy(): FloatMaskBuffer = FloatMaskBuffer(width, height, alpha.copyOf())

    fun inverted(): FloatMaskBuffer {
        val out = FloatArray(alpha.size)
        for (i in alpha.indices) {
            out[i] = (1f - alpha[i]).coerceIn(0f, 1f)
        }
        return FloatMaskBuffer(width, height, out)
    }

    /** Bilinear lookup in normalized `[0..1]` image coordinates for smooth upscaling during export. */
    fun sampleBilinear(nx: Float, ny: Float): Float {
        val fx = nx.coerceIn(0f, 1f) * (width - 1)
        val fy = ny.coerceIn(0f, 1f) * (height - 1)
        val x0 = fx.toInt().coerceIn(0, width - 1)
        val y0 = fy.toInt().coerceIn(0, height - 1)
        val x1 = min(x0 + 1, width - 1)
        val y1 = min(y0 + 1, height - 1)
        val dx = fx - x0
        val dy = fy - y0

        val row0 = y0 * width
        val row1 = y1 * width
        val v00 = alpha[row0 + x0]
        val v10 = alpha[row0 + x1]
        val v01 = alpha[row1 + x0]
        val v11 = alpha[row1 + x1]

        val top = v00 + (v10 - v00) * dx
        val bot = v01 + (v11 - v01) * dx
        return (top + (bot - top) * dy).coerceIn(0f, 1f)
    }

    /** Fraction of pixels with confidence >= [threshold]. */
    fun coverageFraction(threshold: Float = 0.5f): Float {
        var count = 0
        for (v in alpha) {
            if (v >= threshold) count++
        }
        return count.toFloat() / pixelCount.coerceAtLeast(1)
    }

    fun coveragePercent(threshold: Float = 0.5f): Int =
        (coverageFraction(threshold) * 100f).roundToInt().coerceIn(0, 100)

    fun resizeBilinear(targetWidth: Int, targetHeight: Int): FloatMaskBuffer {
        if (targetWidth == width && targetHeight == height) return copy()
        val dst = FloatArray(targetWidth * targetHeight)
        val invW = 1f / max(1, targetWidth - 1)
        val invH = 1f / max(1, targetHeight - 1)
        for (y in 0 until targetHeight) {
            val ny = y * invH
            val row = y * targetWidth
            for (x in 0 until targetWidth) {
                dst[row + x] = sampleBilinear(x * invW, ny)
            }
        }
        return FloatMaskBuffer(targetWidth, targetHeight, dst)
    }

    /**
     * Lossless compact PNG encoding (grayscale stored in RGB+A channels for universal Android
     * BitmapFactory decoding across API 24–36).
     */
    fun toLosslessPngBytes(): ByteArray {
        val pixels = IntArray(pixelCount)
        for (i in 0 until pixelCount) {
            val v = (alpha[i].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
            pixels[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val bmp = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        return try {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        } finally {
            bmp.recycle()
        }
    }

    fun writeToPngFile(file: File) {
        file.parentFile?.mkdirs()
        val bytes = toLosslessPngBytes()
        FileOutputStream(file).use { it.write(bytes) }
    }

    companion object {
        fun allocate(width: Int, height: Int, initialValue: Float = 0f): FloatMaskBuffer =
            FloatMaskBuffer(width, height, FloatArray(width * height) { initialValue })

        fun fromPngFile(file: File): FloatMaskBuffer? {
            if (!file.exists() || file.length() <= 0L) return null
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inScaled = false
            }
            val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
            return try {
                fromGrayscaleBitmap(bmp)
            } finally {
                bmp.recycle()
            }
        }

        fun fromGrayscaleBitmap(bitmap: Bitmap): FloatMaskBuffer {
            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val alpha = FloatArray(w * h)
            for (i in pixels.indices) {
                alpha[i] = ((pixels[i] shr 16) and 0xFF) / 255f
            }
            return FloatMaskBuffer(w, h, alpha)
        }
    }
}
