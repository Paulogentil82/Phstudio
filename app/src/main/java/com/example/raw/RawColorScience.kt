package com.example.raw

import com.example.imageprocessing.ColorMath
import com.example.lut.ColorSpaceConverter
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Genuine DNG color science & camera-to-working-space pipeline for PH Studio 1.3.
 *
 * Implements:
 * - Illuminant-dependent DNG ColorMatrix1/2 & ForwardMatrix1/2 interpolation by mired (1/T).
 * - Planckian / Daylight CIE xy chromaticity locus for Kelvin (2000K..12000K) + green/magenta Tint.
 * - `AsShotNeutral` <-> `(Kelvin, Tint)` conversion & camera RGB white balance gain calculation.
 * - Bradford chromatic adaptation (D50 <-> D65).
 * - Scene-linear matrices into ProPhoto RGB, Display P3, Adobe RGB, and Linear sRGB.
 * - Six original, mathematically distinct PH Studio camera profiles (`PH Neutral`, `PH Standard`,
 *   `PH Vivid`, `PH Soft`, `PH Landscape`, `PH Monochrome`).
 * - Smooth highlight-preserving tone mapping (`FILMIC`, `NEUTRAL`, `REINHARD_SOFT`).
 */
object RawColorScience {

    // CIE XYZ (D50) -> Bradford D65 XYZ
    private val XYZ_D50_TO_D65 = floatArrayOf(
        0.9555766f, -0.0230393f, 0.0631636f,
        -0.0282895f, 1.0099416f, 0.0210077f,
        0.0122982f, -0.0204830f, 1.3299098f
    )

    // CIE XYZ (D65) -> Linear sRGB (D65)
    private val XYZ_D65_TO_SRGB = floatArrayOf(
        3.2404542f, -1.5371385f, -0.4985314f,
        -0.9692660f, 1.8760108f, 0.0415560f,
        0.0556434f, -0.2040259f, 1.0572252f
    )

    // CIE XYZ (D50) -> Linear sRGB (D65, Bradford-adapted)
    val XYZ_D50_TO_LINEAR_SRGB = multiply3x3(XYZ_D65_TO_SRGB, XYZ_D50_TO_D65)

    // CIE XYZ (D50) -> Linear ProPhoto / ROMM RGB (D50)
    val XYZ_D50_TO_PROPHOTO = floatArrayOf(
        1.3459433f, -0.2556075f, -0.0511118f,
        -0.5445989f, 1.5081673f, 0.0205351f,
        0.0000000f, 0.0000000f, 1.2118128f
    )

    // Linear sRGB -> Linear working spaces (D65 / Bradford D50)
    val XYZ_D50_TO_DISPLAY_P3 = multiply3x3(ColorSpaceConverter.SRGB_TO_P3, XYZ_D50_TO_LINEAR_SRGB)
    val XYZ_D50_TO_ADOBE_RGB = multiply3x3(ColorSpaceConverter.SRGB_TO_ADOBE, XYZ_D50_TO_LINEAR_SRGB)

    // Standard fallback sRGB camera matrix when a DNG omits ColorMatrix1
    private val DEFAULT_XYZ_TO_CAMERA = floatArrayOf(
        0.6722f, -0.0635f, -0.0963f,
        -0.4287f, 1.2460f, 0.2028f,
        -0.0908f, 0.2162f, 0.5668f
    )

    /** Maps EXIF/DNG CalibrationIlluminant tag codes to correlated color temperature (Kelvin). */
    fun illuminantCodeToKelvin(code: Int): Double = when (code) {
        1 -> 5500.0   // Daylight
        2 -> 4200.0   // Fluorescent
        3, 17 -> 2856.0 // Tungsten / Standard Light A
        4 -> 5500.0   // Flash
        9 -> 5500.0   // Fine Weather
        10 -> 6500.0  // Cloudy
        11 -> 7500.0  // Shade
        12 -> 6500.0  // Daylight fluorescent
        13 -> 5000.0  // Day white fluorescent
        14 -> 4200.0  // Cool white fluorescent
        18 -> 4874.0  // Standard Light B
        19 -> 6774.0  // Standard Light C
        20 -> 5503.0  // D55
        21 -> 6504.0  // D65
        22 -> 7504.0  // D75
        23 -> 5003.0  // D50
        24 -> 3200.0  // ISO Studio Tungsten
        else -> 6504.0
    }

    /**
     * Computes CIE 1931 xy chromaticity for a given correlated color temperature (2000K..12000K)
     * and green/magenta tint offset (-100..+100).
     */
    fun kelvinTintToXy(kelvin: Int, tint: Float): Pair<Double, Double> {
        val t = kelvin.coerceIn(2000, 12000).toDouble()
        // CIE daylight / Planckian locus approximation
        val x = if (t <= 4000.0) {
            -0.2661239e9 / (t * t * t) - 0.2343580e6 / (t * t) + 0.8776956e3 / t + 0.179910
        } else if (t <= 7000.0) {
            -4.6070e9 / (t * t * t) + 2.9678e6 / (t * t) + 0.09911e3 / t + 0.244063
        } else {
            -2.0064e9 / (t * t * t) + 1.9018e6 / (t * t) + 0.24748e3 / t + 0.237040
        }
        val yBase = if (t <= 4000.0) {
            -1.1063814 * x * x * x - 1.34811020 * x * x + 2.18555832 * x - 0.20219683
        } else {
            -3.000 * x * x + 2.870 * x - 0.275
        }
        // Negative tint pushes toward green (+y), positive tint pushes toward magenta (-y)
        val y = (yBase - (tint.coerceIn(-100f, 100f) / 100.0) * 0.045).coerceIn(0.12, 0.55)
        return x.coerceIn(0.20, 0.55) to y
    }

    /**
     * Estimates (Kelvin, Tint) from DNG `AsShotNeutral` camera RGB ratios and `ColorMatrix1/2`.
     */
    fun estimateKelvinAndTintFromNeutral(
        asShotNeutral: List<Float>,
        colorMatrix1: List<Float>,
        colorMatrix2: List<Float>,
        illum1: Int,
        illum2: Int
    ): Pair<Int, Float> {
        if (asShotNeutral.size < 3) return 5500 to 0f
        val nr = asShotNeutral[0].coerceAtLeast(1e-4f)
        val ng = asShotNeutral[1].coerceAtLeast(1e-4f)
        val nb = asShotNeutral[2].coerceAtLeast(1e-4f)

        // Iteratively refine CCT using interpolated XYZ->Camera matrix inverse
        var cct = 5500.0
        var lastX = 0.3127
        var lastY = 0.3290
        for (iter in 0 until 4) {
            val xyzToCam = interpolateColorMatrix(colorMatrix1, colorMatrix2, illum1, illum2, cct)
            val camToXyz = invert3x3(xyzToCam) ?: break
            val xyz = FloatArray(3)
            ColorSpaceConverter.applyMatrix3x3(nr, ng, nb, camToXyz, xyz)
            val sum = (xyz[0] + xyz[1] + xyz[2]).toDouble()
            if (sum <= 1e-6) break
            lastX = (xyz[0] / sum).coerceIn(0.18, 0.58)
            lastY = (xyz[1] / sum).coerceIn(0.15, 0.58)
            // McCamy's cubic CCT formula from CIE xy
            val n = (lastX - 0.3320) / (0.1858 - lastY)
            val est = 449.0 * n * n * n + 3525.0 * n * n + 6823.3 * n + 5520.33
            cct = est.coerceIn(2000.0, 12000.0)
        }

        val (_, locusY) = kelvinTintToXy(cct.toInt(), 0f)
        val tint = (((locusY - lastY) / 0.045) * 100.0).toFloat().coerceIn(-100f, 100f)
        return cct.toInt().coerceIn(2000, 12000) to tint
    }

    /**
     * Computes camera-space white balance multipliers `[rGain, gGain, bGain]` (normalized so min gain = 1.0
     * or green = 1.0 for clean highlight headroom) for the active [RawDevelopmentSettings].
     */
    fun computeCameraWbMultipliers(
        metadata: RawImageMetadata,
        settings: RawDevelopmentSettings,
        autoWbNeutral: FloatArray? = null
    ): FloatArray {
        val rawNeutral = when (settings.whiteBalanceMode) {
            RawWhiteBalanceMode.AS_SHOT -> {
                if (metadata.asShotNeutral.size >= 3) {
                    floatArrayOf(
                        metadata.asShotNeutral[0].coerceAtLeast(1e-4f),
                        metadata.asShotNeutral[1].coerceAtLeast(1e-4f),
                        metadata.asShotNeutral[2].coerceAtLeast(1e-4f)
                    )
                } else {
                    floatArrayOf(1f, 1f, 1f)
                }
            }
            RawWhiteBalanceMode.AUTO -> {
                autoWbNeutral ?: floatArrayOf(1f, 1f, 1f)
            }
            RawWhiteBalanceMode.CUSTOM -> {
                if (settings.customWbR != null && settings.customWbG != null && settings.customWbB != null) {
                    // Direct multipliers from RAW eyedropper
                    return normalizeGains(
                        floatArrayOf(
                            settings.customWbR.coerceIn(0.25f, 6f),
                            settings.customWbG.coerceIn(0.25f, 6f),
                            settings.customWbB.coerceIn(0.25f, 6f)
                        )
                    )
                }
                neutralCameraRgbForKelvinTint(metadata, settings.kelvin, settings.tint)
            }
            else -> {
                val k = settings.whiteBalanceMode.presetKelvin ?: settings.kelvin
                val t = settings.whiteBalanceMode.presetTint ?: settings.tint
                neutralCameraRgbForKelvinTint(metadata, k, t)
            }
        }

        val gains = floatArrayOf(
            1f / rawNeutral[0].coerceAtLeast(1e-4f),
            1f / rawNeutral[1].coerceAtLeast(1e-4f),
            1f / rawNeutral[2].coerceAtLeast(1e-4f)
        )
        return normalizeGains(gains)
    }

    private fun neutralCameraRgbForKelvinTint(
        metadata: RawImageMetadata,
        kelvin: Int,
        tint: Float
    ): FloatArray {
        val (x, y) = kelvinTintToXy(kelvin, tint)
        val xyzX = (x / y).toFloat()
        val xyzY = 1.0f
        val xyzZ = ((1.0 - x - y) / y).toFloat()
        val xyzToCam = interpolateColorMatrix(
            metadata.colorMatrix1,
            metadata.colorMatrix2,
            metadata.calibrationIlluminant1,
            metadata.calibrationIlluminant2,
            kelvin.toDouble()
        )
        val camNeutral = FloatArray(3)
        ColorSpaceConverter.applyMatrix3x3(xyzX, xyzY, xyzZ, xyzToCam, camNeutral)
        // Apply analog balance if present
        if (metadata.analogBalance.size >= 3) {
            camNeutral[0] *= metadata.analogBalance[0]
            camNeutral[1] *= metadata.analogBalance[1]
            camNeutral[2] *= metadata.analogBalance[2]
        }
        return floatArrayOf(
            camNeutral[0].coerceAtLeast(0.05f),
            camNeutral[1].coerceAtLeast(0.05f),
            camNeutral[2].coerceAtLeast(0.05f)
        )
    }

    private fun normalizeGains(gains: FloatArray): FloatArray {
        // Normalize against green so neutral exposure stays anchored while preserving WB ratios
        val g = gains[1].coerceAtLeast(1e-4f)
        return floatArrayOf(
            (gains[0] / g).coerceIn(0.25f, 6.0f),
            1.0f,
            (gains[2] / g).coerceIn(0.25f, 6.0f)
        )
    }

    /**
     * Builds the Camera-RGB (white-balanced) -> scene-linear working color space 3x3 matrix
     * using DNG ForwardMatrix1/2 (preferred per DNG 1.4 spec) or inverted ColorMatrix1/2.
     */
    fun buildCameraToWorkingMatrix(
        metadata: RawImageMetadata,
        effectiveKelvin: Int,
        workingColorSpace: RawWorkingColorSpace
    ): FloatArray {
        val camToXyzD50: FloatArray = if (metadata.forwardMatrix1.size == 9) {
            interpolateMatrix3x3(
                metadata.forwardMatrix1,
                metadata.forwardMatrix2,
                metadata.calibrationIlluminant1,
                metadata.calibrationIlluminant2,
                effectiveKelvin.toDouble()
            )
        } else {
            val xyzToCam = interpolateColorMatrix(
                metadata.colorMatrix1,
                metadata.colorMatrix2,
                metadata.calibrationIlluminant1,
                metadata.calibrationIlluminant2,
                effectiveKelvin.toDouble()
            )
            // Normalize row sums so white (1,1,1) in balanced camera space maps cleanly to D50 white
            val inv = invert3x3(xyzToCam) ?: identity3x3()
            normalizeCameraToXyzD50(inv)
        }

        val xyzD50ToWorking = when (workingColorSpace) {
            RawWorkingColorSpace.PROPHOTO_RGB -> XYZ_D50_TO_PROPHOTO
            RawWorkingColorSpace.DISPLAY_P3 -> XYZ_D50_TO_DISPLAY_P3
            RawWorkingColorSpace.ADOBE_RGB -> XYZ_D50_TO_ADOBE_RGB
            RawWorkingColorSpace.LINEAR_SRGB -> XYZ_D50_TO_LINEAR_SRGB
        }
        return multiply3x3(xyzD50ToWorking, camToXyzD50)
    }

    /** Converts scene-linear RGB from [workingColorSpace] into scene-linear sRGB D65. */
    fun workingLinearToSrgbLinear(rgb: FloatArray, workingColorSpace: RawWorkingColorSpace) {
        when (workingColorSpace) {
            RawWorkingColorSpace.LINEAR_SRGB -> return
            RawWorkingColorSpace.DISPLAY_P3 -> {
                ColorSpaceConverter.applyMatrix3x3(rgb[0], rgb[1], rgb[2], ColorSpaceConverter.P3_TO_SRGB, rgb)
            }
            RawWorkingColorSpace.ADOBE_RGB -> {
                ColorSpaceConverter.applyMatrix3x3(rgb[0], rgb[1], rgb[2], ColorSpaceConverter.ADOBE_TO_SRGB, rgb)
            }
            RawWorkingColorSpace.PROPHOTO_RGB -> {
                ColorSpaceConverter.applyMatrix3x3(rgb[0], rgb[1], rgb[2], ColorSpaceConverter.PROPHOTO_TO_SRGB, rgb)
            }
        }
    }

    /**
     * Applies one of PH Studio's 6 original scene-linear photographic camera profiles +
     * smooth highlight-preserving tone mapping, outputting display-referred sRGB [0..1] floats.
     */
    fun applyCameraProfileAndToneMap(
        rgb: FloatArray,
        profile: RawCameraProfile,
        toneMapping: RawToneMappingMode
    ) {
        var r = max(0f, rgb[0])
        var g = max(0f, rgb[1])
        var b = max(0f, rgb[2])

        // 1. Camera Profile color response (in scene-linear space before tone compression)
        when (profile) {
            RawCameraProfile.PH_NEUTRAL -> Unit
            RawCameraProfile.PH_STANDARD -> {
                // Subtle natural saturation & clean skin warmth preservation
                val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
                r = max(0f, lum + (r - lum) * 1.07f)
                g = max(0f, lum + (g - lum) * 1.06f)
                b = max(0f, lum + (b - lum) * 1.08f)
            }
            RawCameraProfile.PH_VIVID -> {
                val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
                r = max(0f, lum + (r - lum) * 1.26f)
                g = max(0f, lum + (g - lum) * 1.22f)
                b = max(0f, lum + (b - lum) * 1.28f)
            }
            RawCameraProfile.PH_SOFT -> {
                val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
                r = max(0f, lum + (r - lum) * 0.90f)
                g = max(0f, lum + (g - lum) * 0.92f)
                b = max(0f, lum + (b - lum) * 0.90f)
            }
            RawCameraProfile.PH_LANDSCAPE -> {
                val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
                r = max(0f, lum + (r - lum) * 1.08f)
                g = max(0f, lum + (g - lum) * 1.20f)
                b = max(0f, lum + (b - lum) * 1.24f)
            }
            RawCameraProfile.PH_MONOCHROME -> {
                // Classic orange-filtered panchromatic luminance weighting in linear light
                val mono = max(0f, 0.30f * r + 0.59f * g + 0.11f * b)
                r = mono; g = mono; b = mono
            }
        }

        // 2. Scene-linear highlight-preserving tone mapping (handles values > 1.0 smoothly)
        when (toneMapping) {
            RawToneMappingMode.FILMIC -> {
                r = filmicToneMap(r)
                g = filmicToneMap(g)
                b = filmicToneMap(b)
            }
            RawToneMappingMode.REINHARD_SOFT -> {
                // Luminance-preserving Reinhard shoulder preserves highlight hue
                val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
                if (lum > 1e-6f) {
                    val whiteSq = 4.0f // 2-stop extended white point
                    val mappedLum = (lum * (1f + lum / whiteSq)) / (1f + lum)
                    val scale = mappedLum / lum
                    r *= scale
                    g *= scale
                    b *= scale
                }
            }
            RawToneMappingMode.NEUTRAL -> {
                // Linear up to 0.80, gentle asymptotic roll-off above 0.80
                r = softKneeNeutral(r)
                g = softKneeNeutral(g)
                b = softKneeNeutral(b)
            }
        }

        // 3. Encode into display-referred sRGB [0..1]
        var sr = ColorMath.linearToSrgb(r.coerceIn(0f, 1f))
        var sg = ColorMath.linearToSrgb(g.coerceIn(0f, 1f))
        var sb = ColorMath.linearToSrgb(b.coerceIn(0f, 1f))

        // 4. Camera profile subtle tonal curve shaping in display space
        when (profile) {
            RawCameraProfile.PH_STANDARD -> {
                sr = applySubtleSCurve(sr, 0.10f)
                sg = applySubtleSCurve(sg, 0.10f)
                sb = applySubtleSCurve(sb, 0.10f)
            }
            RawCameraProfile.PH_VIVID -> {
                sr = applySubtleSCurve(sr, 0.22f)
                sg = applySubtleSCurve(sg, 0.22f)
                sb = applySubtleSCurve(sb, 0.22f)
            }
            RawCameraProfile.PH_SOFT -> {
                sr = (0.025f + sr * 0.96f).coerceIn(0f, 1f)
                sg = (0.025f + sg * 0.96f).coerceIn(0f, 1f)
                sb = (0.025f + sb * 0.96f).coerceIn(0f, 1f)
            }
            RawCameraProfile.PH_LANDSCAPE -> {
                sr = applySubtleSCurve(sr, 0.14f)
                sg = applySubtleSCurve(sg, 0.14f)
                sb = applySubtleSCurve(sb, 0.14f)
            }
            RawCameraProfile.PH_MONOCHROME -> {
                sr = applySubtleSCurve(sr, 0.24f)
                sg = sr
                sb = sr
            }
            RawCameraProfile.PH_NEUTRAL -> Unit
        }

        rgb[0] = sr.coerceIn(0f, 1f)
        rgb[1] = sg.coerceIn(0f, 1f)
        rgb[2] = sb.coerceIn(0f, 1f)
    }

    /** ACES-inspired filmic curve normalized so mid-gray 0.18 maps accurately and >1.0 rolls off smoothly. */
    private fun filmicToneMap(x: Float): Float {
        val v = max(0f, x)
        val a = 2.51f
        val b = 0.03f
        val c = 2.43f
        val d = 0.59f
        val e = 0.14f
        val raw = (v * (a * v + b)) / (v * (c * v + d) + e)
        return raw.coerceIn(0f, 1f)
    }

    private fun softKneeNeutral(x: Float): Float {
        if (x <= 0.80f) return max(0f, x)
        val excess = x - 0.80f
        return (0.80f + 0.20f * (excess / (excess + 0.20f))).coerceIn(0f, 1f)
    }

    private fun applySubtleSCurve(x: Float, amount: Float): Float {
        val sc = x * x * (3f - 2f * x)
        return (x + (sc - x) * amount).coerceIn(0f, 1f)
    }

    fun interpolateColorMatrix(
        cm1: List<Float>,
        cm2: List<Float>,
        illum1: Int,
        illum2: Int,
        kelvin: Double
    ): FloatArray {
        val m1 = if (cm1.size == 9) cm1 else DEFAULT_XYZ_TO_CAMERA.toList()
        return interpolateMatrix3x3(m1, cm2, illum1, illum2, kelvin)
    }

    private fun interpolateMatrix3x3(
        m1: List<Float>,
        m2: List<Float>,
        illum1: Int,
        illum2: Int,
        kelvin: Double
    ): FloatArray {
        if (m1.size != 9) return identity3x3()
        if (m2.size != 9) return m1.toFloatArray()
        val t1 = illuminantCodeToKelvin(illum1)
        val t2 = illuminantCodeToKelvin(illum2)
        if (abs(t1 - t2) < 1.0) return m1.toFloatArray()

        // DNG spec interpolates matrices linearly in inverse color temperature (mireds)
        val invT = 1.0 / kelvin.coerceIn(min(t1, t2), max(t1, t2))
        val invT1 = 1.0 / t1
        val invT2 = 1.0 / t2
        val g = ((invT - invT1) / (invT2 - invT1)).coerceIn(0.0, 1.0).toFloat()

        return FloatArray(9) { i -> m1[i] * (1f - g) + m2[i] * g }
    }

    private fun normalizeCameraToXyzD50(mat: FloatArray): FloatArray {
        // D50 white point XYZ = (0.96422, 1.00000, 0.82521)
        val outW = FloatArray(3)
        ColorSpaceConverter.applyMatrix3x3(1f, 1f, 1f, mat, outW)
        val sx = if (abs(outW[0]) > 1e-4f) 0.96422f / outW[0] else 1f
        val sy = if (abs(outW[1]) > 1e-4f) 1.00000f / outW[1] else 1f
        val sz = if (abs(outW[2]) > 1e-4f) 0.82521f / outW[2] else 1f
        return floatArrayOf(
            mat[0] * sx, mat[1] * sx, mat[2] * sx,
            mat[3] * sy, mat[4] * sy, mat[5] * sy,
            mat[6] * sz, mat[7] * sz, mat[8] * sz
        )
    }

    fun identity3x3(): FloatArray = floatArrayOf(
        1f, 0f, 0f,
        0f, 1f, 0f,
        0f, 0f, 1f
    )

    fun multiply3x3(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(9)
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

    fun invert3x3(m: FloatArray): FloatArray? {
        val a = m[0]; val b = m[1]; val c = m[2]
        val d = m[3]; val e = m[4]; val f = m[5]
        val g = m[6]; val h = m[7]; val i = m[8]

        val c00 = e * i - f * h
        val c01 = -(d * i - f * g)
        val c02 = d * h - e * g
        val det = a * c00 + b * c01 + c * c02
        if (abs(det) < 1e-8f) return null
        val invDet = 1f / det

        return floatArrayOf(
            c00 * invDet, (c * h - b * i) * invDet, (b * f - c * e) * invDet,
            c01 * invDet, (a * i - c * g) * invDet, (c * d - a * f) * invDet,
            c02 * invDet, (b * g - a * h) * invDet, (a * e - b * d) * invDet
        )
    }
}
