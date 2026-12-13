package com.example.imageprocessing

import com.example.domain.model.DetailSettings
import com.example.domain.model.EffectsSettings
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

object EffectsProcessor {

    /**
     * Separable O(N) sliding-window box blur on a single float channel (luminance or R/G/B).
     */
    fun boxBlurChannel(src: FloatArray, width: Int, height: Int, radius: Int): FloatArray {
        val r = radius.coerceAtLeast(1)
        val tmp = FloatArray(width * height)
        val dst = FloatArray(width * height)
        val window = (2 * r + 1).toFloat()

        // Horizontal pass
        for (y in 0 until height) {
            val rowOffset = y * width
            var sum = 0f
            for (dx in -r..r) {
                val sx = dx.coerceIn(0, width - 1)
                sum += src[rowOffset + sx]
            }
            for (x in 0 until width) {
                tmp[rowOffset + x] = sum / window
                val removeX = (x - r).coerceIn(0, width - 1)
                val addX = (x + r + 1).coerceIn(0, width - 1)
                sum += src[rowOffset + addX] - src[rowOffset + removeX]
            }
        }

        // Vertical pass
        for (x in 0 until width) {
            var sum = 0f
            for (dy in -r..r) {
                val sy = dy.coerceIn(0, height - 1)
                sum += tmp[sy * width + x]
            }
            for (y in 0 until height) {
                dst[y * width + x] = sum / window
                val removeY = (y - r).coerceIn(0, height - 1)
                val addY = (y + r + 1).coerceIn(0, height - 1)
                sum += tmp[addY * width + x] - tmp[removeY * width + x]
            }
        }
        return dst
    }

    /**
     * Applies spatial photographic effects: Texture, Clarity, Dehaze, Soft Glow, Vignette, Matte, and deterministic Film Grain.
     */
    fun applyEffects(
        pixels: IntArray,
        width: Int,
        height: Int,
        effects: EffectsSettings
    ) {
        if (effects.isNeutral()) return
        val count = width * height

        // 1. Local frequency effects (Texture / Clarity / Soft Glow)
        val needsSpatial = abs(effects.texture) > 0.5f ||
            abs(effects.clarity) > 0.5f ||
            effects.softGlow > 0.5f ||
            abs(effects.dehaze) > 0.5f

        val lum = if (needsSpatial) FloatArray(count) else null
        if (lum != null) {
            for (i in 0 until count) {
                val p = pixels[i]
                lum[i] = ColorMath.luminance(
                    ((p shr 16) and 0xFF) / 255f,
                    ((p shr 8) and 0xFF) / 255f,
                    (p and 0xFF) / 255f
                )
            }
        }

        val scaleFactor = (min(width, height) / 720f).coerceIn(0.5f, 3.5f)
        val textureBlur = if (abs(effects.texture) > 0.5f && lum != null) {
            boxBlurChannel(lum, width, height, max(1, (2f * scaleFactor).toInt()))
        } else null

        val clarityBlur = if (abs(effects.clarity) > 0.5f && lum != null) {
            boxBlurChannel(lum, width, height, max(3, (12f * scaleFactor).toInt()))
        } else null

        val glowBlur = if (effects.softGlow > 0.5f && lum != null) {
            val brightMask = FloatArray(count) { i ->
                val l = lum[i]
                if (l > 0.55f) (l - 0.55f) / 0.45f else 0f
            }
            boxBlurChannel(brightMask, width, height, max(4, (14f * scaleFactor).toInt()))
        } else null

        val dehazeVeil = if (abs(effects.dehaze) > 0.5f) {
            val minChannel = FloatArray(count) { i ->
                val p = pixels[i]
                min(
                    ((p shr 16) and 0xFF) / 255f,
                    min(((p shr 8) and 0xFF) / 255f, (p and 0xFF) / 255f)
                )
            }
            boxBlurChannel(minChannel, width, height, max(4, (16f * scaleFactor).toInt()))
        } else null

        val texAmt = (effects.texture / 100f) * 0.65f
        val clarAmt = (effects.clarity / 100f) * 0.55f
        val dehazeAmt = (effects.dehaze / 100f)
        val glowAmt = (effects.softGlow / 100f) * 0.45f
        val matteAmt = (effects.matte / 100f) * 0.14f

        val vigAmt = effects.vignetteAmount / 100f
        val vigMid = 0.25f + (effects.vignetteMidpoint / 100f) * 0.65f
        val vigFeather = 0.12f + (effects.vignetteFeather / 100f) * 0.65f
        val vigRound = (effects.vignetteRoundness / 100f).coerceIn(-1f, 1f)
        val vigHighlightProt = (effects.vignetteHighlights / 100f).coerceIn(0f, 1f)

        val grainAmt = (effects.grainAmount / 100f) * 0.18f
        val grainCell = max(1f, 0.75f + (effects.grainSize / 100f) * 2.5f)
        val grainRough = 0.4f + (effects.grainRoughness / 100f) * 0.6f

        val invW = 1f / max(1, width - 1)
        val invH = 1f / max(1, height - 1)
        val aspect = width.toFloat() / max(1, height).toFloat()

        for (y in 0 until height) {
            val ny = y * invH
            val dy = (ny - 0.5f) * 2f
            val row = y * width
            for (x in 0 until width) {
                val i = row + x
                val p = pixels[i]
                val a = p and 0xFF000000.toInt()
                var r = ((p shr 16) and 0xFF) / 255f
                var g = ((p shr 8) and 0xFF) / 255f
                var b = (p and 0xFF) / 255f

                // Texture (fine local contrast)
                if (textureBlur != null && lum != null) {
                    val detail = lum[i] - textureBlur[i]
                    val d = detail * texAmt
                    r = (r + d).coerceIn(0f, 1f)
                    g = (g + d).coerceIn(0f, 1f)
                    b = (b + d).coerceIn(0f, 1f)
                }

                // Clarity (midtone-weighted medium-scale local contrast)
                if (clarityBlur != null && lum != null) {
                    val l = lum[i]
                    val midWeight = 4f * l * (1f - l) // peaks at midtones (0.5)
                    val delta = (l - clarityBlur[i]) * clarAmt * midWeight
                    r = (r + delta).coerceIn(0f, 1f)
                    g = (g + delta).coerceIn(0f, 1f)
                    b = (b + delta).coerceIn(0f, 1f)
                }

                // Dehaze (dark-channel atmospheric veil transmission recovery)
                if (dehazeVeil != null) {
                    val veil = dehazeVeil[i]
                    if (dehazeAmt > 0f) {
                        val t = (1f - 0.65f * dehazeAmt * veil).coerceIn(0.28f, 1f)
                        val airlight = 0.94f
                        r = ((r - airlight * (1f - t)) / t).coerceIn(0f, 1f)
                        g = ((g - airlight * (1f - t)) / t).coerceIn(0f, 1f)
                        b = ((b - airlight * (1f - t)) / t).coerceIn(0f, 1f)
                        // Subtle saturation boost recovered by removing haze
                        val l = ColorMath.luminance(r, g, b)
                        val satBoost = 1f + dehazeAmt * 0.16f
                        r = (l + (r - l) * satBoost).coerceIn(0f, 1f)
                        g = (l + (g - l) * satBoost).coerceIn(0f, 1f)
                        b = (l + (b - l) * satBoost).coerceIn(0f, 1f)
                    } else {
                        val haze = (-dehazeAmt) * 0.45f
                        r = (r * (1f - haze) + 0.88f * haze).coerceIn(0f, 1f)
                        g = (g * (1f - haze) + 0.90f * haze).coerceIn(0f, 1f)
                        b = (b * (1f - haze) + 0.94f * haze).coerceIn(0f, 1f)
                    }
                }

                // Soft Glow (highlight bloom screen blend)
                if (glowBlur != null) {
                    val bloom = glowBlur[i] * glowAmt
                    r = (1f - (1f - r) * (1f - bloom)).coerceIn(0f, 1f)
                    g = (1f - (1f - g) * (1f - bloom)).coerceIn(0f, 1f)
                    b = (1f - (1f - b) * (1f - bloom)).coerceIn(0f, 1f)
                }

                // Matte (lifted black floor with smooth toe compression)
                if (matteAmt > 0.001f) {
                    r = matteAmt + r * (1f - matteAmt * 0.92f)
                    g = matteAmt + g * (1f - matteAmt * 0.92f)
                    b = matteAmt + b * (1f - matteAmt * 0.92f)
                }

                // Vignette (elliptical/rounded distance falloff with highlight preservation)
                if (abs(vigAmt) > 0.005f) {
                    val nx = x * invW
                    val dx = (nx - 0.5f) * 2f
                    val rx = if (vigRound >= 0f) dx * (1f + (aspect - 1f) * vigRound * 0.5f) else dx
                    val dist = if (vigRound < 0f) {
                        val sq = max(abs(rx), abs(dy))
                        val circ = hypot(rx, dy)
                        circ * (1f + vigRound) + sq * (-vigRound)
                    } else {
                        hypot(rx, dy)
                    }
                    val mask = ToneCurveMath.smoothstep(vigMid, vigMid + vigFeather, dist)
                    if (mask > 0.001f) {
                        if (vigAmt < 0f) {
                            val l = ColorMath.luminance(r, g, b)
                            val hlProtect = 1f - ToneCurveMath.smoothstep(0.65f, 1.0f, l) * vigHighlightProt * 0.7f
                            val factor = (1f + vigAmt * mask * 0.88f * hlProtect).coerceIn(0.08f, 1f)
                            r *= factor
                            g *= factor
                            b *= factor
                        } else {
                            val lift = vigAmt * mask * 0.65f
                            r = (r + (1f - r) * lift).coerceIn(0f, 1f)
                            g = (g + (1f - g) * lift).coerceIn(0f, 1f)
                            b = (b + (1f - b) * lift).coerceIn(0f, 1f)
                        }
                    }
                }

                // Deterministic Film Grain (resolution-independent normalized coordinate hash)
                if (grainAmt > 0.001f) {
                    val nx = x * invW
                    val nyNorm = y * invH
                    val gx = ((nx * 900f) / grainCell).toInt()
                    val gy = ((nyNorm * 900f) / grainCell).toInt()
                    val fine = deterministicHash(gx, gy)
                    val coarse = deterministicHash(gx shr 1, gy shr 1)
                    val noise = (fine * grainRough + coarse * (1f - grainRough)) * 2f - 1f
                    val l = ColorMath.luminance(r, g, b)
                    val midMask = 0.35f + 0.65f * (4f * l * (1f - l))
                    val gDelta = noise * grainAmt * midMask
                    r = (r + gDelta).coerceIn(0f, 1f)
                    g = (g + gDelta).coerceIn(0f, 1f)
                    b = (b + gDelta).coerceIn(0f, 1f)
                }

                pixels[i] = a or
                    ((r * 255f + 0.5f).toInt().coerceIn(0, 255) shl 16) or
                    ((g * 255f + 0.5f).toInt().coerceIn(0, 255) shl 8) or
                    (b * 255f + 0.5f).toInt().coerceIn(0, 255)
            }
        }
    }

    /**
     * Applies Noise Reduction (edge-preserving luminance + chroma smoothing) and
     * Edge-Aware Unsharp Mask Sharpening.
     */
    fun applyDetail(
        pixels: IntArray,
        width: Int,
        height: Int,
        detail: DetailSettings
    ) {
        if (detail.isNeutral()) return
        val count = width * height

        // 1. Luminance & Color Noise Reduction (YCbCr domain)
        if (detail.luminanceNoiseReduction > 0.5f || detail.colorNoiseReduction > 0.5f) {
            val yChan = FloatArray(count)
            val cbChan = FloatArray(count)
            val crChan = FloatArray(count)

            for (i in 0 until count) {
                val p = pixels[i]
                val r = ((p shr 16) and 0xFF) / 255f
                val g = ((p shr 8) and 0xFF) / 255f
                val b = (p and 0xFF) / 255f
                val yVal = 0.299f * r + 0.587f * g + 0.114f * b
                yChan[i] = yVal
                cbChan[i] = (b - yVal) * 0.564f
                crChan[i] = (r - yVal) * 0.713f
            }

            val yBlur = if (detail.luminanceNoiseReduction > 0.5f) {
                boxBlurChannel(yChan, width, height, 2)
            } else null

            val cbBlur = if (detail.colorNoiseReduction > 0.5f) {
                boxBlurChannel(cbChan, width, height, 3)
            } else null

            val crBlur = if (detail.colorNoiseReduction > 0.5f) {
                boxBlurChannel(crChan, width, height, 3)
            } else null

            val lumStrength = (detail.luminanceNoiseReduction / 100f).coerceIn(0f, 1f)
            val colStrength = (detail.colorNoiseReduction / 100f).coerceIn(0f, 1f)
            // Edge threshold protects real edges while smoothing flat noisy regions
            val edgeThreshold = 0.04f + lumStrength * 0.08f

            for (i in 0 until count) {
                val a = pixels[i] and 0xFF000000.toInt()
                var yOut = yChan[i]
                if (yBlur != null) {
                    val diff = abs(yChan[i] - yBlur[i])
                    val smoothWeight = (1f - ToneCurveMath.smoothstep(edgeThreshold * 0.4f, edgeThreshold * 1.6f, diff)) * lumStrength * 0.85f
                    yOut = yChan[i] * (1f - smoothWeight) + yBlur[i] * smoothWeight
                }
                val cbOut = if (cbBlur != null) cbChan[i] * (1f - colStrength * 0.9f) + cbBlur[i] * (colStrength * 0.9f) else cbChan[i]
                val crOut = if (crBlur != null) crChan[i] * (1f - colStrength * 0.9f) + crBlur[i] * (colStrength * 0.9f) else crChan[i]

                val r = (yOut + crOut / 0.713f).coerceIn(0f, 1f)
                val b = (yOut + cbOut / 0.564f).coerceIn(0f, 1f)
                val g = ((yOut - 0.299f * r - 0.114f * b) / 0.587f).coerceIn(0f, 1f)

                pixels[i] = a or
                    ((r * 255f + 0.5f).toInt().coerceIn(0, 255) shl 16) or
                    ((g * 255f + 0.5f).toInt().coerceIn(0, 255) shl 8) or
                    (b * 255f + 0.5f).toInt().coerceIn(0, 255)
            }
        }

        // 2. Edge-Aware Unsharp Mask Sharpening
        if (detail.sharpening > 0.5f) {
            val lum = FloatArray(count) { i ->
                val p = pixels[i]
                ColorMath.luminance(
                    ((p shr 16) and 0xFF) / 255f,
                    ((p shr 8) and 0xFF) / 255f,
                    (p and 0xFF) / 255f
                )
            }
            val radiusPx = detail.sharpeningRadius.toInt().coerceIn(1, 4)
            val blurred = boxBlurChannel(lum, width, height, radiusPx)
            val amount = (detail.sharpening / 100f) * (0.75f + (detail.detailEnhancement / 100f) * 0.75f)
            val maskThresh = (detail.sharpeningMasking / 100f) * 0.12f

            for (i in 0 until count) {
                val diff = lum[i] - blurred[i]
                val absDiff = abs(diff)
                if (absDiff <= maskThresh) continue
                val edgeMask = if (maskThresh > 0.001f) {
                    ToneCurveMath.smoothstep(maskThresh, maskThresh + 0.06f, absDiff)
                } else 1f
                // Soft clamp sharpening delta to avoid halo artifacts
                val delta = (diff * amount * edgeMask).coerceIn(-0.28f, 0.28f)
                val p = pixels[i]
                val a = p and 0xFF000000.toInt()
                val r = (((p shr 16) and 0xFF) / 255f + delta).coerceIn(0f, 1f)
                val g = (((p shr 8) and 0xFF) / 255f + delta).coerceIn(0f, 1f)
                val b = ((p and 0xFF) / 255f + delta).coerceIn(0f, 1f)
                pixels[i] = a or
                    ((r * 255f + 0.5f).toInt().coerceIn(0, 255) shl 16) or
                    ((g * 255f + 0.5f).toInt().coerceIn(0, 255) shl 8) or
                    (b * 255f + 0.5f).toInt().coerceIn(0, 255)
            }
        }
    }

    private fun deterministicHash(x: Int, y: Int): Float {
        var n = x * 374761393 + y * 668265263
        n = (n xor (n ushr 13)) * 1274126177
        n = n xor (n ushr 16)
        return (n and 0x7FFFFFFF).toFloat() / 0x7FFFFFFF.toFloat()
    }
}
