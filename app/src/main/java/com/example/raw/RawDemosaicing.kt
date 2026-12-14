package com.example.raw

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Genuine scene-linear Bayer CFA demosaicing & defective-pixel filtering for PH Studio 1.3.
 *
 * Operates strictly in 32-bit float scene-linear precision (preserving values > 1.0f without
 * premature clipping or 8-bit quantization):
 * - [RawDemosaicMethod.BILINEAR_FAST]: Low-latency 3x3 interpolation for interactive dragging.
 * - [RawDemosaicMethod.MALVAR_HE_CUTLER]: 5x5 gradient-corrected linear interpolation
 *   (Malvar, He & Cutler, IEEE ICASSP 2004) reducing color moiré and zippering.
 * - [RawDemosaicMethod.AHD_QUALITY]: Edge-directional adaptive interpolation (horizontal vs vertical
 *   luminance gradient weighting + color-difference R-G / B-G reconstruction).
 */
object RawDemosaicing {

    /**
     * Suppresses isolated single-pixel hot/dead defects on the Bayer CFA plane by comparing each
     * sensel against its 4 same-color neighbors at distance 2.
     */
    fun suppressHotPixels(cfa: FloatArray, width: Int, height: Int) {
        if (width < 6 || height < 6) return
        val copy = cfa.copyOf()
        for (y in 2 until height - 2) {
            val row = y * width
            for (x in 2 until width - 2) {
                val idx = row + x
                val v = copy[idx]
                val n1 = copy[idx - 2]
                val n2 = copy[idx + 2]
                val n3 = copy[idx - 2 * width]
                val n4 = copy[idx + 2 * width]
                val maxN = max(max(n1, n2), max(n3, n4))
                val minN = min(min(n1, n2), min(n3, n4))
                val avgN = (n1 + n2 + n3 + n4) * 0.25f
                // Only replace strong single-sensel impulse spikes (> 3x neighbor peak + margin)
                if (v > maxN * 3.0f + 0.18f || (minN > 0.08f && v < minN * 0.12f)) {
                    cfa[idx] = avgN
                }
            }
        }
    }

    fun demosaic(
        cfa: FloatArray,
        width: Int,
        height: Int,
        pattern: BayerPattern,
        method: RawDemosaicMethod,
        sourceBitDepth: Int,
        checkCancellation: () -> Unit = {}
    ): FloatRgbBuffer {
        val out = FloatRgbBuffer.allocate(
            width = width,
            height = height,
            sourceBitDepth = sourceBitDepth,
            isSceneLinear = true,
            workingColorSpace = RawWorkingColorSpace.LINEAR_SRGB
        )
        when (method) {
            RawDemosaicMethod.BILINEAR_FAST -> demosaicBilinear(cfa, width, height, pattern, out, checkCancellation)
            RawDemosaicMethod.MALVAR_HE_CUTLER -> demosaicMalvarHeCutler(cfa, width, height, pattern, out, checkCancellation)
            RawDemosaicMethod.AHD_QUALITY -> demosaicDirectionalAhd(cfa, width, height, pattern, out, checkCancellation)
        }
        return out
    }

    private inline fun sampleClamped(cfa: FloatArray, w: Int, h: Int, x: Int, y: Int): Float {
        val cx = x.coerceIn(0, w - 1)
        val cy = y.coerceIn(0, h - 1)
        return cfa[cy * w + cx]
    }

    private fun demosaicBilinear(
        cfa: FloatArray,
        w: Int,
        h: Int,
        pattern: BayerPattern,
        out: FloatRgbBuffer,
        checkCancellation: () -> Unit
    ) {
        val rOut = out.r
        val gOut = out.g
        val bOut = out.b
        for (y in 0 until h) {
            if ((y and 63) == 0) checkCancellation()
            val rowOff = y * w
            for (x in 0 until w) {
                val idx = rowOff + x
                val ch = pattern.channelAt(x, y)
                val c = cfa[idx]
                when (ch) {
                    0 -> { // Red site
                        rOut[idx] = c
                        gOut[idx] = 0.25f * (
                            sampleClamped(cfa, w, h, x - 1, y) +
                            sampleClamped(cfa, w, h, x + 1, y) +
                            sampleClamped(cfa, w, h, x, y - 1) +
                            sampleClamped(cfa, w, h, x, y + 1)
                        )
                        bOut[idx] = 0.25f * (
                            sampleClamped(cfa, w, h, x - 1, y - 1) +
                            sampleClamped(cfa, w, h, x + 1, y - 1) +
                            sampleClamped(cfa, w, h, x - 1, y + 1) +
                            sampleClamped(cfa, w, h, x + 1, y + 1)
                        )
                    }
                    2 -> { // Blue site
                        bOut[idx] = c
                        gOut[idx] = 0.25f * (
                            sampleClamped(cfa, w, h, x - 1, y) +
                            sampleClamped(cfa, w, h, x + 1, y) +
                            sampleClamped(cfa, w, h, x, y - 1) +
                            sampleClamped(cfa, w, h, x, y + 1)
                        )
                        rOut[idx] = 0.25f * (
                            sampleClamped(cfa, w, h, x - 1, y - 1) +
                            sampleClamped(cfa, w, h, x + 1, y - 1) +
                            sampleClamped(cfa, w, h, x - 1, y + 1) +
                            sampleClamped(cfa, w, h, x + 1, y + 1)
                        )
                    }
                    else -> { // Green site
                        gOut[idx] = c
                        val leftCh = pattern.channelAt((x - 1).coerceAtLeast(0), y)
                        val isRedRow = if (x > 0) leftCh == 0 else pattern.channelAt(min(x + 1, w - 1), y) == 0
                        val horiz = 0.5f * (sampleClamped(cfa, w, h, x - 1, y) + sampleClamped(cfa, w, h, x + 1, y))
                        val vert = 0.5f * (sampleClamped(cfa, w, h, x, y - 1) + sampleClamped(cfa, w, h, x, y + 1))
                        if (isRedRow) {
                            rOut[idx] = horiz
                            bOut[idx] = vert
                        } else {
                            rOut[idx] = vert
                            bOut[idx] = horiz
                        }
                    }
                }
            }
        }
    }

    /**
     * Malvar-He-Cutler (2004) 5x5 gradient-corrected linear Bayer demosaicing.
     */
    private fun demosaicMalvarHeCutler(
        cfa: FloatArray,
        w: Int,
        h: Int,
        pattern: BayerPattern,
        out: FloatRgbBuffer,
        checkCancellation: () -> Unit
    ) {
        val rOut = out.r
        val gOut = out.g
        val bOut = out.b
        for (y in 0 until h) {
            if ((y and 63) == 0) checkCancellation()
            val rowOff = y * w
            for (x in 0 until w) {
                val idx = rowOff + x
                val ch = pattern.channelAt(x, y)
                val c = cfa[idx]

                val l1 = sampleClamped(cfa, w, h, x - 1, y)
                val r1 = sampleClamped(cfa, w, h, x + 1, y)
                val u1 = sampleClamped(cfa, w, h, x, y - 1)
                val d1 = sampleClamped(cfa, w, h, x, y + 1)

                val l2 = sampleClamped(cfa, w, h, x - 2, y)
                val r2 = sampleClamped(cfa, w, h, x + 2, y)
                val u2 = sampleClamped(cfa, w, h, x, y - 2)
                val d2 = sampleClamped(cfa, w, h, x, y + 2)

                val ul = sampleClamped(cfa, w, h, x - 1, y - 1)
                val ur = sampleClamped(cfa, w, h, x + 1, y - 1)
                val dl = sampleClamped(cfa, w, h, x - 1, y + 1)
                val dr = sampleClamped(cfa, w, h, x + 1, y + 1)

                when (ch) {
                    0 -> { // Red site: G via 5x5 kernel, B via diagonal 5x5 kernel
                        rOut[idx] = c
                        gOut[idx] = max(0f, (4f * c + 2f * (l1 + r1 + u1 + d1) - (l2 + r2 + u2 + d2)) * 0.125f)
                        bOut[idx] = max(0f, (6f * c + 2f * (ul + ur + dl + dr) - 1.5f * (l2 + r2 + u2 + d2)) * 0.125f)
                    }
                    2 -> { // Blue site: G via 5x5 kernel, R via diagonal 5x5 kernel
                        bOut[idx] = c
                        gOut[idx] = max(0f, (4f * c + 2f * (l1 + r1 + u1 + d1) - (l2 + r2 + u2 + d2)) * 0.125f)
                        rOut[idx] = max(0f, (6f * c + 2f * (ul + ur + dl + dr) - 1.5f * (l2 + r2 + u2 + d2)) * 0.125f)
                    }
                    else -> { // Green site
                        gOut[idx] = c
                        val isRedRow = if (x > 0) pattern.channelAt(x - 1, y) == 0 else pattern.channelAt(min(x + 1, w - 1), y) == 0
                        // Horizontal interpolation with vertical correction
                        val interpH = max(
                            0f,
                            (5f * c + 4f * (l1 + r1) - (l2 + r2 + ul + ur + dl + dr) + 0.5f * (u2 + d2)) * 0.125f
                        )
                        // Vertical interpolation with horizontal correction
                        val interpV = max(
                            0f,
                            (5f * c + 4f * (u1 + d1) - (u2 + d2 + ul + ur + dl + dr) + 0.5f * (l2 + r2)) * 0.125f
                        )
                        if (isRedRow) {
                            rOut[idx] = interpH
                            bOut[idx] = interpV
                        } else {
                            rOut[idx] = interpV
                            bOut[idx] = interpH
                        }
                    }
                }
            }
        }
    }

    /**
     * Adaptive directional demosaicing:
     * 1. Reconstructs full-resolution Green channel using edge-directed Hamilton-Adams gradients.
     * 2. Reconstructs Red & Blue via smooth color-difference (R - G) and (B - G) interpolation,
     *    dramatically reducing false color fringes along high-contrast edges.
     */
    private fun demosaicDirectionalAhd(
        cfa: FloatArray,
        w: Int,
        h: Int,
        pattern: BayerPattern,
        out: FloatRgbBuffer,
        checkCancellation: () -> Unit
    ) {
        val gOut = out.g
        val rOut = out.r
        val bOut = out.b

        // Pass 1: Edge-directional Green reconstruction
        for (y in 0 until h) {
            if ((y and 63) == 0) checkCancellation()
            val rowOff = y * w
            for (x in 0 until w) {
                val idx = rowOff + x
                val ch = pattern.channelAt(x, y)
                if (ch == 1) {
                    gOut[idx] = cfa[idx]
                } else {
                    val c = cfa[idx]
                    val l1 = sampleClamped(cfa, w, h, x - 1, y)
                    val r1 = sampleClamped(cfa, w, h, x + 1, y)
                    val u1 = sampleClamped(cfa, w, h, x, y - 1)
                    val d1 = sampleClamped(cfa, w, h, x, y + 1)
                    val l2 = sampleClamped(cfa, w, h, x - 2, y)
                    val r2 = sampleClamped(cfa, w, h, x + 2, y)
                    val u2 = sampleClamped(cfa, w, h, x, y - 2)
                    val d2 = sampleClamped(cfa, w, h, x, y + 2)

                    val gradH = abs(l1 - r1) + abs(2f * c - l2 - r2)
                    val gradV = abs(u1 - d1) + abs(2f * c - u2 - d2)

                    val gH = 0.5f * (l1 + r1) + 0.25f * (2f * c - l2 - r2)
                    val gV = 0.5f * (u1 + d1) + 0.25f * (2f * c - u2 - d2)

                    val gEst = when {
                        gradH + 1e-5f < gradV * 0.75f -> gH
                        gradV + 1e-5f < gradH * 0.75f -> gV
                        else -> {
                            val wH = 1f / (gradH + 1e-4f)
                            val wV = 1f / (gradV + 1e-4f)
                            (gH * wH + gV * wV) / (wH + wV)
                        }
                    }
                    gOut[idx] = max(0f, gEst)
                }
            }
        }

        // Pass 2: Color-difference (R - G) and (B - G) reconstruction
        for (y in 0 until h) {
            if ((y and 63) == 0) checkCancellation()
            val rowOff = y * w
            for (x in 0 until w) {
                val idx = rowOff + x
                val ch = pattern.channelAt(x, y)
                val g = gOut[idx]
                when (ch) {
                    0 -> { // Red site
                        rOut[idx] = cfa[idx]
                        val dB = 0.25f * (
                            (sampleClamped(cfa, w, h, x - 1, y - 1) - sampleClamped(gOut, w, h, x - 1, y - 1)) +
                            (sampleClamped(cfa, w, h, x + 1, y - 1) - sampleClamped(gOut, w, h, x + 1, y - 1)) +
                            (sampleClamped(cfa, w, h, x - 1, y + 1) - sampleClamped(gOut, w, h, x - 1, y + 1)) +
                            (sampleClamped(cfa, w, h, x + 1, y + 1) - sampleClamped(gOut, w, h, x + 1, y + 1))
                        )
                        bOut[idx] = max(0f, g + dB)
                    }
                    2 -> { // Blue site
                        bOut[idx] = cfa[idx]
                        val dR = 0.25f * (
                            (sampleClamped(cfa, w, h, x - 1, y - 1) - sampleClamped(gOut, w, h, x - 1, y - 1)) +
                            (sampleClamped(cfa, w, h, x + 1, y - 1) - sampleClamped(gOut, w, h, x + 1, y - 1)) +
                            (sampleClamped(cfa, w, h, x - 1, y + 1) - sampleClamped(gOut, w, h, x - 1, y + 1)) +
                            (sampleClamped(cfa, w, h, x + 1, y + 1) - sampleClamped(gOut, w, h, x + 1, y + 1))
                        )
                        rOut[idx] = max(0f, g + dR)
                    }
                    else -> { // Green site
                        val isRedRow = if (x > 0) pattern.channelAt(x - 1, y) == 0 else pattern.channelAt(min(x + 1, w - 1), y) == 0
                        val dH = 0.5f * (
                            (sampleClamped(cfa, w, h, x - 1, y) - sampleClamped(gOut, w, h, x - 1, y)) +
                            (sampleClamped(cfa, w, h, x + 1, y) - sampleClamped(gOut, w, h, x + 1, y))
                        )
                        val dV = 0.5f * (
                            (sampleClamped(cfa, w, h, x, y - 1) - sampleClamped(gOut, w, h, x, y - 1)) +
                            (sampleClamped(cfa, w, h, x, y + 1) - sampleClamped(gOut, w, h, x, y + 1))
                        )
                        if (isRedRow) {
                            rOut[idx] = max(0f, g + dH)
                            bOut[idx] = max(0f, g + dV)
                        } else {
                            rOut[idx] = max(0f, g + dV)
                            bOut[idx] = max(0f, g + dH)
                        }
                    }
                }
            }
        }
    }
}
