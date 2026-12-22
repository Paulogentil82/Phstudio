package com.example.hdr

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import android.os.Build
import android.util.Half
import com.example.domain.model.GamutMappingIntent
import com.example.domain.model.HdrColorSpace
import com.example.domain.model.HdrTransferFunction
import com.example.raw.FloatRgbBuffer
import com.example.raw.RawWorkingColorSpace
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Memory budget estimator and adaptive sizing guard for PH Studio 1.7 HDR float buffers,
 * gain maps, exposure merges, and half-float rendering.
 */
object HdrMemoryEstimator {
    const val MAX_HDR_DIMENSION_PX = 16384
    const val MAX_HDR_PIXELS = 80_000_000L

    /** Bytes per pixel for a 3-plane 32-bit float RGB buffer (3 * 4 = 12 bytes). */
    const val BYTES_PER_PIXEL_FLOAT_RGB = 12L

    /** Bytes per pixel for an Android RGBA_F16 half-float bitmap (4 * 2 = 8 bytes). */
    const val BYTES_PER_PIXEL_RGBA_F16 = 8L

    fun estimateFloatBufferBytes(width: Int, height: Int, planeCount: Int = 3): Long =
        width.toLong() * height.toLong() * planeCount.toLong() * 4L

    fun selectTileSize(width: Int, height: Int): Int {
        val px = width.toLong() * height.toLong()
        return when {
            px <= 1_000_000L -> 512
            px <= 8_000_000L -> 384
            else -> 256
        }
    }

    /**
     * Computes a safe interactive preview long-edge based on available heap so HDR float previews
     * remain fluid without triggering OOMs on large images.
     */
    fun computeAdaptivePreviewEdge(
        sourceWidth: Int,
        sourceHeight: Int,
        requestedMaxEdge: Int = 1600,
        availableHeapOverride: Long? = null
    ): Int {
        val srcMax = max(sourceWidth, sourceHeight).coerceAtLeast(1)
        val rt = Runtime.getRuntime()
        val freeHeap = availableHeapOverride ?: (rt.maxMemory() - (rt.totalMemory() - rt.freeMemory()))
        // The editor may hold several float RGB planes, creative scratch buffers and a display bitmap.
        val workingBudget = (freeHeap.coerceAtLeast(0L) * 0.55).toLong()
        val budgetEdge = kotlin.math.sqrt(workingBudget / 160.0).toInt().coerceAtLeast(256)
        return minOf(srcMax, requestedMaxEdge.coerceAtLeast(1), budgetEdge)
    }

    /**
     * Validates dimensions and checks that [requiredBytes] fits safely inside available JVM heap.
     */
    fun requireWithinBudget(
        width: Int,
        height: Int,
        requiredBytes: Long,
        operationLabelPt: String = "processamento HDR",
        availableHeapOverride: Long? = null
    ) {
        if (width <= 0 || height <= 0) {
            throw IllegalArgumentException("Dimensões inválidas para $operationLabelPt (${width}×${height}).")
        }
        if (width > MAX_HDR_DIMENSION_PX || height > MAX_HDR_DIMENSION_PX || width.toLong() * height.toLong() > MAX_HDR_PIXELS) {
            throw IllegalArgumentException(
                "Imagem excede o limite seguro de resolução para $operationLabelPt (${width}×${height} px)."
            )
        }
        val rt = Runtime.getRuntime()
        val freeHeap = availableHeapOverride ?: (rt.maxMemory() - (rt.totalMemory() - rt.freeMemory()))
        val safeBudget = (freeHeap * 0.72).toLong().coerceAtLeast(8L * 1024L * 1024L)
        if (requiredBytes > safeBudget) {
            throw OutOfMemoryError(
                "Memória insuficiente para $operationLabelPt (${width}×${height} px; necessário ${requiredBytes / (1024 * 1024)} MB, disponível ${safeBudget / (1024 * 1024)} MB)."
            )
        }
    }
}

/**
 * Unbounded 32-bit float planar RGB image buffer for PH Studio 1.7 HDR processing.
 *
 * Unlike display-clamped SDR buffers, channel values are explicitly permitted to exceed `1.0f`
 * (representing highlight headroom above SDR diffuse white `1.0f`), and wide-gamut linear values
 * may temporarily hold negative excursions in smaller primary spaces prior to gamut mapping.
 */
class HdrImageBuffer(
    val width: Int,
    val height: Int,
    val r: FloatArray,
    val g: FloatArray,
    val b: FloatArray,
    val colorSpace: HdrColorSpace = HdrColorSpace.LINEAR_EXTENDED_SRGB,
    val transferFunction: HdrTransferFunction = HdrTransferFunction.LINEAR,
    val isSceneReferred: Boolean = true,
    val sdrWhiteReference: Float = 1.0f,
    val sourceBitDepth: Int = 16
) {
    val pixelCount: Int get() = width * height

    init {
        val expected = width * height
        require(width > 0 && height > 0) { "HdrImageBuffer dimensions must be positive" }
        require(r.size == expected && g.size == expected && b.size == expected) {
            "HdrImageBuffer channel array size mismatch ($expected expected)"
        }
    }

    fun copy(
        newColorSpace: HdrColorSpace = colorSpace,
        newTransferFunction: HdrTransferFunction = transferFunction,
        newIsSceneReferred: Boolean = isSceneReferred
    ): HdrImageBuffer = HdrImageBuffer(
        width = width,
        height = height,
        r = r.copyOf(),
        g = g.copyOf(),
        b = b.copyOf(),
        colorSpace = newColorSpace,
        transferFunction = newTransferFunction,
        isSceneReferred = newIsSceneReferred,
        sdrWhiteReference = sdrWhiteReference,
        sourceBitDepth = sourceBitDepth
    )

    /** Returns maximum single-channel value present in the buffer. */
    fun maxChannelValue(): Float {
        var m = 0f
        for (i in 0 until pixelCount) {
            if (r[i] > m) m = r[i]
            if (g[i] > m) m = g[i]
            if (b[i] > m) m = b[i]
        }
        return m
    }

    /** Returns maximum relative luminance `Y` in the buffer's color space. */
    fun maxLuminance(checkCancellation: () -> Unit = {}): Float {
        val w = ColorManagementEngine.luminanceWeights(colorSpace)
        var m = 0f
        for (i in 0 until pixelCount) {
            if ((i and 65535) == 0) checkCancellation()
            val y = w[0] * r[i] + w[1] * g[i] + w[2] * b[i]
            if (y > m) m = y
        }
        return m
    }

    /** True if the buffer genuinely carries scene/display linear luminance above SDR diffuse white (`> 1.01`). */
    fun hasExtendedHdrValues(): Boolean = maxChannelValue() > sdrWhiteReference * 1.01f

    /** Peak highlight headroom in stops above [sdrWhiteReference] (`log2(maxY / sdrWhite)`). */
    fun peakStopsAboveSdrWhite(): Float {
        val peak = max(maxLuminance(), maxChannelValue())
        if (peak <= sdrWhiteReference) return 0f
        return (ln((peak / sdrWhiteReference).toDouble()) / ln(2.0)).toFloat().coerceAtLeast(0f)
    }

    /**
     * Converts this linear buffer in-place or into a new buffer in [targetSpace] (linear),
     * preserving extended values without clamping.
     */
    fun convertLinearSpaceTo(targetSpace: HdrColorSpace, checkCancellation: () -> Unit = {}): HdrImageBuffer {
        if (ColorManagementEngine.hasSamePrimaries(colorSpace, targetSpace) && transferFunction == HdrTransferFunction.LINEAR) {
            return HdrImageBuffer(
                width = width,
                height = height,
                r = r.copyOf(),
                g = g.copyOf(),
                b = b.copyOf(),
                colorSpace = targetSpace,
                transferFunction = HdrTransferFunction.LINEAR,
                isSceneReferred = isSceneReferred,
                sdrWhiteReference = sdrWhiteReference,
                sourceBitDepth = sourceBitDepth
            )
        }
        val out = allocate(width, height, targetSpace, HdrTransferFunction.LINEAR, isSceneReferred, sdrWhiteReference, sourceBitDepth)
        val mat = ColorManagementEngine.getConversionMatrixFloat(colorSpace, targetSpace)
        val isLinear = transferFunction == HdrTransferFunction.LINEAR
        for (i in 0 until pixelCount) {
            if ((i and 65535) == 0) checkCancellation()
            val lr = if (isLinear) r[i] else ColorManagementEngine.toLinear(r[i].toDouble(), transferFunction).toFloat()
            val lg = if (isLinear) g[i] else ColorManagementEngine.toLinear(g[i].toDouble(), transferFunction).toFloat()
            val lb = if (isLinear) b[i] else ColorManagementEngine.toLinear(b[i].toDouble(), transferFunction).toFloat()
            out.r[i] = mat[0] * lr + mat[1] * lg + mat[2] * lb
            out.g[i] = mat[3] * lr + mat[4] * lg + mat[5] * lb
            out.b[i] = mat[6] * lr + mat[7] * lg + mat[8] * lb
        }
        return out
    }

    /** Bridges to PH Studio's existing [FloatRgbBuffer] (used by optical warp / 16-bit encoders). */
    fun toFloatRgbBuffer(): FloatRgbBuffer {
        val rawSpace = when (colorSpace) {
            HdrColorSpace.PROPHOTO_RGB -> RawWorkingColorSpace.PROPHOTO_RGB
            HdrColorSpace.DISPLAY_P3 -> RawWorkingColorSpace.DISPLAY_P3
            HdrColorSpace.ADOBE_RGB -> RawWorkingColorSpace.ADOBE_RGB
            else -> RawWorkingColorSpace.LINEAR_SRGB
        }
        return FloatRgbBuffer(
            width = width,
            height = height,
            r = r,
            g = g,
            b = b,
            sourceBitDepth = sourceBitDepth,
            isSceneLinear = transferFunction == HdrTransferFunction.LINEAR,
            workingColorSpace = rawSpace
        )
    }

    /**
     * Converts to an 8-bit display-referred ARGB_8888 Bitmap in [targetDisplaySpace] (default sRGB),
     * applying gamut mapping and transfer encoding cleanly.
     */
    fun toSdrBitmap(
        targetDisplaySpace: HdrColorSpace = HdrColorSpace.SRGB,
        gamutIntent: GamutMappingIntent = GamutMappingIntent.HUE_PRESERVING_GAMUT,
        checkCancellation: () -> Unit = {}
    ): Bitmap {
        val pixels = IntArray(width)
        val mat = ColorManagementEngine.getConversionMatrixFloat(colorSpace, targetDisplaySpace)
        val isLinear = transferFunction == HdrTransferFunction.LINEAR
        val mapped = FloatArray(3)
        val dstTf = targetDisplaySpace.defaultTransfer
        checkCancellation()
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until height) {
                checkCancellation()
                for (x in 0 until width) {
                    val i = y * width + x
                    val lr = if (isLinear) r[i] else ColorManagementEngine.toLinear(r[i].toDouble(), transferFunction).toFloat()
                    val lg = if (isLinear) g[i] else ColorManagementEngine.toLinear(g[i].toDouble(), transferFunction).toFloat()
                    val lb = if (isLinear) b[i] else ColorManagementEngine.toLinear(b[i].toDouble(), transferFunction).toFloat()
                    val tr = mat[0] * lr + mat[1] * lg + mat[2] * lb
                    val tg = mat[3] * lr + mat[4] * lg + mat[5] * lb
                    val tb = mat[6] * lr + mat[7] * lg + mat[8] * lb
                    GamutMappingEngine.mapLinearPixel(tr, tg, tb, targetDisplaySpace, gamutIntent, mapped, upperLimit = 1.0f)
                    val er = ColorManagementEngine.fromLinear(mapped[0].toDouble(), dstTf)
                    val eg = ColorManagementEngine.fromLinear(mapped[1].toDouble(), dstTf)
                    val eb = ColorManagementEngine.fromLinear(mapped[2].toDouble(), dstTf)
                    val ri = (er * 255.0 + 0.5).toInt().coerceIn(0, 255)
                    val gi = (eg * 255.0 + 0.5).toInt().coerceIn(0, 255)
                    val bi = (eb * 255.0 + 0.5).toInt().coerceIn(0, 255)
                    pixels[x] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
                }
                bmp.setPixels(pixels, 0, width, 0, y, width, 1)
            }
            return bmp
        } catch (failure: Throwable) {
            bmp.recycle()
            throw failure
        }
    }

    /**
     * Converts this extended-range HDR buffer into an Android half-float (`RGBA_F16`) Bitmap tagged
     * with `ColorSpace.Named.LINEAR_EXTENDED_SRGB` on API 26+, preserving values `> 1.0` for HDR displays.
     * Falls back to ARGB_8888 SDR on API < 26.
     */
    fun toRgbaF16HdrBitmap(checkCancellation: () -> Unit = {}): Bitmap {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return toSdrBitmap(checkCancellation = checkCancellation)
        }
        val mat = ColorManagementEngine.getConversionMatrixFloat(colorSpace, HdrColorSpace.LINEAR_EXTENDED_SRGB)
        val isLinear = transferFunction == HdrTransferFunction.LINEAR
        val cs = ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.RGBA_F16, false, cs)
        val byteBuf = ByteBuffer.allocateDirect(pixelCount * 8).order(ByteOrder.LITTLE_ENDIAN)
        val alphaHalf = Half.toHalf(1.0f)
        for (i in 0 until pixelCount) {
            if ((i and 65535) == 0) checkCancellation()
            val lr = if (isLinear) r[i] else ColorManagementEngine.toLinear(r[i].toDouble(), transferFunction).toFloat()
            val lg = if (isLinear) g[i] else ColorManagementEngine.toLinear(g[i].toDouble(), transferFunction).toFloat()
            val lb = if (isLinear) b[i] else ColorManagementEngine.toLinear(b[i].toDouble(), transferFunction).toFloat()
            val er = (mat[0] * lr + mat[1] * lg + mat[2] * lb).coerceIn(-65000f, 65000f)
            val eg = (mat[3] * lr + mat[4] * lg + mat[5] * lb).coerceIn(-65000f, 65000f)
            val eb = (mat[6] * lr + mat[7] * lg + mat[8] * lb).coerceIn(-65000f, 65000f)
            byteBuf.putShort(Half.toHalf(er))
            byteBuf.putShort(Half.toHalf(eg))
            byteBuf.putShort(Half.toHalf(eb))
            byteBuf.putShort(alphaHalf)
        }
        byteBuf.rewind()
        bmp.copyPixelsFromBuffer(byteBuf)
        return bmp
    }

    companion object {
        fun allocate(
            width: Int,
            height: Int,
            colorSpace: HdrColorSpace = HdrColorSpace.LINEAR_EXTENDED_SRGB,
            transferFunction: HdrTransferFunction = HdrTransferFunction.LINEAR,
            isSceneReferred: Boolean = true,
            sdrWhiteReference: Float = 1.0f,
            sourceBitDepth: Int = 16,
            availableHeapOverride: Long? = null
        ): HdrImageBuffer {
            HdrMemoryEstimator.requireWithinBudget(
                width = width,
                height = height,
                requiredBytes = HdrMemoryEstimator.estimateFloatBufferBytes(width, height),
                operationLabelPt = "alocação de buffer HDR float",
                availableHeapOverride = availableHeapOverride
            )
            val n = width * height
            return HdrImageBuffer(
                width = width,
                height = height,
                r = FloatArray(n),
                g = FloatArray(n),
                b = FloatArray(n),
                colorSpace = colorSpace,
                transferFunction = transferFunction,
                isSceneReferred = isSceneReferred,
                sdrWhiteReference = sdrWhiteReference,
                sourceBitDepth = sourceBitDepth
            )
        }

        /**
         * Decodes an SDR Android [Bitmap] into a linear [HdrImageBuffer] in [sourceSpace].
         */
        fun fromSdrBitmapLinear(
            bitmap: Bitmap,
            sourceSpace: HdrColorSpace = HdrColorSpace.SRGB,
            checkCancellation: () -> Unit = {}
        ): HdrImageBuffer {
            val w = bitmap.width
            val h = bitmap.height
            val out = allocate(
                width = w,
                height = h,
                colorSpace = if (sourceSpace == HdrColorSpace.SRGB) HdrColorSpace.LINEAR_EXTENDED_SRGB else sourceSpace,
                transferFunction = HdrTransferFunction.LINEAR,
                isSceneReferred = false,
                sourceBitDepth = 8
            )
            val row = IntArray(w)
            val tf = sourceSpace.defaultTransfer
            for (y in 0 until h) {
                if ((y and 63) == 0) checkCancellation()
                bitmap.getPixels(row, 0, w, 0, y, w, 1)
                val base = y * w
                for (x in 0 until w) {
                    val c = row[x]
                    val idx = base + x
                    out.r[idx] = ColorManagementEngine.toLinear(Color.red(c) / 255.0, tf).toFloat()
                    out.g[idx] = ColorManagementEngine.toLinear(Color.green(c) / 255.0, tf).toFloat()
                    out.b[idx] = ColorManagementEngine.toLinear(Color.blue(c) / 255.0, tf).toFloat()
                }
            }
            return out
        }

        /**
         * Wraps a [FloatRgbBuffer] (e.g., scene-linear RAW output) as an [HdrImageBuffer].
         */
        fun fromFloatRgbBuffer(
            src: FloatRgbBuffer,
            transferFunction: HdrTransferFunction = if (src.isSceneLinear) HdrTransferFunction.LINEAR else HdrTransferFunction.SRGB
        ): HdrImageBuffer {
            val cs = when (src.workingColorSpace) {
                RawWorkingColorSpace.PROPHOTO_RGB -> HdrColorSpace.PROPHOTO_RGB
                RawWorkingColorSpace.DISPLAY_P3 -> HdrColorSpace.DISPLAY_P3
                RawWorkingColorSpace.ADOBE_RGB -> HdrColorSpace.ADOBE_RGB
                RawWorkingColorSpace.LINEAR_SRGB ->
                    if (src.isSceneLinear) HdrColorSpace.LINEAR_EXTENDED_SRGB else HdrColorSpace.SRGB
            }
            return HdrImageBuffer(
                width = src.width,
                height = src.height,
                r = src.r,
                g = src.g,
                b = src.b,
                colorSpace = cs,
                transferFunction = transferFunction,
                isSceneReferred = src.isSceneLinear,
                sourceBitDepth = src.sourceBitDepth
            )
        }
    }
}
