package com.example.restoration

import com.example.domain.model.PhotoDamageRepairParams
import com.example.domain.model.RestorationOperation
import com.example.domain.model.RestorationQualityMode
import java.util.Random
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Implements two specialized offline restoration tools:
 *
 * 1. **PatchMatchProcessor (`Correção por área`)**:
 *    Replaces a user-selected area (freehand lasso, strokes, or AI mask) from a manual or
 *    automatically matched source region with optional seeded PatchMatch micro-alignment and
 *    Poisson gradient-domain color adaptation.
 *
 * 2. **PhotoDamageRepairProcessor (`Restaurar danos`)**:
 *    Localized restoration for scanned or aged photographs:
 *    - Impulse dust/speckle detection via local 3×3 median deviation + edge-safe median replacement
 *    - Linear scratch attenuation via directional anisotropic filter perpendicular to scratch ridge
 *    - Localized contrast & color-fade recovery strictly inside the selected mask (never alters
 *      facial geometry, identity, or pixels outside the selection).
 */
object PatchMatchProcessor {

    const val ALGO_PATCH_REPAIR_FAST = "patch_transfer_poisson_v1"
    const val ALGO_PATCH_REPAIR_DETAILED = "patchmatch_multiscale_poisson_v1"

    data class PatchRepairResult(
        val outR: FloatArray,
        val outG: FloatArray,
        val outB: FloatArray,
        val outAlpha: FloatArray,
        val resolvedSourceX: Float,
        val resolvedSourceY: Float,
        val algorithmId: String
    )

    fun processPatchRepair(
        srcR: FloatArray,
        srcG: FloatArray,
        srcB: FloatArray,
        roiMasks: RoiSelectionMasks,
        operation: RestorationOperation,
        fullWidth: Int,
        fullHeight: Int,
        roiLeft: Int,
        roiTop: Int,
        checkCancellation: () -> Unit = {}
    ): PatchRepairResult {
        val w = roiMasks.roiWidth
        val h = roiMasks.roiHeight
        val count = w * h

        // Target centroid inside ROI
        var sumX = 0f
        var sumY = 0f
        var holeCount = 0
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                if (roiMasks.holeMask[row + x]) {
                    sumX += x
                    sumY += y
                    holeCount++
                }
            }
        }
        val targetCx = if (holeCount > 0) sumX / holeCount else w * 0.5f
        val targetCy = if (holeCount > 0) sumY / holeCount else h * 0.5f

        val baseDx: Float
        val baseDy: Float
        if (!operation.autoSource && operation.sourceX != null && operation.sourceY != null) {
            val manualSrcX = operation.sourceX.coerceIn(0f, 1f) * (fullWidth - 1) - roiLeft
            val manualSrcY = operation.sourceY.coerceIn(0f, 1f) * (fullHeight - 1) - roiTop
            baseDx = manualSrcX - targetCx
            baseDy = manualSrcY - targetCy
        } else {
            val best = SourceRegionFinder.findBestSourceOffset(srcR, srcG, srcB, roiMasks.holeMask, w, h)
            baseDx = best.offsetX.toFloat()
            baseDy = best.offsetY.toFloat()
        }

        val transferR = srcR.copyOf()
        val transferG = srcG.copyOf()
        val transferB = srcB.copyOf()
        val rgb = FloatArray(3)

        // Seeded micro-offset refinement along boundary in DETAILED mode to snap repeating patterns cleanly
        var refinedDx = baseDx
        var refinedDy = baseDy
        if (operation.qualityMode == RestorationQualityMode.DETAILED && holeCount > 16) {
            checkCancellation()
            val rng = Random(operation.seed)
            var bestScore = evaluateBoundaryContinuity(srcR, srcG, srcB, roiMasks.holeMask, w, h, refinedDx, refinedDy)
            for (step in intArrayOf(6, 3, 1)) {
                for (trial in 0 until 10) {
                    val candDx = refinedDx + rng.nextInt(step * 2 + 1) - step
                    val candDy = refinedDy + rng.nextInt(step * 2 + 1) - step
                    val score = evaluateBoundaryContinuity(srcR, srcG, srcB, roiMasks.holeMask, w, h, candDx, candDy)
                    if (score < bestScore) {
                        bestScore = score
                        refinedDx = candDx
                        refinedDy = candDy
                    }
                }
            }
        }

        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                val sx = (x + refinedDx).coerceIn(0f, (w - 1).toFloat())
                val sy = (y + refinedDy).coerceIn(0f, (h - 1).toFloat())
                CloneStampProcessor.sampleBilinearRgb(srcR, srcG, srcB, w, h, sx, sy, rgb)
                transferR[idx] = rgb[0]
                transferG[idx] = rgb[1]
                transferB[idx] = rgb[2]
            }
        }

        checkCancellation()
        val outR = FloatArray(count)
        val outG = FloatArray(count)
        val outB = FloatArray(count)
        val iters = if (operation.qualityMode == RestorationQualityMode.DETAILED) 140 else 70

        EdgeAwareBlender.applyPoissonSeamlessBlend(
            dstR = srcR,
            dstG = srcG,
            dstB = srcB,
            srcR = transferR,
            srcG = transferG,
            srcB = transferB,
            holeMask = roiMasks.holeMask,
            width = w,
            height = h,
            colorAdaptation = operation.colorAdaptation.coerceIn(0f, 1f),
            iterations = iters,
            outR = outR,
            outG = outG,
            outB = outB
        )

        val outAlpha = FloatArray(count) { i -> roiMasks.blendAlpha[i].coerceIn(0f, 1f) }
        val resolvedNormX = (((targetCx + refinedDx) + roiLeft) / (fullWidth - 1).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val resolvedNormY = (((targetCy + refinedDy) + roiTop) / (fullHeight - 1).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)

        return PatchRepairResult(
            outR = outR,
            outG = outG,
            outB = outB,
            outAlpha = outAlpha,
            resolvedSourceX = resolvedNormX,
            resolvedSourceY = resolvedNormY,
            algorithmId = if (operation.qualityMode == RestorationQualityMode.DETAILED) {
                ALGO_PATCH_REPAIR_DETAILED
            } else {
                ALGO_PATCH_REPAIR_FAST
            }
        )
    }

    private fun evaluateBoundaryContinuity(
        r: FloatArray,
        g: FloatArray,
        b: FloatArray,
        holeMask: BooleanArray,
        w: Int,
        h: Int,
        dx: Float,
        dy: Float
    ): Float {
        var err = 0f
        var count = 0
        val idxDx = dx.toInt()
        val idxDy = dy.toInt()
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val idx = row + x
                if (holeMask[idx]) continue
                if (!holeMask[idx - 1] && !holeMask[idx + 1] && !holeMask[idx - w] && !holeMask[idx + w]) continue
                val sx = x + idxDx
                val sy = y + idxDy
                if (sx !in 1 until (w - 1) || sy !in 1 until (h - 1)) return Float.MAX_VALUE
                val sIdx = sy * w + sx
                if (holeMask[sIdx]) return Float.MAX_VALUE
                val dr = r[idx] - r[sIdx]
                val dg = g[idx] - g[sIdx]
                val db = b[idx] - b[sIdx]
                err += dr * dr + dg * dg + db * db
                count++
            }
        }
        return if (count > 0) err / count else Float.MAX_VALUE
    }
}

object PhotoDamageRepairProcessor {

    const val ALGO_DAMAGE_REPAIR = "localized_dust_scratch_fade_v1"

    data class DamageRepairResult(
        val outR: FloatArray,
        val outG: FloatArray,
        val outB: FloatArray,
        val outAlpha: FloatArray,
        val repairedPixelCount: Int
    )

    /**
     * Performs strictly localized dust/speckle removal, thin-scratch healing, and local contrast/fade
     * recovery inside [roiMasks.holeMask] while preserving crisp surrounding photographic grain.
     */
    fun processLocalizedDamageRepair(
        srcR: FloatArray,
        srcG: FloatArray,
        srcB: FloatArray,
        roiMasks: RoiSelectionMasks,
        params: PhotoDamageRepairParams,
        strength: Float,
        opacity: Float
    ): DamageRepairResult {
        val w = roiMasks.roiWidth
        val h = roiMasks.roiHeight
        val count = w * h
        val outR = srcR.copyOf()
        val outG = srcG.copyOf()
        val outB = srcB.copyOf()

        val dustAmount = (params.dustAndSpeckleReduction / 100f).coerceIn(0f, 1f)
        val scratchAmount = (params.scratchHealing / 100f).coerceIn(0f, 1f)
        val contrastAmount = (params.localContrastRecovery / 100f).coerceIn(0f, 1f)
        val fadeAmount = (params.localColorFadeCorrection / 100f).coerceIn(0f, 1f)

        var repairedCount = 0

        // 1. Dust & impulse speckle removal (outlier-gated 3x3 median so healthy fine texture stays untouched!)
        if (dustAmount > 0.02f) {
            val threshold = 0.16f - dustAmount * 0.11f // higher slider catches subtler dust specs
            val winR = FloatArray(9)
            val winG = FloatArray(9)
            val winB = FloatArray(9)
            for (y in 1 until h - 1) {
                val row = y * w
                for (x in 1 until w - 1) {
                    val idx = row + x
                    if (!roiMasks.holeMask[idx]) continue
                    var k = 0
                    for (dy in -1..1) {
                        val rOff = (y + dy) * w
                        for (dx in -1..1) {
                            val n = rOff + (x + dx)
                            winR[k] = srcR[n]
                            winG[k] = srcG[n]
                            winB[k] = srcB[n]
                            k++
                        }
                    }
                    winR.sort(); winG.sort(); winB.sort()
                    val medR = winR[4]; val medG = winG[4]; val medB = winB[4]
                    val dev = max(abs(srcR[idx] - medR), max(abs(srcG[idx] - medG), abs(srcB[idx] - medB)))
                    if (dev > threshold) {
                        val blend = ((dev - threshold) / (threshold * 0.8f + 0.02f)).coerceIn(0f, 1f) * dustAmount
                        outR[idx] = srcR[idx] * (1f - blend) + medR * blend
                        outG[idx] = srcG[idx] * (1f - blend) + medG * blend
                        outB[idx] = srcB[idx] * (1f - blend) + medB * blend
                        repairedCount++
                    }
                }
            }
        }

        // 2. Thin linear scratch healing (detects 1-2px bright/dark ridges along H/V/diagonal axes and interpolates across)
        if (scratchAmount > 0.02f) {
            val baseR = outR.copyOf()
            val baseG = outG.copyOf()
            val baseB = outB.copyOf()
            val ridgeThresh = 0.14f - scratchAmount * 0.09f
            for (y in 2 until h - 2) {
                val row = y * w
                for (x in 2 until w - 2) {
                    val idx = row + x
                    if (!roiMasks.holeMask[idx]) continue
                    val cLuma = luma(baseR[idx], baseG[idx], baseB[idx])

                    // Vertical scratch: differs strongly from left & right (2px apart) while left & right agree
                    val lL = luma(baseR[idx - 2], baseG[idx - 2], baseB[idx - 2])
                    val lR = luma(baseR[idx + 2], baseG[idx + 2], baseB[idx + 2])
                    val horizSpan = abs(lL - lR)
                    val vRidge = abs(cLuma - (lL + lR) * 0.5f)

                    // Horizontal scratch: differs strongly from up & down (2px apart) while up & down agree
                    val lU = luma(baseR[idx - 2 * w], baseG[idx - 2 * w], baseB[idx - 2 * w])
                    val lD = luma(baseR[idx + 2 * w], baseG[idx + 2 * w], baseB[idx + 2 * w])
                    val vertSpan = abs(lU - lD)
                    val hRidge = abs(cLuma - (lU + lD) * 0.5f)

                    if (vRidge > ridgeThresh && horizSpan < vRidge * 0.55f) {
                        val bld = scratchAmount
                        outR[idx] = baseR[idx] * (1f - bld) + (baseR[idx - 2] + baseR[idx + 2]) * 0.5f * bld
                        outG[idx] = baseG[idx] * (1f - bld) + (baseG[idx - 2] + baseG[idx + 2]) * 0.5f * bld
                        outB[idx] = baseB[idx] * (1f - bld) + (baseB[idx - 2] + baseB[idx + 2]) * 0.5f * bld
                        repairedCount++
                    } else if (hRidge > ridgeThresh && vertSpan < hRidge * 0.55f) {
                        val bld = scratchAmount
                        outR[idx] = baseR[idx] * (1f - bld) + (baseR[idx - 2 * w] + baseR[idx + 2 * w]) * 0.5f * bld
                        outG[idx] = baseG[idx] * (1f - bld) + (baseG[idx - 2 * w] + baseG[idx + 2 * w]) * 0.5f * bld
                        outB[idx] = baseB[idx] * (1f - bld) + (baseB[idx - 2 * w] + baseB[idx + 2 * w]) * 0.5f * bld
                        repairedCount++
                    }
                }
            }
        }

        // 3. Localized contrast & color fade recovery inside selected damaged zone
        if (contrastAmount > 0.02f || fadeAmount > 0.02f) {
            var sumR = 0.0; var sumG = 0.0; var sumB = 0.0
            var minL = 10f; var maxL = 0f
            var n = 0
            for (i in 0 until count) {
                if (!roiMasks.holeMask[i]) continue
                sumR += outR[i]; sumG += outG[i]; sumB += outB[i]
                val l = luma(outR[i], outG[i], outB[i])
                if (l < minL) minL = l
                if (l > maxL) maxL = l
                n++
            }
            if (n > 8) {
                val meanR = (sumR / n).toFloat()
                val meanG = (sumG / n).toFloat()
                val meanB = (sumB / n).toFloat()
                val meanGray = (meanR + meanG + meanB) / 3f
                val span = (maxL - minL).coerceAtLeast(0.05f)
                val contrastGain = 1f + contrastAmount * 0.45f * (1f - min(1f, span))
                val satGain = 1f + fadeAmount * 0.35f

                for (i in 0 until count) {
                    if (!roiMasks.holeMask[i]) continue
                    var cr = outR[i]
                    var cg = outG[i]
                    var cb = outB[i]
                    // Neutralize subtle yellowing/cast in faded prints
                    if (fadeAmount > 0.02f) {
                        val castR = (meanGray - meanR) * fadeAmount * 0.35f
                        val castG = (meanGray - meanG) * fadeAmount * 0.35f
                        val castB = (meanGray - meanB) * fadeAmount * 0.35f
                        cr += castR; cg += castG; cb += castB
                        val l = luma(cr, cg, cb)
                        cr = l + (cr - l) * satGain
                        cg = l + (cg - l) * satGain
                        cb = l + (cb - l) * satGain
                    }
                    if (contrastAmount > 0.02f) {
                        cr = meanGray + (cr - meanGray) * contrastGain
                        cg = meanGray + (cg - meanGray) * contrastGain
                        cb = meanGray + (cb - meanGray) * contrastGain
                    }
                    outR[i] = cr.coerceIn(0f, 4f)
                    outG[i] = cg.coerceIn(0f, 4f)
                    outB[i] = cb.coerceIn(0f, 4f)
                }
            }
        }

        val outAlpha = FloatArray(count) { i -> roiMasks.blendAlpha[i].coerceIn(0f, 1f) }
        return DamageRepairResult(outR, outG, outB, outAlpha, repairedCount)
    }

    private fun luma(r: Float, g: Float, b: Float): Float = 0.2126f * r + 0.7152f * g + 0.0722f * b
}
