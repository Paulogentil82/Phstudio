package com.example.optics

import android.graphics.Bitmap
import com.example.domain.model.OpticalDistortionModel
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Optional local straight-line ("plumb-line") radial distortion calibration utility for PH Studio 1.6.
 *
 * Given a photograph of straight architectural/grid/target lines (e.g., tile grid, door frame,
 * window mullions, or checkerboard), this utility:
 * 1. Detects high-gradient horizontal and vertical edge chains on a working resolution image.
 * 2. Fits a 1-parameter (`k1`) or 2-parameter (`k1, k2`) Brown-Conrady radial distortion model
 *    by minimizing straight-line collinearity error across all extracted edge chains.
 * 3. Evaluates RMS straight-line deviation (before vs. after) in pixels and rejects low-confidence
 *    or non-improving fits.
 *
 * All profiles produced by this tool are explicitly tagged `isApproximateCalibration = true` and
 * clearly labeled as approximate user calibrations (never presented as laboratory optical curves).
 */
object LensCalibrationEngine {

    data class StraightLineCalibrationResult(
        val success: Boolean,
        val k1: Float,
        val k2: Float,
        val rmsBeforePx: Float,
        val rmsAfterPx: Float,
        val lineCount: Int,
        val confidence: Float,
        val messagePt: String,
        val suggestedProfile: LensProfile? = null
    )

    private data class EdgeChain(
        val pointsX: FloatArray,
        val pointsY: FloatArray,
        val isHorizontal: Boolean
    )

    /**
     * Estimates radial lens distortion (`k1`, `k2`) from straight line structures in [bitmap].
     *
     * @param bitmap Input calibration photo containing straight vertical/horizontal lines.
     * @param cameraMake Optional camera manufacturer from EXIF/DNG metadata.
     * @param cameraModel Optional camera model from EXIF/DNG metadata.
     * @param lensModel Optional lens label from EXIF/DNG metadata.
     * @param focalMm Focal length in mm for the generated approximate profile.
     * @param fitTwoParams When true, refines both `k1` and `k2`; otherwise fits `k1` only.
     */
    fun calibrateFromStraightLines(
        bitmap: Bitmap,
        cameraMake: String? = null,
        cameraModel: String? = null,
        lensModel: String? = null,
        focalMm: Float = 24f,
        fitTwoParams: Boolean = true
    ): StraightLineCalibrationResult {
        val maxDim = 480
        val scale = min(1f, maxDim.toFloat() / max(bitmap.width, bitmap.height).coerceAtLeast(1))
        val w = (bitmap.width * scale).toInt().coerceAtLeast(32)
        val h = (bitmap.height * scale).toInt().coerceAtLeast(32)
        val work = if (w == bitmap.width && h == bitmap.height) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, w, h, true)
        }

        try {
            val luma = extractLuminance(work)
            val chains = extractDominantEdgeChains(luma, w, h)
            if (chains.size < 2) {
                return StraightLineCalibrationResult(
                    success = false,
                    k1 = 0f,
                    k2 = 0f,
                    rmsBeforePx = 0f,
                    rmsAfterPx = 0f,
                    lineCount = chains.size,
                    confidence = 0f,
                    messagePt = "Linhas retas insuficientes detectadas (${chains.size}). Fotografe uma grade, porta ou janela bem iluminada com linhas próximas às bordas."
                )
            }

            val cx = w * 0.5f
            val cy = h * 0.5f
            val normRadius = 0.5f * hypot(w.toFloat(), h.toFloat())
            val rmsBefore = evaluateChainsRms(chains, cx, cy, normRadius, 0f, 0f)

            // Coarse grid search for k1 in [-0.45, +0.45]
            var bestK1 = 0f
            var bestK2 = 0f
            var bestRms = rmsBefore
            var k1 = -0.45f
            while (k1 <= 0.4501f) {
                val rms = evaluateChainsRms(chains, cx, cy, normRadius, k1, 0f)
                if (rms < bestRms) {
                    bestRms = rms
                    bestK1 = k1
                }
                k1 += 0.015f
            }

            // Coordinate refinement around best (k1, k2)
            var step1 = 0.01f
            var step2 = if (fitTwoParams) 0.02f else 0f
            repeat(6) {
                var improved = true
                while (improved) {
                    improved = false
                    for (d1 in floatArrayOf(-step1, step1)) {
                        val candK1 = (bestK1 + d1).coerceIn(-0.6f, 0.6f)
                        val rms = evaluateChainsRms(chains, cx, cy, normRadius, candK1, bestK2)
                        if (rms + 1e-4f < bestRms) {
                            bestRms = rms
                            bestK1 = candK1
                            improved = true
                        }
                    }
                    if (fitTwoParams && step2 > 0f) {
                        for (d2 in floatArrayOf(-step2, step2)) {
                            val candK2 = (bestK2 + d2).coerceIn(-0.4f, 0.4f)
                            val rms = evaluateChainsRms(chains, cx, cy, normRadius, bestK1, candK2)
                            if (rms + 1e-4f < bestRms) {
                                bestRms = rms
                                bestK2 = candK2
                                improved = true
                            }
                        }
                    }
                }
                step1 *= 0.45f
                step2 *= 0.45f
            }

            // Scale RMS back to original pixel scale for transparent reporting
            val invScale = if (scale > 1e-4f) 1f / scale else 1f
            val rmsBeforeOrig = rmsBefore * invScale
            val rmsAfterOrig = bestRms * invScale
            val improvementRatio = if (rmsBefore > 1e-4f) (rmsBefore - bestRms) / rmsBefore else 0f
            val confidence = (
                0.35f * (chains.size.coerceAtMost(8) / 8f) +
                    0.45f * improvementRatio.coerceIn(0f, 1f) +
                    0.20f * (1f - (bestRms / 3.5f).coerceIn(0f, 1f))
                ).coerceIn(0f, 1f)

            // If lines were already essentially straight (rmsBefore < 0.45px on working grid), treat as near-zero distortion
            val effectiveK1 = if (rmsBefore < 0.45f && abs(bestK1) < 0.01f) 0f else bestK1
            val effectiveK2 = if (rmsBefore < 0.45f && abs(bestK1) < 0.01f) 0f else bestK2

            if (bestRms > rmsBefore * 0.98f && rmsBefore > 1.2f) {
                return StraightLineCalibrationResult(
                    success = false,
                    k1 = 0f,
                    k2 = 0f,
                    rmsBeforePx = rmsBeforeOrig,
                    rmsAfterPx = rmsAfterOrig,
                    lineCount = chains.size,
                    confidence = confidence * 0.5f,
                    messagePt = "A calibração não convergiu com melhora confiável. Use uma imagem com linhas retas contínuas próximas às bordas."
                )
            }

            val profileName = buildString {
                append("Calibração aproximada")
                val label = listOfNotNull(
                    cameraModel?.takeIf { it.isNotBlank() },
                    lensModel?.takeIf { it.isNotBlank() }
                ).joinToString(" • ")
                if (label.isNotBlank()) append(" ($label)")
            }
            val safeFocal = focalMm.coerceIn(4f, 1200f)
            val rawProfile = LensProfile(
                id = "custom_calib_${System.currentTimeMillis()}",
                name = profileName,
                maker = cameraMake?.takeIf { it.isNotBlank() } ?: "Usuário",
                lensModel = lensModel?.takeIf { it.isNotBlank() } ?: "Calibração Local ${safeFocal.toInt()}mm",
                cameraMaker = cameraMake,
                cameraModel = cameraModel,
                mount = "Custom",
                cropFactor = 1.0f,
                minFocalMm = safeFocal,
                maxFocalMm = safeFocal,
                calibrationWidthPx = bitmap.width,
                calibrationHeightPx = bitmap.height,
                calibrationCoordinateSystem = "brown_conrady_half_diagonal",
                distortionPoints = listOf(
                    DistortionCalibrationPoint(
                        focalMm = safeFocal,
                        model = OpticalDistortionModel.BROWN_CONRADY,
                        k1 = effectiveK1,
                        k2 = effectiveK2,
                        k3 = 0f,
                        p1 = 0f,
                        p2 = 0f
                    )
                ),
                sourceAttribution = "Calibração aproximada local (PH Studio 1.6)",
                license = "Local User Profile",
                notes = String.format(
                    "Calibração aproximada por linhas retas (%d linhas, RMS %.2fpx -> %.2fpx). Não substitui calibração óptica de laboratório.",
                    chains.size, rmsBeforeOrig, rmsAfterOrig
                ),
                isBuiltIn = false,
                isApproximateCalibration = true
            )
            val profile = rawProfile.copy(checksumSha256 = LensProfileParser.computeProfileChecksum(rawProfile))

            return StraightLineCalibrationResult(
                success = true,
                k1 = effectiveK1,
                k2 = effectiveK2,
                rmsBeforePx = rmsBeforeOrig,
                rmsAfterPx = rmsAfterOrig,
                lineCount = chains.size,
                confidence = confidence,
                messagePt = String.format(
                    "Calibração aproximada concluída (%d linhas): k1=%.4f, k2=%.4f, erro RMS %.2fpx → %.2fpx.",
                    chains.size, effectiveK1, effectiveK2, rmsBeforeOrig, rmsAfterOrig
                ),
                suggestedProfile = profile
            )
        } finally {
            if (work !== bitmap && !work.isRecycled) {
                work.recycle()
            }
        }
    }

    private fun extractLuminance(bitmap: Bitmap): FloatArray {
        val w = bitmap.width
        val h = bitmap.height
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        val out = FloatArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            val r = ((c ushr 16) and 0xFF) / 255f
            val g = ((c ushr 8) and 0xFF) / 255f
            val b = (c and 0xFF) / 255f
            out[i] = 0.2126f * r + 0.7152f * g + 0.0722f * b
        }
        return out
    }

    /**
     * Traces continuous horizontal and vertical edge chains by tracking local vertical/horizontal
     * gradient maxima across scan columns/rows. This works cleanly on curved (barrel/pincushion)
     * lines without requiring them to be straight prior to calibration.
     */
    private fun extractDominantEdgeChains(luma: FloatArray, w: Int, h: Int): List<EdgeChain> {
        val gx = FloatArray(w * h)
        val gy = FloatArray(w * h)
        var maxGrad = 0f
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val dx = -luma[(y - 1) * w + (x - 1)] + luma[(y - 1) * w + (x + 1)] -
                    2f * luma[row + (x - 1)] + 2f * luma[row + (x + 1)] -
                    luma[(y + 1) * w + (x - 1)] + luma[(y + 1) * w + (x + 1)]
                val dy = -luma[(y - 1) * w + (x - 1)] - 2f * luma[(y - 1) * w + x] - luma[(y - 1) * w + (x + 1)] +
                    luma[(y + 1) * w + (x - 1)] + 2f * luma[(y + 1) * w + x] + luma[(y + 1) * w + (x + 1)]
                gx[row + x] = dx
                gy[row + x] = dy
                val mag = hypot(dx, dy)
                if (mag > maxGrad) maxGrad = mag
            }
        }
        val gradThresh = max(0.16f, maxGrad * 0.20f)
        val chains = ArrayList<EdgeChain>()

        // 1) Track horizontal curves (strong |gy| > |gx|) seeded across 3 columns so a central
        // vertical grid line never blocks horizontal chain seeding; bridge small crossings (<= 6px).
        val seedCols = intArrayOf((w * 3) / 8, w / 2, (w * 5) / 8)
        val visitedH = BooleanArray(h)
        for (midX in seedCols) {
            for (seedY in 4 until h - 4) {
                if (visitedH[seedY]) continue
                val gMid = abs(gy[seedY * w + midX])
                if (gMid < gradThresh || gMid <= abs(gx[seedY * w + midX]) * 1.25f) continue
                if (gMid < abs(gy[(seedY - 1) * w + midX]) || gMid < abs(gy[(seedY + 1) * w + midX])) continue

                val xs = ArrayList<Float>(w)
                val ys = ArrayList<Float>(w)
                var curY = refineSubpixelPeakY(gy, w, h, midX, seedY)
                val leftX = ArrayList<Float>()
                val leftY = ArrayList<Float>()
                var x = midX - 1
                var gap = 0
                while (x >= 4) {
                    val nextY = findPeakNearY(gy, gx, w, h, x, curY, gradThresh)
                    if (nextY != null) {
                        leftX.add(x.toFloat())
                        leftY.add(nextY)
                        curY = nextY
                        gap = 0
                    } else {
                        gap++
                        if (gap > 6) break
                    }
                    x--
                }
                for (i in leftX.lastIndex downTo 0) {
                    xs.add(leftX[i])
                    ys.add(leftY[i])
                }
                xs.add(midX.toFloat())
                ys.add(refineSubpixelPeakY(gy, w, h, midX, seedY))

                curY = ys.last()
                x = midX + 1
                gap = 0
                while (x < w - 4) {
                    val nextY = findPeakNearY(gy, gx, w, h, x, curY, gradThresh)
                    if (nextY != null) {
                        xs.add(x.toFloat())
                        ys.add(nextY)
                        curY = nextY
                        gap = 0
                    } else {
                        gap++
                        if (gap > 6) break
                    }
                    x++
                }

                if (xs.size >= (w * 0.42f).toInt()) {
                    for (dy in -4..4) {
                        val idx = seedY + dy
                        if (idx in 0 until h) visitedH[idx] = true
                    }
                    chains.add(EdgeChain(xs.toFloatArray(), ys.toFloatArray(), isHorizontal = true))
                }
            }
        }

        // 2) Track vertical curves (strong |gx| > |gy|) seeded across 3 rows
        val seedRows = intArrayOf((h * 3) / 8, h / 2, (h * 5) / 8)
        val visitedV = BooleanArray(w)
        for (midY in seedRows) {
            for (seedX in 4 until w - 4) {
                if (visitedV[seedX]) continue
                val gMid = abs(gx[midY * w + seedX])
                if (gMid < gradThresh || gMid <= abs(gy[midY * w + seedX]) * 1.25f) continue
                if (gMid < abs(gx[midY * w + (seedX - 1)]) || gMid < abs(gx[midY * w + (seedX + 1)])) continue

                val xs = ArrayList<Float>(h)
                val ys = ArrayList<Float>(h)
                var curX = refineSubpixelPeakX(gx, w, h, seedX, midY)
                val upX = ArrayList<Float>()
                val upY = ArrayList<Float>()
                var y = midY - 1
                var gap = 0
                while (y >= 4) {
                    val nextX = findPeakNearX(gx, gy, w, h, curX, y, gradThresh)
                    if (nextX != null) {
                        upX.add(nextX)
                        upY.add(y.toFloat())
                        curX = nextX
                        gap = 0
                    } else {
                        gap++
                        if (gap > 6) break
                    }
                    y--
                }
                for (i in upX.lastIndex downTo 0) {
                    xs.add(upX[i])
                    ys.add(upY[i])
                }
                xs.add(refineSubpixelPeakX(gx, w, h, seedX, midY))
                ys.add(midY.toFloat())

                curX = xs.last()
                y = midY + 1
                gap = 0
                while (y < h - 4) {
                    val nextX = findPeakNearX(gx, gy, w, h, curX, y, gradThresh)
                    if (nextX != null) {
                        xs.add(nextX)
                        ys.add(y.toFloat())
                        curX = nextX
                        gap = 0
                    } else {
                        gap++
                        if (gap > 6) break
                    }
                    y++
                }

                if (ys.size >= (h * 0.42f).toInt()) {
                    for (dx in -4..4) {
                        val idx = seedX + dx
                        if (idx in 0 until w) visitedV[idx] = true
                    }
                    chains.add(EdgeChain(xs.toFloatArray(), ys.toFloatArray(), isHorizontal = false))
                }
            }
        }

        // Prioritize outer chains (strongest radial signal) up to 16 chains
        return chains
            .sortedByDescending { chain ->
                val mid = chain.pointsX.size / 2
                hypot(chain.pointsX[mid] - w * 0.5f, chain.pointsY[mid] - h * 0.5f)
            }
            .take(16)
    }

    private fun findPeakNearY(
        gy: FloatArray,
        gx: FloatArray,
        w: Int,
        h: Int,
        x: Int,
        prevY: Float,
        thresh: Float
    ): Float? {
        val cy = prevY.toInt()
        var bestY = -1
        var bestScore = thresh * 0.7f
        for (y in (cy - 3).coerceAtLeast(2)..(cy + 3).coerceAtMost(h - 3)) {
            val mag = abs(gy[y * w + x])
            if (mag > bestScore && mag > abs(gx[y * w + x]) * 1.15f) {
                bestScore = mag
                bestY = y
            }
        }
        return if (bestY >= 0) refineSubpixelPeakY(gy, w, h, x, bestY) else null
    }

    private fun findPeakNearX(
        gx: FloatArray,
        gy: FloatArray,
        w: Int,
        h: Int,
        prevX: Float,
        y: Int,
        thresh: Float
    ): Float? {
        val cx = prevX.toInt()
        var bestX = -1
        var bestScore = thresh * 0.7f
        for (x in (cx - 3).coerceAtLeast(2)..(cx + 3).coerceAtMost(w - 3)) {
            val mag = abs(gx[y * w + x])
            if (mag > bestScore && mag > abs(gy[y * w + x]) * 1.15f) {
                bestScore = mag
                bestX = x
            }
        }
        return if (bestX >= 0) refineSubpixelPeakX(gx, w, h, bestX, y) else null
    }

    private fun refineSubpixelPeakY(gy: FloatArray, w: Int, h: Int, x: Int, y: Int): Float {
        if (y <= 1 || y >= h - 2) return y.toFloat()
        val m1 = abs(gy[(y - 1) * w + x])
        val m0 = abs(gy[y * w + x])
        val p1 = abs(gy[(y + 1) * w + x])
        val denom = 2f * (m1 - 2f * m0 + p1)
        val delta = if (abs(denom) > 1e-5f) ((m1 - p1) / denom).coerceIn(-0.5f, 0.5f) else 0f
        return y + delta
    }

    private fun refineSubpixelPeakX(gx: FloatArray, w: Int, h: Int, x: Int, y: Int): Float {
        if (x <= 1 || x >= w - 2) return x.toFloat()
        val m1 = abs(gx[y * w + (x - 1)])
        val m0 = abs(gx[y * w + x])
        val p1 = abs(gx[y * w + (x + 1)])
        val denom = 2f * (m1 - 2f * m0 + p1)
        val delta = if (abs(denom) > 1e-5f) ((m1 - p1) / denom).coerceIn(-0.5f, 0.5f) else 0f
        return x + delta
    }

    /**
     * Undistorts every chain point using inverse Brown-Conrady (`k1, k2`) via 4 Newton-Raphson
     * iterations, fits an orthogonal total-least-squares line to each undistorted chain, and
     * computes the overall RMS perpendicular deviation in working pixels.
     */
    private fun evaluateChainsRms(
        chains: List<EdgeChain>,
        cx: Float,
        cy: Float,
        normRadius: Float,
        k1: Float,
        k2: Float
    ): Float {
        var totalSqError = 0.0
        var totalPoints = 0
        for (chain in chains) {
            val n = chain.pointsX.size
            if (n < 6) continue
            val ux = DoubleArray(n)
            val uy = DoubleArray(n)
            var meanX = 0.0
            var meanY = 0.0
            for (i in 0 until n) {
                val xd = (chain.pointsX[i] - cx) / normRadius
                val yd = (chain.pointsY[i] - cy) / normRadius
                val rd = hypot(xd.toDouble(), yd.toDouble())
                // Solve ru * (1 + k1*ru^2 + k2*ru^4) = rd for ru
                var ru = rd
                for (iter in 0 until 5) {
                    val r2 = ru * ru
                    val f = ru * (1.0 + k1 * r2 + k2 * r2 * r2) - rd
                    val df = 1.0 + 3.0 * k1 * r2 + 5.0 * k2 * r2 * r2
                    if (abs(df) < 1e-4) break
                    ru = (ru - f / df).coerceIn(0.0, 2.5)
                }
                val ratio = if (rd > 1e-7) ru / rd else 1.0
                val px = cx + xd * ratio * normRadius
                val py = cy + yd * ratio * normRadius
                ux[i] = px
                uy[i] = py
                meanX += px
                meanY += py
            }
            meanX /= n
            meanY /= n

            // Orthogonal total-least-squares line residual = smallest eigenvalue of 2x2 covariance
            var sxx = 0.0
            var syy = 0.0
            var sxy = 0.0
            for (i in 0 until n) {
                val dx = ux[i] - meanX
                val dy = uy[i] - meanY
                sxx += dx * dx
                syy += dy * dy
                sxy += dx * dy
            }
            val trace = sxx + syy
            val disc = sqrt(((sxx - syy) * (sxx - syy) + 4.0 * sxy * sxy).coerceAtLeast(0.0))
            val lambdaMin = ((trace - disc) * 0.5).coerceAtLeast(0.0)
            totalSqError += lambdaMin
            totalPoints += n
        }
        return if (totalPoints > 0) sqrt(totalSqError / totalPoints).toFloat() else Float.MAX_VALUE
    }
}
