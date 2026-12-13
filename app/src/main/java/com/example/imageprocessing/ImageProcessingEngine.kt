package com.example.imageprocessing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.CropSettings
import com.example.domain.model.GeometrySettings
import com.example.lut.LutProcessingEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Deterministic, UI-independent digital image processing engine for PH Studio.
 *
 * Key architecture features:
 * - Intermediate 32-bit float RGB channels across all pixel, mask, effect, and detail stages
 *   to avoid 8-bit quantization banding between stages while preserving alpha transparency.
 * - Seamless tile-based processing with spatial filter halo overlap for high-resolution photos
 *   (12 MP, 24 MP, 50 MP, 108 MP+) to keep working buffer memory bounded and cancellable.
 * - Resolution-aware spatial filter radii so preview and full-resolution export stay consistent.
 */
class ImageProcessingEngine(
    private val tileSize: Int = DEFAULT_TILE_SIZE,
    private val tilePixelThreshold: Long = DEFAULT_TILE_PIXEL_THRESHOLD,
    val lutEngine: LutProcessingEngine = LutProcessingEngine()
) {

    /**
     * Processes [source] according to [settings] on a background dispatcher, checking coroutine
     * cancellation between every tile. Always returns a new Bitmap and never mutates [source].
     */
    suspend fun processBitmap(
        source: Bitmap,
        settings: AdjustmentSettings,
        applyCropAndGeometry: Boolean = true,
        overlayMaskId: String? = null,
        onProgress: ((Float) -> Unit)? = null
    ): Bitmap = withContext(Dispatchers.Default) {
        coroutineContext.ensureActive()

        val hasPixelWork = hasPixelPipelineWork(settings, overlayMaskId)
        val output = if (!hasPixelWork) {
            source.copy(Bitmap.Config.ARGB_8888, true)
        } else {
            processPixelsTiled(
                source = source,
                settings = settings,
                overlayMaskId = overlayMaskId,
                checkCancellation = { coroutineContext.ensureActive() },
                onProgress = onProgress
            )
        }

        coroutineContext.ensureActive()

        if (applyCropAndGeometry && (!settings.crop.isNeutral() || !settings.geometry.isNeutral())) {
            val transformed = applyGeometryAndCrop(output, settings.crop, settings.geometry)
            if (transformed !== output) output.recycle()
            return@withContext transformed
        }

        output
    }

    /**
     * Synchronous processing entrypoint for deterministic unit tests and thumbnail generation.
     */
    fun processBitmapSync(
        source: Bitmap,
        settings: AdjustmentSettings,
        applyCropAndGeometry: Boolean = true,
        overlayMaskId: String? = null
    ): Bitmap {
        val hasPixelWork = hasPixelPipelineWork(settings, overlayMaskId)
        val output = if (!hasPixelWork) {
            source.copy(Bitmap.Config.ARGB_8888, true)
        } else {
            processPixelsTiled(
                source = source,
                settings = settings,
                overlayMaskId = overlayMaskId,
                checkCancellation = {},
                onProgress = null
            )
        }

        if (applyCropAndGeometry && (!settings.crop.isNeutral() || !settings.geometry.isNeutral())) {
            val transformed = applyGeometryAndCrop(output, settings.crop, settings.geometry)
            if (transformed !== output) output.recycle()
            return transformed
        }
        return output
    }

    private fun hasPixelPipelineWork(settings: AdjustmentSettings, overlayMaskId: String?): Boolean =
        !settings.light.isNeutral() ||
            !settings.color.isNeutral() ||
            !settings.curves.isNeutral() ||
            !settings.hsl.isNeutral() ||
            !settings.colorGrading.isNeutral() ||
            !settings.lut.isNeutral() ||
            !settings.effects.isNeutral() ||
            !settings.detail.isNeutral() ||
            !settings.masks.isNeutral() ||
            overlayMaskId != null

    /**
     * Executes the complete float-precision pixel pipeline over either a single full-frame buffer
     * (for small previews) or overlapping halo tiles (for large/high-res photos), reusing buffers
     * across tiles to keep peak memory bounded.
     */
    private inline fun processPixelsTiled(
        source: Bitmap,
        settings: AdjustmentSettings,
        overlayMaskId: String?,
        checkCancellation: () -> Unit,
        noinline onProgress: ((Float) -> Unit)?
    ): Bitmap {
        val fullW = source.width
        val fullH = source.height
        val dstBitmap = Bitmap.createBitmap(fullW, fullH, Bitmap.Config.ARGB_8888)

        val totalPixels = fullW.toLong() * fullH.toLong()
        val useTiling = totalPixels > tilePixelThreshold
        val step = if (useTiling) tileSize.coerceAtLeast(64) else max(fullW, fullH)
        val halo = if (useTiling) {
            EffectsProcessor.computeRequiredHalo(settings.effects, settings.detail, fullW, fullH)
        } else 0

        // Precompute curve LUTs, gains, and resolve active photographic LUT once for all tiles
        val prepared = preparePerPixelParams(settings)
        val activeLut = if (!settings.lut.isNeutral()) {
            lutEngine.resolveLut(settings.lut.lutId)
        } else null

        val cols = (fullW + step - 1) / step
        val rows = (fullH + step - 1) / step
        val totalTiles = max(1, cols * rows)
        var completedTiles = 0

        // Reusable tile working buffers sized to max possible tile+2*halo
        val maxTileW = min(fullW, step + halo * 2)
        val maxTileH = min(fullH, step + halo * 2)
        val maxBufLen = maxTileW * maxTileH

        val tilePixels = IntArray(maxBufLen)
        val rBuf = FloatArray(maxBufLen)
        val gBuf = FloatArray(maxBufLen)
        val bBuf = FloatArray(maxBufLen)
        val scratchTmp = FloatArray(maxBufLen)
        val outRow = IntArray(min(fullW, step))

        val rgb = FloatArray(3)
        val scratchA = FloatArray(3)
        val scratchB = FloatArray(3)

        var y0 = 0
        while (y0 < fullH) {
            val innerH = min(step, fullH - y0)
            val extY0 = max(0, y0 - halo)
            val extY1 = min(fullH, y0 + innerH + halo)
            val extH = extY1 - extY0

            var x0 = 0
            while (x0 < fullW) {
                checkCancellation()
                val innerW = min(step, fullW - x0)
                val extX0 = max(0, x0 - halo)
                val extX1 = min(fullW, x0 + innerW + halo)
                val extW = extX1 - extX0
                val count = extW * extH

                source.getPixels(tilePixels, 0, extW, extX0, extY0, extW, extH)

                // Unpack 8-bit sRGB to 32-bit float channels once
                for (i in 0 until count) {
                    val p = tilePixels[i]
                    rBuf[i] = ((p shr 16) and 0xFF) / 255f
                    gBuf[i] = ((p shr 8) and 0xFF) / 255f
                    bBuf[i] = (p and 0xFF) / 255f
                }

                // Stages 1–6: Per-pixel color, light, curves, HSL, vibrance/sat, color grading
                if (prepared.needsColorPass) {
                    runPerPixelColorPipelineFloat(
                        rBuf = rBuf,
                        gBuf = gBuf,
                        bBuf = bBuf,
                        count = count,
                        settings = settings,
                        prepared = prepared,
                        rgb = rgb,
                        scratchA = scratchA,
                        scratchB = scratchB
                    )
                }

                // Stage 6.5: Photographic 1D / 3D LUT in 32-bit float precision
                if (activeLut != null && !settings.lut.isNeutral()) {
                    lutEngine.applyLutFloat(
                        rBuf = rBuf,
                        gBuf = gBuf,
                        bBuf = bBuf,
                        count = count,
                        settings = settings.lut,
                        preloadedLut = activeLut
                    )
                }

                // Stage 7: Local Masks (global normalized coordinates)
                if (!settings.masks.isNeutral() || overlayMaskId != null) {
                    MaskProcessor.applyMasksFloat(
                        rBuf = rBuf,
                        gBuf = gBuf,
                        bBuf = bBuf,
                        tileW = extW,
                        tileH = extH,
                        originX = extX0,
                        originY = extY0,
                        fullW = fullW,
                        fullH = fullH,
                        masks = settings.masks,
                        overlayMaskId = overlayMaskId
                    )
                }

                // Stage 8: Spatial & Photographic Effects
                if (!settings.effects.isNeutral()) {
                    EffectsProcessor.applyEffectsFloat(
                        rBuf = rBuf,
                        gBuf = gBuf,
                        bBuf = bBuf,
                        tileW = extW,
                        tileH = extH,
                        originX = extX0,
                        originY = extY0,
                        fullW = fullW,
                        fullH = fullH,
                        effects = settings.effects,
                        scratchTmp = scratchTmp
                    )
                }

                // Stage 9: Detail (Noise Reduction & Sharpening)
                if (!settings.detail.isNeutral()) {
                    EffectsProcessor.applyDetailFloat(
                        rBuf = rBuf,
                        gBuf = gBuf,
                        bBuf = bBuf,
                        tileW = extW,
                        tileH = extH,
                        fullW = fullW,
                        fullH = fullH,
                        detail = settings.detail,
                        scratchTmp = scratchTmp
                    )
                }

                // Pack interior non-halo pixels back to 8-bit ARGB preserving original alpha
                val padLeft = x0 - extX0
                val padTop = y0 - extY0
                for (ry in 0 until innerH) {
                    val srcRowOffset = (padTop + ry) * extW + padLeft
                    for (rx in 0 until innerW) {
                        val idx = srcRowOffset + rx
                        val alpha = tilePixels[idx] and 0xFF000000.toInt()
                        outRow[rx] = alpha or
                            ((rBuf[idx] * 255f + 0.5f).toInt().coerceIn(0, 255) shl 16) or
                            ((gBuf[idx] * 255f + 0.5f).toInt().coerceIn(0, 255) shl 8) or
                            (bBuf[idx] * 255f + 0.5f).toInt().coerceIn(0, 255)
                    }
                    dstBitmap.setPixels(outRow, 0, innerW, x0, y0 + ry, innerW, 1)
                }

                completedTiles++
                onProgress?.invoke(completedTiles.toFloat() / totalTiles.toFloat())
                x0 += step
            }
            y0 += step
        }

        return dstBitmap
    }

    private class PreparedColorParams(
        val needsColorPass: Boolean,
        val hasWb: Boolean,
        val wbGains: FloatArray,
        val hasLight: Boolean,
        val masterLut: FloatArray?,
        val redLut: FloatArray?,
        val greenLut: FloatArray?,
        val blueLut: FloatArray?,
        val hasHsl: Boolean,
        val hasColorSat: Boolean,
        val hasGrading: Boolean
    )

    private fun preparePerPixelParams(settings: AdjustmentSettings): PreparedColorParams {
        val hasWb = abs(settings.color.temperature) > 0.01f || abs(settings.color.tint) > 0.01f
        val wbGains = FloatArray(3) { 1f }
        if (hasWb) {
            ColorMath.computeWhiteBalanceGains(settings.color.temperature, settings.color.tint, wbGains)
        }
        val hasLight = !settings.light.isNeutral()
        val hasCurves = !settings.curves.isNeutral()
        val masterLut = if (hasCurves && !settings.curves.master.isNeutral()) ToneCurveMath.buildLut(settings.curves.master) else null
        val redLut = if (hasCurves && !settings.curves.red.isNeutral()) ToneCurveMath.buildLut(settings.curves.red) else null
        val greenLut = if (hasCurves && !settings.curves.green.isNeutral()) ToneCurveMath.buildLut(settings.curves.green) else null
        val blueLut = if (hasCurves && !settings.curves.blue.isNeutral()) ToneCurveMath.buildLut(settings.curves.blue) else null
        val hasHsl = !settings.hsl.isNeutral()
        val hasColorSat = abs(settings.color.vibrance) > 0.01f ||
            abs(settings.color.saturation) > 0.01f ||
            settings.color.isBlackAndWhite
        val hasGrading = !settings.colorGrading.isNeutral()

        val needsColorPass = hasWb || hasLight || hasCurves || hasHsl || hasColorSat || hasGrading
        return PreparedColorParams(
            needsColorPass = needsColorPass,
            hasWb = hasWb,
            wbGains = wbGains,
            hasLight = hasLight,
            masterLut = masterLut,
            redLut = redLut,
            greenLut = greenLut,
            blueLut = blueLut,
            hasHsl = hasHsl,
            hasColorSat = hasColorSat,
            hasGrading = hasGrading
        )
    }

    private fun evalLutSmooth(lut: FloatArray, v: Float): Float {
        val scaled = v.coerceIn(0f, 1f) * 255f
        val idx0 = scaled.toInt().coerceIn(0, 255)
        val idx1 = (idx0 + 1).coerceAtMost(255)
        val frac = scaled - idx0
        return lut[idx0] + (lut[idx1] - lut[idx0]) * frac
    }

    private fun runPerPixelColorPipelineFloat(
        rBuf: FloatArray,
        gBuf: FloatArray,
        bBuf: FloatArray,
        count: Int,
        settings: AdjustmentSettings,
        prepared: PreparedColorParams,
        rgb: FloatArray,
        scratchA: FloatArray,
        scratchB: FloatArray
    ) {
        val wbGains = prepared.wbGains
        val masterLut = prepared.masterLut
        val redLut = prepared.redLut
        val greenLut = prepared.greenLut
        val blueLut = prepared.blueLut

        for (i in 0 until count) {
            rgb[0] = rBuf[i]
            rgb[1] = gBuf[i]
            rgb[2] = bBuf[i]

            if (prepared.hasWb) {
                rgb[0] = (rgb[0] * wbGains[0]).coerceIn(0f, 1f)
                rgb[1] = (rgb[1] * wbGains[1]).coerceIn(0f, 1f)
                rgb[2] = (rgb[2] * wbGains[2]).coerceIn(0f, 1f)
            }

            if (prepared.hasLight) {
                ColorMath.applyLightAdjustments(rgb, settings.light)
            }

            if (redLut != null) rgb[0] = evalLutSmooth(redLut, rgb[0])
            if (greenLut != null) rgb[1] = evalLutSmooth(greenLut, rgb[1])
            if (blueLut != null) rgb[2] = evalLutSmooth(blueLut, rgb[2])
            if (masterLut != null) {
                rgb[0] = evalLutSmooth(masterLut, rgb[0])
                rgb[1] = evalLutSmooth(masterLut, rgb[1])
                rgb[2] = evalLutSmooth(masterLut, rgb[2])
            }

            if (prepared.hasHsl) {
                ColorMath.applyHsl(rgb, settings.hsl, scratchA)
            }

            if (prepared.hasColorSat) {
                ColorMath.applyVibranceAndSaturation(rgb, settings.color)
            }

            if (prepared.hasGrading) {
                ColorMath.applyColorGrading(rgb, settings.colorGrading, scratchB)
            }

            rBuf[i] = rgb[0].coerceIn(0f, 1f)
            gBuf[i] = rgb[1].coerceIn(0f, 1f)
            bBuf[i] = rgb[2].coerceIn(0f, 1f)
        }
    }

    fun applyGeometryAndCrop(
        source: Bitmap,
        crop: CropSettings,
        geometry: GeometrySettings
    ): Bitmap {
        var current = source

        if (crop.rotationDegrees != 0 || crop.flipHorizontal || crop.flipVertical) {
            val m = Matrix()
            if (crop.rotationDegrees != 0) m.postRotate(crop.rotationDegrees.toFloat())
            m.postScale(
                if (crop.flipHorizontal) -1f else 1f,
                if (crop.flipVertical) -1f else 1f
            )
            val next = Bitmap.createBitmap(current, 0, 0, current.width, current.height, m, true)
            if (current !== source && next !== current) current.recycle()
            current = next
        }

        if (abs(crop.straightenDegrees) > 0.05f) {
            val w = current.width.toFloat()
            val h = current.height.toFloat()
            val rad = Math.toRadians(abs(crop.straightenDegrees).toDouble())
            val sinA = sin(rad).toFloat()
            val cosA = cos(rad).toFloat()
            val scale = max((w * cosA + h * sinA) / w, (h * cosA + w * sinA) / h)
            val out = Bitmap.createBitmap(current.width, current.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val m = Matrix().apply {
                postTranslate(-w * 0.5f, -h * 0.5f)
                postRotate(crop.straightenDegrees)
                postScale(scale, scale)
                postTranslate(w * 0.5f, h * 0.5f)
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(current, m, paint)
            if (current !== source) current.recycle()
            current = out
        }

        if (!geometry.isNeutral()) {
            val w = current.width.toFloat()
            val h = current.height.toFloat()
            val vShift = (geometry.verticalPerspective / 100f) * w * 0.16f
            val hShift = (geometry.horizontalPerspective / 100f) * h * 0.16f

            val srcPoly = floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h)
            val dstPoly = floatArrayOf(
                max(0f, vShift), max(0f, hShift),
                w - max(0f, vShift), max(0f, -hShift),
                w - max(0f, -vShift), h - max(0f, -hShift),
                max(0f, -vShift), h - max(0f, hShift)
            )
            val m = Matrix()
            if (m.setPolyToPoly(srcPoly, 0, dstPoly, 0, 4)) {
                val padScale = 1f + (abs(geometry.verticalPerspective) + abs(geometry.horizontalPerspective)) / 420f
                m.postScale(padScale, padScale, w * 0.5f, h * 0.5f)
                val out = Bitmap.createBitmap(current.width, current.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                canvas.drawBitmap(current, m, paint)
                if (current !== source) current.recycle()
                current = out
            }
        }

        val leftPx = (crop.left.coerceIn(0f, 0.95f) * current.width).roundToInt()
        val topPx = (crop.top.coerceIn(0f, 0.95f) * current.height).roundToInt()
        val rightPx = (crop.right.coerceIn(0.05f, 1f) * current.width).roundToInt()
        val bottomPx = (crop.bottom.coerceIn(0.05f, 1f) * current.height).roundToInt()

        val cropW = (rightPx - leftPx).coerceAtLeast(1).coerceAtMost(current.width - leftPx)
        val cropH = (bottomPx - topPx).coerceAtLeast(1).coerceAtMost(current.height - topPx)

        if (leftPx > 0 || topPx > 0 || cropW < current.width || cropH < current.height) {
            val cropped = Bitmap.createBitmap(current, leftPx, topPx, cropW, cropH)
            if (current !== source && cropped !== current) current.recycle()
            current = cropped
        }

        return current
    }

    companion object {
        const val DEFAULT_TILE_SIZE = 1024
        const val DEFAULT_TILE_PIXEL_THRESHOLD = 2_000_000L // > 2 MP switches automatically to seamless tiled mode
    }
}
