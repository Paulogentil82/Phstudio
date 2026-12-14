package com.example.hdr

import com.example.domain.model.GamutMappingIntent
import com.example.domain.model.HdrColorSpace
import kotlin.math.max
import kotlin.math.min

/**
 * Wide-gamut to target-gamut mapping engine for PH Studio 1.7.
 *
 * Supports four rendering intents in linear RGB space:
 * - [GamutMappingIntent.RELATIVE_COLORIMETRIC]: exact in-gamut preservation; hard clip out-of-gamut.
 * - [GamutMappingIntent.PERCEPTUAL_COMPRESSION]: smooth soft knee pulling highly saturated wide-gamut
 *   colors gracefully toward the target gamut boundary without harsh flat-clipping bands.
 * - [GamutMappingIntent.LUMINANCE_PRESERVING_CHROMA]: projects out-of-gamut colors toward their
 *   achromatic luminance axis `Y` so perceived brightness stays constant while chroma fits the gamut.
 * - [GamutMappingIntent.HUE_PRESERVING_GAMUT]: scales chroma along constant hue toward the target
 *   gamut boundary (preserving hue angle while preventing channel inversion/shifts on deep blues/reds).
 */
object GamutMappingEngine {

    /**
     * Returns `true` if a linear RGB triplet in [targetSpace] falls outside the displayable
     * target chromaticity cube `[0..upperLimit]` (negative channel values indicate out-of-gamut
     * chromaticity in target primaries; values > upperLimit indicate highlight excursion).
     */
    fun isOutOfGamut(r: Float, g: Float, b: Float, upperLimit: Float = 1.0f): Boolean =
        r < -1e-4f || g < -1e-4f || b < -1e-4f || r > upperLimit + 1e-4f || g > upperLimit + 1e-4f || b > upperLimit + 1e-4f

    /**
     * Maps a linear RGB color in [targetSpace] into `[0..upperLimit]` using [intent].
     * Writes mapped linear RGB to [outRgb] and returns `true` if the input color was out of gamut.
     */
    fun mapLinearPixel(
        r: Float,
        g: Float,
        b: Float,
        targetSpace: HdrColorSpace,
        intent: GamutMappingIntent,
        outRgb: FloatArray,
        upperLimit: Float = 1.0f
    ): Boolean {
        val oog = isOutOfGamut(r, g, b, upperLimit)
        if (!oog && intent != GamutMappingIntent.PERCEPTUAL_COMPRESSION) {
            outRgb[0] = r.coerceIn(0f, upperLimit)
            outRgb[1] = g.coerceIn(0f, upperLimit)
            outRgb[2] = b.coerceIn(0f, upperLimit)
            return false
        }

        val w = ColorManagementEngine.luminanceWeights(targetSpace)
        val lum = (w[0] * r + w[1] * g + w[2] * b).coerceIn(0f, upperLimit)

        when (intent) {
            GamutMappingIntent.RELATIVE_COLORIMETRIC -> {
                outRgb[0] = r.coerceIn(0f, upperLimit)
                outRgb[1] = g.coerceIn(0f, upperLimit)
                outRgb[2] = b.coerceIn(0f, upperLimit)
            }

            GamutMappingIntent.LUMINANCE_PRESERVING_CHROMA -> {
                // Find largest t in [0..1] such that lum + t * (c - lum) lies within [0..upperLimit]
                val t = maxInGamutScaleAroundAnchor(r, g, b, lum, upperLimit)
                outRgb[0] = (lum + t * (r - lum)).coerceIn(0f, upperLimit)
                outRgb[1] = (lum + t * (g - lum)).coerceIn(0f, upperLimit)
                outRgb[2] = (lum + t * (b - lum)).coerceIn(0f, upperLimit)
            }

            GamutMappingIntent.HUE_PRESERVING_GAMUT -> {
                // Smoothly pull out-of-gamut negatives/excess toward luminance while keeping exact hue vector
                val minC = min(r, min(g, b))
                val maxC = max(r, max(g, b))
                if (minC < 0f || maxC > upperLimit) {
                    val anchor = lum.coerceIn(0f, upperLimit)
                    val t = maxInGamutScaleAroundAnchor(r, g, b, anchor, upperLimit)
                    // Preserve exact hue ray (c - anchor)
                    outRgb[0] = (anchor + t * (r - anchor)).coerceIn(0f, upperLimit)
                    outRgb[1] = (anchor + t * (g - anchor)).coerceIn(0f, upperLimit)
                    outRgb[2] = (anchor + t * (b - anchor)).coerceIn(0f, upperLimit)
                } else {
                    outRgb[0] = r
                    outRgb[1] = g
                    outRgb[2] = b
                }
            }

            GamutMappingIntent.PERCEPTUAL_COMPRESSION -> {
                // Soft-knee gamut compression inspired by ACES Reference Gamut Compression:
                // compresses outer 18% of chroma smoothly into gamut so gradients remain smooth.
                val anchor = lum.coerceIn(0f, upperLimit)
                val dr = r - anchor
                val dg = g - anchor
                val db = b - anchor
                val maxDist = max(
                    max(
                        if (dr < 0f && anchor > 1e-6f) -dr / anchor else if (dr > 0f && upperLimit - anchor > 1e-6f) dr / (upperLimit - anchor) else 0f,
                        if (dg < 0f && anchor > 1e-6f) -dg / anchor else if (dg > 0f && upperLimit - anchor > 1e-6f) dg / (upperLimit - anchor) else 0f
                    ),
                    if (db < 0f && anchor > 1e-6f) -db / anchor else if (db > 0f && upperLimit - anchor > 1e-6f) db / (upperLimit - anchor) else 0f
                )
                val threshold = 0.82f
                val scale = if (maxDist <= threshold) {
                    1.0f
                } else {
                    // Asymptotic Reinhard-like compression from [threshold, inf) -> [threshold, 1.0)
                    val excess = maxDist - threshold
                    val compressed = threshold + (1.0f - threshold) * (excess / (excess + (1.0f - threshold)))
                    (compressed / maxDist).coerceIn(0f, 1f)
                }
                outRgb[0] = (anchor + scale * dr).coerceIn(0f, upperLimit)
                outRgb[1] = (anchor + scale * dg).coerceIn(0f, upperLimit)
                outRgb[2] = (anchor + scale * db).coerceIn(0f, upperLimit)
            }
        }
        return oog
    }

    private fun maxInGamutScaleAroundAnchor(
        r: Float,
        g: Float,
        b: Float,
        anchor: Float,
        upperLimit: Float
    ): Float {
        var t = 1.0f
        val channels = floatArrayOf(r, g, b)
        for (c in channels) {
            val d = c - anchor
            if (d < -1e-6f && c < 0f) {
                t = min(t, anchor / -d)
            } else if (d > 1e-6f && c > upperLimit) {
                t = min(t, (upperLimit - anchor) / d)
            }
        }
        return t.coerceIn(0f, 1f)
    }
}
