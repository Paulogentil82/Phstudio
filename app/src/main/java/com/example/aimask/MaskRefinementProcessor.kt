package com.example.aimask

import com.example.domain.model.MaskCompositionOp
import com.example.domain.model.MaskRefinementSettings
import com.example.imageprocessing.EffectsProcessor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure 32-bit floating-point mask refinement & composition processor:
 * - Confidence threshold & matte contrast shaping
 * - Separable morphological dilation (expand) and erosion (contract)
 * - Multi-pass separable Gaussian-approximating feathering
 * - Edge-aware Guided Filter (He et al.) guided by underlying image luminance so mask edges
 *   align cleanly to fine hair, clothing, and skyline contours without haloing
 * - Boolean / continuous mask composition (ADD, SUBTRACT, INTERSECT)
 */
object MaskRefinementProcessor {

    /**
     * Combines two continuous `[0..1]` mask weights according to [operation].
     */
    fun combineWeight(base: Float, other: Float, operation: MaskCompositionOp): Float {
        val a = base.coerceIn(0f, 1f)
        val b = other.coerceIn(0f, 1f)
        return when (operation) {
            MaskCompositionOp.ADD -> max(a, b)
            MaskCompositionOp.SUBTRACT -> (a * (1f - b)).coerceIn(0f, 1f)
            MaskCompositionOp.INTERSECT -> (a * b).coerceIn(0f, 1f)
        }
    }

    /**
     * Refines a continuous alpha matte [source] according to [refinement], optionally guided by
     * single-channel luminance [guideLuma] of the same dimensions for edge-aware matting.
     */
    fun refineMask(
        source: FloatMaskBuffer,
        refinement: MaskRefinementSettings,
        guideLuma: FloatArray? = null
    ): FloatMaskBuffer {
        if (refinement.isDefault()) return source.copy()

        val w = source.width
        val h = source.height
        val count = w * h
        var curr = source.alpha.copyOf()

        // 1. Threshold & Contrast shaping around confidence midpoint
        val threshold = refinement.threshold.coerceIn(0.05f, 0.95f)
        val contrastNorm = (refinement.contrast / 100f).coerceIn(-1f, 1f)
        if (abs(threshold - 0.5f) > 0.001f || abs(contrastNorm) > 0.005f) {
            val slope = if (contrastNorm >= 0f) {
                1f + contrastNorm * 6f
            } else {
                1f / (1f - contrastNorm * 2.5f)
            }
            for (i in 0 until count) {
                val shifted = (curr[i] - threshold) * slope + 0.5f
                curr[i] = shifted.coerceIn(0f, 1f)
            }
        }

        // 2. Morphological Expand (dilation) or Contract (erosion)
        val morphRadius = refinement.expandContract.roundToInt().coerceIn(-16, 16)
        if (morphRadius > 0) {
            curr = separableMorphology(curr, w, h, morphRadius, dilate = true)
        } else if (morphRadius < 0) {
            curr = separableMorphology(curr, w, h, -morphRadius, dilate = false)
        }

        // 3. Edge-Aware Guided Filter (when guide luminance is provided and smoothness > 0)
        val edgeSmooth = (refinement.edgeSmoothness / 100f).coerceIn(0f, 1f)
        if (edgeSmooth > 0.01f && guideLuma != null && guideLuma.size == count) {
            val radius = max(2, (3f + edgeSmooth * 6f).roundToInt()).coerceAtMost(10)
            val eps = 0.0008f + (1f - edgeSmooth) * 0.01f
            val guided = guidedFilterGrayscale(guideLuma, curr, w, h, radius, eps)
            val blend = (0.35f + edgeSmooth * 0.65f).coerceIn(0f, 1f)
            for (i in 0 until count) {
                curr[i] = (curr[i] * (1f - blend) + guided[i] * blend).coerceIn(0f, 1f)
            }
        } else if (edgeSmooth > 0.01f) {
            // Without guide image, apply subtle edge-preserving smooth
            val r = max(1, (edgeSmooth * 3f).roundToInt())
            curr = EffectsProcessor.boxBlurChannel(curr, w, h, r)
        }

        // 4. Multi-pass separable feathering (approximates smooth Gaussian blur)
        val featherPx = refinement.featherRadius.roundToInt().coerceIn(0, 32)
        if (featherPx > 0) {
            val tmp = FloatArray(count)
            val r1 = max(1, (featherPx * 0.65f).roundToInt())
            val pass1 = EffectsProcessor.boxBlurChannel(curr, w, h, r1, tmpOut = tmp)
            curr = EffectsProcessor.boxBlurChannel(pass1, w, h, max(1, featherPx - r1 / 2), tmpOut = tmp)
        }

        // 5. Overall mask density scaling
        val density = (refinement.density / 100f).coerceIn(0f, 1f)
        if (density < 0.999f) {
            for (i in 0 until count) {
                curr[i] = (curr[i] * density).coerceIn(0f, 1f)
            }
        }

        return FloatMaskBuffer(w, h, curr)
    }

    /**
     * Separable O(N * radius) grayscale morphological dilation (`dilate = true`) or erosion (`false`).
     */
    fun separableMorphology(
        src: FloatArray,
        width: Int,
        height: Int,
        radius: Int,
        dilate: Boolean
    ): FloatArray {
        val r = radius.coerceAtLeast(1)
        val tmp = FloatArray(width * height)
        val dst = FloatArray(width * height)

        // Horizontal pass
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val x0 = max(0, x - r)
                val x1 = min(width - 1, x + r)
                var best = src[row + x0]
                if (dilate) {
                    for (sx in x0 + 1..x1) {
                        val v = src[row + sx]
                        if (v > best) best = v
                    }
                } else {
                    for (sx in x0 + 1..x1) {
                        val v = src[row + sx]
                        if (v < best) best = v
                    }
                }
                tmp[row + x] = best
            }
        }

        // Vertical pass
        for (x in 0 until width) {
            for (y in 0 until height) {
                val y0 = max(0, y - r)
                val y1 = min(height - 1, y + r)
                var best = tmp[y0 * width + x]
                if (dilate) {
                    for (sy in y0 + 1..y1) {
                        val v = tmp[sy * width + x]
                        if (v > best) best = v
                    }
                } else {
                    for (sy in y0 + 1..y1) {
                        val v = tmp[sy * width + x]
                        if (v < best) best = v
                    }
                }
                dst[y * width + x] = best
            }
        }
        return dst
    }

    /**
     * Fast O(N) Edge-Aware Guided Filter (He, Sun, Tang 2010) using box mean filters.
     * Aligns soft alpha matte [p] to edges present in grayscale luminance guide [guide].
     */
    fun guidedFilterGrayscale(
        guide: FloatArray,
        p: FloatArray,
        width: Int,
        height: Int,
        radius: Int,
        eps: Float
    ): FloatArray {
        val count = width * height
        val tmp = FloatArray(count)
        val meanI = EffectsProcessor.boxBlurChannel(guide, width, height, radius, tmpOut = tmp)
        val meanP = EffectsProcessor.boxBlurChannel(p, width, height, radius, tmpOut = tmp)

        val ii = FloatArray(count)
        val ip = FloatArray(count)
        for (i in 0 until count) {
            val gi = guide[i]
            ii[i] = gi * gi
            ip[i] = gi * p[i]
        }
        val corrI = EffectsProcessor.boxBlurChannel(ii, width, height, radius, tmpOut = tmp)
        val corrIP = EffectsProcessor.boxBlurChannel(ip, width, height, radius, tmpOut = tmp)

        val a = FloatArray(count)
        val b = FloatArray(count)
        for (i in 0 until count) {
            val mi = meanI[i]
            val mp = meanP[i]
            val varI = max(0f, corrI[i] - mi * mi)
            val covIP = corrIP[i] - mi * mp
            val ai = covIP / (varI + eps)
            a[i] = ai
            b[i] = mp - ai * mi
        }

        val meanA = EffectsProcessor.boxBlurChannel(a, width, height, radius, tmpOut = tmp)
        val meanB = EffectsProcessor.boxBlurChannel(b, width, height, radius, tmpOut = tmp)

        val out = FloatArray(count)
        for (i in 0 until count) {
            out[i] = (meanA[i] * guide[i] + meanB[i]).coerceIn(0f, 1f)
        }
        return out
    }
}
