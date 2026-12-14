package com.example.domain.model

import com.squareup.moshi.JsonClass
import kotlin.math.abs

/**
 * Supported mathematical lens distortion models in PH Studio 1.6.
 *
 * Coordinate normalization conventions:
 * - [BROWN_CONRADY] and [DIVISION]: normalized radial coordinates `(xn, yn)` centered at
 *   `(opticalCenterX, opticalCenterY)` and divided by half-diagonal `0.5 * sqrt(w^2 + h^2)`
 *   so `r = 1.0` at the image corners.
 * - [LENSFUN_POLY3], [LENSFUN_POLY5], [LENSFUN_PTLENS]: normalized radial coordinates divided
 *   by half-short-edge `0.5 * min(w, h)`, matching official Lensfun mathematical conventions.
 */
enum class OpticalDistortionModel(val labelPt: String) {
    BROWN_CONRADY("Brown-Conrady (k1, k2, k3, p1, p2)"),
    LENSFUN_POLY3("Lensfun Poly3 (k1)"),
    LENSFUN_POLY5("Lensfun Poly5 (k1, k2)"),
    LENSFUN_PTLENS("Lensfun PTLens (a, b, c)"),
    DIVISION("Modelo de Divisão (Fitzgibbon)")
}

/**
 * Explicit status model preventing accidental double optical correction on smartphone
 * photographs (JPEG/HEIC/Computational RAW/Expert RAW) and DNG files.
 */
enum class OpticalCorrectionStatus(val labelPt: String) {
    NOT_ANALYZED("Não analisado"),
    PROFILE_AVAILABLE("Perfil disponível"),
    LIKELY_ALREADY_CORRECTED("Provavelmente já corrigido pela câmera"),
    EXPLICITLY_CORRECTED("Corrigido explicitamente no arquivo"),
    STATUS_UNKNOWN("Status de correção desconhecido"),
    MANUAL_SELECTED("Correção manual selecionada")
}

/**
 * High-quality geometric resampling kernels selected by preview/export quality tier.
 */
enum class OpticalResamplingQuality(val labelPt: String) {
    BILINEAR_FAST("Bilinear (Prévia Rápida)"),
    BICUBIC_REFINED("Bicúbica Catmull-Rom (Refinada)"),
    LANCZOS_EXPORT("Lanczos-3 (Exportação Máxima)")
}

/**
 * Explicit coordinate spaces used across PH Studio's non-destructive imaging pipeline.
 */
enum class CoordinateSpace {
    ORIGINAL_SENSOR,
    RAW_ACTIVE_AREA,
    ORIENTED_ORIGINAL,
    CANONICAL_EDIT,
    OPTICALLY_CORRECTED,
    PERSPECTIVE_CORRECTED,
    CROPPED,
    DISPLAY_PREVIEW,
    EXPORT
}

@JsonClass(generateAdapter = true)
data class OpticalDistortionSettings(
    val model: OpticalDistortionModel = OpticalDistortionModel.BROWN_CONRADY,
    /** Manual barrel (<0) / pincushion (>0) slider in -100..+100. */
    val manualDistortion: Float = 0f,
    /** Profile/manual strength multiplier in 0..200% (100 = 1.0x). */
    val intensity: Float = 100f,
    val k1: Float = 0f,
    val k2: Float = 0f,
    val k3: Float = 0f,
    val p1: Float = 0f,
    val p2: Float = 0f,
    val opticalCenterX: Float = 0.5f, // 0.35..0.65
    val opticalCenterY: Float = 0.5f, // 0.35..0.65
    val scale: Float = 1.0f,          // 0.70..1.40
    val preserveBorders: Boolean = true,
    val autoCrop: Boolean = true
) {
    fun hasCoefficients(): Boolean =
        abs(manualDistortion) > 0.05f ||
            abs(k1) > 1e-5f || abs(k2) > 1e-5f || abs(k3) > 1e-5f ||
            abs(p1) > 1e-5f || abs(p2) > 1e-5f

    fun isNeutral(): Boolean =
        (!hasCoefficients() || intensity <= 0.05f) && abs(scale - 1.0f) < 0.001f
}

@JsonClass(generateAdapter = true)
data class ChromaticAberrationSettings(
    val enabled: Boolean = false,
    val autoMode: Boolean = false,
    /** Lateral Red/Cyan radial displacement adjustment (-100..+100). */
    val redCyan: Float = 0f,
    /** Lateral Blue/Yellow radial displacement adjustment (-100..+100). */
    val blueYellow: Float = 0f,
    /** Profile radial TCA coefficients (Lensfun linear/poly3 style) relative to green reference. */
    val vr0: Float = 1.0f,
    val vr1: Float = 0f,
    val vr2: Float = 0f,
    val vb0: Float = 1.0f,
    val vb1: Float = 0f,
    val vb2: Float = 0f,
    val intensity: Float = 100f, // 0..200%
    val autoConfidence: Float = 0f,
    val lowConfidenceWarning: Boolean = false
) {
    fun isNeutral(): Boolean =
        !enabled || intensity <= 0.05f || (
            abs(redCyan) < 0.05f && abs(blueYellow) < 0.05f &&
                abs(vr0 - 1.0f) < 1e-5f && abs(vr1) < 1e-5f && abs(vr2) < 1e-5f &&
                abs(vb0 - 1.0f) < 1e-5f && abs(vb1) < 1e-5f && abs(vb2) < 1e-5f
            )
}

@JsonClass(generateAdapter = true)
data class DefringeSettings(
    val enabled: Boolean = false,
    val purpleAmount: Float = 0f,     // 0..100
    val purpleHueMin: Float = 255f,   // degrees 210..310
    val purpleHueMax: Float = 325f,   // degrees 280..355
    val greenAmount: Float = 0f,      // 0..100
    val greenHueMin: Float = 85f,     // degrees 60..135
    val greenHueMax: Float = 155f,    // degrees 110..190
    val edgeSensitivity: Float = 65f, // 0..100
    val intensity: Float = 100f,      // 0..200%
    val sampledHueDegrees: Float? = null,
    val showAffectedOverlay: Boolean = false
) {
    fun isNeutral(): Boolean =
        !enabled || intensity <= 0.05f || (purpleAmount <= 0.05f && greenAmount <= 0.05f)
}

@JsonClass(generateAdapter = true)
data class OpticalVignetteSettings(
    val enabled: Boolean = false,
    /** Manual optical falloff compensation (-100..+100; positive lifts dark optical corners). */
    val amount: Float = 0f,
    val midpoint: Float = 50f,         // 0..100
    val intensity: Float = 100f,       // 0..200%
    val maxGainLinear: Float = 2.5f,   // 1.1..4.0 cap to prevent corner noise blowup
    val opticalCenterX: Float = 0.5f,
    val opticalCenterY: Float = 0.5f,
    /** Lensfun `pa` polynomial coefficients: gain = 1 / (1 + k1*r^2 + k2*r^4 + k3*r^6). */
    val k1: Float = 0f,
    val k2: Float = 0f,
    val k3: Float = 0f
) {
    fun isNeutral(): Boolean =
        !enabled || intensity <= 0.05f || (
            abs(amount) < 0.05f && abs(k1) < 1e-5f && abs(k2) < 1e-5f && abs(k3) < 1e-5f
            )
}

@JsonClass(generateAdapter = true)
data class OpticalCorrectionSettings(
    val enabled: Boolean = false,
    val useProfileCorrection: Boolean = false,
    val selectedProfileId: String? = null,
    val selectedProfileName: String? = null,
    val selectedProfileVersion: Int = 1,
    val selectedProfileChecksum: String? = null,
    val correctionStatus: OpticalCorrectionStatus = OpticalCorrectionStatus.NOT_ANALYZED,
    val distortion: OpticalDistortionSettings = OpticalDistortionSettings(),
    val chromaticAberration: ChromaticAberrationSettings = ChromaticAberrationSettings(),
    val defringe: DefringeSettings = DefringeSettings(),
    val vignette: OpticalVignetteSettings = OpticalVignetteSettings()
) {
    fun isNeutral(): Boolean =
        !enabled || (
            distortion.isNeutral() &&
                chromaticAberration.isNeutral() &&
                defringe.isNeutral() &&
                vignette.isNeutral()
            )

    fun hasGeometricWarp(): Boolean =
        enabled && (!distortion.isNeutral() || !chromaticAberration.isNeutral())

    fun hasPreToneOpticalPass(): Boolean =
        enabled && (!vignette.isNeutral() || !defringe.isNeutral())
}

enum class GuideLineOrientation(val labelPt: String) {
    VERTICAL("Vertical"),
    HORIZONTAL("Horizontal")
}

@JsonClass(generateAdapter = true)
data class GeometryGuideLine(
    val id: String,
    val x1: Float, // 0..1 normalized canonical/oriented space
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val orientation: GuideLineOrientation
)

/**
 * Thrown during strict export or project validation when a referenced custom lens profile
 * has been removed or modified so saved projects never silently change appearance.
 */
class MissingLensProfileException(val profileId: String) : IllegalStateException(
    "Perfil de lente ausente ($profileId). Reimporte o perfil ou selecione outro na aba Óptica antes de exportar."
)
