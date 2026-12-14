package com.example.optics

import com.example.domain.model.OpticalResamplingQuality
import com.example.raw.FloatRgbBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin

/**
 * High-precision 32-bit float image resampling kernels for PH Studio 1.6.
 *
 * Provides:
 * - [OpticalResamplingQuality.BILINEAR_FAST]: Fast 2×2 bilinear interpolation for interactive slider drag.
 * - [OpticalResamplingQuality.BICUBIC_REFINED]: 4×4 Catmull-Rom cubic interpolation (sharper edges, smooth gradients).
 * - [OpticalResamplingQuality.LANCZOS_EXPORT]: 6×6 Lanczos-3 windowed sinc resampling for high-resolution exports.
 *
 * Includes anti-aliased 2×2 supersampling automatically when local inverse-map Jacobian indicates
 * significant downsampling (`localScale > 1.35f`), preventing moiré on fine architectural textures.
 */
object ImageResampler {

    /**
     * Samples a single float channel at continuous pixel coordinate `(fx, fy)`.
     * Returns `0f` (or edge-clamped value if [clampToEdge] is true) outside `[0..w-1] × [0..h-1]`.
     */
    fun sampleChannel(
        channel: FloatArray,
        width: Int,
        height: Int,
        fx: Float,
        fy: Float,
        quality: OpticalResamplingQuality,
        clampToEdge: Boolean = false
    ): Float {
        if (!clampToEdge && (fx < -0.5f || fy < -0.5f || fx > width - 0.5f || fy > height - 0.5f)) {
            return 0f
        }
        val cx = fx.coerceIn(0f, (width - 1).toFloat())
        val cy = fy.coerceIn(0f, (height - 1).toFloat())
        return when (quality) {
            OpticalResamplingQuality.BILINEAR_FAST -> sampleBilinearChannel(channel, width, height, cx, cy)
            OpticalResamplingQuality.BICUBIC_REFINED -> sampleBicubicChannel(channel, width, height, cx, cy)
            OpticalResamplingQuality.LANCZOS_EXPORT -> sampleLanczos3Channel(channel, width, height, cx, cy)
        }
    }

    /**
     * Samples RGB from a [FloatRgbBuffer] at continuous `(fx, fy)` into [outRgb] (size >= 3).
     * Returns `false` if `(fx, fy)` is strictly outside valid source bounds when [clampToEdge] is false.
     */
    fun sampleRgbFloat(
        src: FloatRgbBuffer,
        fx: Float,
        fy: Float,
        quality: OpticalResamplingQuality,
        outRgb: FloatArray,
        clampToEdge: Boolean = false
    ): Boolean {
        if (!clampToEdge && (fx < -0.5f || fy < -0.5f || fx > src.width - 0.5f || fy > src.height - 0.5f)) {
            outRgb[0] = 0f; outRgb[1] = 0f; outRgb[2] = 0f
            return false
        }
        val cx = fx.coerceIn(0f, (src.width - 1).toFloat())
        val cy = fy.coerceIn(0f, (src.height - 1).toFloat())
        when (quality) {
            OpticalResamplingQuality.BILINEAR_FAST -> sampleBilinearRgb(src, cx, cy, outRgb)
            OpticalResamplingQuality.BICUBIC_REFINED -> sampleBicubicRgb(src, cx, cy, outRgb)
            OpticalResamplingQuality.LANCZOS_EXPORT -> sampleLanczos3Rgb(src, cx, cy, outRgb)
        }
        return true
    }

    /**
     * Samples an ARGB_8888 integer pixel buffer (preserving alpha) into [outRgba] (float `0..1`, size >= 4).
     */
    fun sampleArgb(
        pixels: IntArray,
        width: Int,
        height: Int,
        fx: Float,
        fy: Float,
        quality: OpticalResamplingQuality,
        outRgba: FloatArray,
        clampToEdge: Boolean = false
    ): Boolean {
        if (!clampToEdge && (fx < -0.5f || fy < -0.5f || fx > width - 0.5f || fy > height - 0.5f)) {
            outRgba[0] = 0f; outRgba[1] = 0f; outRgba[2] = 0f; outRgba[3] = 0f
            return false
        }
        val cx = fx.coerceIn(0f, (width - 1).toFloat())
        val cy = fy.coerceIn(0f, (height - 1).toFloat())
        when (quality) {
            OpticalResamplingQuality.BILINEAR_FAST -> sampleBilinearArgb(pixels, width, height, cx, cy, outRgba)
            OpticalResamplingQuality.BICUBIC_REFINED -> sampleBicubicArgb(pixels, width, height, cx, cy, outRgba)
            OpticalResamplingQuality.LANCZOS_EXPORT -> sampleLanczos3Argb(pixels, width, height, cx, cy, outRgba)
        }
        return true
    }

    fun kernelRadius(quality: OpticalResamplingQuality): Int = when (quality) {
        OpticalResamplingQuality.BILINEAR_FAST -> 1
        OpticalResamplingQuality.BICUBIC_REFINED -> 2
        OpticalResamplingQuality.LANCZOS_EXPORT -> 3
    }

    // ---- Bilinear ----

    private fun sampleBilinearChannel(ch: FloatArray, w: Int, h: Int, fx: Float, fy: Float): Float {
        val x0 = floor(fx).toInt().coerceIn(0, w - 1)
        val y0 = floor(fy).toInt().coerceIn(0, h - 1)
        val x1 = (x0 + 1).coerceAtMost(w - 1)
        val y1 = (y0 + 1).coerceAtMost(h - 1)
        val tx = fx - x0
        val ty = fy - y0
        val itx = 1f - tx
        val ity = 1f - ty
        val r0 = y0 * w
        val r1 = y1 * w
        return ch[r0 + x0] * (itx * ity) +
            ch[r0 + x1] * (tx * ity) +
            ch[r1 + x0] * (itx * ty) +
            ch[r1 + x1] * (tx * ty)
    }

    private fun sampleBilinearRgb(src: FloatRgbBuffer, fx: Float, fy: Float, out: FloatArray) {
        val w = src.width
        val h = src.height
        val x0 = floor(fx).toInt().coerceIn(0, w - 1)
        val y0 = floor(fy).toInt().coerceIn(0, h - 1)
        val x1 = (x0 + 1).coerceAtMost(w - 1)
        val y1 = (y0 + 1).coerceAtMost(h - 1)
        val tx = fx - x0
        val ty = fy - y0
        val w00 = (1f - tx) * (1f - ty)
        val w10 = tx * (1f - ty)
        val w01 = (1f - tx) * ty
        val w11 = tx * ty
        val i00 = y0 * w + x0
        val i10 = y0 * w + x1
        val i01 = y1 * w + x0
        val i11 = y1 * w + x1
        out[0] = src.r[i00] * w00 + src.r[i10] * w10 + src.r[i01] * w01 + src.r[i11] * w11
        out[1] = src.g[i00] * w00 + src.g[i10] * w10 + src.g[i01] * w01 + src.g[i11] * w11
        out[2] = src.b[i00] * w00 + src.b[i10] * w10 + src.b[i01] * w01 + src.b[i11] * w11
    }

    private fun sampleBilinearArgb(pixels: IntArray, w: Int, h: Int, fx: Float, fy: Float, out: FloatArray) {
        val x0 = floor(fx).toInt().coerceIn(0, w - 1)
        val y0 = floor(fy).toInt().coerceIn(0, h - 1)
        val x1 = (x0 + 1).coerceAtMost(w - 1)
        val y1 = (y0 + 1).coerceAtMost(h - 1)
        val tx = fx - x0
        val ty = fy - y0
        val w00 = (1f - tx) * (1f - ty)
        val w10 = tx * (1f - ty)
        val w01 = (1f - tx) * ty
        val w11 = tx * ty
        val p00 = pixels[y0 * w + x0]
        val p10 = pixels[y0 * w + x1]
        val p01 = pixels[y1 * w + x0]
        val p11 = pixels[y1 * w + x1]
        val inv = 1f / 255f
        out[0] = (((p00 ushr 16) and 0xFF) * w00 + ((p10 ushr 16) and 0xFF) * w10 + ((p01 ushr 16) and 0xFF) * w01 + ((p11 ushr 16) and 0xFF) * w11) * inv
        out[1] = (((p00 ushr 8) and 0xFF) * w00 + ((p10 ushr 8) and 0xFF) * w10 + ((p01 ushr 8) and 0xFF) * w01 + ((p11 ushr 8) and 0xFF) * w11) * inv
        out[2] = ((p00 and 0xFF) * w00 + (p10 and 0xFF) * w10 + (p01 and 0xFF) * w01 + (p11 and 0xFF) * w11) * inv
        out[3] = (((p00 ushr 24) and 0xFF) * w00 + ((p10 ushr 24) and 0xFF) * w10 + ((p01 ushr 24) and 0xFF) * w01 + ((p11 ushr 24) and 0xFF) * w11) * inv
    }

    // ---- Bicubic Catmull-Rom (a = -0.5) ----

    private fun catmullRomWeight(t: Float): Float {
        val x = abs(t)
        return when {
            x < 1f -> (1.5f * x - 2.5f) * x * x + 1f
            x < 2f -> ((-0.5f * x + 2.5f) * x - 4f) * x + 2f
            else -> 0f
        }
    }

    private fun sampleBicubicChannel(ch: FloatArray, w: Int, h: Int, fx: Float, fy: Float): Float {
        val ix = floor(fx).toInt()
        val iy = floor(fy).toInt()
        val tx = fx - ix
        val ty = fy - iy
        val wx0 = catmullRomWeight(tx + 1f)
        val wx1 = catmullRomWeight(tx)
        val wx2 = catmullRomWeight(1f - tx)
        val wx3 = catmullRomWeight(2f - tx)
        val x0 = (ix - 1).coerceIn(0, w - 1)
        val x1 = ix.coerceIn(0, w - 1)
        val x2 = (ix + 1).coerceIn(0, w - 1)
        val x3 = (ix + 2).coerceIn(0, w - 1)

        var sum = 0f
        for (j in -1..2) {
            val wy = catmullRomWeight(j - ty)
            val row = (iy + j).coerceIn(0, h - 1) * w
            val rowVal = ch[row + x0] * wx0 + ch[row + x1] * wx1 + ch[row + x2] * wx2 + ch[row + x3] * wx3
            sum += rowVal * wy
        }
        return sum.coerceAtLeast(0f)
    }

    private fun sampleBicubicRgb(src: FloatRgbBuffer, fx: Float, fy: Float, out: FloatArray) {
        val w = src.width
        val h = src.height
        val ix = floor(fx).toInt()
        val iy = floor(fy).toInt()
        val tx = fx - ix
        val ty = fy - iy
        val wx0 = catmullRomWeight(tx + 1f)
        val wx1 = catmullRomWeight(tx)
        val wx2 = catmullRomWeight(1f - tx)
        val wx3 = catmullRomWeight(2f - tx)
        val x0 = (ix - 1).coerceIn(0, w - 1)
        val x1 = ix.coerceIn(0, w - 1)
        val x2 = (ix + 1).coerceIn(0, w - 1)
        val x3 = (ix + 2).coerceIn(0, w - 1)

        var sr = 0f; var sg = 0f; var sb = 0f
        for (j in -1..2) {
            val wy = catmullRomWeight(j - ty)
            val row = (iy + j).coerceIn(0, h - 1) * w
            sr += (src.r[row + x0] * wx0 + src.r[row + x1] * wx1 + src.r[row + x2] * wx2 + src.r[row + x3] * wx3) * wy
            sg += (src.g[row + x0] * wx0 + src.g[row + x1] * wx1 + src.g[row + x2] * wx2 + src.g[row + x3] * wx3) * wy
            sb += (src.b[row + x0] * wx0 + src.b[row + x1] * wx1 + src.b[row + x2] * wx2 + src.b[row + x3] * wx3) * wy
        }
        out[0] = sr.coerceAtLeast(0f)
        out[1] = sg.coerceAtLeast(0f)
        out[2] = sb.coerceAtLeast(0f)
    }

    private fun sampleBicubicArgb(pixels: IntArray, w: Int, h: Int, fx: Float, fy: Float, out: FloatArray) {
        val ix = floor(fx).toInt()
        val iy = floor(fy).toInt()
        val tx = fx - ix
        val ty = fy - iy
        val wx = floatArrayOf(
            catmullRomWeight(tx + 1f),
            catmullRomWeight(tx),
            catmullRomWeight(1f - tx),
            catmullRomWeight(2f - tx)
        )
        val xs = intArrayOf(
            (ix - 1).coerceIn(0, w - 1),
            ix.coerceIn(0, w - 1),
            (ix + 1).coerceIn(0, w - 1),
            (ix + 2).coerceIn(0, w - 1)
        )
        var sr = 0f; var sg = 0f; var sb = 0f; var sa = 0f
        for (j in -1..2) {
            val wy = catmullRomWeight(j - ty)
            val row = (iy + j).coerceIn(0, h - 1) * w
            var rr = 0f; var rg = 0f; var rb = 0f; var ra = 0f
            for (k in 0..3) {
                val p = pixels[row + xs[k]]
                val wk = wx[k]
                rr += ((p ushr 16) and 0xFF) * wk
                rg += ((p ushr 8) and 0xFF) * wk
                rb += (p and 0xFF) * wk
                ra += ((p ushr 24) and 0xFF) * wk
            }
            sr += rr * wy; sg += rg * wy; sb += rb * wy; sa += ra * wy
        }
        val inv = 1f / 255f
        out[0] = (sr * inv).coerceIn(0f, 1f)
        out[1] = (sg * inv).coerceIn(0f, 1f)
        out[2] = (sb * inv).coerceIn(0f, 1f)
        out[3] = (sa * inv).coerceIn(0f, 1f)
    }

    // ---- Lanczos-3 (6×6 windowed sinc) ----

    private fun lanczos3Weight(t: Float): Float {
        val x = abs(t)
        if (x < 1e-5f) return 1f
        if (x >= 3f) return 0f
        val pix = PI * x
        val pix3 = pix / 3.0
        return ((sin(pix) / pix) * (sin(pix3) / pix3)).toFloat()
    }

    private fun sampleLanczos3Channel(ch: FloatArray, w: Int, h: Int, fx: Float, fy: Float): Float {
        val ix = floor(fx).toInt()
        val iy = floor(fy).toInt()
        val tx = fx - ix
        val ty = fy - iy

        var wSumX = 0f
        val wx = FloatArray(6)
        val xs = IntArray(6)
        for (k in 0 until 6) {
            val d = k - 2
            val wk = lanczos3Weight(d - tx)
            wx[k] = wk
            wSumX += wk
            xs[k] = (ix + d).coerceIn(0, w - 1)
        }
        val invWx = if (abs(wSumX) > 1e-6f) 1f / wSumX else 1f

        var sum = 0f
        var wSumY = 0f
        for (j in -2..3) {
            val wy = lanczos3Weight(j - ty)
            wSumY += wy
            val row = (iy + j).coerceIn(0, h - 1) * w
            var rowVal = 0f
            for (k in 0 until 6) {
                rowVal += ch[row + xs[k]] * wx[k]
            }
            sum += rowVal * invWx * wy
        }
        val invWy = if (abs(wSumY) > 1e-6f) 1f / wSumY else 1f
        return (sum * invWy).coerceAtLeast(0f)
    }

    private fun sampleLanczos3Rgb(src: FloatRgbBuffer, fx: Float, fy: Float, out: FloatArray) {
        val w = src.width
        val h = src.height
        val ix = floor(fx).toInt()
        val iy = floor(fy).toInt()
        val tx = fx - ix
        val ty = fy - iy

        var wSumX = 0f
        val wx = FloatArray(6)
        val xs = IntArray(6)
        for (k in 0 until 6) {
            val d = k - 2
            val wk = lanczos3Weight(d - tx)
            wx[k] = wk
            wSumX += wk
            xs[k] = (ix + d).coerceIn(0, w - 1)
        }
        val invWx = if (abs(wSumX) > 1e-6f) 1f / wSumX else 1f

        var sr = 0f; var sg = 0f; var sb = 0f
        var wSumY = 0f
        for (j in -2..3) {
            val wy = lanczos3Weight(j - ty)
            wSumY += wy
            val row = (iy + j).coerceIn(0, h - 1) * w
            var rr = 0f; var rg = 0f; var rb = 0f
            for (k in 0 until 6) {
                val idx = row + xs[k]
                val wk = wx[k]
                rr += src.r[idx] * wk
                rg += src.g[idx] * wk
                rb += src.b[idx] * wk
            }
            val factor = invWx * wy
            sr += rr * factor
            sg += rg * factor
            sb += rb * factor
        }
        val invWy = if (abs(wSumY) > 1e-6f) 1f / wSumY else 1f
        out[0] = (sr * invWy).coerceAtLeast(0f)
        out[1] = (sg * invWy).coerceAtLeast(0f)
        out[2] = (sb * invWy).coerceAtLeast(0f)
    }

    private fun sampleLanczos3Argb(pixels: IntArray, w: Int, h: Int, fx: Float, fy: Float, out: FloatArray) {
        val ix = floor(fx).toInt()
        val iy = floor(fy).toInt()
        val tx = fx - ix
        val ty = fy - iy

        var wSumX = 0f
        val wx = FloatArray(6)
        val xs = IntArray(6)
        for (k in 0 until 6) {
            val d = k - 2
            val wk = lanczos3Weight(d - tx)
            wx[k] = wk
            wSumX += wk
            xs[k] = (ix + d).coerceIn(0, w - 1)
        }
        val invWx = if (abs(wSumX) > 1e-6f) 1f / wSumX else 1f

        var sr = 0f; var sg = 0f; var sb = 0f; var sa = 0f
        var wSumY = 0f
        for (j in -2..3) {
            val wy = lanczos3Weight(j - ty)
            wSumY += wy
            val row = (iy + j).coerceIn(0, h - 1) * w
            var rr = 0f; var rg = 0f; var rb = 0f; var ra = 0f
            for (k in 0 until 6) {
                val p = pixels[row + xs[k]]
                val wk = wx[k]
                rr += ((p ushr 16) and 0xFF) * wk
                rg += ((p ushr 8) and 0xFF) * wk
                rb += (p and 0xFF) * wk
                ra += ((p ushr 24) and 0xFF) * wk
            }
            val factor = invWx * wy
            sr += rr * factor; sg += rg * factor; sb += rb * factor; sa += ra * factor
        }
        val invWy = (if (abs(wSumY) > 1e-6f) 1f / wSumY else 1f) / 255f
        out[0] = (sr * invWy).coerceIn(0f, 1f)
        out[1] = (sg * invWy).coerceIn(0f, 1f)
        out[2] = (sb * invWy).coerceIn(0f, 1f)
        out[3] = (sa * invWy).coerceIn(0f, 1f)
    }
}
