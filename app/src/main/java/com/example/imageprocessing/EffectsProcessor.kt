package com.example.imageprocessing

import com.example.domain.model.DetailSettings
import com.example.domain.model.EffectsSettings
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object EffectsProcessor {

    /**
     * Computes resolution-aware scale factor relative to a 1080px reference short edge
     * so previews and high-resolution exports share visually consistent spatial filter behavior.
     */
    fun resolutionScale(fullW: Int, fullH: Int): Float =
        (min(fullW, fullH) / 1080f).coerceIn(0.45f, 4.5f)

    /**
     * Computes the maximum spatial filter radius needed for halo overlap during tiled processing
     * so tile boundaries never introduce visible seams.
     */
    fun computeRequiredHalo(
        effects: EffectsSettings,
        detail: DetailSettings,
        fullW: Int,
        fullH: Int,
        masks: com.example.domain.model.MaskSettings = com.example.domain.model.MaskSettings(),
        optical: com.example.domain.model.OpticalCorrectionSettings = com.example.domain.model.OpticalCorrectionSettings()
    ): Int {
        val scale = resolutionScale(fullW, fullH)
        var halo = 0
        if (optical.enabled && !optical.defringe.isNeutral()) halo = max(halo, 3)
        if (abs(effects.texture) > 0.5f) halo = max(halo, max(1, (2.2f * scale).roundToInt()))
        if (abs(effects.clarity) > 0.5f) halo = max(halo, max(3, (12f * scale).roundToInt()))
        if (effects.softGlow > 0.5f) halo = max(halo, max(4, (14f * scale).roundToInt()))
        if (abs(effects.dehaze) > 0.5f) halo = max(halo, max(4, (16f * scale).roundToInt()))
        if (detail.luminanceNoiseReduction > 0.5f) halo = max(halo, max(1, (2f * scale).roundToInt()))
        if (detail.colorNoiseReduction > 0.5f) halo = max(halo, max(2, (3f * scale).roundToInt()))
        if (detail.sharpening > 0.5f) {
            halo = max(halo, max(1, (detail.sharpeningRadius * scale).roundToInt().coerceIn(1, 10)))
        }
        val maxBgBlur = masks.maxBackgroundBlurStrength()
        if (maxBgBlur > 0.5f) {
            halo = max(halo, com.example.aimask.BackgroundBlurProcessor.computeBlurRadiusPx(maxBgBlur, fullW, fullH))
        }
        return if (halo > 0) (halo + 2).coerceAtMost(64) else 0
    }

    /**
     * Separable O(N) sliding-window box blur on a single float channel, reusing [tmp] and [dst]
     * buffers when provided to minimize heap churn on large tiled images.
     */
    fun boxBlurChannel(
        src: FloatArray,
        width: Int,
        height: Int,
        radius: Int,
        tmpOut: FloatArray? = null,
        dstOut: FloatArray? = null
    ): FloatArray {
        val r = radius.coerceAtLeast(1)
        val count = width * height
        val tmp = if (tmpOut != null && tmpOut.size >= count) tmpOut else FloatArray(count)
        val dst = if (dstOut != null && dstOut.size >= count) dstOut else FloatArray(count)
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
     * Applies spatial photographic effects directly on 32-bit float RGB buffers using global
     * image coordinates for seamless tiled processing and preview/export parity.
     */
    fun applyEffectsFloat(
        rBuf: FloatArray,
        gBuf: FloatArray,
        bBuf: FloatArray,
        tileW: Int,
        tileH: Int,
        originX: Int,
        originY: Int,
        fullW: Int,
        fullH: Int,
        effects: EffectsSettings,
        scratchTmp: FloatArray? = null
    ) {
        if (effects.isNeutral()) return
        val count = tileW * tileH
        val scale = resolutionScale(fullW, fullH)

        val needsLum = abs(effects.texture) > 0.5f ||
            abs(effects.clarity) > 0.5f ||
            effects.softGlow > 0.5f

        val lum = if (needsLum) {
            FloatArray(count) { i -> ColorMath.luminance(rBuf[i], gBuf[i], bBuf[i]) }
        } else null

        val textureBlur = if (abs(effects.texture) > 0.5f && lum != null) {
            boxBlurChannel(lum, tileW, tileH, max(1, (2.2f * scale).roundToInt()).coerceAtMost(48), scratchTmp)
        } else null

        val clarityBlur = if (abs(effects.clarity) > 0.5f && lum != null) {
            boxBlurChannel(lum, tileW, tileH, max(3, (12f * scale).roundToInt()).coerceAtMost(56), scratchTmp)
        } else null

        val glowBlur = if (effects.softGlow > 0.5f && lum != null) {
            val brightMask = FloatArray(count) { i ->
                val l = lum[i]
                if (l > 0.55f) (l - 0.55f) / 0.45f else 0f
            }
            boxBlurChannel(brightMask, tileW, tileH, max(4, (14f * scale).roundToInt()).coerceAtMost(56), scratchTmp)
        } else null

        val dehazeVeil = if (abs(effects.dehaze) > 0.5f) {
            val minChannel = FloatArray(count) { i -> min(rBuf[i], min(gBuf[i], bBuf[i])) }
            boxBlurChannel(minChannel, tileW, tileH, max(4, (16f * scale).roundToInt()).coerceAtMost(60), scratchTmp)
        } else null

        val texAmt = (effects.texture / 100f) * 0.65f
        val clarAmt = (effects.clarity / 100f) * 0.55f
        val dehazeAmt = effects.dehaze / 100f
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

        val invFullW = 1f / max(1, fullW - 1)
        val invFullH = 1f / max(1, fullH - 1)
        val aspect = fullW.toFloat() / max(1, fullH).toFloat()

        for (ty in 0 until tileH) {
            val ny = (originY + ty) * invFullH
            val dy = (ny - 0.5f) * 2f
            val row = ty * tileW
            for (tx in 0 until tileW) {
                val i = row + tx
                var r = rBuf[i]
                var g = gBuf[i]
                var b = bBuf[i]

                if (textureBlur != null && lum != null) {
                    val d = (lum[i] - textureBlur[i]) * texAmt
                    r = (r + d).coerceIn(0f, 1f)
                    g = (g + d).coerceIn(0f, 1f)
                    b = (b + d).coerceIn(0f, 1f)
                }

                if (clarityBlur != null && lum != null) {
                    val l = lum[i]
                    val midWeight = 4f * l * (1f - l)
                    val delta = (l - clarityBlur[i]) * clarAmt * midWeight
                    r = (r + delta).coerceIn(0f, 1f)
                    g = (g + delta).coerceIn(0f, 1f)
                    b = (b + delta).coerceIn(0f, 1f)
                }

                if (dehazeVeil != null) {
                    val veil = dehazeVeil[i]
                    if (dehazeAmt > 0f) {
                        val t = (1f - 0.65f * dehazeAmt * veil).coerceIn(0.28f, 1f)
                        val airlight = 0.94f
                        r = ((r - airlight * (1f - t)) / t).coerceIn(0f, 1f)
                        g = ((g - airlight * (1f - t)) / t).coerceIn(0f, 1f)
                        b = ((b - airlight * (1f - t)) / t).coerceIn(0f, 1f)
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

                if (glowBlur != null) {
                    val bloom = glowBlur[i] * glowAmt
                    r = (1f - (1f - r) * (1f - bloom)).coerceIn(0f, 1f)
                    g = (1f - (1f - g) * (1f - bloom)).coerceIn(0f, 1f)
                    b = (1f - (1f - b) * (1f - bloom)).coerceIn(0f, 1f)
                }

                if (matteAmt > 0.001f) {
                    r = matteAmt + r * (1f - matteAmt * 0.92f)
                    g = matteAmt + g * (1f - matteAmt * 0.92f)
                    b = matteAmt + b * (1f - matteAmt * 0.92f)
                }

                if (abs(vigAmt) > 0.005f) {
                    val nx = (originX + tx) * invFullW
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

                if (grainAmt > 0.001f) {
                    val nx = (originX + tx) * invFullW
                    val gx = ((nx * 900f) / grainCell).toInt()
                    val gy = ((ny * 900f) / grainCell).toInt()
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

                rBuf[i] = r
                gBuf[i] = g
                bBuf[i] = b
            }
        }
    }

    /**
     * Applies resolution-aware edge-preserving Noise Reduction and Edge-Aware Unsharp Mask
     * Sharpening directly on 32-bit float RGB buffers.
     */
    fun applyDetailFloat(
        rBuf: FloatArray,
        gBuf: FloatArray,
        bBuf: FloatArray,
        tileW: Int,
        tileH: Int,
        fullW: Int,
        fullH: Int,
        detail: DetailSettings,
        scratchTmp: FloatArray? = null
    ) {
        if (detail.isNeutral()) return
        val count = tileW * tileH
        val scale = resolutionScale(fullW, fullH)

        // 1. Luminance & Color Noise Reduction (YCbCr domain)
        if (detail.luminanceNoiseReduction > 0.5f || detail.colorNoiseReduction > 0.5f) {
            val yChan = FloatArray(count)
            val cbChan = FloatArray(count)
            val crChan = FloatArray(count)

            for (i in 0 until count) {
                val r = rBuf[i]
                val g = gBuf[i]
                val b = bBuf[i]
                val yVal = 0.299f * r + 0.587f * g + 0.114f * b
                yChan[i] = yVal
                cbChan[i] = (b - yVal) * 0.564f
                crChan[i] = (r - yVal) * 0.713f
            }

            val yRadius = max(1, (2f * scale).roundToInt()).coerceAtMost(12)
            val cRadius = max(2, (3f * scale).roundToInt()).coerceAtMost(16)

            val yBlur = if (detail.luminanceNoiseReduction > 0.5f) {
                boxBlurChannel(yChan, tileW, tileH, yRadius, scratchTmp)
            } else null

            val cbBlur = if (detail.colorNoiseReduction > 0.5f) {
                boxBlurChannel(cbChan, tileW, tileH, cRadius, scratchTmp)
            } else null

            val crBlur = if (detail.colorNoiseReduction > 0.5f) {
                boxBlurChannel(crChan, tileW, tileH, cRadius, scratchTmp)
            } else null

            val lumStrength = (detail.luminanceNoiseReduction / 100f).coerceIn(0f, 1f)
            val colStrength = (detail.colorNoiseReduction / 100f).coerceIn(0f, 1f)
            val edgeThreshold = 0.04f + lumStrength * 0.08f

            for (i in 0 until count) {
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

                rBuf[i] = r
                gBuf[i] = g
                bBuf[i] = b
            }
        }

        // 2. Edge-Aware Unsharp Mask Sharpening (resolution-aware radius)
        if (detail.sharpening > 0.5f) {
            val lum = FloatArray(count) { i -> ColorMath.luminance(rBuf[i], gBuf[i], bBuf[i]) }
            val radiusPx = max(1, (detail.sharpeningRadius * scale).roundToInt()).coerceIn(1, 10)
            val blurred = boxBlurChannel(lum, tileW, tileH, radiusPx, scratchTmp)
            val amount = (detail.sharpening / 100f) * (0.75f + (detail.detailEnhancement / 100f) * 0.75f)
            val maskThresh = (detail.sharpeningMasking / 100f) * 0.12f

            for (i in 0 until count) {
                val diff = lum[i] - blurred[i]
                val absDiff = abs(diff)
                if (absDiff <= maskThresh) continue
                val edgeMask = if (maskThresh > 0.001f) {
                    ToneCurveMath.smoothstep(maskThresh, maskThresh + 0.06f, absDiff)
                } else 1f
                val delta = (diff * amount * edgeMask).coerceIn(-0.28f, 0.28f)
                rBuf[i] = (rBuf[i] + delta).coerceIn(0f, 1f)
                gBuf[i] = (gBuf[i] + delta).coerceIn(0f, 1f)
                bBuf[i] = (bBuf[i] + delta).coerceIn(0f, 1f)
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
