package com.example.hdr

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Gainmap
import android.os.Build
import com.example.domain.model.CropSettings
import com.example.domain.model.GainMapMetadata
import com.example.domain.model.GeometrySettings
import com.example.domain.model.HdrColorSpace
import com.example.domain.model.HdrTransferFunction
import com.example.domain.model.OpticalCorrectionSettings
import com.example.domain.model.OpticalResamplingQuality
import com.example.optics.OpticalCorrectionEngine
import com.example.raw.FloatRgbBuffer
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Validated Ultra HDR / ISO 21496-1 Gain Map in normalized `[0..1]` float precision.
 * Supports both single-channel (grayscale luminance) and 3-channel (RGB) gain maps
 * with arbitrary spatial dimensions relative to the primary SDR image.
 */
class DecodedGainMap(
    val width: Int,
    val height: Int,
    val isMultiChannel: Boolean,
    val r: FloatArray,
    val g: FloatArray,
    val b: FloatArray,
    val metadata: GainMapMetadata
) {
    val pixelCount: Int get() = width * height

    init {
        require(width > 0 && height > 0) { "GainMap dimensions must be positive" }
        require(r.size == width * height && g.size == width * height && b.size == width * height) {
            "GainMap channel buffer size mismatch"
        }
        require(metadata.isValid()) { "Invalid GainMapMetadata" }
    }

    /** Encodes the gain map as an 8-bit Bitmap suitable for JPEG compression or Android Gainmap API. */
    fun toGainMapBitmap(): Bitmap {
        val pixels = IntArray(pixelCount)
        for (i in 0 until pixelCount) {
            val rv = (r[i].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val gv = if (isMultiChannel) (g[i].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255) else rv
            val bv = if (isMultiChannel) (b[i].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255) else rv
            pixels[i] = (0xFF shl 24) or (rv shl 16) or (gv shl 8) or bv
        }
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, width, 0, 0, width, height)
        return bmp
    }

    companion object {
        fun fromBitmap(bitmap: Bitmap, metadata: GainMapMetadata): DecodedGainMap {
            require(metadata.isValid()) { "Metadados de gain map inválidos ou corrompidos." }
            val w = bitmap.width
            val h = bitmap.height
            require(w > 0 && h > 0) { "Dimensões do gain map inválidas." }
            val n = w * h
            val r = FloatArray(n)
            val g = FloatArray(n)
            val b = FloatArray(n)
            val row = IntArray(w)
            var multiChannelDetected = metadata.isMultiChannel
            for (y in 0 until h) {
                bitmap.getPixels(row, 0, w, 0, y, w, 1)
                val base = y * w
                for (x in 0 until w) {
                    val c = row[x]
                    val cr = Color.red(c)
                    val cg = Color.green(c)
                    val cb = Color.blue(c)
                    if (!multiChannelDetected && (abs(cr - cg) > 2 || abs(cr - cb) > 2)) {
                        multiChannelDetected = true
                    }
                    r[base + x] = cr / 255f
                    g[base + x] = cg / 255f
                    b[base + x] = cb / 255f
                }
            }
            return DecodedGainMap(
                width = w,
                height = h,
                isMultiChannel = multiChannelDetected,
                r = r,
                g = g,
                b = b,
                metadata = metadata.copy(
                    isMultiChannel = multiChannelDetected,
                    gainMapWidth = w,
                    gainMapHeight = h
                )
            )
        }
    }
}

/**
 * Dedicated Ultra HDR / ISO 21496-1 Gain Map engine for PH Studio 1.7.
 *
 * Implements:
 * - Spec-exact HDR linear reconstruction from SDR base + 1-channel or 3-channel gain map
 *   with bilinear aligned resampling when gain map dimensions differ from primary SDR image.
 * - Fresh gain map generation from edited `(sdrLinear, hdrLinear)` pairs so stale gain maps
 *   are NEVER attached to modified, cropped, rotated, or warped images.
 * - Geometric alignment of gain maps through the exact same composed optical/crop/rotation transform.
 * - Android 14 (API 34+) `android.graphics.Gainmap` interoperability.
 */
object GainMapProcessor {

    private val LN2 = ln(2.0)

    /**
     * Reconstructs an unbounded linear [HdrImageBuffer] from [sdrLinear] and [gainMap]
     * at the requested [displayBoostStops] (defaulting to full `hdrCapacityMax`).
     *
     * Formula (Ultra HDR v1.0 / ISO 21496-1):
     *   `W = clamp((log2(displayBoost) - hdrCapacityMin) / (hdrCapacityMax - hdrCapacityMin), 0, 1)`
     *   `logBoost_c = gainMapMin_c * (1 - g_c^(1/gamma_c)) + gainMapMax_c * g_c^(1/gamma_c)`
     *   `HDR_c = (SDR_c + offsetSdr_c) * 2^(logBoost_c * W) - offsetHdr_c`
     */
    fun reconstructHdr(
        sdrLinear: HdrImageBuffer,
        gainMap: DecodedGainMap,
        displayBoostStops: Float = gainMap.metadata.hdrCapacityMax,
        checkCancellation: () -> Unit = {}
    ): HdrImageBuffer {
        val meta = gainMap.metadata
        require(meta.isValid()) { "Metadados de gain map inválidos." }

        val w = sdrLinear.width
        val h = sdrLinear.height
        val gmW = gainMap.width
        val gmH = gainMap.height

        val capSpan = (meta.hdrCapacityMax - meta.hdrCapacityMin).coerceAtLeast(1e-5f)
        val weight = ((displayBoostStops - meta.hdrCapacityMin) / capSpan).coerceIn(0f, 1f)

        val out = HdrImageBuffer.allocate(
            width = w,
            height = h,
            colorSpace = sdrLinear.colorSpace,
            transferFunction = HdrTransferFunction.LINEAR,
            isSceneReferred = true,
            sdrWhiteReference = sdrLinear.sdrWhiteReference,
            sourceBitDepth = 16
        )

        val invGammaR = (1.0 / meta.gammaR.toDouble())
        val invGammaG = (1.0 / meta.gammaG.toDouble())
        val invGammaB = (1.0 / meta.gammaB.toDouble())
        val minR = meta.gainMapMinR.toDouble(); val spanR = (meta.gainMapMaxR - meta.gainMapMinR).toDouble()
        val minG = meta.gainMapMinG.toDouble(); val spanG = (meta.gainMapMaxG - meta.gainMapMinG).toDouble()
        val minB = meta.gainMapMinB.toDouble(); val spanB = (meta.gainMapMaxB - meta.gainMapMinB).toDouble()
        val epsSdrR = meta.offsetSdrR.toDouble(); val epsHdrR = meta.offsetHdrR.toDouble()
        val epsSdrG = meta.offsetSdrG.toDouble(); val epsHdrG = meta.offsetHdrG.toDouble()
        val epsSdrB = meta.offsetSdrB.toDouble(); val epsHdrB = meta.offsetHdrB.toDouble()
        val sameDims = (w == gmW && h == gmH)
        val sample = FloatArray(3)

        for (y in 0 until h) {
            if ((y and 63) == 0) checkCancellation()
            val gy = if (sameDims) y.toFloat() else ((y + 0.5f) / h) * gmH - 0.5f
            val rowOff = y * w
            for (x in 0 until w) {
                val idx = rowOff + x
                val grVal: Double
                val ggVal: Double
                val gbVal: Double
                if (sameDims) {
                    grVal = gainMap.r[idx].toDouble().coerceIn(0.0, 1.0)
                    ggVal = if (gainMap.isMultiChannel) gainMap.g[idx].toDouble().coerceIn(0.0, 1.0) else grVal
                    gbVal = if (gainMap.isMultiChannel) gainMap.b[idx].toDouble().coerceIn(0.0, 1.0) else grVal
                } else {
                    val gx = ((x + 0.5f) / w) * gmW - 0.5f
                    sampleGainMapBilinear(gainMap, gx, gy, sample)
                    grVal = sample[0].toDouble().coerceIn(0.0, 1.0)
                    ggVal = sample[1].toDouble().coerceIn(0.0, 1.0)
                    gbVal = sample[2].toDouble().coerceIn(0.0, 1.0)
                }

                val logR = (minR + spanR * grVal.pow(invGammaR)) * weight
                val logG = (minG + spanG * ggVal.pow(invGammaG)) * weight
                val logB = (minB + spanB * gbVal.pow(invGammaB)) * weight

                val sr = max(0.0, sdrLinear.r[idx].toDouble())
                val sg = max(0.0, sdrLinear.g[idx].toDouble())
                val sb = max(0.0, sdrLinear.b[idx].toDouble())

                out.r[idx] = max(0.0, (sr + epsSdrR) * 2.0.pow(logR) - epsHdrR).toFloat()
                out.g[idx] = max(0.0, (sg + epsSdrG) * 2.0.pow(logG) - epsHdrG).toFloat()
                out.b[idx] = max(0.0, (sb + epsSdrB) * 2.0.pow(logB) - epsHdrB).toFloat()
            }
        }
        return out
    }

    /**
     * Generates a brand-new, pixel-aligned Ultra HDR gain map from edited [sdrLinear] and
     * [hdrLinear] linear buffers (same spatial dimensions & primaries).
     *
     * Always call this after editing or geometric transformations so stale gain maps are never kept.
     */
    fun generateGainMap(
        sdrLinear: HdrImageBuffer,
        hdrLinear: HdrImageBuffer,
        maxGainMapLongEdge: Int = 1024,
        multiChannel: Boolean = false,
        checkCancellation: () -> Unit = {}
    ): DecodedGainMap {
        require(sdrLinear.width == hdrLinear.width && sdrLinear.height == hdrLinear.height) {
            "SDR e HDR devem ter as mesmas dimensões para gerar o gain map."
        }
        val w = sdrLinear.width
        val h = sdrLinear.height
        val longEdge = max(w, h)
        val scale = if (longEdge > maxGainMapLongEdge) maxGainMapLongEdge.toFloat() / longEdge else 1f
        val gmW = (w * scale).roundToInt().coerceAtLeast(1)
        val gmH = (h * scale).roundToInt().coerceAtLeast(1)
        val gmN = gmW * gmH

        val eps = 1f / 64f
        val logR = FloatArray(gmN)
        val logG = if (multiChannel) FloatArray(gmN) else logR
        val logB = if (multiChannel) FloatArray(gmN) else logR

        val lumW = ColorManagementEngine.luminanceWeights(hdrLinear.colorSpace)
        var minR = Float.POSITIVE_INFINITY; var maxR = Float.NEGATIVE_INFINITY
        var minG = Float.POSITIVE_INFINITY; var maxG = Float.NEGATIVE_INFINITY
        var minB = Float.POSITIVE_INFINITY; var maxB = Float.NEGATIVE_INFINITY

        for (gy in 0 until gmH) {
            if ((gy and 63) == 0) checkCancellation()
            val sy = (((gy + 0.5f) / gmH) * h - 0.5f).roundToInt().coerceIn(0, h - 1)
            val gmRow = gy * gmW
            val sRow = sy * w
            for (gx in 0 until gmW) {
                val sx = (((gx + 0.5f) / gmW) * w - 0.5f).roundToInt().coerceIn(0, w - 1)
                val sIdx = sRow + sx
                val gIdx = gmRow + gx

                if (multiChannel) {
                    val lr = (ln(((max(0f, hdrLinear.r[sIdx]) + eps) / (max(0f, sdrLinear.r[sIdx]) + eps)).toDouble()) / LN2).toFloat().coerceIn(-4f, 6f)
                    val lg = (ln(((max(0f, hdrLinear.g[sIdx]) + eps) / (max(0f, sdrLinear.g[sIdx]) + eps)).toDouble()) / LN2).toFloat().coerceIn(-4f, 6f)
                    val lb = (ln(((max(0f, hdrLinear.b[sIdx]) + eps) / (max(0f, sdrLinear.b[sIdx]) + eps)).toDouble()) / LN2).toFloat().coerceIn(-4f, 6f)
                    logR[gIdx] = lr; logG[gIdx] = lg; logB[gIdx] = lb
                    if (lr < minR) minR = lr; if (lr > maxR) maxR = lr
                    if (lg < minG) minG = lg; if (lg > maxG) maxG = lg
                    if (lb < minB) minB = lb; if (lb > maxB) maxB = lb
                } else {
                    val yHdr = max(0f, lumW[0] * hdrLinear.r[sIdx] + lumW[1] * hdrLinear.g[sIdx] + lumW[2] * hdrLinear.b[sIdx])
                    val ySdr = max(0f, lumW[0] * sdrLinear.r[sIdx] + lumW[1] * sdrLinear.g[sIdx] + lumW[2] * sdrLinear.b[sIdx])
                    val lg = (ln(((yHdr + eps) / (ySdr + eps)).toDouble()) / LN2).toFloat().coerceIn(-4f, 6f)
                    logR[gIdx] = lg
                    if (lg < minR) minR = lg; if (lg > maxR) maxR = lg
                }
            }
        }

        if (!minR.isFinite()) { minR = 0f; maxR = 0.01f }
        if (!multiChannel) { minG = minR; maxG = maxR; minB = minR; maxB = maxR }

        // Ensure valid non-zero span so 8-bit quantization is well-conditioned
        if (maxR - minR < 0.01f) maxR = minR + 0.01f
        if (maxG - minG < 0.01f) maxG = minG + 0.01f
        if (maxB - minB < 0.01f) maxB = minB + 0.01f

        val outR = FloatArray(gmN)
        val outG = if (multiChannel) FloatArray(gmN) else outR
        val outB = if (multiChannel) FloatArray(gmN) else outR
        val invSpanR = 1f / (maxR - minR)
        val invSpanG = 1f / (maxG - minG)
        val invSpanB = 1f / (maxB - minB)

        for (i in 0 until gmN) {
            outR[i] = ((logR[i] - minR) * invSpanR).coerceIn(0f, 1f)
            if (multiChannel) {
                outG[i] = ((logG[i] - minG) * invSpanG).coerceIn(0f, 1f)
                outB[i] = ((logB[i] - minB) * invSpanB).coerceIn(0f, 1f)
            }
        }

        val capacityMax = maxOf(maxR, maxG, maxB).coerceAtLeast(0.05f)
        val meta = GainMapMetadata(
            version = "1.0",
            gainMapMinR = minR, gainMapMinG = minG, gainMapMinB = minB,
            gainMapMaxR = maxR, gainMapMaxG = maxG, gainMapMaxB = maxB,
            gammaR = 1.0f, gammaG = 1.0f, gammaB = 1.0f,
            offsetSdrR = eps, offsetSdrG = eps, offsetSdrB = eps,
            offsetHdrR = eps, offsetHdrG = eps, offsetHdrB = eps,
            hdrCapacityMin = 0.0f,
            hdrCapacityMax = capacityMax,
            baseRenditionIsHdr = false,
            isMultiChannel = multiChannel,
            gainMapWidth = gmW,
            gainMapHeight = gmH
        )
        return DecodedGainMap(gmW, gmH, multiChannel, outR, outG, outB, meta)
    }

    /**
     * Geometrically transforms a [DecodedGainMap] using the exact same optical, perspective,
     * rotation, flip, and crop transform as the primary image to guarantee 1:1 spatial alignment.
     */
    fun transformGainMap(
        gainMap: DecodedGainMap,
        optical: OpticalCorrectionSettings,
        geometry: GeometrySettings,
        crop: CropSettings,
        quality: OpticalResamplingQuality = OpticalResamplingQuality.BICUBIC_REFINED,
        checkCancellation: () -> Unit = {}
    ): DecodedGainMap {
        val asFloat = FloatRgbBuffer(
            width = gainMap.width,
            height = gainMap.height,
            r = gainMap.r,
            g = gainMap.g,
            b = gainMap.b,
            sourceBitDepth = 8,
            isSceneLinear = true
        )
        val warped = OpticalCorrectionEngine.applyComposedToFloatBufferSync(
            source = asFloat,
            optical = optical,
            geometry = geometry,
            crop = crop,
            quality = quality,
            allowExtendedRange = false,
            checkCancellation = checkCancellation
        )
        return DecodedGainMap(
            width = warped.width,
            height = warped.height,
            isMultiChannel = gainMap.isMultiChannel,
            r = warped.r,
            g = if (gainMap.isMultiChannel) warped.g else warped.r,
            b = if (gainMap.isMultiChannel) warped.b else warped.r,
            metadata = gainMap.metadata.copy(
                gainMapWidth = warped.width,
                gainMapHeight = warped.height
            )
        )
    }

    /**
     * Converts [DecodedGainMap] to an Android 14+ (`API 34+`) [android.graphics.Gainmap]
     * for native hardware HDR display via `Bitmap.setGainmap(...)`.
     */
    fun toAndroidGainmap(gainMap: DecodedGainMap): Gainmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        val meta = gainMap.metadata
        if (!meta.isValid()) return null
        val gmBmp = gainMap.toGainMapBitmap()
        return Gainmap(gmBmp).apply {
            setRatioMin(
                2.0.pow(meta.gainMapMinR.toDouble()).toFloat(),
                2.0.pow(meta.gainMapMinG.toDouble()).toFloat(),
                2.0.pow(meta.gainMapMinB.toDouble()).toFloat()
            )
            setRatioMax(
                2.0.pow(meta.gainMapMaxR.toDouble()).toFloat(),
                2.0.pow(meta.gainMapMaxG.toDouble()).toFloat(),
                2.0.pow(meta.gainMapMaxB.toDouble()).toFloat()
            )
            setGamma(meta.gammaR, meta.gammaG, meta.gammaB)
            setEpsilonSdr(meta.offsetSdrR, meta.offsetSdrG, meta.offsetSdrB)
            setEpsilonHdr(meta.offsetHdrR, meta.offsetHdrG, meta.offsetHdrB)
            setMinDisplayRatioForHdrTransition(2.0.pow(meta.hdrCapacityMin.toDouble()).toFloat().coerceAtLeast(1f))
            setDisplayRatioForFullHdr(2.0.pow(meta.hdrCapacityMax.toDouble()).toFloat().coerceAtLeast(1.01f))
        }
    }

    /**
     * Extracts a [DecodedGainMap] from an Android 14+ (`API 34+`) [Bitmap] if `bitmap.hasGainmap()`.
     */
    fun fromAndroidBitmapGainmap(bitmap: Bitmap): DecodedGainMap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        if (!bitmap.hasGainmap()) return null
        val gm = bitmap.gainmap ?: return null
        val contents = gm.gainmapContents ?: return null
        val rMin = gm.ratioMin
        val rMax = gm.ratioMax
        val gam = gm.gamma
        val epsSdr = gm.epsilonSdr
        val epsHdr = gm.epsilonHdr
        fun log2Safe(v: Float): Float = (ln(v.coerceAtLeast(1e-6f).toDouble()) / LN2).toFloat()
        val meta = GainMapMetadata(
            version = "1.0",
            gainMapMinR = log2Safe(rMin[0]),
            gainMapMinG = log2Safe(rMin[1]),
            gainMapMinB = log2Safe(rMin[2]),
            gainMapMaxR = log2Safe(rMax[0]),
            gainMapMaxG = log2Safe(rMax[1]),
            gainMapMaxB = log2Safe(rMax[2]),
            gammaR = gam[0], gammaG = gam[1], gammaB = gam[2],
            offsetSdrR = epsSdr[0], offsetSdrG = epsSdr[1], offsetSdrB = epsSdr[2],
            offsetHdrR = epsHdr[0], offsetHdrG = epsHdr[1], offsetHdrB = epsHdr[2],
            hdrCapacityMin = log2Safe(gm.minDisplayRatioForHdrTransition).coerceAtLeast(0f),
            hdrCapacityMax = log2Safe(gm.displayRatioForFullHdr).coerceAtLeast(0.05f),
            baseRenditionIsHdr = false,
            isMultiChannel = (abs(rMax[0] - rMax[1]) > 1e-4f || abs(rMax[0] - rMax[2]) > 1e-4f),
            gainMapWidth = contents.width,
            gainMapHeight = contents.height
        )
        if (!meta.isValid()) return null
        return DecodedGainMap.fromBitmap(contents, meta)
    }

    private fun sampleGainMapBilinear(gm: DecodedGainMap, x: Float, y: Float, out: FloatArray) {
        val w = gm.width
        val h = gm.height
        val cx = x.coerceIn(0f, (w - 1).toFloat())
        val cy = y.coerceIn(0f, (h - 1).toFloat())
        val x0 = floor(cx).toInt().coerceIn(0, w - 1)
        val y0 = floor(cy).toInt().coerceIn(0, h - 1)
        val x1 = min(x0 + 1, w - 1)
        val y1 = min(y0 + 1, h - 1)
        val fx = cx - x0
        val fy = cy - y0

        val i00 = y0 * w + x0
        val i10 = y0 * w + x1
        val i01 = y1 * w + x0
        val i11 = y1 * w + x1

        fun interp(arr: FloatArray): Float {
            val top = arr[i00] + (arr[i10] - arr[i00]) * fx
            val bot = arr[i01] + (arr[i11] - arr[i01]) * fx
            return top + (bot - top) * fy
        }

        val r = interp(gm.r)
        out[0] = r
        out[1] = if (gm.isMultiChannel) interp(gm.g) else r
        out[2] = if (gm.isMultiChannel) interp(gm.b) else r
    }
}
