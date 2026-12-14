package com.example.aimask

import android.graphics.Bitmap
import com.example.imageprocessing.ColorMath
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Computational Sky Mask Analyzer enhanced with AI foreground subject exclusion.
 *
 * Truthfulness note: neither bundled ML Kit Selfie Segmentation nor ML Kit Subject Segmentation
 * provides a dedicated neural sky semantic class. This analyzer combines:
 * 1. Top-horizon sky chromatic & luminance profiling (daylight blue/cyan, sunset warm/magenta,
 *    and bright overcast sky with low local texture gradient).
 * 2. 4-connected BFS region growing from top-row sky seeds that stops cleanly at horizon edges
 *    (buildings, mountains, trees).
 * 3. Multiplicative foreground exclusion using ML Kit Subject/Person mask when available, so
 *    people or subjects protruding into the sky are cleanly excluded.
 * 4. Edge-aware guided filter refinement along the horizon & foliage contour.
 */
object SkyMaskAnalyzer {

    fun estimateSkyMask(
        bitmap: Bitmap,
        foregroundExclusionMask: FloatMaskBuffer? = null
    ): FloatMaskBuffer {
        val w = bitmap.width
        val h = bitmap.height
        val count = w * h
        val pixels = IntArray(count)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        val rArr = FloatArray(count)
        val gArr = FloatArray(count)
        val bArr = FloatArray(count)
        val lum = FloatArray(count)
        val hue = FloatArray(count)
        val sat = FloatArray(count)
        val hsl = FloatArray(3)

        for (i in 0 until count) {
            val p = pixels[i]
            val r = ((p shr 16) and 0xFF) / 255f
            val g = ((p shr 8) and 0xFF) / 255f
            val b = (p and 0xFF) / 255f
            rArr[i] = r; gArr[i] = g; bArr[i] = b
            lum[i] = ColorMath.luminance(r, g, b)
            ColorMath.rgbToHsl(r, g, b, hsl)
            hue[i] = hsl[0]
            sat[i] = hsl[1]
        }

        // Compute local edge magnitude (Sobel-like finite difference) to respect horizon boundaries
        val grad = FloatArray(count)
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val i = row + x
                val gx = abs(lum[i + 1] - lum[i - 1])
                val gy = abs(lum[i + w] - lum[i - w])
                grad[i] = max(gx, gy)
            }
        }

        // Evaluate per-pixel sky likelihood score (0..1)
        val skyPrior = FloatArray(count)
        val maxSkyY = (h * 0.82f).toInt().coerceAtLeast(1)
        for (y in 0 until h) {
            val verticalFactor = (1f - (y.toFloat() / maxSkyY).coerceIn(0f, 1f) * 0.45f)
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                val hDeg = hue[i]
                val s = sat[i]
                val l = lum[i]
                val g = grad[i]

                // Blue / cyan daylight sky (180..255 deg)
                val blueSky = if (hDeg in 175f..258f && s > 0.08f && l > 0.22f) {
                    val hueCenter = 1f - abs(hDeg - 212f) / 55f
                    (0.65f + 0.35f * hueCenter.coerceIn(0f, 1f)) * min(1f, l * 1.4f)
                } else 0f

                // Warm sunset / golden-hour / pink sky (upper region, warm hue 330..50 deg, bright)
                val sunsetSky = if ((hDeg <= 55f || hDeg >= 325f) && s > 0.14f && l > 0.38f && y < h * 0.65f) {
                    0.78f * min(1f, (l - 0.25f) * 1.6f)
                } else 0f

                // Bright low-saturation overcast sky (smooth & bright in upper half)
                val overcastSky = if (s < 0.18f && l > 0.56f && g < 0.08f && y < h * 0.62f) {
                    0.82f * ((l - 0.50f) / 0.35f).coerceIn(0f, 1f)
                } else 0f

                // Strong texture/edge penalty (trees, buildings, foliage)
                val smoothness = (1f - (g / 0.16f).coerceIn(0f, 0.85f))
                val best = max(blueSky, max(sunsetSky, overcastSky))
                skyPrior[i] = (best * smoothness * verticalFactor).coerceIn(0f, 1f)
            }
        }

        // 4-connected BFS from top-edge sky seeds so ground reflections / blue clothing aren't selected
        val visited = BooleanArray(count)
        val rawAlpha = FloatArray(count)
        val queue = IntArray(count)
        var head = 0
        var tail = 0

        val seedRows = min(4, h)
        for (y in 0 until seedRows) {
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                val fgBlock = foregroundExclusionMask?.sampleBilinear(x.toFloat() / max(1, w - 1), y.toFloat() / max(1, h - 1)) ?: 0f
                if (skyPrior[idx] >= 0.32f && fgBlock < 0.65f && !visited[idx]) {
                    visited[idx] = true
                    rawAlpha[idx] = 1f
                    queue[tail++] = idx
                }
            }
        }

        val invW = 1f / max(1, w - 1)
        val invH = 1f / max(1, h - 1)
        val dx4 = intArrayOf(-1, 1, 0, 0)
        val dy4 = intArrayOf(0, 0, -1, 1)

        while (head < tail) {
            val cur = queue[head++]
            val cx = cur % w
            val cy = cur / w
            val cr = rArr[cur]; val cg = gArr[cur]; val cb = bArr[cur]

            for (d in 0 until 4) {
                val nx = cx + dx4[d]
                val ny = cy + dy4[d]
                if (nx < 0 || nx >= w || ny < 0 || ny >= maxSkyY) continue
                val nIdx = ny * w + nx
                if (visited[nIdx]) continue

                val colorDist = abs(rArr[nIdx] - cr) + abs(gArr[nIdx] - cg) + abs(bArr[nIdx] - cb)
                if (colorDist < 0.24f && skyPrior[nIdx] >= 0.22f) {
                    val fg = foregroundExclusionMask?.sampleBilinear(nx * invW, ny * invH) ?: 0f
                    if (fg < 0.7f) {
                        visited[nIdx] = true
                        rawAlpha[nIdx] = ((skyPrior[nIdx] - 0.18f) / 0.45f).coerceIn(0.35f, 1f)
                        queue[tail++] = nIdx
                    }
                }
            }
        }

        // Apply continuous foreground exclusion (if an AI subject/person mask is present)
        if (foregroundExclusionMask != null) {
            for (y in 0 until h) {
                val ny = y * invH
                val row = y * w
                for (x in 0 until w) {
                    val fg = foregroundExclusionMask.sampleBilinear(x * invW, ny)
                    rawAlpha[row + x] = (rawAlpha[row + x] * (1f - fg)).coerceIn(0f, 1f)
                }
            }
        }

        // Edge-aware guided filter refinement along horizon contour
        val refined = MaskRefinementProcessor.guidedFilterGrayscale(
            guide = lum,
            p = rawAlpha,
            width = w,
            height = h,
            radius = max(2, min(w, h) / 64).coerceAtMost(8),
            eps = 0.003f
        )

        return FloatMaskBuffer(w, h, refined)
    }
}
