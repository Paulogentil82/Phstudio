package com.example.optics

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.example.domain.model.OpticalCorrectionStatus
import com.example.raw.RawImageMetadata
import kotlin.math.abs

/**
 * Extracts camera, lens, EXIF, RAW/DNG optical opcode metadata, and (strictly when the photo
 * originates from this exact device & physical lens) Android Camera2 optical calibration data.
 *
 * Implements mandatory **Double-Correction Prevention** (Section 12):
 * - Smartphone JPEGs/HEICs (Samsung Galaxy S25/S24/Ultra, Google Pixel, iPhone, Xiaomi, etc.)
 *   are marked [OpticalCorrectionStatus.LIKELY_ALREADY_CORRECTED] because mobile ISPs apply
 *   distortion and vignetting correction during capture.
 * - Computational RAW / Samsung Expert RAW DNG files are inspected carefully and flagged when
 *   optical correction status is already baked in or ambiguous.
 * - DNG Optical Opcodes (`WarpRectilinear = 1`, `WarpFisheye = 2`, `FixVignetteRadial = 3`,
 *   `GainMap = 9`) are inspected and classified transparently.
 */
object OpticalMetadataAnalyzer {

    // Official Adobe DNG 1.4+ Optical Opcode IDs
    const val DNG_OPCODE_WARP_RECTILINEAR = 1
    const val DNG_OPCODE_WARP_FISHEYE = 2
    const val DNG_OPCODE_FIX_VIGNETTE_RADIAL = 3
    const val DNG_OPCODE_GAIN_MAP = 9

    private val SMARTPHONE_MAKERS = setOf(
        "samsung", "google", "apple", "xiaomi", "redmi", "poco", "oneplus",
        "oppo", "vivo", "realme", "motorola", "huawei", "honor", "asus", "nothing"
    )

    fun analyzePhoto(
        context: Context,
        uri: Uri,
        mimeType: String,
        width: Int,
        height: Int,
        rawMetadata: RawImageMetadata? = null
    ): OpticalMetadataSummary {
        var make = rawMetadata?.make
        var model = rawMetadata?.model
        var lensMake: String? = rawMetadata?.lensMake
        var lensModel = rawMetadata?.lensModel
        var focalMm = rawMetadata?.focalLengthMm?.toFloat()
        var focal35: Float? = rawMetadata?.focalLength35mm?.toFloat()
        var aperture = rawMetadata?.fNumber?.toFloat()
        var focusDist: Float? = null
        var orientation = rawMetadata?.orientation ?: ExifInterface.ORIENTATION_NORMAL

        // Extract standard EXIF tags for JPEG/HEIC/PNG/DNG when accessible
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                if (make.isNullOrBlank()) make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim()
                if (model.isNullOrBlank()) model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()
                if (lensMake.isNullOrBlank()) lensMake = exif.getAttribute(ExifInterface.TAG_LENS_MAKE)?.trim()
                if (lensModel.isNullOrBlank()) lensModel = exif.getAttribute(ExifInterface.TAG_LENS_MODEL)?.trim()
                if (focalMm == null) {
                    val f = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, -1.0)
                    if (f > 0.0) focalMm = f.toFloat()
                }
                if (focal35 == null) {
                    val f35 = exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, -1)
                    if (f35 > 0) focal35 = f35.toFloat()
                }
                if (aperture == null) {
                    val ap = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, -1.0)
                    if (ap > 0.0) aperture = ap.toFloat()
                }
                val sd = exif.getAttributeDouble(ExifInterface.TAG_SUBJECT_DISTANCE, -1.0)
                if (sd > 0.0 && sd.isFinite()) focusDist = sd.toFloat()
                val exOrient = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, -1)
                if (exOrient > 0) orientation = exOrient
            }
        }

        val isRaw = rawMetadata != null
        val isComputationalRaw = rawMetadata?.isMultiFrameComputational == true ||
            (rawMetadata?.isLinearDng == true && isSmartphoneMaker(make, model))
        val isSmartphone = isSmartphoneMaker(make, model)
        val cropFactor = if (focalMm != null && focal35 != null && focalMm!! > 0.5f && focal35!! > focalMm!!) {
            (focal35!! / focalMm!!).coerceIn(0.7f, 12f)
        } else null

        val opcodeIds = rawMetadata?.opticalOpcodeIds.orEmpty()
        val opcodeStatus = classifyDngOpcodes(isRaw, isComputationalRaw, opcodeIds)

        val (status, warning) = determineDoubleCorrectionStatus(
            isRaw = isRaw,
            isComputationalRaw = isComputationalRaw,
            isSmartphone = isSmartphone,
            mimeType = mimeType,
            opcodeStatus = opcodeStatus
        )

        val (cam2Avail, cam2Note) = inspectLocalCamera2CalibrationIfExactMatch(
            context = context,
            photoMake = make,
            photoModel = model,
            photoFocalMm = focalMm,
            isRaw = isRaw
        )

        return OpticalMetadataSummary(
            cameraMake = make,
            cameraModel = model,
            lensMake = lensMake,
            lensModel = lensModel,
            focalLengthMm = focalMm,
            focalLength35mmEquiv = focal35,
            apertureFNumber = aperture,
            focusDistanceMeters = focusDist,
            cropFactor = cropFactor,
            imageWidth = width,
            imageHeight = height,
            exifOrientation = orientation,
            isRawDng = isRaw,
            isComputationalRaw = isComputationalRaw,
            isSmartphone = isSmartphone,
            mimeType = mimeType,
            dngOpcodeIds = opcodeIds,
            dngOpcodeStatus = opcodeStatus,
            initialCorrectionStatus = status,
            doubleCorrectionWarningPt = warning,
            camera2CalibrationAvailableForThisPhoto = cam2Avail,
            camera2CalibrationNotePt = cam2Note
        )
    }

    /**
     * Pure metadata analysis overload (no Android Context required — ideal for JVM/Robolectric tests).
     */
    fun analyzeFromRawMetadata(
        cameraMake: String?,
        cameraModel: String?,
        lensMake: String?,
        lensModel: String?,
        focalLengthMm: Float?,
        focalLength35mmEquiv: Float?,
        apertureFNumber: Float?,
        width: Int,
        height: Int,
        mimeType: String = "image/jpeg",
        isRawDng: Boolean = false,
        isComputationalRaw: Boolean = false,
        dngOpcodeIds: List<Int> = emptyList()
    ): OpticalMetadataSummary {
        val isSmartphone = isSmartphoneMaker(cameraMake, cameraModel)
        val opcodeStatus = classifyDngOpcodes(isRawDng, isComputationalRaw, dngOpcodeIds)
        val (status, warning) = determineDoubleCorrectionStatus(
            isRaw = isRawDng,
            isComputationalRaw = isComputationalRaw,
            isSmartphone = isSmartphone,
            mimeType = mimeType,
            opcodeStatus = opcodeStatus
        )
        val cropFactor = if (focalLengthMm != null && focalLength35mmEquiv != null && focalLengthMm > 0.5f && focalLength35mmEquiv > focalLengthMm) {
            (focalLength35mmEquiv / focalLengthMm).coerceIn(0.7f, 12f)
        } else null

        return OpticalMetadataSummary(
            cameraMake = cameraMake,
            cameraModel = cameraModel,
            lensMake = lensMake,
            lensModel = lensModel,
            focalLengthMm = focalLengthMm,
            focalLength35mmEquiv = focalLength35mmEquiv,
            apertureFNumber = apertureFNumber,
            cropFactor = cropFactor,
            imageWidth = width,
            imageHeight = height,
            isRawDng = isRawDng,
            isComputationalRaw = isComputationalRaw,
            isSmartphone = isSmartphone,
            mimeType = mimeType,
            dngOpcodeIds = dngOpcodeIds,
            dngOpcodeStatus = opcodeStatus,
            initialCorrectionStatus = status,
            doubleCorrectionWarningPt = warning
        )
    }

    private fun isSmartphoneMaker(make: String?, model: String?): Boolean {
        val m = (make ?: "").lowercase()
        val mod = (model ?: "").lowercase()
        if (SMARTPHONE_MAKERS.any { m.contains(it) }) return true
        if (mod.startsWith("sm-s9") || mod.startsWith("sm-g9") || mod.contains("galaxy") ||
            mod.contains("pixel") || mod.contains("iphone")
        ) return true
        return false
    }

    private fun classifyDngOpcodes(
        isRaw: Boolean,
        isComputationalRaw: Boolean,
        opcodeIds: List<Int>
    ): DngOpcodeSupportStatus {
        if (!isRaw) return DngOpcodeSupportStatus.NONE
        if (opcodeIds.isEmpty()) {
            return if (isComputationalRaw) DngOpcodeSupportStatus.LIKELY_APPLIED else DngOpcodeSupportStatus.NONE
        }
        val knownSupported = setOf(DNG_OPCODE_WARP_RECTILINEAR, DNG_OPCODE_FIX_VIGNETTE_RADIAL)
        val hasUnsupported = opcodeIds.any { it !in knownSupported && it != DNG_OPCODE_GAIN_MAP }
        return when {
            hasUnsupported -> DngOpcodeSupportStatus.UNSUPPORTED_OPCODES
            opcodeIds.any { it in knownSupported } -> DngOpcodeSupportStatus.PENDING_SUPPORTED
            else -> DngOpcodeSupportStatus.UNKNOWN
        }
    }

    private fun determineDoubleCorrectionStatus(
        isRaw: Boolean,
        isComputationalRaw: Boolean,
        isSmartphone: Boolean,
        mimeType: String,
        opcodeStatus: DngOpcodeSupportStatus
    ): Pair<OpticalCorrectionStatus, String?> {
        val lowerMime = mimeType.lowercase()
        val isJpegOrHeic = lowerMime.contains("jpeg") || lowerMime.contains("jpg") ||
            lowerMime.contains("heic") || lowerMime.contains("heif")

        return when {
            isSmartphone && isJpegOrHeic ->
                OpticalCorrectionStatus.LIKELY_ALREADY_CORRECTED to
                    "Foto JPEG/HEIC de smartphone provavelmente já recebeu correção óptica do ISP da câmera. Ative manualmente apenas se notar distorção residual."

            isComputationalRaw ->
                OpticalCorrectionStatus.LIKELY_ALREADY_CORRECTED to
                    "RAW computacional (ex.: Expert RAW / Linear DNG) pode já incluir correções ópticas embutidas. Compare Antes/Depois antes de ativar correções adicionais."

            isRaw && opcodeStatus == DngOpcodeSupportStatus.PENDING_SUPPORTED ->
                OpticalCorrectionStatus.PROFILE_AVAILABLE to
                    "DNG possui opcodes ópticos declarados. Você pode aplicar correção de perfil ou manual sem duplicação."

            isJpegOrHeic ->
                OpticalCorrectionStatus.STATUS_UNKNOWN to
                    "Arquivos JPEG/HEIC podem já ter correção óptica da câmera. Verifique a prévia antes de ativar."

            else -> OpticalCorrectionStatus.STATUS_UNKNOWN to null
        }
    }

    /**
     * Inspects Android Camera2 calibration characteristics ONLY when the imported photograph's
     * EXIF make & model match this exact Android device (`Build.MANUFACTURER` / `Build.MODEL`)
     * AND a matching physical lens focal length is found. Never cross-applies calibration from
     * this device onto photographs captured by another camera.
     */
    private fun inspectLocalCamera2CalibrationIfExactMatch(
        context: Context,
        photoMake: String?,
        photoModel: String?,
        photoFocalMm: Float?,
        isRaw: Boolean
    ): Pair<Boolean, String?> {
        if (photoMake.isNullOrBlank() || photoModel.isNullOrBlank()) return false to null
        val sameMake = photoMake.contains(Build.MANUFACTURER, ignoreCase = true) ||
            Build.MANUFACTURER.contains(photoMake, ignoreCase = true)
        val sameModel = photoModel.equals(Build.MODEL, ignoreCase = true)
        if (!sameMake || !sameModel) return false to null

        return runCatching {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                ?: return false to null
            for (camId in manager.cameraIdList) {
                val chars = manager.getCameraCharacteristics(camId)
                val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS) ?: continue
                val focalMatches = photoFocalMm != null && focals.any { abs(it - photoFocalMm) < 0.35f }
                if (!focalMatches) continue

                val intrinsic = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    chars.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
                } else null
                val distortion = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    chars.get(CameraCharacteristics.LENS_DISTORTION)
                } else null
                val distModes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    chars.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES)
                } else null

                if (distortion != null && distortion.size >= 5) {
                    val hasNonZero = distortion.any { abs(it) > 1e-6f }
                    val note = if (isRaw && hasNonZero) {
                        "Calibração Camera2 compatível detectada neste dispositivo (LENS_DISTORTION disponível; verifique se o RAW já foi corrigido)."
                    } else if (!isRaw && distModes != null && distModes.isNotEmpty()) {
                        "Este dispositivo suporta correção de distorção Camera2 automática em JPEG/HEIC (risco de dupla correção)."
                    } else {
                        "Metadados Camera2 inspecionados (intrínsecos=${intrinsic != null})."
                    }
                    return (isRaw && hasNonZero) to note
                }
            }
            false to null
        }.getOrDefault(false to null)
    }
}
