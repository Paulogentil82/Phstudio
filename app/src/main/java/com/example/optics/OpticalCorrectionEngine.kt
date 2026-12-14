package com.example.optics

import android.graphics.Bitmap
import android.graphics.Color
import com.example.domain.model.CropSettings
import com.example.domain.model.GeometrySettings
import com.example.domain.model.OpticalCorrectionSettings
import com.example.domain.model.OpticalResamplingQuality
import com.example.raw.FloatRgbBuffer
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Memory budget estimator and validator for high-resolution optical + geometric tiled warps.
 */
object OpticalMemoryEstimator {
    const val MAX_DIMENSION_PX = 16384
    const val MAX_PIXELS = 120_000_000L

    fun selectTileSize(width: Int, height: Int, isFloatPipeline: Boolean): Int {
        val pixels = width.toLong() * height.toLong()
        return when {
            pixels <= 1_000_000L -> 512
            pixels <= 12_000_000L -> if (isFloatPipeline) 384 else 512
            else -> if (isFloatPipeline) 256 else 384
        }
    }

    fun validateDimensions(width: Int, height: Int) {
        if (width <= 0 || height <= 0) {
            throw IllegalArgumentException("Dimensões de imagem inválidas para correção óptica ($width×$height).")
        }
        if (width > MAX_DIMENSION_PX || height > MAX_DIMENSION_PX || width.toLong() * height.toLong() > MAX_PIXELS) {
            throw IllegalArgumentException(
                "Imagem excede o limite seguro de memória para transformação óptica (${width}×${height} px)."
            )
        }
    }

    /**
     * Checks that allocating destination + per-tile scratch buffers fits comfortably within
     * remaining JVM heap (or an explicit [availableHeapOverride] for low-memory tests).
     */
    fun requireWithinMemoryBudget(
        outWidth: Int,
        outHeight: Int,
        bytesPerPixel: Int,
        availableHeapOverride: Long? = null,
        extraWorkingBytes: Long = 0L
    ) {
        validateDimensions(outWidth, outHeight)
        val required = outWidth.toLong() * outHeight.toLong() * bytesPerPixel.toLong() + extraWorkingBytes.coerceAtLeast(0L)
        val rt = Runtime.getRuntime()
        val freeHeap = availableHeapOverride ?: (rt.maxMemory() - (rt.totalMemory() - rt.freeMemory()))
        val safeBudget = (freeHeap * 0.78).toLong().coerceAtLeast(8L * 1024L * 1024L)
        if (required > safeBudget) {
            throw OutOfMemoryError(
                "Memória insuficiente para reamostragem óptica (${outWidth}×${outHeight} px, necessário ${required / (1024 * 1024)} MB)."
            )
        }
    }
}

/**
 * Single-pass composed optical + geometric transformation engine for PH Studio 1.6.
 *
 * Composes ALL geometric operations into ONE inverse coordinate lookup and ONE high-precision
 * resampling pass (Bilinear / Bicubic Catmull-Rom / Lanczos-3):
 *
 * `Output Pixel (Cropped, Rotated 90°, Flipped) -> Perspective Inverse -> Optical Distortion + Lateral CA Inverse -> Source Canonical Pixel`
 *
 * Key guarantees:
 * 1. **Zero double resampling**: distortion, lateral CA (independent R/G/B sampling), guided or
 *    manual perspective, fine straighten rotation, aspect/shift/scale, 90° rotation, flips, and
 *    normalized crop are mathematically composed before reading source pixels once.
 * 2. **Tile-based processing**: processes output tiles independently with cancellation checks and
 *    progress reporting; adjacent tiles evaluate the exact same continuous coordinate function so
 *    tile boundary discontinuity is strictly 0.0.
 * 3. **Exact neutral bypass**: returns input unchanged when optical, geometry, and crop are neutral.
 * 4. **Bidirectional coordinate helpers**: provides [mapCanonicalToFinal] and [mapFinalToCanonical]
 *    for mask/restoration/guide inspection and testing.
 */
object OpticalCorrectionEngine {

    /**
     * Composed inverse/forward coordinate pipeline bridging Canonical Edit Space <-> Final Output Space.
     */
    class ComposedGeometricTransform(
        val srcWidth: Int,
        val srcHeight: Int,
        val outWidth: Int,
        val outHeight: Int,
        val isNeutral: Boolean,
        private val opticalWarp: OpticalCoordinateMapper.PreparedOpticalWarp,
        private val perspective: PerspectiveCorrectionEngine.PreparedPerspectiveTransform,
        private val cropLeftPx: Float,
        private val cropTopPx: Float,
        private val cropSpanW: Float,
        private val cropSpanH: Float,
        private val preCropW: Int,
        private val preCropH: Int,
        private val quarterTurns: Int, // 0, 1, 2, 3 (clockwise 90° steps)
        private val flipHorizontal: Boolean,
        private val flipVertical: Boolean,
        val preserveBorders: Boolean
    ) {
        val hasTca: Boolean get() = opticalWarp.hasTca

        /**
         * Maps a final output pixel `(ox, oy)` to independent Red, Green, and Blue source
         * canonical coordinates `[rx, ry, gx, gy, bx, by]`.
         * Returns `false` if the coordinate falls outside valid projective domain.
         */
        fun mapFinalToCanonicalRgb(ox: Float, oy: Float, outRgbXY: FloatArray, scratch2: FloatArray): Boolean {
            // 1) Undo final crop -> coordinates in oriented (90°-rotated & flipped) space [0..preCropW-1]
            val rx = cropLeftPx + (ox / outWidth.coerceAtLeast(1)) * cropSpanW
            val ry = cropTopPx + (oy / outHeight.coerceAtLeast(1)) * cropSpanH

            // 2) Undo flip & 90° discrete rotation -> coordinates in perspective-output space [0..srcWidth-1] x [0..srcHeight-1]
            var fx = if (flipHorizontal) (preCropW - 1) - rx else rx
            var fy = if (flipVertical) (preCropH - 1) - ry else ry
            val px: Float
            val py: Float
            when (quarterTurns) {
                1 -> { // 90° CW: (x_src, y_src) -> (srcH - 1 - y_src, x_src)  => inverse: x_src = fy, y_src = srcH - 1 - fx
                    px = fy
                    py = (srcHeight - 1) - fx
                }
                2 -> { // 180°
                    px = (srcWidth - 1) - fx
                    py = (srcHeight - 1) - fy
                }
                3 -> { // 270° CW (90° CCW): (x_src, y_src) -> (y_src, srcW - 1 - x_src) => inverse: x_src = srcW - 1 - fy, y_src = fx
                    px = (srcWidth - 1) - fy
                    py = fx
                }
                else -> {
                    px = fx
                    py = fy
                }
            }

            // 3) Undo perspective + fine straighten + aspect + shift + scale
            if (!perspective.mapOutputToSource(px, py, scratch2)) {
                return false
            }

            // 4) Undo optical distortion + lateral CA (per-channel R, G, B)
            opticalWarp.mapDestToSourceRgb(scratch2[0], scratch2[1], outRgbXY)
            return outRgbXY[2].isFinite() && outRgbXY[3].isFinite()
        }

        /**
         * Maps a final output pixel `(ox, oy)` to canonical green-reference pixel `(sx, sy)`.
         */
        fun mapFinalToCanonical(ox: Float, oy: Float, outXY: FloatArray): Boolean {
            val rgb6 = FloatArray(6)
            val tmp2 = FloatArray(2)
            if (!mapFinalToCanonicalRgb(ox, oy, rgb6, tmp2)) return false
            outXY[0] = rgb6[2]
            outXY[1] = rgb6[3]
            return true
        }

        /**
         * Forward mapping from canonical pixel `(sx, sy)` to final output pixel `(ox, oy)`.
         */
        fun mapCanonicalToFinal(sx: Float, sy: Float, outXY: FloatArray): Boolean {
            val tmp1 = FloatArray(2)
            val tmp2 = FloatArray(2)
            opticalWarp.mapSourceToDestGreen(sx, sy, tmp1)
            if (!perspective.mapSourceToOutput(tmp1[0], tmp1[1], tmp2)) return false
            val px = tmp2[0]
            val py = tmp2[1]
            // Apply 90° clockwise rotation
            var rx: Float
            var ry: Float
            when (quarterTurns) {
                1 -> {
                    rx = (srcHeight - 1) - py
                    ry = px
                }
                2 -> {
                    rx = (srcWidth - 1) - px
                    ry = (srcHeight - 1) - py
                }
                3 -> {
                    rx = py
                    ry = (srcWidth - 1) - px
                }
                else -> {
                    rx = px
                    ry = py
                }
            }
            if (flipHorizontal) rx = (preCropW - 1) - rx
            if (flipVertical) ry = (preCropH - 1) - ry
            outXY[0] = ((rx - cropLeftPx) / cropSpanW.coerceAtLeast(1e-4f)) * outWidth
            outXY[1] = ((ry - cropTopPx) / cropSpanH.coerceAtLeast(1e-4f)) * outHeight
            return outXY[0].isFinite() && outXY[1].isFinite()
        }
    }

    /**
     * Prepares the composed single-pass transform for [srcWidth]×[srcHeight].
     */
    fun prepareTransform(
        srcWidth: Int,
        srcHeight: Int,
        optical: OpticalCorrectionSettings,
        geometry: GeometrySettings,
        crop: CropSettings
    ): ComposedGeometricTransform {
        val hasOpticalWarp = optical.hasGeometricWarp()
        val opticalWarp = if (hasOpticalWarp) {
            OpticalCoordinateMapper.prepareWarp(
                width = srcWidth,
                height = srcHeight,
                distortion = optical.distortion,
                ca = optical.chromaticAberration
            )
        } else {
            OpticalCoordinateMapper.prepareWarp(
                width = srcWidth,
                height = srcHeight,
                distortion = com.example.domain.model.OpticalDistortionSettings(),
                ca = com.example.domain.model.ChromaticAberrationSettings()
            )
        }

        // Combine crop.straightenDegrees and geometry.rotationDegrees into ONE rotation
        val combinedRotation = (crop.straightenDegrees + geometry.rotationDegrees).coerceIn(-45f, 45f)
        val perspective = PerspectiveCorrectionEngine.prepareTransform(
            width = srcWidth,
            height = srcHeight,
            straightenDegrees = combinedRotation,
            verticalPerspective = geometry.verticalPerspective,
            horizontalPerspective = geometry.horizontalPerspective,
            aspectRatioCorrection = geometry.aspectRatioCorrection,
            horizontalShift = geometry.horizontalShift,
            verticalShift = geometry.verticalShift,
            scale = geometry.scale,
            autoCrop = geometry.autoCrop && geometry.constrainBounds,
            guidedForwardHomography = geometry.guidedHomography.takeIf { it.size == 9 }
        )

        val normRot = ((crop.rotationDegrees % 360) + 360) % 360
        val quarterTurns = (normRot / 90) % 4
        val preCropW = if (quarterTurns == 1 || quarterTurns == 3) srcHeight else srcWidth
        val preCropH = if (quarterTurns == 1 || quarterTurns == 3) srcWidth else srcHeight

        val cLeft = crop.left.coerceIn(0f, 0.95f)
        val cTop = crop.top.coerceIn(0f, 0.95f)
        val cRight = crop.right.coerceIn(cLeft + 0.05f, 1f)
        val cBottom = crop.bottom.coerceIn(cTop + 0.05f, 1f)

        val cropLeftPx = cLeft * preCropW
        val cropTopPx = cTop * preCropH
        val cropSpanW = (cRight - cLeft) * preCropW
        val cropSpanH = (cBottom - cTop) * preCropH

        val outW = cropSpanW.roundToInt().coerceIn(1, preCropW)
        val outH = cropSpanH.roundToInt().coerceIn(1, preCropH)

        val isNeutral = !hasOpticalWarp && perspective.isIdentity &&
            quarterTurns == 0 && !crop.flipHorizontal && !crop.flipVertical &&
            cLeft <= 0.001f && cTop <= 0.001f && cRight >= 0.999f && cBottom >= 0.999f

        return ComposedGeometricTransform(
            srcWidth = srcWidth,
            srcHeight = srcHeight,
            outWidth = outW,
            outHeight = outH,
            isNeutral = isNeutral,
            opticalWarp = opticalWarp,
            perspective = perspective,
            cropLeftPx = cropLeftPx,
            cropTopPx = cropTopPx,
            cropSpanW = cropSpanW,
            cropSpanH = cropSpanH,
            preCropW = preCropW,
            preCropH = preCropH,
            quarterTurns = quarterTurns,
            flipHorizontal = crop.flipHorizontal,
            flipVertical = crop.flipVertical,
            preserveBorders = optical.distortion.preserveBorders && geometry.constrainBounds
        )
    }

    /**
     * Applies single-pass composed optical + geometry + crop resampling to an ARGB_8888 [Bitmap]
     * in memory-bounded tiles with cooperative coroutine cancellation and progress reporting.
     */
    suspend fun applyComposedToBitmap(
        source: Bitmap,
        optical: OpticalCorrectionSettings,
        geometry: GeometrySettings,
        crop: CropSettings,
        quality: OpticalResamplingQuality = OpticalResamplingQuality.BICUBIC_REFINED,
        availableHeapOverride: Long? = null,
        onProgress: ((Float) -> Unit)? = null
    ): Bitmap {
        val ctx = coroutineContext
        return applyComposedToBitmapSync(
            source = source,
            optical = optical,
            geometry = geometry,
            crop = crop,
            quality = quality,
            availableHeapOverride = availableHeapOverride,
            checkCancellation = { ctx.ensureActive() },
            onProgress = onProgress
        )
    }

    fun applyComposedToBitmapSync(
        source: Bitmap,
        optical: OpticalCorrectionSettings,
        geometry: GeometrySettings,
        crop: CropSettings,
        quality: OpticalResamplingQuality = OpticalResamplingQuality.BICUBIC_REFINED,
        availableHeapOverride: Long? = null,
        checkCancellation: () -> Unit = {},
        onProgress: ((Float) -> Unit)? = null
    ): Bitmap {
        val transform = prepareTransform(source.width, source.height, optical, geometry, crop)
        if (transform.isNeutral) {
            onProgress?.invoke(1f)
            return source
        }

        val outW = transform.outWidth
        val outH = transform.outHeight
        val tileSize = OpticalMemoryEstimator.selectTileSize(outW, outH, isFloatPipeline = false)
        // Destination bitmap + bounded tile & local source patch scratch (NO full-frame srcPixels copy)
        val tileScratchBytes = tileSize.toLong() * tileSize.toLong() * 4L * 3L
        OpticalMemoryEstimator.requireWithinMemoryBudget(
            outWidth = outW,
            outHeight = outH,
            bytesPerPixel = 4,
            availableHeapOverride = availableHeapOverride,
            extraWorkingBytes = tileScratchBytes
        )

        val srcW = source.width
        val srcH = source.height
        val kernelPad = when (quality) {
            OpticalResamplingQuality.BILINEAR_FAST -> 2
            OpticalResamplingQuality.BICUBIC_REFINED -> 3
            OpticalResamplingQuality.LANCZOS_EXPORT -> 4
        }

        val outBitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val totalTiles = ((outW + tileSize - 1) / tileSize) * ((outH + tileSize - 1) / tileSize)
        var doneTiles = 0

        val tileBuf = IntArray(tileSize * tileSize)
        var patchBuf = IntArray(0)
        val rgbCoords = FloatArray(6)
        val tmp2 = FloatArray(2)
        val rgba = FloatArray(4)
        val rgbaR = FloatArray(4)
        val rgbaB = FloatArray(4)
        val clampEdge = false

        var ty = 0
        while (ty < outH) {
            val th = min(tileSize, outH - ty)
            var tx = 0
            while (tx < outW) {
                checkCancellation()
                val tw = min(tileSize, outW - tx)

                // Compute conservative source bounding box for this tile by sampling tile perimeter + interior grid
                var minSx = Float.POSITIVE_INFINITY
                var minSy = Float.POSITIVE_INFINITY
                var maxSx = Float.NEGATIVE_INFINITY
                var maxSy = Float.NEGATIVE_INFINITY
                val sampleSteps = 8
                for (syi in 0..sampleSteps) {
                    val oy = ty + (th - 1).coerceAtLeast(0) * (syi.toFloat() / sampleSteps)
                    for (sxi in 0..sampleSteps) {
                        val ox = tx + (tw - 1).coerceAtLeast(0) * (sxi.toFloat() / sampleSteps)
                        if (transform.mapFinalToCanonicalRgb(ox, oy, rgbCoords, tmp2)) {
                            val chCount = if (transform.hasTca) 3 else 1
                            for (c in 0 until chCount) {
                                val cx = if (transform.hasTca) rgbCoords[c * 2] else rgbCoords[2]
                                val cy = if (transform.hasTca) rgbCoords[c * 2 + 1] else rgbCoords[3]
                                if (cx < minSx) minSx = cx
                                if (cx > maxSx) maxSx = cx
                                if (cy < minSy) minSy = cy
                                if (cy > maxSy) maxSy = cy
                            }
                        }
                    }
                }

                // Expand by kernel radius + safety margin to account for nonlinear optical curvature
                val safetyMargin = kernelPad + 8
                val patchLeft = if (minSx.isFinite()) (kotlin.math.floor(minSx).toInt() - safetyMargin).coerceIn(0, srcW - 1) else 0
                val patchTop = if (minSy.isFinite()) (kotlin.math.floor(minSy).toInt() - safetyMargin).coerceIn(0, srcH - 1) else 0
                val patchRight = if (maxSx.isFinite()) (kotlin.math.ceil(maxSx).toInt() + safetyMargin).coerceIn(patchLeft + 1, srcW) else srcW
                val patchBottom = if (maxSy.isFinite()) (kotlin.math.ceil(maxSy).toInt() + safetyMargin).coerceIn(patchTop + 1, srcH) else srcH
                val patchW = (patchRight - patchLeft).coerceAtLeast(1)
                val patchH = (patchBottom - patchTop).coerceAtLeast(1)
                val neededPatchPixels = patchW * patchH
                if (patchBuf.size < neededPatchPixels) {
                    patchBuf = IntArray(neededPatchPixels)
                }
                source.getPixels(patchBuf, 0, patchW, patchLeft, patchTop, patchW, patchH)

                for (ly in 0 until th) {
                    val oy = (ty + ly).toFloat()
                    val rowOff = ly * tw
                    for (lx in 0 until tw) {
                        val ox = (tx + lx).toFloat()
                        val valid = transform.mapFinalToCanonicalRgb(ox, oy, rgbCoords, tmp2)
                        if (!valid) {
                            tileBuf[rowOff + lx] = Color.BLACK
                            continue
                        }
                        if (!transform.hasTca) {
                            val gx = rgbCoords[2]
                            val gy = rgbCoords[3]
                            if (gx < -0.5f || gy < -0.5f || gx > srcW - 0.5f || gy > srcH - 0.5f) {
                                tileBuf[rowOff + lx] = Color.BLACK
                            } else {
                                val lxSrc = (gx - patchLeft).coerceIn(0f, (patchW - 1).toFloat())
                                val lySrc = (gy - patchTop).coerceIn(0f, (patchH - 1).toFloat())
                                val inside = ImageResampler.sampleArgb(
                                    patchBuf, patchW, patchH, lxSrc, lySrc, quality, rgba, clampEdge
                                )
                                tileBuf[rowOff + lx] = if (inside) {
                                    packArgb(rgba[0], rgba[1], rgba[2], rgba[3])
                                } else {
                                    Color.BLACK
                                }
                            }
                        } else {
                            val gx = rgbCoords[2]
                            val gy = rgbCoords[3]
                            if (gx < -0.5f || gy < -0.5f || gx > srcW - 0.5f || gy > srcH - 0.5f) {
                                tileBuf[rowOff + lx] = Color.BLACK
                            } else {
                                val inG = ImageResampler.sampleArgb(
                                    patchBuf, patchW, patchH,
                                    (gx - patchLeft).coerceIn(0f, (patchW - 1).toFloat()),
                                    (gy - patchTop).coerceIn(0f, (patchH - 1).toFloat()),
                                    quality, rgba, clampToEdge = true
                                )
                                if (!inG) {
                                    tileBuf[rowOff + lx] = Color.BLACK
                                } else {
                                    val inR = ImageResampler.sampleArgb(
                                        patchBuf, patchW, patchH,
                                        (rgbCoords[0] - patchLeft).coerceIn(0f, (patchW - 1).toFloat()),
                                        (rgbCoords[1] - patchTop).coerceIn(0f, (patchH - 1).toFloat()),
                                        quality, rgbaR, clampToEdge = true
                                    )
                                    val inB = ImageResampler.sampleArgb(
                                        patchBuf, patchW, patchH,
                                        (rgbCoords[4] - patchLeft).coerceIn(0f, (patchW - 1).toFloat()),
                                        (rgbCoords[5] - patchTop).coerceIn(0f, (patchH - 1).toFloat()),
                                        quality, rgbaB, clampToEdge = true
                                    )
                                    val r = if (inR) rgbaR[0] else rgba[0]
                                    val g = rgba[1]
                                    val b = if (inB) rgbaB[2] else rgba[2]
                                    tileBuf[rowOff + lx] = packArgb(r, g, b, rgba[3])
                                }
                            }
                        }
                    }
                }
                outBitmap.setPixels(tileBuf, 0, tw, tx, ty, tw, th)
                doneTiles++
                onProgress?.invoke(doneTiles.toFloat() / totalTiles.coerceAtLeast(1))
                tx += tileSize
            }
            ty += tileSize
        }
        return outBitmap
    }

    /**
     * Applies single-pass composed optical + geometry + crop resampling directly in **32-bit
     * float precision** ([FloatRgbBuffer]) for RAW/DNG and 16-bit PNG/TIFF export without ever
     * quantizing through 8-bit buffers.
     */
    suspend fun applyComposedToFloatBuffer(
        source: FloatRgbBuffer,
        optical: OpticalCorrectionSettings,
        geometry: GeometrySettings,
        crop: CropSettings,
        quality: OpticalResamplingQuality = OpticalResamplingQuality.LANCZOS_EXPORT,
        availableHeapOverride: Long? = null,
        allowExtendedRange: Boolean = false,
        onProgress: ((Float) -> Unit)? = null
    ): FloatRgbBuffer {
        val ctx = coroutineContext
        return applyComposedToFloatBufferSync(
            source = source,
            optical = optical,
            geometry = geometry,
            crop = crop,
            quality = quality,
            availableHeapOverride = availableHeapOverride,
            allowExtendedRange = allowExtendedRange,
            checkCancellation = { ctx.ensureActive() },
            onProgress = onProgress
        )
    }

    fun applyComposedToFloatBufferSync(
        source: FloatRgbBuffer,
        optical: OpticalCorrectionSettings,
        geometry: GeometrySettings,
        crop: CropSettings,
        quality: OpticalResamplingQuality = OpticalResamplingQuality.LANCZOS_EXPORT,
        availableHeapOverride: Long? = null,
        tileSizeOverride: Int? = null,
        allowExtendedRange: Boolean = false,
        checkCancellation: () -> Unit = {},
        onProgress: ((Float) -> Unit)? = null
    ): FloatRgbBuffer {
        val transform = prepareTransform(source.width, source.height, optical, geometry, crop)
        if (transform.isNeutral) {
            onProgress?.invoke(1f)
            return source
        }

        val outW = transform.outWidth
        val outH = transform.outHeight
        OpticalMemoryEstimator.requireWithinMemoryBudget(
            outWidth = outW,
            outHeight = outH,
            bytesPerPixel = 12,
            availableHeapOverride = availableHeapOverride
        )

        val outR = FloatArray(outW * outH)
        val outG = FloatArray(outW * outH)
        val outB = FloatArray(outW * outH)
        val tileSize = tileSizeOverride?.coerceAtLeast(16)
            ?: OpticalMemoryEstimator.selectTileSize(outW, outH, isFloatPipeline = true)
        val totalTiles = ((outW + tileSize - 1) / tileSize) * ((outH + tileSize - 1) / tileSize)
        var doneTiles = 0

        val rgbCoords = FloatArray(6)
        val tmp2 = FloatArray(2)
        val sampleRgb = FloatArray(3)
        val srcW = source.width
        val srcH = source.height
        val upperClamp = if (allowExtendedRange) Float.MAX_VALUE else 1f

        var ty = 0
        while (ty < outH) {
            val th = min(tileSize, outH - ty)
            var tx = 0
            while (tx < outW) {
                checkCancellation()
                val tw = min(tileSize, outW - tx)

                for (ly in 0 until th) {
                    val oy = ty + ly
                    val rowOff = oy * outW + tx
                    for (lx in 0 until tw) {
                        val ox = tx + lx
                        val idx = rowOff + lx
                        val valid = transform.mapFinalToCanonicalRgb(ox.toFloat(), oy.toFloat(), rgbCoords, tmp2)
                        if (!valid) {
                            outR[idx] = 0f; outG[idx] = 0f; outB[idx] = 0f
                            continue
                        }
                        if (!transform.hasTca) {
                            val inside = ImageResampler.sampleRgbFloat(
                                source, rgbCoords[2], rgbCoords[3], quality, sampleRgb, clampToEdge = false
                            )
                            if (inside) {
                                outR[idx] = sampleRgb[0].coerceIn(0f, upperClamp)
                                outG[idx] = sampleRgb[1].coerceIn(0f, upperClamp)
                                outB[idx] = sampleRgb[2].coerceIn(0f, upperClamp)
                            }
                        } else {
                            val gx = rgbCoords[2]
                            val gy = rgbCoords[3]
                            if (gx < -0.5f || gy < -0.5f || gx > srcW - 0.5f || gy > srcH - 0.5f) {
                                outR[idx] = 0f; outG[idx] = 0f; outB[idx] = 0f
                            } else {
                                outR[idx] = ImageResampler.sampleChannel(
                                    source.r, srcW, srcH, rgbCoords[0], rgbCoords[1], quality, clampToEdge = true
                                ).coerceIn(0f, upperClamp)
                                outG[idx] = ImageResampler.sampleChannel(
                                    source.g, srcW, srcH, gx, gy, quality, clampToEdge = true
                                ).coerceIn(0f, upperClamp)
                                outB[idx] = ImageResampler.sampleChannel(
                                    source.b, srcW, srcH, rgbCoords[4], rgbCoords[5], quality, clampToEdge = true
                                ).coerceIn(0f, upperClamp)
                            }
                        }
                    }
                }
                doneTiles++
                onProgress?.invoke(doneTiles.toFloat() / totalTiles.coerceAtLeast(1))
                tx += tileSize
            }
            ty += tileSize
        }

        return FloatRgbBuffer(
            width = outW,
            height = outH,
            r = outR,
            g = outG,
            b = outB,
            sourceBitDepth = source.sourceBitDepth,
            isSceneLinear = source.isSceneLinear,
            workingColorSpace = source.workingColorSpace
        )
    }

    private fun packArgb(r: Float, g: Float, b: Float, a: Float): Int {
        val ai = (a.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
        val ri = (r.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
        val gi = (g.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
        val bi = (b.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
        return (ai shl 24) or (ri shl 16) or (gi shl 8) or bi
    }
}
