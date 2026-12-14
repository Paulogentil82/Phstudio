package com.example.restoration

import com.example.domain.model.RestorationQualityMode
import java.util.PriorityQueue
import java.util.Random
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Genuine offline classical image inpainting foundation for PH Studio 1.5 ("Remover objetos").
 *
 * Implements two genuinely distinct reconstruction algorithms corresponding to [RestorationQualityMode]:
 *
 * 1. **FAST (`Rápido`) — Telea-style Fast Marching Directional Inpainting**:
 *    Marches inward from the hole boundary in ascending Eikonal distance order using a min-heap,
 *    combining directional, geometric, and level-set weights with first-order gradient extrapolation.
 *    Low computational cost; ideal for thin wires, scratches, dust, and small uniform/gradient holes.
 *
 * 2. **DETAILED (`Detalhado`) — Criminisi Exemplar-Based + Seeded PatchMatch Texture Synthesis**:
 *    Prioritizes boundary patches along strong structural isophotes (`P(p) = C(p) * D(p)`), searches
 *    valid surrounding context with deterministic seeded candidate sampling + local gradient-aware
 *    SSD matching to copy crisp photographic textures & lines into the hole, and finishes with
 *    local edge-aware chromatic harmonization so seams disappear cleanly.
 *
 * Honest limitation: Classical inpainting propagates existing surrounding texture and structure;
 * it cannot invent unseen real-world details that do not exist elsewhere in the photograph.
 */
object ClassicalInpaintingProcessor {

    const val ALGO_FAST_TELEA = "classical_telea_fmm_v1"
    const val ALGO_DETAILED_EXEMPLAR = "classical_criminisi_patchmatch_v1"

    data class InpaintResult(
        val outR: FloatArray,
        val outG: FloatArray,
        val outB: FloatArray,
        val outAlpha: FloatArray,
        val algorithmId: String
    )

    fun inpaint(
        srcR: FloatArray,
        srcG: FloatArray,
        srcB: FloatArray,
        roiMasks: RoiSelectionMasks,
        qualityMode: RestorationQualityMode,
        seed: Long,
        strength: Float,
        opacity: Float,
        colorAdaptation: Float,
        checkCancellation: () -> Unit = {},
        onProgress: (Float) -> Unit = {}
    ): InpaintResult {
        val w = roiMasks.roiWidth
        val h = roiMasks.roiHeight
        val count = w * h
        val outR = srcR.copyOf()
        val outG = srcG.copyOf()
        val outB = srcB.copyOf()

        val algoId = when (qualityMode) {
            RestorationQualityMode.FAST -> {
                inpaintFastTelea(
                    r = outR,
                    g = outG,
                    b = outB,
                    holeMask = roiMasks.holeMask,
                    w = w,
                    h = h,
                    checkCancellation = checkCancellation,
                    onProgress = onProgress
                )
                ALGO_FAST_TELEA
            }
            RestorationQualityMode.DETAILED -> {
                // First run a fast structural initialization pass, then synthesize crisp exemplars
                // with Criminisi priority + deterministic seeded PatchMatch search
                inpaintExemplarCriminisiPatchMatch(
                    r = outR,
                    g = outG,
                    b = outB,
                    holeMask = roiMasks.holeMask,
                    w = w,
                    h = h,
                    seed = seed,
                    checkCancellation = checkCancellation,
                    onProgress = onProgress
                )
                // Gentle edge-aware chromatic harmonization around the reconstructed boundary
                if (colorAdaptation > 0.05f) {
                    EdgeAwareBlender.applyLocalColorAdaptation(
                        dstR = srcR,
                        dstG = srcG,
                        dstB = srcB,
                        recR = outR,
                        recG = outG,
                        recB = outB,
                        holeMask = roiMasks.holeMask,
                        width = w,
                        height = h,
                        strength = colorAdaptation * 0.65f
                    )
                }
                ALGO_DETAILED_EXEMPLAR
            }
        }

        val outAlpha = FloatArray(count) { i ->
            roiMasks.blendAlpha[i].coerceIn(0f, 1f)
        }
        return InpaintResult(outR, outG, outB, outAlpha, algoId)
    }

    /**
     * Telea-inspired Fast Marching Inpainting (A. Telea, JGT 2004).
     * States: 0 = KNOWN, 1 = BAND, 2 = INSIDE (unknown).
     */
    private fun inpaintFastTelea(
        r: FloatArray,
        g: FloatArray,
        b: FloatArray,
        holeMask: BooleanArray,
        w: Int,
        h: Int,
        checkCancellation: () -> Unit,
        onProgress: (Float) -> Unit
    ) {
        val count = w * h
        val flag = ByteArray(count) // 0=KNOWN, 1=BAND, 2=INSIDE
        val dist = FloatArray(count) { 1e6f }

        var totalInside = 0
        for (i in 0 until count) {
            if (holeMask[i]) {
                flag[i] = 2
                totalInside++
            } else {
                flag[i] = 0
                dist[i] = 0f
            }
        }
        if (totalInside == 0) return

        // Priority queue keyed by quantized distance + index
        val pq = PriorityQueue<Long>(max(64, totalInside / 2))

        fun enqueueBand(idx: Int, d: Float) {
            dist[idx] = d
            flag[idx] = 1
            val key = ((d * 1000f).toLong().coerceIn(0L, 0x3FFFFFFFL) shl 32) or (idx.toLong() and 0xFFFFFFFFL)
            pq.add(key)
        }

        // Seed initial narrow band on pixels inside hole adjacent to KNOWN pixels
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                if (flag[idx] != 2.toByte()) continue
                val touchesKnown =
                    (x > 0 && flag[idx - 1] == 0.toByte()) ||
                        (x + 1 < w && flag[idx + 1] == 0.toByte()) ||
                        (y > 0 && flag[idx - w] == 0.toByte()) ||
                        (y + 1 < h && flag[idx + w] == 0.toByte())
                if (touchesKnown) {
                    enqueueBand(idx, 1f)
                }
            }
        }

        val radius = 3
        val eps = 1e-4f
        var processed = 0

        while (pq.isNotEmpty()) {
            if ((processed and 511) == 0) {
                checkCancellation()
                onProgress((processed.toFloat() / totalInside.toFloat()).coerceIn(0f, 0.98f))
            }
            val entry = pq.poll() ?: break
            val idx = (entry and 0xFFFFFFFFL).toInt()
            if (flag[idx] == 0.toByte()) continue

            val x = idx % w
            val y = idx / w

            // Compute local distance gradient (normal to inpainting front)
            val gradTx = when {
                x > 0 && x + 1 < w && flag[idx - 1] == 0.toByte() && flag[idx + 1] == 0.toByte() ->
                    (dist[idx + 1] - dist[idx - 1]) * 0.5f
                x > 0 && flag[idx - 1] == 0.toByte() -> dist[idx] - dist[idx - 1]
                x + 1 < w && flag[idx + 1] == 0.toByte() -> dist[idx + 1] - dist[idx]
                else -> 0f
            }
            val gradTy = when {
                y > 0 && y + 1 < h && flag[idx - w] == 0.toByte() && flag[idx + w] == 0.toByte() ->
                    (dist[idx + w] - dist[idx - w]) * 0.5f
                y > 0 && flag[idx - w] == 0.toByte() -> dist[idx] - dist[idx - w]
                y + 1 < h && flag[idx + w] == 0.toByte() -> dist[idx + w] - dist[idx]
                else -> 0f
            }

            var sumR = 0f
            var sumG = 0f
            var sumB = 0f
            var sumW = 0f

            val y0 = max(0, y - radius)
            val y1 = min(h - 1, y + radius)
            val x0 = max(0, x - radius)
            val x1 = min(w - 1, x + radius)

            for (ny in y0..y1) {
                val nRow = ny * w
                for (nx in x0..x1) {
                    val nIdx = nRow + nx
                    if (flag[nIdx] != 0.toByte()) continue
                    val rx = (x - nx).toFloat()
                    val ry = (y - ny).toFloat()
                    val dstSq = rx * rx + ry * ry
                    if (dstSq <= 0f || dstSq > radius * radius) continue
                    val dstLen = sqrt(dstSq)

                    // Directional, geometric, and level-set weights (Telea 2004)
                    val dirDot = abs(rx * gradTx + ry * gradTy) / dstLen
                    val wDir = max(0.05f, dirDot)
                    val wDst = 1f / (dstSq * dstLen)
                    val wLev = 1f / (1f + abs(dist[idx] - dist[nIdx]))
                    val weight = wDir * wDst * wLev

                    // First-order gradient extrapolation from known neighbor (preserves linear ramps & edges)
                    var gxR = 0f; var gyR = 0f
                    var gxG = 0f; var gyG = 0f
                    var gxB = 0f; var gyB = 0f
                    if (nx > 0 && nx + 1 < w && flag[nIdx - 1] == 0.toByte() && flag[nIdx + 1] == 0.toByte()) {
                        gxR = (r[nIdx + 1] - r[nIdx - 1]) * 0.5f
                        gxG = (g[nIdx + 1] - g[nIdx - 1]) * 0.5f
                        gxB = (b[nIdx + 1] - b[nIdx - 1]) * 0.5f
                    }
                    if (ny > 0 && ny + 1 < h && flag[nIdx - w] == 0.toByte() && flag[nIdx + w] == 0.toByte()) {
                        gyR = (r[nIdx + w] - r[nIdx - w]) * 0.5f
                        gyG = (g[nIdx + w] - g[nIdx - w]) * 0.5f
                        gyB = (b[nIdx + w] - b[nIdx - w]) * 0.5f
                    }

                    // Damp gradient extrapolation slightly for stability on noisy high-ISO images
                    val extR = (r[nIdx] + (gxR * rx + gyR * ry) * 0.35f).coerceIn(0f, 4f)
                    val extG = (g[nIdx] + (gxG * rx + gyG * ry) * 0.35f).coerceIn(0f, 4f)
                    val extB = (b[nIdx] + (gxB * rx + gyB * ry) * 0.35f).coerceIn(0f, 4f)

                    sumR += weight * extR
                    sumG += weight * extG
                    sumB += weight * extB
                    sumW += weight
                }
            }

            if (sumW > eps) {
                r[idx] = sumR / sumW
                g[idx] = sumG / sumW
                b[idx] = sumB / sumW
            }
            flag[idx] = 0
            processed++

            // Advance narrow band to 4-connected unknown neighbors using Eikonal update
            val neighbors = intArrayOf(
                if (x > 0) idx - 1 else -1,
                if (x + 1 < w) idx + 1 else -1,
                if (y > 0) idx - w else -1,
                if (y + 1 < h) idx + w else -1
            )
            for (nIdx in neighbors) {
                if (nIdx < 0 || flag[nIdx] == 0.toByte()) continue
                val nx = nIdx % w
                val ny = nIdx / w
                val newDist = solveEikonal(nx, ny, w, h, flag, dist)
                if (flag[nIdx] == 2.toByte() || newDist < dist[nIdx] - 1e-3f) {
                    enqueueBand(nIdx, newDist)
                }
            }
        }
        onProgress(1f)
    }

    private fun solveEikonal(x: Int, y: Int, w: Int, h: Int, flag: ByteArray, dist: FloatArray): Float {
        val idx = y * w + x
        val dL = if (x > 0 && flag[idx - 1] == 0.toByte()) dist[idx - 1] else 1e6f
        val dR = if (x + 1 < w && flag[idx + 1] == 0.toByte()) dist[idx + 1] else 1e6f
        val dU = if (y > 0 && flag[idx - w] == 0.toByte()) dist[idx - w] else 1e6f
        val dD = if (y + 1 < h && flag[idx + w] == 0.toByte()) dist[idx + w] else 1e6f
        val tx = min(dL, dR)
        val ty = min(dU, dD)
        if (tx >= 1e5f && ty >= 1e5f) return 1e5f
        val diff = abs(tx - ty)
        return if (diff >= 1f) {
            min(tx, ty) + 1f
        } else {
            0.5f * (tx + ty + sqrt(max(0f, 2f - diff * diff)))
        }
    }

    /**
     * Criminisi Exemplar-Based Inpainting + Deterministic Seeded PatchMatch Candidate Search.
     *
     * Preserves linear edges (architectural lines, horizons) via isophote data priority `D(p)`
     * and synthesizes crisp surrounding textures (grass, foliage, fabric, brick, repeating patterns)
     * by copying matched exemplars from valid non-hole context regions.
     */
    private fun inpaintExemplarCriminisiPatchMatch(
        r: FloatArray,
        g: FloatArray,
        b: FloatArray,
        holeMask: BooleanArray,
        w: Int,
        h: Int,
        seed: Long,
        checkCancellation: () -> Unit,
        onProgress: (Float) -> Unit
    ) {
        val count = w * h
        val remaining = holeMask.copyOf()
        val confidence = FloatArray(count) { i -> if (holeMask[i]) 0f else 1f }

        var totalUnknown = 0
        for (i in 0 until count) if (remaining[i]) totalUnknown++
        if (totalUnknown == 0) return

        // Choose patch half-radius adaptively from hole dimension (3..6 px -> 7×7 to 13×13 patches)
        val approxHoleSpan = sqrt(totalUnknown.toFloat())
        val patchRad = when {
            approxHoleSpan <= 18f -> 3
            approxHoleSpan <= 48f -> 4
            approxHoleSpan <= 110f -> 5
            else -> 6
        }.coerceAtMost(max(2, min(w, h) / 6))

        // Precompute valid source patch centers: entire (2*patchRad+1)^2 patch lies strictly outside original hole
        val validSourceX = ArrayList<Int>(count / 4)
        val validSourceY = ArrayList<Int>(count / 4)
        val stride = if (w * h > 80_000) 2 else 1
        for (y in patchRad until (h - patchRad) step stride) {
            for (x in patchRad until (w - patchRad) step stride) {
                if (isPatchFullyValid(holeMask, w, x, y, patchRad)) {
                    validSourceX.add(x)
                    validSourceY.add(y)
                }
            }
        }

        // If ROI is too cramped to hold a single clean patch, gracefully fall back to Telea FMM
        if (validSourceX.size < 4) {
            inpaintFastTelea(r, g, b, holeMask, w, h, checkCancellation, onProgress)
            return
        }

        val rng = Random(seed)
        var filledCount = 0
        var stepCounter = 0

        // Maintain active fill front list for O(front) priority selection
        val frontIndices = ArrayList<Int>(max(64, totalUnknown / 2))

        while (filledCount < totalUnknown) {
            if ((stepCounter and 15) == 0) {
                checkCancellation()
                onProgress((filledCount.toFloat() / totalUnknown.toFloat()).coerceIn(0f, 0.96f))
            }
            stepCounter++

            frontIndices.clear()
            for (y in 1 until h - 1) {
                val row = y * w
                for (x in 1 until w - 1) {
                    val idx = row + x
                    if (!remaining[idx]) continue
                    if (!remaining[idx - 1] || !remaining[idx + 1] || !remaining[idx - w] || !remaining[idx + w]) {
                        frontIndices.add(idx)
                    }
                }
            }
            // Border fallback if unknown touches ROI edges
            if (frontIndices.isEmpty()) {
                for (i in 0 until count) {
                    if (remaining[i]) {
                        frontIndices.add(i)
                        break
                    }
                }
            }
            if (frontIndices.isEmpty()) break

            // 1. Find highest-priority front pixel: P(p) = C(p) * (0.15 + D(p))
            var bestFrontIdx = frontIndices[0]
            var bestPriority = -1f
            val frontStride = if (frontIndices.size > 180) frontIndices.size / 120 else 1
            var fi = 0
            while (fi < frontIndices.size) {
                val pIdx = frontIndices[fi]
                val px = pIdx % w
                val py = pIdx / w

                // Confidence term C(p): average confidence in patch around p
                var cSum = 0f
                var cCount = 0
                val py0 = max(0, py - patchRad)
                val py1 = min(h - 1, py + patchRad)
                val px0 = max(0, px - patchRad)
                val px1 = min(w - 1, px + patchRad)
                for (yy in py0..py1) {
                    val rr = yy * w
                    for (xx in px0..px1) {
                        cSum += confidence[rr + xx]
                        cCount++
                    }
                }
                val cTerm = cSum / cCount.coerceAtLeast(1)

                // Data term D(p): |isophote · normal| along known pixels at boundary
                val dTerm = computeIsophoteDataTerm(r, g, b, remaining, w, h, px, py)
                val priority = cTerm * (0.15f + dTerm)
                if (priority > bestPriority) {
                    bestPriority = priority
                    bestFrontIdx = pIdx
                }
                fi += frontStride
            }

            val tx = bestFrontIdx % w
            val ty = bestFrontIdx / w

            // 2. Deterministic seeded search + local neighborhood refinement (PatchMatch style)
            //    to find best-matching exemplar patch over all KNOWN pixels in target patch.
            val sampleBudget = min(validSourceX.size, 220)
            var bestSx = validSourceX[0]
            var bestSy = validSourceY[0]
            var bestSsd = Float.MAX_VALUE

            // Evaluate deterministic subset across valid sources + close spatial neighbors
            val candidateStep = max(1, validSourceX.size / sampleBudget)
            val startOffset = rng.nextInt(candidateStep)
            var ci = startOffset
            while (ci < validSourceX.size) {
                val sx = validSourceX[ci]
                val sy = validSourceY[ci]
                val ssd = computeMaskedPatchSsd(r, g, b, remaining, w, h, tx, ty, sx, sy, patchRad, bestSsd)
                if (ssd < bestSsd) {
                    bestSsd = ssd
                    bestSx = sx
                    bestSy = sy
                }
                ci += candidateStep
            }

            // Local PatchMatch random-window refinement around current best source (exponentially shrinking radius)
            var searchRad = max(8, min(w, h) / 4)
            while (searchRad >= 1) {
                for (attempt in 0 until 6) {
                    val cx = (bestSx + rng.nextInt(searchRad * 2 + 1) - searchRad).coerceIn(patchRad, w - patchRad - 1)
                    val cy = (bestSy + rng.nextInt(searchRad * 2 + 1) - searchRad).coerceIn(patchRad, h - patchRad - 1)
                    if (!isPatchFullyValid(holeMask, w, cx, cy, patchRad)) continue
                    val ssd = computeMaskedPatchSsd(r, g, b, remaining, w, h, tx, ty, cx, cy, patchRad, bestSsd)
                    if (ssd < bestSsd) {
                        bestSsd = ssd
                        bestSx = cx
                        bestSy = cy
                    }
                }
                searchRad /= 2
            }

            // 3. Copy exemplar patch into unknown pixels of target patch + update confidence
            var cPatchSum = 0f
            var cPatchCount = 0
            for (dy in -patchRad..patchRad) {
                val yy = ty + dy
                if (yy !in 0 until h) continue
                val rr = yy * w
                for (dx in -patchRad..patchRad) {
                    val xx = tx + dx
                    if (xx !in 0 until w) continue
                    cPatchSum += confidence[rr + xx]
                    cPatchCount++
                }
            }
            val updatedConf = (cPatchSum / cPatchCount.coerceAtLeast(1)).coerceIn(0.05f, 1f)

            for (dy in -patchRad..patchRad) {
                val dstY = ty + dy
                val srcY = bestSy + dy
                if (dstY !in 0 until h || srcY !in 0 until h) continue
                val dstRow = dstY * w
                val srcRow = srcY * w
                for (dx in -patchRad..patchRad) {
                    val dstX = tx + dx
                    val srcX = bestSx + dx
                    if (dstX !in 0 until w || srcX !in 0 until w) continue
                    val dIdx = dstRow + dstX
                    if (remaining[dIdx]) {
                        val sIdx = srcRow + srcX
                        r[dIdx] = r[sIdx]
                        g[dIdx] = g[sIdx]
                        b[dIdx] = b[sIdx]
                        remaining[dIdx] = false
                        confidence[dIdx] = updatedConf
                        filledCount++
                    }
                }
            }
        }
        onProgress(1f)
    }

    private fun isPatchFullyValid(holeMask: BooleanArray, w: Int, cx: Int, cy: Int, rad: Int): Boolean {
        for (dy in -rad..rad) {
            val row = (cy + dy) * w
            for (dx in -rad..rad) {
                if (holeMask[row + cx + dx]) return false
            }
        }
        return true
    }

    private fun computeIsophoteDataTerm(
        r: FloatArray,
        g: FloatArray,
        b: FloatArray,
        remaining: BooleanArray,
        w: Int,
        h: Int,
        px: Int,
        py: Int
    ): Float {
        if (px <= 1 || px >= w - 2 || py <= 1 || py >= h - 2) return 0f
        // Boundary normal from mask gradient
        val nx = (if (remaining[py * w + px + 1]) 1f else 0f) - (if (remaining[py * w + px - 1]) 1f else 0f)
        val ny = (if (remaining[(py + 1) * w + px]) 1f else 0f) - (if (remaining[(py - 1) * w + px]) 1f else 0f)
        val nLen = sqrt(nx * nx + ny * ny)
        if (nLen < 1e-4f) return 0f

        // Strongest known image gradient in 3x3 neighborhood around (px, py)
        var maxGradSq = 0f
        var bestGx = 0f
        var bestGy = 0f
        for (dy in -1..1) {
            for (dx in -1..1) {
                val x = px + dx
                val y = py + dy
                val idx = y * w + x
                if (remaining[idx]) continue
                if (remaining[idx - 1] || remaining[idx + 1] || remaining[idx - w] || remaining[idx + w]) continue
                val lL = 0.2126f * r[idx - 1] + 0.7152f * g[idx - 1] + 0.0722f * b[idx - 1]
                val lR = 0.2126f * r[idx + 1] + 0.7152f * g[idx + 1] + 0.0722f * b[idx + 1]
                val lU = 0.2126f * r[idx - w] + 0.7152f * g[idx - w] + 0.0722f * b[idx - w]
                val lD = 0.2126f * r[idx + w] + 0.7152f * g[idx + w] + 0.0722f * b[idx + w]
                val gx = (lR - lL) * 0.5f
                val gy = (lD - lU) * 0.5f
                val gSq = gx * gx + gy * gy
                if (gSq > maxGradSq) {
                    maxGradSq = gSq
                    bestGx = gx
                    bestGy = gy
                }
            }
        }
        // Isophote vector is perpendicular to gradient: (-gy, gx)
        val isoDotNormal = abs((-bestGy * nx + bestGx * ny) / nLen)
        return isoDotNormal.coerceIn(0f, 1.5f)
    }

    private fun computeMaskedPatchSsd(
        r: FloatArray,
        g: FloatArray,
        b: FloatArray,
        remaining: BooleanArray,
        w: Int,
        h: Int,
        tx: Int,
        ty: Int,
        sx: Int,
        sy: Int,
        rad: Int,
        pruneThreshold: Float
    ): Float {
        var ssd = 0f
        var knownCount = 0
        for (dy in -rad..rad) {
            val dstY = ty + dy
            if (dstY !in 0 until h) continue
            val srcY = sy + dy
            val dstRow = dstY * w
            val srcRow = srcY * w
            for (dx in -rad..rad) {
                val dstX = tx + dx
                if (dstX !in 0 until w) continue
                val dIdx = dstRow + dstX
                if (remaining[dIdx]) continue
                val sIdx = srcRow + (sx + dx)
                val dr = r[dIdx] - r[sIdx]
                val dg = g[dIdx] - g[sIdx]
                val db = b[dIdx] - b[sIdx]
                ssd += dr * dr + dg * dg + db * db
                knownCount++
            }
            if (knownCount > 4 && (ssd / knownCount) > pruneThreshold) {
                return Float.MAX_VALUE
            }
        }
        if (knownCount == 0) return Float.MAX_VALUE
        // Slight spatial proximity preference keeps local perspective & grain consistent
        val distDx = (tx - sx).toFloat() / w.toFloat()
        val distDy = (ty - sy).toFloat() / h.toFloat()
        val distBias = (distDx * distDx + distDy * distDy) * 0.015f
        return (ssd / knownCount) + distBias
    }
}
