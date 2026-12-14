package com.example.restoration

import com.example.aimask.AiMaskResolver
import com.example.domain.model.NormalizedPoint
import com.example.domain.model.RestorationOperation
import com.example.domain.model.RestorationStrokePoint
import com.example.imageprocessing.EffectsProcessor
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class RasterizedSelectionMask(
    val fullWidth: Int,
    val fullHeight: Int,
    val minX: Int,
    val minY: Int,
    val maxX: Int,
    val maxY: Int,
    val selectedPixelCount: Int,
    /** Hard/core selection mask in ROI coordinates (1f inside target to reconstruct, 0f outside). */
    val buildRoiMasks: (roiLeft: Int, roiTop: Int, roiW: Int, roiH: Int, featherAmount: Float) -> RoiSelectionMasks
)

data class RoiSelectionMasks(
    val roiWidth: Int,
    val roiHeight: Int,
    /** Binary target mask: true = pixel must be reconstructed / overwritten. */
    val holeMask: BooleanArray,
    /** Continuous smooth blend alpha [0..1] for final compositing into the source image. */
    val blendAlpha: FloatArray
)

/**
 * Converts canonical [RestorationOperation] selection inputs (brush strokes, spot dabs, freehand
 * lasso polygons, or persisted AI masks) into exact pixel bounds and ROI masks.
 */
object RestorationMaskBuilder {

    fun analyzeSelectionBounds(
        operation: RestorationOperation,
        fullWidth: Int,
        fullHeight: Int,
        aiMaskResolver: AiMaskResolver?
    ): RasterizedSelectionMask {
        val longEdge = max(fullWidth, fullHeight).toFloat().coerceAtLeast(1f)
        var minX = fullWidth
        var minY = fullHeight
        var maxX = -1
        var maxY = -1
        var approxSelectedCount = 0

        val aiMask = operation.sourceAiMaskAssetId?.let { aiMaskResolver?.resolveMask(it) }

        if (aiMask != null) {
            // Scan AI mask at its native resolution and map bounds to full image coordinates
            val mw = aiMask.width
            val mh = aiMask.height
            var mMinX = mw
            var mMinY = mh
            var mMaxX = -1
            var mMaxY = -1
            var mCount = 0
            for (y in 0 until mh) {
                val row = y * mw
                for (x in 0 until mw) {
                    if (aiMask.alpha[row + x] >= 0.35f) {
                        if (x < mMinX) mMinX = x
                        if (x > mMaxX) mMaxX = x
                        if (y < mMinY) mMinY = y
                        if (y > mMaxY) mMaxY = y
                        mCount++
                    }
                }
            }
            if (mCount > 0) {
                val sx = fullWidth.toFloat() / mw.toFloat()
                val sy = fullHeight.toFloat() / mh.toFloat()
                minX = min(minX, floor(mMinX * sx).toInt().coerceIn(0, fullWidth - 1))
                minY = min(minY, floor(mMinY * sy).toInt().coerceIn(0, fullHeight - 1))
                maxX = max(maxX, ceil((mMaxX + 1) * sx).toInt().coerceIn(0, fullWidth - 1))
                maxY = max(maxY, ceil((mMaxY + 1) * sy).toInt().coerceIn(0, fullHeight - 1))
                approxSelectedCount += (mCount * sx * sy).roundToInt().coerceAtLeast(1)
            }
        }

        if (operation.lassoPoints.size >= 3) {
            var pMinX = fullWidth
            var pMinY = fullHeight
            var pMaxX = -1
            var pMaxY = -1
            for (pt in operation.lassoPoints) {
                val px = (pt.x.coerceIn(0f, 1f) * (fullWidth - 1)).roundToInt()
                val py = (pt.y.coerceIn(0f, 1f) * (fullHeight - 1)).roundToInt()
                if (px < pMinX) pMinX = px
                if (px > pMaxX) pMaxX = px
                if (py < pMinY) pMinY = py
                if (py > pMaxY) pMaxY = py
            }
            if (pMaxX >= pMinX && pMaxY >= pMinY) {
                minX = min(minX, pMinX)
                minY = min(minY, pMinY)
                maxX = max(maxX, pMaxX)
                maxY = max(maxY, pMaxY)
                approxSelectedCount += max(1, ((pMaxX - pMinX + 1) * (pMaxY - pMinY + 1)) / 2)
            }
        }

        val addStrokes = operation.strokes.filter { !it.isEraser }
        for (st in addStrokes) {
            val cx = st.x.coerceIn(0f, 1f) * (fullWidth - 1)
            val cy = st.y.coerceIn(0f, 1f) * (fullHeight - 1)
            val rPx = max(2f, st.radius.coerceIn(0.004f, 0.30f) * longEdge)
            minX = min(minX, floor(cx - rPx).toInt().coerceIn(0, fullWidth - 1))
            minY = min(minY, floor(cy - rPx).toInt().coerceIn(0, fullHeight - 1))
            maxX = max(maxX, ceil(cx + rPx).toInt().coerceIn(0, fullWidth - 1))
            maxY = max(maxY, ceil(cy + rPx).toInt().coerceIn(0, fullHeight - 1))
            approxSelectedCount += (Math.PI * rPx * rPx * 0.45).roundToInt().coerceAtLeast(1)
        }

        if (maxX >= minX && maxY >= minY) {
            val boxArea = (maxX - minX + 1).toLong() * (maxY - minY + 1).toLong()
            approxSelectedCount = min(approxSelectedCount.toLong(), boxArea).toInt()
        } else {
            approxSelectedCount = 0
        }

        val builder: (Int, Int, Int, Int, Float) -> RoiSelectionMasks = { roiLeft, roiTop, roiW, roiH, featherAmount ->
            rasterizeInsideRoi(
                operation = operation,
                aiMask = aiMask,
                fullWidth = fullWidth,
                fullHeight = fullHeight,
                roiLeft = roiLeft,
                roiTop = roiTop,
                roiW = roiW,
                roiH = roiH,
                featherAmount = featherAmount
            )
        }

        return RasterizedSelectionMask(
            fullWidth = fullWidth,
            fullHeight = fullHeight,
            minX = minX,
            minY = minY,
            maxX = maxX,
            maxY = maxY,
            selectedPixelCount = approxSelectedCount,
            buildRoiMasks = builder
        )
    }

    private fun rasterizeInsideRoi(
        operation: RestorationOperation,
        aiMask: com.example.aimask.FloatMaskBuffer?,
        fullWidth: Int,
        fullHeight: Int,
        roiLeft: Int,
        roiTop: Int,
        roiW: Int,
        roiH: Int,
        featherAmount: Float
    ): RoiSelectionMasks {
        val count = roiW * roiH
        val rawWeight = FloatArray(count)
        val invFullW = 1f / (fullWidth - 1).coerceAtLeast(1).toFloat()
        val invFullH = 1f / (fullHeight - 1).coerceAtLeast(1).toFloat()
        val longEdge = max(fullWidth, fullHeight).toFloat().coerceAtLeast(1f)

        // 1. Optional AI mask base
        if (aiMask != null) {
            for (y in 0 until roiH) {
                val ny = (roiTop + y) * invFullH
                val row = y * roiW
                for (x in 0 until roiW) {
                    val nx = (roiLeft + x) * invFullW
                    rawWeight[row + x] = aiMask.sampleBilinear(nx, ny)
                }
            }
        }

        // 2. Optional closed lasso polygon (even-odd ray casting)
        if (operation.lassoPoints.size >= 3) {
            val poly = operation.lassoPoints
            val polyPxX = FloatArray(poly.size) { poly[it].x.coerceIn(0f, 1f) * (fullWidth - 1) - roiLeft }
            val polyPxY = FloatArray(poly.size) { poly[it].y.coerceIn(0f, 1f) * (fullHeight - 1) - roiTop }
            for (y in 0 until roiH) {
                val py = y.toFloat() + 0.5f
                val row = y * roiW
                for (x in 0 until roiW) {
                    val px = x.toFloat() + 0.5f
                    if (pointInPolygon(px, py, polyPxX, polyPxY)) {
                        rawWeight[row + x] = 1f
                    }
                }
            }
        }

        // 3. Brush / spot strokes (with smooth radial falloff + eraser support)
        if (operation.strokes.isNotEmpty()) {
            applyStrokesToMask(
                strokes = operation.strokes,
                rawWeight = rawWeight,
                roiLeft = roiLeft,
                roiTop = roiTop,
                roiW = roiW,
                roiH = roiH,
                fullWidth = fullWidth,
                fullHeight = fullHeight,
                longEdge = longEdge
            )
        }

        val holeMask = BooleanArray(count)
        for (i in 0 until count) {
            holeMask[i] = rawWeight[i] >= 0.32f
        }

        // 4. Smooth feathered blend alpha around the reconstructed boundary
        val blendAlpha = rawWeight.copyOf()
        val featherPx = (featherAmount.coerceIn(0f, 1f) * max(2f, min(roiW, roiH) * 0.06f))
            .roundToInt()
            .coerceIn(0, 14)
        if (featherPx > 0) {
            val tmp = FloatArray(count)
            val blurred = FloatArray(count)
            EffectsProcessor.boxBlurChannel(blendAlpha, roiW, roiH, featherPx, tmp, blurred)
            EffectsProcessor.boxBlurChannel(blurred, roiW, roiH, max(1, featherPx / 2), tmp, blendAlpha)
            // Keep interior of the hole solidly opaque so the unwanted object never ghosts back through
            for (i in 0 until count) {
                if (rawWeight[i] >= 0.85f) {
                    blendAlpha[i] = max(blendAlpha[i], rawWeight[i])
                }
            }
        }

        return RoiSelectionMasks(
            roiWidth = roiW,
            roiHeight = roiH,
            holeMask = holeMask,
            blendAlpha = blendAlpha
        )
    }

    private fun applyStrokesToMask(
        strokes: List<RestorationStrokePoint>,
        rawWeight: FloatArray,
        roiLeft: Int,
        roiTop: Int,
        roiW: Int,
        roiH: Int,
        fullWidth: Int,
        fullHeight: Int,
        longEdge: Float
    ) {
        for (i in strokes.indices) {
            val st = strokes[i]
            val cx = st.x.coerceIn(0f, 1f) * (fullWidth - 1) - roiLeft
            val cy = st.y.coerceIn(0f, 1f) * (fullHeight - 1) - roiTop
            val rPx = max(2f, st.radius.coerceIn(0.004f, 0.30f) * longEdge)
            val featherFrac = st.feather.coerceIn(0.05f, 0.95f)
            val innerR = rPx * (1f - featherFrac * 0.65f)

            // Connect consecutive same-mode strokes cleanly with capsules so fast drags never leave gaps
            val prev = if (i > 0 && strokes[i - 1].isEraser == st.isEraser) {
                val pcx = strokes[i - 1].x.coerceIn(0f, 1f) * (fullWidth - 1) - roiLeft
                val pcy = strokes[i - 1].y.coerceIn(0f, 1f) * (fullHeight - 1) - roiTop
                if (hypot(cx - pcx, cy - pcy) <= rPx * 3.5f) pcx to pcy else null
            } else null

            val x0 = floor(min(cx, prev?.first ?: cx) - rPx).toInt().coerceIn(0, roiW - 1)
            val x1 = ceil(max(cx, prev?.first ?: cx) + rPx).toInt().coerceIn(0, roiW - 1)
            val y0 = floor(min(cy, prev?.second ?: cy) - rPx).toInt().coerceIn(0, roiH - 1)
            val y1 = ceil(max(cy, prev?.second ?: cy) + rPx).toInt().coerceIn(0, roiH - 1)

            for (y in y0..y1) {
                val row = y * roiW
                for (x in x0..x1) {
                    val dist = if (prev != null) {
                        distanceToSegment(x.toFloat(), y.toFloat(), prev.first, prev.second, cx, cy)
                    } else {
                        hypot(x - cx, y - cy)
                    }
                    if (dist >= rPx) continue
                    val w = if (dist <= innerR) {
                        1f
                    } else {
                        val t = ((dist - innerR) / (rPx - innerR).coerceAtLeast(1e-4f)).coerceIn(0f, 1f)
                        1f - t * t * (3f - 2f * t)
                    }
                    val idx = row + x
                    rawWeight[idx] = if (st.isEraser) {
                        (rawWeight[idx] * (1f - w)).coerceIn(0f, 1f)
                    } else {
                        max(rawWeight[idx], w)
                    }
                }
            }
        }
    }

    private fun distanceToSegment(px: Float, py: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x2 - x1
        val dy = y2 - y1
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 1e-6f) return hypot(px - x1, py - y1)
        val t = (((px - x1) * dx + (py - y1) * dy) / lenSq).coerceIn(0f, 1f)
        return hypot(px - (x1 + t * dx), py - (y1 + t * dy))
    }

    private fun pointInPolygon(px: Float, py: Float, polyX: FloatArray, polyY: FloatArray): Boolean {
        var inside = false
        var j = polyX.size - 1
        for (i in polyX.indices) {
            val yi = polyY[i]
            val yj = polyY[j]
            if ((yi > py) != (yj > py)) {
                val intersectX = (polyX[j] - polyX[i]) * (py - yi) / (yj - yi + 1e-7f) + polyX[i]
                if (px < intersectX) inside = !inside
            }
            j = i
        }
        return inside
    }
}
