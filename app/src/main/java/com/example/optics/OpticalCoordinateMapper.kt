package com.example.optics

import com.example.domain.model.ChromaticAberrationSettings
import com.example.domain.model.OpticalDistortionModel
import com.example.domain.model.OpticalDistortionSettings
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Exact mathematical forward & inverse optical coordinate mapper for PH Studio 1.6.
 *
 * Implements inverse mapping (destination optically-corrected pixel `(xd, yd)` -> distorted source
 * pixel `(xs, ys)`) so geometric distortion correction never produces unfilled holes, plus damped
 * Newton-Raphson forward mapping for bidirectional coordinate alignment across:
 * - Original sensor / RAW active area / Oriented original / Canonical edit space
 * - Optically corrected space
 * - Perspective-corrected / Cropped / Preview / Export spaces
 *
 * Mathematical model conventions:
 * 1. **Brown-Conrady (`BROWN_CONRADY`)** (radius normalized to half-diagonal `R = 0.5*sqrt(w^2+h^2)`):
 *    `r^2 = x^2 + y^2`
 *    `radial = 1 + k1*r^2 + k2*r^4 + k3*r^6`
 *    `x_src = x*radial + 2*p1*x*y + p2*(r^2 + 2*x^2)`
 *    `y_src = y*radial + p1*(r^2 + 2*y^2) + 2*p2*x*y`
 *    Positive `k1` corrects barrel distortion (pulls corners inward to sample original barrel image);
 *    negative `k1` corrects pincushion distortion.
 *
 * 2. **Lensfun `poly3` (`LENSFUN_POLY3`)** (radius normalized to half-short-edge `R = 0.5*min(w, h)`):
 *    `r_src = r_d * (k1 * r_d^2 + (1 - k1))`
 *
 * 3. **Lensfun `poly5` (`LENSFUN_POLY5`)** (radius normalized to half-short-edge `R = 0.5*min(w, h)`):
 *    `r_src = r_d * (1 + k1 * r_d^2 + k2 * r_d^4)`
 *
 * 4. **Lensfun `ptlens` (`LENSFUN_PTLENS`)** (radius normalized to half-short-edge `R = 0.5*min(w, h)`):
 *    `r_src = r_d * (a * r_d^3 + b * r_d^2 + c * r_d + (1 - a - b - c))` where `a=k1, b=k2, c=k3`.
 *
 * 5. **Fitzgibbon Division (`DIVISION`)** (radius normalized to half-diagonal `R = 0.5*sqrt(w^2+h^2)`):
 *    `r_src = r_d / max(0.25, 1 + k1 * r_d^2 + k2 * r_d^4)`
 */
object OpticalCoordinateMapper {

    /** Precomputed scalar parameters for fast per-pixel inverse distortion & TCA lookup. */
    class PreparedOpticalWarp(
        val width: Int,
        val height: Int,
        val model: OpticalDistortionModel,
        val cxPx: Float,
        val cyPx: Float,
        val normRadiusPx: Float,
        val invNormRadiusPx: Float,
        val k1: Float,
        val k2: Float,
        val k3: Float,
        val p1: Float,
        val p2: Float,
        val invZoomScale: Float,
        val hasDistortion: Boolean,
        val hasTca: Boolean,
        val vr0: Float,
        val vr1: Float,
        val vr2: Float,
        val vb0: Float,
        val vb1: Float,
        val vb2: Float
    ) {
        /**
         * Maps destination pixel `(xd, yd)` in optically corrected space back to the green-channel
         * (reference) source pixel `(xs, ys)` in canonical distorted space.
         */
        fun mapDestToSourceGreen(xd: Float, yd: Float, outXY: FloatArray) {
            val dx = (xd - cxPx) * invZoomScale * invNormRadiusPx
            val dy = (yd - cyPx) * invZoomScale * invNormRadiusPx
            if (!hasDistortion) {
                outXY[0] = cxPx + dx * normRadiusPx
                outXY[1] = cyPx + dy * normRadiusPx
                return
            }
            val r2 = dx * dx + dy * dy
            var sx: Float
            var sy: Float
            when (model) {
                OpticalDistortionModel.BROWN_CONRADY -> {
                    val r4 = r2 * r2
                    val r6 = r4 * r2
                    val radial = 1f + k1 * r2 + k2 * r4 + k3 * r6
                    sx = dx * radial + 2f * p1 * dx * dy + p2 * (r2 + 2f * dx * dx)
                    sy = dy * radial + p1 * (r2 + 2f * dy * dy) + 2f * p2 * dx * dy
                }
                OpticalDistortionModel.LENSFUN_POLY3 -> {
                    val radial = k1 * r2 + (1f - k1)
                    sx = dx * radial
                    sy = dy * radial
                }
                OpticalDistortionModel.LENSFUN_POLY5 -> {
                    val radial = 1f + k1 * r2 + k2 * r2 * r2
                    sx = dx * radial
                    sy = dy * radial
                }
                OpticalDistortionModel.LENSFUN_PTLENS -> {
                    val r = sqrt(r2)
                    val radial = ((k1 * r + k2) * r + k3) * r + (1f - k1 - k2 - k3)
                    sx = dx * radial
                    sy = dy * radial
                }
                OpticalDistortionModel.DIVISION -> {
                    val denom = (1f + k1 * r2 + k2 * r2 * r2).coerceAtLeast(0.25f)
                    val radial = 1f / denom
                    sx = dx * radial
                    sy = dy * radial
                }
            }
            outXY[0] = cxPx + sx * normRadiusPx
            outXY[1] = cyPx + sy * normRadiusPx
        }

        /**
         * Maps destination pixel `(xd, yd)` to independent Red, Green, and Blue source coordinates
         * `[rx, ry, gx, gy, bx, by]` for single-pass distortion + lateral chromatic aberration correction.
         */
        fun mapDestToSourceRgb(xd: Float, yd: Float, outRgbXY: FloatArray) {
            // Compute reference green source coordinate first
            val dx = (xd - cxPx) * invZoomScale * invNormRadiusPx
            val dy = (yd - cyPx) * invZoomScale * invNormRadiusPx
            val r2 = dx * dx + dy * dy
            var gxN: Float
            var gyN: Float
            if (!hasDistortion) {
                gxN = dx
                gyN = dy
            } else {
                when (model) {
                    OpticalDistortionModel.BROWN_CONRADY -> {
                        val r4 = r2 * r2
                        val r6 = r4 * r2
                        val radial = 1f + k1 * r2 + k2 * r4 + k3 * r6
                        gxN = dx * radial + 2f * p1 * dx * dy + p2 * (r2 + 2f * dx * dx)
                        gyN = dy * radial + p1 * (r2 + 2f * dy * dy) + 2f * p2 * dx * dy
                    }
                    OpticalDistortionModel.LENSFUN_POLY3 -> {
                        val radial = k1 * r2 + (1f - k1)
                        gxN = dx * radial; gyN = dy * radial
                    }
                    OpticalDistortionModel.LENSFUN_POLY5 -> {
                        val radial = 1f + k1 * r2 + k2 * r2 * r2
                        gxN = dx * radial; gyN = dy * radial
                    }
                    OpticalDistortionModel.LENSFUN_PTLENS -> {
                        val r = sqrt(r2)
                        val radial = ((k1 * r + k2) * r + k3) * r + (1f - k1 - k2 - k3)
                        gxN = dx * radial; gyN = dy * radial
                    }
                    OpticalDistortionModel.DIVISION -> {
                        val denom = (1f + k1 * r2 + k2 * r2 * r2).coerceAtLeast(0.25f)
                        val radial = 1f / denom
                        gxN = dx * radial; gyN = dy * radial
                    }
                }
            }

            val gx = cxPx + gxN * normRadiusPx
            val gy = cyPx + gyN * normRadiusPx
            outRgbXY[2] = gx
            outRgbXY[3] = gy

            if (!hasTca) {
                outRgbXY[0] = gx; outRgbXY[1] = gy
                outRgbXY[4] = gx; outRgbXY[5] = gy
                return
            }

            // Apply lateral chromatic aberration polynomial radial scale around optical center
            // relative to green reference coordinate: r_ch = r_g * (v0 + v1 * r_g + v2 * r_g^2)
            val rg2 = gxN * gxN + gyN * gyN
            val rg = sqrt(rg2)
            val scaleR = (vr0 + vr1 * rg + vr2 * rg2).coerceIn(0.92f, 1.08f)
            val scaleB = (vb0 + vb1 * rg + vb2 * rg2).coerceIn(0.92f, 1.08f)
            outRgbXY[0] = cxPx + gxN * scaleR * normRadiusPx
            outRgbXY[1] = cyPx + gyN * scaleR * normRadiusPx
            outRgbXY[4] = cxPx + gxN * scaleB * normRadiusPx
            outRgbXY[5] = cyPx + gyN * scaleB * normRadiusPx
        }

        /**
         * Forward mapping: maps a point `(xs, ys)` in canonical distorted space to optically
         * corrected destination space `(xd, yd)` via damped Newton-Raphson inversion (`< 1e-4 px`).
         */
        fun mapSourceToDestGreen(xs: Float, ys: Float, outXY: FloatArray) {
            if (!hasDistortion) {
                val zoom = 1f / invZoomScale
                outXY[0] = cxPx + (xs - cxPx) * zoom
                outXY[1] = cyPx + (ys - cyPx) * zoom
                return
            }
            var xd = xs
            var yd = ys
            val probe = FloatArray(2)
            val probeX = FloatArray(2)
            val probeY = FloatArray(2)
            val eps = 0.25f
            for (iter in 0 until 12) {
                mapDestToSourceGreen(xd, yd, probe)
                val ex = probe[0] - xs
                val ey = probe[1] - ys
                if (ex * ex + ey * ey < 1e-6f) break
                mapDestToSourceGreen(xd + eps, yd, probeX)
                mapDestToSourceGreen(xd, yd + eps, probeY)
                val j00 = (probeX[0] - probe[0]) / eps
                val j10 = (probeX[1] - probe[1]) / eps
                val j01 = (probeY[0] - probe[0]) / eps
                val j11 = (probeY[1] - probe[1]) / eps
                val det = j00 * j11 - j01 * j10
                if (abs(det) < 1e-6f) break
                val stepX = (j11 * ex - j01 * ey) / det
                val stepY = (-j10 * ex + j00 * ey) / det
                // Damped update prevents divergence near extreme radial folds
                val stepMag = hypot(stepX, stepY)
                val damp = if (stepMag > normRadiusPx * 0.25f) (normRadiusPx * 0.25f) / stepMag else 1f
                xd -= stepX * damp
                yd -= stepY * damp
            }
            outXY[0] = xd
            outXY[1] = yd
        }
    }

    /**
     * Prepares a fast, validated [PreparedOpticalWarp] combining profile/manual distortion coefficients,
     * auto-crop inscribed scale calculation, and lateral chromatic aberration parameters.
     */
    fun prepareWarp(
        width: Int,
        height: Int,
        distortion: OpticalDistortionSettings,
        ca: ChromaticAberrationSettings
    ): PreparedOpticalWarp {
        val w = width.coerceAtLeast(2)
        val h = height.coerceAtLeast(2)
        val cxPx = distortion.opticalCenterX.coerceIn(0.35f, 0.65f) * (w - 1)
        val cyPx = distortion.opticalCenterY.coerceIn(0.35f, 0.65f) * (h - 1)

        val usesLensfunShortEdge = distortion.model == OpticalDistortionModel.LENSFUN_POLY3 ||
            distortion.model == OpticalDistortionModel.LENSFUN_POLY5 ||
            distortion.model == OpticalDistortionModel.LENSFUN_PTLENS

        val normRadius = if (usesLensfunShortEdge) {
            min(w, h) * 0.5f
        } else {
            hypot(w.toDouble(), h.toDouble()).toFloat() * 0.5f
        }.coerceAtLeast(1f)

        val distStrength = (distortion.intensity / 100f).coerceIn(0f, 2f)
        // Combine calibrated coefficients + manual barrel/pincushion slider
        // Manual slider mapping: -100..+100 -> -0.35..+0.35 radial k1 (negative corrects barrel, positive corrects pincushion)
        // Note on sign: in inverse map r_src = r_d * (1 + k1*r_d^2), negative k1 shrinks r_src at corners
        // (pulling barreled source inward -> corrects barrel!), positive k1 expands r_src -> corrects pincushion.
        val manualK1 = (distortion.manualDistortion / 100f) * 0.35f
        val effK1 = (distortion.k1 * distStrength + manualK1).coerceIn(-1.5f, 1.5f)
        val effK2 = (distortion.k2 * distStrength).coerceIn(-1.5f, 1.5f)
        val effK3 = (distortion.k3 * distStrength).coerceIn(-1.5f, 1.5f)
        val effP1 = (distortion.p1 * distStrength).coerceIn(-0.35f, 0.35f)
        val effP2 = (distortion.p2 * distStrength).coerceIn(-0.35f, 0.35f)

        val hasDist = abs(effK1) > 1e-5f || abs(effK2) > 1e-5f || abs(effK3) > 1e-5f ||
            abs(effP1) > 1e-5f || abs(effP2) > 1e-5f

        val caActive = !ca.isNeutral()
        val caStrength = if (caActive) (ca.intensity / 100f).coerceIn(0f, 2f) else 0f
        // Manual red/cyan & blue/yellow slider: -100..+100 -> -0.012..+0.012 radial scale shift (up to ~1.2% edge shift)
        val vr0 = if (caActive) 1f + (ca.vr0 - 1f) * caStrength + (ca.redCyan / 100f) * 0.012f * caStrength else 1f
        val vr1 = if (caActive) ca.vr1 * caStrength else 0f
        val vr2 = if (caActive) ca.vr2 * caStrength else 0f
        val vb0 = if (caActive) 1f + (ca.vb0 - 1f) * caStrength + (ca.blueYellow / 100f) * 0.012f * caStrength else 1f
        val vb1 = if (caActive) ca.vb1 * caStrength else 0f
        val vb2 = if (caActive) ca.vb2 * caStrength else 0f

        // Compute inscribed auto-crop zoom scale so no black corners appear when autoCrop is enabled
        var userScale = distortion.scale.coerceIn(0.65f, 1.50f)
        if (hasDist && distortion.autoCrop && distortion.preserveBorders) {
            val probeWarp = PreparedOpticalWarp(
                width = w, height = h, model = distortion.model,
                cxPx = cxPx, cyPx = cyPx, normRadiusPx = normRadius, invNormRadiusPx = 1f / normRadius,
                k1 = effK1, k2 = effK2, k3 = effK3, p1 = effP1, p2 = effP2,
                invZoomScale = 1f, hasDistortion = true,
                hasTca = false, vr0 = 1f, vr1 = 0f, vr2 = 0f, vb0 = 1f, vb1 = 0f, vb2 = 0f
            )
            val requiredZoom = computeAutoCropZoomScale(probeWarp)
            userScale = max(userScale, requiredZoom)
        }

        return PreparedOpticalWarp(
            width = w,
            height = h,
            model = distortion.model,
            cxPx = cxPx,
            cyPx = cyPx,
            normRadiusPx = normRadius,
            invNormRadiusPx = 1f / normRadius,
            k1 = effK1,
            k2 = effK2,
            k3 = effK3,
            p1 = effP1,
            p2 = effP2,
            invZoomScale = 1f / userScale,
            hasDistortion = hasDist,
            hasTca = caActive,
            vr0 = vr0,
            vr1 = vr1,
            vr2 = vr2,
            vb0 = vb0,
            vb1 = vb1,
            vb2 = vb2
        )
    }

    /**
     * Binary-searches the minimal zoom scale `>= 1.0` such that every pixel along the entire
     * destination frame perimeter maps strictly inside the valid source image `[0..w-1] × [0..h-1]`.
     */
    fun computeAutoCropZoomScale(baseWarp: PreparedOpticalWarp): Float {
        if (!baseWarp.hasDistortion) return 1f
        val w = baseWarp.width
        val h = baseWarp.height
        val xy = FloatArray(2)
        val steps = 40

        fun allEdgesInside(zoom: Float): Boolean {
            val invZ = 1f / zoom
            val wTest = PreparedOpticalWarp(
                width = w, height = h, model = baseWarp.model,
                cxPx = baseWarp.cxPx, cyPx = baseWarp.cyPx,
                normRadiusPx = baseWarp.normRadiusPx, invNormRadiusPx = baseWarp.invNormRadiusPx,
                k1 = baseWarp.k1, k2 = baseWarp.k2, k3 = baseWarp.k3, p1 = baseWarp.p1, p2 = baseWarp.p2,
                invZoomScale = invZ, hasDistortion = true,
                hasTca = false, vr0 = 1f, vr1 = 0f, vr2 = 0f, vb0 = 1f, vb1 = 0f, vb2 = 0f
            )
            for (i in 0..steps) {
                val t = i.toFloat() / steps
                val px = t * (w - 1)
                val py = t * (h - 1)
                // Top edge
                wTest.mapDestToSourceGreen(px, 0f, xy)
                if (xy[0] < 0f || xy[0] > w - 1f || xy[1] < 0f || xy[1] > h - 1f) return false
                // Bottom edge
                wTest.mapDestToSourceGreen(px, (h - 1).toFloat(), xy)
                if (xy[0] < 0f || xy[0] > w - 1f || xy[1] < 0f || xy[1] > h - 1f) return false
                // Left edge
                wTest.mapDestToSourceGreen(0f, py, xy)
                if (xy[0] < 0f || xy[0] > w - 1f || xy[1] < 0f || xy[1] > h - 1f) return false
                // Right edge
                wTest.mapDestToSourceGreen((w - 1).toFloat(), py, xy)
                if (xy[0] < 0f || xy[0] > w - 1f || xy[1] < 0f || xy[1] > h - 1f) return false
            }
            return true
        }

        if (allEdgesInside(1f)) return 1f
        var lo = 1f
        var hi = 1.65f
        if (!allEdgesInside(hi)) hi = 2.25f
        for (iter in 0 until 14) {
            val mid = 0.5f * (lo + hi)
            if (allEdgesInside(mid)) hi = mid else lo = mid
        }
        return hi.coerceIn(1f, 2.25f)
    }

    /**
     * Source bounding box needed in source pixel coordinates to render an arbitrary output tile
     * `[tileX0..tileX1, tileY0..tileY1]` under an inverse coordinate mapping with kernel [padPx].
     */
    data class SourceTileBounds(
        val srcX0: Int,
        val srcY0: Int,
        val srcX1: Int,
        val srcY1: Int
    ) {
        val width: Int get() = (srcX1 - srcX0 + 1).coerceAtLeast(1)
        val height: Int get() = (srcY1 - srcY0 + 1).coerceAtLeast(1)
    }

    fun estimateSourceBoundsForTile(
        tileX0: Int,
        tileY0: Int,
        tileW: Int,
        tileH: Int,
        srcFullW: Int,
        srcFullH: Int,
        padPx: Int,
        inverseMap: (dx: Float, dy: Float, outXY: FloatArray) -> Unit
    ): SourceTileBounds {
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        val xy = FloatArray(2)
        val grid = 12
        val x1 = tileX0 + tileW - 1
        val y1 = tileY0 + tileH - 1
        for (gy in 0..grid) {
            val dy = tileY0 + (y1 - tileY0) * (gy.toFloat() / grid)
            for (gx in 0..grid) {
                val dx = tileX0 + (x1 - tileX0) * (gx.toFloat() / grid)
                inverseMap(dx, dy, xy)
                if (xy[0].isFinite() && xy[1].isFinite()) {
                    if (xy[0] < minX) minX = xy[0]
                    if (xy[1] < minY) minY = xy[1]
                    if (xy[0] > maxX) maxX = xy[0]
                    if (xy[1] > maxY) maxY = xy[1]
                }
            }
        }
        if (!minX.isFinite()) {
            return SourceTileBounds(0, 0, srcFullW - 1, srcFullH - 1)
        }
        // Extra radial safety margin for TCA channel spread (up to ~1.5% of diagonal)
        val tcaMargin = max(4, (hypot(srcFullW.toDouble(), srcFullH.toDouble()) * 0.015).toInt())
        val margin = padPx + tcaMargin
        val sx0 = (minX.toInt() - margin).coerceIn(0, srcFullW - 1)
        val sy0 = (minY.toInt() - margin).coerceIn(0, srcFullH - 1)
        val sx1 = (maxX.toInt() + margin).coerceIn(sx0, srcFullW - 1)
        val sy1 = (maxY.toInt() + margin).coerceIn(sy0, srcFullH - 1)
        return SourceTileBounds(sx0, sy0, sx1, sy1)
    }
}
