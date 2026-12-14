package com.example.domain.model

import com.squareup.moshi.JsonClass
import kotlin.math.abs

/**
 * Explicit processing mode separating legacy SDR, genuine HDR, HDR-to-SDR conversion,
 * and synthetic creative expansion of SDR sources (never mislabeled as native HDR).
 */
enum class HdrProcessingMode(val labelPt: String) {
    SDR("SDR"),
    HDR("HDR"),
    HDR_TO_SDR("HDR → SDR"),
    CREATIVE_SDR_TONEMAP("SDR Expandido (Sintético)")
}

/**
 * Supported wide-gamut and HDR working / interchange color spaces.
 */
enum class HdrColorSpace(
    val labelPt: String,
    val isWideGamut: Boolean,
    val isD50Native: Boolean,
    val defaultTransfer: HdrTransferFunction
) {
    SRGB("sRGB", isWideGamut = false, isD50Native = false, defaultTransfer = HdrTransferFunction.SRGB),
    LINEAR_SRGB("sRGB Linear", isWideGamut = false, isD50Native = false, defaultTransfer = HdrTransferFunction.LINEAR),
    EXTENDED_SRGB("sRGB Estendido", isWideGamut = true, isD50Native = false, defaultTransfer = HdrTransferFunction.EXTENDED_SRGB),
    LINEAR_EXTENDED_SRGB("sRGB Linear Estendido", isWideGamut = true, isD50Native = false, defaultTransfer = HdrTransferFunction.LINEAR),
    DISPLAY_P3("Display P3", isWideGamut = true, isD50Native = false, defaultTransfer = HdrTransferFunction.SRGB),
    ADOBE_RGB("Adobe RGB (1998)", isWideGamut = true, isD50Native = false, defaultTransfer = HdrTransferFunction.ADOBE_RGB),
    PROPHOTO_RGB("ProPhoto RGB", isWideGamut = true, isD50Native = true, defaultTransfer = HdrTransferFunction.PROPHOTO_RGB),
    REC_709("Rec.709", isWideGamut = false, isD50Native = false, defaultTransfer = HdrTransferFunction.REC_709),
    REC_2020("Rec.2020", isWideGamut = true, isD50Native = false, defaultTransfer = HdrTransferFunction.REC_709),
    BT2020_PQ("BT.2020 PQ (ST 2084)", isWideGamut = true, isD50Native = false, defaultTransfer = HdrTransferFunction.PQ_ST2084),
    BT2020_HLG("BT.2020 HLG", isWideGamut = true, isD50Native = false, defaultTransfer = HdrTransferFunction.HLG)
}

/**
 * Validated electro-optical / opto-electronic transfer functions.
 */
enum class HdrTransferFunction(val labelPt: String) {
    LINEAR("Linear"),
    SRGB("sRGB"),
    EXTENDED_SRGB("sRGB Estendido"),
    REC_709("Rec.709"),
    ADOBE_RGB("Adobe RGB (γ 2.2)"),
    PROPHOTO_RGB("ProPhoto RGB (γ 1.8)"),
    PQ_ST2084("PQ (SMPTE ST 2084)"),
    HLG("HLG (ITU-R BT.2100)")
}

/**
 * Monotonic, numerically validated HDR tone mapping operators.
 */
enum class ToneMappingAlgorithm(val labelPt: String) {
    REINHARD_EXTENDED("Reinhard Estendido"),
    FILMIC_ACES("Fílmico ACES"),
    HABLE_UNCHARTED("Hable (Fílmico)"),
    BT2390_EETF("BT.2390 (Broadcast HDR)"),
    LOCAL_ADAPTIVE("Local Adaptativo")
}

/**
 * Gamut mapping strategies when targeting smaller color spaces or displays.
 */
enum class GamutMappingIntent(val labelPt: String) {
    RELATIVE_COLORIMETRIC("Colorimétrico Relativo"),
    PERCEPTUAL_COMPRESSION("Compressão Perceptual"),
    LUMINANCE_PRESERVING_CHROMA("Preservar Luminância"),
    HUE_PRESERVING_GAMUT("Preservar Matiz")
}

/**
 * Interactive preview display mode inside the editor.
 */
enum class HdrPreviewMode(val labelPt: String) {
    HDR_ACTIVE("HDR"),
    SDR_TONE_MAPPED("Visualizar em SDR"),
    SDR_COMPATIBILITY("SDR Base (Compatibilidade)"),
    ORIGINAL_SOURCE("Original")
}

/**
 * Explicit handling policy for LUTs inside the HDR pipeline.
 */
enum class HdrLutPolicy(val labelPt: String) {
    SDR_CREATIVE_COMPRESSED("Comprimir p/ SDR criativo (Preservar realces HDR)"),
    HDR_COMPATIBLE("Aplicar em faixa estendida"),
    SCENE_LINEAR("Aplicar em espaço linear"),
    BYPASS_UNSUPPORTED("Ignorar LUT SDR no modo HDR")
}

/**
 * Verified source dynamic range classification (never inferred solely from file extension).
 */
enum class HdrSourceKind(val labelPt: String) {
    SDR_STANDARD("SDR"),
    ULTRA_HDR_GAIN_MAP("Ultra HDR"),
    RAW_HIGH_DYNAMIC_RANGE("RAW HDR"),
    HDR_MERGED_RADIANCE("HDR Mesclado"),
    WIDE_GAMUT_SDR("Ampla gama de cores")
}

/**
 * Display hardware HDR status reported honestly from Android Display APIs.
 */
enum class HdrDisplayStatus(val labelPt: String) {
    HDR_ACTIVE("HDR ativo"),
    SDR_PREVIEW("Prévia SDR"),
    HDR_UNAVAILABLE("HDR indisponível neste dispositivo")
}

/**
 * Complete Ultra HDR / ISO 21496-1 Gain Map metadata supporting single- and 3-channel gain maps.
 * Values follow the log2 gain specification:
 *   HDR_lin = (SDR_lin + epsilonSdr) * 2^(lerp(log2Min, log2Max, g^(1/gamma)) * W) - epsilonHdr
 */
@JsonClass(generateAdapter = true)
data class GainMapMetadata(
    val version: String = "1.0",
    val gainMapMinR: Float = 0f,
    val gainMapMinG: Float = 0f,
    val gainMapMinB: Float = 0f,
    val gainMapMaxR: Float = 2.0f,
    val gainMapMaxG: Float = 2.0f,
    val gainMapMaxB: Float = 2.0f,
    val gammaR: Float = 1.0f,
    val gammaG: Float = 1.0f,
    val gammaB: Float = 1.0f,
    val offsetSdrR: Float = 1f / 64f,
    val offsetSdrG: Float = 1f / 64f,
    val offsetSdrB: Float = 1f / 64f,
    val offsetHdrR: Float = 1f / 64f,
    val offsetHdrG: Float = 1f / 64f,
    val offsetHdrB: Float = 1f / 64f,
    val hdrCapacityMin: Float = 0.0f,
    val hdrCapacityMax: Float = 2.0f,
    val baseRenditionIsHdr: Boolean = false,
    val isMultiChannel: Boolean = false,
    val gainMapWidth: Int = 0,
    val gainMapHeight: Int = 0
) {
    val maxHeadroomStops: Float
        get() = maxOf(gainMapMaxR, gainMapMaxG, gainMapMaxB).coerceAtLeast(0f)

    fun isValid(): Boolean {
        val values = floatArrayOf(
            gainMapMinR, gainMapMinG, gainMapMinB,
            gainMapMaxR, gainMapMaxG, gainMapMaxB,
            gammaR, gammaG, gammaB,
            offsetSdrR, offsetSdrG, offsetSdrB,
            offsetHdrR, offsetHdrG, offsetHdrB,
            hdrCapacityMin, hdrCapacityMax
        )
        if (values.any { !it.isFinite() }) return false
        if (gainMapMinR > gainMapMaxR + 1e-5f ||
            gainMapMinG > gainMapMaxG + 1e-5f ||
            gainMapMinB > gainMapMaxB + 1e-5f
        ) return false
        if (gammaR <= 0f || gammaG <= 0f || gammaB <= 0f) return false
        if (offsetSdrR < 0f || offsetSdrG < 0f || offsetSdrB < 0f) return false
        if (offsetHdrR < 0f || offsetHdrG < 0f || offsetHdrB < 0f) return false
        if (hdrCapacityMin < 0f || hdrCapacityMax < hdrCapacityMin - 1e-5f) return false
        if (gainMapMaxR > 16f || gainMapMaxG > 16f || gainMapMaxB > 16f) return false
        return true
    }
}

/**
 * Soft proofing ("Prova de cores") parameters.
 * Note: Simulates target RGB gamut mapping on the current display; does NOT claim calibrated CMYK print proofing.
 */
@JsonClass(generateAdapter = true)
data class SoftProofingSettings(
    val enabled: Boolean = false,
    val targetColorSpace: HdrColorSpace = HdrColorSpace.SRGB,
    val renderingIntent: GamutMappingIntent = GamutMappingIntent.PERCEPTUAL_COMPRESSION,
    val showGamutWarning: Boolean = false
)

/**
 * Non-destructive HDR, Tone Mapping, Wide-Gamut and Soft Proofing settings persisted in [AdjustmentSettings].
 * Default values guarantee exact neutral bypass and bit-for-bit compatibility with legacy SDR projects.
 */
@JsonClass(generateAdapter = true)
data class HdrDevelopmentSettings(
    val enabled: Boolean = false,
    val mode: HdrProcessingMode = HdrProcessingMode.SDR,
    val workingColorSpace: HdrColorSpace = HdrColorSpace.LINEAR_EXTENDED_SRGB,
    val hdrExposureEv: Float = 0f,              // -3.0 .. +3.0 stops in scene-linear HDR space
    val hdrHighlights: Float = 0f,              // -100 .. +100 (extended highlight shaping)
    val highlightIntensity: Float = 100f,       // 0 .. 200 (% of HDR highlight headroom above SDR white)
    val sdrWhitePoint: Float = 1.0f,            // 0.6 .. 1.4 relative diffuse SDR white anchor
    val toneCompression: Float = 35f,           // 0 .. 100 (highlight roll-off strength)
    val highlightRecovery: Float = 0f,          // 0 .. 100 (recoverable >1.0 highlight pull-back)
    val hdrSdrBalance: Float = 0f,              // -100 .. +100 (bias between SDR base and HDR headroom)
    val maxLuminanceStops: Float = 3.0f,        // 0.5 .. 4.0 stops above SDR white (1.4x .. 16x)
    val toneMappingAlgorithm: ToneMappingAlgorithm = ToneMappingAlgorithm.BT2390_EETF,
    val toneMappingIntensity: Float = 100f,     // 0 .. 100
    val localContrast: Float = 0f,              // -50 .. +100
    val colorPreservation: Float = 75f,         // 0 .. 100
    val clipProtection: Boolean = true,
    val lutPolicy: HdrLutPolicy = HdrLutPolicy.SDR_CREATIVE_COMPRESSED,
    val gamutMappingIntent: GamutMappingIntent = GamutMappingIntent.HUE_PRESERVING_GAMUT,
    val previewMode: HdrPreviewMode = HdrPreviewMode.HDR_ACTIVE,
    val showClippingOverlay: Boolean = false,
    val showOutOfGamutOverlay: Boolean = false,
    val softProofing: SoftProofingSettings = SoftProofingSettings(),
    val hdrAssetId: String? = null,             // Persistent gain map / merged float HDR asset ID in HdrAssetStore
    val sourceKind: HdrSourceKind = HdrSourceKind.SDR_STANDARD,
    val syntheticExpansionConfirmed: Boolean = false
) {
    /**
     * True when no HDR processing, color management override, or soft proofing should alter
     * the legacy SDR pipeline.
     */
    fun isNeutral(): Boolean =
        !enabled &&
            mode == HdrProcessingMode.SDR &&
            !softProofing.enabled &&
            !showClippingOverlay &&
            !showOutOfGamutOverlay &&
            abs(hdrExposureEv) < 1e-3f &&
            abs(hdrHighlights) < 1e-3f &&
            abs(highlightRecovery) < 1e-3f &&
            abs(hdrSdrBalance) < 1e-3f &&
            abs(localContrast) < 1e-3f &&
            hdrAssetId.isNullOrBlank()
}

/**
 * Verified metadata detected upon inspecting a source image file.
 */
@JsonClass(generateAdapter = true)
data class HdrImageMetadata(
    val sourceKind: HdrSourceKind = HdrSourceKind.SDR_STANDARD,
    val isUltraHdr: Boolean = false,
    val hasGainMap: Boolean = false,
    val gainMapMetadata: GainMapMetadata? = null,
    val detectedColorSpace: HdrColorSpace = HdrColorSpace.SRGB,
    val embeddedIccProfileName: String? = null,
    val embeddedIccSupported: Boolean = true,
    val bitDepthPerChannel: Int = 8,
    val estimatedHeadroomStops: Float = 0f,
    val diagnosticNotePt: String = ""
)

/**
 * Exposure information extracted from EXIF/DNG for a single bracket in HDR Exposure Merging.
 */
@JsonClass(generateAdapter = true)
data class HdrMergeSourceInfo(
    val uriString: String,
    val displayName: String,
    val exposureTimeSeconds: Double? = null,
    val apertureFNumber: Double? = null,
    val isoSpeed: Int? = null,
    val exposureBiasEv: Float? = null,
    val computedEv: Float? = null,
    val relativeEv: Float = 0f,
    val metadataComplete: Boolean = false,
    val width: Int = 0,
    val height: Int = 0
)

/**
 * Configuration for guided HDR Exposure Merging ("Mesclar HDR").
 */
@JsonClass(generateAdapter = true)
data class HdrExposureMergeSettings(
    val autoAlign: Boolean = true,
    val enableDeghosting: Boolean = true,
    val deghostingSensitivity: Float = 0.5f, // 0..1
    val requireTrueExposureSpread: Boolean = true,
    val minExposureSpreadEv: Float = 0.5f,
    val workingColorSpace: HdrColorSpace = HdrColorSpace.LINEAR_EXTENDED_SRGB
)
