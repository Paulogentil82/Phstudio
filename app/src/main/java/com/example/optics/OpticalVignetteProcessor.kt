package com.example.optics

import com.example.domain.model.OpticalVignetteSettings
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow

/**
 * Technical linear-light **Optical Vignetting Compensation** processor for PH Studio 1.6.
 *
 * Strictly distinct from the creative vignette effect (`EffectsSettings.vignette`):
 * - Operates in linear light (applying exact IEC 61966-2-1 sRGB EOTF/OETF on sRGB inputs, or direct
 *   linear scaling when already in linear light).
 * - Supports both calibrated Lensfun `pa` polynomial falloff (`gain = 1 / (1 + k1*r^2 + k2*r^4 + k3*r^6)`)
 *   and smooth manual radial illumination compensation with adjustable midpoint and optical center.
 * - Enforces [OpticalVignetteSettings.maxGainLinear] and smooth highlight roll-off protection so
 *   bright sky corners do not clip harshly and noisy shadow corners do not blow up.
 */
object OpticalVignetteProcessor {

    /**
     * Applies optical vignetting compensation in-place on a 32-bit float tile `(originX, originY, tileW, tileH)`
     * inside a full frame `(fullW, fullH)`.
     *
     * @param isAlreadyLinear true when buffer is scene-linear (RAW linear stage), false when sRGB-encoded.
     */
    fun applyOpticalVignetteTile(
        rBuf: FloatArray,
        gBuf: FloatArray,
        bBuf: FloatArray,
        tileW: Int,
        tileH: Int,
        originX: Int,
        originY: Int,
        fullW: Int,
        fullH: Int,
        settings: OpticalVignetteSettings,
        isAlreadyLinear: Boolean = false
    ) {
        if (settings.isNeutral()) return
        val strength = (settings.intensity / 100f).coerceIn(0f, 2f)
        if (strength <= 0.001f) return

        val cx = settings.opticalCenterX.coerceIn(0.35f, 0.65f) * (fullW - 1)
        val cy = settings.opticalCenterY.coerceIn(0.35f, 0.65f) * (fullH - 1)
        val halfDiag = (hypot(fullW.toDouble(), fullH.toDouble()) * 0.5).toFloat().coerceAtLeast(1f)
        val invHalfDiag = 1f / halfDiag

        val hasPoly = abs(settings.k1) > 1e-5f || abs(settings.k2) > 1e-5f || abs(settings.k3) > 1e-5f
        val manualAmt = (settings.amount / 100f) * strength
        val midpointNorm = (settings.midpoint / 100f).coerceIn(0.05f, 0.95f)
        val maxGain = settings.maxGainLinear.coerceIn(1.1f, 4.0f)
        val minGain = (1f / maxGain).coerceAtLeast(0.25f)

        for (y in 0 until tileH) {
            val dy = (originY + y - cy) * invHalfDiag
            val dy2 = dy * dy
            val rowOff = y * tileW
            for (x in 0 until tileW) {
                val dx = (originX + x - cx) * invHalfDiag
                val r2 = dx * dx + dy2
                if (r2 < 1e-6f) continue

                var gain = 1f
                if (hasPoly) {
                    val r4 = r2 * r2
                    val r6 = r4 * r2
                    // Lensfun `pa` model describes falloff: I_measured = I_true * (1 + k1*r^2 + k2*r^4 + k3*r^6)
                    val falloff = (1f + settings.k1 * r2 + settings.k2 * r4 + settings.k3 * r6).coerceIn(0.15f, 3.0f)
                    val polyGain = 1f / falloff
                    // Blend by intensity strength
                    gain *= 1f + (polyGain - 1f) * strength
                }

                if (abs(manualAmt) > 1e-4f) {
                    val r = kotlin.math.sqrt(r2).coerceIn(0f, 1.3f)
                    // Smooth radial onset controlled by midpoint
                    val onset = ((r - midpointNorm * 0.45f) / (1f - midpointNorm * 0.45f).coerceAtLeast(0.1f))
                        .coerceIn(0f, 1.4f)
                    val curve = onset * onset * (0.65f + 0.35f * onset * onset)
                    // Positive manualAmt lifts dark corners (up to +1.8 stops linear gain); negative darkens
                    val manualGain = if (manualAmt >= 0f) {
                        1f + manualAmt * 1.45f * curve
                    } else {
                        1f / (1f + (-manualAmt) * 1.45f * curve)
                    }
                    gain *= manualGain
                }

                gain = gain.coerceIn(minGain, maxGain)
                if (abs(gain - 1f) < 1e-4f) continue

                val idx = rowOff + x
                val rIn = rBuf[idx].coerceAtLeast(0f)
                val gIn = gBuf[idx].coerceAtLeast(0f)
                val bIn = bBuf[idx].coerceAtLeast(0f)

                val linR = if (isAlreadyLinear) rIn else srgbToLinear(rIn)
                val linG = if (isAlreadyLinear) gIn else srgbToLinear(gIn)
                val linB = if (isAlreadyLinear) bIn else srgbToLinear(bIn)

                // Soft highlight protection when lifting corners so bright sky doesn't hard-clip to flat white
                val effGain = if (gain > 1f) {
                    val peak = max(linR, max(linG, linB))
                    if (peak > 0.72f) {
                        val t = ((peak - 0.72f) / 0.28f).coerceIn(0f, 1f)
                        val rolloff = 1f - 0.65f * t * t
                        1f + (gain - 1f) * rolloff
                    } else gain
                } else gain

                val outLinR = (linR * effGain).coerceAtLeast(0f)
                val outLinG = (linG * effGain).coerceAtLeast(0f)
                val outLinB = (linB * effGain).coerceAtLeast(0f)

                if (isAlreadyLinear) {
                    rBuf[idx] = outLinR
                    gBuf[idx] = outLinG
                    bBuf[idx] = outLinB
                } else {
                    rBuf[idx] = linearToSrgb(outLinR).coerceIn(0f, 1f)
                    gBuf[idx] = linearToSrgb(outLinG).coerceIn(0f, 1f)
                    bBuf[idx] = linearToSrgb(outLinB).coerceIn(0f, 1f)
                }
            }
        }
    }

    fun srgbToLinear(c: Float): Float {
        val x = c.coerceIn(0f, 1f)
        return if (x <= 0.04045f) x / 12.92f else ((x + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }

    fun linearToSrgb(c: Float): Float {
        val x = c.coerceIn(0f, 1f)
        return if (x <= 0.0031308f) x * 12.92f else (1.055 * x.toDouble().pow(1.0 / 2.4) - 0.055).toFloat()
    }
}
