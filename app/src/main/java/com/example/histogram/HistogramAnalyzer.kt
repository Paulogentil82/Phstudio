package com.example.histogram

import android.graphics.Bitmap
import com.example.imageprocessing.ColorMath
import kotlin.math.max
import kotlin.math.min

data class HistogramData(
    val red: FloatArray = FloatArray(256),
    val green: FloatArray = FloatArray(256),
    val blue: FloatArray = FloatArray(256),
    val luminance: FloatArray = FloatArray(256),
    val highlightClippingPercent: Float = 0f,
    val shadowClippingPercent: Float = 0f
)

object HistogramAnalyzer {

    fun analyze(bitmap: Bitmap): HistogramData {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return HistogramData()

        val rBins = IntArray(256)
        val gBins = IntArray(256)
        val bBins = IntArray(256)
        val lBins = IntArray(256)

        val step = max(1, min(w, h) / 240)
        var total = 0
        var highlightClipped = 0
        var shadowClipped = 0

        val row = IntArray(w)
        var y = 0
        while (y < h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            var x = 0
            while (x < w) {
                val p = row[x]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val l = (ColorMath.luminance(r / 255f, g / 255f, b / 255f) * 255f + 0.5f)
                    .toInt().coerceIn(0, 255)
                rBins[r]++
                gBins[g]++
                bBins[b]++
                lBins[l]++
                if (r >= 253 && g >= 253 && b >= 253) highlightClipped++
                if (r <= 2 && g <= 2 && b <= 2) shadowClipped++
                total++
                x += step
            }
            y += step
        }

        if (total == 0) return HistogramData()

        // Normalize ignoring extreme 0 and 255 spikes slightly so chart shape stays readable
        var maxPeak = 1
        for (i in 2..253) {
            maxPeak = max(maxPeak, max(max(rBins[i], gBins[i]), max(bBins[i], lBins[i])))
        }
        val norm = maxPeak.toFloat()

        return HistogramData(
            red = FloatArray(256) { (rBins[it] / norm).coerceIn(0f, 1f) },
            green = FloatArray(256) { (gBins[it] / norm).coerceIn(0f, 1f) },
            blue = FloatArray(256) { (bBins[it] / norm).coerceIn(0f, 1f) },
            luminance = FloatArray(256) { (lBins[it] / norm).coerceIn(0f, 1f) },
            highlightClippingPercent = (highlightClipped * 100f) / total,
            shadowClippingPercent = (shadowClipped * 100f) / total
        )
    }
}
