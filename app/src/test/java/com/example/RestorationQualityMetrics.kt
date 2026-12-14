package com.example

import com.example.raw.FloatRgbBuffer
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Reproducible quantitative image restoration quality evaluation metrics for PH Studio 1.5.
 *
 * Computes real numerical accuracy strictly over the masked reconstruction region and its
 * transition border against a known ground-truth 32-bit float image:
 * - PSNR (dB)
 * - SSIM (luminance, contrast, structure over masked region)
 * - Masked MAE (mean absolute RGB error in [0..1])
 * - Boundary Discontinuity (excess gradient step across the 2px mask boundary vs ground truth)
 * - Color Consistency (mean absolute RGB channel shift inside the restored region)
 */
data class RestorationQualityReport(
    val scenarioName: String,
    val modeLabel: String,
    val psnrDb: Double,
    val ssim: Double,
    val maskedMae: Double,
    val boundaryDiscontinuity: Double,
    val colorConsistencyDrift: Double,
    val maskedPixelCount: Int
) {
    fun toFormattedLine(): String = String.format(
        "[PH15_QUALITY] %-26s | %-10s | PSNR=%5.2f dB | SSIM=%.4f | MAE=%.4f | BorderDisc=%.4f | ColorDrift=%.4f (n=%d)",
        scenarioName,
        modeLabel,
        psnrDb,
        ssim,
        maskedMae,
        boundaryDiscontinuity,
        colorConsistencyDrift,
        maskedPixelCount
    )
}

object RestorationQualityMetrics {

    fun evaluate(
        scenarioName: String,
        modeLabel: String,
        groundTruth: FloatRgbBuffer,
        reconstructed: FloatRgbBuffer,
        mask: BooleanArray
    ): RestorationQualityReport {
        require(groundTruth.width == reconstructed.width && groundTruth.height == reconstructed.height)
        val w = groundTruth.width
        val h = groundTruth.height
        val n = w * h
        require(mask.size == n)

        var mseSum = 0.0
        var maeSum = 0.0
        var count = 0

        var gtMeanR = 0.0; var gtMeanG = 0.0; var gtMeanB = 0.0
        var recMeanR = 0.0; var recMeanG = 0.0; var recMeanB = 0.0

        // Luminance arrays for SSIM
        val gtLuma = DoubleArray(n)
        val recLuma = DoubleArray(n)
        for (i in 0 until n) {
            gtLuma[i] = 0.2126 * groundTruth.r[i] + 0.7152 * groundTruth.g[i] + 0.0722 * groundTruth.b[i]
            recLuma[i] = 0.2126 * reconstructed.r[i] + 0.7152 * reconstructed.g[i] + 0.0722 * reconstructed.b[i]
            if (mask[i]) {
                val dr = (reconstructed.r[i] - groundTruth.r[i]).toDouble()
                val dg = (reconstructed.g[i] - groundTruth.g[i]).toDouble()
                val db = (reconstructed.b[i] - groundTruth.b[i]).toDouble()
                mseSum += (dr * dr + dg * dg + db * db) / 3.0
                maeSum += (abs(dr) + abs(dg) + abs(db)) / 3.0
                gtMeanR += groundTruth.r[i]; gtMeanG += groundTruth.g[i]; gtMeanB += groundTruth.b[i]
                recMeanR += reconstructed.r[i]; recMeanG += reconstructed.g[i]; recMeanB += reconstructed.b[i]
                count++
            }
        }
        val safeCount = max(1, count)
        val mse = mseSum / safeCount
        val psnr = if (mse <= 1e-12) 99.0 else 10.0 * log10(1.0 / mse)
        val mae = maeSum / safeCount

        val colorDrift = (
            abs(recMeanR / safeCount - gtMeanR / safeCount) +
                abs(recMeanG / safeCount - gtMeanG / safeCount) +
                abs(recMeanB / safeCount - gtMeanB / safeCount)
            ) / 3.0

        // Local 5x5 windowed SSIM averaged over masked pixels (standard Wang et al. C1, C2 for L=1.0)
        val c1 = 0.01 * 0.01
        val c2 = 0.03 * 0.03
        var ssimSum = 0.0
        var ssimCount = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (!mask[y * w + x]) continue
                var sx = 0.0; var sy = 0.0
                var sxx = 0.0; var syy = 0.0; var sxy = 0.0
                var wc = 0
                val y0 = max(0, y - 2); val y1 = min(h - 1, y + 2)
                val x0 = max(0, x - 2); val x1 = min(w - 1, x + 2)
                for (wy in y0..y1) {
                    val row = wy * w
                    for (wx in x0..x1) {
                        val a = gtLuma[row + wx]
                        val b = recLuma[row + wx]
                        sx += a; sy += b
                        sxx += a * a; syy += b * b; sxy += a * b
                        wc++
                    }
                }
                val mx = sx / wc
                val my = sy / wc
                val vx = max(0.0, sxx / wc - mx * mx)
                val vy = max(0.0, syy / wc - my * my)
                val cov = sxy / wc - mx * my
                val num = (2.0 * mx * my + c1) * (2.0 * cov + c2)
                val den = (mx * mx + my * my + c1) * (vx + vy + c2)
                ssimSum += (num / den).coerceIn(-1.0, 1.0)
                ssimCount++
            }
        }
        val ssim = if (ssimCount > 0) ssimSum / ssimCount else 1.0

        // Boundary Discontinuity: compare cross-border gradient magnitude between reconstructed & ground truth
        var borderErrSum = 0.0
        var borderPairs = 0
        val dirs = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val idx = y * w + x
                if (!mask[idx]) continue
                for (d in dirs) {
                    val nx = x + d[0]
                    val ny = y + d[1]
                    val nIdx = ny * w + nx
                    if (!mask[nIdx]) {
                        val gtGrad = abs(gtLuma[idx] - gtLuma[nIdx])
                        val recGrad = abs(recLuma[idx] - recLuma[nIdx])
                        borderErrSum += abs(recGrad - gtGrad)
                        borderPairs++
                    }
                }
            }
        }
        val boundaryDisc = if (borderPairs > 0) borderErrSum / borderPairs else 0.0

        return RestorationQualityReport(
            scenarioName = scenarioName,
            modeLabel = modeLabel,
            psnrDb = psnr,
            ssim = ssim,
            maskedMae = mae,
            boundaryDiscontinuity = boundaryDisc,
            colorConsistencyDrift = colorDrift,
            maskedPixelCount = count
        )
    }
}
