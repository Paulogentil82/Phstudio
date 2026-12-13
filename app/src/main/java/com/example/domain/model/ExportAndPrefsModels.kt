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
    val metadataNotePt: String
) {
    JPEG(
        label = "JPEG",
        mimeType = "image/jpeg",
        extension = "jpg",
        isLossless = false,
        supportsExifPreservation = true,
        metadataNotePt = "Suporta preservação de metadados EXIF e remoção seletiva de GPS."
    ),
    PNG(
        label = "PNG (Sem perdas)",
        mimeType = "image/png",
        extension = "png",
        isLossless = true,
        supportsExifPreservation = false,
        metadataNotePt = "Exportação sem perdas em sRGB; metadados EXIF/GPS não são gravados neste formato."
    ),
    WEBP(
        label = "WebP",
        mimeType = "image/webp",
        extension = "webp",
        isLossless = false,
        supportsExifPreservation = false,
        metadataNotePt = "Compressão eficiente com perdas; metadados EXIF/GPS não são gravados pelo codificador Android."
    ),
    WEBP_LOSSLESS(
        label = "WebP Sem Perdas",
        mimeType = "image/webp",
        extension = "webp",
        isLossless = true,
        supportsExifPreservation = false,
        metadataNotePt = "WebP sem perdas (API 30+); metadados EXIF/GPS não são gravados pelo codificador Android."
    )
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
    val useSrgb: Boolean = true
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
