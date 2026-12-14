package com.example.lut

import com.example.domain.model.ColorProfile
import com.example.domain.model.TransferFunction
import com.example.imageprocessing.ColorMath
import kotlin.math.pow

/**
 * Float-precision color space & transfer-function conversions between PH Studio's display-referred
 * sRGB D65 pipeline and supported photographic / LUT / RAW color spaces:
 *
 * - [ColorProfile.SRGB]: IEC 61966-2-1 transfer, sRGB/Rec.709 D65 primaries.
 * - [ColorProfile.REC_709]: sRGB/Rec.709 D65 primaries with ITU-R BT.709 OETF/EOTF.
 * - [ColorProfile.LINEAR_RGB]: Linear light (gamma 1.0) with sRGB/Rec.709 D65 primaries.
 * - [ColorProfile.DISPLAY_P3]: DCI-P3 D65 primaries with sRGB transfer (or explicit override).
 * - [ColorProfile.ADOBE_RGB]: Adobe RGB (1998) D65 primaries with gamma 2.19921875 (~2.2).
 * - [ColorProfile.PROPHOTO_RGB]: ROMM / ProPhoto RGB primaries (Bradford D50<->D65 adapted)
 *   with ISO 22028-2 gamma 1.8 transfer function.
 *
 * Independent input and output profiles/transfer functions are supported via
 * [srgbToProfile] and [profileToSrgb] so LUTs mapping between different input and output
 * encodings (e.g., Linear/P3/Rec.709 -> sRGB) are evaluated accurately.
 */
object ColorSpaceConverter {

    // Linear sRGB -> Linear Display P3 (D65)
    val SRGB_TO_P3 = floatArrayOf(
        0.8224621f, 0.1775380f, 0.0000000f,
        0.0331942f, 0.9668058f, 0.0000000f,
        0.0170826f, 0.0723974f, 0.9105199f
    )

    // Linear Display P3 -> Linear sRGB (D65)
    val P3_TO_SRGB = floatArrayOf(
        1.2249401f, -0.2249402f, 0.0000000f,
        -0.0420569f, 1.0420570f, 0.0000000f,
        -0.0196376f, -0.0786361f, 1.0982736f
    )

    // Linear sRGB -> Linear Adobe RGB 1998 (D65)
    val SRGB_TO_ADOBE = floatArrayOf(
        0.7151687f, 0.2848313f, 0.0000000f,
        0.0000000f, 1.0000000f, 0.0000000f,
        0.0000000f, 0.0411697f, 0.9588303f
    )

    // Linear Adobe RGB 1998 -> Linear sRGB (D65)
    val ADOBE_TO_SRGB = floatArrayOf(
        1.3982832f, -0.3982832f, 0.0000000f,
        0.0000000f, 1.0000000f, 0.0000000f,
        0.0000000f, -0.0429375f, 1.0429375f
    )

    // Linear sRGB (D65) -> Linear ProPhoto / ROMM RGB (D50, Bradford-adapted)
    val SRGB_TO_PROPHOTO = floatArrayOf(
        0.5293173f, 0.3300922f, 0.1405905f,
        0.0983682f, 0.8734648f, 0.0281670f,
        0.0168789f, 0.1176627f, 0.8654584f
    )

    // Linear ProPhoto / ROMM RGB (D50, Bradford-adapted) -> Linear sRGB (D65)
    val PROPHOTO_TO_SRGB = floatArrayOf(
        2.0341930f, -0.7274203f, -0.3067661f,
        -0.2288274f, 1.2317539f, -0.0029219f,
        -0.0085648f, -0.1532726f, 1.1618394f
    )

    private const val ADOBE_GAMMA = 2.19921875f
    private const val INV_ADOBE_GAMMA = 1f / ADOBE_GAMMA
    private const val PROPHOTO_GAMMA = 1.8f
    private const val INV_PROPHOTO_GAMMA = 1f / PROPHOTO_GAMMA

    /**
     * Converts working sRGB [rgb] in-place into [target] profile encoding, optionally overriding
     * the transfer function with [transferOverride].
     */
    fun srgbToProfile(
        rgb: FloatArray,
        target: ColorProfile,
        transferOverride: TransferFunction? = null
    ) {
        val transfer = transferOverride ?: target.defaultTransferFunction
        if (target == ColorProfile.SRGB && transfer == TransferFunction.SRGB) return
        if (!target.isSupportedForProcessing || !transfer.isSupportedForProcessing) return

        // 1. Decode working sRGB to linear sRGB D65
        var lr = ColorMath.srgbToLinear(rgb[0])
        var lg = ColorMath.srgbToLinear(rgb[1])
        var lb = ColorMath.srgbToLinear(rgb[2])

        // 2. Convert linear sRGB primaries -> target primaries
        when (target) {
            ColorProfile.DISPLAY_P3 -> {
                applyMatrix3x3(lr, lg, lb, SRGB_TO_P3, rgb)
                lr = rgb[0]; lg = rgb[1]; lb = rgb[2]
            }
            ColorProfile.ADOBE_RGB -> {
                applyMatrix3x3(lr, lg, lb, SRGB_TO_ADOBE, rgb)
                lr = rgb[0]; lg = rgb[1]; lb = rgb[2]
            }
            ColorProfile.PROPHOTO_RGB -> {
                applyMatrix3x3(lr, lg, lb, SRGB_TO_PROPHOTO, rgb)
                lr = rgb[0]; lg = rgb[1]; lb = rgb[2]
            }
            else -> Unit // sRGB / Rec.709 / Linear share sRGB D65 primaries
        }

        // 3. Apply target transfer function
        rgb[0] = encodeTransfer(lr, transfer)
        rgb[1] = encodeTransfer(lg, transfer)
        rgb[2] = encodeTransfer(lb, transfer)
    }

    /**
     * Converts [source] profile encoding [rgb] in-place back into working sRGB [0, 1],
     * optionally using an explicit [transferOverride].
     */
    fun profileToSrgb(
        rgb: FloatArray,
        source: ColorProfile,
        transferOverride: TransferFunction? = null
    ) {
        val transfer = transferOverride ?: source.defaultTransferFunction
        if (!source.isSupportedForProcessing || !transfer.isSupportedForProcessing) {
            rgb[0] = rgb[0].coerceIn(0f, 1f)
            rgb[1] = rgb[1].coerceIn(0f, 1f)
            rgb[2] = rgb[2].coerceIn(0f, 1f)
            return
        }
        if (source == ColorProfile.SRGB && transfer == TransferFunction.SRGB) {
            rgb[0] = rgb[0].coerceIn(0f, 1f)
            rgb[1] = rgb[1].coerceIn(0f, 1f)
            rgb[2] = rgb[2].coerceIn(0f, 1f)
            return
        }

        // 1. Decode source transfer function -> linear light in source primaries
        var lr = decodeTransfer(rgb[0], transfer)
        var lg = decodeTransfer(rgb[1], transfer)
        var lb = decodeTransfer(rgb[2], transfer)

        // 2. Convert source primaries -> linear sRGB D65
        when (source) {
            ColorProfile.DISPLAY_P3 -> {
                applyMatrix3x3(lr, lg, lb, P3_TO_SRGB, rgb)
                lr = rgb[0]; lg = rgb[1]; lb = rgb[2]
            }
            ColorProfile.ADOBE_RGB -> {
                applyMatrix3x3(lr, lg, lb, ADOBE_TO_SRGB, rgb)
                lr = rgb[0]; lg = rgb[1]; lb = rgb[2]
            }
            ColorProfile.PROPHOTO_RGB -> {
                applyMatrix3x3(lr, lg, lb, PROPHOTO_TO_SRGB, rgb)
                lr = rgb[0]; lg = rgb[1]; lb = rgb[2]
            }
            else -> Unit
        }

        // 3. Encode into working sRGB [0, 1]
        rgb[0] = ColorMath.linearToSrgb(lr.coerceIn(0f, 1f))
        rgb[1] = ColorMath.linearToSrgb(lg.coerceIn(0f, 1f))
        rgb[2] = ColorMath.linearToSrgb(lb.coerceIn(0f, 1f))
    }

    fun encodeTransfer(linear: Float, transfer: TransferFunction): Float {
        val c = linear.coerceIn(0f, 1f)
        return when (transfer) {
            TransferFunction.SRGB -> ColorMath.linearToSrgb(c)
            TransferFunction.BT_709 -> linearToRec709(c)
            TransferFunction.GAMMA_2_2 -> c.pow(INV_ADOBE_GAMMA)
            TransferFunction.GAMMA_1_8 -> linearToProPhoto(c)
            TransferFunction.LINEAR -> c
            TransferFunction.PQ_ST2084 -> com.example.hdr.ColorManagementEngine.linearRelativeToPq(linear.coerceAtLeast(0f).toDouble()).toFloat()
            TransferFunction.HLG -> com.example.hdr.ColorManagementEngine.linearRelativeToHlg(linear.coerceAtLeast(0f).toDouble()).toFloat()
            TransferFunction.LOG_UNSUPPORTED -> ColorMath.linearToSrgb(c)
        }
    }

    fun decodeTransfer(encoded: Float, transfer: TransferFunction): Float {
        val c = encoded.coerceIn(0f, 1f)
        return when (transfer) {
            TransferFunction.SRGB -> ColorMath.srgbToLinear(c)
            TransferFunction.BT_709 -> rec709ToLinear(c)
            TransferFunction.GAMMA_2_2 -> c.pow(ADOBE_GAMMA)
            TransferFunction.GAMMA_1_8 -> proPhotoToLinear(c)
            TransferFunction.LINEAR -> c
            TransferFunction.PQ_ST2084 -> com.example.hdr.ColorManagementEngine.pqToLinearRelative(c.toDouble()).toFloat()
            TransferFunction.HLG -> com.example.hdr.ColorManagementEngine.hlgToLinearRelative(c.toDouble()).toFloat()
            TransferFunction.LOG_UNSUPPORTED -> ColorMath.srgbToLinear(c)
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

    /** ISO 22028-2 ROMM / ProPhoto RGB OETF (gamma 1.8 with linear toe below 1/512). */
    fun linearToProPhoto(linear: Float): Float {
        val c = linear.coerceIn(0f, 1f)
        return if (c < 1f / 512f) {
            16f * c
        } else {
            c.pow(INV_PROPHOTO_GAMMA).coerceIn(0f, 1f)
        }
    }

    /** ISO 22028-2 ROMM / ProPhoto RGB EOTF. */
    fun proPhotoToLinear(v: Float): Float {
        val c = v.coerceIn(0f, 1f)
        return if (c < 16f / 512f) {
            c / 16f
        } else {
            c.pow(PROPHOTO_GAMMA).coerceIn(0f, 1f)
        }
    }

    fun applyMatrix3x3(r: Float, g: Float, b: Float, m: FloatArray, out: FloatArray) {
        out[0] = m[0] * r + m[1] * g + m[2] * b
        out[1] = m[3] * r + m[4] * g + m[5] * b
        out[2] = m[6] * r + m[7] * g + m[8] * b
    }
}
