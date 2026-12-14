package com.example.optics

import com.example.domain.model.OpticalCorrectionStatus
import com.example.domain.model.OpticalDistortionModel
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class CameraProfile(
    val maker: String,
    val model: String,
    val mount: String,
    val cropFactor: Float = 1.0f
)

@JsonClass(generateAdapter = true)
data class DistortionCalibrationPoint(
    val focalMm: Float,
    val model: OpticalDistortionModel = OpticalDistortionModel.LENSFUN_PTLENS,
    val k1: Float = 0f, // a for ptlens, k1 for poly3/poly5/brown-conrady/division
    val k2: Float = 0f, // b for ptlens, k2 for poly5/brown-conrady/division
    val k3: Float = 0f, // c for ptlens, k3 for brown-conrady
    val p1: Float = 0f,
    val p2: Float = 0f
)

@JsonClass(generateAdapter = true)
data class TcaCalibrationPoint(
    val focalMm: Float,
    val vr0: Float = 1f,
    val vr1: Float = 0f,
    val vr2: Float = 0f,
    val vb0: Float = 1f,
    val vb1: Float = 0f,
    val vb2: Float = 0f
)

@JsonClass(generateAdapter = true)
data class VignetteCalibrationPoint(
    val focalMm: Float,
    val aperture: Float,
    val distanceMeters: Float = 1000f,
    val k1: Float = 0f,
    val k2: Float = 0f,
    val k3: Float = 0f
)

@JsonClass(generateAdapter = true)
data class LensProfile(
    val id: String,
    val name: String,
    val maker: String,
    val lensModel: String,
    val cameraMaker: String? = null,
    val cameraModel: String? = null,
    val mount: String = "Generic",
    val cropFactor: Float = 1.0f,
    val minFocalMm: Float = 0f,
    val maxFocalMm: Float = 0f,
    val opticalCenterX: Float = 0.5f,
    val opticalCenterY: Float = 0.5f,
    val calibrationWidthPx: Int? = null,
    val calibrationHeightPx: Int? = null,
    val calibrationCoordinateSystem: String = "lensfun_half_short_edge",
    val distortionPoints: List<DistortionCalibrationPoint> = emptyList(),
    val tcaPoints: List<TcaCalibrationPoint> = emptyList(),
    val vignettePoints: List<VignetteCalibrationPoint> = emptyList(),
    val sourceAttribution: String = "PH Studio",
    val license: String = "CC-BY-SA-3.0",
    val notes: String = "",
    val isBuiltIn: Boolean = false,
    val isApproximateCalibration: Boolean = false,
    val isFavorite: Boolean = false,
    val formatVersion: Int = 1,
    val checksumSha256: String = ""
)

data class InterpolatedOpticalCalibration(
    val distortionModel: OpticalDistortionModel,
    val k1: Float,
    val k2: Float,
    val k3: Float,
    val p1: Float,
    val p2: Float,
    val hasDistortion: Boolean,
    val vr0: Float,
    val vr1: Float,
    val vr2: Float,
    val vb0: Float,
    val vb1: Float,
    val vb2: Float,
    val hasTca: Boolean,
    val vigK1: Float,
    val vigK2: Float,
    val vigK3: Float,
    val hasVignette: Boolean
)

data class LensProfileMatchResult(
    val profile: LensProfile?,
    val confidence: Float, // 0..1
    val matchReasonPt: String,
    val interpolated: InterpolatedOpticalCalibration?,
    val recommendedStatus: OpticalCorrectionStatus,
    val isAmbiguous: Boolean = false,
    val candidateCount: Int = 0
)

enum class DngOpcodeSupportStatus(val labelPt: String) {
    NONE("Sem opcodes ópticos"),
    PENDING_SUPPORTED("Opcodes ópticos pendentes detectados"),
    LIKELY_APPLIED("Correção óptica aplicada no pipeline da câmera"),
    UNSUPPORTED_OPCODES("Opcodes DNG avançados não suportados detectados"),
    UNKNOWN("Status de opcodes desconhecido")
}

data class OpticalMetadataSummary(
    val cameraMake: String? = null,
    val cameraModel: String? = null,
    val lensMake: String? = null,
    val lensModel: String? = null,
    val focalLengthMm: Float? = null,
    val focalLength35mmEquiv: Float? = null,
    val apertureFNumber: Float? = null,
    val focusDistanceMeters: Float? = null,
    val cropFactor: Float? = null,
    val imageWidth: Int = 0,
    val imageHeight: Int = 0,
    val exifOrientation: Int = 1,
    val isRawDng: Boolean = false,
    val isComputationalRaw: Boolean = false,
    val isSmartphone: Boolean = false,
    val mimeType: String = "image/jpeg",
    val dngOpcodeIds: List<Int> = emptyList(),
    val dngOpcodeStatus: DngOpcodeSupportStatus = DngOpcodeSupportStatus.NONE,
    val initialCorrectionStatus: OpticalCorrectionStatus = OpticalCorrectionStatus.STATUS_UNKNOWN,
    val doubleCorrectionWarningPt: String? = null,
    val camera2CalibrationAvailableForThisPhoto: Boolean = false,
    val camera2CalibrationNotePt: String? = null
) {
    val displayCameraLabelPt: String
        get() = listOfNotNull(cameraMake?.takeIf { it.isNotBlank() }, cameraModel?.takeIf { it.isNotBlank() })
            .distinct()
            .joinToString(" ")
            .ifBlank { "Câmera não identificada" }

    val displayLensLabelPt: String
        get() = listOfNotNull(lensMake?.takeIf { it.isNotBlank() }, lensModel?.takeIf { it.isNotBlank() })
            .distinct()
            .joinToString(" ")
            .ifBlank {
                focalLengthMm?.let { String.format("%.1f mm", it) } ?: "Lente não identificada"
            }
}

class LensProfileValidationException(messagePt: String) : IllegalArgumentException(messagePt)
