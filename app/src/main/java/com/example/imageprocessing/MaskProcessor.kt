package com.example.imageprocessing

import com.example.aimask.AiMaskResolver
import com.example.aimask.BackgroundBlurProcessor
import com.example.aimask.FloatMaskBuffer
import com.example.aimask.MaskRefinementProcessor
import com.example.domain.model.BrushPoint
import com.example.domain.model.ColorAdjustments
import com.example.domain.model.LightAdjustments
import com.example.domain.model.MaskLayer
import com.example.domain.model.MaskOverlayMode
import com.example.domain.model.MaskSettings
import com.example.domain.model.MaskSubComponent
import com.example.domain.model.MaskType
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

object MaskProcessor {
    private fun edgeRadius(strength: Float): Int =
        max(2, (2f + (strength / 100f).coerceIn(0f, 1f) * 5f).toInt()).coerceAtMost(8)

    internal fun dependencyRadius(masks: MaskSettings, width: Int, height: Int): Int =
        masks.layers.filter { it.enabled && !it.adjustments.isNeutral() }.sumOf { layer ->
            val guided = if (layer.refinement.edgeSmoothness > 0.5f) 2 * edgeRadius(layer.refinement.edgeSmoothness) else 0
            val blur = BackgroundBlurProcessor.dependencyRadius(layer.adjustments.backgroundBlur, width, height)
            val sharpness = if (layer.adjustments.sharpness > 0.5f) 1 else 0
            guided + blur + sharpness
        }



    /**
     * Applies both classic parametric masks and PH Studio 1.4 AI / composite masks directly on
     * 32-bit float RGB buffers for zero intermediate 8-bit quantization loss, full 16-bit RAW
     * compatibility, optical bokeh background blur, edge-aware refinement, and tile-consistent
     * normalized global coordinates.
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
        overlayMaskId: String? = null,
        overlayMode: MaskOverlayMode = MaskOverlayMode.RED_TINT,
        aiMaskResolver: AiMaskResolver? = null,
        scratchTmp: FloatArray? = null
    ) {
        val activeLayers = masks.layers.filter {
            it.enabled && (!it.adjustments.isNeutral() || it.id == overlayMaskId)
        }
        if (activeLayers.isEmpty()) return

        val count = tileW * tileH
        val invFullW = 1f / max(1, fullW - 1)
        val invFullH = 1f / max(1, fullH - 1)
        val rgbAdj = FloatArray(3)
        val wbGains = FloatArray(3)
        val hslScratch = FloatArray(3)
        val maskWeights = FloatArray(count)

        for (layer in activeLayers) {
            val isOverlayTarget = layer.id == overlayMaskId
            val adj = layer.adjustments
            val hasColorTone = adj.hasColorOrToneAdjustments()
            val hasBlur = adj.hasBackgroundBlur()

            // Resolve & pre-refine AI matte (morphological expand/contract, threshold, contrast, feather, density)
            val resolvedBaseAiMask: FloatMaskBuffer? = layer.aiMaskAssetId?.let { id ->
                aiMaskResolver?.resolveMask(id)?.let { raw ->
                    if (layer.refinement.isDefault()) {
                        raw
                    } else {
                        // Apply tile-independent global refinement (threshold, contrast, morph, feather, density)
                        MaskRefinementProcessor.refineMask(
                            source = raw,
                            refinement = layer.refinement.copy(edgeSmoothness = 0f),
                            guideLuma = null
                        )
                    }
                }
            }

            // Pre-resolve any AI sub-component mattes for composition
            val resolvedComponentMasks: Map<String, FloatMaskBuffer> = if (layer.components.isNotEmpty() && aiMaskResolver != null) {
                buildMap {
                    for (comp in layer.components) {
                        val cid = comp.aiMaskAssetId
                        if (!cid.isNullOrBlank()) {
                            aiMaskResolver.resolveMask(cid)?.let { put(comp.id, it) }
                        }
                    }
                }
            } else emptyMap()

            val dx = layer.endX - layer.startX
            val dy = layer.endY - layer.startY
            val lenSq = (dx * dx + dy * dy).coerceAtLeast(1e-4f)
            val hasRefinementBrush = layer.refinementBrushPoints.isNotEmpty()
            val hasComponents = layer.components.isNotEmpty()

            // Pass 1: Evaluate full continuous per-pixel mask weights for this tile
            for (ty in 0 until tileH) {
                val ny = (originY + ty) * invFullH
                val row = ty * tileW
                for (tx in 0 until tileW) {
                    val nx = (originX + tx) * invFullW
                    val idx = row + tx
                    val r = rBuf[idx]
                    val g = gBuf[idx]
                    val b = bBuf[idx]

                    var weight = evaluateBaseLayerWeight(
                        layer = layer,
                        aiMask = resolvedBaseAiMask,
                        nx = nx,
                        ny = ny,
                        r = r,
                        g = g,
                        b = b,
                        dx = dx,
                        dy = dy,
                        lenSq = lenSq,
                        hslScratch = hslScratch
                    )

                    // Apply boolean/continuous sub-mask composition (ADD, SUBTRACT, INTERSECT)
                    if (hasComponents) {
                        for (comp in layer.components) {
                            var cw = evaluateSubComponentWeight(
                                comp = comp,
                                aiMask = resolvedComponentMasks[comp.id],
                                nx = nx,
                                ny = ny,
                                r = r,
                                g = g,
                                b = b,
                                hslScratch = hslScratch
                            )
                            if (comp.inverted) cw = 1f - cw
                            weight = MaskRefinementProcessor.combineWeight(weight, cw, comp.operation)
                        }
                    }

                    // Apply manual brush touch-up strokes on top of any AI or parametric mask
                    if (hasRefinementBrush) {
                        weight = applyBrushRefinement(weight, layer.refinementBrushPoints, nx, ny)
                    }

                    if (layer.inverted) weight = 1f - weight
                    maskWeights[idx] = (weight * layer.opacity).coerceIn(0f, 1f)
                }
            }

            // Optional tile-guided edge-aware refinement when edgeSmoothness > 0
            if (layer.refinement.edgeSmoothness > 0.5f && tileW >= 5 && tileH >= 5) {
                val guideLuma = FloatArray(count)
                for (i in 0 until count) {
                    guideLuma[i] = ColorMath.luminance(rBuf[i], gBuf[i], bBuf[i])
                }
                val edgeNorm = (layer.refinement.edgeSmoothness / 100f).coerceIn(0f, 1f)
                val radius = edgeRadius(layer.refinement.edgeSmoothness)
                val eps = 0.001f + (1f - edgeNorm) * 0.012f
                val guided = MaskRefinementProcessor.guidedFilterGrayscale(guideLuma, maskWeights, tileW, tileH, radius, eps)
                val blend = (0.35f + edgeNorm * 0.65f).coerceIn(0f, 1f)
                for (i in 0 until count) {
                    maskWeights[i] = (maskWeights[i] * (1f - blend) + guided[i] * blend).coerceIn(0f, 1f)
                }
            }

            // Pass 2: Edge-Protected Optical Background Blur (Bokeh)
            if (hasBlur) {
                BackgroundBlurProcessor.applyMaskedBokehBlurFloat(
                    rBuf = rBuf,
                    gBuf = gBuf,
                    bBuf = bBuf,
                    maskWeights = maskWeights,
                    tileW = tileW,
                    tileH = tileH,
                    fullW = fullW,
                    fullH = fullH,
                    blurStrength = adj.backgroundBlur,
                    bokehHighlightBoost = adj.bokehHighlightBoost,
                    edgeProtection = adj.blurEdgeProtection,
                    scratchTmp = scratchTmp
                )
            }

            // Pass 3: Local Tone, Color, Clarity, Dehaze & Sharpness Adjustments
            if (hasColorTone) {
                val lightAdj = LightAdjustments(
                    exposure = adj.exposure,
                    contrast = adj.contrast,
                    highlights = adj.highlights,
                    shadows = adj.shadows,
                    whites = adj.whites,
                    blacks = adj.blacks
                )
                val colorAdj = ColorAdjustments(
                    temperature = adj.temperature,
                    tint = adj.tint,
                    vibrance = adj.vibrance,
                    saturation = adj.saturation
                )
                ColorMath.computeWhiteBalanceGains(adj.temperature, adj.tint, wbGains)

                // Precompute blurred luminance once if local sharpness > 0
                val sharpDelta: FloatArray? = if (adj.sharpness > 0.5f && tileW >= 3 && tileH >= 3) {
                    val lum = FloatArray(count)
                    for (i in 0 until count) {
                        lum[i] = ColorMath.luminance(rBuf[i], gBuf[i], bBuf[i])
                    }
                    val blur = EffectsProcessor.boxBlurChannel(lum, tileW, tileH, 1, tmpOut = scratchTmp)
                    val amount = (adj.sharpness / 100f) * 1.15f
                    FloatArray(count) { i -> (lum[i] - blur[i]) * amount }
                } else null

                val hasDehaze = abs(adj.dehaze) > 0.5f
                val dehazeAmt = (adj.dehaze / 100f) * 0.32f
                val hasClarity = abs(adj.clarity) > 0.5f
                val clarityAmt = (adj.clarity / 100f) * 0.35f

                for (idx in 0 until count) {
                    val w = maskWeights[idx]
                    if (w <= 0.002f) continue

                    val r = rBuf[idx]
                    val g = gBuf[idx]
                    val b = bBuf[idx]

                    rgbAdj[0] = (r * wbGains[0]).coerceIn(0f, 1f)
                    rgbAdj[1] = (g * wbGains[1]).coerceIn(0f, 1f)
                    rgbAdj[2] = (b * wbGains[2]).coerceIn(0f, 1f)
                    ColorMath.applyLightAdjustments(rgbAdj, lightAdj)
                    ColorMath.applyVibranceAndSaturation(rgbAdj, colorAdj)

                    if (hasClarity) {
                        val l = ColorMath.luminance(rgbAdj[0], rgbAdj[1], rgbAdj[2])
                        val mid = 4f * l * (1f - l)
                        rgbAdj[0] = (rgbAdj[0] + (rgbAdj[0] - 0.5f) * clarityAmt * mid).coerceIn(0f, 1f)
                        rgbAdj[1] = (rgbAdj[1] + (rgbAdj[1] - 0.5f) * clarityAmt * mid).coerceIn(0f, 1f)
                        rgbAdj[2] = (rgbAdj[2] + (rgbAdj[2] - 0.5f) * clarityAmt * mid).coerceIn(0f, 1f)
                    }

                    if (hasDehaze) {
                        val minCh = min(rgbAdj[0], min(rgbAdj[1], rgbAdj[2]))
                        val lift = minCh * dehazeAmt
                        val scale = 1f + dehazeAmt * 0.45f
                        rgbAdj[0] = ((rgbAdj[0] - lift) * scale).coerceIn(0f, 1f)
                        rgbAdj[1] = ((rgbAdj[1] - lift) * scale).coerceIn(0f, 1f)
                        rgbAdj[2] = ((rgbAdj[2] - lift) * scale).coerceIn(0f, 1f)
                    }

                    if (sharpDelta != null) {
                        val d = sharpDelta[idx]
                        rgbAdj[0] = (rgbAdj[0] + d).coerceIn(0f, 1f)
                        rgbAdj[1] = (rgbAdj[1] + d).coerceIn(0f, 1f)
                        rgbAdj[2] = (rgbAdj[2] + d).coerceIn(0f, 1f)
                    }

                    rBuf[idx] = (r * (1f - w) + rgbAdj[0] * w).coerceIn(0f, 1f)
                    gBuf[idx] = (g * (1f - w) + rgbAdj[1] * w).coerceIn(0f, 1f)
                    bBuf[idx] = (b * (1f - w) + rgbAdj[2] * w).coerceIn(0f, 1f)
                }
            }

            // Pass 4: Mask Visualization Overlay (interactive editor preview only)
            if (isOverlayTarget) {
                renderMaskOverlay(rBuf, gBuf, bBuf, maskWeights, tileW, tileH, overlayMode)
            }
        }
    }

    private fun renderMaskOverlay(
        rBuf: FloatArray,
        gBuf: FloatArray,
        bBuf: FloatArray,
        maskWeights: FloatArray,
        tileW: Int,
        tileH: Int,
        mode: MaskOverlayMode
    ) {
        val count = tileW * tileH
        when (mode) {
            MaskOverlayMode.RED_TINT -> {
                for (i in 0 until count) {
                    val mw = maskWeights[i]
                    if (mw <= 0.002f) continue
                    val a = mw * 0.44f
                    rBuf[i] = (rBuf[i] * (1f - a) + 0.94f * a).coerceIn(0f, 1f)
                    gBuf[i] = (gBuf[i] * (1f - a) + 0.22f * a).coerceIn(0f, 1f)
                    bBuf[i] = (bBuf[i] * (1f - a) + 0.26f * a).coerceIn(0f, 1f)
                }
            }
            MaskOverlayMode.GREEN_TINT -> {
                for (i in 0 until count) {
                    val mw = maskWeights[i]
                    if (mw <= 0.002f) continue
                    val a = mw * 0.42f
                    rBuf[i] = (rBuf[i] * (1f - a) + 0.14f * a).coerceIn(0f, 1f)
                    gBuf[i] = (gBuf[i] * (1f - a) + 0.88f * a).coerceIn(0f, 1f)
                    bBuf[i] = (bBuf[i] * (1f - a) + 0.45f * a).coerceIn(0f, 1f)
                }
            }
            MaskOverlayMode.BLACK_WHITE_ALPHA -> {
                for (i in 0 until count) {
                    val mw = maskWeights[i].coerceIn(0f, 1f)
                    rBuf[i] = mw
                    gBuf[i] = mw
                    bBuf[i] = mw
                }
            }
            MaskOverlayMode.OUTLINE -> {
                for (y in 1 until tileH - 1) {
                    val row = y * tileW
                    for (x in 1 until tileW - 1) {
                        val idx = row + x
                        val c = maskWeights[idx]
                        val gx = abs(maskWeights[idx + 1] - maskWeights[idx - 1])
                        val gy = abs(maskWeights[idx + tileW] - maskWeights[idx - tileW])
                        val edge = max(gx, gy)
                        if (edge > 0.14f || (c in 0.42f..0.58f && edge > 0.05f)) {
                            val a = (edge * 3.2f).coerceIn(0.45f, 0.95f)
                            rBuf[idx] = (rBuf[idx] * (1f - a) + 0.23f * a).coerceIn(0f, 1f)
                            gBuf[idx] = (gBuf[idx] * (1f - a) + 0.72f * a).coerceIn(0f, 1f)
                            bBuf[idx] = (bBuf[idx] * (1f - a) + 0.98f * a).coerceIn(0f, 1f)
                        }
                    }
                }
            }
        }
    }

    private fun evaluateBaseLayerWeight(
        layer: MaskLayer,
        aiMask: FloatMaskBuffer?,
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
        MaskType.BRUSH -> evaluateBrushPoints(layer.brushPoints, nx, ny)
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
        MaskType.AI_SUBJECT,
        MaskType.AI_PERSON,
        MaskType.AI_BACKGROUND,
        MaskType.AI_SKY,
        MaskType.AI_OBJECT,
        MaskType.COMPOSITE -> aiMask?.sampleBilinear(nx, ny) ?: 0f
    }

    private fun evaluateSubComponentWeight(
        comp: MaskSubComponent,
        aiMask: FloatMaskBuffer?,
        nx: Float,
        ny: Float,
        r: Float,
        g: Float,
        b: Float,
        hslScratch: FloatArray
    ): Float = when (comp.type) {
        MaskType.LINEAR_GRADIENT -> {
            val dx = comp.endX - comp.startX
            val dy = comp.endY - comp.startY
            val lenSq = (dx * dx + dy * dy).coerceAtLeast(1e-4f)
            val t = ((nx - comp.startX) * dx + (ny - comp.startY) * dy) / lenSq
            1f - ToneCurveMath.smoothstep(0f, 1f, t)
        }
        MaskType.RADIAL_GRADIENT -> {
            val rx = comp.radiusX.coerceAtLeast(0.02f)
            val ry = comp.radiusY.coerceAtLeast(0.02f)
            val d = hypot((nx - comp.centerX) / rx, (ny - comp.centerY) / ry)
            val inner = (1f - comp.feather.coerceIn(0.05f, 0.95f)).coerceIn(0f, 0.95f)
            1f - ToneCurveMath.smoothstep(inner, 1f, d)
        }
        MaskType.BRUSH -> evaluateBrushPoints(comp.brushPoints, nx, ny)
        MaskType.LUMINANCE_RANGE -> {
            val lum = ColorMath.luminance(r, g, b)
            val feather = 0.08f
            val low = ToneCurveMath.smoothstep(comp.lumMin - feather, comp.lumMin + feather, lum)
            val high = 1f - ToneCurveMath.smoothstep(comp.lumMax - feather, comp.lumMax + feather, lum)
            (low * high).coerceIn(0f, 1f)
        }
        MaskType.COLOR_RANGE -> {
            ColorMath.rgbToHsl(r, g, b, hslScratch)
            val satMask = ToneCurveMath.smoothstep(0.06f, 0.22f, hslScratch[1])
            val hueW = ColorMath.hueChannelWeight(hslScratch[0], comp.targetHueDeg, comp.hueToleranceDeg)
            (hueW * satMask).coerceIn(0f, 1f)
        }
        MaskType.AI_SUBJECT,
        MaskType.AI_PERSON,
        MaskType.AI_BACKGROUND,
        MaskType.AI_SKY,
        MaskType.AI_OBJECT,
        MaskType.COMPOSITE -> aiMask?.sampleBilinear(nx, ny) ?: 0f
    }

    private fun evaluateBrushPoints(points: List<BrushPoint>, nx: Float, ny: Float): Float {
        var value = 0f
        for (pt in points) {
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
        return value
    }

    private fun applyBrushRefinement(baseWeight: Float, points: List<BrushPoint>, nx: Float, ny: Float): Float {
        var value = baseWeight
        for (pt in points) {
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
        return value.coerceIn(0f, 1f)
    }
}
