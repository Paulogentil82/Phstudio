package com.example.domain.model

enum class ThemeMode(val labelPt: String) {
    DARK("Escuro"),
    LIGHT("Claro"),
    SYSTEM("Sistema")
}

enum class PreviewQuality(val labelPt: String, val maxLongEdgePx: Int) {
    PERFORMANCE("Rápida (1080 px)", 1080),
    BALANCED("Equilibrada (1440 px)", 1440),
    HIGH("Alta (2048 px)", 2048)
}

enum class ExportFormat(
    val label: String,
    val mimeType: String,
    val extension: String,
    val isLossless: Boolean,
    val supportsExifPreservation: Boolean,
    val metadataNotePt: String,
    val isHighBitDepth16: Boolean = false
) {
    JPEG(
        label = "JPEG",
        mimeType = "image/jpeg",
        extension = "jpg",
        isLossless = false,
        supportsExifPreservation = true,
        metadataNotePt = "8 bits/canal • Suporta EXIF, remoção seletiva de GPS e incorporação de perfil ICC (sRGB / Display P3 / Adobe RGB)."
    ),
    ULTRA_HDR_JPEG(
        label = "JPEG Ultra HDR",
        mimeType = "image/jpeg",
        extension = "jpg",
        isLossless = false,
        supportsExifPreservation = true,
        metadataNotePt = "Ultra HDR v1.0 (base SDR compatível + gain map HDR regenerado + XMP/MPF) • Exibe HDR em dispositivos compatíveis e SDR nos demais."
    ),
    PNG(
        label = "PNG 8-bit",
        mimeType = "image/png",
        extension = "png",
        isLossless = true,
        supportsExifPreservation = false,
        metadataNotePt = "8 bits/canal sem perdas em sRGB; metadados EXIF/GPS não são gravados neste formato."
    ),
    PNG_16BIT(
        label = "PNG 16-bit",
        mimeType = "image/png",
        extension = "png",
        isLossless = true,
        supportsExifPreservation = false,
        metadataNotePt = "16 bits/canal reais (48-bit RGB sem perdas) com suporte a perfil ICC incorporado (sRGB, Display P3, Adobe RGB, ProPhoto, Rec.2020).",
        isHighBitDepth16 = true
    ),
    TIFF_16BIT(
        label = "TIFF 16-bit",
        mimeType = "image/tiff",
        extension = "tif",
        isLossless = true,
        supportsExifPreservation = false,
        metadataNotePt = "16 bits/canal reais sem compressão (Baseline TIFF RGB) com perfil ICC incorporado para pós-produção.",
        isHighBitDepth16 = true
    ),
    WEBP(
        label = "WebP",
        mimeType = "image/webp",
        extension = "webp",
        isLossless = false,
        supportsExifPreservation = false,
        metadataNotePt = "8 bits/canal com compressão eficiente; metadados EXIF/GPS não são gravados pelo codificador Android."
    ),
    WEBP_LOSSLESS(
        label = "WebP Sem Perdas",
        mimeType = "image/webp",
        extension = "webp",
        isLossless = true,
        supportsExifPreservation = false,
        metadataNotePt = "8 bits/canal sem perdas (API 30+); metadados EXIF/GPS não são gravados pelo codificador Android."
    );

    /** Returns color spaces legitimately supported by this encoder (never offers incompatible profiles). */
    fun supportedOutputColorSpaces(): List<HdrColorSpace> = when (this) {
        JPEG -> listOf(HdrColorSpace.SRGB, HdrColorSpace.DISPLAY_P3, HdrColorSpace.ADOBE_RGB)
        ULTRA_HDR_JPEG -> listOf(HdrColorSpace.SRGB, HdrColorSpace.DISPLAY_P3)
        PNG_16BIT, TIFF_16BIT -> listOf(
            HdrColorSpace.SRGB,
            HdrColorSpace.DISPLAY_P3,
            HdrColorSpace.ADOBE_RGB,
            HdrColorSpace.PROPHOTO_RGB,
            HdrColorSpace.REC_2020
        )
        PNG, WEBP, WEBP_LOSSLESS -> listOf(HdrColorSpace.SRGB)
    }
}

enum class ResolutionPreset(val labelPt: String, val maxLongEdgePx: Int?) {
    ORIGINAL("Resolução original", null),
    PX_1080("1080 px (Full HD)", 1080),
    PX_1440("1440 px (QHD)", 1440),
    PX_2160("2160 px (4K)", 2160),
    PX_3840("3840 px (Ultra HD)", 3840),
    CUSTOM("Personalizada", -1)
}

enum class LibrarySortOrder(val labelPt: String) {
    MODIFIED_DESC("Modificação (recentes)"),
    CREATED_DESC("Criação (recentes)"),
    NAME_ASC("Nome (A–Z)")
}

data class ExportSettings(
    val format: ExportFormat = ExportFormat.JPEG,
    val quality: Int = 92, // 10..100
    val resolutionPreset: ResolutionPreset = ResolutionPreset.ORIGINAL,
    val customMaxLongEdgePx: Int = 2048,
    val filename: String = "",
    val preserveExif: Boolean = true,
    val stripGps: Boolean = true,
    val watermarkText: String = "",
    val useSrgb: Boolean = true,
    val outputColorSpace: HdrColorSpace = HdrColorSpace.SRGB,
    val embedIccProfile: Boolean = true,
    val gamutMappingIntent: GamutMappingIntent = GamutMappingIntent.HUE_PRESERVING_GAMUT
)

data class ApplicationPreferences(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val previewQuality: PreviewQuality = PreviewQuality.BALANCED,
    val defaultExportFormat: ExportFormat = ExportFormat.JPEG,
    val defaultExportQuality: Int = 92,
    val defaultExportResolution: ResolutionPreset = ResolutionPreset.ORIGINAL,
    val preserveExifByDefault: Boolean = true,
    val stripGpsByDefault: Boolean = true,
    val gpuAccelerationEnabled: Boolean = true,
    val hapticFeedbackEnabled: Boolean = true,
    val autoSaveEnabled: Boolean = true,
    val defaultLutInterpolation: LutInterpolationMode = LutInterpolationMode.TETRAHEDRAL
)
