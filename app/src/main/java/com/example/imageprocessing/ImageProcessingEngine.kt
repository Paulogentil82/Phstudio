package com.example.imageprocessing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.CropSettings
import com.example.domain.model.GeometrySettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Deterministic, UI-independent digital image processing engine for PH Studio.
 *
 * Processing Pipeline:
 * 1. White Balance (chromatic adaptation gains)
 * 2. Exposure, Gamma, Brightness, Tonal Regions (Highlights/Shadows/Whites/Blacks), Contrast
 * 3. Tone Curves (Master RGB + R/G/B Fritsch-Carlson cubic spline LUTs)
 * 4. 8-Channel HSL Mixer
 * 5. Adaptive Vibrance, Saturation, and B&W conversion
 * 6. 4-Way Color Grading (Shadows/Midtones/Highlights/Global)
 * 7. Local Masks (Linear/Radial Gradient, Manual Brush, Luminance/Color Range)
 * 8. Photographic Effects (Texture, Clarity, Dehaze, Soft Glow, Matte, Vignette, Film Grain)
 * 9. Detail & Quality (Edge-preserving Noise Reduction & Unsharp Mask Sharpening)
 * 10. Geometric Transformations & Non-Destructive Crop
 */
class ImageProcessingEngine {

    /**
     * Processes [source] according to [settings] on a background dispatcher, checking coroutine
     * cancellation between pipeline stages. Always returns a new Bitmap and never mutates [source].
     */
    suspend fun processBitmap(
        source: Bitmap,
        settings: AdjustmentSettings,
        applyCropAndGeometry: Boolean = true,
        overlayMaskId: String? = null
    ): Bitmap = withContext(Dispatchers.Default) {
        coroutineContext.ensureActive()

        val working = if (source.config == Bitmap.Config.ARGB_8888) {
            source.copy(Bitmap.Config.ARGB_8888, true)
        } else {
            source.copy(Bitmap.Config.ARGB_8888, true)
        }

        val hasPixelWork = !settings.light.isNeutral() ||
            !settings.color.isNeutral() ||
            !settings.curves.isNeutral() ||
            !settings.hsl.isNeutral() ||
            !settings.colorGrading.isNeutral() ||
            !settings.effects.isNeutral() ||
            !settings.detail.isNeutral() ||
            !settings.masks.isNeutral() ||
            overlayMaskId != null

        if (hasPixelWork) {
            val w = working.width
            val h = working.height
            val pixels = IntArray(w * h)
            working.getPixels(pixels, 0, w, 0, 0, w, h)

            // Stages 1–6: Single-pass per-pixel color & tonal pipeline (cache-friendly, zero allocations)
            val needsColorPass = !settings.light.isNeutral() ||
                !settings.color.isNeutral() ||
                !settings.curves.isNeutral() ||
                !settings.hsl.isNeutral() ||
                !settings.colorGrading.isNeutral()

            if (needsColorPass) {
                runPerPixelColorPipeline(pixels, settings)
            }

            coroutineContext.ensureActive()

            // Stage 7: Local Mask Adjustments
            if (!settings.masks.isNeutral() || overlayMaskId != null) {
                MaskProcessor.applyMasks(pixels, w, h, settings.masks, overlayMaskId)
            }

            coroutineContext.ensureActive()

            // Stage 8: Photographic Effects (Texture, Clarity, Dehaze, Vignette, Grain, Matte, Glow)
            if (!settings.effects.isNeutral()) {
                EffectsProcessor.applyEffects(pixels, w, h, settings.effects)
            }

            coroutineContext.ensureActive()

            // Stage 9: Detail (Noise Reduction & Sharpening)
            if (!settings.detail.isNeutral()) {
                EffectsProcessor.applyDetail(pixels, w, h, settings.detail)
            }

            working.setPixels(pixels, 0, w, 0, 0, w, h)
        }

        coroutineContext.ensureActive()

        // Stage 10: Geometry & Non-Destructive Crop
        if (applyCropAndGeometry && (!settings.crop.isNeutral() || !settings.geometry.isNeutral())) {
            val transformed = applyGeometryAndCrop(working, settings.crop, settings.geometry)
            if (transformed !== working) working.recycle()
            return@withContext transformed
        }

        working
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
        val working = source.copy(Bitmap.Config.ARGB_8888, true)
        val w = working.width
        val h = working.height
        val pixels = IntArray(w * h)
        working.getPixels(pixels, 0, w, 0, 0, w, h)

        val needsColorPass = !settings.light.isNeutral() ||
            !settings.color.isNeutral() ||
            !settings.curves.isNeutral() ||
            !settings.hsl.isNeutral() ||
            !settings.colorGrading.isNeutral()

        if (needsColorPass) {
            runPerPixelColorPipeline(pixels, settings)
        }
        if (!settings.masks.isNeutral() || overlayMaskId != null) {
            MaskProcessor.applyMasks(pixels, w, h, settings.masks, overlayMaskId)
        }
        if (!settings.effects.isNeutral()) {
            EffectsProcessor.applyEffects(pixels, w, h, settings.effects)
        }
        if (!settings.detail.isNeutral()) {
            EffectsProcessor.applyDetail(pixels, w, h, settings.detail)
        }
        working.setPixels(pixels, 0, w, 0, 0, w, h)

        if (applyCropAndGeometry && (!settings.crop.isNeutral() || !settings.geometry.isNeutral())) {
            val transformed = applyGeometryAndCrop(working, settings.crop, settings.geometry)
            if (transformed !== working) working.recycle()
            return transformed
        }
        return working
    }

    private fun runPerPixelColorPipeline(pixels: IntArray, settings: AdjustmentSettings) {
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

        val rgb = FloatArray(3)
        val scratchA = FloatArray(3)
        val scratchB = FloatArray(3)

        for (i in pixels.indices) {
            val p = pixels[i]
            val a = p and 0xFF000000.toInt()
            rgb[0] = ((p shr 16) and 0xFF) / 255f
            rgb[1] = ((p shr 8) and 0xFF) / 255f
            rgb[2] = (p and 0xFF) / 255f

            // 1. White Balance
            if (hasWb) {
                rgb[0] = (rgb[0] * wbGains[0]).coerceIn(0f, 1f)
                rgb[1] = (rgb[1] * wbGains[1]).coerceIn(0f, 1f)
                rgb[2] = (rgb[2] * wbGains[2]).coerceIn(0f, 1f)
            }

            // 2. Light Adjustments
            if (hasLight) {
                ColorMath.applyLightAdjustments(rgb, settings.light)
            }

            // 3. Tone Curves (per-channel then master)
            if (redLut != null) rgb[0] = redLut[(rgb[0] * 255f + 0.5f).toInt().coerceIn(0, 255)]
            if (greenLut != null) rgb[1] = greenLut[(rgb[1] * 255f + 0.5f).toInt().coerceIn(0, 255)]
            if (blueLut != null) rgb[2] = blueLut[(rgb[2] * 255f + 0.5f).toInt().coerceIn(0, 255)]
            if (masterLut != null) {
                rgb[0] = masterLut[(rgb[0] * 255f + 0.5f).toInt().coerceIn(0, 255)]
                rgb[1] = masterLut[(rgb[1] * 255f + 0.5f).toInt().coerceIn(0, 255)]
                rgb[2] = masterLut[(rgb[2] * 255f + 0.5f).toInt().coerceIn(0, 255)]
            }

            // 4. 8-Channel HSL Mixer
            if (hasHsl) {
                ColorMath.applyHsl(rgb, settings.hsl, scratchA)
            }

            // 5. Vibrance, Saturation & B&W
            if (hasColorSat) {
                ColorMath.applyVibranceAndSaturation(rgb, settings.color)
            }

            // 6. 4-Way Color Grading
            if (hasGrading) {
                ColorMath.applyColorGrading(rgb, settings.colorGrading, scratchB)
            }

            pixels[i] = a or
                ((rgb[0] * 255f + 0.5f).toInt().coerceIn(0, 255) shl 16) or
                ((rgb[1] * 255f + 0.5f).toInt().coerceIn(0, 255) shl 8) or
                (rgb[2] * 255f + 0.5f).toInt().coerceIn(0, 255)
        }
    }

    fun applyGeometryAndCrop(
        source: Bitmap,
        crop: CropSettings,
        geometry: GeometrySettings
    ): Bitmap {
        var current = source

        // 1. 90° Rotation & Flips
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

        // 2. Fine Straighten (auto-zooms cleanly so corners never expose empty black triangles)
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

        // 3. Projective Perspective Correction (Horizontal & Vertical keystone)
        if (!geometry.isNeutral()) {
            val w = current.width.toFloat()
            val h = current.height.toFloat()
            val vShift = (geometry.verticalPerspective / 100f) * w * 0.16f
            val hShift = (geometry.horizontalPerspective / 100f) * h * 0.16f

            val srcPoly = floatArrayOf(
                0f, 0f,
                w, 0f,
                w, h,
                0f, h
            )
            val dstPoly = floatArrayOf(
                max(0f, vShift), max(0f, hShift),
                w - max(0f, vShift), max(0f, -hShift),
                w - max(0f, -vShift), h - max(0f, -hShift),
                max(0f, -vShift), h - max(0f, hShift)
            )
            val m = Matrix()
            if (m.setPolyToPoly(srcPoly, 0, dstPoly, 0, 4)) {
                // Slight zoom to hide perspective edges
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

        // 4. Normalized Crop Rectangle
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
}
