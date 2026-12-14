package com.example

import com.example.optics.OpticalCoordinateMapper
import com.example.raw.FloatRgbBuffer
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Reproducible quantitative optical, geometric, chromatic, vignetting, and resampling quality
 * metrics for PH Studio 1.6 automated evaluation.
 */
object OpticalQualityMetrics {

    data class QualityReport(
        val reprojectionMaxErrorPx: Float,
        val reprojectionRmsErrorPx: Float,
        val barrelLineRmsBeforePx: Float,
        val barrelLineRmsAfterPx: Float,
        val caRedShiftBeforePx: Float,
        val caRedShiftAfterPx: Float,
        val caBlueShiftBeforePx: Float,
        val caBlueShiftAfterPx: Float,
        val fringeSaturationBefore: Float,
        val fringeSaturationAfter: Float,
        val subjectChromaDrift: Float,
        val vignetteUniformityDeltaBefore: Float,
        val vignetteUniformityDeltaAfter: Float,
        val bilinearPsnrDb: Float,
        val bicubicPsnrDb: Float,
        val lanczosPsnrDb: Float,
        val tileBoundaryMaxDiff: Float
    )

    /**
     * Measures forward/inverse coordinate round-trip reprojection error (in pixels) across a
     * uniform grid spanning the full image including corners.
     */
    fun measureReprojectionAccuracy(
        warp: OpticalCoordinateMapper.PreparedOpticalWarp,
        width: Int,
        height: Int,
        gridSteps: Int = 15
    ): Pair<Float, Float> {
        var sumSq = 0.0
        var maxErr = 0.0
        var count = 0
        val srcXY = FloatArray(2)
        val backXY = FloatArray(2)
        for (iy in 0..gridSteps) {
            val y = (iy * (height - 1.0) / gridSteps).toFloat()
            for (ix in 0..gridSteps) {
                val x = (ix * (width - 1.0) / gridSteps).toFloat()
                warp.mapDestToSourceGreen(x, y, srcXY)
                warp.mapSourceToDestGreen(srcXY[0], srcXY[1], backXY)
                val err = hypot((backXY[0] - x).toDouble(), (backXY[1] - y).toDouble())
                sumSq += err * err
                if (err > maxErr) maxErr = err
                count++
            }
        }
        val rms = if (count > 0) sqrt(sumSq / count) else 0.0
        return maxErr.toFloat() to rms.toFloat()
    }

    /**
     * Measures the straight-line deviation (RMS pixels from ideal horizontal/vertical line) of
     * dark grid lines drawn on a bright background.
     */
    fun measureHorizontalLineRmsPx(
        buf: FloatRgbBuffer,
        expectedY: Float,
        bandHalfHeight: Int = 18,
        xStartFrac: Float = 0.12f,
        xEndFrac: Float = 0.88f
    ): Float {
        val w = buf.width
        val h = buf.height
        val x0 = (w * xStartFrac).toInt().coerceIn(2, w - 3)
        val x1 = (w * xEndFrac).toInt().coerceIn(x0 + 1, w - 2)
        val ys = ArrayList<Double>(x1 - x0 + 1)
        val yMin = (expectedY - bandHalfHeight).toInt().coerceIn(1, h - 2)
        val yMax = (expectedY + bandHalfHeight).toInt().coerceIn(yMin + 1, h - 2)

        for (x in x0..x1) {
            var num = 0.0
            var den = 0.0
            for (y in yMin..yMax) {
                val idx = y * w + x
                val luma = 0.2126f * buf.r[idx] + 0.7152f * buf.g[idx] + 0.0722f * buf.b[idx]
                val darkness = (1f - luma).coerceAtLeast(0f)
                if (darkness > 0.25f) {
                    val weight = darkness * darkness.toDouble()
                    num += y * weight
                    den += weight
                }
            }
            if (den > 1e-4) {
                ys.add(num / den)
            }
        }
        if (ys.size < 4) return 0f
        val meanY = ys.average()
        var sumSq = 0.0
        for (v in ys) {
            val d = v - meanY
            sumSq += d * d
        }
        return sqrt(sumSq / ys.size).toFloat()
    }

    /**
     * Measures mean horizontal R-G and B-G edge centroid displacement in pixels across a vertical
     * high-contrast edge band at `(edgeX, y0..y1)`.
     */
    fun measureChannelEdgeDisplacementPx(
        buf: FloatRgbBuffer,
        edgeXApprox: Int,
        yStart: Int,
        yEnd: Int,
        halfSearch: Int = 10
    ): Pair<Float, Float> {
        val w = buf.width
        val h = buf.height
        val x0 = (edgeXApprox - halfSearch).coerceIn(1, w - 3)
        val x1 = (edgeXApprox + halfSearch).coerceIn(x0 + 2, w - 2)
        var sumRg = 0.0
        var sumBg = 0.0
        var count = 0

        for (y in yStart.coerceIn(1, h - 2)..yEnd.coerceIn(1, h - 2)) {
            val row = y * w
            val cxR = edgeCentroidX(buf.r, row, x0, x1)
            val cxG = edgeCentroidX(buf.g, row, x0, x1)
            val cxB = edgeCentroidX(buf.b, row, x0, x1)
            if (cxR != null && cxG != null && cxB != null) {
                sumRg += abs(cxR - cxG)
                sumBg += abs(cxB - cxG)
                count++
            }
        }
        if (count == 0) return 0f to 0f
        return (sumRg / count).toFloat() to (sumBg / count).toFloat()
    }

    private fun edgeCentroidX(ch: FloatArray, rowOffset: Int, x0: Int, x1: Int): Double? {
        var num = 0.0
        var den = 0.0
        for (x in x0 until x1) {
            val g = abs(ch[rowOffset + x + 1] - ch[rowOffset + x - 1]).toDouble()
            if (g > 0.06) {
                val w = g * g
                num += x * w
                den += w
            }
        }
        return if (den > 1e-5) num / den else null
    }

    /**
     * Computes mean HSV saturation inside a rectangular region.
     */
    fun meanRegionSaturation(buf: FloatRgbBuffer, x0: Int, y0: Int, x1: Int, y1: Int): Float {
        var sum = 0.0
        var count = 0
        for (y in y0.coerceIn(0, buf.height - 1)..y1.coerceIn(0, buf.height - 1)) {
            val row = y * buf.width
            for (x in x0.coerceIn(0, buf.width - 1)..x1.coerceIn(0, buf.width - 1)) {
                val idx = row + x
                val cMax = max(buf.r[idx], max(buf.g[idx], buf.b[idx]))
                val cMin = min(buf.r[idx], min(buf.g[idx], buf.b[idx]))
                val sat = if (cMax > 1e-4f) (cMax - cMin) / cMax else 0f
                sum += sat
                count++
            }
        }
        return if (count > 0) (sum / count).toFloat() else 0f
    }

    /**
     * Computes mean center-to-corner luminance drop (optical vignetting uniformity error).
     */
    fun measureCenterCornerLumaDelta(buf: FloatRgbBuffer): Float {
        val w = buf.width
        val h = buf.height
        val cLuma = meanRegionLuma(buf, w * 4 / 10, h * 4 / 10, w * 6 / 10, h * 6 / 10)
        val corners = listOf(
            meanRegionLuma(buf, 2, 2, w / 10, h / 10),
            meanRegionLuma(buf, w - w / 10 - 1, 2, w - 3, h / 10),
            meanRegionLuma(buf, 2, h - h / 10 - 1, w / 10, h - 3),
            meanRegionLuma(buf, w - w / 10 - 1, h - h / 10 - 1, w - 3, h - 3)
        )
        return abs(cLuma - corners.average().toFloat())
    }

    fun meanRegionLuma(buf: FloatRgbBuffer, x0: Int, y0: Int, x1: Int, y1: Int): Float {
        var sum = 0.0
        var count = 0
        for (y in y0.coerceIn(0, buf.height - 1)..y1.coerceIn(0, buf.height - 1)) {
            val row = y * buf.width
            for (x in x0.coerceIn(0, buf.width - 1)..x1.coerceIn(0, buf.width - 1)) {
                val idx = row + x
                sum += 0.2126f * buf.r[idx] + 0.7152f * buf.g[idx] + 0.0722f * buf.b[idx]
                count++
            }
        }
        return if (count > 0) (sum / count).toFloat() else 0f
    }

    /**
     * Computes RGB PSNR in dB between [reference] and [candidate] (excluding an optional border margin).
     */
    fun computePsnrDb(reference: FloatRgbBuffer, candidate: FloatRgbBuffer, margin: Int = 6): Float {
        require(reference.width == candidate.width && reference.height == candidate.height)
        val w = reference.width
        val h = reference.height
        var sse = 0.0
        var n = 0L
        for (y in margin until (h - margin)) {
            val row = y * w
            for (x in margin until (w - margin)) {
                val i = row + x
                val dr = (reference.r[i] - candidate.r[i]).toDouble()
                val dg = (reference.g[i] - candidate.g[i]).toDouble()
                val db = (reference.b[i] - candidate.b[i]).toDouble()
                sse += dr * dr + dg * dg + db * db
                n += 3
            }
        }
        if (n == 0L) return 99f
        val mse = sse / n
        if (mse <= 1e-12) return 99f
        return (10.0 * log10(1.0 / mse)).toFloat()
    }

    fun maxAbsDiff(a: FloatRgbBuffer, b: FloatRgbBuffer): Float {
        require(a.width == b.width && a.height == b.height)
        var maxD = 0f
        for (i in 0 until a.pixelCount) {
            maxD = max(maxD, abs(a.r[i] - b.r[i]))
            maxD = max(maxD, abs(a.g[i] - b.g[i]))
            maxD = max(maxD, abs(a.b[i] - b.b[i]))
        }
        return maxD
    }
}
