package com.example.restoration

import com.example.domain.model.NormalizedRect
import com.example.domain.model.RestorationQualityMode
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class RestorationWorkingRegion(
    val roiLeftPx: Int,
    val roiTopPx: Int,
    val roiWidthPx: Int,
    val roiHeightPx: Int,
    val maskLeftPx: Int,
    val maskTopPx: Int,
    val maskRightPx: Int,
    val maskBottomPx: Int,
    val boundsNorm: NormalizedRect,
    val estimatedMemoryBytes: Long,
    val maskCoverageRatio: Float
)

class RestorationSelectionException(messagePt: String) : IllegalArgumentException(messagePt)
class RestorationMemoryException(messagePt: String) : IllegalStateException(messagePt)

/**
 * Estimates working ROI memory, computes safe context margins around the user's selection,
 * and rejects invalid, empty, or excessively large selections before heavy allocation occurs.
 */
object RestorationMemoryEstimator {

    const val MAX_SELECTION_COVERAGE_RATIO = 0.72f
    const val MAX_WORKING_ROI_PIXELS = 4_500_000L // ~4.5 MP working ROI cap for responsive on-device processing

    /**
     * Computes a tight ROI plus surrounding context margin (needed for patch sampling & Poisson
     * boundary conditions) around the active selection bounds.
     */
    fun computeWorkingRegion(
        fullWidth: Int,
        fullHeight: Int,
        maskMinX: Int,
        maskMinY: Int,
        maskMaxX: Int,
        maskMaxY: Int,
        selectedPixelCount: Int,
        qualityMode: RestorationQualityMode,
        extraIncludePointX: Int? = null,
        extraIncludePointY: Int? = null,
        availableMemoryBytes: Long = Runtime.getRuntime().maxMemory() -
            (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory())
    ): RestorationWorkingRegion {
        if (fullWidth < 2 || fullHeight < 2) {
            throw RestorationSelectionException("Imagem muito pequena para restauração.")
        }
        if (selectedPixelCount <= 0 || maskMaxX < maskMinX || maskMaxY < maskMinY) {
            throw RestorationSelectionException("Selecione uma região na fotografia antes de aplicar a recuperação.")
        }

        val totalImagePixels = fullWidth.toLong() * fullHeight.toLong()
        val coverage = selectedPixelCount.toFloat() / totalImagePixels.toFloat().coerceAtLeast(1f)
        if (coverage > MAX_SELECTION_COVERAGE_RATIO) {
            throw RestorationSelectionException(
                "A seleção cobre ${(coverage * 100f).roundToInt()}% da foto. Selecione uma área menor para reconstrução confiável."
            )
        }

        val maskW = (maskMaxX - maskMinX + 1).coerceAtLeast(1)
        val maskH = (maskMaxY - maskMinY + 1).coerceAtLeast(1)
        val contextFactor = if (qualityMode == RestorationQualityMode.DETAILED) 0.85f else 0.55f
        val minMargin = if (qualityMode == RestorationQualityMode.DETAILED) 28 else 16
        val marginX = max(minMargin, (maskW * contextFactor).roundToInt()).coerceAtMost(fullWidth / 2)
        val marginY = max(minMargin, (maskH * contextFactor).roundToInt()).coerceAtMost(fullHeight / 2)

        var left = (maskMinX - marginX).coerceIn(0, fullWidth - 1)
        var top = (maskMinY - marginY).coerceIn(0, fullHeight - 1)
        var right = (maskMaxX + marginX).coerceIn(left, fullWidth - 1)
        var bottom = (maskMaxY + marginY).coerceIn(top, fullHeight - 1)

        // If user manually positioned a source point (Clone/Healing/Patch), ensure ROI encloses source context too
        if (extraIncludePointX != null && extraIncludePointY != null) {
            val sx = extraIncludePointX.coerceIn(0, fullWidth - 1)
            val sy = extraIncludePointY.coerceIn(0, fullHeight - 1)
            val halfW = max(12, maskW / 2 + 12)
            val halfH = max(12, maskH / 2 + 12)
            left = min(left, (sx - halfW).coerceIn(0, fullWidth - 1))
            top = min(top, (sy - halfH).coerceIn(0, fullHeight - 1))
            right = max(right, (sx + halfW).coerceIn(0, fullWidth - 1))
            bottom = max(bottom, (sy + halfH).coerceIn(0, fullHeight - 1))
        }

        val roiW = (right - left + 1).coerceAtLeast(1)
        val roiH = (bottom - top + 1).coerceAtLeast(1)
        val roiPixels = roiW.toLong() * roiH.toLong()

        // ~40 bytes/pixel working set across float RGB + alpha + Poisson/PatchMatch scratch arrays
        val bytesPerPixel = if (qualityMode == RestorationQualityMode.DETAILED) 48L else 32L
        val estimatedBytes = roiPixels * bytesPerPixel

        val safeBudget = (availableMemoryBytes * 0.65).toLong().coerceAtLeast(16L * 1024L * 1024L)
        if (estimatedBytes > safeBudget) {
            throw RestorationMemoryException(
                "Memória insuficiente para processar a área selecionada (${roiW}×${roiH}px). Reduza a seleção ou use o modo Rápido."
            )
        }

        val boundsNorm = NormalizedRect(
            left = left.toFloat() / fullWidth.toFloat(),
            top = top.toFloat() / fullHeight.toFloat(),
            right = (right + 1).toFloat() / fullWidth.toFloat(),
            bottom = (bottom + 1).toFloat() / fullHeight.toFloat()
        )

        return RestorationWorkingRegion(
            roiLeftPx = left,
            roiTopPx = top,
            roiWidthPx = roiW,
            roiHeightPx = roiH,
            maskLeftPx = maskMinX,
            maskTopPx = maskMinY,
            maskRightPx = maskMaxX,
            maskBottomPx = maskMaxY,
            boundsNorm = boundsNorm,
            estimatedMemoryBytes = estimatedBytes,
            maskCoverageRatio = coverage
        )
    }
}
