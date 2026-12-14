package com.example.restoration

import com.example.domain.model.CloneTransformSettings
import com.example.domain.model.RestorationOperation
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * High-precision 32-bit float **Clone Stamp** ("Carimbo de clonagem") processor.
 *
 * Supports:
 * - Manual source coordinate OR automatic optimal source offset suggestion
 * - Aligned sampling (constant offset across all strokes) vs Non-aligned sampling (re-anchored per stroke)
 * - Rotation, scale, and horizontal mirroring with bilinear interpolation
 * - Adjustable brush size, feathering, flow, and opacity
 */
object CloneStampProcessor {

    data class CloneResult(
        val outR: FloatArray,
        val outG: FloatArray,
        val outB: FloatArray,
        val outAlpha: FloatArray,
        val resolvedSourceX: Float,
        val resolvedSourceY: Float
    )

    fun process(
        srcR: FloatArray,
        srcG: FloatArray,
        srcB: FloatArray,
        roiMasks: RoiSelectionMasks,
        operation: RestorationOperation,
        fullWidth: Int,
        fullHeight: Int,
        roiLeft: Int,
        roiTop: Int
    ): CloneResult {
        val roiW = roiMasks.roiWidth
        val roiH = roiMasks.roiHeight
        val count = roiW * roiH
        val outR = srcR.copyOf()
        val outG = srcG.copyOf()
        val outB = srcB.copyOf()
        val outAlpha = FloatArray(count)

        val strokes = operation.strokes
        val addStrokes = strokes.filter { !it.isEraser }
        val longEdge = max(fullWidth, fullHeight).toFloat().coerceAtLeast(1f)

        // Compute anchor destination point (first stroke or mask centroid)
        val firstStroke = addStrokes.firstOrNull()
        val anchorDestPxX: Float
        val anchorDestPxY: Float
        if (firstStroke != null) {
            anchorDestPxX = firstStroke.x.coerceIn(0f, 1f) * (fullWidth - 1) - roiLeft
            anchorDestPxY = firstStroke.y.coerceIn(0f, 1f) * (fullHeight - 1) - roiTop
        } else {
            var sx = 0f
            var sy = 0f
            var n = 0
            for (y in 0 until roiH) {
                val row = y * roiW
                for (x in 0 until roiW) {
                    if (roiMasks.holeMask[row + x]) {
                        sx += x
                        sy += y
                        n++
                    }
                }
            }
            anchorDestPxX = if (n > 0) sx / n else roiW * 0.5f
            anchorDestPxY = if (n > 0) sy / n else roiH * 0.5f
        }

        // Resolve source anchor in ROI pixel coordinates
        val anchorSrcPxX: Float
        val anchorSrcPxY: Float
        if (!operation.autoSource && operation.sourceX != null && operation.sourceY != null) {
            anchorSrcPxX = operation.sourceX.coerceIn(0f, 1f) * (fullWidth - 1) - roiLeft
            anchorSrcPxY = operation.sourceY.coerceIn(0f, 1f) * (fullHeight - 1) - roiTop
        } else if (!operation.autoSource) {
            anchorSrcPxX = anchorDestPxX + operation.cloneTransform.offsetX * fullWidth
            anchorSrcPxY = anchorDestPxY + operation.cloneTransform.offsetY * fullHeight
        } else {
            val best = SourceRegionFinder.findBestSourceOffset(srcR, srcG, srcB, roiMasks.holeMask, roiW, roiH)
            anchorSrcPxX = anchorDestPxX + best.offsetX
            anchorSrcPxY = anchorDestPxY + best.offsetY
        }

        val ct: CloneTransformSettings = operation.cloneTransform
        val rad = Math.toRadians(ct.rotationDegrees.toDouble())
        val cosR = cos(rad).toFloat()
        val sinR = sin(rad).toFloat()
        val invScale = 1f / ct.scale.coerceIn(0.25f, 4.0f)
        val flipSign = if (ct.flipHorizontal) -1f else 1f
        val flow = (ct.flow / 100f).coerceIn(0.05f, 1f)
        val opacity = operation.opacity.coerceIn(0f, 1f)

        val sampledRgb = FloatArray(3)

        if (addStrokes.isEmpty()) {
            // Area-based clone (e.g., lasso or AI mask selection)
            for (y in 0 until roiH) {
                val row = y * roiW
                for (x in 0 until roiW) {
                    val idx = row + x
                    val a = (roiMasks.blendAlpha[idx] * flow).coerceIn(0f, 1f)
                    if (a <= 0.001f) continue
                    val dx = (x - anchorDestPxX) * invScale * flipSign
                    val dy = (y - anchorDestPxY) * invScale
                    val sx = anchorSrcPxX + dx * cosR - dy * sinR
                    val sy = anchorSrcPxY + dx * sinR + dy * cosR
                    sampleBilinearRgb(srcR, srcG, srcB, roiW, roiH, sx, sy, sampledRgb)
                    outR[idx] = sampledRgb[0]
                    outG[idx] = sampledRgb[1]
                    outB[idx] = sampledRgb[2]
                    outAlpha[idx] = a
                }
            }
        } else {
            // Paint each dab with precise aligned or non-aligned source mapping and flow accumulation
            val accumR = FloatArray(count)
            val accumG = FloatArray(count)
            val accumB = FloatArray(count)
            val accumA = FloatArray(count)

            for (sIdx in strokes.indices) {
                val st = strokes[sIdx]
                val cx = st.x.coerceIn(0f, 1f) * (fullWidth - 1) - roiLeft
                val cy = st.y.coerceIn(0f, 1f) * (fullHeight - 1) - roiTop
                val rPx = max(2f, st.radius.coerceIn(0.004f, 0.30f) * longEdge)
                val featherFrac = operation.feather.coerceIn(0.05f, 0.95f)
                val innerR = rPx * (1f - featherFrac * 0.70f)

                val x0 = floor(cx - rPx).toInt().coerceIn(0, roiW - 1)
                val x1 = ceil(cx + rPx).toInt().coerceIn(0, roiW - 1)
                val y0 = floor(cy - rPx).toInt().coerceIn(0, roiH - 1)
                val y1 = ceil(cy + rPx).toInt().coerceIn(0, roiH - 1)

                // In non-aligned mode, each stroke dab re-anchors at anchorSrcPx;
                // in aligned mode, source shifts strictly with destination relative to first stroke.
                val refDestX = if (ct.aligned) anchorDestPxX else cx
                val refDestY = if (ct.aligned) anchorDestPxY else cy

                for (y in y0..y1) {
                    val row = y * roiW
                    for (x in x0..x1) {
                        val dist = hypot(x - cx, y - cy)
                        if (dist >= rPx) continue
                        val falloff = if (dist <= innerR) {
                            1f
                        } else {
                            val t = ((dist - innerR) / (rPx - innerR).coerceAtLeast(1e-4f)).coerceIn(0f, 1f)
                            1f - t * t * (3f - 2f * t)
                        }
                        val idx = row + x
                        if (st.isEraser) {
                            accumA[idx] = (accumA[idx] * (1f - falloff)).coerceIn(0f, 1f)
                            continue
                        }

                        val dx = (x - refDestX) * invScale * flipSign
                        val dy = (y - refDestY) * invScale
                        val sx = anchorSrcPxX + dx * cosR - dy * sinR
                        val sy = anchorSrcPxY + dx * sinR + dy * cosR
                        sampleBilinearRgb(srcR, srcG, srcB, roiW, roiH, sx, sy, sampledRgb)

                        val dabAlpha = (falloff * flow).coerceIn(0f, 1f)
                        val prevA = accumA[idx]
                        val nextA = (prevA + dabAlpha * (1f - prevA)).coerceIn(0f, 1f)
                        if (nextA > 1e-4f) {
                            val blend = dabAlpha / nextA
                            accumR[idx] = accumR[idx] * (1f - blend) + sampledRgb[0] * blend
                            accumG[idx] = accumG[idx] * (1f - blend) + sampledRgb[1] * blend
                            accumB[idx] = accumB[idx] * (1f - blend) + sampledRgb[2] * blend
                            accumA[idx] = nextA
                        }
                    }
                }
            }

            for (i in 0 until count) {
                val a = accumA[i].coerceIn(0f, 1f)
                if (a > 0.001f) {
                    outR[i] = accumR[i]
                    outG[i] = accumG[i]
                    outB[i] = accumB[i]
                    outAlpha[i] = a
                }
            }
        }

        val resolvedNormX = ((anchorSrcPxX + roiLeft) / (fullWidth - 1).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val resolvedNormY = ((anchorSrcPxY + roiTop) / (fullHeight - 1).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        return CloneResult(outR, outG, outB, outAlpha, resolvedNormX, resolvedNormY)
    }

    internal fun sampleBilinearRgb(
        r: FloatArray,
        g: FloatArray,
        b: FloatArray,
        w: Int,
        h: Int,
        fx: Float,
        fy: Float,
        out: FloatArray
    ) {
        val cx = fx.coerceIn(0f, (w - 1).toFloat())
        val cy = fy.coerceIn(0f, (h - 1).toFloat())
        val x0 = floor(cx).toInt().coerceIn(0, w - 1)
        val y0 = floor(cy).toInt().coerceIn(0, h - 1)
        val x1 = min(w - 1, x0 + 1)
        val y1 = min(h - 1, y0 + 1)
        val tx = cx - x0
        val ty = cy - y0
        val itx = 1f - tx
        val ity = 1f - ty

        val i00 = y0 * w + x0
        val i10 = y0 * w + x1
        val i01 = y1 * w + x0
        val i11 = y1 * w + x1

        val w00 = itx * ity
        val w10 = tx * ity
        val w01 = itx * ty
        val w11 = tx * ty

        out[0] = r[i00] * w00 + r[i10] * w10 + r[i01] * w01 + r[i11] * w11
        out[1] = g[i00] * w00 + g[i10] * w10 + g[i01] * w01 + g[i11] * w11
        out[2] = b[i00] * w00 + b[i10] * w10 + b[i01] * w01 + b[i11] * w11
    }
}
