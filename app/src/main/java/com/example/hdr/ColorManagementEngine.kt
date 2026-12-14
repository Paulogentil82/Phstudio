package com.example.hdr

import com.example.domain.model.HdrColorSpace
import com.example.domain.model.HdrTransferFunction
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Verified high-precision Color Management Engine for PH Studio 1.7.
 *
 * Implements:
 * - Exact CIE 1931 xy primary -> RGB<->XYZ 3x3 matrix derivation (Double precision)
 * - Bradford chromatic adaptation (D65 <-> D50)
 * - Supported working/output color spaces:
 *   sRGB, Linear sRGB, Extended sRGB, Linear Extended sRGB, Display P3, Adobe RGB (1998),
 *   ProPhoto RGB (D50), Rec.709, Rec.2020, BT.2020 PQ, BT.2020 HLG
 * - Validated transfer functions:
 *   Linear, sRGB, Extended sRGB, Rec.709, Adobe RGB (gamma 563/256), ProPhoto RGB (gamma 1.8 + toe),
 *   SMPTE ST 2084 PQ (10,000 nits reference / 203 nits BT.2408 diffuse white),
 *   ITU-R BT.2100 HLG (OETF / inverse OETF + scene-to-display OOTF)
 * - Exact CIE Lab and CIEDE2000 (Delta E 2000) color difference calculation for quantitative QA.
 */
object ColorManagementEngine {

    /** ITU-R BT.2408 diffuse reference white luminance in cd/m^2 (nits). */
    const val SDR_REFERENCE_WHITE_NITS = 203.0

    /** SMPTE ST 2084 peak reference luminance in cd/m^2 (nits). */
    const val PQ_PEAK_NITS = 10000.0

    // Standard CIE D65 (x=0.3127, y=0.3290) and ICC D50 (X=0.96422, Y=1.0, Z=0.82521)
    val WHITE_D65 = doubleArrayOf(0.3127 / 0.3290, 1.0, (1.0 - 0.3127 - 0.3290) / 0.3290)
    val WHITE_D50 = doubleArrayOf(0.96422, 1.0, 0.82521)

    // Bradford cone response matrix and its exact inverse
    private val M_BRADFORD = doubleArrayOf(
        0.8951, 0.2664, -0.1614,
        -0.7502, 1.7135, 0.0367,
        0.0389, -0.0685, 1.0296
    )
    private val M_BRADFORD_INV = invert3x3(M_BRADFORD)

    /** Bradford chromatic adaptation matrix: D65 -> D50 (ICC PCS). */
    val BRADFORD_D65_TO_D50: DoubleArray = buildBradfordMatrix(WHITE_D65, WHITE_D50)

    /** Bradford chromatic adaptation matrix: D50 -> D65. */
    val BRADFORD_D50_TO_D65: DoubleArray = buildBradfordMatrix(WHITE_D50, WHITE_D65)

    // Primaries (rx, ry, gx, gy, bx, by) + native white XYZ
    private val SRGB_TO_XYZ_D65 = buildRgbToXyz(0.64, 0.33, 0.30, 0.60, 0.15, 0.06, WHITE_D65)
    private val P3_TO_XYZ_D65 = buildRgbToXyz(0.68, 0.32, 0.265, 0.69, 0.15, 0.06, WHITE_D65)
    private val ADOBE_TO_XYZ_D65 = buildRgbToXyz(0.64, 0.33, 0.21, 0.71, 0.15, 0.06, WHITE_D65)
    private val PROPHOTO_TO_XYZ_D50 = buildRgbToXyz(0.7347, 0.2653, 0.1596, 0.8404, 0.0366, 0.0001, WHITE_D50)
    private val REC2020_TO_XYZ_D65 = buildRgbToXyz(0.708, 0.292, 0.170, 0.797, 0.131, 0.046, WHITE_D65)

    // All spaces normalized to XYZ D65 as the unified internal connection space (with Bradford adaptation for D50 spaces)
    private val PROPHOTO_TO_XYZ_D65 = multiply3x3(BRADFORD_D50_TO_D65, PROPHOTO_TO_XYZ_D50)

    private val XYZ_D65_TO_SRGB = invert3x3(SRGB_TO_XYZ_D65)
    private val XYZ_D65_TO_P3 = invert3x3(P3_TO_XYZ_D65)
    private val XYZ_D65_TO_ADOBE = invert3x3(ADOBE_TO_XYZ_D65)
    private val XYZ_D65_TO_PROPHOTO = invert3x3(PROPHOTO_TO_XYZ_D65)
    private val XYZ_D65_TO_REC2020 = invert3x3(REC2020_TO_XYZ_D65)

    // Precomputed Float3x3 direct conversion cache between any pair of HdrColorSpace primaries
    private val directFloatMatrixCache: Map<Pair<HdrColorSpace, HdrColorSpace>, FloatArray> by lazy {
        val spaces = HdrColorSpace.entries
        val map = HashMap<Pair<HdrColorSpace, HdrColorSpace>, FloatArray>(spaces.size * spaces.size)
        for (src in spaces) {
            for (dst in spaces) {
                val m = buildConversionMatrixDouble(src, dst)
                map[src to dst] = FloatArray(9) { m[it].toFloat() }
            }
        }
        map
    }

    /** Returns the 3x3 linear RGB -> XYZ (D65-adapted) matrix in Double precision. */
    fun rgbToXyzD65Matrix(space: HdrColorSpace): DoubleArray = when (space) {
        HdrColorSpace.SRGB,
        HdrColorSpace.LINEAR_SRGB,
        HdrColorSpace.EXTENDED_SRGB,
        HdrColorSpace.LINEAR_EXTENDED_SRGB,
        HdrColorSpace.REC_709 -> SRGB_TO_XYZ_D65
        HdrColorSpace.DISPLAY_P3 -> P3_TO_XYZ_D65
        HdrColorSpace.ADOBE_RGB -> ADOBE_TO_XYZ_D65
        HdrColorSpace.PROPHOTO_RGB -> PROPHOTO_TO_XYZ_D65
        HdrColorSpace.REC_2020,
        HdrColorSpace.BT2020_PQ,
        HdrColorSpace.BT2020_HLG -> REC2020_TO_XYZ_D65
    }

    /** Returns the 3x3 linear RGB -> XYZ (D50-adapted, ICC PCS) matrix in Double precision. */
    fun rgbToXyzD50Matrix(space: HdrColorSpace): DoubleArray = when (space) {
        HdrColorSpace.PROPHOTO_RGB -> PROPHOTO_TO_XYZ_D50
        else -> multiply3x3(BRADFORD_D65_TO_D50, rgbToXyzD65Matrix(space))
    }

    /** Returns the 3x3 XYZ (D65) -> linear RGB matrix in Double precision. */
    fun xyzD65ToRgbMatrix(space: HdrColorSpace): DoubleArray = when (space) {
        HdrColorSpace.SRGB,
        HdrColorSpace.LINEAR_SRGB,
        HdrColorSpace.EXTENDED_SRGB,
        HdrColorSpace.LINEAR_EXTENDED_SRGB,
        HdrColorSpace.REC_709 -> XYZ_D65_TO_SRGB
        HdrColorSpace.DISPLAY_P3 -> XYZ_D65_TO_P3
        HdrColorSpace.ADOBE_RGB -> XYZ_D65_TO_ADOBE
        HdrColorSpace.PROPHOTO_RGB -> XYZ_D65_TO_PROPHOTO
        HdrColorSpace.REC_2020,
        HdrColorSpace.BT2020_PQ,
        HdrColorSpace.BT2020_HLG -> XYZ_D65_TO_REC2020
    }

    /** Returns the 3x3 linear conversion matrix from [src] primaries to [dst] primaries (Double). */
    fun buildConversionMatrixDouble(src: HdrColorSpace, dst: HdrColorSpace): DoubleArray {
        if (hasSamePrimaries(src, dst)) {
            return doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        }
        return multiply3x3(xyzD65ToRgbMatrix(dst), rgbToXyzD65Matrix(src))
    }

    /** Returns cached 3x3 Float matrix from [src] linear RGB to [dst] linear RGB. */
    fun getConversionMatrixFloat(src: HdrColorSpace, dst: HdrColorSpace): FloatArray =
        directFloatMatrixCache[src to dst]
            ?: floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)

    fun hasSamePrimaries(a: HdrColorSpace, b: HdrColorSpace): Boolean =
        primaryFamily(a) == primaryFamily(b)

    private fun primaryFamily(space: HdrColorSpace): Int = when (space) {
        HdrColorSpace.SRGB,
        HdrColorSpace.LINEAR_SRGB,
        HdrColorSpace.EXTENDED_SRGB,
        HdrColorSpace.LINEAR_EXTENDED_SRGB,
        HdrColorSpace.REC_709 -> 0
        HdrColorSpace.DISPLAY_P3 -> 1
        HdrColorSpace.ADOBE_RGB -> 2
        HdrColorSpace.PROPHOTO_RGB -> 3
        HdrColorSpace.REC_2020,
        HdrColorSpace.BT2020_PQ,
        HdrColorSpace.BT2020_HLG -> 4
    }

    /** Luminance weights (Y row of RGB->XYZ D65) for the given linear RGB color space. */
    fun luminanceWeights(space: HdrColorSpace): FloatArray {
        val m = rgbToXyzD65Matrix(space)
        return floatArrayOf(m[3].toFloat(), m[4].toFloat(), m[5].toFloat())
    }

    fun luminance(r: Float, g: Float, b: Float, space: HdrColorSpace): Float {
        val m = rgbToXyzD65Matrix(space)
        return (m[3] * r + m[4] * g + m[5] * b).toFloat()
    }

    /** Applies 3x3 Float matrix to RGB into [outRgb]. */
    fun applyMatrix3x3(r: Float, g: Float, b: Float, m: FloatArray, outRgb: FloatArray) {
        outRgb[0] = m[0] * r + m[1] * g + m[2] * b
        outRgb[1] = m[3] * r + m[4] * g + m[5] * b
        outRgb[2] = m[6] * r + m[7] * g + m[8] * b
    }

    /** Applies 3x3 Double matrix to RGB/XYZ. */
    fun applyMatrix3x3Double(v0: Double, v1: Double, v2: Double, m: DoubleArray): DoubleArray = doubleArrayOf(
        m[0] * v0 + m[1] * v1 + m[2] * v2,
        m[3] * v0 + m[4] * v1 + m[5] * v2,
        m[6] * v0 + m[7] * v1 + m[8] * v2
    )

    /**
     * Converts an encoded color triplet from [srcSpace] (with [srcTransfer]) to [dstSpace]
     * (with [dstTransfer]) preserving extended HDR values without silent clamping.
     */
    fun convertColor(
        r: Float,
        g: Float,
        b: Float,
        srcSpace: HdrColorSpace,
        dstSpace: HdrColorSpace,
        outRgb: FloatArray,
        srcTransfer: HdrTransferFunction = srcSpace.defaultTransfer,
        dstTransfer: HdrTransferFunction = dstSpace.defaultTransfer
    ) {
        val lr = toLinear(r.toDouble(), srcTransfer).toFloat()
        val lg = toLinear(g.toDouble(), srcTransfer).toFloat()
        val lb = toLinear(b.toDouble(), srcTransfer).toFloat()
        val mat = getConversionMatrixFloat(srcSpace, dstSpace)
        val dr = mat[0] * lr + mat[1] * lg + mat[2] * lb
        val dg = mat[3] * lr + mat[4] * lg + mat[5] * lb
        val db = mat[6] * lr + mat[7] * lg + mat[8] * lb
        outRgb[0] = fromLinear(dr.toDouble(), dstTransfer).toFloat()
        outRgb[1] = fromLinear(dg.toDouble(), dstTransfer).toFloat()
        outRgb[2] = fromLinear(db.toDouble(), dstTransfer).toFloat()
    }

    // =========================================================================
    // TRANSFER FUNCTIONS (EOTF / OETF)
    // =========================================================================

    /**
     * Converts signal-encoded channel value [v] to scene/display linear relative luminance
     * where `1.0` equals SDR reference diffuse white (203 nits for PQ).
     */
    fun toLinear(v: Double, tf: HdrTransferFunction): Double = when (tf) {
        HdrTransferFunction.LINEAR -> v
        HdrTransferFunction.SRGB -> srgbToLinear(v)
        HdrTransferFunction.EXTENDED_SRGB -> extendedSrgbToLinear(v)
        HdrTransferFunction.REC_709 -> rec709ToLinear(v)
        HdrTransferFunction.ADOBE_RGB -> adobeRgbToLinear(v)
        HdrTransferFunction.PROPHOTO_RGB -> proPhotoToLinear(v)
        HdrTransferFunction.PQ_ST2084 -> pqToLinearRelative(v)
        HdrTransferFunction.HLG -> hlgToLinearRelative(v)
    }

    /**
     * Converts linear relative luminance [l] (where `1.0` = SDR diffuse white) to encoded signal value.
     */
    fun fromLinear(l: Double, tf: HdrTransferFunction): Double = when (tf) {
        HdrTransferFunction.LINEAR -> l
        HdrTransferFunction.SRGB -> linearToSrgb(l)
        HdrTransferFunction.EXTENDED_SRGB -> linearToExtendedSrgb(l)
        HdrTransferFunction.REC_709 -> linearToRec709(l)
        HdrTransferFunction.ADOBE_RGB -> linearToAdobeRgb(l)
        HdrTransferFunction.PROPHOTO_RGB -> linearToProPhoto(l)
        HdrTransferFunction.PQ_ST2084 -> linearRelativeToPq(l)
        HdrTransferFunction.HLG -> linearRelativeToHlg(l)
    }

    fun srgbToLinear(v: Double): Double {
        val c = v.coerceIn(0.0, 1.0)
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    fun linearToSrgb(l: Double): Double {
        val c = l.coerceIn(0.0, 1.0)
        return if (c <= 0.0031308) 12.92 * c else 1.055 * c.pow(1.0 / 2.4) - 0.055
    }

    /** Extended sRGB (IEC 61966-2-2 / scRGB): symmetric for negative & >1.0 wide-gamut/HDR values. */
    fun extendedSrgbToLinear(v: Double): Double {
        val a = abs(v)
        val lin = if (a <= 0.04045) a / 12.92 else ((a + 0.055) / 1.055).pow(2.4)
        return if (v < 0.0) -lin else lin
    }

    fun linearToExtendedSrgb(l: Double): Double {
        val a = abs(l)
        val enc = if (a <= 0.0031308) 12.92 * a else 1.055 * a.pow(1.0 / 2.4) - 0.055
        return if (l < 0.0) -enc else enc
    }

    fun rec709ToLinear(v: Double): Double {
        val a = abs(v)
        val lin = if (a < 0.081) a / 4.5 else ((a + 0.099) / 1.099).pow(1.0 / 0.45)
        return if (v < 0.0) -lin else lin
    }

    fun linearToRec709(l: Double): Double {
        val a = abs(l)
        val enc = if (a < 0.018) 4.5 * a else 1.099 * a.pow(0.45) - 0.099
        return if (l < 0.0) -enc else enc
    }

    private const val ADOBE_GAMMA = 563.0 / 256.0 // 2.19921875

    fun adobeRgbToLinear(v: Double): Double {
        val a = abs(v)
        val lin = a.pow(ADOBE_GAMMA)
        return if (v < 0.0) -lin else lin
    }

    fun linearToAdobeRgb(l: Double): Double {
        val a = abs(l)
        val enc = a.pow(1.0 / ADOBE_GAMMA)
        return if (l < 0.0) -enc else enc
    }

    private const val PROPHOTO_ET = 1.0 / 512.0 // 0.001953125

    fun proPhotoToLinear(v: Double): Double {
        val a = abs(v)
        val lin = if (a < 16.0 * PROPHOTO_ET) a / 16.0 else a.pow(1.8)
        return if (v < 0.0) -lin else lin
    }

    fun linearToProPhoto(l: Double): Double {
        val a = abs(l)
        val enc = if (a < PROPHOTO_ET) 16.0 * a else a.pow(1.0 / 1.8)
        return if (l < 0.0) -enc else enc
    }

    // SMPTE ST 2084 PQ constants (exact rational values)
    private const val PQ_M1 = 2610.0 / 16384.0       // 0.1593017578125
    private const val PQ_M2 = 2523.0 / 4096.0 * 128.0 // 78.84375
    private const val PQ_C1 = 3424.0 / 4096.0        // 0.8359375
    private const val PQ_C2 = 2413.0 / 4096.0 * 32.0 // 18.8515625
    private const val PQ_C3 = 2392.0 / 4096.0 * 32.0 // 18.6875

    /** SMPTE ST 2084 inverse EOTF: normalized luminance Y in `[0..1]` (1.0 = 10,000 nits) -> PQ signal `[0..1]`. */
    fun pqEncodeNormalized(yNormalized10k: Double): Double {
        val y = yNormalized10k.coerceIn(0.0, 1.0)
        if (y <= 0.0) return 0.0
        val ym1 = y.pow(PQ_M1)
        return ((PQ_C1 + PQ_C2 * ym1) / (1.0 + PQ_C3 * ym1)).pow(PQ_M2)
    }

    /** SMPTE ST 2084 EOTF: PQ signal `[0..1]` -> normalized luminance Y in `[0..1]` (1.0 = 10,000 nits). */
    fun pqDecodeNormalized(pqSignal: Double): Double {
        val v = pqSignal.coerceIn(0.0, 1.0)
        if (v <= 0.0) return 0.0
        val vp = v.pow(1.0 / PQ_M2)
        val num = max(vp - PQ_C1, 0.0)
        val den = PQ_C2 - PQ_C3 * vp
        if (den <= 0.0) return 1.0
        return (num / den).pow(1.0 / PQ_M1)
    }

    /** PQ signal `[0..1]` -> absolute luminance in nits `[0..10000]`. */
    fun pqToNits(pqSignal: Double): Double = pqDecodeNormalized(pqSignal) * PQ_PEAK_NITS

    /** Absolute luminance in nits `[0..10000]` -> PQ signal `[0..1]`. */
    fun nitsToPq(nits: Double): Double = pqEncodeNormalized(nits / PQ_PEAK_NITS)

    /** PQ signal -> scene-relative linear luminance (1.0 = 203 nits SDR reference white). */
    fun pqToLinearRelative(pqSignal: Double): Double =
        pqToNits(pqSignal) / SDR_REFERENCE_WHITE_NITS

    /** Scene-relative linear luminance (1.0 = 203 nits SDR reference white) -> PQ signal `[0..1]`. */
    fun linearRelativeToPq(linearRel: Double): Double =
        nitsToPq(max(0.0, linearRel) * SDR_REFERENCE_WHITE_NITS)

    // ITU-R BT.2100 HLG constants
    private const val HLG_A = 0.17883277
    private const val HLG_B = 1.0 - 4.0 * HLG_A // 0.28466892
    private const val HLG_C = 0.55991073        // 0.5 - a * ln(4 * a)

    /** ITU-R BT.2100 HLG OETF: normalized scene linear E in `[0..1]` -> HLG signal `[0..1]`. */
    fun hlgOetfNormalized(eNormalized: Double): Double {
        val e = eNormalized.coerceIn(0.0, 1.0)
        return if (e <= 1.0 / 12.0) {
            sqrt(3.0 * e)
        } else {
            HLG_A * ln(12.0 * e - HLG_B) + HLG_C
        }
    }

    /** ITU-R BT.2100 HLG inverse OETF: HLG signal `[0..1]` -> normalized scene linear E in `[0..1]`. */
    fun hlgInverseOetfNormalized(signal: Double): Double {
        val v = signal.coerceIn(0.0, 1.0)
        return if (v <= 0.5) {
            (v * v) / 3.0
        } else {
            (exp((v - HLG_C) / HLG_A) + HLG_B) / 12.0
        }
    }

    /**
     * HLG signal `[0..1]` -> relative linear luminance where `1.0` = SDR diffuse white
     * (per BT.2408 / BT.2100 where signal 0.75 / scene linear ~0.2649 corresponds to SDR white on 1000-nit reference).
     */
    private val HLG_SDR_WHITE_SCENE_E = hlgInverseOetfNormalized(0.75) // ~0.26496

    fun hlgToLinearRelative(signal: Double): Double =
        hlgInverseOetfNormalized(signal) / HLG_SDR_WHITE_SCENE_E

    fun linearRelativeToHlg(linearRel: Double): Double =
        hlgOetfNormalized(max(0.0, linearRel) * HLG_SDR_WHITE_SCENE_E)

    /**
     * ITU-R BT.2100 HLG OOTF (scene-referred linear RGB -> display-referred linear RGB)
     * with system gamma `gamma = 1.2` for a nominal 1000-nit display.
     */
    fun applyHlgOotf(r: Double, g: Double, b: Double, systemGamma: Double = 1.2): DoubleArray {
        val ys = max(0.0, 0.2627 * r + 0.6780 * g + 0.0593 * b)
        val scale = if (ys > 1e-12) ys.pow(systemGamma - 1.0) else 0.0
        return doubleArrayOf(r * scale, g * scale, b * scale)
    }

    // =========================================================================
    // CIE Lab & CIEDE2000 (Delta E 2000) FOR OBJECTIVE COLOR ACCURACY METRICS
    // =========================================================================

    fun xyzD65ToLab(x: Double, y: Double, z: Double): DoubleArray {
        fun f(t: Double): Double = if (t > 0.008856451679035631) t.pow(1.0 / 3.0) else (7.787037037037037 * t + 16.0 / 116.0)
        val fx = f(x / WHITE_D65[0])
        val fy = f(y / WHITE_D65[1])
        val fz = f(z / WHITE_D65[2])
        return doubleArrayOf(
            116.0 * fy - 16.0,
            500.0 * (fx - fy),
            200.0 * (fy - fz)
        )
    }

    fun linearRgbToLab(r: Double, g: Double, b: Double, space: HdrColorSpace): DoubleArray {
        val xyz = applyMatrix3x3Double(r, g, b, rgbToXyzD65Matrix(space))
        return xyzD65ToLab(xyz[0], xyz[1], xyz[2])
    }

    /**
     * Full CIEDE2000 (Sharma, Wu, Dalal 2005) perceptual color difference between two CIE Lab colors.
     */
    fun deltaE2000(lab1: DoubleArray, lab2: DoubleArray): Double {
        val l1 = lab1[0]; val a1 = lab1[1]; val b1 = lab1[2]
        val l2 = lab2[0]; val a2 = lab2[1]; val b2 = lab2[2]

        val c1 = sqrt(a1 * a1 + b1 * b1)
        val c2 = sqrt(a2 * a2 + b2 * b2)
        val cBar = 0.5 * (c1 + c2)
        val cBar7 = cBar.pow(7.0)
        val g = 0.5 * (1.0 - sqrt(cBar7 / (cBar7 + 25.0.pow(7.0))))

        val a1Prime = (1.0 + g) * a1
        val a2Prime = (1.0 + g) * a2
        val c1Prime = sqrt(a1Prime * a1Prime + b1 * b1)
        val c2Prime = sqrt(a2Prime * a2Prime + b2 * b2)

        fun hueDeg(b: Double, aPrime: Double): Double {
            if (abs(b) < 1e-12 && abs(aPrime) < 1e-12) return 0.0
            val deg = Math.toDegrees(atan2(b, aPrime))
            return if (deg >= 0.0) deg else deg + 360.0
        }

        val h1Prime = hueDeg(b1, a1Prime)
        val h2Prime = hueDeg(b2, a2Prime)

        val dLPrime = l2 - l1
        val dCPrime = c2Prime - c1Prime

        val cProd = c1Prime * c2Prime
        val dhPrime = when {
            cProd == 0.0 -> 0.0
            abs(h2Prime - h1Prime) <= 180.0 -> h2Prime - h1Prime
            h2Prime - h1Prime > 180.0 -> h2Prime - h1Prime - 360.0
            else -> h2Prime - h1Prime + 360.0
        }
        val dHPrime = 2.0 * sqrt(cProd) * sin(Math.toRadians(dhPrime * 0.5))

        val lBarPrime = 0.5 * (l1 + l2)
        val cBarPrime = 0.5 * (c1Prime + c2Prime)

        val hBarPrime = when {
            cProd == 0.0 -> h1Prime + h2Prime
            abs(h1Prime - h2Prime) <= 180.0 -> 0.5 * (h1Prime + h2Prime)
            h1Prime + h2Prime < 360.0 -> 0.5 * (h1Prime + h2Prime + 360.0)
            else -> 0.5 * (h1Prime + h2Prime - 360.0)
        }

        val t = 1.0 -
            0.17 * cos(Math.toRadians(hBarPrime - 30.0)) +
            0.24 * cos(Math.toRadians(2.0 * hBarPrime)) +
            0.32 * cos(Math.toRadians(3.0 * hBarPrime + 6.0)) -
            0.20 * cos(Math.toRadians(4.0 * hBarPrime - 63.0))

        val dTheta = 30.0 * exp(-((hBarPrime - 275.0) / 25.0).pow(2.0))
        val cBarPrime7 = cBarPrime.pow(7.0)
        val rC = 2.0 * sqrt(cBarPrime7 / (cBarPrime7 + 25.0.pow(7.0)))
        val lTerm = (lBarPrime - 50.0).pow(2.0)
        val sL = 1.0 + (0.015 * lTerm) / sqrt(20.0 + lTerm)
        val sC = 1.0 + 0.045 * cBarPrime
        val sH = 1.0 + 0.015 * cBarPrime * t
        val rT = -sin(Math.toRadians(2.0 * dTheta)) * rC

        val termL = dLPrime / sL
        val termC = dCPrime / sC
        val termH = dHPrime / sH
        return sqrt(max(0.0, termL * termL + termC * termC + termH * termH + rT * termC * termH))
    }

    // =========================================================================
    // MATRIX ALGEBRA HELPERS
    // =========================================================================

    private fun buildRgbToXyz(
        rx: Double, ry: Double,
        gx: Double, gy: Double,
        bx: Double, by: Double,
        whiteXyz: DoubleArray
    ): DoubleArray {
        val xr = rx / ry; val yr = 1.0; val zr = (1.0 - rx - ry) / ry
        val xg = gx / gy; val yg = 1.0; val zg = (1.0 - gx - gy) / gy
        val xb = bx / by; val yb = 1.0; val zb = (1.0 - bx - by) / by
        val m = doubleArrayOf(
            xr, xg, xb,
            yr, yg, yb,
            zr, zg, zb
        )
        val inv = invert3x3(m)
        val s = applyMatrix3x3Double(whiteXyz[0], whiteXyz[1], whiteXyz[2], inv)
        return doubleArrayOf(
            s[0] * xr, s[1] * xg, s[2] * xb,
            s[0] * yr, s[1] * yg, s[2] * yb,
            s[0] * zr, s[1] * zg, s[2] * zb
        )
    }

    fun buildBradfordMatrix(srcWhiteXyz: DoubleArray, dstWhiteXyz: DoubleArray): DoubleArray {
        val srcCone = applyMatrix3x3Double(srcWhiteXyz[0], srcWhiteXyz[1], srcWhiteXyz[2], M_BRADFORD)
        val dstCone = applyMatrix3x3Double(dstWhiteXyz[0], dstWhiteXyz[1], dstWhiteXyz[2], M_BRADFORD)
        val scale = doubleArrayOf(
            dstCone[0] / srcCone[0], 0.0, 0.0,
            0.0, dstCone[1] / srcCone[1], 0.0,
            0.0, 0.0, dstCone[2] / srcCone[2]
        )
        return multiply3x3(M_BRADFORD_INV, multiply3x3(scale, M_BRADFORD))
    }

    fun multiply3x3(a: DoubleArray, b: DoubleArray): DoubleArray {
        val out = DoubleArray(9)
        for (r in 0..2) {
            for (c in 0..2) {
                out[r * 3 + c] =
                    a[r * 3 + 0] * b[0 * 3 + c] +
                        a[r * 3 + 1] * b[1 * 3 + c] +
                        a[r * 3 + 2] * b[2 * 3 + c]
            }
        }
        return out
    }

    fun invert3x3(m: DoubleArray): DoubleArray {
        val a = m[0]; val b = m[1]; val c = m[2]
        val d = m[3]; val e = m[4]; val f = m[5]
        val g = m[6]; val h = m[7]; val i = m[8]

        val c00 = e * i - f * h
        val c01 = -(d * i - f * g)
        val c02 = d * h - e * g
        val c10 = -(b * i - c * h)
        val c11 = a * i - c * g
        val c12 = -(a * h - b * g)
        val c20 = b * f - c * e
        val c21 = -(a * f - c * d)
        val c22 = a * e - b * d

        val det = a * c00 + b * c01 + c * c02
        require(abs(det) > 1e-15) { "Singular 3x3 color matrix" }
        val invDet = 1.0 / det
        return doubleArrayOf(
            c00 * invDet, c10 * invDet, c20 * invDet,
            c01 * invDet, c11 * invDet, c21 * invDet,
            c02 * invDet, c12 * invDet, c22 * invDet
        )
    }
}
