package com.example.raw

import com.squareup.moshi.JsonClass
import kotlin.math.abs

@JsonClass(generateAdapter = false)
enum class RawFormat(
    val extension: String,
    val labelPt: String,
    val badgeText: String,
    val isDirectlyDecodableInProcess: Boolean
) {
    DNG_BAYER("dng", "Adobe DNG (Bayer RAW)", "DNG", true),
    DNG_LINEAR("dng", "Adobe DNG (Linear RAW)", "DNG", true),
    CR2("cr2", "Canon RAW (CR2)", "CR2", false),
    CR3("cr3", "Canon RAW (CR3)", "CR3", false),
    NEF("nef", "Nikon RAW (NEF)", "NEF", false),
    ARW("arw", "Sony RAW (ARW)", "ARW", false),
    RAF("raf", "Fujifilm RAW (RAF)", "RAF", false),
    ORF("orf", "Olympus/OM RAW (ORF)", "ORF", false),
    RW2("rw2", "Panasonic RAW (RW2)", "RW2", false),
    PEF("pef", "Pentax RAW (PEF)", "PEF", false),
    UNSUPPORTED("raw", "Formato RAW não suportado", "RAW", false)
}

@JsonClass(generateAdapter = false)
enum class BayerPattern(val label: String) {
    RGGB("RGGB"),
    BGGR("BGGR"),
    GRBG("GRBG"),
    GBRG("GBRG"),
    NONE_LINEAR("Linear RGB");

    /** Returns color channel index (0=R, 1=G, 2=B) for sensor coordinate (x, y). */
    fun channelAt(x: Int, y: Int): Int {
        val evenRow = (y and 1) == 0
        val evenCol = (x and 1) == 0
        return when (this) {
            RGGB -> when {
                evenRow && evenCol -> 0
                !evenRow && !evenCol -> 2
                else -> 1
            }
            BGGR -> when {
                evenRow && evenCol -> 2
                !evenRow && !evenCol -> 0
                else -> 1
            }
            GRBG -> when {
                evenRow && !evenCol -> 0
                !evenRow && evenCol -> 2
                else -> 1
            }
            GBRG -> when {
                evenRow && !evenCol -> 2
                !evenRow && evenCol -> 0
                else -> 1
            }
            NONE_LINEAR -> 1
        }
    }
}

@JsonClass(generateAdapter = false)
enum class RawCompressionType(val labelPt: String, val isSupported: Boolean) {
    UNCOMPRESSED("Sem compressão", true),
    LOSSLESS_JPEG("Lossless JPEG (ITU-T T.81)", true),
    DEFLATE_ZIP("Deflate / ZIP sem perdas", true),
    LOSSY_JPEG_DNG("DNG Lossy JPEG (não suportado)", false),
    PROPRIETARY_UNSUPPORTED("Compressão proprietária (requer LibRaw NDK)", false),
    UNKNOWN("Compressão desconhecida", false)
}

@JsonClass(generateAdapter = false)
enum class RawWhiteBalanceMode(
    val labelPt: String,
    val presetKelvin: Int?,
    val presetTint: Float?
) {
    AS_SHOT("Como fotografado", null, null),
    AUTO("Automático", null, null),
    DAYLIGHT("Luz do dia", 5500, 0f),
    CLOUDY("Nublado", 6500, 4f),
    SHADE("Sombra", 7500, 6f),
    TUNGSTEN("Tungstênio", 3200, -4f),
    FLUORESCENT("Fluorescente", 4200, 18f),
    FLASH("Flash", 5800, 2f),
    CUSTOM("Personalizado", null, null)
}

@JsonClass(generateAdapter = false)
enum class RawCameraProfile(val labelPt: String, val descriptionPt: String) {
    PH_NEUTRAL("PH Neutral", "Curva linear equilibrada e fidelidade cromática neutra para pós-produção"),
    PH_STANDARD("PH Standard", "Contraste fotográfico natural com proteção de realces e pele"),
    PH_VIVID("PH Vivid", "Saturação e separação tonal acentuadas para cenas vibrantes"),
    PH_SOFT("PH Soft", "Contraste suave e sombras abertas para retratos e luz dura"),
    PH_LANDSCAPE("PH Landscape", "Ênfase limpa em azuis, verdes e alcance dinâmico de céu"),
    PH_MONOCHROME("PH Monochrome", "Conversão monocromática em luz linear com resposta tonal clássica")
}

@JsonClass(generateAdapter = false)
enum class RawDemosaicMethod(val labelPt: String) {
    BILINEAR_FAST("Bilinear (Rápido)"),
    MALVAR_HE_CUTLER("Malvar-He-Cutler (Padrão HQ)"),
    AHD_QUALITY("Direcional Adaptativo (Máxima Qualidade)")
}

@JsonClass(generateAdapter = false)
enum class RawToneMappingMode(val labelPt: String) {
    FILMIC("Fílmico (Realces suaves)"),
    NEUTRAL("Neutro (Fiel à cena)"),
    REINHARD_SOFT("Reinhard Suave (Alto alcance)")
}

@JsonClass(generateAdapter = false)
enum class RawHighlightRecoveryMode(val labelPt: String) {
    OFF("Desativada"),
    CLIP_SAFE("Preservação Segura"),
    COLOR_RECONSTRUCT("Reconstrução Cromática")
}

@JsonClass(generateAdapter = false)
enum class RawWorkingColorSpace(val labelPt: String, val shortLabel: String) {
    PROPHOTO_RGB("ProPhoto RGB Linear (Máximo Gamut)", "ProPhoto"),
    DISPLAY_P3("Display P3 Linear (Wide Gamut)", "P3"),
    ADOBE_RGB("Adobe RGB Linear (1998)", "AdobeRGB"),
    LINEAR_SRGB("Linear sRGB (Compatibilidade Direta)", "Lin sRGB")
}

@JsonClass(generateAdapter = true)
data class RawDevelopmentSettings(
    val exposureEv: Float = 0f, // -5.0..+5.0 EV scene-linear
    val whiteBalanceMode: RawWhiteBalanceMode = RawWhiteBalanceMode.AS_SHOT,
    val kelvin: Int = 5500, // 2000..12000 K
    val tint: Float = 0f, // -100..+100 (green..magenta)
    val customWbR: Float? = null,
    val customWbG: Float? = null,
    val customWbB: Float? = null,
    val cameraProfile: RawCameraProfile = RawCameraProfile.PH_STANDARD,
    val highlightRecovery: Float = 25f, // 0..100%
    val highlightRecoveryMode: RawHighlightRecoveryMode = RawHighlightRecoveryMode.COLOR_RECONSTRUCT,
    val rawLuminanceNoiseReduction: Float = 0f, // 0..100
    val rawColorNoiseReduction: Float = 15f, // 0..100
    val blackLevelOffset: Float = 0f, // -50..+50 fine offset
    val demosaicMethod: RawDemosaicMethod = RawDemosaicMethod.MALVAR_HE_CUTLER,
    val toneMappingMode: RawToneMappingMode = RawToneMappingMode.FILMIC,
    val workingColorSpace: RawWorkingColorSpace = RawWorkingColorSpace.PROPHOTO_RGB
) {
    fun isNeutral(): Boolean =
        abs(exposureEv) < 0.001f &&
            whiteBalanceMode == RawWhiteBalanceMode.AS_SHOT &&
            customWbR == null && customWbG == null && customWbB == null &&
            cameraProfile == RawCameraProfile.PH_STANDARD &&
            abs(highlightRecovery - 25f) < 0.01f &&
            highlightRecoveryMode == RawHighlightRecoveryMode.COLOR_RECONSTRUCT &&
            abs(rawLuminanceNoiseReduction) < 0.01f &&
            abs(rawColorNoiseReduction - 15f) < 0.01f &&
            abs(blackLevelOffset) < 0.01f &&
            demosaicMethod == RawDemosaicMethod.MALVAR_HE_CUTLER &&
            toneMappingMode == RawToneMappingMode.FILMIC &&
            workingColorSpace == RawWorkingColorSpace.PROPHOTO_RGB

    companion object {
        fun fromMetadataDefaults(metadata: RawImageMetadata): RawDevelopmentSettings =
            RawDevelopmentSettings(
                whiteBalanceMode = RawWhiteBalanceMode.AS_SHOT,
                kelvin = metadata.asShotKelvin.coerceIn(2000, 12000),
                tint = metadata.asShotTint.coerceIn(-100f, 100f)
            )
    }
}

@JsonClass(generateAdapter = true)
data class RawImageMetadata(
    val format: RawFormat = RawFormat.DNG_BAYER,
    val compression: RawCompressionType = RawCompressionType.UNCOMPRESSED,
    val isLinearDng: Boolean = false,
    val bayerPattern: BayerPattern = BayerPattern.RGGB,
    val bitDepth: Int = 14,
    val rawWidth: Int = 0,
    val rawHeight: Int = 0,
    val croppedWidth: Int = 0,
    val croppedHeight: Int = 0,
    val activeArea: List<Int> = emptyList(), // [top, left, bottom, right]
    val defaultCropOrigin: List<Float> = emptyList(), // [x, y]
    val defaultCropSize: List<Float> = emptyList(), // [w, h]
    val blackLevels: List<Float> = listOf(0f, 0f, 0f, 0f),
    val whiteLevels: List<Float> = listOf(16383f, 16383f, 16383f),
    val asShotNeutral: List<Float> = listOf(0.5f, 1.0f, 0.65f),
    val asShotKelvin: Int = 5500,
    val asShotTint: Float = 0f,
    val colorMatrix1: List<Float> = emptyList(), // 9 values (XYZ -> Camera)
    val colorMatrix2: List<Float> = emptyList(),
    val forwardMatrix1: List<Float> = emptyList(), // 9 values (Camera -> XYZ D50)
    val forwardMatrix2: List<Float> = emptyList(),
    val calibrationIlluminant1: Int = 17, // Standard Light A (2856K)
    val calibrationIlluminant2: Int = 21, // D65 (6504K)
    val analogBalance: List<Float> = listOf(1f, 1f, 1f),
    val cameraCalibration1: List<Float> = emptyList(),
    val orientation: Int = 1,
    val make: String? = null,
    val model: String? = null,
    val lensMake: String? = null,
    val lensModel: String? = null,
    val iso: Int? = null,
    val exposureTimeSeconds: Double? = null,
    val fNumber: Double? = null,
    val focalLengthMm: Double? = null,
    val focalLength35mm: Double? = null,
    val dateTimeOriginal: String? = null,
    val isMultiFrameComputational: Boolean = false,
    val hasEmbeddedPreview: Boolean = false,
    val opticalOpcodeIds: List<Int> = emptyList(),
    val decodedBackend: String = "PH DNG Binary Decoder",
    val warnings: List<String> = emptyList()
) {
    val effectiveWidth: Int get() = if (croppedWidth > 0) croppedWidth else rawWidth
    val effectiveHeight: Int get() = if (croppedHeight > 0) croppedHeight else rawHeight

    val shutterLabel: String?
        get() {
            val t = exposureTimeSeconds ?: return null
            if (t <= 0.0) return null
            return if (t >= 0.5) String.format("%.1fs", t) else "1/${(1.0 / t).toInt().coerceAtLeast(1)}s"
        }

    val apertureLabel: String?
        get() = fNumber?.takeIf { it > 0.0 }?.let { String.format("f/%.1f", it) }

    val cameraSummaryPt: String
        get() = listOfNotNull(
            listOfNotNull(make?.trim()?.takeIf { it.isNotEmpty() }, model?.trim()?.takeIf { it.isNotEmpty() })
                .distinct()
                .joinToString(" ")
                .takeIf { it.isNotEmpty() },
            lensModel?.trim()?.takeIf { it.isNotEmpty() },
            iso?.let { "ISO $it" },
            shutterLabel,
            apertureLabel
        ).joinToString(" • ")
}

data class RawCompatibilityReport(
    val isRawFile: Boolean,
    val isDecodable: Boolean,
    val format: RawFormat,
    val compression: RawCompressionType,
    val summaryPt: String,
    val unsupportedReasonPt: String? = null,
    val metadata: RawImageMetadata? = null,
    val warnings: List<String> = emptyList()
)

/**
 * Genuine unpacked high-bit-depth sensor frame (10/12/14/16-bit lossless integer samples).
 *
 * - For Bayer CFA RAW (`samplesPerPixel == 1`), `samples` has length `width * height`.
 * - For Linear DNG (`samplesPerPixel == 3`), `samples` has interleaved RGB length `width * height * 3`.
 *
 * Note: [embeddedPreviewJpegBytes] is ONLY for quick library thumbnail generation and is
 * NEVER used as the source for RAW development or export.
 */
class RawDecodedFrame(
    val width: Int,
    val height: Int,
    val samplesPerPixel: Int,
    val bitDepth: Int,
    val bayerPattern: BayerPattern,
    val samples: IntArray,
    val linearizationTable: IntArray? = null,
    val metadata: RawImageMetadata,
    val embeddedPreviewJpegBytes: ByteArray? = null,
    val decodedBackend: String = "PH DNG Binary Decoder"
) {
    val isLinearRgb: Boolean get() = samplesPerPixel == 3 && metadata.isLinearDng
    val approximateMemoryBytes: Long get() = samples.size.toLong() * 4L
}

class RawDecodeException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

class UnsupportedRawFormatException(
    val format: RawFormat,
    val compression: RawCompressionType,
    message: String
) : RuntimeException(message)
