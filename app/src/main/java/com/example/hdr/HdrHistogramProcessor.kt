package com.example.hdr

import com.example.domain.model.HdrColorSpace
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Extended-range HDR + SDR histogram analysis data for PH Studio 1.7.
 *
 * Truthfulness guarantee:
 * Values above SDR diffuse white (`1.0` linear) are reported in **relative exposure stops above
 * SDR reference white** (`+0 EV .. +4 EV`), NEVER as fabricated physical display nits unless
 * calibrated display metadata exists.
 */
data class HdrHistogramData(
    val redBins: FloatArray,               // Normalized [0..1] bin heights across totalBins
    val greenBins: FloatArray,
    val blueBins: FloatArray,
    val luminanceBins: FloatArray,
    val sdrWhiteMarkerIndex: Int,          // Bin index representing SDR diffuse white (1.0 linear)
    val totalBins: Int,
    val maxStopsAboveSdrWhite: Float,      // Peak relative luminance in stops above SDR white
    val shadowClippingPercent: Float,      // % pixels <= 0.002 linear
    val sdrHighlightPercent: Float,        // % pixels > 1.0 linear (above SDR diffuse white)
    val hdrClippingPercent: Float,         // % pixels >= maxDisplayStops linear ceiling
    val outOfGamutPercent: Float,          // % pixels outside target gamut (e.g. sRGB or Display P3)
    val hasExtendedHdrContent: Boolean,
    val isRelativeSceneLuminance: Boolean = true
)

/**
 * Extended-range HDR Histogram analyzer supporting SDR `[0..1]` + HDR `[+0..+4 stops]` on a
 * perceptually smooth log-exposure axis with SDR diffuse white marker and out-of-gamut readout.
 */
object HdrHistogramProcessor {

    private const val SDR_BINS = 128
    private const val HDR_EXTENDED_BINS = 64
    const val TOTAL_BINS = SDR_BINS + HDR_EXTENDED_BINS // 192 bins total: [0..127] SDR, [128..191] +0..+4 EV HDR
    const val MAX_EXTENDED_STOPS = 4.0f

    private val LN2 = ln(2.0)

    fun analyze(
        buffer: HdrImageBuffer,
        gamutCheckSpace: HdrColorSpace = HdrColorSpace.SRGB,
        hdrCeilingStops: Float = 3.0f
    ): HdrHistogramData {
        val rCounts = IntArray(TOTAL_BINS)
        val gCounts = IntArray(TOTAL_BINS)
        val bCounts = IntArray(TOTAL_BINS)
        val yCounts = IntArray(TOTAL_BINS)

        val w = buffer.width
        val h = buffer.height
        val step = max(1, min(w, h) / 256)
        val lumW = ColorManagementEngine.luminanceWeights(buffer.colorSpace)
        val toGamutCheck = ColorManagementEngine.getConversionMatrixFloat(buffer.colorSpace, gamutCheckSpace)
        val sdrWhite = buffer.sdrWhiteReference.coerceAtLeast(0.1f)
        val hdrCeilingLinear = Math.pow(2.0, hdrCeilingStops.toDouble()).toFloat() * sdrWhite

        var sampled = 0
        var shadowClip = 0
        var aboveSdr = 0
        var hdrClip = 0
        var oogCount = 0
        var peakVal = 0f

        var py = 0
        while (py < h) {
            val rowOff = py * w
            var px = 0
            while (px < w) {
                val idx = rowOff + px
                val r = buffer.r[idx]
                val g = buffer.g[idx]
                val b = buffer.b[idx]
                val y = max(0f, lumW[0] * r + lumW[1] * g + lumW[2] * b)

                rCounts[linearToBin(r / sdrWhite)]++
                gCounts[linearToBin(g / sdrWhite)]++
                bCounts[linearToBin(b / sdrWhite)]++
                yCounts[linearToBin(y / sdrWhite)]++

                if (y <= 0.002f * sdrWhite) shadowClip++
                if (max(r, max(g, b)) > sdrWhite * 1.01f) aboveSdr++
                if (y >= hdrCeilingLinear * 0.99f) hdrClip++
                if (y > peakVal) peakVal = y
                val maxCh = max(r, max(g, b))
                if (maxCh > peakVal) peakVal = maxCh

                // Check chromaticity gamut against gamutCheckSpace (ignoring pure >1 HDR brightness by normalizing)
                val gr = toGamutCheck[0] * r + toGamutCheck[1] * g + toGamutCheck[2] * b
                val gg = toGamutCheck[3] * r + toGamutCheck[4] * g + toGamutCheck[5] * b
                val gb = toGamutCheck[6] * r + toGamutCheck[7] * g + toGamutCheck[8] * b
                if (gr < -0.005f || gg < -0.005f || gb < -0.005f) {
                    oogCount++
                }

                sampled++
                px += step
            }
            py += step
        }

        val denom = sampled.coerceAtLeast(1).toFloat()
        var maxCount = 1
        for (i in 0 until TOTAL_BINS) {
            if (rCounts[i] > maxCount) maxCount = rCounts[i]
            if (gCounts[i] > maxCount) maxCount = gCounts[i]
            if (bCounts[i] > maxCount) maxCount = bCounts[i]
            if (yCounts[i] > maxCount) maxCount = yCounts[i]
        }
        val norm = 1f / maxCount.toFloat()

        val peakStops = if (peakVal > sdrWhite) {
            (ln((peakVal / sdrWhite).toDouble()) / LN2).toFloat().coerceAtLeast(0f)
        } else 0f

        return HdrHistogramData(
            redBins = FloatArray(TOTAL_BINS) { rCounts[it] * norm },
            greenBins = FloatArray(TOTAL_BINS) { gCounts[it] * norm },
            blueBins = FloatArray(TOTAL_BINS) { bCounts[it] * norm },
            luminanceBins = FloatArray(TOTAL_BINS) { yCounts[it] * norm },
            sdrWhiteMarkerIndex = SDR_BINS - 1,
            totalBins = TOTAL_BINS,
            maxStopsAboveSdrWhite = peakStops,
            shadowClippingPercent = (shadowClip / denom) * 100f,
            sdrHighlightPercent = (aboveSdr / denom) * 100f,
            hdrClippingPercent = (hdrClip / denom) * 100f,
            outOfGamutPercent = (oogCount / denom) * 100f,
            hasExtendedHdrContent = aboveSdr > 0 && peakStops > 0.05f,
            isRelativeSceneLuminance = true
        )
    }

    /**
     * Maps relative linear value `v` (`1.0` = SDR white) into `[0..TOTAL_BINS-1]`:
     * - `[0..1.0]` mapped via sRGB perceptual curve into `[0..SDR_BINS-1]`
     * - `(1.0..16.0]` (+0 to +4 stops) mapped via log2 into `[SDR_BINS..TOTAL_BINS-1]`
     */
    fun linearToBin(relativeLinear: Float): Int {
        if (relativeLinear <= 0f) return 0
        return if (relativeLinear <= 1.0f) {
            val enc = ColorManagementEngine.linearToSrgb(relativeLinear.toDouble())
            (enc * (SDR_BINS - 1)).toInt().coerceIn(0, SDR_BINS - 1)
        } else {
            val stops = (ln(relativeLinear.toDouble()) / LN2).toFloat().coerceIn(0f, MAX_EXTENDED_STOPS)
            val extIdx = ((stops / MAX_EXTENDED_STOPS) * (HDR_EXTENDED_BINS - 1)).toInt()
            (SDR_BINS + extIdx).coerceIn(SDR_BINS, TOTAL_BINS - 1)
        }
    }
}
