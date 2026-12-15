package com.example.aimask

import com.example.imageprocessing.ColorMath
import com.example.imageprocessing.EffectsProcessor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * High-precision 32-bit float **Optical Depth / Background Blur (Bokeh)** processor.
 *
 * Uses premultiplied alpha-normalized multi-pass separable blurring (`blur(RGB * blurMask) / blur(blurMask)`)
 * so unmasked foreground subject pixels never bleed color halos into the blurred background,
 * combined with specular highlight bokeh boosting and resolution-aware radius scaling so interactive
 * previews and full-resolution 12 MP–50 MP / 16-bit RAW exports stay visually consistent.
 */
object BackgroundBlurProcessor {

    /**
     * Computes resolution-scaled blur radius in pixels for a given blur [strength] (`0..100`)
     * and full image dimensions. Used by both blur execution and tiled halo computation.
     */
    fun computeBlurRadiusPx(strength: Float, fullW: Int, fullH: Int): Int {
        if (strength <= 0.5f) return 0
        val norm = (strength / 100f).coerceIn(0f, 1f)
        val scale = EffectsProcessor.resolutionScale(fullW, fullH)
        return max(2, (norm * 22f * scale).roundToInt()).coerceAtMost(56)
    }

    private fun firstPassRadius(radius: Int): Int = max(1, (radius * 0.62f).roundToInt())

    fun dependencyRadius(strength: Float, width: Int, height: Int): Int {
        val radius = computeBlurRadiusPx(strength, width, height)
        if (radius == 0) return 0
        val first = firstPassRadius(radius)
        return first + max(1, radius - first / 2)
    }

    /**
     * Applies edge-protected optical background blur directly on 32-bit float RGB tile buffers
     * (`rBuf`, `gBuf`, `bBuf`) weighted by per-pixel [maskWeights] (`0f..1f`, where `1f` = fully blurred).
     */
    fun applyMaskedBokehBlurFloat(
        rBuf: FloatArray,
        gBuf: FloatArray,
        bBuf: FloatArray,
        maskWeights: FloatArray,
        tileW: Int,
        tileH: Int,
        fullW: Int,
        fullH: Int,
        blurStrength: Float,
        bokehHighlightBoost: Float,
        edgeProtection: Float,
        scratchTmp: FloatArray? = null
    ) {
        val radius = computeBlurRadiusPx(blurStrength, fullW, fullH)
        if (radius <= 0) return

        val count = tileW * tileH
        val edgeProtect = (edgeProtection / 100f).coerceIn(0f, 1f)
        val bokehBoost = (bokehHighlightBoost / 100f).coerceIn(0f, 1f)

        // Build premultiplied weight buffer so sharp foreground subject colors (maskWeight ~ 0)
        // contribute zero color bleed into the blurred background when edgeProtection is high.
        val weightBuf = FloatArray(count)
        val pr = FloatArray(count)
        val pg = FloatArray(count)
        val pb = FloatArray(count)

        for (i in 0 until count) {
            val mw = maskWeights[i].coerceIn(0f, 1f)
            // With edgeProtection=1.0, foreground pixels (mw < 0.05) get weight 0.0001 -> zero halo bleed
            val sampleWeight = (1f - edgeProtect) + edgeProtect * mw
            weightBuf[i] = sampleWeight

            // Specular highlight boost in bokeh domain (emulates optical lens highlight circles)
            var r = rBuf[i]
            var g = gBuf[i]
            var b = bBuf[i]
            if (bokehBoost > 0.02f && mw > 0.05f) {
                val lum = ColorMath.luminance(r, g, b)
                if (lum > 0.68f) {
                    val excess = ((lum - 0.68f) / 0.32f).coerceIn(0f, 1f)
                    val boost = 1f + excess * excess * bokehBoost * 0.85f
                    r = min(1.8f, r * boost)
                    g = min(1.8f, g * boost)
                    b = min(1.8f, b * boost)
                }
            }
            pr[i] = r * sampleWeight
            pg[i] = g * sampleWeight
            pb[i] = b * sampleWeight
        }

        // Two-pass separable box blur approximates a smooth optical Gaussian/disc PSF in O(N)
        val rPass1 = firstPassRadius(radius)
        val rPass2 = max(1, radius - rPass1 / 2)
        val tmp = if (scratchTmp != null && scratchTmp.size >= count) scratchTmp else FloatArray(count)

        val blurW1 = EffectsProcessor.boxBlurChannel(weightBuf, tileW, tileH, rPass1, tmpOut = tmp)
        val blurW = EffectsProcessor.boxBlurChannel(blurW1, tileW, tileH, rPass2, tmpOut = tmp)

        val blurR1 = EffectsProcessor.boxBlurChannel(pr, tileW, tileH, rPass1, tmpOut = tmp)
        val blurR = EffectsProcessor.boxBlurChannel(blurR1, tileW, tileH, rPass2, tmpOut = tmp)

        val blurG1 = EffectsProcessor.boxBlurChannel(pg, tileW, tileH, rPass1, tmpOut = tmp)
        val blurG = EffectsProcessor.boxBlurChannel(blurG1, tileW, tileH, rPass2, tmpOut = tmp)

        val blurB1 = EffectsProcessor.boxBlurChannel(pb, tileW, tileH, rPass1, tmpOut = tmp)
        val blurB = EffectsProcessor.boxBlurChannel(blurB1, tileW, tileH, rPass2, tmpOut = tmp)

        // Composite normalized optical blur over original pixels strictly proportional to maskWeight
        for (i in 0 until count) {
            val mw = maskWeights[i].coerceIn(0f, 1f)
            if (mw <= 0.002f) continue
            val normW = blurW[i].coerceAtLeast(1e-4f)
            val br = (blurR[i] / normW).coerceIn(0f, 1f)
            val bg = (blurG[i] / normW).coerceIn(0f, 1f)
            val bb = (blurB[i] / normW).coerceIn(0f, 1f)

            rBuf[i] = (rBuf[i] * (1f - mw) + br * mw).coerceIn(0f, 1f)
            gBuf[i] = (gBuf[i] * (1f - mw) + bg * mw).coerceIn(0f, 1f)
            bBuf[i] = (bBuf[i] * (1f - mw) + bb * mw).coerceIn(0f, 1f)
        }
    }
}
