package com.example.imageprocessing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import com.example.aimask.AiMaskResolver
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.CropSettings
import com.example.domain.model.GeometrySettings
import com.example.domain.model.MaskOverlayMode
import com.example.lut.LutProcessingEngine
import com.example.restoration.ImageRestorationEngine
import com.example.restoration.RestorationAssetResolver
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
    val lutEngine: LutProcessingEngine = LutProcessingEngine(),
    val aiMaskResolver: AiMaskResolver? = null,
    val restorationAssetResolver: RestorationAssetResolver? = null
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
        overlayMode: MaskOverlayMode = MaskOverlayMode.RED_TINT,
        strictRequireLut: Boolean = false,
        onProgress: ((Float) -> Unit)? = null
    ): Bitmap = withContext(Dispatchers.Default) {
        coroutineContext.ensureActive()

        if (strictRequireLut && !settings.lut.isNeutral() && !lutEngine.isLutResolvable(settings.lut.lutId)) {
            throw com.example.domain.model.MissingLutDependencyException(settings.lut.lutId ?: "")
        }
        if (strictRequireLut && !settings.restoration.isNeutral()) {
            ImageRestorationEngine.validateRestorationAssetsStrict(settings.restoration, restorationAssetResolver)
        }

        val hasPixelWork = hasPixelPipelineWork(settings, overlayMaskId)
        val output = if (!hasPixelWork) {
            source.copy(Bitmap.Config.ARGB_8888, true)
        } else {
            processPixelsTiled(
                source = source,
                settings = settings,
                overlayMaskId = overlayMaskId,
                overlayMode = overlayMode,
                strictRequireLut = strictRequireLut,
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
        overlayMaskId: String? = null,
        overlayMode: MaskOverlayMode = MaskOverlayMode.RED_TINT,
        strictRequireLut: Boolean = false
    ): Bitmap {
        if (strictRequireLut && !settings.lut.isNeutral() && !lutEngine.isLutResolvable(settings.lut.lutId)) {
            throw com.example.domain.model.MissingLutDependencyException(settings.lut.lutId ?: "")
        }
        if (strictRequireLut && !settings.restoration.isNeutral()) {
            ImageRestorationEngine.validateRestorationAssetsStrict(settings.restoration, restorationAssetResolver)
        }
        val hasPixelWork = hasPixelPipelineWork(settings, overlayMaskId)
        val output = if (!hasPixelWork) {
            source.copy(Bitmap.Config.ARGB_8888, true)
        } else {
            processPixelsTiled(
                source = source,
                settings = settings,
                overlayMaskId = overlayMaskId,
                overlayMode = overlayMode,
                strictRequireLut = strictRequireLut,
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

    /**
     * High-bit-depth processing entrypoint for developed RAW [com.example.raw.FloatRgbBuffer]s.
     *
     * Executes Stages 14–22 (Global adjustments, Tone Curves, HSL, Color Grading, LUTs, Local/AI Masks,
     * Effects, Detail, and lossless rotation/flip/crop) strictly in 32-bit float precision —
     * NEVER quantizing through 8-bit ARGB_8888 so 16-bit PNG/TIFF export preserves full tonal depth.
     */
    suspend fun processFloatBuffer(
        source: com.example.raw.FloatRgbBuffer,
        settings: AdjustmentSettings,
        applyCropAndGeometry: Boolean = true,
        overlayMaskId: String? = null,
        overlayMode: MaskOverlayMode = MaskOverlayMode.RED_TINT,
        strictRequireLut: Boolean = false,
        onProgress: ((Float) -> Unit)? = null
    ): com.example.raw.FloatRgbBuffer = withContext(Dispatchers.Default) {
        processFloatBufferSync(
            source = source,
            settings = settings,
            applyCropAndGeometry = applyCropAndGeometry,
            overlayMaskId = overlayMaskId,
            overlayMode = overlayMode,
            strictRequireLut = strictRequireLut,
            checkCancellation = { coroutineContext.ensureActive() },
            onProgress = onProgress
        )
    }

    fun processFloatBufferSync(
        source: com.example.raw.FloatRgbBuffer,
        settings: AdjustmentSettings,
        applyCropAndGeometry: Boolean = true,
        overlayMaskId: String? = null,
        overlayMode: MaskOverlayMode = MaskOverlayMode.RED_TINT,
        strictRequireLut: Boolean = false,
        checkCancellation: () -> Unit = {},
        onProgress: ((Float) -> Unit)? = null
    ): com.example.raw.FloatRgbBuffer {
        checkCancellation()
        if (strictRequireLut && !settings.lut.isNeutral() && !lutEngine.isLutResolvable(settings.lut.lutId)) {
            throw com.example.domain.model.MissingLutDependencyException(settings.lut.lutId ?: "")
        }
        if (strictRequireLut && !settings.restoration.isNeutral()) {
            ImageRestorationEngine.validateRestorationAssetsStrict(settings.restoration, restorationAssetResolver)
        }

        val hasPixelWork = hasPixelPipelineWork(settings, overlayMaskId)
        val processed = if (!hasPixelWork) {
            source.copy()
        } else {
            processFloatBufferTiled(
                source = source,
                settings = settings,
                overlayMaskId = overlayMaskId,
                overlayMode = overlayMode,
                strictRequireLut = strictRequireLut,
                checkCancellation = checkCancellation,
                onProgress = onProgress
            )
        }

        checkCancellation()
        if (applyCropAndGeometry && (!settings.crop.isNeutral() || !settings.geometry.isNeutral())) {
            return applyGeometryAndCropFloat(processed, settings.crop, settings.geometry)
        }
        return processed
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
            !settings.restoration.isNeutral() ||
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
        overlayMode: MaskOverlayMode,
        strictRequireLut: Boolean,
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
            EffectsProcessor.computeRequiredHalo(settings.effects, settings.detail, fullW, fullH, settings.masks)
        } else 0

        // Precompute curve LUTs, gains, and resolve active photographic LUT once for all tiles
        val prepared = preparePerPixelParams(settings)
        val activeLut = if (!settings.lut.isNeutral()) {
            lutEngine.resolveLut(settings.lut.lutId)
                ?: if (strictRequireLut && !settings.lut.lutId.isNullOrBlank()) {
                    throw com.example.domain.model.MissingLutDependencyException(settings.lut.lutId)
                } else null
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

                // Stage 0.5: Non-destructive committed restoration patches in canonical pre-crop space
                if (!settings.restoration.isNeutral()) {
                    ImageRestorationEngine.applyCommittedPatchesToTile(
                        rBuf = rBuf,
                        gBuf = gBuf,
                        bBuf = bBuf,
                        tileLeft = extX0,
                        tileTop = extY0,
                        tileW = extW,
                        tileH = extH,
                        fullW = fullW,
                        fullH = fullH,
                        operations = settings.restoration.activeCommittedOperations(),
                        resolver = restorationAssetResolver,
                        strict = strictRequireLut
                    )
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
                        preloadedLut = activeLut,
                        strictRequireLut = strictRequireLut
                    )
                }

                // Stage 7: Local & AI Masks (global normalized coordinates)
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
                        overlayMaskId = overlayMaskId,
                        overlayMode = overlayMode,
                        aiMaskResolver = aiMaskResolver,
                        scratchTmp = scratchTmp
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

    /**
     * Executes the complete 32-bit float pixel pipeline directly on a [com.example.raw.FloatRgbBuffer]
     * using seamless halo-overlapped tiles, keeping 100% floating-point tonal fidelity from RAW
     * development through creative adjustments, LUTs, masks, effects, and detail into 16-bit export.
     */
    private inline fun processFloatBufferTiled(
        source: com.example.raw.FloatRgbBuffer,
        settings: AdjustmentSettings,
        overlayMaskId: String?,
        overlayMode: MaskOverlayMode,
        strictRequireLut: Boolean,
        checkCancellation: () -> Unit,
        noinline onProgress: ((Float) -> Unit)?
    ): com.example.raw.FloatRgbBuffer {
        val fullW = source.width
        val fullH = source.height
        val dst = com.example.raw.FloatRgbBuffer.allocate(fullW, fullH)

        val totalPixels = fullW.toLong() * fullH.toLong()
        val useTiling = totalPixels > tilePixelThreshold
        val step = if (useTiling) tileSize.coerceAtLeast(64) else max(fullW, fullH)
        val halo = if (useTiling) {
            EffectsProcessor.computeRequiredHalo(settings.effects, settings.detail, fullW, fullH, settings.masks)
        } else 0

        val prepared = preparePerPixelParams(settings)
        val activeLut = if (!settings.lut.isNeutral()) {
            lutEngine.resolveLut(settings.lut.lutId)
                ?: if (strictRequireLut && !settings.lut.lutId.isNullOrBlank()) {
                    throw com.example.domain.model.MissingLutDependencyException(settings.lut.lutId)
                } else null
        } else null

        val cols = (fullW + step - 1) / step
        val rows = (fullH + step - 1) / step
        val totalTiles = max(1, cols * rows)
        var completedTiles = 0

        val maxTileW = min(fullW, step + halo * 2)
        val maxTileH = min(fullH, step + halo * 2)
        val maxBufLen = maxTileW * maxTileH

        val rBuf = FloatArray(maxBufLen)
        val gBuf = FloatArray(maxBufLen)
        val bBuf = FloatArray(maxBufLen)
        val scratchTmp = FloatArray(maxBufLen)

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

                // Copy extended tile directly from float source channels (zero 8-bit quantization)
                for (ry in 0 until extH) {
                    val srcOff = (extY0 + ry) * fullW + extX0
                    val dstOff = ry * extW
                    System.arraycopy(source.r, srcOff, rBuf, dstOff, extW)
                    System.arraycopy(source.g, srcOff, gBuf, dstOff, extW)
                    System.arraycopy(source.b, srcOff, bBuf, dstOff, extW)
                }

                // Stage 0.5: Non-destructive committed 32-bit float restoration patches (RAW/16-bit native)
                if (!settings.restoration.isNeutral()) {
                    ImageRestorationEngine.applyCommittedPatchesToTile(
                        rBuf = rBuf,
                        gBuf = gBuf,
                        bBuf = bBuf,
                        tileLeft = extX0,
                        tileTop = extY0,
                        tileW = extW,
                        tileH = extH,
                        fullW = fullW,
                        fullH = fullH,
                        operations = settings.restoration.activeCommittedOperations(),
                        resolver = restorationAssetResolver,
                        strict = strictRequireLut
                    )
                }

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

                if (activeLut != null && !settings.lut.isNeutral()) {
                    lutEngine.applyLutFloat(
                        rBuf = rBuf,
                        gBuf = gBuf,
                        bBuf = bBuf,
                        count = count,
                        settings = settings.lut,
                        preloadedLut = activeLut,
                        strictRequireLut = strictRequireLut
                    )
                }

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
                        overlayMaskId = overlayMaskId,
                        overlayMode = overlayMode,
                        aiMaskResolver = aiMaskResolver,
                        scratchTmp = scratchTmp
                    )
                }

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

                val padLeft = x0 - extX0
                val padTop = y0 - extY0
                for (ry in 0 until innerH) {
                    val srcOff = (padTop + ry) * extW + padLeft
                    val dstOff = (y0 + ry) * fullW + x0
                    for (rx in 0 until innerW) {
                        dst.r[dstOff + rx] = rBuf[srcOff + rx].coerceIn(0f, 1f)
                        dst.g[dstOff + rx] = gBuf[srcOff + rx].coerceIn(0f, 1f)
                        dst.b[dstOff + rx] = bBuf[srcOff + rx].coerceIn(0f, 1f)
                    }
                }

                completedTiles++
                onProgress?.invoke(completedTiles.toFloat() / totalTiles.toFloat())
                x0 += step
            }
            y0 += step
        }

        return dst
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

    /**
     * Applies rotation (90/180/270), flips, straighten, perspective keystone, and crop directly
     * in 32-bit float precision so 16-bit exports never lose tonal precision during geometry transforms.
     */
    fun applyGeometryAndCropFloat(
        source: com.example.raw.FloatRgbBuffer,
        crop: CropSettings,
        geometry: GeometrySettings
    ): com.example.raw.FloatRgbBuffer {
        var current = source

        // 1. Lossless 90/180/270 rotation + horizontal/vertical flip
        val rotNorm = ((crop.rotationDegrees % 360) + 360) % 360
        if (rotNorm != 0 || crop.flipHorizontal || crop.flipVertical) {
            val sw = current.width
            val sh = current.height
            val swap = rotNorm == 90 || rotNorm == 270
            val dw = if (swap) sh else sw
            val dh = if (swap) sw else sh
            val out = com.example.raw.FloatRgbBuffer.allocate(dw, dh)
            for (y in 0 until sh) {
                val rowOff = y * sw
                for (x in 0 until sw) {
                    var nx: Int
                    var ny: Int
                    when (rotNorm) {
                        90 -> {
                            nx = sh - 1 - y
                            ny = x
                        }
                        180 -> {
                            nx = sw - 1 - x
                            ny = sh - 1 - y
                        }
                        270 -> {
                            nx = y
                            ny = sw - 1 - x
                        }
                        else -> {
                            nx = x
                            ny = y
                        }
                    }
                    if (crop.flipHorizontal) nx = dw - 1 - nx
                    if (crop.flipVertical) ny = dh - 1 - ny
                    val sIdx = rowOff + x
                    val dIdx = ny * dw + nx
                    out.r[dIdx] = current.r[sIdx]
                    out.g[dIdx] = current.g[sIdx]
                    out.b[dIdx] = current.b[sIdx]
                }
            }
            current = out
        }

        // 2. Straighten (bilinear float resampling with auto-zoom to avoid black corners)
        if (abs(crop.straightenDegrees) > 0.05f) {
            val w = current.width
            val h = current.height
            val wf = w.toFloat()
            val hf = h.toFloat()
            val absRad = Math.toRadians(abs(crop.straightenDegrees).toDouble())
            val scale = max(
                (wf * cos(absRad).toFloat() + hf * sin(absRad).toFloat()) / wf,
                (hf * cos(absRad).toFloat() + wf * sin(absRad).toFloat()) / hf
            )
            val rad = Math.toRadians((-crop.straightenDegrees).toDouble())
            val cosR = cos(rad).toFloat() / scale
            val sinR = sin(rad).toFloat() / scale
            val cx = wf * 0.5f
            val cy = hf * 0.5f
            val out = com.example.raw.FloatRgbBuffer.allocate(w, h)
            for (y in 0 until h) {
                val dy = y - cy
                val rowOff = y * w
                for (x in 0 until w) {
                    val dx = x - cx
                    val sx = cx + dx * cosR - dy * sinR
                    val sy = cy + dx * sinR + dy * cosR
                    sampleBilinearFloat(current, sx, sy, out, rowOff + x)
                }
            }
            current = out
        }

        // 3. Perspective keystone via inverse Matrix polyToPoly in float precision
        if (!geometry.isNeutral()) {
            val w = current.width
            val h = current.height
            val wf = w.toFloat()
            val hf = h.toFloat()
            val vShift = (geometry.verticalPerspective / 100f) * wf * 0.16f
            val hShift = (geometry.horizontalPerspective / 100f) * hf * 0.16f
            val srcPoly = floatArrayOf(0f, 0f, wf, 0f, wf, hf, 0f, hf)
            val dstPoly = floatArrayOf(
                max(0f, vShift), max(0f, hShift),
                wf - max(0f, vShift), max(0f, -hShift),
                wf - max(0f, -vShift), hf - max(0f, -hShift),
                max(0f, -vShift), hf - max(0f, hShift)
            )
            val forward = Matrix()
            val inverse = Matrix()
            if (forward.setPolyToPoly(srcPoly, 0, dstPoly, 0, 4)) {
                val padScale = 1f + (abs(geometry.verticalPerspective) + abs(geometry.horizontalPerspective)) / 420f
                forward.postScale(padScale, padScale, wf * 0.5f, hf * 0.5f)
                if (forward.invert(inverse)) {
                    val m = FloatArray(9)
                    inverse.getValues(m)
                    val out = com.example.raw.FloatRgbBuffer.allocate(w, h)
                    for (y in 0 until h) {
                        val rowOff = y * w
                        val yf = y.toFloat()
                        for (x in 0 until w) {
                            val xf = x.toFloat()
                            val denom = (m[6] * xf + m[7] * yf + m[8]).takeIf { abs(it) > 1e-6f } ?: 1f
                            val sx = (m[0] * xf + m[1] * yf + m[2]) / denom
                            val sy = (m[3] * xf + m[4] * yf + m[5]) / denom
                            sampleBilinearFloat(current, sx, sy, out, rowOff + x)
                        }
                    }
                    current = out
                }
            }
        }

        // 4. Exact float crop
        val leftPx = (crop.left.coerceIn(0f, 0.95f) * current.width).roundToInt()
        val topPx = (crop.top.coerceIn(0f, 0.95f) * current.height).roundToInt()
        val rightPx = (crop.right.coerceIn(0.05f, 1f) * current.width).roundToInt()
        val bottomPx = (crop.bottom.coerceIn(0.05f, 1f) * current.height).roundToInt()

        val cropW = (rightPx - leftPx).coerceAtLeast(1).coerceAtMost(current.width - leftPx)
        val cropH = (bottomPx - topPx).coerceAtLeast(1).coerceAtMost(current.height - topPx)

        if (leftPx > 0 || topPx > 0 || cropW < current.width || cropH < current.height) {
            current = current.cropRegion(leftPx, topPx, cropW, cropH)
        }

        return current
    }

    private fun sampleBilinearFloat(
        src: com.example.raw.FloatRgbBuffer,
        sx: Float,
        sy: Float,
        dst: com.example.raw.FloatRgbBuffer,
        dstIdx: Int
    ) {
        val w = src.width
        val h = src.height
        val cx = sx.coerceIn(0f, (w - 1).toFloat())
        val cy = sy.coerceIn(0f, (h - 1).toFloat())
        val x0 = cx.toInt().coerceIn(0, w - 1)
        val y0 = cy.toInt().coerceIn(0, h - 1)
        val x1 = (x0 + 1).coerceAtMost(w - 1)
        val y1 = (y0 + 1).coerceAtMost(h - 1)
        val fx = cx - x0
        val fy = cy - y0
        val w00 = (1f - fx) * (1f - fy)
        val w10 = fx * (1f - fy)
        val w01 = (1f - fx) * fy
        val w11 = fx * fy

        val i00 = y0 * w + x0
        val i10 = y0 * w + x1
        val i01 = y1 * w + x0
        val i11 = y1 * w + x1

        dst.r[dstIdx] = src.r[i00] * w00 + src.r[i10] * w10 + src.r[i01] * w01 + src.r[i11] * w11
        dst.g[dstIdx] = src.g[i00] * w00 + src.g[i10] * w10 + src.g[i01] * w01 + src.g[i11] * w11
        dst.b[dstIdx] = src.b[i00] * w00 + src.b[i10] * w10 + src.b[i01] * w01 + src.b[i11] * w11
    }

    companion object {
        const val DEFAULT_TILE_SIZE = 1024
        const val DEFAULT_TILE_PIXEL_THRESHOLD = 2_000_000L // > 2 MP switches automatically to seamless tiled mode
    }
}
