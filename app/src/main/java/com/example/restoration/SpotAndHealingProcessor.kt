package com.example.restoration

import com.example.domain.model.RestorationOperation
import com.example.domain.model.RestorationQualityMode
import kotlin.math.roundToInt

data class HealingResult(
    val outR: FloatArray,
    val outG: FloatArray,
    val outB: FloatArray,
    val outAlpha: FloatArray,
    val resolvedSourceX: Float,
    val resolvedSourceY: Float
)

/**
 * High-precision 32-bit float **Spot Removal** ("Remover manchas") and **Healing Brush**
 * ("Pincel de recuperação") processors.
 *
 * Unlike naive blurring or flat fills, both transfer genuine nearby photographic texture
 * (using [SourceRegionFinder] or a user-specified source anchor) and solve the Poisson
 * gradient-domain equation ([EdgeAwareBlender.applyPoissonSeamlessBlend]) so surrounding
 * lighting, shadows, and color gradients match seamlessly while preserving crisp natural grain.
 */
object SpotAndHealingProcessor {

    fun processSpotOrHealing(
        srcR: FloatArray,
        srcG: FloatArray,
        srcB: FloatArray,
        roiMasks: RoiSelectionMasks,
        operation: RestorationOperation,
        fullWidth: Int,
        fullHeight: Int,
        roiLeft: Int,
        roiTop: Int,
        isSpotRemoval: Boolean
    ): HealingResult {
        val roiW = roiMasks.roiWidth
        val roiH = roiMasks.roiHeight
        val count = roiW * roiH

        // Compute target mask centroid inside ROI
        var sumX = 0f
        var sumY = 0f
        var holeCount = 0
        for (y in 0 until roiH) {
            val row = y * roiW
            for (x in 0 until roiW) {
                if (roiMasks.holeMask[row + x]) {
                    sumX += x
                    sumY += y
                    holeCount++
                }
            }
        }
        val targetCx = if (holeCount > 0) sumX / holeCount else roiW * 0.5f
        val targetCy = if (holeCount > 0) sumY / holeCount else roiH * 0.5f

        val offsetDx: Float
        val offsetDy: Float
        if (!operation.autoSource && operation.sourceX != null && operation.sourceY != null) {
            val manualSrcX = operation.sourceX.coerceIn(0f, 1f) * (fullWidth - 1) - roiLeft
            val manualSrcY = operation.sourceY.coerceIn(0f, 1f) * (fullHeight - 1) - roiTop
            offsetDx = manualSrcX - targetCx
            offsetDy = manualSrcY - targetCy
        } else {
            val best = SourceRegionFinder.findBestSourceOffset(srcR, srcG, srcB, roiMasks.holeMask, roiW, roiH)
            offsetDx = best.offsetX.toFloat()
            offsetDy = best.offsetY.toFloat()
        }

        // Build continuous shifted donor texture field across the full ROI (including boundary ∂Ω)
        // so Poisson discrete divergence and boundary mean shift are mathematically exact.
        val transferR = FloatArray(count)
        val transferG = FloatArray(count)
        val transferB = FloatArray(count)
        val rgb = FloatArray(3)
        for (y in 0 until roiH) {
            val row = y * roiW
            for (x in 0 until roiW) {
                val idx = row + x
                val sx = (x + offsetDx).coerceIn(0f, (roiW - 1).toFloat())
                val sy = (y + offsetDy).coerceIn(0f, (roiH - 1).toFloat())
                CloneStampProcessor.sampleBilinearRgb(srcR, srcG, srcB, roiW, roiH, sx, sy, rgb)
                transferR[idx] = rgb[0]
                transferG[idx] = rgb[1]
                transferB[idx] = rgb[2]
            }
        }

        // Poisson gradient-domain seamless cloning adapts lighting/color while retaining source texture
        val outR = FloatArray(count)
        val outG = FloatArray(count)
        val outB = FloatArray(count)
        val poissonIters = when {
            operation.qualityMode == RestorationQualityMode.DETAILED -> 140
            isSpotRemoval -> 90
            else -> 75
        }
        val colorAdapt = operation.colorAdaptation.coerceIn(0.15f, 1f)
        EdgeAwareBlender.applyPoissonSeamlessBlend(
            dstR = srcR,
            dstG = srcG,
            dstB = srcB,
            srcR = transferR,
            srcG = transferG,
            srcB = transferB,
            holeMask = roiMasks.holeMask,
            width = roiW,
            height = roiH,
            colorAdaptation = colorAdapt,
            iterations = poissonIters,
            outR = outR,
            outG = outG,
            outB = outB
        )

        // Store full-strength feathered alpha in patch; ImageRestorationEngine applies op.opacity * op.strength once at render time.
        val outAlpha = FloatArray(count) { i ->
            roiMasks.blendAlpha[i].coerceIn(0f, 1f)
        }

        val resolvedSrcNormX = (((targetCx + offsetDx) + roiLeft) / (fullWidth - 1).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val resolvedSrcNormY = (((targetCy + offsetDy) + roiTop) / (fullHeight - 1).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)

        return HealingResult(
            outR = outR,
            outG = outG,
            outB = outB,
            outAlpha = outAlpha,
            resolvedSourceX = resolvedSrcNormX,
            resolvedSourceY = resolvedSrcNormY
        )
    }
}
