package com.example.aimask

import android.graphics.Bitmap
import com.example.imageprocessing.ColorMath
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Deterministic edge-aware interactive object selector around a user tap `(tapX, tapY)`.
 *
 * Used alongside ML Kit Multi-Subject segmentation when the user taps an object that isn't
 * separated by ML Kit's foreground subject detector (e.g., a secondary prop, building facade,
 * car panel, or dish) — always labeled honestly as region-based interactive selection.
 */
object InteractiveRegionSegmenter {

    fun segmentAroundPoint(
        bitmap: Bitmap,
        normalizedX: Float,
        normalizedY: Float,
        colorTolerance: Float = 0.28f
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
        for (i in 0 until count) {
            val p = pixels[i]
            val r = ((p shr 16) and 0xFF) / 255f
            val g = ((p shr 8) and 0xFF) / 255f
            val b = (p and 0xFF) / 255f
            rArr[i] = r; gArr[i] = g; bArr[i] = b
            lum[i] = ColorMath.luminance(r, g, b)
        }

        val cx = (normalizedX.coerceIn(0f, 1f) * (w - 1)).toInt()
        val cy = (normalizedY.coerceIn(0f, 1f) * (h - 1)).toInt()

        // Sample 5x5 seed patch around tap for robust target mean color
        var sr = 0f; var sg = 0f; var sb = 0f; var sCnt = 0
        for (dy in -2..2) {
            val py = (cy + dy).coerceIn(0, h - 1)
            for (dx in -2..2) {
                val px = (cx + dx).coerceIn(0, w - 1)
                val idx = py * w + px
                sr += rArr[idx]; sg += gArr[idx]; sb += bArr[idx]; sCnt++
            }
        }
        val seedR = sr / sCnt.coerceAtLeast(1)
        val seedG = sg / sCnt.coerceAtLeast(1)
        val seedB = sb / sCnt.coerceAtLeast(1)

        // Connected region growing with combined global seed affinity + local neighbor edge stopping
        val visited = BooleanArray(count)
        val rawAlpha = FloatArray(count)
        val queue = IntArray(count)
        var head = 0
        var tail = 0

        val startIdx = cy * w + cx
        visited[startIdx] = true
        rawAlpha[startIdx] = 1f
        queue[tail++] = startIdx

        val maxRadius = hypot(w.toFloat(), h.toFloat()) * 0.45f
        val localStepLimit = colorTolerance * 0.65f
        val dx4 = intArrayOf(-1, 1, 0, 0)
        val dy4 = intArrayOf(0, 0, -1, 1)

        while (head < tail) {
            val cur = queue[head++]
            val x = cur % w
            val y = cur / w
            val cr = rArr[cur]; val cg = gArr[cur]; val cb = bArr[cur]

            for (d in 0 until 4) {
                val nx = x + dx4[d]
                val ny = y + dy4[d]
                if (nx < 0 || nx >= w || ny < 0 || ny >= h) continue
                val nIdx = ny * w + nx
                if (visited[nIdx]) continue

                val distToSeed = hypot((nx - cx).toFloat(), (ny - cy).toFloat())
                if (distToSeed > maxRadius) continue

                val nr = rArr[nIdx]; val ng = gArr[nIdx]; val nb = bArr[nIdx]
                val seedDiff = abs(nr - seedR) + abs(ng - seedG) + abs(nb - seedB)
                val stepDiff = abs(nr - cr) + abs(ng - cg) + abs(nb - cb)

                if (seedDiff <= colorTolerance * 1.65f && stepDiff <= localStepLimit) {
                    visited[nIdx] = true
                    val conf = (1f - (seedDiff / (colorTolerance * 1.9f))).coerceIn(0.45f, 1f)
                    rawAlpha[nIdx] = conf
                    queue[tail++] = nIdx
                }
            }
        }

        // Edge-aware guided filter refinement so object boundary snaps cleanly to real edges
        val refined = MaskRefinementProcessor.guidedFilterGrayscale(
            guide = lum,
            p = rawAlpha,
            width = w,
            height = h,
            radius = max(2, min(w, h) / 72).coerceAtMost(7),
            eps = 0.0025f
        )

        return FloatMaskBuffer(w, h, refined)
    }
}
