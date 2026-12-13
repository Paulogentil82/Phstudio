package com.example.lut

import com.example.domain.model.ColorProfile
import com.example.imageprocessing.ColorMath
import kotlin.math.pow

/**
 * Float-precision color space conversions between PH Studio's working space (sRGB D65)
 * and supported photographic / LUT color spaces:
 *
 * - [ColorProfile.SRGB]: Identity (IEC 61966-2-1 transfer, sRGB/Rec.709 primaries).
 * - [ColorProfile.REC_709]: Same D65 primaries as sRGB; converts transfer function between
 *   IEC 61966-2-1 sRGB and ITU-R BT.709 OETF/EOTF.
 * - [ColorProfile.LINEAR_RGB]: Linear light (gamma 1.0) with sRGB/Rec.709 D65 primaries.
 * - [ColorProfile.DISPLAY_P3]: sRGB transfer function with DCI-P3 D65 primaries, converted
 *   through linear light via standard 3x3 sRGB <-> Display P3 D65 matrices.
 * - [ColorProfile.ADOBE_RGB]: Gamma 2.19921875 (~2.2) with Adobe RGB (1998) D65 primaries,
 *   converted through linear light via standard 3x3 sRGB <-> Adobe RGB D65 matrices.
 *
 * Gamut mapping decision: Out-of-gamut components produced when mapping wider spaces (Display P3,
 * Adobe RGB) back into working sRGB are clamped smoothly into [0, 1] after linear-light matrix
 * transform. Unsupported profiles ([ColorProfile.LOG_UNSUPPORTED], [ColorProfile.FUTURE_RAW],
 * [ColorProfile.FUTURE_HDR]) are never silently faked as Log/HDR transforms — callers must warn
 * the user and treat them as pass-through sRGB when explicitly previewed.
 */
object ColorSpaceConverter {

    // Linear sRGB -> Linear Display P3 (D65)
    private val SRGB_TO_P3 = floatArrayOf(
        0.8224621f, 0.1775380f, 0.0000000f,
        0.0331942f, 0.9668058f, 0.0000000f,
        0.0170826f, 0.0723974f, 0.9105199f
    )

    // Linear Display P3 -> Linear sRGB (D65)
    private val P3_TO_SRGB = floatArrayOf(
        1.2249401f, -0.2249402f, 0.0000000f,
        -0.0420569f, 1.0420570f, 0.0000000f,
        -0.0196376f, -0.0786361f, 1.0982736f
    )

    // Linear sRGB -> Linear Adobe RGB 1998 (D65)
    private val SRGB_TO_ADOBE = floatArrayOf(
        0.7151687f, 0.2848313f, 0.0000000f,
        0.0000000f, 1.0000000f, 0.0000000f,
        0.0000000f, 0.0411697f, 0.9588303f
    )

    // Linear Adobe RGB 1998 -> Linear sRGB (D65)
    private val ADOBE_TO_SRGB = floatArrayOf(
        1.3982832f, -0.3982832f, 0.0000000f,
        0.0000000f, 1.0000000f, 0.0000000f,
        0.0000000f, -0.0429375f, 1.0429375f
    )

    private const val ADOBE_GAMMA = 2.19921875f
    private const val INV_ADOBE_GAMMA = 1f / ADOBE_GAMMA

    /** Converts working sRGB [rgb] in-place into [target] profile encoding. */
    fun srgbToProfile(rgb: FloatArray, target: ColorProfile) {
        when (target) {
            ColorProfile.SRGB,
            ColorProfile.LOG_UNSUPPORTED,
            ColorProfile.FUTURE_RAW,
            ColorProfile.FUTURE_HDR -> return

            ColorProfile.LINEAR_RGB -> {
                rgb[0] = ColorMath.srgbToLinear(rgb[0])
                rgb[1] = ColorMath.srgbToLinear(rgb[1])
                rgb[2] = ColorMath.srgbToLinear(rgb[2])
            }

            ColorProfile.REC_709 -> {
                rgb[0] = linearToRec709(ColorMath.srgbToLinear(rgb[0]))
                rgb[1] = linearToRec709(ColorMath.srgbToLinear(rgb[1]))
                rgb[2] = linearToRec709(ColorMath.srgbToLinear(rgb[2]))
            }

            ColorProfile.DISPLAY_P3 -> {
                val lr = ColorMath.srgbToLinear(rgb[0])
                val lg = ColorMath.srgbToLinear(rgb[1])
                val lb = ColorMath.srgbToLinear(rgb[2])
                applyMatrix3x3(lr, lg, lb, SRGB_TO_P3, rgb)
                rgb[0] = ColorMath.linearToSrgb(rgb[0].coerceIn(0f, 1f))
                rgb[1] = ColorMath.linearToSrgb(rgb[1].coerceIn(0f, 1f))
                rgb[2] = ColorMath.linearToSrgb(rgb[2].coerceIn(0f, 1f))
            }

            ColorProfile.ADOBE_RGB -> {
                val lr = ColorMath.srgbToLinear(rgb[0])
                val lg = ColorMath.srgbToLinear(rgb[1])
                val lb = ColorMath.srgbToLinear(rgb[2])
                applyMatrix3x3(lr, lg, lb, SRGB_TO_ADOBE, rgb)
                rgb[0] = rgb[0].coerceIn(0f, 1f).pow(INV_ADOBE_GAMMA)
                rgb[1] = rgb[1].coerceIn(0f, 1f).pow(INV_ADOBE_GAMMA)
                rgb[2] = rgb[2].coerceIn(0f, 1f).pow(INV_ADOBE_GAMMA)
            }
        }
    }

    /** Converts [source] profile encoding [rgb] in-place back into working sRGB [0, 1]. */
    fun profileToSrgb(rgb: FloatArray, source: ColorProfile) {
        when (source) {
            ColorProfile.SRGB,
            ColorProfile.LOG_UNSUPPORTED,
            ColorProfile.FUTURE_RAW,
            ColorProfile.FUTURE_HDR -> {
                rgb[0] = rgb[0].coerceIn(0f, 1f)
                rgb[1] = rgb[1].coerceIn(0f, 1f)
                rgb[2] = rgb[2].coerceIn(0f, 1f)
            }

            ColorProfile.LINEAR_RGB -> {
                rgb[0] = ColorMath.linearToSrgb(rgb[0])
                rgb[1] = ColorMath.linearToSrgb(rgb[1])
                rgb[2] = ColorMath.linearToSrgb(rgb[2])
            }

            ColorProfile.REC_709 -> {
                rgb[0] = ColorMath.linearToSrgb(rec709ToLinear(rgb[0]))
                rgb[1] = ColorMath.linearToSrgb(rec709ToLinear(rgb[1]))
                rgb[2] = ColorMath.linearToSrgb(rec709ToLinear(rgb[2]))
            }

            ColorProfile.DISPLAY_P3 -> {
                val lr = ColorMath.srgbToLinear(rgb[0].coerceIn(0f, 1f))
                val lg = ColorMath.srgbToLinear(rgb[1].coerceIn(0f, 1f))
                val lb = ColorMath.srgbToLinear(rgb[2].coerceIn(0f, 1f))
                applyMatrix3x3(lr, lg, lb, P3_TO_SRGB, rgb)
                rgb[0] = ColorMath.linearToSrgb(rgb[0].coerceIn(0f, 1f))
                rgb[1] = ColorMath.linearToSrgb(rgb[1].coerceIn(0f, 1f))
                rgb[2] = ColorMath.linearToSrgb(rgb[2].coerceIn(0f, 1f))
            }

            ColorProfile.ADOBE_RGB -> {
                val lr = rgb[0].coerceIn(0f, 1f).pow(ADOBE_GAMMA)
                val lg = rgb[1].coerceIn(0f, 1f).pow(ADOBE_GAMMA)
                val lb = rgb[2].coerceIn(0f, 1f).pow(ADOBE_GAMMA)
                applyMatrix3x3(lr, lg, lb, ADOBE_TO_SRGB, rgb)
                rgb[0] = ColorMath.linearToSrgb(rgb[0].coerceIn(0f, 1f))
                rgb[1] = ColorMath.linearToSrgb(rgb[1].coerceIn(0f, 1f))
                rgb[2] = ColorMath.linearToSrgb(rgb[2].coerceIn(0f, 1f))
            }
        }
    }

    fun linearToRec709(linear: Float): Float {
        val c = linear.coerceIn(0f, 1f)
        return if (c < 0.018f) {
            4.5f * c
        } else {
            (1.099f * c.pow(0.45f) - 0.099f).coerceIn(0f, 1f)
        }
    }

    fun rec709ToLinear(v: Float): Float {
        val c = v.coerceIn(0f, 1f)
        return if (c < 0.081f) {
            c / 4.5f
        } else {
            ((c + 0.099f) / 1.099f).pow(1f / 0.45f).coerceIn(0f, 1f)
        }
    }

    private fun applyMatrix3x3(r: Float, g: Float, b: Float, m: FloatArray, out: FloatArray) {
        out[0] = m[0] * r + m[1] * g + m[2] * b
        out[1] = m[3] * r + m[4] * g + m[5] * b
        out[2] = m[6] * r + m[7] * g + m[8] * b
    }
}
