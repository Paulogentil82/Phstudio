package com.example.imageprocessing

import com.example.domain.model.ColorAdjustments
import com.example.domain.model.LightAdjustments
import com.example.domain.model.MaskLayer
import com.example.domain.model.MaskSettings
import com.example.domain.model.MaskType
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

object MaskProcessor {

    /**
     * Applies local masks directly on 32-bit float RGB buffers for zero intermediate 8-bit
     * quantization loss and tile-consistent global normalized coordinates.
     */
    fun applyMasksFloat(
        rBuf: FloatArray,
        gBuf: FloatArray,
        bBuf: FloatArray,
        tileW: Int,
        tileH: Int,
        originX: Int,
        originY: Int,
        fullW: Int,
        fullH: Int,
        masks: MaskSettings,
        overlayMaskId: String? = null
    ) {
        val activeLayers = masks.layers.filter { it.enabled && (!it.adjustments.isNeutral() || it.id == overlayMaskId) }
        if (activeLayers.isEmpty()) return

        val invFullW = 1f / max(1, fullW - 1)
        val invFullH = 1f / max(1, fullH - 1)
        val rgbAdj = FloatArray(3)
        val wbGains = FloatArray(3)
        val hslScratch = FloatArray(3)

        for (layer in activeLayers) {
            val isOverlayTarget = layer.id == overlayMaskId
            val adj = layer.adjustments
            val hasAdjustments = !adj.isNeutral()
            val lightAdj = LightAdjustments(
                exposure = adj.exposure,
                contrast = adj.contrast,
                highlights = adj.highlights,
                shadows = adj.shadows
            )
            val colorAdj = ColorAdjustments(
                temperature = adj.temperature,
                tint = adj.tint,
                saturation = adj.saturation
            )
            ColorMath.computeWhiteBalanceGains(adj.temperature, adj.tint, wbGains)

            val dx = layer.endX - layer.startX
            val dy = layer.endY - layer.startY
            val lenSq = (dx * dx + dy * dy).coerceAtLeast(1e-4f)

            for (ty in 0 until tileH) {
                val ny = (originY + ty) * invFullH
                val row = ty * tileW
                for (tx in 0 until tileW) {
                    val nx = (originX + tx) * invFullW
                    val idx = row + tx
                    val r = rBuf[idx]
                    val g = gBuf[idx]
                    val b = bBuf[idx]

                    var maskWeight = evaluateMaskWeight(layer, nx, ny, r, g, b, dx, dy, lenSq, hslScratch)
                    if (layer.inverted) maskWeight = 1f - maskWeight
                    maskWeight = (maskWeight * layer.opacity).coerceIn(0f, 1f)

                    if (maskWeight <= 0.002f) continue

                    var outR = r
                    var outG = g
                    var outB = b

                    if (hasAdjustments) {
                        rgbAdj[0] = (r * wbGains[0]).coerceIn(0f, 1f)
                        rgbAdj[1] = (g * wbGains[1]).coerceIn(0f, 1f)
                        rgbAdj[2] = (b * wbGains[2]).coerceIn(0f, 1f)
                        ColorMath.applyLightAdjustments(rgbAdj, lightAdj)
                        ColorMath.applyVibranceAndSaturation(rgbAdj, colorAdj)
                        if (abs(adj.clarity) > 0.5f) {
                            val c = (adj.clarity / 100f) * 0.35f
                            val l = ColorMath.luminance(rgbAdj[0], rgbAdj[1], rgbAdj[2])
                            val mid = 4f * l * (1f - l)
                            rgbAdj[0] = (rgbAdj[0] + (rgbAdj[0] - 0.5f) * c * mid).coerceIn(0f, 1f)
                            rgbAdj[1] = (rgbAdj[1] + (rgbAdj[1] - 0.5f) * c * mid).coerceIn(0f, 1f)
                            rgbAdj[2] = (rgbAdj[2] + (rgbAdj[2] - 0.5f) * c * mid).coerceIn(0f, 1f)
                        }
                        outR = r * (1f - maskWeight) + rgbAdj[0] * maskWeight
                        outG = g * (1f - maskWeight) + rgbAdj[1] * maskWeight
                        outB = b * (1f - maskWeight) + rgbAdj[2] * maskWeight
                    }

                    if (isOverlayTarget) {
                        val tintAlpha = maskWeight * 0.42f
                        outR = outR * (1f - tintAlpha) + 0.94f * tintAlpha
                        outG = outG * (1f - tintAlpha) + 0.25f * tintAlpha
                        outB = outB * (1f - tintAlpha) + 0.28f * tintAlpha
                    }

                    rBuf[idx] = outR.coerceIn(0f, 1f)
                    gBuf[idx] = outG.coerceIn(0f, 1f)
                    bBuf[idx] = outB.coerceIn(0f, 1f)
                }
            }
        }
    }

    private fun evaluateMaskWeight(
        layer: MaskLayer,
        nx: Float,
        ny: Float,
        r: Float,
        g: Float,
        b: Float,
        dx: Float,
        dy: Float,
        lenSq: Float,
        hslScratch: FloatArray
    ): Float = when (layer.type) {
        MaskType.LINEAR_GRADIENT -> {
            val t = ((nx - layer.startX) * dx + (ny - layer.startY) * dy) / lenSq
            1f - ToneCurveMath.smoothstep(0f, 1f, t)
        }
        MaskType.RADIAL_GRADIENT -> {
            val rx = layer.radiusX.coerceAtLeast(0.02f)
            val ry = layer.radiusY.coerceAtLeast(0.02f)
            val d = hypot((nx - layer.centerX) / rx, (ny - layer.centerY) / ry)
            val inner = (1f - layer.feather.coerceIn(0.05f, 0.95f)).coerceIn(0f, 0.95f)
            1f - ToneCurveMath.smoothstep(inner, 1f, d)
        }
        MaskType.BRUSH -> {
            var value = 0f
            for (pt in layer.brushPoints) {
                val dist = hypot(nx - pt.x, ny - pt.y)
                if (dist < pt.radius) {
                    val inner = pt.radius * (1f - pt.feather.coerceIn(0.1f, 0.9f))
                    val stroke = 1f - ToneCurveMath.smoothstep(inner, pt.radius, dist)
                    value = if (pt.isEraser) {
                        (value - stroke).coerceAtLeast(0f)
                    } else {
                        max(value, stroke)
                    }
                }
            }
            value
        }
        MaskType.LUMINANCE_RANGE -> {
            val lum = ColorMath.luminance(r, g, b)
            val feather = 0.08f
            val low = ToneCurveMath.smoothstep(layer.lumMin - feather, layer.lumMin + feather, lum)
            val high = 1f - ToneCurveMath.smoothstep(layer.lumMax - feather, layer.lumMax + feather, lum)
            (low * high).coerceIn(0f, 1f)
        }
        MaskType.COLOR_RANGE -> {
            ColorMath.rgbToHsl(r, g, b, hslScratch)
            val satMask = ToneCurveMath.smoothstep(0.06f, 0.22f, hslScratch[1])
            val hueW = ColorMath.hueChannelWeight(hslScratch[0], layer.targetHueDeg, layer.hueToleranceDeg)
            (hueW * satMask).coerceIn(0f, 1f)
        }
    }
}
