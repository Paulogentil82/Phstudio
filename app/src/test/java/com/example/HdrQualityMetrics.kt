package com.example

import com.example.domain.model.HdrColorSpace
import com.example.hdr.ColorManagementEngine
import com.example.hdr.HdrImageBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Reproducible quantitative color-science & HDR quality metrics for PH Studio 1.7.
 */
object HdrQualityMetrics {

    data class ColorRoundTripReport(
        val spaceA: HdrColorSpace,
        val spaceB: HdrColorSpace,
        val maxRgbError: Double,
        val meanDeltaE2000: Double,
        val maxDeltaE2000: Double
    )

    data class BufferErrorReport(
        val rmse: Double,
        val maxAbsError: Double,
        val meanRelativeError: Double
    )

    /**
     * Evaluates round-trip matrix + Bradford chromatic adaptation accuracy across a 24-patch
     * Macbeth-inspired reference grid in linear RGB + CIEDE2000.
     */
    fun measureColorSpaceRoundTrip(spaceA: HdrColorSpace, spaceB: HdrColorSpace): ColorRoundTripReport {
        val patches = listOf(
            doubleArrayOf(0.05, 0.05, 0.05),
            doubleArrayOf(0.18, 0.18, 0.18),
            doubleArrayOf(0.50, 0.50, 0.50),
            doubleArrayOf(0.95, 0.95, 0.95),
            doubleArrayOf(0.85, 0.12, 0.10),
            doubleArrayOf(0.12, 0.78, 0.16),
            doubleArrayOf(0.10, 0.22, 0.86),
            doubleArrayOf(0.90, 0.78, 0.12),
            doubleArrayOf(0.75, 0.20, 0.65),
            doubleArrayOf(0.15, 0.68, 0.72),
            doubleArrayOf(0.62, 0.38, 0.24),
            doubleArrayOf(0.32, 0.48, 0.76)
        )
        val mAB = ColorManagementEngine.buildConversionMatrixDouble(spaceA, spaceB)
        val mBA = ColorManagementEngine.buildConversionMatrixDouble(spaceB, spaceA)

        var maxRgbErr = 0.0
        var sumDe = 0.0
        var maxDe = 0.0
        for (p in patches) {
            val mid = mul3(mAB, p)
            val back = mul3(mBA, mid)
            val err = max(abs(back[0] - p[0]), max(abs(back[1] - p[1]), abs(back[2] - p[2])))
            if (err > maxRgbErr) maxRgbErr = err

            val lab1 = ColorManagementEngine.linearRgbToLab(p[0], p[1], p[2], spaceA)
            val lab2 = ColorManagementEngine.linearRgbToLab(back[0], back[1], back[2], spaceA)
            val de = ColorManagementEngine.deltaE2000(lab1, lab2)
            sumDe += de
            if (de > maxDe) maxDe = de
        }
        return ColorRoundTripReport(
            spaceA = spaceA,
            spaceB = spaceB,
            maxRgbError = maxRgbErr,
            meanDeltaE2000 = sumDe / patches.size,
            maxDeltaE2000 = maxDe
        )
    }

    fun measureLinearBufferError(expected: HdrImageBuffer, actual: HdrImageBuffer): BufferErrorReport {
        require(expected.width == actual.width && expected.height == actual.height)
        val n = expected.pixelCount
        var sqSum = 0.0
        var maxErr = 0.0
        var relSum = 0.0
        for (i in 0 until n) {
            val er = abs(actual.r[i] - expected.r[i]).toDouble()
            val eg = abs(actual.g[i] - expected.g[i]).toDouble()
            val eb = abs(actual.b[i] - expected.b[i]).toDouble()
            sqSum += er * er + eg * eg + eb * eb
            maxErr = max(maxErr, max(er, max(eg, eb)))
            val denom = max(0.05, (expected.r[i] + expected.g[i] + expected.b[i]) / 3.0)
            relSum += ((er + eg + eb) / 3.0) / denom
        }
        return BufferErrorReport(
            rmse = sqrt(sqSum / (n * 3.0)),
            maxAbsError = maxErr,
            meanRelativeError = relSum / n
        )
    }

    private fun mul3(m: DoubleArray, v: DoubleArray): DoubleArray = doubleArrayOf(
        m[0] * v[0] + m[1] * v[1] + m[2] * v[2],
        m[3] * v[0] + m[4] * v[1] + m[5] * v[2],
        m[6] * v[0] + m[7] * v[1] + m[8] * v[2]
    )
}
