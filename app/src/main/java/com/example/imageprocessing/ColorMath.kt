package com.example.imageprocessing

import android.graphics.Bitmap
import com.example.domain.model.ColorAdjustments
import com.example.domain.model.ColorGradingSettings
import com.example.domain.model.HSLSettings
import com.example.domain.model.LightAdjustments
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

object ColorMath {

    fun luminance(r: Float, g: Float, b: Float): Float =
        0.2126f * r + 0.7152f * g + 0.0722f * b

    /**
     * Converts sRGB [0..1] to HSL: H in [0..360), S in [0..1], L in [0..1].
     * Writes result into [out] array of size >= 3 to avoid heap allocations in pixel loops.
     */
    fun rgbToHsl(r: Float, g: Float, b: Float, out: FloatArray) {
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val l = (maxC + minC) * 0.5f
        val d = maxC - minC

        if (d < 1e-6f) {
            out[0] = 0f
            out[1] = 0f
            out[2] = l
            return
        }

        val s = if (l > 0.5f) d / (2f - maxC - minC) else d / (maxC + minC)
        var h = when (maxC) {
            r -> (g - b) / d + (if (g < b) 6f else 0f)
            g -> (b - r) / d + 2f
            else -> (r - g) / d + 4f
        }
        h *= 60f
        if (h < 0f) h += 360f
        if (h >= 360f) h -= 360f
        out[0] = h
        out[1] = s.coerceIn(0f, 1f)
        out[2] = l.coerceIn(0f, 1f)
    }

    /**
     * Converts HSL (H in [0..360), S in [0..1], L in [0..1]) to sRGB [0..1].
     */
    fun hslToRgb(h: Float, s: Float, l: Float, out: FloatArray) {
        if (s < 1e-6f) {
            out[0] = l
            out[1] = l
            out[2] = l
            return
        }
        val q = if (l < 0.5f) l * (1f + s) else l + s - l * s
        val p = 2f * l - q
        val hk = ((h % 360f) + 360f) % 360f / 360f
        out[0] = hueToRgb(p, q, hk + 1f / 3f)
        out[1] = hueToRgb(p, q, hk)
        out[2] = hueToRgb(p, q, hk - 1f / 3f)
    }

    private fun hueToRgb(p: Float, q: Float, tIn: Float): Float {
        var t = tIn
        if (t < 0f) t += 1f
        if (t > 1f) t -= 1f
        return when {
            t < 1f / 6f -> p + (q - p) * 6f * t
            t < 0.5f -> q
            t < 2f / 3f -> p + (q - p) * (2f / 3f - t) * 6f
            else -> p
        }
    }

    /**
     * Computes realistic luminance-preserving white balance channel multipliers
     * for temperature (-100..+100) and tint (-100..+100).
     */
    fun computeWhiteBalanceGains(temperature: Float, tint: Float, outGains: FloatArray) {
        val t = (temperature / 100f).coerceIn(-1f, 1f)
        val gShift = (tint / 100f).coerceIn(-1f, 1f)

        // Warm (+t) lifts R and gently warms G while attenuating B; Cool (-t) lifts B and attenuates R
        var rGain = 1f + t * 0.34f + gShift * 0.14f
        var gGain = 1f + t * 0.04f - gShift * 0.24f
        var bGain = 1f - t * 0.36f + gShift * 0.14f

        rGain = rGain.coerceIn(0.45f, 1.85f)
        gGain = gGain.coerceIn(0.45f, 1.85f)
        bGain = bGain.coerceIn(0.45f, 1.85f)

        // Preserve neutral gray luminance
        val lumNorm = 0.2126f * rGain + 0.7152f * gGain + 0.0722f * bGain
        if (lumNorm > 1e-4f) {
            rGain /= lumNorm
            gGain /= lumNorm
            bGain /= lumNorm
        }

        outGains[0] = rGain
        outGains[1] = gGain
        outGains[2] = bGain
    }

    /**
     * Smooth overlapping hue weight for 8-channel HSL mixer using raised cosine window.
     */
    fun hueChannelWeight(pixelHueDeg: Float, centerHueDeg: Float, halfWidthDeg: Float): Float {
        var dist = abs(pixelHueDeg - centerHueDeg)
        if (dist > 180f) dist = 360f - dist
        if (dist >= halfWidthDeg) return 0f
        val norm = dist / halfWidthDeg
        return 0.5f * (1f + cos(norm * Math.PI.toFloat()))
    }

    /**
     * Applies 8-channel HSL adjustment to an RGB pixel in-place via [rgb].
     */
    fun applyHsl(rgb: FloatArray, hsl: HSLSettings, scratchHsl: FloatArray) {
        rgbToHsl(rgb[0], rgb[1], rgb[2], scratchHsl)
        val h = scratchHsl[0]
        val s = scratchHsl[1]
        val l = scratchHsl[2]
        if (s < 0.01f) return

        // Half-widths tuned to each channel spacing for smooth, artifact-free overlap
        val wRed = hueChannelWeight(h, 0f, 36f)
        val wOrange = hueChannelWeight(h, 30f, 32f)
        val wYellow = hueChannelWeight(h, 60f, 45f)
        val wGreen = hueChannelWeight(h, 120f, 60f)
        val wAqua = hueChannelWeight(h, 180f, 55f)
        val wBlue = hueChannelWeight(h, 235f, 48f)
        val wPurple = hueChannelWeight(h, 275f, 42f)
        val wMagenta = hueChannelWeight(h, 320f, 42f)

        val dHue =
            wRed * hsl.red.hue + wOrange * hsl.orange.hue + wYellow * hsl.yellow.hue +
                wGreen * hsl.green.hue + wAqua * hsl.aqua.hue + wBlue * hsl.blue.hue +
                wPurple * hsl.purple.hue + wMagenta * hsl.magenta.hue

        val dSat =
            wRed * hsl.red.saturation + wOrange * hsl.orange.saturation + wYellow * hsl.yellow.saturation +
                wGreen * hsl.green.saturation + wAqua * hsl.aqua.saturation + wBlue * hsl.blue.saturation +
                wPurple * hsl.purple.saturation + wMagenta * hsl.magenta.saturation

        val dLum =
            wRed * hsl.red.luminance + wOrange * hsl.orange.luminance + wYellow * hsl.yellow.luminance +
                wGreen * hsl.green.luminance + wAqua * hsl.aqua.luminance + wBlue * hsl.blue.luminance +
                wPurple * hsl.purple.luminance + wMagenta * hsl.magenta.luminance

        if (abs(dHue) < 1e-4f && abs(dSat) < 1e-4f && abs(dLum) < 1e-4f) return

        val newH = ((h + (dHue / 100f) * 30f) % 360f + 360f) % 360f
        val satFactor = (1f + dSat / 100f).coerceIn(0f, 2f)
        val newS = (s * satFactor).coerceIn(0f, 1f)
        // Luminance shift weighted by saturation so neutral grays stay neutral
        val satMask = ToneCurveMath.smoothstep(0.03f, 0.25f, s)
        val newL = (l + (dLum / 100f) * 0.28f * satMask).coerceIn(0f, 1f)

        hslToRgb(newH, newS, newL, rgb)
    }

    /**
     * Applies 4-way Color Grading (Shadows, Midtones, Highlights, Global) with smooth luminance masks.
     */
    fun applyColorGrading(
        rgb: FloatArray,
        grading: ColorGradingSettings,
        tintRgbScratch: FloatArray
    ) {
        val intensity = (grading.intensity / 100f).coerceIn(0f, 1f)
        if (intensity <= 0.001f) return

        val lum = luminance(rgb[0], rgb[1], rgb[2])
        val balanceShift = (grading.balance / 100f) * 0.25f
        val blendWidth = 0.20f + (grading.blending / 100f) * 0.45f
        val pivot = (0.5f + balanceShift).coerceIn(0.15f, 0.85f)

        val wShadows = 1f - ToneCurveMath.smoothstep(pivot - blendWidth, pivot + blendWidth * 0.45f, lum)
        val wHighlights = ToneCurveMath.smoothstep(pivot - blendWidth * 0.45f, pivot + blendWidth, lum)
        val wMidtones = (1f - wShadows * 0.85f - wHighlights * 0.85f).coerceIn(0f, 1f)

        var addR = 0f
        var addG = 0f
        var addB = 0f
        var lumDelta = 0f

        fun accumulateWheel(hue: Float, sat: Float, wheelLum: Float, weight: Float) {
            if (weight <= 0.001f) return
            if (sat > 0.01f) {
                hslToRgb(hue, 1f, 0.5f, tintRgbScratch)
                // Convert tint to chrominance offset centered around 0
                val tintLum = luminance(tintRgbScratch[0], tintRgbScratch[1], tintRgbScratch[2])
                val strength = (sat / 100f) * 0.28f * weight * intensity
                addR += (tintRgbScratch[0] - tintLum) * strength
                addG += (tintRgbScratch[1] - tintLum) * strength
                addB += (tintRgbScratch[2] - tintLum) * strength
            }
            if (abs(wheelLum) > 0.01f) {
                lumDelta += (wheelLum / 100f) * 0.18f * weight * intensity
            }
        }

        accumulateWheel(grading.shadows.hue, grading.shadows.saturation, grading.shadows.luminance, wShadows)
        accumulateWheel(grading.midtones.hue, grading.midtones.saturation, grading.midtones.luminance, wMidtones)
        accumulateWheel(grading.highlights.hue, grading.highlights.saturation, grading.highlights.luminance, wHighlights)
        accumulateWheel(grading.global.hue, grading.global.saturation, grading.global.luminance, 0.7f)

        // Protect pure blacks/whites slightly so grading feels organic
        val edgeProtect = ToneCurveMath.smoothstep(0.0f, 0.06f, lum) * (1f - ToneCurveMath.smoothstep(0.94f, 1.0f, lum))
        rgb[0] = (rgb[0] + addR * (0.4f + 0.6f * edgeProtect) + lumDelta).coerceIn(0f, 1f)
        rgb[1] = (rgb[1] + addG * (0.4f + 0.6f * edgeProtect) + lumDelta).coerceIn(0f, 1f)
        rgb[2] = (rgb[2] + addB * (0.4f + 0.6f * edgeProtect) + lumDelta).coerceIn(0f, 1f)
    }

    /**
     * Analyzes a bitmap and returns recommended Auto Tone light adjustments based on real luminance percentiles.
     */
    fun analyzeAutoTone(bitmap: Bitmap): LightAdjustments {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return LightAdjustments()

        val hist = IntArray(256)
        val step = max(1, min(w, h) / 160)
        var total = 0
        var sumLum = 0.0

        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val p = bitmap.getPixel(x, y)
                val r = ((p shr 16) and 0xFF) / 255f
                val g = ((p shr 8) and 0xFF) / 255f
                val b = (p and 0xFF) / 255f
                val lum = luminance(r, g, b)
                val bin = (lum * 255f).toInt().coerceIn(0, 255)
                hist[bin]++
                sumLum += lum
                total++
                x += step
            }
            y += step
        }
        if (total == 0) return LightAdjustments()

        fun percentile(p: Float): Float {
            val target = (total * p).toInt()
            var acc = 0
            for (i in 0..255) {
                acc += hist[i]
                if (acc >= target) return i / 255f
            }
            return 1f
        }

        val p02 = percentile(0.02f)
        val p50 = percentile(0.50f)
        val p98 = percentile(0.98f)
        val mean = (sumLum / total).toFloat()

        // Gentle exposure nudge toward balanced 0.48 mean luminance
        val exposure = ((0.48f - mean) * 1.4f).coerceIn(-1.2f, 1.2f)
        // Pull down clipped highlights or lift flat highlights
        val highlights = when {
            p98 > 0.94f -> -28f
            p98 > 0.88f -> -14f
            p98 < 0.72f -> 15f
            else -> 0f
        }
        // Lift crushed shadows
        val shadows = when {
            p02 < 0.05f && p50 < 0.42f -> 28f
            p02 < 0.08f -> 16f
            p02 > 0.22f -> -12f
            else -> 6f
        }
        val dynamicRange = p98 - p02
        val contrast = when {
            dynamicRange < 0.55f -> 24f
            dynamicRange < 0.75f -> 12f
            dynamicRange > 0.92f -> -6f
            else -> 6f
        }
        val whites = if (p98 < 0.85f) ((0.90f - p98) * 90f).coerceIn(0f, 30f) else 0f
        val blacks = if (p02 > 0.12f) -((p02 - 0.05f) * 110f).coerceIn(0f, 30f) else 0f

        return LightAdjustments(
            exposure = (exposure * 100f).toInt() / 100f,
            contrast = contrast,
            highlights = highlights,
            shadows = shadows,
            whites = whites,
            blacks = blacks
        )
    }

    /**
     * Analyzes a bitmap using Gray World assumption to suggest Auto White Balance (temperature & tint).
     */
    fun analyzeAutoWhiteBalance(bitmap: Bitmap): Pair<Float, Float> {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return 0f to 0f

        val step = max(1, min(w, h) / 140)
        var sumR = 0.0
        var sumG = 0.0
        var sumB = 0.0
        var count = 0

        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val p = bitmap.getPixel(x, y)
                val r = ((p shr 16) and 0xFF) / 255f
                val g = ((p shr 8) and 0xFF) / 255f
                val b = (p and 0xFF) / 255f
                val lum = luminance(r, g, b)
                // Exclude clipped highlights and deep shadows for cleaner gray-world estimate
                if (lum in 0.08f..0.92f) {
                    sumR += r
                    sumG += g
                    sumB += b
                    count++
                }
                x += step
            }
            y += step
        }
        if (count == 0) return 0f to 0f

        return computeNeutralizingWb(
            (sumR / count).toFloat(),
            (sumG / count).toFloat(),
            (sumB / count).toFloat(),
            strength = 0.65f
        )
    }

    /**
     * Computes Temperature and Tint adjustments to neutralize a sampled RGB color (Eyedropper or AWB).
     */
    fun computeNeutralizingWb(r: Float, g: Float, b: Float, strength: Float = 1.0f): Pair<Float, Float> {
        val avg = ((r + g + b) / 3f).coerceAtLeast(0.05f)
        val blueVsRed = (b - r) / avg
        val greenCast = (g - (r + b) * 0.5f) / avg

        val temp = (blueVsRed * 110f * strength).coerceIn(-100f, 100f)
        val tint = (greenCast * 130f * strength).coerceIn(-100f, 100f)
        return temp to tint
    }

    fun srgbToLinear(c: Float): Float {
        val v = c.coerceIn(0f, 1f)
        return if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
    }

    fun linearToSrgb(c: Float): Float {
        val v = c.coerceIn(0f, 1f)
        return if (v <= 0.0031308f) v * 12.92f else (1.055f * v.pow(1f / 2.4f) - 0.055f)
    }

    /**
     * Applies exposure (in linear light), gamma, brightness, contrast, highlights, shadows,
     * whites, and blacks to a single sRGB pixel [0..1] in-place.
     */
    fun applyLightAdjustments(rgb: FloatArray, light: LightAdjustments) {
        var r = rgb[0]
        var g = rgb[1]
        var b = rgb[2]

        // 1. Linear-light Exposure in EV with smooth highlight shoulder roll-off
        if (abs(light.exposure) > 0.001f) {
            val evMult = 2f.pow(light.exposure)
            r = linearToSrgb(filmicLinearScale(srgbToLinear(r) * evMult))
            g = linearToSrgb(filmicLinearScale(srgbToLinear(g) * evMult))
            b = linearToSrgb(filmicLinearScale(srgbToLinear(b) * evMult))
        }

        // 2. Gamma correction
        if (abs(light.gamma) > 0.01f) {
            val gammaExp = 2f.pow(-light.gamma / 100f)
            r = r.coerceIn(0f, 1f).pow(gammaExp)
            g = g.coerceIn(0f, 1f).pow(gammaExp)
            b = b.coerceIn(0f, 1f).pow(gammaExp)
        }

        // 3. Brightness (gentle midtone lift/drop preserving black & white anchors)
        if (abs(light.brightness) > 0.01f) {
            val br = (light.brightness / 100f) * 0.35f
            r = (r + br * (1f - r * 0.45f) * (0.35f + 0.65f * r)).coerceIn(0f, 1f)
            g = (g + br * (1f - g * 0.45f) * (0.35f + 0.65f * g)).coerceIn(0f, 1f)
            b = (b + br * (1f - b * 0.45f) * (0.35f + 0.65f * b)).coerceIn(0f, 1f)
        }

        // 4. Region-based Tonal Masks (Shadows, Highlights, Blacks, Whites)
        val hasTonal = abs(light.highlights) > 0.01f || abs(light.shadows) > 0.01f ||
            abs(light.whites) > 0.01f || abs(light.blacks) > 0.01f
        if (hasTonal) {
            val lum = luminance(r, g, b)
            var deltaLum = 0f

            if (abs(light.shadows) > 0.01f) {
                val shadowMask = (1f - ToneCurveMath.smoothstep(0.05f, 0.58f, lum)) *
                    ToneCurveMath.smoothstep(0.0f, 0.03f, lum + 0.02f)
                deltaLum += (light.shadows / 100f) * 0.36f * shadowMask
            }
            if (abs(light.highlights) > 0.01f) {
                val highlightMask = ToneCurveMath.smoothstep(0.42f, 0.95f, lum)
                deltaLum += (light.highlights / 100f) * 0.36f * highlightMask
            }
            if (abs(light.blacks) > 0.01f) {
                val blackMask = 1f - ToneCurveMath.smoothstep(0.0f, 0.30f, lum)
                deltaLum += (light.blacks / 100f) * 0.25f * blackMask
            }
            if (abs(light.whites) > 0.01f) {
                val whiteMask = ToneCurveMath.smoothstep(0.70f, 1.0f, lum)
                deltaLum += (light.whites / 100f) * 0.25f * whiteMask
            }

            if (abs(deltaLum) > 1e-5f) {
                val targetLum = (lum + deltaLum).coerceIn(0f, 1f)
                if (lum > 1e-4f) {
                    val ratio = targetLum / lum
                    val mulR = r * ratio
                    val mulG = g * ratio
                    val mulB = b * ratio
                    val addR = r + deltaLum
                    val addG = g + deltaLum
                    val addB = b + deltaLum
                    val blend = 0.65f
                    r = (mulR * blend + addR * (1f - blend)).coerceIn(0f, 1f)
                    g = (mulG * blend + addG * (1f - blend)).coerceIn(0f, 1f)
                    b = (mulB * blend + addB * (1f - blend)).coerceIn(0f, 1f)
                } else {
                    r = (r + deltaLum).coerceIn(0f, 1f)
                    g = (g + deltaLum).coerceIn(0f, 1f)
                    b = (b + deltaLum).coerceIn(0f, 1f)
                }
            }
        }

        // 5. S-curve Contrast around 0.5 midtone pivot
        if (abs(light.contrast) > 0.01f) {
            val c = (light.contrast / 100f).coerceIn(-1f, 1f)
            r = applySCurveContrast(r, c)
            g = applySCurveContrast(g, c)
            b = applySCurveContrast(b, c)
        }

        rgb[0] = r.coerceIn(0f, 1f)
        rgb[1] = g.coerceIn(0f, 1f)
        rgb[2] = b.coerceIn(0f, 1f)
    }

    private fun filmicLinearScale(v: Float): Float {
        if (v <= 0f) return 0f
        if (v <= 0.72f) return v
        // Soft shoulder roll-off in linear light above 0.72 to preserve highlight detail
        val excess = v - 0.72f
        return (0.72f + 0.28f * (excess / (excess + 0.28f))).coerceIn(0f, 1f)
    }

    private fun applySCurveContrast(v: Float, c: Float): Float {
        val x = v.coerceIn(0f, 1f)
        val sCurve = x * x * (3f - 2f * x)
        return if (c >= 0f) {
            (x + (sCurve - x) * c * 1.15f).coerceIn(0f, 1f)
        } else {
            // Pull gently toward 0.5 mid-gray for negative contrast
            (x + (0.5f - x) * (-c * 0.65f)).coerceIn(0f, 1f)
        }
    }

    /**
     * Applies Vibrance (adaptive saturation with skin-tone protection), Saturation, and B&W conversion.
     */
    fun applyVibranceAndSaturation(rgb: FloatArray, color: ColorAdjustments) {
        var r = rgb[0]
        var g = rgb[1]
        var b = rgb[2]

        if (color.isBlackAndWhite) {
            val gray = luminance(r, g, b).coerceIn(0f, 1f)
            rgb[0] = gray
            rgb[1] = gray
            rgb[2] = gray
            return
        }

        if (abs(color.vibrance) > 0.01f) {
            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            val avg = (r + g + b) / 3f
            val sat = maxC - minC
            // Skin tone protection: warm pixels where R > G > B receive attenuated boost
            val isSkinLike = if (r > g && g > b && (r - b) > 0.05f) 0.45f else 1.0f
            val amt = (color.vibrance / 100f) * (1f - sat) * isSkinLike * 0.85f
            r = (r + (r - avg) * amt).coerceIn(0f, 1f)
            g = (g + (g - avg) * amt).coerceIn(0f, 1f)
            b = (b + (b - avg) * amt).coerceIn(0f, 1f)
        }

        if (abs(color.saturation) > 0.01f) {
            val lum = luminance(r, g, b)
            val factor = (1f + color.saturation / 100f).coerceIn(0f, 2.2f)
            r = (lum + (r - lum) * factor).coerceIn(0f, 1f)
            g = (lum + (g - lum) * factor).coerceIn(0f, 1f)
            b = (lum + (b - lum) * factor).coerceIn(0f, 1f)
        }

        rgb[0] = r
        rgb[1] = g
        rgb[2] = b
    }
}
