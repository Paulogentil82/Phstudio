package com.example.optics

import android.graphics.Bitmap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Genuine computer-vision automatic geometry & perspective analyzer for PH Studio 1.6.
 *
 * Uses Gaussian smoothing, Sobel gradients with non-maximum suppression (Canny-style edge map),
 * and multi-angle Radon/Hough peak extraction + weighted line orientation clustering to estimate:
 * - **Automatic Horizon Leveling** (`autoLevel`)
 * - **Automatic Vertical Perspective Correction** (`autoVertical`)
 * - **Automatic Horizontal Perspective Correction** (`autoHorizontal`)
 * - **Automatic Combined Perspective & Leveling** (`autoFull`)
 *
 * Enforces strict confidence thresholds and safe maximum automatic adjustment clamps so ambiguous
 * organic scenes (e.g., foliage, clouds, portraits without straight lines) are safely skipped with
 * a clear Brazilian Portuguese explanation instead of producing erratic tilts.
 */
object AutomaticGeometryAnalyzer {

    enum class AutoGeometryMode(val labelPt: String) {
        LEVEL("Nivelar horizonte"),
        VERTICAL("Vertical automática"),
        HORIZONTAL("Horizontal automática"),
        FULL("Perspectiva completa")
    }

    data class AutoGeometryResult(
        val applied: Boolean,
        val straightenDegrees: Float = 0f,
        val verticalPerspective: Float = 0f,
        val horizontalPerspective: Float = 0f,
        val confidence: Float = 0f,
        val dominantLineCount: Int = 0,
        val messagePt: String
    )

    private data class EdgeVote(
        val xNorm: Float, // -1..+1
        val yNorm: Float, // -1..+1
        val lineAngleDeg: Float, // -90..+90 where 0 = horizontal, +/-90 = vertical
        val strength: Float
    )

    private const val MIN_CONFIDENCE = 0.42f

    fun analyze(bitmap: Bitmap, mode: AutoGeometryMode): AutoGeometryResult {
        val maxDim = 360
        val scale = min(1f, maxDim.toFloat() / max(bitmap.width, bitmap.height).coerceAtLeast(1))
        val w = (bitmap.width * scale).toInt().coerceAtLeast(32)
        val h = (bitmap.height * scale).toInt().coerceAtLeast(32)
        val work = if (w == bitmap.width && h == bitmap.height) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, w, h, true)
        }

        try {
            val luma = extractSmoothedLuminance(work)
            val edges = extractNmsEdges(luma, w, h)
            if (edges.size < 45) {
                return AutoGeometryResult(
                    applied = false,
                    confidence = 0f,
                    dominantLineCount = 0,
                    messagePt = "Linhas estruturais insuficientes para correção automática confiável. Use a Geometria guiada ou controles manuais."
                )
            }

            val horizonEstimate = estimateHorizonRoll(edges)
            val verticalEstimate = estimateVerticalConvergence(edges)
            val horizontalEstimate = estimateHorizontalConvergence(edges)

            return when (mode) {
                AutoGeometryMode.LEVEL -> {
                    if (horizonEstimate.confidence < MIN_CONFIDENCE) {
                        AutoGeometryResult(
                            applied = false,
                            confidence = horizonEstimate.confidence,
                            dominantLineCount = horizonEstimate.supportCount,
                            messagePt = "Horizonte não identificado com confiança suficiente (${(horizonEstimate.confidence * 100).toInt()}%). Use o controle de inclinação manual."
                        )
                    } else {
                        val deg = (-horizonEstimate.angleDeg).coerceIn(-12f, 12f)
                        AutoGeometryResult(
                            applied = true,
                            straightenDegrees = deg,
                            confidence = horizonEstimate.confidence,
                            dominantLineCount = horizonEstimate.supportCount,
                            messagePt = String.format(
                                "Horizonte nivelado automaticamente (%.1f°, confiança %d%%).",
                                deg, (horizonEstimate.confidence * 100).toInt()
                            )
                        )
                    }
                }

                AutoGeometryMode.VERTICAL -> {
                    if (verticalEstimate.confidence < MIN_CONFIDENCE) {
                        AutoGeometryResult(
                            applied = false,
                            confidence = verticalEstimate.confidence,
                            dominantLineCount = verticalEstimate.supportCount,
                            messagePt = "Linhas verticais convergentes insuficientes (${(verticalEstimate.confidence * 100).toInt()}%). Experimente a Geometria guiada."
                        )
                    } else {
                        val vPersp = verticalEstimate.correctionValue.coerceIn(-35f, 35f)
                        AutoGeometryResult(
                            applied = true,
                            verticalPerspective = vPersp,
                            confidence = verticalEstimate.confidence,
                            dominantLineCount = verticalEstimate.supportCount,
                            messagePt = String.format(
                                "Perspectiva vertical ajustada (%+.1f, confiança %d%%).",
                                vPersp, (verticalEstimate.confidence * 100).toInt()
                            )
                        )
                    }
                }

                AutoGeometryMode.HORIZONTAL -> {
                    if (horizontalEstimate.confidence < MIN_CONFIDENCE) {
                        AutoGeometryResult(
                            applied = false,
                            confidence = horizontalEstimate.confidence,
                            dominantLineCount = horizontalEstimate.supportCount,
                            messagePt = "Linhas horizontais convergentes insuficientes (${(horizontalEstimate.confidence * 100).toInt()}%)."
                        )
                    } else {
                        val hPersp = horizontalEstimate.correctionValue.coerceIn(-35f, 35f)
                        AutoGeometryResult(
                            applied = true,
                            horizontalPerspective = hPersp,
                            confidence = horizontalEstimate.confidence,
                            dominantLineCount = horizontalEstimate.supportCount,
                            messagePt = String.format(
                                "Perspectiva horizontal ajustada (%+.1f, confiança %d%%).",
                                hPersp, (horizontalEstimate.confidence * 100).toInt()
                            )
                        )
                    }
                }

                AutoGeometryMode.FULL -> {
                    val useRoll = horizonEstimate.confidence >= MIN_CONFIDENCE
                    val useVert = verticalEstimate.confidence >= MIN_CONFIDENCE
                    val useHoriz = horizontalEstimate.confidence >= MIN_CONFIDENCE
                    if (!useRoll && !useVert && !useHoriz) {
                        AutoGeometryResult(
                            applied = false,
                            confidence = maxOf(horizonEstimate.confidence, verticalEstimate.confidence, horizontalEstimate.confidence),
                            dominantLineCount = horizonEstimate.supportCount + verticalEstimate.supportCount,
                            messagePt = "Cena sem referências arquitetônicas ou horizonte claros para correção automática. Use a Geometria guiada."
                        )
                    } else {
                        val deg = if (useRoll) (-horizonEstimate.angleDeg).coerceIn(-12f, 12f) else 0f
                        val vp = if (useVert) verticalEstimate.correctionValue.coerceIn(-32f, 32f) else 0f
                        val hp = if (useHoriz) horizontalEstimate.correctionValue.coerceIn(-28f, 28f) else 0f
                        val conf = listOfNotNull(
                            horizonEstimate.confidence.takeIf { useRoll },
                            verticalEstimate.confidence.takeIf { useVert },
                            horizontalEstimate.confidence.takeIf { useHoriz }
                        ).average().toFloat()
                        AutoGeometryResult(
                            applied = true,
                            straightenDegrees = deg,
                            verticalPerspective = vp,
                            horizontalPerspective = hp,
                            confidence = conf,
                            dominantLineCount = horizonEstimate.supportCount + verticalEstimate.supportCount + horizontalEstimate.supportCount,
                            messagePt = String.format(
                                "Geometria automática aplicada: inclinação %.1f°, vertical %+.1f, horizontal %+.1f (confiança %d%%).",
                                deg, vp, hp, (conf * 100).toInt()
                            )
                        )
                    }
                }
            }
        } finally {
            if (work !== bitmap && !work.isRecycled) work.recycle()
        }
    }

    private data class AngleEstimate(
        val angleDeg: Float,
        val confidence: Float,
        val supportCount: Int
    )

    private data class ConvergenceEstimate(
        val correctionValue: Float,
        val confidence: Float,
        val supportCount: Int
    )

    private fun extractSmoothedLuminance(bitmap: Bitmap): FloatArray {
        val w = bitmap.width
        val h = bitmap.height
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        val raw = FloatArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            raw[i] = 0.2126f * (((c ushr 16) and 0xFF) / 255f) +
                0.7152f * (((c ushr 8) and 0xFF) / 255f) +
                0.0722f * ((c and 0xFF) / 255f)
        }
        // Separable 3-tap Gaussian [1, 2, 1]/4 to suppress pixel noise before Sobel
        val tmp = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            tmp[row] = raw[row]
            tmp[row + w - 1] = raw[row + w - 1]
            for (x in 1 until w - 1) {
                tmp[row + x] = 0.25f * raw[row + x - 1] + 0.5f * raw[row + x] + 0.25f * raw[row + x + 1]
            }
        }
        val out = FloatArray(w * h)
        for (x in 0 until w) {
            out[x] = tmp[x]
            out[(h - 1) * w + x] = tmp[(h - 1) * w + x]
        }
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 0 until w) {
                out[row + x] = 0.25f * tmp[(y - 1) * w + x] + 0.5f * tmp[row + x] + 0.25f * tmp[(y + 1) * w + x]
            }
        }
        return out
    }

    private fun extractNmsEdges(luma: FloatArray, w: Int, h: Int): List<EdgeVote> {
        val gx = FloatArray(w * h)
        val gy = FloatArray(w * h)
        val mag = FloatArray(w * h)
        var maxMag = 0f
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val dx = -luma[(y - 1) * w + (x - 1)] + luma[(y - 1) * w + (x + 1)] -
                    2f * luma[row + (x - 1)] + 2f * luma[row + (x + 1)] -
                    luma[(y + 1) * w + (x - 1)] + luma[(y + 1) * w + (x + 1)]
                val dy = -luma[(y - 1) * w + (x - 1)] - 2f * luma[(y - 1) * w + x] - luma[(y - 1) * w + (x + 1)] +
                    luma[(y + 1) * w + (x - 1)] + 2f * luma[(y + 1) * w + x] + luma[(y + 1) * w + (x + 1)]
                val m = hypot(dx, dy)
                gx[row + x] = dx
                gy[row + x] = dy
                mag[row + x] = m
                if (m > maxMag) maxMag = m
            }
        }
        val thresh = max(0.14f, maxMag * 0.16f)
        val votes = ArrayList<EdgeVote>(w * 4)
        val invHalfW = 2f / w.coerceAtLeast(1)
        val invHalfH = 2f / h.coerceAtLeast(1)

        for (y in 2 until h - 2) {
            val row = y * w
            for (x in 2 until w - 2) {
                val m = mag[row + x]
                if (m < thresh) continue
                val dx = gx[row + x]
                val dy = gy[row + x]
                // 4-direction Non-Maximum Suppression along gradient direction
                val gradDeg = ((atan2(dy.toDouble(), dx.toDouble()) * 180.0 / PI) + 180.0) % 180.0
                val (m1, m2) = when {
                    gradDeg < 22.5 || gradDeg >= 157.5 -> mag[row + x - 1] to mag[row + x + 1]
                    gradDeg < 67.5 -> mag[(y - 1) * w + (x - 1)] to mag[(y + 1) * w + (x + 1)]
                    gradDeg < 112.5 -> mag[(y - 1) * w + x] to mag[(y + 1) * w + x]
                    else -> mag[(y - 1) * w + (x + 1)] to mag[(y + 1) * w + (x - 1)]
                }
                if (m < m1 || m < m2) continue

                // Edge tangent angle is perpendicular to gradient: (-dy, dx)
                var lineDeg = (atan2(dx.toDouble(), (-dy).toDouble()) * 180.0 / PI).toFloat()
                while (lineDeg > 90f) lineDeg -= 180f
                while (lineDeg < -90f) lineDeg += 180f

                votes.add(
                    EdgeVote(
                        xNorm = x * invHalfW - 1f,
                        yNorm = y * invHalfH - 1f,
                        lineAngleDeg = lineDeg,
                        strength = m
                    )
                )
            }
        }
        return votes
    }

    /**
     * Estimates horizon tilt in [-14°, +14°] using a fine 0.25°-binned Hough orientation histogram
     * over near-horizontal edge pixels, verified for peak sharpness (peak-to-mean ratio).
     */
    private fun estimateHorizonRoll(edges: List<EdgeVote>): AngleEstimate {
        // Bins from -15° to +15° at 0.25° resolution (121 bins)
        val binCount = 121
        val hist = FloatArray(binCount)
        var totalNearHorizWeight = 0f
        var nearHorizCount = 0
        for (e in edges) {
            if (abs(e.lineAngleDeg) <= 15f) {
                val binF = (e.lineAngleDeg + 15f) * 4f
                val b0 = binF.toInt().coerceIn(0, binCount - 1)
                val frac = (binF - b0).coerceIn(0f, 1f)
                hist[b0] += e.strength * (1f - frac)
                if (b0 + 1 < binCount) hist[b0 + 1] += e.strength * frac
                totalNearHorizWeight += e.strength
                nearHorizCount++
            }
        }
        if (nearHorizCount < 35 || totalNearHorizWeight <= 1e-3f) {
            return AngleEstimate(0f, 0f, nearHorizCount)
        }
        // Smooth histogram with [1, 2, 1]
        val smooth = FloatArray(binCount)
        for (i in 0 until binCount) {
            val l = if (i > 0) hist[i - 1] else hist[i]
            val r = if (i < binCount - 1) hist[i + 1] else hist[i]
            smooth[i] = 0.25f * l + 0.5f * hist[i] + 0.25f * r
        }
        var peakBin = 0
        var peakVal = -1f
        for (i in 0 until binCount) {
            if (smooth[i] > peakVal) {
                peakVal = smooth[i]
                peakBin = i
            }
        }
        // Weighted centroid within ±1.5° of peak
        var sumAngle = 0.0
        var sumWeight = 0.0
        for (i in (peakBin - 6).coerceAtLeast(0)..(peakBin + 6).coerceAtMost(binCount - 1)) {
            val ang = i * 0.25 - 15.0
            sumAngle += ang * smooth[i]
            sumWeight += smooth[i]
        }
        val bestAngle = if (sumWeight > 1e-5) (sumAngle / sumWeight).toFloat() else 0f
        val peakConcentration = (sumWeight / totalNearHorizWeight).toFloat().coerceIn(0f, 1f)
        val coverage = (nearHorizCount / 140f).coerceIn(0f, 1f)
        val confidence = (0.65f * peakConcentration + 0.35f * coverage).coerceIn(0f, 1f)
        return AngleEstimate(bestAngle, confidence, nearHorizCount)
    }

    /**
     * Estimates vertical keystoning by fitting `tiltFromVerticalDeg ≈ slope * xNorm + offset`
     * over near-vertical edge pixels on the left (`xNorm < -0.15`) and right (`xNorm > +0.15`)
     * halves of the frame.
     *
     * When a building tilts backward (camera pitched up), left verticals lean right (`+tilt`)
     * and right verticals lean left (`-tilt`), yielding a negative `slope` (`dTilt/dx < 0`).
     */
    private fun estimateVerticalConvergence(edges: List<EdgeVote>): ConvergenceEstimate {
        var leftSum = 0.0
        var leftW = 0.0
        var leftCnt = 0
        var rightSum = 0.0
        var rightW = 0.0
        var rightCnt = 0
        var sumXX = 0.0
        var sumXY = 0.0
        var sumX = 0.0
        var sumY = 0.0
        var sumW = 0.0

        for (e in edges) {
            // Deviation from vertical (+/-90°): positive means top tilts right (dx/dy > 0)
            val devFromVert = if (e.lineAngleDeg >= 0f) 90f - e.lineAngleDeg else -(90f + e.lineAngleDeg)
            if (abs(devFromVert) > 22f) continue
            val w = e.strength.toDouble()
            val x = e.xNorm.toDouble()
            sumW += w
            sumX += w * x
            sumY += w * devFromVert
            sumXX += w * x * x
            sumXY += w * x * devFromVert
            if (e.xNorm < -0.12f) {
                leftSum += w * devFromVert
                leftW += w
                leftCnt++
            } else if (e.xNorm > 0.12f) {
                rightSum += w * devFromVert
                rightW += w
                rightCnt++
            }
        }
        val totalCnt = leftCnt + rightCnt
        if (leftCnt < 18 || rightCnt < 18 || sumW < 1e-4) {
            return ConvergenceEstimate(0f, 0f, totalCnt)
        }
        val meanX = sumX / sumW
        val meanY = sumY / sumW
        val varX = sumXX / sumW - meanX * meanX
        if (varX < 0.04) return ConvergenceEstimate(0f, 0f, totalCnt)
        val slope = (sumXY / sumW - meanX * meanY) / varX // deg per unit xNorm

        // Check consistency (R^2 proxy from residual variance)
        var residSq = 0.0
        var totalSq = 0.0
        for (e in edges) {
            val devFromVert = if (e.lineAngleDeg >= 0f) 90f - e.lineAngleDeg else -(90f + e.lineAngleDeg)
            if (abs(devFromVert) > 22f) continue
            val pred = meanY + slope * (e.xNorm - meanX)
            val diff = devFromVert - pred
            residSq += e.strength * diff * diff
            totalSq += e.strength * (devFromVert - meanY) * (devFromVert - meanY)
        }
        val rmsResidDeg = kotlin.math.sqrt(residSq / sumW).toFloat()
        val tightness = (1f - (rmsResidDeg / 9.5f)).coerceIn(0f, 1f)
        val balance = (min(leftCnt, rightCnt).toFloat() / 60f).coerceIn(0f, 1f)
        val confidence = (0.60f * tightness + 0.40f * balance).coerceIn(0f, 1f)

        // Convert slope (deg/unit-x) to verticalPerspective slider value (-45..+45)
        // Calibration matches PerspectiveCorrectionEngine.buildCameraTiltHomography (virtualFocal=2.2, 0.55 deg/unit)
        val sliderVal = (slope * 2.15).toFloat().coerceIn(-35f, 35f)
        return ConvergenceEstimate(sliderVal, confidence, totalCnt)
    }

    /**
     * Estimates horizontal perspective convergence by comparing horizontal edge slopes between
     * top (`yNorm < -0.12`) and bottom (`yNorm > +0.12`) bands of the image.
     */
    private fun estimateHorizontalConvergence(edges: List<EdgeVote>): ConvergenceEstimate {
        var topCnt = 0
        var botCnt = 0
        var sumYY = 0.0
        var sumYA = 0.0
        var sumY = 0.0
        var sumA = 0.0
        var sumW = 0.0

        for (e in edges) {
            if (abs(e.lineAngleDeg) > 22f) continue
            val w = e.strength.toDouble()
            val y = e.yNorm.toDouble()
            val a = e.lineAngleDeg.toDouble()
            sumW += w
            sumY += w * y
            sumA += w * a
            sumYY += w * y * y
            sumYA += w * y * a
            if (e.yNorm < -0.12f) topCnt++ else if (e.yNorm > 0.12f) botCnt++
        }
        val totalCnt = topCnt + botCnt
        if (topCnt < 18 || botCnt < 18 || sumW < 1e-4) {
            return ConvergenceEstimate(0f, 0f, totalCnt)
        }
        val meanY = sumY / sumW
        val meanA = sumA / sumW
        val varY = sumYY / sumW - meanY * meanY
        if (varY < 0.04) return ConvergenceEstimate(0f, 0f, totalCnt)
        val slope = (sumYA / sumW - meanY * meanA) / varY

        var residSq = 0.0
        for (e in edges) {
            if (abs(e.lineAngleDeg) > 22f) continue
            val pred = meanA + slope * (e.yNorm - meanY)
            val diff = e.lineAngleDeg - pred
            residSq += e.strength * diff * diff
        }
        val rmsResidDeg = kotlin.math.sqrt(residSq / sumW).toFloat()
        val tightness = (1f - (rmsResidDeg / 9.5f)).coerceIn(0f, 1f)
        val balance = (min(topCnt, botCnt).toFloat() / 60f).coerceIn(0f, 1f)
        val confidence = (0.60f * tightness + 0.40f * balance).coerceIn(0f, 1f)

        val sliderVal = (-slope * 2.15).toFloat().coerceIn(-35f, 35f)
        return ConvergenceEstimate(sliderVal, confidence, totalCnt)
    }
}
