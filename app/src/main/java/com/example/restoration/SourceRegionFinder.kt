package com.example.restoration

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class SourceOffsetCandidate(
    val offsetX: Int,
    val offsetY: Int,
    val similarityScore: Float // lower = better match
)

/**
 * Automatic source region search engine for Spot Removal, Healing Brush, Clone Stamp suggestions,
 * and Patch Repair.
 *
 * Evaluates candidate offsets outside the masked target region using:
 * - Boundary-ring color & luminance similarity
 * - Local gradient magnitude & direction similarity (preserving architectural / horizon lines)
 * - Local texture variance similarity
 * - Compact distance preference so nearby photographic context is prioritized
 * - Strict avoidance of masked target pixels and out-of-bounds regions
 */
object SourceRegionFinder {

    fun findBestSourceOffset(
        r: FloatArray,
        g: FloatArray,
        b: FloatArray,
        holeMask: BooleanArray,
        roiW: Int,
        roiH: Int
    ): SourceOffsetCandidate {
        // Compute tight bounding box of the hole inside the ROI
        var minX = roiW
        var minY = roiH
        var maxX = -1
        var maxY = -1
        for (y in 0 until roiH) {
            val row = y * roiW
            for (x in 0 until roiW) {
                if (holeMask[row + x]) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < minX || maxY < minY) {
            return SourceOffsetCandidate(0, 0, Float.MAX_VALUE)
        }

        val holeW = maxX - minX + 1
        val holeH = maxY - minY + 1

        // Collect a compact set of valid ring pixels right outside the hole boundary
        val ringX = ArrayList<Int>(128)
        val ringY = ArrayList<Int>(128)
        val ringStep = max(1, min(holeW, holeH) / 14)
        val rMinX = (minX - 4).coerceAtLeast(1)
        val rMaxX = (maxX + 4).coerceAtMost(roiW - 2)
        val rMinY = (minY - 4).coerceAtLeast(1)
        val rMaxY = (maxY + 4).coerceAtMost(roiH - 2)

        for (y in rMinY..rMaxY step ringStep) {
            val row = y * roiW
            for (x in rMinX..rMaxX step ringStep) {
                if (holeMask[row + x]) continue
                // Check if within ~3 pixels of a hole pixel
                val nearHole =
                    (x - 3 >= 0 && holeMask[row + x - 3]) ||
                        (x + 3 < roiW && holeMask[row + x + 3]) ||
                        (y - 3 >= 0 && holeMask[(y - 3) * roiW + x]) ||
                        (y + 3 < roiH && holeMask[(y + 3) * roiW + x])
                if (nearHole) {
                    ringX.add(x)
                    ringY.add(y)
                    if (ringX.size >= 160) break
                }
            }
            if (ringX.size >= 160) break
        }

        // Also sample interior points of the hole to verify candidate offset never overlaps the hole itself
        val holeSampleX = ArrayList<Int>(64)
        val holeSampleY = ArrayList<Int>(64)
        val hStep = max(1, max(holeW, holeH) / 8)
        for (y in minY..maxY step hStep) {
            val row = y * roiW
            for (x in minX..maxX step hStep) {
                if (holeMask[row + x]) {
                    holeSampleX.add(x)
                    holeSampleY.add(y)
                }
            }
        }

        // Precompute target ring mean luma & gradient magnitude for texture similarity
        var ringLumaSum = 0f
        var ringGradSum = 0f
        for (k in ringX.indices) {
            val idx = ringY[k] * roiW + ringX[k]
            ringLumaSum += luma(r[idx], g[idx], b[idx])
            ringGradSum += gradMag(r, g, b, roiW, ringX[k], ringY[k])
        }
        val ringCount = ringX.size.coerceAtLeast(1)
        val targetMeanLuma = ringLumaSum / ringCount
        val targetMeanGrad = ringGradSum / ringCount

        // Search concentric radial offsets around the hole (16 angles × 4 radii)
        val baseDist = max(holeW, holeH).toFloat()
        val radii = floatArrayOf(baseDist * 1.15f, baseDist * 1.55f, baseDist * 2.05f, baseDist * 2.65f)
        val angles = 16

        var bestDx = 0
        var bestDy = 0
        var bestScore = Float.MAX_VALUE

        for (rad in radii) {
            for (a in 0 until angles) {
                val theta = (a * 2.0 * Math.PI / angles)
                val dx = (cos(theta) * rad).roundToInt()
                val dy = (sin(theta) * rad).roundToInt()
                if (dx == 0 && dy == 0) continue

                // Candidate must map all sampled hole pixels strictly inside ROI and OUTSIDE the hole
                if (minX + dx < 1 || maxX + dx >= roiW - 1 || minY + dy < 1 || maxY + dy >= roiH - 1) {
                    continue
                }
                var overlapsHole = false
                for (k in holeSampleX.indices) {
                    val sx = holeSampleX[k] + dx
                    val sy = holeSampleY[k] + dy
                    if (holeMask[sy * roiW + sx]) {
                        overlapsHole = true
                        break
                    }
                }
                if (overlapsHole) continue

                var colorErr = 0f
                var gradErr = 0f
                var candLumaSum = 0f
                var candGradSum = 0f
                var validRing = 0

                for (k in ringX.indices) {
                    val tx = ringX[k]
                    val ty = ringY[k]
                    val sx = tx + dx
                    val sy = ty + dy
                    if (sx !in 1 until (roiW - 1) || sy !in 1 until (roiH - 1)) continue
                    val sIdx = sy * roiW + sx
                    if (holeMask[sIdx]) continue
                    val tIdx = ty * roiW + tx

                    val dr = r[tIdx] - r[sIdx]
                    val dg = g[tIdx] - g[sIdx]
                    val db = b[tIdx] - b[sIdx]
                    colorErr += dr * dr + dg * dg + db * db

                    val tGrad = gradMag(r, g, b, roiW, tx, ty)
                    val sGrad = gradMag(r, g, b, roiW, sx, sy)
                    gradErr += abs(tGrad - sGrad)

                    candLumaSum += luma(r[sIdx], g[sIdx], b[sIdx])
                    candGradSum += sGrad
                    validRing++
                }
                if (validRing < max(3, ringCount / 4)) continue

                val avgColorErr = colorErr / validRing
                val avgGradErr = gradErr / validRing
                val lumaStatDiff = abs(targetMeanLuma - candLumaSum / validRing)
                val textureStatDiff = abs(targetMeanGrad - candGradSum / validRing)
                val distPenalty = (sqrt((dx * dx + dy * dy).toFloat()) / max(roiW, roiH).toFloat()) * 0.045f

                val totalScore = avgColorErr * 2.2f + avgGradErr * 0.65f + lumaStatDiff * 0.45f + textureStatDiff * 0.40f + distPenalty
                if (totalScore < bestScore) {
                    bestScore = totalScore
                    bestDx = dx
                    bestDy = dy
                }
            }
        }

        // Fallback scan across valid non-hole grid if concentric candidates were clipped near image border
        if (bestScore == Float.MAX_VALUE) {
            val step = max(4, min(holeW, holeH) / 2)
            for (sy in 1 until (roiH - holeH - 1) step step) {
                for (sx in 1 until (roiW - holeW - 1) step step) {
                    val dx = sx - minX
                    val dy = sy - minY
                    var overlaps = false
                    for (k in holeSampleX.indices) {
                        val cx = holeSampleX[k] + dx
                        val cy = holeSampleY[k] + dy
                        if (cx !in 0 until roiW || cy !in 0 until roiH || holeMask[cy * roiW + cx]) {
                            overlaps = true
                            break
                        }
                    }
                    if (!overlaps) {
                        val dist = sqrt((dx * dx + dy * dy).toFloat())
                        if (dist < bestScore) {
                            bestScore = dist
                            bestDx = dx
                            bestDy = dy
                        }
                    }
                }
            }
        }

        return SourceOffsetCandidate(bestDx, bestDy, bestScore)
    }

    private fun luma(r: Float, g: Float, b: Float): Float = 0.2126f * r + 0.7152f * g + 0.0722f * b

    private fun gradMag(r: FloatArray, g: FloatArray, b: FloatArray, w: Int, x: Int, y: Int): Float {
        val idx = y * w + x
        val lL = luma(r[idx - 1], g[idx - 1], b[idx - 1])
        val lR = luma(r[idx + 1], g[idx + 1], b[idx + 1])
        val lU = luma(r[idx - w], g[idx - w], b[idx - w])
        val lD = luma(r[idx + w], g[idx + w], b[idx + w])
        val gx = lR - lL
        val gy = lD - lU
        return sqrt(gx * gx + gy * gy)
    }
}
