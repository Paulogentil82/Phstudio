package com.example.optics

import com.example.raw.FloatRgbBuffer
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Automatic Lateral Chromatic Aberration (TCA) Analyzer for PH Studio 1.6.
 *
 * Measures radial color-channel edge displacement between Red/Green and Blue/Green across
 * high-contrast peripheral edges (`r > 0.30` from optical center) via sub-pixel directional
 * edge gradient alignment, fitting independent radial scale factors `vr0` (Red) and `vb0` (Blue).
 *
 * Explicitly distinguishes lateral chromatic aberration (radial channel magnification error)
 * from longitudinal/axial color fringing (handled separately by [DefringeProcessor]), and
 * computes a truthful confidence score so low-confidence scenes are flagged instead of over-corrected.
 */
object ChromaticAberrationProcessor {

    data class AutoCaEstimate(
        val redCyanSlider: Float,     // -100..+100 corresponding to vr0 shift
        val blueYellowSlider: Float,  // -100..+100 corresponding to vb0 shift
        val estimatedVr0: Float,      // radial scale factor to align Red onto Green
        val estimatedVb0: Float,      // radial scale factor to align Blue onto Green
        val confidence: Float,        // 0..1
        val lowConfidence: Boolean,
        val sampledEdgeCount: Int,
        val meanRedShiftPx: Float,
        val meanBlueShiftPx: Float
    )

    /**
     * Analyzes [src] to estimate lateral chromatic aberration radial scaling for Red and Blue
     * channels relative to Green reference.
     */
    fun estimateAutoLateralCa(
        src: FloatRgbBuffer,
        opticalCenterX: Float = 0.5f,
        opticalCenterY: Float = 0.5f
    ): AutoCaEstimate {
        val w = src.width
        val h = src.height
        if (w < 24 || h < 24) {
            return AutoCaEstimate(0f, 0f, 1f, 1f, 0f, true, 0, 0f, 0f)
        }

        val cx = opticalCenterX.coerceIn(0.35f, 0.65f) * (w - 1)
        val cy = opticalCenterY.coerceIn(0.35f, 0.65f) * (h - 1)
        val halfDiag = (hypot(w.toDouble(), h.toDouble()) * 0.5).toFloat().coerceAtLeast(1f)

        // Step stride keeps analysis fast (~15-30ms) even on high-res previews
        val stride = max(1, min(w, h) / 140)
        val redSlopes = ArrayList<Float>(512)
        val blueSlopes = ArrayList<Float>(512)
        var sumRedPx = 0.0
        var sumBluePx = 0.0

        val shifts = floatArrayOf(-2.5f, -2.0f, -1.5f, -1.0f, -0.5f, 0f, 0.5f, 1.0f, 1.5f, 2.0f, 2.5f)

        var y = 4
        while (y < h - 4) {
            var x = 4
            while (x < w - 4) {
                val dx = x - cx
                val dy = y - cy
                val rPx = hypot(dx, dy)
                val rNorm = rPx / halfDiag
                if (rNorm >= 0.30f && rPx >= 8f) {
                    val ux = dx / rPx
                    val uy = dy / rPx
                    // Radial derivative of Green channel (looking for crisp tangential edges)
                    val gPlus = sampleFast(src.g, w, h, x + ux, y + uy)
                    val gMinus = sampleFast(src.g, w, h, x - ux, y - uy)
                    val radialGrad = gPlus - gMinus
                    if (abs(radialGrad) >= 0.14f) {
                        // Reject genuinely colored subject borders by checking neutrality +/-3px away
                        // from the edge (so strong lateral CA fringes RIGHT on the edge are NOT rejected!)
                        val rP = sampleFast(src.r, w, h, x + 3f * ux, y + 3f * uy)
                        val gP = sampleFast(src.g, w, h, x + 3f * ux, y + 3f * uy)
                        val bP = sampleFast(src.b, w, h, x + 3f * ux, y + 3f * uy)
                        val chromaP = max(rP, max(gP, bP)) - min(rP, min(gP, bP))
                        val rM = sampleFast(src.r, w, h, x - 3f * ux, y - 3f * uy)
                        val gM = sampleFast(src.g, w, h, x - 3f * ux, y - 3f * uy)
                        val bM = sampleFast(src.b, w, h, x - 3f * ux, y - 3f * uy)
                        val chromaM = max(rM, max(gM, bM)) - min(rM, min(gM, bM))
                        if (chromaP < 0.45f && chromaM < 0.45f) {
                            // Find sub-pixel radial shift delta that best aligns R(r+delta) & B(r+delta) gradients with G(r)
                            val bestShiftR = findBestRadialShift(src.g, src.r, w, h, x.toFloat(), y.toFloat(), ux, uy, shifts)
                            val bestShiftB = findBestRadialShift(src.g, src.b, w, h, x.toFloat(), y.toFloat(), ux, uy, shifts)

                            // If bestShiftR > 0, Red is displaced outward relative to Green -> sampling Red at r + shiftR
                            // aligns it with Green, so vr0 = 1 + shiftR / rPx
                            val slopeR = (bestShiftR / rPx).coerceIn(-0.025f, 0.025f)
                            val slopeB = (bestShiftB / rPx).coerceIn(-0.025f, 0.025f)
                            redSlopes.add(slopeR)
                            blueSlopes.add(slopeB)
                            sumRedPx += bestShiftR
                            sumBluePx += bestShiftB
                        }
                    }
                }
                x += stride
            }
            y += stride
        }

        val count = redSlopes.size
        if (count < 12) {
            return AutoCaEstimate(0f, 0f, 1f, 1f, (count / 24f).coerceIn(0f, 0.35f), true, count, 0f, 0f)
        }

        // Robust median + IQR consistency confidence
        redSlopes.sort()
        blueSlopes.sort()
        val medR = redSlopes[count / 2]
        val medB = blueSlopes[count / 2]
        val iqrR = redSlopes[(count * 3) / 4] - redSlopes[count / 4]
        val iqrB = blueSlopes[(count * 3) / 4] - blueSlopes[count / 4]

        val countFactor = (count / 60f).coerceIn(0f, 1f)
        val spreadFactor = (1f - ((iqrR + iqrB) * 0.5f / 0.008f)).coerceIn(0f, 1f)
        val confidence = (0.4f * countFactor + 0.6f * spreadFactor).coerceIn(0f, 1f)
        val lowConfidence = confidence < 0.45f

        val vr0 = (1f + medR).coerceIn(0.985f, 1.015f)
        val vb0 = (1f + medB).coerceIn(0.985f, 1.015f)
        // Map back to UI slider scale (-100..+100 corresponds to +/- 0.012 radial scale)
        val redSlider = ((vr0 - 1f) / 0.012f * 100f).coerceIn(-100f, 100f)
        val blueSlider = ((vb0 - 1f) / 0.012f * 100f).coerceIn(-100f, 100f)

        return AutoCaEstimate(
            redCyanSlider = redSlider,
            blueYellowSlider = blueSlider,
            estimatedVr0 = vr0,
            estimatedVb0 = vb0,
            confidence = confidence,
            lowConfidence = lowConfidence,
            sampledEdgeCount = count,
            meanRedShiftPx = (sumRedPx / count).toFloat(),
            meanBlueShiftPx = (sumBluePx / count).toFloat()
        )
    }

    /**
     * Minimizes local gradient-normalized MSE along a 5-tap radial profile centered at `(x, y)`
     * with parabolic sub-pixel refinement around the best discrete shift.
     */
    private fun findBestRadialShift(
        refG: FloatArray,
        targetCh: FloatArray,
        w: Int,
        h: Int,
        x: Float,
        y: Float,
        ux: Float,
        uy: Float,
        shifts: FloatArray
    ): Float {
        // Sample 5-tap reference green radial profile [-2..+2] and normalize mean
        var gMean = 0f
        val gProf = FloatArray(5)
        for (k in -2..2) {
            val v = sampleFast(refG, w, h, x + k * ux, y + k * uy)
            gProf[k + 2] = v
            gMean += v
        }
        gMean *= 0.2f
        for (i in 0..4) gProf[i] -= gMean

        var bestIdx = shifts.size / 2
        var bestErr = Float.POSITIVE_INFINITY
        val errs = FloatArray(shifts.size)

        for (sIdx in shifts.indices) {
            val s = shifts[sIdx]
            var cMean = 0f
            val cProf = FloatArray(5)
            for (k in -2..2) {
                val v = sampleFast(targetCh, w, h, x + (k + s) * ux, y + (k + s) * uy)
                cProf[k + 2] = v
                cMean += v
            }
            cMean *= 0.2f
            var err = 0f
            for (i in 0..4) {
                val d = (cProf[i] - cMean) - gProf[i]
                err += d * d
            }
            errs[sIdx] = err
            if (err < bestErr) {
                bestErr = err
                bestIdx = sIdx
            }
        }

        // Parabolic sub-step interpolation
        var bestShift = shifts[bestIdx]
        if (bestIdx in 1 until shifts.size - 1) {
            val eL = errs[bestIdx - 1]
            val eC = errs[bestIdx]
            val eR = errs[bestIdx + 1]
            val denom = 2f * (eL - 2f * eC + eR)
            if (abs(denom) > 1e-7f) {
                val frac = ((eL - eR) / denom).coerceIn(-0.5f, 0.5f)
                val step = shifts[1] - shifts[0]
                bestShift += frac * step
            }
        }
        return bestShift
    }

    private fun sampleFast(ch: FloatArray, w: Int, h: Int, fx: Float, fy: Float): Float {
        val cx = fx.coerceIn(0f, (w - 1).toFloat())
        val cy = fy.coerceIn(0f, (h - 1).toFloat())
        val x0 = cx.toInt()
        val y0 = cy.toInt()
        val x1 = min(w - 1, x0 + 1)
        val y1 = min(h - 1, y0 + 1)
        val tx = cx - x0
        val ty = cy - y0
        val r0 = y0 * w
        val r1 = y1 * w
        return ch[r0 + x0] * (1f - tx) * (1f - ty) +
            ch[r0 + x1] * tx * (1f - ty) +
            ch[r1 + x0] * (1f - tx) * ty +
            ch[r1 + x1] * tx * ty
    }
}
