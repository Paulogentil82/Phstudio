package com.example.imageprocessing

import com.example.domain.model.CurvePoint
import com.example.domain.model.ToneCurve
import kotlin.math.abs

object ToneCurveMath {

    /**
     * Builds a 256-entry lookup table [0f..1f] using Fritsch-Carlson monotone cubic Hermite
     * interpolation to guarantee smooth curves without ringing or overshoot.
     */
    fun buildLut(curve: ToneCurve): FloatArray {
        val lut = FloatArray(256)
        val sorted = curve.points
            .sortedBy { it.x }
            .distinctBy { (it.x * 1000f).toInt() }

        if (sorted.size < 2 || curve.isNeutral()) {
            for (i in 0..255) lut[i] = i / 255f
            return lut
        }

        val n = sorted.size
        val xs = FloatArray(n) { sorted[it].x.coerceIn(0f, 1f) }
        val ys = FloatArray(n) { sorted[it].y.coerceIn(0f, 1f) }

        val dxs = FloatArray(n - 1)
        val dys = FloatArray(n - 1)
        val slopes = FloatArray(n - 1)
        for (i in 0 until n - 1) {
            dxs[i] = (xs[i + 1] - xs[i]).coerceAtLeast(1e-5f)
            dys[i] = ys[i + 1] - ys[i]
            slopes[i] = dys[i] / dxs[i]
        }

        // Tangents via Fritsch-Carlson method
        val tangents = FloatArray(n)
        tangents[0] = slopes[0]
        tangents[n - 1] = slopes[n - 2]
        for (i in 1 until n - 1) {
            if (slopes[i - 1] * slopes[i] <= 0f) {
                tangents[i] = 0f
            } else {
                val w1 = 2f * dxs[i] + dxs[i - 1]
                val w2 = dxs[i] + 2f * dxs[i - 1]
                tangents[i] = (w1 + w2) / (w1 / slopes[i - 1] + w2 / slopes[i])
            }
        }

        for (i in 0 until n - 1) {
            if (abs(slopes[i]) < 1e-6f) {
                tangents[i] = 0f
                tangents[i + 1] = 0f
            } else {
                val a = tangents[i] / slopes[i]
                val b = tangents[i + 1] / slopes[i]
                val sumSq = a * a + b * b
                if (sumSq > 9f) {
                    val tau = 3f / kotlin.math.sqrt(sumSq)
                    tangents[i] = tau * a * slopes[i]
                    tangents[i + 1] = tau * b * slopes[i]
                }
            }
        }

        var seg = 0
        for (i in 0..255) {
            val x = i / 255f
            if (x <= xs[0]) {
                lut[i] = ys[0]
                continue
            }
            if (x >= xs[n - 1]) {
                lut[i] = ys[n - 1]
                continue
            }
            while (seg < n - 2 && x > xs[seg + 1]) {
                seg++
            }
            val h = dxs[seg]
            val t = ((x - xs[seg]) / h).coerceIn(0f, 1f)
            val t2 = t * t
            val t3 = t2 * t
            val h00 = 2f * t3 - 3f * t2 + 1f
            val h10 = t3 - 2f * t2 + t
            val h01 = -2f * t3 + 3f * t2
            val h11 = t3 - t2
            val y = h00 * ys[seg] + h10 * h * tangents[seg] + h01 * ys[seg + 1] + h11 * h * tangents[seg + 1]
            lut[i] = y.coerceIn(0f, 1f)
        }
        return lut
    }

    fun evaluatePoint(curve: ToneCurve, x: Float): Float {
        val lut = buildLut(curve)
        val idx = (x.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
        return lut[idx]
    }

    fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 == edge0) return if (x < edge0) 0f else 1f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
